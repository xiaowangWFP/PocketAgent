package com.pocketagent.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ModelProfileDao {
    @Query("SELECT * FROM model_profiles ORDER BY is_active DESC, name ASC")
    fun observeAll(): Flow<List<ModelProfileEntity>>

    @Query("SELECT * FROM model_profiles ORDER BY is_active DESC, name ASC")
    suspend fun getAllSync(): List<ModelProfileEntity>

    @Query("SELECT * FROM model_profiles WHERE is_active = 1 LIMIT 1")
    suspend fun getActive(): ModelProfileEntity?

    @Query("SELECT * FROM model_profiles WHERE is_active = 1 LIMIT 1")
    fun observeActive(): Flow<ModelProfileEntity?>

    @Query("SELECT COUNT(*) FROM model_profiles")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: ModelProfileEntity)

    @Query("UPDATE model_profiles SET is_active = CASE WHEN id = :id THEN 1 ELSE 0 END")
    suspend fun setActiveFlags(id: String)

    @Transaction
    suspend fun setActive(id: String) {
        setActiveFlags(id)
    }

    @Query("DELETE FROM model_profiles WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_sessions ORDER BY updated_at DESC")
    fun observeSessions(): Flow<List<ChatSessionEntity>>

    @Query("SELECT * FROM chat_sessions WHERE id = :sessionId LIMIT 1")
    suspend fun getSession(sessionId: String): ChatSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: ChatSessionEntity)

    @Query("DELETE FROM chat_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: String)

    @Query("DELETE FROM chat_messages WHERE session_id = :sessionId")
    suspend fun deleteMessagesForSession(sessionId: String)

    @Transaction
    suspend fun deleteSessionWithMessages(sessionId: String) {
        deleteMessagesForSession(sessionId)
        deleteSession(sessionId)
    }

    @Query("SELECT * FROM chat_messages WHERE session_id = :sessionId ORDER BY created_at ASC, rowid ASC")
    fun observeMessages(sessionId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE session_id = :sessionId ORDER BY created_at ASC, rowid ASC")
    suspend fun getMessagesSync(sessionId: String): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ChatMessageEntity)

    @Update
    suspend fun updateMessage(message: ChatMessageEntity)

    @Query("UPDATE chat_messages SET ui_meta_json = :uiMetaJson WHERE id = :messageId")
    suspend fun updateMessageUiMeta(messageId: String, uiMetaJson: String?)
}

@Dao
interface FileIndexDao {
    @Query("SELECT * FROM file_index_meta WHERE path = :path LIMIT 1")
    suspend fun getByPath(path: String): FileIndexMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: FileIndexMetaEntity)

    @Query("SELECT COUNT(*) FROM file_index_meta")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM file_index_meta")
    suspend fun count(): Int

    @Query("DELETE FROM file_index_meta WHERE path = :path")
    suspend fun deleteByPath(path: String)

    @Query("DELETE FROM file_index_meta")
    suspend fun clearAll()

    @Query(
        """
        SELECT * FROM file_index_meta
        WHERE file_name LIKE '%' || :query || '%'
           OR COALESCE(extracted_text, '') LIKE '%' || :query || '%'
        ORDER BY last_modified DESC
        LIMIT :limit
        """
    )
    suspend fun searchLike(query: String, limit: Int): List<FileIndexMetaEntity>
}

@Dao
interface UserMemoryDao {
    @Query("SELECT * FROM user_memories ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<UserMemoryEntity>>

    @Query("SELECT * FROM user_memories ORDER BY updated_at DESC")
    suspend fun getAllSync(): List<UserMemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(memory: UserMemoryEntity)

    @Query("DELETE FROM user_memories WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface FileOperationLogDao {
    @Query("SELECT * FROM file_operation_logs ORDER BY created_at DESC, id DESC")
    fun observeAll(): Flow<List<FileOperationLogEntity>>

    @Query("SELECT * FROM file_operation_logs ORDER BY created_at DESC, id DESC LIMIT :limit")
    suspend fun getRecentSync(limit: Int = 50): List<FileOperationLogEntity>

    @Query("SELECT * FROM file_operation_logs WHERE batch_id = :batchId ORDER BY id ASC")
    suspend fun getByBatch(batchId: String): List<FileOperationLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<FileOperationLogEntity>)

    @Query("UPDATE file_operation_logs SET reverted = 1 WHERE batch_id = :batchId")
    suspend fun markBatchReverted(batchId: String)
}
