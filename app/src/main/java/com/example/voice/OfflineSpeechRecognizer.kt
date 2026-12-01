package com.example.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt

class OfflineSpeechRecognizer(private val context: Context) {

    private var voskModel: Model? = null
    private var loadedModelPath: String? = null
    private var recognizer: Recognizer? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null

    private val isCapturing = AtomicBoolean(false)
    private val turnEmitted = AtomicBoolean(false)

    @Volatile
    private var latestPartial: String = ""

    private val _isModelLoaded = MutableStateFlow(false)
    val isModelLoaded: StateFlow<Boolean> = _isModelLoaded.asStateFlow()

    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    suspend fun loadModel(modelDirPath: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (voskModel != null && loadedModelPath == modelDirPath) {
            return@withContext Result.success(Unit)
        }
        val dir = File(modelDirPath)
        if (!dir.exists() || !dir.isDirectory) {
            return@withContext Result.failure(
                IllegalStateException("Offline voice model not found. Download a speech-to-text model in Model Hub.")
            )
        }
        runCatching {
            releaseModel()
            val model = Model(dir.absolutePath)
            voskModel = model
            loadedModelPath = modelDirPath
            _isModelLoaded.value = true
        }.onFailure {
            _isModelLoaded.value = false
            Log.e(TAG, "Failed to load Vosk model at $modelDirPath", it)
        }
    }

    fun startListening(
        onPartialResult: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (isCapturing.get()) {
            stopListening(emitPendingFinal = false)
        }

        val model = voskModel
        if (model == null) {
            onError("Offline speech-to-text model is not loaded. Download one in Model Hub.")
            return
        }

        val micGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            onError("Microphone permission is required for offline voice capture.")
            return
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf == AudioRecord.ERROR || minBuf == AudioRecord.ERROR_BAD_VALUE) {
            onError("Microphone hardware is unavailable on this device.")
            return
        }

        val localRecognizer = try {
            Recognizer(model, SAMPLE_RATE.toFloat()).also { recognizer = it }
        } catch (e: Throwable) {
            onError("Could not initialize speech recognizer: ${e.message}")
            return
        }

        val bufferSize = (minBuf * 3).coerceAtLeast(BUFFER_SIZE_BYTES * 3)
        val record = openBestAudioRecordWithRetry(bufferSize)
        if (record == null) {
            try {
                localRecognizer.close()
            } catch (_: Throwable) {
            }
            recognizer = null
            onError("Microphone temporarily busy. Retrying...")
            return
        }

        audioRecord = record
        latestPartial = ""
        turnEmitted.set(false)
        isCapturing.set(true)

        try {
            record.startRecording()
        } catch (e: Throwable) {
            releaseAudioResources()
            try {
                localRecognizer.close()
            } catch (_: Throwable) {
            }
            recognizer = null
            isCapturing.set(false)
            onError("Could not start microphone recording: ${e.message}")
            return
        }

