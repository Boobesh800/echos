package com.example.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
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

class OfflineSpeechRecognizer(private val context: Context) {

    private var voskModel: Model? = null
    private var loadedModelPath: String? = null
    private var recognizer: Recognizer? = null
    private var audioRecord: AudioRecord? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var automaticGainControl: AutomaticGainControl? = null
    private var acousticEchoCanceler: AcousticEchoCanceler? = null
    private var captureThread: Thread? = null

    private val vad = VoiceActivityDetector()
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
        attachHardwareAudioEffects(record.audioSessionId)
        vad.resetSession()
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
            var lastAcousticSpeechMs = System.currentTimeMillis()
            var lastPartialChangeMs = System.currentTimeMillis()
            var firstSpeechMs = 0L
            var vadSegmentStartMs = 0L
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
                        val now = System.currentTimeMillis()

                        val decision = vad.processFrame(
                            bytes = buffer,
                            length = readBytes,
                            sampleRate = SAMPLE_RATE
                        )

                        if (decision.peak == 0) {
                            zeroFrameCount++
                            if (zeroFrameCount >= ZERO_FRAME_REOPEN_THRESHOLD) {
                                zeroFrameCount = 0
                                if (reopenAttempts < 3) {
                                    reopenAttempts++
                                    Log.w(TAG, "Microphone produced zero-audio frames, reconnecting ($reopenAttempts)")
                                    val reopened = attemptReopen(bufferSize)
                                    if (reopened != null) {
                                        activeRecord = reopened
                                        vad.resetUtterance()
                                        continue
                                    }
                                }
                            }
                        } else {
                            zeroFrameCount = 0
                            reopenAttempts = 0
                        }

                        _amplitude.value = decision.displayAmplitude
                        if (decision.isSpeechFrame) {
                            lastAcousticSpeechMs = now
                        }

                        if (decision.justEnteredSpeech) {
                            if (vadSegmentStartMs == 0L) {
                                vadSegmentStartMs = now
                            }
                            // Flush circular pre-roll ring buffer so the opening syllables reach Vosk intact
                            val preRollFrames = vad.drainPreRollExcludingLatest()
                            for (preFrame in preRollFrames) {
                                if (!isCapturing.get()) break
                                localRecognizer.acceptWaveForm(preFrame, preFrame.size)
                            }
                        }

                        // Feed audio to Vosk during speech + hangover + trailing endpoint silence
                        val shouldDecode = decision.isSpeechActive ||
                            decision.isSpeechFrame ||
                            vadSegmentStartMs > 0L ||
                            activeTranscript.isNotBlank()

                        if (shouldDecode) {
                            val accepted = localRecognizer.acceptWaveForm(buffer, readBytes)
                            if (accepted) {
                                val resultText = parseJsonField(localRecognizer.result, "text")
                                val finalized = resultText.ifBlank { activeTranscript }.trim()
                                if (finalized.isNotBlank() && isMeaningfulUtterance(finalized) &&
                                    turnEmitted.compareAndSet(false, true)
                                ) {
                                    activeTranscript = ""
                                    latestPartial = ""
                                    firstSpeechMs = 0L
                                    vadSegmentStartMs = 0L
                                    vad.resetUtterance()
                                    onFinalResult(finalized)
                                    break
                                } else {
                                    activeTranscript = ""
                                    latestPartial = ""
                                    firstSpeechMs = 0L
                                    vadSegmentStartMs = 0L
                                    vad.resetUtterance()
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

                                val acousticSilence = now - lastAcousticSpeechMs
                                if (activeTranscript.isNotBlank() && firstSpeechMs > 0L) {
                                    val partialIdle = now - lastPartialChangeMs
                                    val utteranceDuration = now - firstSpeechMs
                                    val shouldEndpoint =
                                        (acousticSilence >= SILENCE_ENDPOINT_MS && utteranceDuration >= MIN_UTTERANCE_MS) ||
                                            (partialIdle >= PARTIAL_STALL_ENDPOINT_MS && utteranceDuration >= MIN_UTTERANCE_MS) ||
                                            utteranceDuration >= MAX_UTTERANCE_MS

                                    if (shouldEndpoint) {
                                        val finalized = parseJsonField(localRecognizer.finalResult, "text")
                                            .ifBlank { activeTranscript }
                                            .trim()
                                        if (finalized.isNotBlank() && isMeaningfulUtterance(finalized) &&
                                            turnEmitted.compareAndSet(false, true)
                                        ) {
                                            activeTranscript = ""
                                            latestPartial = ""
                                            firstSpeechMs = 0L
                                            vadSegmentStartMs = 0L
                                            vad.resetUtterance()
                                            onFinalResult(finalized)
                                            break
                                        } else {
                                            // Noise false-positive with no real words: reset seamlessly without dropping mic
                                            localRecognizer.reset()
                                            activeTranscript = ""
                                            latestPartial = ""
                                            firstSpeechMs = 0L
                                            vadSegmentStartMs = 0L
                                            vad.resetUtterance()
                                        }
                                    }
                                } else if (vadSegmentStartMs > 0L && !decision.isSpeechActive &&
                                    acousticSilence >= SILENCE_ENDPOINT_MS
                                ) {
                                    // Speech energy happened without partial words yet: flush Vosk final or clear cleanly
                                    val flushed = parseJsonField(localRecognizer.finalResult, "text").trim()
                                    if (flushed.isNotBlank() && isMeaningfulUtterance(flushed) &&
                                        turnEmitted.compareAndSet(false, true)
                                    ) {
                                        vadSegmentStartMs = 0L
                                        vad.resetUtterance()
                                        onFinalResult(flushed)
                                        break
                                    } else {
                                        localRecognizer.reset()
                                        vadSegmentStartMs = 0L
                                        vad.resetUtterance()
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
                                    vad.resetUtterance()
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

    private fun isMeaningfulUtterance(text: String): Boolean {
        val normalized = text.trim()
        if (normalized.length < 2) return false
        return normalized.any { it.isLetterOrDigit() }
    }

    private fun attachHardwareAudioEffects(audioSessionId: Int) {
        releaseAudioEffects()
        try {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "NoiseSuppressor unavailable: ${t.message}")
        }
        try {
            if (AutomaticGainControl.isAvailable()) {
                automaticGainControl = AutomaticGainControl.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "AutomaticGainControl unavailable: ${t.message}")
        }
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                acousticEchoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply {
                    enabled = true
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "AcousticEchoCanceler unavailable: ${t.message}")
        }
    }

    private fun releaseAudioEffects() {
        try {
            noiseSuppressor?.release()
        } catch (_: Throwable) {
        }
        noiseSuppressor = null
        try {
            automaticGainControl?.release()
        } catch (_: Throwable) {
        }
        automaticGainControl = null
        try {
            acousticEchoCanceler?.release()
        } catch (_: Throwable) {
        }
        acousticEchoCanceler = null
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
            attachHardwareAudioEffects(reopened.audioSessionId)
            reopened.startRecording()
            reopened
        } catch (_: Throwable) {
            releaseAudioEffects()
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
        vad.resetUtterance()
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
        releaseAudioEffects()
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
        private const val SILENCE_ENDPOINT_MS = 1300L
        private const val PARTIAL_STALL_ENDPOINT_MS = 1800L
        private const val MIN_UTTERANCE_MS = 320L
        private const val MAX_UTTERANCE_MS = 15_000L
        private const val ZERO_FRAME_REOPEN_THRESHOLD = 28
    }
}
