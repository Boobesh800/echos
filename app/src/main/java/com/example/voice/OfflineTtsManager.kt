package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class OfflineTtsManager(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val completionLock = Any()

    private var tts: TextToSpeech? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var startWatchdogJob: Job? = null
    private var watchdogJob: Job? = null
    private var initWatchdogJob: Job? = null
    private val pendingInitCallbacks = mutableListOf<() -> Unit>()

    @Volatile
    private var isInitialized = false

    @Volatile
    private var isInitializing = false

    @Volatile
    private var initStartedElapsedMs = 0L

    @Volatile
    private var speechRate = 1.05f

    @Volatile
    private var speechPitch = 1.0f

    @Volatile
    private var currentUtteranceId: String? = null

    @Volatile
    private var currentSpeakText: String = ""

    @Volatile
    private var currentUsedStrictFlag: Boolean = false

    @Volatile
    private var hasRetriedRelaxedForCurrent: Boolean = false

    @Volatile
    private var hasReboundForCurrent: Boolean = false

    @Volatile
    private var hasOfflineVoiceBound = false

    private val utteranceStarted = AtomicBoolean(false)
    private var onCompleteCallback: (() -> Unit)? = null

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    init {
        initTtsEngine()
    }

    private fun initTtsEngine(onReadyOnce: (() -> Unit)? = null) {
        synchronized(completionLock) {
            if (onReadyOnce != null) {
                pendingInitCallbacks.add(onReadyOnce)
            }
            val stuckInitializing = isInitializing &&
                (SystemClock.elapsedRealtime() - initStartedElapsedMs > INIT_TIMEOUT_MS)
            if (isInitializing && !stuckInitializing) {
                return
            }
            isInitializing = true
            initStartedElapsedMs = SystemClock.elapsedRealtime()
        }

        initWatchdogJob?.cancel()
        initWatchdogJob = scope.launch {
            delay(INIT_TIMEOUT_MS)
            val shouldFlush = synchronized(completionLock) {
                if (isInitializing) {
                    isInitializing = false
                    isInitialized = false
                    _isReady.value = false
                    true
                } else {
                    false
                }
            }
            if (shouldFlush) {
                Log.w(TAG, "TextToSpeech init timed out after ${INIT_TIMEOUT_MS}ms; flushing waiters")
                flushInitCallbacks()
            }
        }

        try {
            tts?.shutdown()
        } catch (_: Throwable) {
        }
        tts = TextToSpeech(appContext) { status ->
            initWatchdogJob?.cancel()
            isInitializing = false
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts
                if (engine == null) {
                    flushInitCallbacks()
                    return@TextToSpeech
                }
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                configureEnglishVoice(engine, preferOffline = true)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (utteranceId == currentUtteranceId) {
                            utteranceStarted.set(true)
                            startWatchdogJob?.cancel()
                            _isSpeaking.value = true
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == currentUtteranceId || currentUtteranceId == null) {
                            finishCurrentUtterance()
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        handleUtteranceError(utteranceId, -1)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        handleUtteranceError(utteranceId, errorCode)
                    }
                })
                isInitialized = true
                _isReady.value = true
                flushInitCallbacks()
            } else {
                Log.w(TAG, "TextToSpeech init failed with status $status")
                isInitialized = false
                _isReady.value = false
                flushInitCallbacks()
            }
        }
    }

    private fun flushInitCallbacks() {
        val callbacks: List<() -> Unit>
        synchronized(completionLock) {
            callbacks = pendingInitCallbacks.toList()
            pendingInitCallbacks.clear()
        }
        callbacks.forEach { cb ->
            runCatching { cb.invoke() }
        }
    }

    private fun handleUtteranceError(utteranceId: String?, errorCode: Int) {
        Log.w(TAG, "TTS utterance error code=$errorCode")
        if (utteranceId != null && utteranceId != currentUtteranceId) return

        val textToRetry = currentSpeakText
        if (currentUsedStrictFlag && !hasRetriedRelaxedForCurrent && textToRetry.isNotBlank()) {
            hasRetriedRelaxedForCurrent = true
            scope.launch {
                val engine = tts
                if (engine != null && isInitialized) {
                    val relaxedParams = Bundle().apply {
                        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                    }
                    val retryId = UUID.randomUUID().toString()
                    currentUtteranceId = retryId
                    currentUsedStrictFlag = false
                    utteranceStarted.set(false)
                    val retryRes = runCatching {
                        engine.speak(textToRetry, TextToSpeech.QUEUE_FLUSH, relaxedParams, retryId)
                    }.getOrDefault(TextToSpeech.ERROR)
                    if (retryRes == TextToSpeech.SUCCESS) {
                        scheduleWatchdogs(retryId, textToRetry)
                        return@launch
                    }
                }
                rebindAndSpeakOrFinish(textToRetry)
            }
            return
        }

        if (!hasReboundForCurrent && textToRetry.isNotBlank()) {
            rebindAndSpeakOrFinish(textToRetry)
            return
        }

        finishCurrentUtterance()
    }

    private fun rebindAndSpeakOrFinish(textToRetry: String) {
        if (hasReboundForCurrent) {
            finishCurrentUtterance()
            return
        }
        hasReboundForCurrent = true
        isInitialized = false
        scope.launch {
            initTtsEngine {
                val freshEngine = tts
                if (isInitialized && freshEngine != null && textToRetry.isNotBlank()) {
                    val relaxedParams = Bundle().apply {
                        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                    }
                    val retryId = UUID.randomUUID().toString()
                    currentUtteranceId = retryId
                    currentUsedStrictFlag = false
                    utteranceStarted.set(false)
                    val retryRes = runCatching {
                        freshEngine.speak(textToRetry, TextToSpeech.QUEUE_FLUSH, relaxedParams, retryId)
                    }.getOrDefault(TextToSpeech.ERROR)
                    if (retryRes == TextToSpeech.SUCCESS) {
                        scheduleWatchdogs(retryId, textToRetry)
                        return@initTtsEngine
                    }
                }
                finishCurrentUtterance()
            }
        }
    }

    fun updateSettings(rate: Float, pitch: Float = 1.0f) {
        speechRate = rate.coerceIn(0.6f, 1.8f)
        speechPitch = pitch.coerceIn(0.7f, 1.4f)
        if (isInitialized) {
            tts?.setSpeechRate(speechRate)
            tts?.setPitch(speechPitch)
        }
    }

    fun speakOffline(
        rawText: String,
        strictOffline: Boolean = true,
        onComplete: () -> Unit = {}
    ) {
        val cleanText = cleanForSpeech(rawText)
        if (cleanText.isBlank()) {
            _isSpeaking.value = false
            onComplete()
            return
        }

        if (!isInitialized || tts == null) {
            Log.w(TAG, "TTS not initialized yet or binder disconnected; rebinding")
            initTtsEngine {
                if (isInitialized && tts != null) {
                    dispatchSpeak(cleanText, strictOffline, onComplete)
                } else {
                    _isSpeaking.value = false
                    onComplete()
                }
            }
            return
        }

        dispatchSpeak(cleanText, strictOffline, onComplete)
    }

    private fun dispatchSpeak(
        cleanText: String,
        strictOffline: Boolean,
        onComplete: () -> Unit
    ) {
        val engine = tts ?: run {
            onComplete()
            return
        }

        synchronized(completionLock) {
            startWatchdogJob?.cancel()
            watchdogJob?.cancel()
            onCompleteCallback = onComplete
            currentSpeakText = cleanText
            hasRetriedRelaxedForCurrent = false
            hasReboundForCurrent = false
            utteranceStarted.set(false)
        }
        requestVoiceAudioFocus()

        configureEnglishVoice(engine, preferOffline = strictOffline)
        engine.setSpeechRate(speechRate)
        engine.setPitch(speechPitch)

        val useStrictParam = strictOffline && hasOfflineVoiceBound
        currentUsedStrictFlag = useStrictParam

        val params = Bundle().apply {
            if (useStrictParam) {
                putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
            }
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }

        val utteranceId = UUID.randomUUID().toString()
        currentUtteranceId = utteranceId
        _isSpeaking.value = true

        val res = try {
            engine.speak(cleanText, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        } catch (e: Throwable) {
            Log.e(TAG, "TTS speak threw exception, rebinding", e)
            TextToSpeech.ERROR
        }

        if (res != TextToSpeech.SUCCESS) {
            Log.w(TAG, "TTS speak returned ERROR ($res), reinitializing TTS binder")
            rebindAndSpeakOrFinish(cleanText)
            return
        }

        scheduleWatchdogs(utteranceId, cleanText)
    }

    private fun scheduleWatchdogs(utteranceId: String, text: String) {
        startWatchdogJob?.cancel()
        watchdogJob?.cancel()

        // If onStart() hasn't fired within 2.5s, the Android TTS binder died silently in background.
        // Rebind TextToSpeech immediately and replay so voice replies never go silent after many turns.
        startWatchdogJob = scope.launch {
            delay(START_WATCHDOG_MS)
            if (currentUtteranceId == utteranceId && !utteranceStarted.get()) {
                Log.w(TAG, "TTS binder hung (no onStart after ${START_WATCHDOG_MS}ms); rebinding TTS")
                rebindAndSpeakOrFinish(text)
            }
        }

        val maxDurationMs = ((text.length * 95L) / speechRate).toLong().coerceIn(6_000L, 50_000L)
        watchdogJob = scope.launch {
            delay(maxDurationMs)
            if (currentUtteranceId == utteranceId) {
                Log.w(TAG, "TTS completion watchdog triggered after ${maxDurationMs}ms; resetting binder")
                isInitialized = false
                try {
                    tts?.stop()
                } catch (_: Throwable) {
                }
                finishCurrentUtterance()
            }
        }
    }

    private fun finishCurrentUtterance() {
        val cb: (() -> Unit)?
        synchronized(completionLock) {
            startWatchdogJob?.cancel()
            startWatchdogJob = null
            watchdogJob?.cancel()
            watchdogJob = null
            currentUtteranceId = null
            currentSpeakText = ""
            currentUsedStrictFlag = false
            utteranceStarted.set(false)
            cb = onCompleteCallback
            onCompleteCallback = null
        }
        _isSpeaking.value = false
        abandonVoiceAudioFocus()
        if (cb != null) {
            scope.launch { cb.invoke() }
        }
    }

    private fun configureEnglishVoice(
        engine: TextToSpeech,
        preferOffline: Boolean
    ) {
        val preferredLocales = listOf(Locale.US, Locale.UK, Locale.getDefault())
        var chosenLocale: Locale? = null
        for (loc in preferredLocales) {
            val avail = engine.isLanguageAvailable(loc)
            if (avail >= TextToSpeech.LANG_AVAILABLE) {
                engine.language = loc
                chosenLocale = loc
                break
            }
        }
        if (chosenLocale == null) {
            engine.language = Locale.getDefault()
            chosenLocale = Locale.getDefault()
        }

        hasOfflineVoiceBound = false
        runCatching {
            val voices = engine.voices ?: return@runCatching
            val targetLang = chosenLocale.language
            val offlineMatch = voices.firstOrNull { voice ->
                !voice.isNetworkConnectionRequired &&
                    voice.locale.language == targetLang &&
                    (chosenLocale.country.isBlank() || voice.locale.country == chosenLocale.country)
            } ?: voices.firstOrNull { voice ->
                !voice.isNetworkConnectionRequired && voice.locale.language == targetLang
            }

            if (offlineMatch != null) {
                engine.voice = offlineMatch
                hasOfflineVoiceBound = true
            } else if (!preferOffline) {
                val anyMatch = voices.firstOrNull { it.locale.language == targetLang }
                if (anyMatch != null) engine.voice = anyMatch
            }
        }
    }

    private fun requestVoiceAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = audioFocusRequest ?: AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                ).setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                ).setAcceptsDelayedFocusGain(false).build().also { audioFocusRequest = it }
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (_: Throwable) {
        }
    }

    private fun abandonVoiceAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(null)
            }
        } catch (_: Throwable) {
        }
    }

    fun stopSpeaking() {
        synchronized(completionLock) {
            startWatchdogJob?.cancel()
            startWatchdogJob = null
            watchdogJob?.cancel()
            watchdogJob = null
            currentUtteranceId = null
            currentSpeakText = ""
            currentUsedStrictFlag = false
            utteranceStarted.set(false)
            onCompleteCallback = null
        }
        _isSpeaking.value = false
        abandonVoiceAudioFocus()
        try {
            tts?.stop()
        } catch (_: Throwable) {
        }
    }

    fun shutdown() {
        stopSpeaking()
        try {
            tts?.shutdown()
        } catch (_: Throwable) {
        }
        tts = null
        isInitialized = false
        _isReady.value = false
    }

    private fun cleanForSpeech(text: String): String {
        return text
            .replace(Regex("```[\\s\\S]*?```"), " code block omitted ")
            .replace(Regex("[*_`#>~|]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    companion object {
        private const val TAG = "OfflineTtsManager"
        private const val START_WATCHDOG_MS = 2500L
        private const val INIT_TIMEOUT_MS = 4500L
    }
}