        captureThread = thread(start = true, name = "EchoVault-Mic") {
            val buffer = ByteArray(BUFFER_SIZE_BYTES)
            var activeTranscript = ""
            var noiseFloorRms = INITIAL_NOISE_FLOOR
            var smoothedGain = 1.0f
            var lastAcousticSpeechMs = System.currentTimeMillis()
            var lastPartialChangeMs = System.currentTimeMillis()
            var firstSpeechMs = 0L
            var consecutiveErrors = 0
            var zeroFrameCount = 0
            var reopenAttempts = 0
            var activeRecord: AudioRecord = record

            try {
                while (isCapturing.get()) {
                    val readBytes = try {
                        activeRecord.read(buffer, 0, buffer.size)
                    } catch (_: Throwable) {
                        -1
                    }

                    if (readBytes > 0 && isCapturing.get()) {
                        consecutiveErrors = 0

                        val stats = processContinuousPcm(
                            bytes = buffer,
                            length = readBytes,
                            noiseFloorRms = noiseFloorRms,
                            currentGain = smoothedGain
                        )
                        smoothedGain = stats.nextGain

                        if (stats.peak == 0) {
                            zeroFrameCount++
                            if (zeroFrameCount >= ZERO_FRAME_REOPEN_THRESHOLD) {
                                zeroFrameCount = 0
                                if (reopenAttempts < 3) {
                                    reopenAttempts++
                                    Log.w(TAG, "Microphone produced zero-audio frames, reconnecting ($reopenAttempts)")
                                    val reopened = attemptReopen(bufferSize)
                                    if (reopened != null) {
                                        activeRecord = reopened
                                        continue
                                    }
                                }
                            }
                        } else {
                            zeroFrameCount = 0
                            reopenAttempts = 0
                        }

                        if (activeTranscript.isBlank() && stats.rawRms > 0f && stats.rawRms < 0.06f) {
                            noiseFloorRms = (noiseFloorRms * 0.94f + stats.rawRms * 0.06f)
                                .coerceIn(0.005f, 0.035f)
                        }

                        _amplitude.value = stats.displayAmplitude
                        val now = System.currentTimeMillis()
                        val adaptiveSpeechThreshold = maxOf(MIN_SPEECH_RMS, noiseFloorRms * 2.0f)
                        if (stats.rawRms >= adaptiveSpeechThreshold) {
                            lastAcousticSpeechMs = now
                        }

                        val accepted = localRecognizer.acceptWaveForm(buffer, readBytes)
                        if (accepted) {
                            val resultText = parseJsonField(localRecognizer.result, "text")
                            val finalized = resultText.ifBlank { activeTranscript }
                            if (finalized.isNotBlank() && turnEmitted.compareAndSet(false, true)) {
                                activeTranscript = ""
                                latestPartial = ""
                                onFinalResult(finalized)
                                break
                            } else {
                                activeTranscript = ""
                                latestPartial = ""
                                firstSpeechMs = 0L
                            }
                        } else {
                            val partial = parseJsonField(localRecognizer.partialResult, "partial")
                            if (partial.isNotBlank()) {
                                if (activeTranscript.isBlank()) {
                                    firstSpeechMs = now
                                    lastAcousticSpeechMs = now
                                    lastPartialChangeMs = now
                                }
                                if (partial != activeTranscript) {
                                    activeTranscript = partial
                                    latestPartial = partial
                                    lastPartialChangeMs = now
                                    onPartialResult(partial)
                                }
                            }

                            if (activeTranscript.isNotBlank() && firstSpeechMs > 0L) {
                                val acousticSilence = now - lastAcousticSpeechMs
                                val partialIdle = now - lastPartialChangeMs
                                val utteranceDuration = now - firstSpeechMs
                                val shouldEndpoint =
                                    (acousticSilence >= SILENCE_ENDPOINT_MS && utteranceDuration >= MIN_UTTERANCE_MS) ||
                                        (partialIdle >= PARTIAL_STALL_ENDPOINT_MS && utteranceDuration >= MIN_UTTERANCE_MS) ||
                                        utteranceDuration >= MAX_UTTERANCE_MS

                                if (shouldEndpoint) {
                                    val finalized = parseJsonField(localRecognizer.finalResult, "text")
                                        .ifBlank { activeTranscript }
                                    if (finalized.isNotBlank() && turnEmitted.compareAndSet(false, true)) {
                                        activeTranscript = ""
                                        latestPartial = ""
                                        onFinalResult(finalized)
                                        break
                                    }
                                }
                            }
                        }
                    } else if (isCapturing.get()) {
                        consecutiveErrors++
                        if (readBytes < 0 || consecutiveErrors > 12) {
                            if (reopenAttempts < 3) {
                                reopenAttempts++
                                Log.w(TAG, "AudioRecord stalled (read=$readBytes), reconnecting attempt $reopenAttempts")
                                val reopened = attemptReopen(bufferSize)
                                if (reopened != null) {
                                    activeRecord = reopened
                                    consecutiveErrors = 0
                                    continue
                                }
                            }
                            onError("Microphone stream interrupted. Tap Mic to resume.")
                            break
                        }
                    }
                }
            } finally {
                isCapturing.set(false)
                _amplitude.value = 0f
                releaseAudioResources()
                if (recognizer === localRecognizer) {
                    try {
                        localRecognizer.close()
                    } catch (_: Throwable) {
                    }
                    recognizer = null
                }
                if (captureThread === Thread.currentThread()) {
                    captureThread = null
                }
            }
        }
    }

    private fun openBestAudioRecordWithRetry(bufferSize: Int): AudioRecord? {
        val backoffMs = longArrayOf(0L, 250L, 500L)
        for (delayMs in backoffMs) {
            if (delayMs > 0L) {
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    return null
                }
            }
            openBestAudioRecord(bufferSize)?.let { return it }
        }
        return null
    }

    private fun attemptReopen(bufferSize: Int): AudioRecord? {
        releaseAudioResources()
        try {
            Thread.sleep(300)
        } catch (_: InterruptedException) {
            return null
        }
        if (!isCapturing.get()) return null
        val reopened = openBestAudioRecord(bufferSize) ?: return null
        return try {
            audioRecord = reopened
            reopened.startRecording()
            reopened
        } catch (_: Throwable) {
            try {
                reopened.release()
            } catch (_: Throwable) {
            }
            audioRecord = null
            null
        }
    }

    fun stopListening(emitPendingFinal: Boolean = false): String {
        val wasCapturing = isCapturing.compareAndSet(true, false)
        val currentThread = Thread.currentThread()
        val micThread = captureThread
        if (micThread != null && micThread !== currentThread) {
            try {
                micThread.join(600)
            } catch (_: InterruptedException) {
                currentThread.interrupt()
            }
        }
        if (micThread !== currentThread) {
            captureThread = null
        }

        releaseAudioResources()
        _amplitude.value = 0f

        val finalText = if (emitPendingFinal && !turnEmitted.get()) {
            val voskFinal = parseJsonField(recognizer?.finalResult, "text")
            voskFinal.ifBlank { latestPartial }
        } else {
            ""
        }

        if (wasCapturing || micThread === null) {
            try {
                recognizer?.close()
            } catch (_: Throwable) {
            }
            recognizer = null
        }
        latestPartial = ""
        return finalText
    }

    fun releaseModel() {
        stopListening(emitPendingFinal = false)
        try {
            voskModel?.close()
        } catch (_: Throwable) {
        }
        voskModel = null
        loadedModelPath = null
        _isModelLoaded.value = false
    }

    private fun openBestAudioRecord(bufferSize: Int): AudioRecord? {
        // VOICE_RECOGNITION delivers cleaner un-compressed 16kHz PCM tuned for speech recognition;
        // MIC acts as fallback if a device lacks a dedicated recognition route.
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (source in sources) {
            try {
                val rec = AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    return rec
                }
                rec.release()
            } catch (_: SecurityException) {
                return null
            } catch (e: Throwable) {
                Log.w(TAG, "AudioSource $source failed", e)
            }
        }
        return null
    }

    private fun releaseAudioResources() {
        try {
            audioRecord?.stop()
        } catch (_: IllegalStateException) {
        } catch (_: Throwable) {
        }
        try {
            audioRecord?.release()
        } catch (_: Throwable) {
        }
        audioRecord = null
    }

    private data class PcmStats(
        val rawRms: Float,
        val displayAmplitude: Float,
        val peak: Int,
        val nextGain: Float
    )

    private fun processContinuousPcm(
        bytes: ByteArray,
        length: Int,
        noiseFloorRms: Float,
        currentGain: Float
    ): PcmStats {
        if (length < 2) return PcmStats(0f, 0f, 0, currentGain)
        var sumSq = 0.0
        var peak = 0
        val sampleCount = length / 2

        var i = 0
        while (i + 1 < length) {
            val low = bytes[i].toInt() and 0xFF
            val high = bytes[i + 1].toInt()
            val sample = (high shl 8) or low
            val absSample = abs(sample)
            if (absSample > peak) peak = absSample
            val norm = sample / 32768.0
            sumSq += norm * norm
            i += 2
        }

        val rawRms = sqrt(sumSq / sampleCount.coerceAtLeast(1)).toFloat()

        // Smooth sample-by-sample envelope slewing prevents MFCC-corrupting step discontinuities
        val targetGain = when {
            peak > 18000 -> 1.0f
            rawRms > noiseFloorRms * 1.3f && peak in 300..11000 ->
                (14000f / peak.toFloat()).coerceIn(1.0f, 2.2f)
            else -> 1.0f
        }

        var gain = currentGain
        val step = 0.0025f
        if (gain > 1.02f || targetGain > 1.02f) {
            var idx = 0
            while (idx + 1 < length) {
                gain += (targetGain - gain) * step
                val low = bytes[idx].toInt() and 0xFF
                val high = bytes[idx + 1].toInt()
                val sample = (high shl 8) or low
                val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                bytes[idx] = (scaled and 0xFF).toByte()
                bytes[idx + 1] = ((scaled shr 8) and 0xFF).toByte()
                idx += 2
            }
        } else {
            gain = 1.0f
        }

        return PcmStats(
            rawRms = rawRms,
            displayAmplitude = (rawRms * 5.5f).coerceIn(0f, 1f),
            peak = peak,
            nextGain = gain
        )
    }

    private fun parseJsonField(json: String?, key: String): String {
        if (json.isNullOrBlank()) return ""
        return try {
            JSONObject(json).optString(key, "").trim()
        } catch (_: Throwable) {
            ""
        }
    }

    companion object {
        private const val TAG = "OfflineSpeechRecognizer"
        private const val SAMPLE_RATE = 16000
        private const val BUFFER_SIZE_BYTES = 4096
        private const val INITIAL_NOISE_FLOOR = 0.012f
        private const val MIN_SPEECH_RMS = 0.016f
        private const val SILENCE_ENDPOINT_MS = 1350L
        private const val PARTIAL_STALL_ENDPOINT_MS = 1800L
        private const val MIN_UTTERANCE_MS = 350L
        private const val MAX_UTTERANCE_MS = 15_000L
        private const val ZERO_FRAME_REOPEN_THRESHOLD = 28
    }
}
