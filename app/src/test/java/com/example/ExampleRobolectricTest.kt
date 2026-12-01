package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ChatRepository
import com.example.data.local.EchoVaultDatabase
import com.example.data.local.LocalModelEntity
import com.example.data.local.SettingsDataStore
import com.example.model.ModelCatalog
import com.example.model.ModelType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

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
    fun `settings datastore defaults support hands-free background voice and safe token budget`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsDataStore(context)
        val prefs = store.preferences.first()
        assertTrue(prefs.handsFreeContinuous)
        assertTrue(prefs.strictOfflineLock)
        assertEquals(768, prefs.maxTokens)
    }
}
