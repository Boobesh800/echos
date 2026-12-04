package com.example.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.EchoVaultApp
import com.example.data.local.ConversationEntity
import com.example.data.local.LocalModelEntity
import com.example.data.local.MessageEntity
import com.example.data.local.UserPreferences
import com.example.model.CatalogModel
import com.example.model.DownloadProgress
import com.example.model.LlmEngineStatus
import com.example.model.ModelCatalog
import com.example.model.ModelType
import com.example.voice.AssistantPipelineState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class StorageFootprint(
    val modelsBytesUsed: Long = 0L,
    val availableBytesOnDevice: Long = 0L,
    val totalMessageCount: Int = 0
)

data class EchoVaultUiState(
    val prefs: UserPreferences = UserPreferences(),
    val conversations: List<ConversationEntity> = emptyList(),
    val activeConversationId: Long? = null,
    val activeMessages: List<MessageEntity> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<MessageEntity> = emptyList(),
    val downloadedModels: List<LocalModelEntity> = emptyList(),
    val downloads: Map<String, DownloadProgress> = emptyMap(),
    val llmStatus: LlmEngineStatus = LlmEngineStatus.Unloaded,
    val isSttModelLoaded: Boolean = false,
    val pipelineState: AssistantPipelineState = AssistantPipelineState.Idle,
    val micAmplitude: Float = 0f,
    val isBackgroundServiceActive: Boolean = false,
    val isBatteryUnrestricted: Boolean = true,
    val storageFootprint: StorageFootprint = StorageFootprint()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as EchoVaultApp
    private val repository = app.repository
    private val settingsStore = app.settingsStore
    private val downloadManager = app.downloadManager
    private val orchestrator = app.orchestrator

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isBatteryUnrestricted = MutableStateFlow(checkBatteryUnrestricted())

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val activeMessagesFlow = orchestrator.activeConversationId.flatMapLatest { convId ->
        if (convId == null) flowOf(emptyList()) else repository.observeMessages(convId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val searchResultsFlow = _searchQuery.flatMapLatest { query ->
        if (query.isBlank()) flowOf(emptyList()) else repository.searchMessages(query.trim())
    }

    private val coreDataFlow = combine(
        settingsStore.preferences,
        repository.conversations,
        orchestrator.activeConversationId,
        activeMessagesFlow,
        repository.downloadedModels
    ) { prefs, convs, activeId, msgs, models ->
        CoreBundle(prefs, convs, activeId, msgs, models)
    }

    private val runtimeFlow = combine(
        downloadManager.downloads,
        orchestrator.llmEngine.status,
        orchestrator.speechRecognizer.isModelLoaded,
        orchestrator.pipelineState,
        orchestrator.speechRecognizer.amplitude
    ) { downloads, llmStatus, sttReady, pipeline, amp ->
        RuntimeBundle(downloads, llmStatus, sttReady, pipeline, amp)
    }

    private val metaFlow = combine(
        orchestrator.isBackgroundServiceActive,
        _isBatteryUnrestricted,
        _searchQuery,
        searchResultsFlow,
        repository.totalMessageCount
    ) { bgActive, batteryOk, query, results, msgCount ->
        MetaBundle(bgActive, batteryOk, query, results, msgCount)
    }

    val uiState: StateFlow<EchoVaultUiState> = combine(
        coreDataFlow,
        runtimeFlow,
        metaFlow
    ) { core, runtime, meta ->
        val usedBytes = core.models.sumOf { it.sizeBytes }
        val freeBytes = runCatching {
            val stat = StatFs(app.filesDir.absolutePath)
            stat.availableBytes
        }.getOrDefault(0L)

        EchoVaultUiState(
            prefs = core.prefs,
            conversations = core.conversations,
            activeConversationId = core.activeId,
            activeMessages = core.messages,
            searchQuery = meta.searchQuery,
            searchResults = meta.searchResults,
            downloadedModels = core.models,
            downloads = runtime.downloads,
            llmStatus = runtime.llmStatus,
            isSttModelLoaded = runtime.sttReady,
            pipelineState = runtime.pipeline,
            micAmplitude = runtime.amp,
            isBackgroundServiceActive = meta.bgActive,
            isBatteryUnrestricted = meta.batteryUnrestricted,
            storageFootprint = StorageFootprint(
                modelsBytesUsed = usedBytes,
                availableBytesOnDevice = freeBytes,
                totalMessageCount = meta.totalMessages
            )
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = EchoVaultUiState()
    )

    fun refreshBatteryStatus() {
        _isBatteryUnrestricted.value = checkBatteryUnrestricted()
    }

    private fun checkBatteryUnrestricted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return runCatching {
            val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(app.packageName)
        }.getOrDefault(true)
    }

    fun startVoiceTurn() = orchestrator.startVoiceTurn()

    fun stopVoiceTurnAndCommit() = orchestrator.stopVoiceTurnAndCommit()

    fun pauseListening() = orchestrator.pauseListening()

    fun stopSpeaking() = orchestrator.stopSpeaking()

    fun toggleScreenOffBackgroundMode() {
        refreshBatteryStatus()
        if (orchestrator.isBackgroundServiceActive.value) {
            orchestrator.stopScreenOffBackgroundMode()
            _events.tryEmit("Background screen-off listening stopped.")
        } else {
            orchestrator.startScreenOffBackgroundMode()
            _events.tryEmit("Screen-off offline voice service started.")
        }
    }

    fun submitTextQuestion(question: String, speakReply: Boolean = true) {
        orchestrator.submitTextQuestion(question, speakReply)
    }

    fun startNewConversation() = orchestrator.startNewConversation()

    fun selectConversation(conversationId: Long) = orchestrator.selectConversation(conversationId)

    fun deleteConversation(conversationId: Long) {
        viewModelScope.launch {
            if (orchestrator.activeConversationId.value == conversationId) {
                orchestrator.startNewConversation()
            }
            repository.deleteConversation(conversationId)
            _events.tryEmit("Conversation deleted from local Room vault.")
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            orchestrator.startNewConversation()
            repository.clearAllHistory()
            _events.tryEmit("All local conversation history cleared.")
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun downloadStarterBundle(lightweightOnly: Boolean = false) {
        val sttModel = if (lightweightOnly) {
            ModelCatalog.findById("vosk-en-us-small")!!
        } else {
            ModelCatalog.findById("vosk-en-us-lgraph")!!
        }
        val llmModel = if (lightweightOnly) {
            ModelCatalog.findById("smollm-135m-q8")!!
        } else {
            ModelCatalog.findById("qwen25-05b-q8")!!
        }

        enqueueIfNotReady(sttModel)
        enqueueIfNotReady(llmModel)
        _events.tryEmit("Downloading ${sttModel.name} + ${llmModel.name}…")
    }

    private fun enqueueIfNotReady(model: CatalogModel) {
        val existing = uiState.value.downloadedModels.firstOrNull { it.id == model.id && it.isReady }
        if (existing != null) {
            activateModel(existing)
        } else {
            downloadCatalogModel(model)
        }
    }

    fun downloadCatalogModel(model: CatalogModel, bearerToken: String? = null) {
        downloadManager.downloadCatalogModel(model, bearerToken) { entity ->
            viewModelScope.launch {
                orchestrator.activateModel(entity)
                _events.tryEmit("${entity.name} ready offline!")
            }
        }
    }

    fun downloadCustomModelLink(
        name: String,
        url: String,
        type: ModelType,
        bearerToken: String? = null
    ) {
        downloadManager.downloadCustomModelLink(name, url, type, bearerToken) { entity ->
            viewModelScope.launch {
                orchestrator.activateModel(entity)
                _events.tryEmit("${entity.name} linked & ready offline!")
            }
        }
    }

    fun importLocalModel(uri: Uri, type: ModelType, customName: String? = null) {
        viewModelScope.launch {
            val res = downloadManager.importLocalModelFile(uri, type, customName)
            res.fold(
                onSuccess = { entity ->
                    orchestrator.activateModel(entity)
                    _events.tryEmit("Imported ${entity.name} into offline vault.")
                },
                onFailure = { err ->
                    _events.tryEmit(err.message ?: "Failed to import local model file.")
                }
            )
        }
    }

    fun cancelDownload(modelId: String) {
        downloadManager.cancelDownload(modelId)
    }

    fun activateModel(model: LocalModelEntity) {
        viewModelScope.launch {
            val res = orchestrator.activateModel(model)
            res.fold(
                onSuccess = { _events.tryEmit("Activated ${model.name} offline.") },
                onFailure = { err -> _events.tryEmit(err.message ?: "Failed to activate model.") }
            )
        }
    }

    fun deleteModel(model: LocalModelEntity) {
        viewModelScope.launch {
            if (uiState.value.prefs.activeLlmModelId == model.id) {
                orchestrator.llmEngine.unloadModel()
                settingsStore.setActiveLlmModelId("")
            }
            if (uiState.value.prefs.activeSttModelId == model.id) {
                orchestrator.speechRecognizer.releaseModel()
                settingsStore.setActiveSttModelId("")
            }
            downloadManager.deleteDownloadedModel(model)
            _events.tryEmit("Removed ${model.name} and freed storage.")
        }
    }

    fun setHandsFreeContinuous(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setHandsFreeContinuous(enabled) }
    }

    fun setWakeWordInBackground(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setWakeWordInBackground(enabled) }
    }

    fun setWakePhrase(phrase: String) {
        viewModelScope.launch { settingsStore.setWakePhrase(phrase) }
    }

    fun setStrictOfflineLock(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setStrictOfflineLock(enabled) }
    }

    fun setTtsSpeechRate(rate: Float) {
        viewModelScope.launch { settingsStore.setTtsSpeechRate(rate) }
    }

    fun setConciseVoiceReplies(concise: Boolean) {
        viewModelScope.launch { settingsStore.setConciseVoiceReplies(concise) }
    }

    fun setMaxTokens(tokens: Int) {
        viewModelScope.launch { settingsStore.setMaxTokens(tokens) }
    }

    fun setAudioCuesEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setAudioCuesEnabled(enabled) }
    }

    fun setDarkTheme(dark: Boolean) {
        viewModelScope.launch { settingsStore.setDarkTheme(dark) }
    }

    private data class CoreBundle(
        val prefs: UserPreferences,
        val conversations: List<ConversationEntity>,
        val activeId: Long?,
        val messages: List<MessageEntity>,
        val models: List<LocalModelEntity>
    )

    private data class RuntimeBundle(
        val downloads: Map<String, DownloadProgress>,
        val llmStatus: LlmEngineStatus,
        val sttReady: Boolean,
        val pipeline: AssistantPipelineState,
        val amp: Float
    )

    private data class MetaBundle(
        val bgActive: Boolean,
        val batteryUnrestricted: Boolean,
        val searchQuery: String,
        val searchResults: List<MessageEntity>,
        val totalMessages: Int
    )
}
