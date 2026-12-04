package com.example.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.local.ChatRepository
import com.example.data.local.LocalModelEntity
import com.example.data.local.SettingsDataStore
import com.example.data.local.UserPreferences
import com.example.model.LlmEngineStatus
import com.example.model.ModelType
import com.example.model.OfflineLlmEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface AssistantPipelineState {
    data object Idle : AssistantPipelineState
    data class Listening(val partialTranscript: String) : AssistantPipelineState
    data class Thinking(val userPrompt: String, val partialReply: String) : AssistantPipelineState
    data class Speaking(val replyText: String) : AssistantPipelineState
    data class Error(val message: String) : AssistantPipelineState
}

class VoiceAssistantOrchestrator(
    private val context: Context,
    private val repository: ChatRepository,
    private val settingsStore: SettingsDataStore,
    val llmEngine: OfflineLlmEngine,
    val speechRecognizer: OfflineSpeechRecognizer,
    val ttsManager: OfflineTtsManager,
    private val audioCuePlayer: OfflineAudioCuePlayer = OfflineAudioCuePlayer()
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager

    private var activeJob: Job? = null
    private var recoveryJob: Job? = null
    private var micStartJob: Job? = null
    private var watchdogJob: Job? = null
    private var turnWakeLock: PowerManager.WakeLock? = null
    private var currentPrefs = UserPreferences()

    @Volatile
    private var isProcessingTurn = false

    @Volatile
    private var lastStateTimestampMs = SystemClock.elapsedRealtime()

    private val _pipelineState = MutableStateFlow<AssistantPipelineState>(AssistantPipelineState.Idle)
    val pipelineState: StateFlow<AssistantPipelineState> = _pipelineState.asStateFlow()

    private val _activeConversationId = MutableStateFlow<Long?>(null)
    val activeConversationId: StateFlow<Long?> = _activeConversationId.asStateFlow()

    private val _isBackgroundServiceActive = MutableStateFlow(false)
    val isBackgroundServiceActive: StateFlow<Boolean> = _isBackgroundServiceActive.asStateFlow()

    private val _isPausedInBackground = MutableStateFlow(false)
    val isPausedInBackground: StateFlow<Boolean> = _isPausedInBackground.asStateFlow()

    init {
        scope.launch {
            settingsStore.preferences.collect { prefs ->
                currentPrefs = prefs
                ttsManager.updateSettings(prefs.ttsSpeechRate, prefs.ttsPitch)
            }
        }
        scope.launch {
            autoRestoreReadyModels()
        }
        startPipelineHealthWatchdog()
    }

    private fun updatePipelineState(state: AssistantPipelineState) {
        lastStateTimestampMs = SystemClock.elapsedRealtime()
        _pipelineState.value = state
    }

    private fun startPipelineHealthWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = scope.launch(Dispatchers.Default) {
            while (isActive) {
                delay(WATCHDOG_POLL_MS)
                checkPipelineHealth()
            }
        }
    }

    fun onServiceHeartbeat() {
        scope.launch {
            checkPipelineHealth()
        }
    }

    private fun checkPipelineHealth() {
        val elapsedSinceStateChange = SystemClock.elapsedRealtime() - lastStateTimestampMs
        val state = _pipelineState.value

        val thinkingStalled = (state is AssistantPipelineState.Thinking || isProcessingTurn) &&
            elapsedSinceStateChange > THINKING_STALL_TIMEOUT_MS
        val speakingDropped = state is AssistantPipelineState.Speaking &&
            !ttsManager.isSpeaking.value &&
            elapsedSinceStateChange > SPEAKING_QUIET_STALL_MS
        val speakingStalled = state is AssistantPipelineState.Speaking &&
            elapsedSinceStateChange > SPEAKING_STALL_TIMEOUT_MS

        if (thinkingStalled || speakingDropped || speakingStalled) {
            Log.w(
                TAG,
                "Pipeline watchdog detected stalled state ($state for ${elapsedSinceStateChange}ms); recovering"
            )
            scope.launch {
                activeJob?.cancel()
                activeJob = null
                ttsManager.stopSpeaking()
                releaseTurnWakeLock()
                isProcessingTurn = false
                autoRestoreReadyModels()
                if (!_isPausedInBackground.value &&
                    (_isBackgroundServiceActive.value || currentPrefs.handsFreeContinuous)
                ) {
                    startVoiceTurnInternal(allowAutoService = false, playCue = false)
                } else {
                    updatePipelineState(AssistantPipelineState.Idle)
                }
            }
            return
        }

        // If background service is running and unpaused but pipeline silently stopped in Idle/Error, re-arm
        if (_isBackgroundServiceActive.value &&
            !_isPausedInBackground.value &&
            !isProcessingTurn &&
            (state is AssistantPipelineState.Idle || state is AssistantPipelineState.Error) &&
            elapsedSinceStateChange > IDLE_REARM_MS
        ) {
            Log.i(TAG, "Background voice service heartbeat re-arming listening after $state")
            scope.launch {
                startVoiceTurnInternal(allowAutoService = false, playCue = false)
            }
        }
    }

    suspend fun autoRestoreReadyModels() {
        val prefs = settingsStore.preferences.first()
        val readyLlms = repository.getReadyModelsByType(ModelType.LLM.name)
        val chosenLlm = readyLlms.firstOrNull { it.id == prefs.activeLlmModelId } ?: readyLlms.firstOrNull()
        if (chosenLlm != null) {
            if (prefs.activeLlmModelId != chosenLlm.id) {
                settingsStore.setActiveLlmModelId(chosenLlm.id)
            }
            llmEngine.ensureModelLoaded(
                modelId = chosenLlm.id,
                modelName = chosenLlm.name,
                modelPath = chosenLlm.localPath,
                maxTokens = prefs.maxTokens
            )
        }

        val readyStts = repository.getReadyModelsByType(ModelType.STT.name)
        val chosenStt = readyStts.firstOrNull { it.id == prefs.activeSttModelId } ?: readyStts.firstOrNull()
        if (chosenStt != null) {
            if (prefs.activeSttModelId != chosenStt.id) {
                settingsStore.setActiveSttModelId(chosenStt.id)
            }
            speechRecognizer.loadModel(chosenStt.localPath)
        }
    }

    suspend fun activateModel(model: LocalModelEntity): Result<Unit> {
        return if (model.type == ModelType.LLM.name) {
            settingsStore.setActiveLlmModelId(model.id)
            llmEngine.ensureModelLoaded(
                modelId = model.id,
                modelName = model.name,
                modelPath = model.localPath,
                maxTokens = currentPrefs.maxTokens
            )
        } else {
            val wasListening = _pipelineState.value is AssistantPipelineState.Listening
            if (wasListening) {
                speechRecognizer.stopListening(emitPendingFinal = false)
            }
            settingsStore.setActiveSttModelId(model.id)
            val res = speechRecognizer.loadModel(model.localPath)
            if (res.isSuccess && wasListening) {
                beginMicCapture(playCue = false)
            }
            res
        }
    }

    fun selectConversation(conversationId: Long?) {
        _activeConversationId.value = conversationId
    }

    fun startNewConversation() {
        _activeConversationId.value = null
    }

    fun startVoiceTurn() {
        startVoiceTurnInternal(allowAutoService = true, playCue = true)
    }

    private fun startVoiceTurnInternal(
        allowAutoService: Boolean,
        playCue: Boolean
    ) {
        recoveryJob?.cancel()
        micStartJob?.cancel()
        _isPausedInBackground.value = false
        ttsManager.stopSpeaking()

        if (isProcessingTurn) {
            return
        }

        val hasMicPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        // Auto-promote foreground microphone service when hands-free is active so voice-to-voice
        // continues seamlessly when switching to other apps or turning the screen off.
        if (allowAutoService &&
            hasMicPerm &&
            currentPrefs.handsFreeContinuous &&
            !_isBackgroundServiceActive.value
        ) {
            startScreenOffBackgroundMode()
        }

        if (!speechRecognizer.isModelLoaded.value) {
            micStartJob = scope.launch {
                autoRestoreReadyModels()
                if (speechRecognizer.isModelLoaded.value) {
                    beginMicCapture(playCue = playCue)
                } else {
                    updatePipelineState(
                        AssistantPipelineState.Error(
                            "Download an offline Voice Ear in Model Hub to enable offline voice."
                        )
                    )
                }
            }
        } else {
            if (llmEngine.status.value is LlmEngineStatus.Unloaded) {
                scope.launch { autoRestoreReadyModels() }
            }
            micStartJob = scope.launch {
                beginMicCapture(playCue = playCue)
            }
        }
    }

    private suspend fun beginMicCapture(playCue: Boolean) {
        if (isProcessingTurn || _isPausedInBackground.value) return
        if (playCue && currentPrefs.audioCuesEnabled) {
            audioCuePlayer.playReadyCue()
        }
        if (isProcessingTurn || _isPausedInBackground.value) return

        updatePipelineState(AssistantPipelineState.Listening(""))
        speechRecognizer.startListening(
            onPartialResult = { partial ->
                scope.launch {
                    if (!isProcessingTurn && _pipelineState.value is AssistantPipelineState.Listening) {
                        updatePipelineState(AssistantPipelineState.Listening(partial))
                    }
                }
            },
            onFinalResult = { finalTranscript ->
                scope.launch {
                    handleRecognizedSpeech(finalTranscript)
                }
            },
            onError = { message ->
                scope.launch {
                    updatePipelineState(AssistantPipelineState.Error(message))
                    scheduleBackgroundRecoveryIfNeeded()
                }
            }
        )
    }

    fun stopVoiceTurnAndCommit() {
        micStartJob?.cancel()
        val pending = speechRecognizer.stopListening(emitPendingFinal = true)
        if (pending.isNotBlank()) {
            handleRecognizedSpeech(pending)
        } else if (_pipelineState.value is AssistantPipelineState.Listening) {
            updatePipelineState(AssistantPipelineState.Idle)
        }
    }

    fun pauseListening() {
        recoveryJob?.cancel()
        micStartJob?.cancel()
        _isPausedInBackground.value = true
        isProcessingTurn = false
        speechRecognizer.stopListening(emitPendingFinal = false)
        ttsManager.stopSpeaking()
        activeJob?.cancel()
        releaseTurnWakeLock()
        updatePipelineState(AssistantPipelineState.Idle)
    }

    fun stopSpeaking() {
        ttsManager.stopSpeaking()
        releaseTurnWakeLock()
        if ((_isBackgroundServiceActive.value || currentPrefs.handsFreeContinuous) &&
            !_isPausedInBackground.value
        ) {
            startVoiceTurnInternal(allowAutoService = false, playCue = true)
        } else {
            updatePipelineState(AssistantPipelineState.Idle)
        }
    }

    fun submitTextQuestion(question: String, speakReply: Boolean) {
        val clean = question.trim()
        if (clean.isEmpty()) return
        recoveryJob?.cancel()
        micStartJob?.cancel()
        speechRecognizer.stopListening(emitPendingFinal = false)
        ttsManager.stopSpeaking()
        processUserPrompt(clean, inputMode = "text", speakReply = speakReply)
    }

    fun startScreenOffBackgroundMode() {
        val intent = Intent(context, VoiceAssistantService::class.java).apply {
            action = VoiceAssistantService.ACTION_START
        }
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (_: Throwable) {
            updatePipelineState(
                AssistantPipelineState.Error(
                    "Grant Microphone permission in the app first to run background voice."
                )
            )
        }
    }

    fun stopScreenOffBackgroundMode() {
        val intent = Intent(context, VoiceAssistantService::class.java).apply {
            action = VoiceAssistantService.ACTION_STOP
        }
        context.startService(intent)
    }

    fun onServiceStarted() {
        _isBackgroundServiceActive.value = true
        _isPausedInBackground.value = false
        if (!isProcessingTurn &&
            _pipelineState.value !is AssistantPipelineState.Listening &&
            _pipelineState.value !is AssistantPipelineState.Speaking
        ) {
            startVoiceTurnInternal(allowAutoService = false, playCue = true)
        }
    }

    fun onServiceStopped() {
        _isBackgroundServiceActive.value = false
        _isPausedInBackground.value = false
        pauseListening()
    }

    private fun handleRecognizedSpeech(rawTranscript: String) {
        if (isProcessingTurn) return
        var cleaned = rawTranscript.trim()
        if (cleaned.isBlank()) {
            if ((_isBackgroundServiceActive.value || currentPrefs.handsFreeContinuous) &&
                !_isPausedInBackground.value
            ) {
                micStartJob = scope.launch {
                    beginMicCapture(playCue = false)
                }
            } else {
                updatePipelineState(AssistantPipelineState.Idle)
            }
            return
        }

        if (_isBackgroundServiceActive.value && currentPrefs.wakeWordInBackground) {
            val wake = currentPrefs.wakePhrase.lowercase()
            val lower = cleaned.lowercase()
            val idx = lower.indexOf(wake)
            if (idx == -1) {
                micStartJob = scope.launch {
                    beginMicCapture(playCue = false)
                }
                return
            }
            cleaned = cleaned.substring(idx + wake.length).trim(' ', ',', '.', ':')
            if (cleaned.isBlank()) {
                updatePipelineState(AssistantPipelineState.Listening("Listening for your question…"))
                micStartJob = scope.launch {
                    beginMicCapture(playCue = true)
                }
                return
            }
        }

        speechRecognizer.stopListening(emitPendingFinal = false)
        processUserPrompt(cleaned, inputMode = "voice", speakReply = true)
    }

    private fun processUserPrompt(
        prompt: String,
        inputMode: String,
        speakReply: Boolean
    ) {
        activeJob?.cancel()
        isProcessingTurn = true
        acquireTurnWakeLock()

        activeJob = scope.launch {
            var keepWakeLockForTts = false
            try {
                if (inputMode == "voice" && currentPrefs.audioCuesEnabled) {
                    audioCuePlayer.playCapturedCue()
                }
                updatePipelineState(AssistantPipelineState.Thinking(prompt, ""))

                if (llmEngine.status.value !is LlmEngineStatus.Ready) {
                    val readyLlms = repository.getReadyModelsByType(ModelType.LLM.name)
                    val target = readyLlms.firstOrNull { it.id == currentPrefs.activeLlmModelId }
                        ?: readyLlms.firstOrNull()
                    if (target == null) {
                        val noModelMsg = "No offline brain model installed. Open Model Hub to download Qwen2.5 0.5B."
                        updatePipelineState(AssistantPipelineState.Error(noModelMsg))
                        if (speakReply) {
                            keepWakeLockForTts = true
                            ttsManager.speakOffline(
                                rawText = "No offline brain model is installed yet. Please open Model Hub to download one.",
                                strictOffline = currentPrefs.strictOfflineLock
                            ) {
                                releaseTurnWakeLock()
                            }
                        }
                        return@launch
                    }
                    val loadRes = llmEngine.ensureModelLoaded(
                        modelId = target.id,
                        modelName = target.name,
                        modelPath = target.localPath,
                        maxTokens = currentPrefs.maxTokens
                    )
                    if (loadRes.isFailure) {
                        updatePipelineState(
                            AssistantPipelineState.Error(
                                loadRes.exceptionOrNull()?.message ?: "Failed to load offline model."
                            )
                        )
                        scheduleBackgroundRecoveryIfNeeded()
                        return@launch
                    }
                }

                val modelName = (llmEngine.status.value as? LlmEngineStatus.Ready)?.modelName ?: "Offline Model"
                val convId = repository.ensureConversation(
                    existingId = _activeConversationId.value,
                    firstPrompt = prompt,
                    modelName = modelName
                )
                _activeConversationId.value = convId

                val historyBefore = repository.getRecentHistoryForPrompt(convId, maxTurns = 2)
                repository.appendMessage(
                    conversationId = convId,
                    role = "user",
                    content = prompt,
                    inputMode = inputMode,
                    modelName = modelName
                )

                val replyBuilder = StringBuilder()
                var finalLatency = 0L
                var finalTokens = 0

                llmEngine.generateReplyStream(
                    question = prompt,
                    recentHistory = historyBefore,
                    conciseVoiceMode = currentPrefs.conciseVoiceReplies
                ).collect { chunk ->
                    if (chunk.textDelta.isNotEmpty()) {
                        replyBuilder.append(chunk.textDelta)
                        updatePipelineState(
                            AssistantPipelineState.Thinking(
                                userPrompt = prompt,
                                partialReply = cleanModelReply(replyBuilder.toString())
                            )
                        )
                    }
                    if (chunk.isDone) {
                        finalLatency = chunk.latencyMs
                        finalTokens = chunk.totalTokensEstimate
                    }
                }

                val finalReply = cleanModelReply(replyBuilder.toString())
                    .ifEmpty { "I heard you, but could not generate an offline reply for that question." }

                repository.appendMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = finalReply,
                    inputMode = if (speakReply) "voice" else "text",
                    latencyMs = finalLatency,
                    tokenCount = finalTokens,
                    modelName = modelName
                )

                isProcessingTurn = false

                if (speakReply) {
                    keepWakeLockForTts = true
                    updatePipelineState(AssistantPipelineState.Speaking(finalReply))
                    ttsManager.speakOffline(
                        rawText = finalReply,
                        strictOffline = currentPrefs.strictOfflineLock
                    ) {
                        releaseTurnWakeLock()
                        scope.launch {
                            val shouldAutoResume = !_isPausedInBackground.value &&
                                (currentPrefs.handsFreeContinuous || _isBackgroundServiceActive.value)
                            if (shouldAutoResume) {
                                delay(350)
                                if (!_isPausedInBackground.value && !isProcessingTurn) {
                                    startVoiceTurnInternal(allowAutoService = false, playCue = true)
                                }
                            } else {
                                updatePipelineState(AssistantPipelineState.Idle)
                            }
                        }
                    }
                } else {
                    updatePipelineState(AssistantPipelineState.Idle)
                }
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                isProcessingTurn = false
                updatePipelineState(
                    AssistantPipelineState.Error(
                        e.message ?: "Offline inference interrupted."
                    )
                )
                if (speakReply &&
                    !_isPausedInBackground.value &&
                    (currentPrefs.handsFreeContinuous || _isBackgroundServiceActive.value)
                ) {
                    keepWakeLockForTts = true
                    ttsManager.speakOffline(
                        rawText = "Sorry, offline processing was interrupted. Please ask again.",
                        strictOffline = currentPrefs.strictOfflineLock
                    ) {
                        releaseTurnWakeLock()
                        scheduleBackgroundRecoveryIfNeeded()
                    }
                } else {
                    scheduleBackgroundRecoveryIfNeeded()
                }
            } finally {
                isProcessingTurn = false
                if (!keepWakeLockForTts) {
                    releaseTurnWakeLock()
                }
            }
        }
    }

    private fun acquireTurnWakeLock() {
        try {
            if (turnWakeLock?.isHeld == true) return
            turnWakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "EchoVault::TurnProcessingWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(90_000L)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Turn WakeLock acquire skipped: ${t.message}")
        }
    }

    private fun releaseTurnWakeLock() {
        try {
            if (turnWakeLock?.isHeld == true) {
                turnWakeLock?.release()
            }
        } catch (_: Throwable) {
        }
        turnWakeLock = null
    }

    private fun cleanModelReply(raw: String): String {
        return raw
            .replace("<|im_end|>", "")
            .replace("<|im_start|>assistant", "")
            .replace("<|im_start|>", "")
            .replace("<end_of_turn>", "")
            .replace("<start_of_turn>model", "")
            .trim()
    }

    private fun scheduleBackgroundRecoveryIfNeeded() {
        if ((!_isBackgroundServiceActive.value && !currentPrefs.handsFreeContinuous) ||
            _isPausedInBackground.value
        ) {
            return
        }
        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            delay(1400)
            if ((_isBackgroundServiceActive.value || currentPrefs.handsFreeContinuous) &&
                !_isPausedInBackground.value &&
                !isProcessingTurn
            ) {
                startVoiceTurnInternal(allowAutoService = false, playCue = false)
            }
        }
    }

    companion object {
        private const val TAG = "VoiceOrchestrator"
        private const val WATCHDOG_POLL_MS = 10_000L
        private const val THINKING_STALL_TIMEOUT_MS = 75_000L
        private const val SPEAKING_QUIET_STALL_MS = 5_000L
        private const val SPEAKING_STALL_TIMEOUT_MS = 95_000L
        private const val IDLE_REARM_MS = 12_000L
    }
}
