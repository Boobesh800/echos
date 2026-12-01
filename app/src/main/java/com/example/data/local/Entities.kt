package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val modelName: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("conversationId")]
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val role: String, // "user" or "assistant"
    val content: String,
    val inputMode: String = "voice", // "voice" or "text"
    val latencyMs: Long = 0L,
    val tokenCount: Int = 0,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "downloaded_models")
data class LocalModelEntity(
    @PrimaryKey val id: String,
    val name: String,
    val family: String,
    val downloadUrl: String,
    val localPath: String,
    val sizeBytes: Long,
    val type: String, // "LLM" or "STT"
    val quantization: String,
    val isReady: Boolean = true,
    val isCustom: Boolean = false,
    val addedAt: Long = System.currentTimeMillis()
)
