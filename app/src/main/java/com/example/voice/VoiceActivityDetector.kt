package com.example.voice

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Common hardware-agnostic Voice Activity Detector (VAD) with:
 * - DC-offset removal
 * - Adaptive ambient noise floor tracking
 * - Speech-band Zero-Crossing Rate (ZCR) + SNR gating (rejects steady hum & static hiss)
 * - Smooth sample-slewed AGC normalization (prevents MFCC-corrupting gain jumps)
 * - Circular pre-roll PCM buffer (~480 ms) so opening syllables are never clipped
 */
class VoiceActivityDetector(
    private val preRollCapacityFrames: Int = DEFAULT_PRE_ROLL_FRAMES
) {

    data class FrameDecision(
        val isSpeechFrame: Boolean,
        val isSpeechActive: Boolean,
        val justEnteredSpeech: Boolean,
        val rawRms: Float,
        val zcr: Float,
        val displayAmplitude: Float,
        val peak: Int,
        val noiseFloorRms: Float
    )

    private var noiseFloorRms = INITIAL_NOISE_FLOOR
    private var smoothedGain = 1.0f
    private var speechActive = false
    private var speechFramesConsecutive = 0
    private var hangoverRemainingMs = 0L

    private val preRollQueue = ArrayDeque<ByteArray>(preRollCapacityFrames + 1)

    fun resetSession() {
        noiseFloorRms = INITIAL_NOISE_FLOOR
        smoothedGain = 1.0f
        resetUtterance()
    }

    fun resetUtterance() {
        speechActive = false
        speechFramesConsecutive = 0
        hangoverRemainingMs = 0L
        preRollQueue.clear()
    }

    fun processFrame(bytes: ByteArray, length: Int, sampleRate: Int = 16000): FrameDecision {
        if (length < 2) {
            return FrameDecision(
                isSpeechFrame = false,
                isSpeechActive = speechActive,
                justEnteredSpeech = false,
                rawRms = 0f,
                zcr = 0f,
                displayAmplitude = 0f,
                peak = 0,
                noiseFloorRms = noiseFloorRms
            )
        }

        val sampleCount = length / 2
        val frameDurationMs = ((sampleCount * 1000L) / sampleRate.coerceAtLeast(8000)).coerceAtLeast(10L)

        // Pass 1: Compute DC mean so hardware DC offset never inflates RMS or blocks zero-crossings
        var meanAcc = 0L
        var i = 0
        while (i + 1 < length) {
            val low = bytes[i].toInt() and 0xFF
            val high = bytes[i + 1].toInt()
            val sample = (high shl 8) or low
            meanAcc += sample
            i += 2
        }
        val dcOffset = (meanAcc / sampleCount.coerceAtLeast(1)).toInt()

        // Pass 2: Compute zero-mean RMS, peak, and zero-crossing rate (ZCR)
        var sumSq = 0.0
        var peak = 0
        var zeroCrossings = 0
        var prevSign = 0

        i = 0
        while (i + 1 < length) {
            val low = bytes[i].toInt() and 0xFF
            val high = bytes[i + 1].toInt()
            val rawSample = ((high shl 8) or low) - dcOffset
            val clamped = rawSample.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

            val absSample = abs(clamped)
            if (absSample > peak) peak = absSample

            val norm = clamped / 32768.0
            sumSq += norm * norm

            val sign = if (clamped >= 0) 1 else -1
            if (prevSign != 0 && sign != prevSign) {
                zeroCrossings++
            }
            prevSign = sign
            i += 2
        }

        val rawRms = sqrt(sumSq / sampleCount.coerceAtLeast(1)).toFloat()
        val zcr = zeroCrossings.toFloat() / (sampleCount - 1).coerceAtLeast(1).toFloat()

        // Dual-feature speech classification: energy above adaptive floor + speech-band ZCR
        val snrThreshold = maxOf(MIN_SPEECH_RMS, noiseFloorRms * SNR_MULTIPLIER)
        val strongSnrThreshold = maxOf(MIN_SPEECH_RMS * 1.45f, noiseFloorRms * 2.85f)
        val inSpeechZcrBand = zcr in MIN_SPEECH_ZCR..MAX_SPEECH_ZCR
        val isStrongSpeech = rawRms >= strongSnrThreshold && zcr <= 0.65f
        val isModerateSpeech = rawRms >= snrThreshold && inSpeechZcrBand
        val isSpeechFrame = isStrongSpeech || isModerateSpeech

        if (!isSpeechFrame && rawRms > 0f) {
            val alpha = if (rawRms < noiseFloorRms) 0.08f else 0.03f
            noiseFloorRms = (noiseFloorRms * (1f - alpha) + rawRms * alpha)
                .coerceIn(MIN_NOISE_FLOOR, MAX_NOISE_FLOOR)
        }

        // Smooth sample-by-sample AGC envelope (also removes DC offset cleanly for Vosk)
        val targetGain = when {
            peak > 20000 -> 1.0f
            (isSpeechFrame || speechActive) && peak in 250..12500 ->
                (15500f / peak.toFloat()).coerceIn(1.0f, MAX_AGC_GAIN)
            else -> 1.0f
        }

        var gain = smoothedGain
        val step = 0.0025f
        if (dcOffset != 0 || gain > 1.02f || targetGain > 1.02f) {
            var idx = 0
            while (idx + 1 < length) {
                gain += (targetGain - gain) * step
                val low = bytes[idx].toInt() and 0xFF
                val high = bytes[idx + 1].toInt()
                val centered = ((high shl 8) or low) - dcOffset
                val scaled = (centered * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                bytes[idx] = (scaled and 0xFF).toByte()
                bytes[idx + 1] = ((scaled shr 8) and 0xFF).toByte()
                idx += 2
            }
        } else {
            gain = 1.0f
        }
        smoothedGain = gain

        var justEnteredSpeech = false
        if (isSpeechFrame) {
            speechFramesConsecutive++
            hangoverRemainingMs = HANGOVER_MS
            if (!speechActive && (isStrongSpeech || speechFramesConsecutive >= 2)) {
                speechActive = true
                justEnteredSpeech = true
            }
        } else {
            speechFramesConsecutive = 0
            if (speechActive) {
                hangoverRemainingMs = (hangoverRemainingMs - frameDurationMs).coerceAtLeast(0L)
                if (hangoverRemainingMs == 0L) {
                    speechActive = false
                }
            }
        }

        if (!speechActive) {
            if (preRollQueue.size >= preRollCapacityFrames) {
                preRollQueue.removeFirst()
            }
            preRollQueue.addLast(bytes.copyOf(length))
        }

        val displayAmp = if (isSpeechFrame || speechActive) {
            (rawRms * 6.5f).coerceIn(0.08f, 1f)
        } else {
            (rawRms * 2.2f).coerceIn(0f, 0.14f)
        }

        return FrameDecision(
            isSpeechFrame = isSpeechFrame,
            isSpeechActive = speechActive,
            justEnteredSpeech = justEnteredSpeech,
            rawRms = rawRms,
            zcr = zcr,
            displayAmplitude = displayAmp,
            peak = peak,
            noiseFloorRms = noiseFloorRms
        )
    }

    /**
     * Drains all buffered pre-roll frames prior to the frame that triggered speech onset.
     */
    fun drainPreRollExcludingLatest(): List<ByteArray> {
        if (preRollQueue.isEmpty()) return emptyList()
        val copy = preRollQueue.toList()
        preRollQueue.clear()
        return copy
    }

    companion object {
        private const val DEFAULT_PRE_ROLL_FRAMES = 4 // ~512 ms at 4096 bytes / 16kHz
        private const val INITIAL_NOISE_FLOOR = 0.009f
        private const val MIN_NOISE_FLOOR = 0.003f
        private const val MAX_NOISE_FLOOR = 0.032f
        private const val MIN_SPEECH_RMS = 0.011f
        private const val SNR_MULTIPLIER = 2.15f
        private const val MIN_SPEECH_ZCR = 0.012f
        private const val MAX_SPEECH_ZCR = 0.55f
        private const val MAX_AGC_GAIN = 2.4f
        private const val HANGOVER_MS = 560L
    }
}
