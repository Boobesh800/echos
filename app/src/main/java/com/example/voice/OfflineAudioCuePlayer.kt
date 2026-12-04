package com.example.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.sin

/**
 * Generates short, crisp, zero-asset synthesized acoustic chimes locally on-device
 * to confirm when offline listening starts and when spoken speech finishes capturing.
 */
class OfflineAudioCuePlayer {

    suspend fun playReadyCue() = withContext(Dispatchers.IO) {
        playToneSequence(
            frequenciesHz = floatArrayOf(523.25f, 659.25f), // Soft C5 -> E5 chime
            noteDurationMs = 58,
            gapMs = 14,
            amplitude = 0.14f
        )
        // Brief acoustic guard so the microphone never picks up its own ready chime
        delay(130L)
    }

    suspend fun playCapturedCue() = withContext(Dispatchers.IO) {
        playToneSequence(
            frequenciesHz = floatArrayOf(783.99f), // Subtle G5 confirmation blip
            noteDurationMs = 65,
            gapMs = 0,
            amplitude = 0.12f
        )
    }

    private fun playToneSequence(
        frequenciesHz: FloatArray,
        noteDurationMs: Int,
        gapMs: Int,
        amplitude: Float
    ) {
        val sampleRate = 16000
        val noteSamples = (sampleRate * noteDurationMs) / 1000
        val gapSamples = (sampleRate * gapMs) / 1000
        val totalSamples = frequenciesHz.size * noteSamples + (frequenciesHz.size - 1).coerceAtLeast(0) * gapSamples
        if (totalSamples <= 0) return

        val pcm = ShortArray(totalSamples)
        var cursor = 0
        frequenciesHz.forEachIndexed { idx, freq ->
            val fadeSamples = (noteSamples / 5).coerceAtLeast(1)
            for (i in 0 until noteSamples) {
                val env = when {
                    i < fadeSamples -> i.toFloat() / fadeSamples.toFloat()
                    i > noteSamples - fadeSamples -> (noteSamples - i).toFloat() / fadeSamples.toFloat()
                    else -> 1.0f
                }
                val sampleVal = sin(2.0 * PI * freq * i / sampleRate) * amplitude * env * Short.MAX_VALUE
                pcm[cursor++] = sampleVal.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            if (idx < frequenciesHz.lastIndex && gapSamples > 0) {
                cursor += gapSamples
            }
        }

        var track: AudioTrack? = null
        try {
            val minBufBytes = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(pcm.size * 2)

            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBufBytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            if (track.state == AudioTrack.STATE_INITIALIZED) {
                track.write(pcm, 0, pcm.size)
                track.play()
                val sleepMs = ((totalSamples * 1000L) / sampleRate) + 25L
                Thread.sleep(sleepMs)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Audio cue playback skipped: ${t.message}")
        } finally {
            try {
                track?.stop()
            } catch (_: Throwable) {
            }
            try {
                track?.release()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        private const val TAG = "OfflineAudioCuePlayer"
    }
}
