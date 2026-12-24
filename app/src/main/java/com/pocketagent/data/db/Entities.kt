package com.pocketagent.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "model_profiles")
data class ModelProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "provider_type") val providerType: String,
    @ColumnInfo(name = "base_url") val baseUrl: String?,
    @ColumnInfo(name = "api_key_ref") val apiKeyRef: String?,
    @ColumnInfo(name = "model_id") val modelId: String,
    @ColumnInfo(name = "local_model_path") val localModelPath: String?,
    @ColumnInfo(name = "supports_tool_calling") val supportsToolCalling: Boolean,
    @ColumnInfo(name = "supports_vision") val supportsVision: Boolean,
    @ColumnInfo(name = "max_context_tokens") val maxContextTokens: Int,
    val temperature: Float = 0.2f,
    @ColumnInfo(name = "is_active") val isActive: Boolean = false
)

@Entity(tableName = "chat_sessions")
data class ChatSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(
    tableName = "chat_messages",
    indices = [Index(value = ["session_id", "created_at"])]
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "session_id") val sessionId: String,
    val role: String,
    val content: String,
    @ColumnInfo(name = "reasoning_content") val reasoningContent: String? = null,
    @ColumnInfo(name = "tool_calls_json") val toolCallsJson: String? = null,
    @ColumnInfo(name = "tool_call_id") val toolCallId: String? = null,
    @ColumnInfo(name = "tool_name") val toolName: String? = null,
    @ColumnInfo(name = "tool_steps_json") val toolStepsJson: String? = null,
    @ColumnInfo(name = "ui_meta_json") val uiMetaJson: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Entity(tableName = "file_index_meta")
data class FileIndexMetaEntity(
    @PrimaryKey val path: String,
    @ColumnInfo(name = "file_name") val fileName: String,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "last_modified") val lastModified: Long,
    @ColumnInfo(name = "extracted_text") val extractedText: String?,
    @ColumnInfo(name = "indexed_at") val indexedAt: Long
)

@Entity(tableName = "user_memories")
data class UserMemoryEntity(
    @PrimaryKey val id: String,
    val category: String,
    val content: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(
    tableName = "file_operation_logs",
    indices = [Index(value = ["batch_id"])]
)
data class FileOperationLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "batch_id") val batchId: String,
    val action: String,
    @ColumnInfo(name = "source_path") val sourcePath: String,
    @ColumnInfo(name = "target_path") val targetPath: String,
    val reverted: Boolean = false,
    @ColumnInfo(name = "created_at") val createdAt: Long
)
