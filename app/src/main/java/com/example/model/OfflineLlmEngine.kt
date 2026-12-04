package com.example.model

import android.content.Context
import android.util.Log
import com.example.data.local.MessageEntity
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

sealed interface LlmEngineStatus {
    data object Unloaded : LlmEngineStatus
    data class Loading(val modelName: String) : LlmEngineStatus
    data class Ready(val modelId: String, val modelName: String) : LlmEngineStatus
    data class Error(val message: String) : LlmEngineStatus
}

data class InferenceChunk(
    val textDelta: String,
    val isDone: Boolean,
    val latencyMs: Long = 0L,
    val totalTokensEstimate: Int = 0
)

class OfflineLlmEngine(private val context: Context) {

    private val inferenceDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "EchoVault-LLM").apply { priority = Thread.NORM_PRIORITY }
    }.asCoroutineDispatcher()

    private val mutex = Mutex()
    private var llmInference: LlmInference? = null
    private var loadedModelPath: String? = null
    private var loadedModelId: String? = null
    private var loadedModelName: String? = null
    private var loadedMaxTokens: Int = 768
    private var activeBackend: LlmInference.Backend = LlmInference.Backend.CPU
    private var turnsSinceReload: Int = 0
    private var consecutiveEmptyTurns: Int = 0

    private val _status = MutableStateFlow<LlmEngineStatus>(LlmEngineStatus.Unloaded)
    val status: StateFlow<LlmEngineStatus> = _status.asStateFlow()

    suspend fun ensureModelLoaded(
        modelId: String,
        modelName: String,
        modelPath: String,
        maxTokens: Int = 768
    ): Result<Unit> = withContext(inferenceDispatcher) {
        mutex.withLock {
            if (llmInference != null && loadedModelPath == modelPath) {
                return@withContext Result.success(Unit)
            }

            val file = File(modelPath)
            if (!file.exists() || !file.isFile || file.length() < 1024L) {
                val err = "Offline model file is missing or incomplete. Please re-download or link a valid .task model."
                _status.value = LlmEngineStatus.Error(err)
                return@withContext Result.failure(IllegalStateException(err))
            }

            _status.value = LlmEngineStatus.Loading(modelName)
            closeInternal()

            val budget = maxTokens.coerceIn(512, 1024)
            // CPU-quantized q8_ekv models (Qwen2.5, SmolLM) are built for XNNPACK CPU backend;
            // GPU/DEFAULT delegates on some devices succeed creation but return empty tokens.
            val prefersCpu = modelPath.contains("_ekv", ignoreCase = true) ||
                modelPath.contains("_q8_", ignoreCase = true)
            val primaryBackend = if (prefersCpu) LlmInference.Backend.CPU else LlmInference.Backend.DEFAULT

            val loadOutcome = createEngineWithFallback(modelPath, budget, primaryBackend)
            loadOutcome.fold(
                onSuccess = { (engine, usedBackend) ->
                    llmInference = engine
                    loadedModelPath = modelPath
                    loadedModelId = modelId
                    loadedModelName = modelName
                    loadedMaxTokens = budget
                    activeBackend = usedBackend
                    _status.value = LlmEngineStatus.Ready(modelId, modelName)
                    Result.success(Unit)
                },
                onFailure = { throwable ->
                    val message = throwable.message ?: "Failed to initialize offline model."
                    _status.value = LlmEngineStatus.Error(message)
                    Result.failure(throwable)
                }
            )
        }
    }

    private fun createEngineWithFallback(
        modelPath: String,
        budget: Int,
        primaryBackend: LlmInference.Backend
    ): Result<Pair<LlmInference, LlmInference.Backend>> {
        return runCatching {
            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelPath)
                .setMaxTokens(budget)
                .setPreferredBackend(primaryBackend)
                .build()
            try {
                LlmInference.createFromOptions(context, options) to primaryBackend
            } catch (e: Throwable) {
                if (primaryBackend != LlmInference.Backend.CPU) {
                    Log.w(TAG, "Primary backend failed, falling back to CPU backend", e)
                    val cpuOptions = LlmInference.LlmInferenceOptions.builder()
                        .setModelPath(modelPath)
                        .setMaxTokens(budget)
                        .setPreferredBackend(LlmInference.Backend.CPU)
                        .build()
                    LlmInference.createFromOptions(context, cpuOptions) to LlmInference.Backend.CPU
                } else {
                    throw e
                }
            }
        }
    }

    fun generateReplyStream(
        question: String,
        recentHistory: List<MessageEntity>,
        conciseVoiceMode: Boolean
    ): Flow<InferenceChunk> = callbackFlow {
        val startTime = System.currentTimeMillis()

        val runnerJob = launch(inferenceDispatcher) {
            mutex.withLock {
                var engine: LlmInference = llmInference ?: run {
                    close(IllegalStateException("No offline brain model loaded. Download and activate a low-GB model first."))
                    return@withLock
                }

                if ((turnsSinceReload >= RELOAD_INTERVAL_TURNS || consecutiveEmptyTurns >= 2) &&
                    loadedModelPath != null
                ) {
                    Log.i(TAG, "Preventive LlmInference recycle (turns=$turnsSinceReload, empty=$consecutiveEmptyTurns)")
                    reloadLoadedEngine(activeBackend)?.let { engine = it }
                }

                var generated = runSingleSession(
                    engine = engine,
                    question = question,
                    recentHistory = recentHistory,
                    conciseVoiceMode = conciseVoiceMode,
                    startTime = startTime,
                    emitChunk = { chunk -> trySend(chunk) }
                )

                if (!generated && recentHistory.isNotEmpty()) {
                    Log.w(TAG, "Retrying inference without prior history")
                    generated = runSingleSession(
                        engine = engine,
                        question = question,
                        recentHistory = emptyList(),
                        conciseVoiceMode = conciseVoiceMode,
                        startTime = startTime,
                        emitChunk = { chunk -> trySend(chunk) }
                    )
                }

                // If engine yielded zero tokens after retries, reload LlmInference cleanly and retry once
                if (!generated && loadedModelPath != null) {
                    val targetBackend = if (activeBackend != LlmInference.Backend.CPU) {
                        LlmInference.Backend.CPU
                    } else {
                        activeBackend
                    }
                    Log.w(TAG, "Inference yielded no tokens; reloading model on $targetBackend and retrying")
                    val freshEngine = reloadLoadedEngine(targetBackend)
                    if (freshEngine != null) {
                        generated = runSingleSession(
                            engine = freshEngine,
                            question = question,
                            recentHistory = emptyList(),
                            conciseVoiceMode = conciseVoiceMode,
                            startTime = startTime,
                            emitChunk = { chunk -> trySend(chunk) }
                        )
                    }
                }

                if (generated) {
                    turnsSinceReload++
                    consecutiveEmptyTurns = 0
                } else {
                    consecutiveEmptyTurns++
                }

                close()
            }
        }

        awaitClose {
            runnerJob.cancel()
        }
    }.flowOn(inferenceDispatcher)

    private suspend fun runSingleSession(
        engine: LlmInference,
        question: String,
        recentHistory: List<MessageEntity>,
        conciseVoiceMode: Boolean,
        startTime: Long,
        emitChunk: (InferenceChunk) -> Unit
    ): Boolean {
        var session: LlmInferenceSession? = null
        val completionGate = CompletableDeferred<Unit>()
        val finished = AtomicBoolean(false)
        var chunkCount = 0

        return try {
            val sessionOptions = LlmInferenceSession.LlmInferenceSessionOptions.builder()
                .setTopK(32)
                .setTopP(0.9f)
                .setTemperature(0.55f)
                .build()
            session = LlmInferenceSession.createFromOptions(engine, sessionOptions)

            val formattedPrompt = buildPrompt(
                question = question,
                recentHistory = recentHistory,
                conciseVoiceMode = conciseVoiceMode,
                modelPath = loadedModelPath.orEmpty(),
                modelName = loadedModelName.orEmpty()
            )
            session.addQueryChunk(formattedPrompt)

            session.generateResponseAsync { partialResult, done ->
                if (!finished.get() && !partialResult.isNullOrEmpty()) {
                    val sanitized = stripTemplateArtifacts(partialResult)
                    if (sanitized.isNotEmpty()) {
                        chunkCount++
                        emitChunk(
                            InferenceChunk(
                                textDelta = sanitized,
                                isDone = false,
                                latencyMs = System.currentTimeMillis() - startTime,
                                totalTokensEstimate = chunkCount
                            )
                        )
                    }
                }
                if (done && finished.compareAndSet(false, true)) {
                    emitChunk(
                        InferenceChunk(
                            textDelta = "",
                            isDone = true,
                            latencyMs = System.currentTimeMillis() - startTime,
                            totalTokensEstimate = chunkCount
                        )
                    )
                    completionGate.complete(Unit)
                }
            }

            val completedInTime = withTimeoutOrNull(INFERENCE_TIMEOUT_MS) {
                completionGate.await()
            }
            if (completedInTime == null && finished.compareAndSet(false, true)) {
                Log.w(TAG, "Inference watchdog timed out after ${INFERENCE_TIMEOUT_MS}ms")
                emitChunk(
                    InferenceChunk(
                        textDelta = "",
                        isDone = true,
                        latencyMs = System.currentTimeMillis() - startTime,
                        totalTokensEstimate = chunkCount
                    )
                )
            }
            chunkCount > 0
        } catch (e: Throwable) {
            Log.e(TAG, "Session inference error", e)
            finished.set(true)
            completionGate.complete(Unit)
            false
        } finally {
            try {
                session?.close()
            } catch (_: Throwable) {
            }
        }
    }

    suspend fun unloadModel() = withContext(inferenceDispatcher) {
        mutex.withLock {
            closeInternal()
            _status.value = LlmEngineStatus.Unloaded
        }
    }

    private fun reloadLoadedEngine(targetBackend: LlmInference.Backend): LlmInference? {
        val path = loadedModelPath ?: return null
        val id = loadedModelId.orEmpty()
        val name = loadedModelName.orEmpty()
        val budget = loadedMaxTokens
        closeInternal()
        val reload = createEngineWithFallback(path, budget, targetBackend)
        return reload.getOrNull()?.let { (freshEngine, usedBackend) ->
            llmInference = freshEngine
            loadedModelPath = path
            loadedModelId = id
            loadedModelName = name
            loadedMaxTokens = budget
            activeBackend = usedBackend
            turnsSinceReload = 0
            _status.value = LlmEngineStatus.Ready(id, name)
            freshEngine
        }
    }

    private fun closeInternal() {
        try {
            llmInference?.close()
        } catch (_: Throwable) {
        }
        llmInference = null
        loadedModelPath = null
        loadedModelId = null
        loadedModelName = null
        turnsSinceReload = 0
        consecutiveEmptyTurns = 0
    }

    private fun stripTemplateArtifacts(raw: String): String {
        return raw
            .replace("<|im_end|>", "")
            .replace("<|im_start|>assistant", "")
            .replace("<|im_start|>", "")
            .replace("<end_of_turn>", "")
            .replace("<start_of_turn>model", "")
    }

    private fun buildPrompt(
        question: String,
        recentHistory: List<MessageEntity>,
        conciseVoiceMode: Boolean,
        modelPath: String,
        modelName: String
    ): String {
        val styleDirective = if (conciseVoiceMode) {
            "Keep replies concise (2 to 4 spoken sentences), natural for voice playback, and free of markdown symbols."
        } else {
            "Provide a clear, helpful answer."
        }

        val systemRule = "You are EchoVault, a private offline voice assistant. Answer clearly in English. $styleDirective"
        val compactHistory = recentHistory.takeLast(2)

        // MediaPipe .task bundles embed native chat PromptTemplates internally in LlmInferenceSession;
        // passing clean natural text avoids double-wrapping special chat tokens.
        if (modelPath.endsWith(".task", ignoreCase = true)) {
            return buildString {
                append(systemRule)
                if (compactHistory.isNotEmpty()) {
                    append("\n\nRecent conversation:")
                    compactHistory.forEach { msg ->
                        val speaker = if (msg.role == "user") "User" else "Assistant"
                        append("\n$speaker: ${msg.content.take(160)}")
                    }
                }
                append("\n\nUser question: $question")
            }
        }

        val isQwenOrSmol = modelName.contains("Qwen", ignoreCase = true) ||
            modelName.contains("Smol", ignoreCase = true)

        return if (isQwenOrSmol) {
            buildString {
                append("<|im_start|>system\n$systemRule<|im_end|>\n")
                compactHistory.forEach { msg ->
                    val roleTag = if (msg.role == "user") "user" else "assistant"
                    append("<|im_start|>$roleTag\n${msg.content.take(160)}<|im_end|>\n")
                }
                append("<|im_start|>user\n$question<|im_end|>\n")
                append("<|im_start|>assistant\n")
            }
        } else {
            val historyText = compactHistory.joinToString("\n") { msg ->
                val speaker = if (msg.role == "user") "User" else "Assistant"
                "$speaker: ${msg.content.take(160)}"
            }
            buildString {
                append("System: $systemRule\n")
                if (historyText.isNotBlank()) {
                    append(historyText)
                    append("\n")
                }
                append("User: $question\nAssistant:")
            }
        }
    }

    companion object {
        private const val TAG = "OfflineLlmEngine"
        private const val INFERENCE_TIMEOUT_MS = 35_000L
        private const val RELOAD_INTERVAL_TURNS = 35
    }
}
