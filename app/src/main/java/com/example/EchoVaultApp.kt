package com.example

import android.app.Application
import com.example.data.local.ChatRepository
import com.example.data.local.EchoVaultDatabase
import com.example.data.local.SettingsDataStore
import com.example.model.ModelDownloadManager
import com.example.model.OfflineLlmEngine
import com.example.voice.OfflineAudioCuePlayer
import com.example.voice.OfflineSpeechRecognizer
import com.example.voice.OfflineTtsManager
import com.example.voice.VoiceAssistantOrchestrator

class EchoVaultApp : Application() {

    val database: EchoVaultDatabase by lazy {
        EchoVaultDatabase.getInstance(this)
    }

    val repository: ChatRepository by lazy {
        ChatRepository(database.echoVaultDao())
    }

    val settingsStore: SettingsDataStore by lazy {
        SettingsDataStore(this)
    }

    val downloadManager: ModelDownloadManager by lazy {
        ModelDownloadManager(this, repository)
    }

    val llmEngine: OfflineLlmEngine by lazy {
        OfflineLlmEngine(this)
    }

    val speechRecognizer: OfflineSpeechRecognizer by lazy {
        OfflineSpeechRecognizer(this)
    }

    val ttsManager: OfflineTtsManager by lazy {
        OfflineTtsManager(this)
    }

    val audioCuePlayer: OfflineAudioCuePlayer by lazy {
        OfflineAudioCuePlayer()
    }

    val orchestrator: VoiceAssistantOrchestrator by lazy {
        VoiceAssistantOrchestrator(
            context = this,
            repository = repository,
            settingsStore = settingsStore,
            llmEngine = llmEngine,
            speechRecognizer = speechRecognizer,
            ttsManager = ttsManager,
            audioCuePlayer = audioCuePlayer
        )
    }
}
