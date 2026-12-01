package com.example.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.data.local.ChatRepository
import com.example.data.local.LocalModelEntity
import com.example.data.local.SettingsDataStore
import com.example.data.local.UserPreferences
import com.example.model.LlmEngineStatus
import com.example.model.ModelType
import com.example.model.OfflineLlmEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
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
    val ttsManager: OfflineTtsManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var activeJob: Job? = null
    private var recoveryJob: Job? = null
    private var currentPrefs = UserPreferences()
    private var isProcessingTurn = false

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
                beginMicCapture()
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
        startVoiceTurnInternal(allowAutoService = true)
    }

    private fun startVoiceTurnInternal(allowAutoService: Boolean) {
        recoveryJob?.cancel()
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
            scope.launch {
                autoRestoreReadyModels()
                if (speechRecognizer.isModelLoaded.value) {
                    beginMicCapture()
                } else {
                    _pipelineState.value = AssistantPipelineState.Error(
                        "Download an offline Voice Ear in Model Hub to enable offline voice."
                    )
                }
            }
        } else {
            if (llmEngine.status.value is LlmEngineStatus.Unloaded) {
                scope.launch { autoRestoreReadyModels() }
            }
            beginMicCapture()
        }
    }

    private fun beginMicCapture() {
        if (isProcessingTurn || _isPausedInBackground.value) return
        _pipelineState.value = AssistantPipelineState.Listening("")
        speechRecognizer.startListening(
            onPartialResult = { partial ->
                scope.launch {
                    if (!isProcessingTurn && _pipelineState.value is AssistantPipelineState.Listening) {
                        _pipelineState.value = AssistantPipelineState.Listening(partial)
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
                    _pipelineState.value = AssistantPipelineState.Error(message)
                    scheduleBackgroundRecoveryIfNeeded()
                }
            }
        )
    }

    fun stopVoiceTurnAndCommit() {
        val pending = speechRecognizer.stopListening(emitPendingFinal = true)
        if (pending.isNotBlank()) {
            handleRecognizedSpeech(pending)
        } else if (_pipelineState.value is AssistantPipelineState.Listening) {
            _pipelineState.value = AssistantPipelineState.Idle
        }
    }

    fun pauseListening() {
        recoveryJob?.cancel()
        _isPausedInBackground.value = true
        isProcessingTurn = false
        speechRecognizer.stopListening(emitPendingFinal = false)
        ttsManager.stopSpeaking()
        activeJob?.cancel()
        _pipelineState.value = AssistantPipelineState.Idle
    }

    fun stopSpeaking() {
        ttsManager.stopSpeaking()
        if ((_isBackgroundServiceActive.value || currentPrefs.handsFreeContinuous) &&
            !_isPausedInBackground.value
        ) {
            startVoiceTurnInternal(allowAutoService = false)
        } else {
            _pipelineState.value = AssistantPipelineState.Idle
        }
    }

    fun submitTextQuestion(question: String, speakReply: Boolean) {
        val clean = question.trim()
        if (clean.isEmpty()) return
        recoveryJob?.cancel()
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
            _pipelineState.value = AssistantPipelineState.Error(
                "Grant Microphone permission in the app first to run background voice."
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
            startVoiceTurnInternal(allowAutoService = false)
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
                beginMicCapture()
            } else {
                _pipelineState.value = AssistantPipelineState.Idle
            }
            return
        }

        if (_isBackgroundServiceActive.value && currentPrefs.wakeWordInBackground) {
            val wake = currentPrefs.wakePhrase.lowercase()
            val lower = cleaned.lowercase()
            val idx = lower.indexOf(wake)
            if (idx == -1) {
                beginMicCapture()
                return
            }
            cleaned = cleaned.substring(idx + wake.length).trim(' ', ',', '.', ':')
            if (cleaned.isBlank()) {
                _pipelineState.value = AssistantPipelineState.Listening("Listening for your question…")
                beginMicCapture()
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
        activeJob = scope.launch {
            try {
                _pipelineState.value = AssistantPipelineState.Thinking(prompt, "")

                if (llmEngine.status.value !is LlmEngineStatus.Ready) {
                    val readyLlms = repository.getReadyModelsByType(ModelType.LLM.name)
                    val target = readyLlms.firstOrNull { it.id == currentPrefs.activeLlmModelId }
                        ?: readyLlms.firstOrNull()
                    if (target == null) {
                        val noModelMsg = "No offline brain model installed. Open Model Hub to download Qwen2.5 0.5B."
                        _pipelineState.value = AssistantPipelineState.Error(noModelMsg)
                        if (speakReply) {
                            ttsManager.speakOffline(
                                rawText = "No offline brain model is installed yet. Please open Model Hub to download one.",
                                strictOffline = currentPrefs.strictOfflineLock
                            )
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
                        _pipelineState.value = AssistantPipelineState.Error(
                            loadRes.exceptionOrNull()?.message ?: "Failed to load offline model."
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
                        _pipelineState.value = AssistantPipelineState.Thinking(
                            userPrompt = prompt,
                            partialReply = cleanModelReply(replyBuilder.toString())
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
                    _pipelineState.value = AssistantPipelineState.Speaking(finalReply)
                    ttsManager.speakOffline(
                        rawText = finalReply,
                        strictOffline = currentPrefs.strictOfflineLock
                    ) {
                        scope.launch {
                            val shouldAutoResume = !_isPausedInBackground.value &&
                                (currentPrefs.handsFreeContinuous || _isBackgroundServiceActive.value)
                            if (shouldAutoResume) {
                                delay(400)
                                if (!_isPausedInBackground.value && !isProcessingTurn) {
                                    startVoiceTurnInternal(allowAutoService = false)
                                }
                            } else {
                                _pipelineState.value = AssistantPipelineState.Idle
                            }
                        }
                    }
                } else {
                    _pipelineState.value = AssistantPipelineState.Idle
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                isProcessingTurn = false
                _pipelineState.value = AssistantPipelineState.Error(
                    e.message ?: "Offline inference interrupted."
                )
                if (speakReply &&
                    !_isPausedInBackground.value &&
                    (currentPrefs.handsFreeContinuous || _isBackgroundServiceActive.value)
                ) {
                    ttsManager.speakOffline(
                        rawText = "Sorry, offline processing was interrupted. Please ask again.",
                        strictOffline = currentPrefs.strictOfflineLock
                    ) {
                        scheduleBackgroundRecoveryIfNeeded()
                    }
                } else {
                    scheduleBackgroundRecoveryIfNeeded()
                }
            } finally {
                isProcessingTurn = false
            }
        }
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
                startVoiceTurnInternal(allowAutoService = false)
            }
        }
    }
}
