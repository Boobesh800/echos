package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ChatRepository
import com.example.data.local.EchoVaultDatabase
import com.example.data.local.LocalModelEntity
import com.example.data.local.SettingsDataStore
import com.example.data.local.UserPreferences
import com.example.model.ModelCatalog
import com.example.model.ModelType
import com.example.ui.EchoVaultUiState
import com.example.ui.screens.AssistantScreen
import com.example.ui.theme.EchoVaultTheme
import com.example.voice.VoiceActivityDetector
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: EchoVaultDatabase
    private lateinit var repository: ChatRepository

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, EchoVaultDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = ChatRepository(db.echoVaultDao())
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `read app name string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("EchoVault", appName)
    }

    @Test
    fun `room stores and searches offline conversation history`() = runTest {
        val convId = repository.ensureConversation(
            existingId = null,
            firstPrompt = "What is photosynthesis?",
            modelName = "Qwen2.5 0.5B Instruct"
        )
        repository.appendMessage(
            conversationId = convId,
            role = "user",
            content = "What is photosynthesis?",
            inputMode = "voice",
            modelName = "Qwen2.5 0.5B Instruct"
        )
        repository.appendMessage(
            conversationId = convId,
            role = "assistant",
            content = "Photosynthesis converts sunlight into chemical energy in plants.",
            inputMode = "voice",
            latencyMs = 420L,
            tokenCount = 12,
            modelName = "Qwen2.5 0.5B Instruct"
        )

        val messages = repository.observeMessages(convId).first()
        assertEquals(2, messages.size)
        assertEquals("voice", messages[0].inputMode)

        val searchHits = repository.searchMessages("sunlight").first()
        assertEquals(1, searchHits.size)

        repository.clearAllHistory()
        assertTrue(repository.conversations.first().isEmpty())
    }

    @Test
    fun `model catalog exposes multiple low gb english stt and llm models without tamil or thanglish`() = runTest {
        assertEquals(5, ModelCatalog.sttModels.size)
        assertTrue(ModelCatalog.allCatalogModels.all { it.approxSizeBytes < 2_000_000_000L })
        assertTrue(ModelCatalog.findById("vosk-en-us-lgraph") != null)
        assertTrue(ModelCatalog.findById("vosk-en-in-small") != null)
        assertTrue(ModelCatalog.findById("vosk-en-us-small") != null)
        assertTrue(ModelCatalog.findById("vosk-en-in-large") != null)
        assertTrue(ModelCatalog.findById("vosk-en-us-large") != null)
        assertNull(ModelCatalog.findById("vosk-ta-in"))
        assertNull(ModelCatalog.findById("vosk-thanglish"))

        val sampleModel = ModelCatalog.llmModels.first()
        repository.upsertLocalModel(
            LocalModelEntity(
                id = sampleModel.id,
                name = sampleModel.name,
                family = sampleModel.family,
                downloadUrl = sampleModel.downloadUrl,
                localPath = "/data/user/0/test/files/models/${sampleModel.fileName}",
                sizeBytes = sampleModel.approxSizeBytes,
                type = ModelType.LLM.name,
                quantization = sampleModel.quantization
            )
        )

        val readyLlms = repository.getReadyModelsByType(ModelType.LLM.name)
        assertEquals(1, readyLlms.size)
        assertEquals(sampleModel.id, readyLlms.first().id)
    }

    @Test
    fun `settings datastore defaults and toggles audio cues and hands-free background voice`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsDataStore(context)
        val prefs = store.preferences.first()
        assertTrue(prefs.handsFreeContinuous)
        assertTrue(prefs.strictOfflineLock)
        assertTrue(prefs.audioCuesEnabled)
        assertEquals(768, prefs.maxTokens)

        store.setAudioCuesEnabled(false)
        assertFalse(store.preferences.first().audioCuesEnabled)
        store.setAudioCuesEnabled(true)
    }

    @Test
    fun `smart vad rejects low noise, preserves pre-roll, handles fricatives, and resets on silence`() {
        val vad = VoiceActivityDetector(preRollCapacityFrames = 4)
        val quietNoiseFrame = createPcmSineFrame(freqHz = 200.0, amplitude = 80)
        repeat(4) {
            val d = vad.processFrame(quietNoiseFrame.copyOf(), quietNoiseFrame.size)
            assertFalse(d.isSpeechActive)
        }

        // Speech-band vowel fundamental (~450 Hz) at conversational amplitude
        val speechFrame = createPcmSineFrame(freqHz = 450.0, amplitude = 4200)
        val onset = vad.processFrame(speechFrame.copyOf(), speechFrame.size)
        assertTrue(onset.isSpeechFrame)
        assertTrue(onset.isSpeechActive)
        assertTrue(onset.justEnteredSpeech)

        val preRoll = vad.drainPreRollExcludingLatest()
        assertEquals(4, preRoll.size)

        // Consonant/fricative high-band sound (~2200 Hz) must continue keeping speech frame active
        val fricativeFrame = createPcmSineFrame(freqHz = 2200.0, amplitude = 2500)
        val fricative = vad.processFrame(fricativeFrame.copyOf(), fricativeFrame.size)
        assertTrue(fricative.isSpeechFrame)
        assertTrue(fricative.isSpeechActive)

        // Silence past hangover (~640ms = 5 frames of 128ms) deactivates VAD cleanly
        repeat(6) {
            vad.processFrame(quietNoiseFrame.copyOf(), quietNoiseFrame.size)
        }
        val postSilence = vad.processFrame(quietNoiseFrame.copyOf(), quietNoiseFrame.size)
        assertFalse(postSilence.isSpeechActive)
    }

    @Test
    fun `assistant screen displays battery shield when optimized and responds to actions`() {
        var batterySettingsOpened = false
        composeRule.setContent {
            EchoVaultTheme(darkTheme = true) {
                AssistantScreen(
                    uiState = EchoVaultUiState(
                        prefs = UserPreferences(handsFreeContinuous = true),
                        isBatteryUnrestricted = false
                    ),
                    onStartVoiceTurn = {},
                    onStopVoiceTurn = {},
                    onStopSpeaking = {},
                    onToggleBackgroundService = {},
                    onOpenBatterySettings = { batterySettingsOpened = true },
                    onSubmitText = { _, _ -> },
                    onNewConversation = {},
                    onDownloadStarterBundle = {},
                    onNavigateToModels = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("offline_status_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("screen_off_mode_switch").assertIsDisplayed()
        composeRule.onNodeWithTag("battery_shield_card").assertIsDisplayed()
        composeRule.onNodeWithTag("open_battery_settings_button").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("voice_mic_button").assertIsDisplayed()
        composeRule.waitForIdle()
        assertTrue(batterySettingsOpened)
    }

    private fun createPcmSineFrame(freqHz: Double, amplitude: Int, sampleRate: Int = 16000): ByteArray {
        val sampleCount = 2048
        val bytes = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val value = (sin(2.0 * PI * freqHz * i / sampleRate) * amplitude).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            bytes[i * 2] = (value and 0xFF).toByte()
            bytes[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return bytes
    }
}
