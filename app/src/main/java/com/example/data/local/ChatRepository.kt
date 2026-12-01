package com.example.data.local

import kotlinx.coroutines.flow.Flow

class ChatRepository(private val dao: EchoVaultDao) {

    val conversations: Flow<List<ConversationEntity>> = dao.observeConversations()
    val downloadedModels: Flow<List<LocalModelEntity>> = dao.observeDownloadedModels()
    val totalMessageCount: Flow<Int> = dao.observeTotalMessageCount()

    fun observeMessages(conversationId: Long): Flow<List<MessageEntity>> =
        dao.observeMessagesForConversation(conversationId)

    fun searchMessages(query: String): Flow<List<MessageEntity>> =
        dao.searchMessages(query)

    suspend fun getRecentHistoryForPrompt(
        conversationId: Long,
        maxTurns: Int = 6
    ): List<MessageEntity> {
        val all = dao.getMessagesForConversationSync(conversationId)
        return if (all.size <= maxTurns) all else all.takeLast(maxTurns)
    }

    suspend fun ensureConversation(
        existingId: Long?,
        firstPrompt: String,
        modelName: String
    ): Long {
        if (existingId != null) {
            val found = dao.getConversationById(existingId)
            if (found != null) return found.id
        }
        val cleanTitle = firstPrompt.trim()
            .replace("\n", " ")
            .take(44)
            .ifEmpty { "Voice Session" }
        return dao.insertConversation(
            ConversationEntity(
                title = cleanTitle,
                modelName = modelName
            )
        )
    }

    suspend fun appendMessage(
        conversationId: Long,
        role: String,
        content: String,
        inputMode: String,
        latencyMs: Long = 0L,
        tokenCount: Int = 0,
        modelName: String = ""
    ): Long {
        val now = System.currentTimeMillis()
        val msgId = dao.insertMessage(
            MessageEntity(
                conversationId = conversationId,
                role = role,
                content = content,
                inputMode = inputMode,
                latencyMs = latencyMs,
                tokenCount = tokenCount,
                timestamp = now
            )
        )
        val conv = dao.getConversationById(conversationId)
        if (conv != null) {
            val updatedTitle = if (conv.title == "New Voice Session" && role == "user") {
                content.trim().replace("\n", " ").take(44).ifEmpty { conv.title }
            } else {
                conv.title
            }
            dao.updateConversation(
                conv.copy(
                    title = updatedTitle,
                    modelName = modelName.ifEmpty { conv.modelName },
                    updatedAt = now
                )
            )
        }
        return msgId
    }

    suspend fun deleteConversation(conversationId: Long) {
        dao.deleteConversationById(conversationId)
    }

    suspend fun clearAllHistory() {
        dao.deleteAllConversations()
    }

    suspend fun upsertLocalModel(model: LocalModelEntity) {
        dao.upsertModel(model)
    }

    suspend fun getModelById(id: String): LocalModelEntity? = dao.getModelById(id)

    suspend fun getReadyModelsByType(type: String): List<LocalModelEntity> =
        dao.getReadyModelsByType(type)

    suspend fun deleteLocalModel(id: String) {
        dao.deleteModelById(id)
    }
}
