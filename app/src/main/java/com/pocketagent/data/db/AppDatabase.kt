package com.pocketagent.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Database(
    entities = [
        ModelProfileEntity::class,
        ChatSessionEntity::class,
        ChatMessageEntity::class,
        FileIndexMetaEntity::class,
        UserMemoryEntity::class,
        FileOperationLogEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun modelProfileDao(): ModelProfileDao
    abstract fun chatDao(): ChatDao
    abstract fun fileIndexDao(): FileIndexDao
    abstract fun userMemoryDao(): UserMemoryDao
    abstract fun fileOperationLogDao(): FileOperationLogDao

    /**
     * Searches file_index_fts (FTS5 if available, otherwise Android's built-in FTS4) and falls back
     * to LIKE for CJK substrings or ROMs lacking FTS modules.
     */
    suspend fun searchIndex(query: String, limit: Int): List<FileIndexMetaEntity> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@withContext emptyList()

            val idCol = activeFtsIdColumn
            val ftsResults = if (idCol != null) {
                runCatching {
                    val ftsQuery = buildSafeFtsQuery(trimmed, isFts5 = idCol == "rowid")
                    if (ftsQuery.isEmpty()) return@runCatching emptyList()
                    val db = openHelper.readableDatabase
                    val sql = """
                        SELECT m.path, m.file_name, m.mime_type, m.size_bytes, m.last_modified,
                               m.extracted_text, m.indexed_at
                        FROM file_index_fts f
                        JOIN file_index_meta m ON m.rowid = f.$idCol
                        WHERE file_index_fts MATCH ?
                        ORDER BY m.last_modified DESC
                        LIMIT ?
                    """.trimIndent()
                    val cursor = db.query(sql, arrayOf(ftsQuery, limit))
                    val rows = mutableListOf<FileIndexMetaEntity>()
                    cursor.use {
                        while (it.moveToNext()) {
                            rows += FileIndexMetaEntity(
                                path = it.getString(0),
                                fileName = it.getString(1),
                                mimeType = it.getString(2),
                                sizeBytes = it.getLong(3),
                                lastModified = it.getLong(4),
                                extractedText = if (it.isNull(5)) null else it.getString(5),
                                indexedAt = it.getLong(6)
                            )
                        }
                    }
                    rows
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }

            if (ftsResults.size >= limit) return@withContext ftsResults

            val seen = ftsResults.mapTo(mutableSetOf()) { it.path }
            val fallback = fileIndexDao().searchLike(trimmed, limit)
            val merged = ArrayList<FileIndexMetaEntity>(ftsResults)
            for (item in fallback) {
                if (seen.add(item.path)) {
                    merged += item
                    if (merged.size >= limit) break
                }
            }
            merged
        }

    private fun buildSafeFtsQuery(raw: String, isFts5: Boolean): String {
        val tokens = raw.split(Regex("\\s+")).filter { it.isNotBlank() }
        return if (isFts5) {
            tokens.joinToString(" ") { token ->
                val escaped = token.replace("\"", "\"\"")
                "\"$escaped\"*"
            }
        } else {
            tokens.mapNotNull { token ->
                val cleaned = token.replace(Regex("[\"'*():^~\\-]"), "").trim()
                if (cleaned.isEmpty()) null else "$cleaned*"
            }.joinToString(" ")
        }
    }

    companion object {
        private const val DB_NAME = "pocket_agent.db"

        @Volatile
        private var instance: AppDatabase? = null

        @Volatile
        internal var activeFtsIdColumn: String? = null

        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME
                )
                    .addCallback(FtsCallback)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
        }

        private val FtsCallback = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                ensureFtsSchema(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                ensureFtsSchema(db)
            }
        }

        private fun ensureFtsSchema(db: SupportSQLiteDatabase) {
            val existingSql = runCatching {
                db.query("SELECT sql FROM sqlite_master WHERE type='table' AND name='file_index_fts'")
                    .use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()

            if (existingSql != null) {
                val isExistingFts5 = existingSql.contains("fts5", ignoreCase = true)
                if (isExistingFts5) {
                    runCatching { createFts5Triggers(db) }
                    activeFtsIdColumn = "rowid"
                } else {
                    runCatching { createFts4Triggers(db) }
                    activeFtsIdColumn = "docid"
                }
                return
            }

            // Fresh DB: try FTS5 first; many Android OEM SQLite builds (e.g., HyperOS Android 14) only include FTS4.
            val fts5Ok = runCatching {
                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE file_index_fts USING fts5(
                        file_name,
                        extracted_text,
                        content='file_index_meta',
                        content_rowid='rowid',
                        tokenize='unicode61'
                    )
                    """.trimIndent()
                )
                createFts5Triggers(db)
            }.isSuccess
            if (fts5Ok) {
                activeFtsIdColumn = "rowid"
                return
            }

            // Fallback to FTS4 (standard across Android API 11+; try unicode61 then default tokenizer)
            val fts4Ok = runCatching {
                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE file_index_fts USING fts4(
                        content="file_index_meta",
                        file_name,
                        extracted_text,
                        tokenize=unicode61
                    )
                    """.trimIndent()
                )
                createFts4Triggers(db)
            }.isSuccess || runCatching {
                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE file_index_fts USING fts4(
                        content="file_index_meta",
                        file_name,
                        extracted_text
                    )
                    """.trimIndent()
                )
                createFts4Triggers(db)
            }.isSuccess
            if (fts4Ok) {
                activeFtsIdColumn = "docid"
                return
            }

            // Graceful fallback: no FTS virtual module; LIKE queries still work with zero crashes.
            activeFtsIdColumn = null
        }

        private fun createFts5Triggers(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS file_index_meta_ai AFTER INSERT ON file_index_meta BEGIN
                    INSERT INTO file_index_fts(rowid, file_name, extracted_text)
                    VALUES (new.rowid, new.file_name, COALESCE(new.extracted_text, ''));
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS file_index_meta_ad AFTER DELETE ON file_index_meta BEGIN
                    INSERT INTO file_index_fts(file_index_fts, rowid, file_name, extracted_text)
                    VALUES ('delete', old.rowid, old.file_name, COALESCE(old.extracted_text, ''));
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS file_index_meta_au AFTER UPDATE ON file_index_meta BEGIN
                    INSERT INTO file_index_fts(file_index_fts, rowid, file_name, extracted_text)
                    VALUES ('delete', old.rowid, old.file_name, COALESCE(old.extracted_text, ''));
                    INSERT INTO file_index_fts(rowid, file_name, extracted_text)
                    VALUES (new.rowid, new.file_name, COALESCE(new.extracted_text, ''));
                END
                """.trimIndent()
            )
        }

        private fun createFts4Triggers(db: SupportSQLiteDatabase) {
            // Clean up any stale FTS5 delete trigger from earlier schema creation
            db.execSQL("DROP TRIGGER IF EXISTS file_index_meta_ad")
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS file_index_meta_bu BEFORE UPDATE ON file_index_meta BEGIN
                    DELETE FROM file_index_fts WHERE docid = old.rowid;
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS file_index_meta_bd BEFORE DELETE ON file_index_meta BEGIN
                    DELETE FROM file_index_fts WHERE docid = old.rowid;
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS file_index_meta_au AFTER UPDATE ON file_index_meta BEGIN
                    INSERT INTO file_index_fts(docid, file_name, extracted_text)
                    VALUES (new.rowid, new.file_name, COALESCE(new.extracted_text, ''));
                END
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS file_index_meta_ai AFTER INSERT ON file_index_meta BEGIN
                    INSERT INTO file_index_fts(docid, file_name, extracted_text)
                    VALUES (new.rowid, new.file_name, COALESCE(new.extracted_text, ''));
                END
                """.trimIndent()
            )
        }
    }
}
