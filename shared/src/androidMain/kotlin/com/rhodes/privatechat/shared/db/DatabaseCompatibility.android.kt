package com.rhodes.privatechat.shared.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

object DatabaseCompatibility {
    private const val DB_NAME = "rhodes_terminal.db"
    private const val TAG = "DbCompatibility"
    // SQLDelight owns migrations 10+. Never advance beyond its last legacy schema here.
    private const val TARGET_VERSION = 9
    private const val SETTINGS_SP = "rhodes_settings"
    private const val DERIVED_CLEAN_KEY = "derived_data_cleaned_for_1_05"
    private const val MESSAGE_TIMESTAMPS_KEY = "chat_message_timestamps_normalized_v1"
    private const val DIAGNOSTIC_PREFS = "rhodes_diagnostics"
    private const val DIAGNOSTIC_KEY = "entries_v1"
    private const val PRE_113_BACKUP_KEY = "pre_113_database_backup_v1"
    private const val PRE_113_RECOVERY_KEY = "pre_113_core_data_recovery_v1"
    private const val FRESH_INSTALL_KEY = "fresh_install_v1"
    private const val BASELINE_KEY = "upgrade_data_baseline_v1"
    private const val VERIFIED_KEY = "upgrade_data_verified_v1"

    fun prepareBeforeOpen(context: Context) {
        val dbFile = context.getDatabasePath(DB_NAME)
        if (!dbFile.exists()) return
        if (isFreshInstall(context)) return
        try {
            backupBefore113(context, dbFile)
            SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                ensureMahjongSavesTable(db)
                captureUpgradeBaseline(context, db)
                val memoryColumnsBefore = existingColumns(db, "memory_anchors")
                val needsMemoryAnchorReset = memoryAnchorCompatibilityColumns.any { it.first !in memoryColumnsBefore }
                val userVersion = db.rawQuery("PRAGMA user_version", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) else 0
                }
                val hasPartialCompatibilityArtifacts = hasPartialCompatibilityArtifacts(db)

                if (userVersion < TARGET_VERSION && hasPartialCompatibilityArtifacts) {
                    // All statements in this branch are additive (CREATE TABLE / ADD COLUMN), so they
                    // are safe to run inside one transaction: a crash mid-way can no longer leave the
                    // database with a half-applied compatibility schema.
                    runAdditiveTransaction(db) {
                        ensureCompatibilitySchema(db)
                        if (tableExists(db, "diaries")) {
                            db.execSQL("DROP INDEX IF EXISTS idx_diaries_operator_date")
                        }
                    }
                    val targetVersion = if (hasFullCompatibilitySchema(db)) TARGET_VERSION else userVersion
                    db.execSQL("PRAGMA user_version = $targetVersion")
                    if (targetVersion < TARGET_VERSION) {
                        recordDiagnostic(
                            context,
                            "Database/CompatibilitySchemaIncomplete",
                            "reported=$userVersion, target=$TARGET_VERSION, keptVersion=$targetVersion, note=核心表或兼容列缺失，交由 SQLDelight 迁移处理"
                        )
                    }
                } else if (!isDerivedDataCleaned(context)) {
                    ensureOperatorsCompatibility(db)
                }

                // Older databases must let SQLDelight run its numbered migrations first; adding
                // their columns here would make those ALTER TABLE statements fail.
                // IMPORTANT: re-read the version instead of reusing the value captured above. The
                // branch just above can advance it to TARGET_VERSION, and deciding from the stale
                // value would skip the core-chat-schema repair for exactly those databases.
                val effectiveUserVersion = currentUserVersion(db)
                if (effectiveUserVersion >= TARGET_VERSION) {
                    // A prior interrupted upgrade can leave the database version advanced while
                    // its core chat tables are absent or incomplete. Repair only additive schema
                    // here; never delete rows or advance user_version.
                    runAdditiveTransaction(db) {
                        ensureCoreChatSchema(db)
                        ensureCompatibilitySchema(db)
                    }
                    // Only repair the new column once its numbered migration is already marked applied.
                    // Older schemas must let 24.sqm add it, otherwise ALTER TABLE would duplicate it.
                    if (effectiveUserVersion >= 25 && tableExists(db, "chat_messages") && "quoteJson" !in existingColumns(db, "chat_messages")) {
                        db.execSQL("ALTER TABLE chat_messages ADD COLUMN quoteJson TEXT")
                    }
                    advanceUserVersionIfSchemaComplete(db, effectiveUserVersion)
                }
                normalizeLegacyMessageTimestamps(context, db)
                val operatorCount = tableCount(db, "operators")
                val sessionCount = tableCount(db, "chat_sessions")
                val messageCount = tableCount(db, "chat_messages")
                verifyUpgradeData(context, db, operatorCount, sessionCount, messageCount)
                recordDiagnostic(context, "Database/CoreSchemaReady", "userVersion=$effectiveUserVersion, operators=${existingColumns(db, "operators").size}, sessions=${existingColumns(db, "chat_sessions").size}, messages=${existingColumns(db, "chat_messages").size}, operatorCount=$operatorCount, sessionCount=$sessionCount, messageCount=$messageCount")
                recordDiagnostic(context, "Special/DatabaseReady", "dbExists=true, userVersion=$effectiveUserVersion, operatorCount=$operatorCount, sessionCount=$sessionCount, messageCount=$messageCount")
            }
        } catch (e: Exception) {
            Log.e(TAG, "数据库兼容准备失败: ${e.message}", e)
            recordDiagnostic(context, "Database/CompatibilityFailed", "error=${e.javaClass.simpleName}:${e.message?.take(180)}")
            recordDiagnostic(context, "Special/DatabaseFailed", "stage=prepareBeforeOpen, error=${e.javaClass.simpleName}:${e.message?.take(180)}")
        }
    }

    /** Preserve the last database before the first 1.13 compatibility pass. */
    private fun backupBefore113(context: Context, dbFile: File) {
        val prefs = context.getSharedPreferences(SETTINGS_SP, Context.MODE_PRIVATE)
        if (prefs.getBoolean(PRE_113_BACKUP_KEY, false)) return
        val backup = File(dbFile.parentFile, "$DB_NAME.pre_1_13")
        if (backup.exists() && backup.length() > 0L && isDatabaseHealthy(backup)) {
            prefs.edit().putBoolean(PRE_113_BACKUP_KEY, true).apply()
            return
        }
        val temp = File(dbFile.parentFile, "$DB_NAME.pre_1_13.tmp")
        try {
            // Flush WAL content before copying the file so the emergency backup is self-contained.
            SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { checkpoint ->
                    if (!checkpoint.moveToFirst() || checkpoint.getInt(0) != 0) {
                        throw IllegalStateException("无法完成数据库 WAL 检查点")
                    }
                }
            }
            FileInputStream(dbFile).use { input ->
                FileOutputStream(temp).use { output -> input.copyTo(output) }
            }
            if (!isDatabaseHealthy(temp)) throw IllegalStateException("升级前数据库备份校验失败")
            if (backup.exists()) backup.delete()
            if (!temp.renameTo(backup)) throw IllegalStateException("无法保存升级前数据库备份")
            prefs.edit().putBoolean(PRE_113_BACKUP_KEY, true).apply()
            recordDiagnostic(context, "Database/Pre113Backup", "path=${backup.name}, bytes=${backup.length()}")
        } catch (e: Exception) {
            temp.delete()
            recordDiagnostic(context, "Database/Pre113BackupFailed", "error=${e.javaClass.simpleName}:${e.message?.take(120)}")
        }
    }

    private fun recordDiagnostic(context: Context, tag: String, message: String) {
        try {
            val prefs = context.getSharedPreferences(DIAGNOSTIC_PREFS, Context.MODE_PRIVATE)
            val item = "${System.currentTimeMillis()}\tDiagnostic/$tag\t${message.replace('\n', ' ').replace('\t', ' ')}"
            val entries = prefs.getString(DIAGNOSTIC_KEY, "").orEmpty().lineSequence()
                .filter { it.isNotBlank() }.toMutableList()
            entries.add(item)
            prefs.edit().putString(DIAGNOSTIC_KEY, entries.takeLast(100).joinToString("\n")).apply()
        } catch (_: Exception) {
            // Diagnostics must never block opening the user's database.
        }
    }

    private fun captureUpgradeBaseline(context: Context, db: SQLiteDatabase) {
        val prefs = context.getSharedPreferences(SETTINGS_SP, Context.MODE_PRIVATE)
        if (prefs.contains(BASELINE_KEY)) return
        val baseline = listOf("operators", "chat_sessions", "chat_messages", "memories", "memory_items", "memory_anchors", "relationships", "chat_archives")
            .joinToString(",") { "$it=${tableCount(db, it)}" }
        prefs.edit().putString(BASELINE_KEY, baseline).commit()
        recordDiagnostic(context, "Database/UpgradeBaseline", baseline)
    }

    private fun verifyUpgradeData(context: Context, db: SQLiteDatabase, operators: Long, sessions: Long, messages: Long) {
        val prefs = context.getSharedPreferences(SETTINGS_SP, Context.MODE_PRIVATE)
        val baseline = prefs.getString(BASELINE_KEY, "").orEmpty()
        if (baseline.isBlank() || prefs.getBoolean(VERIFIED_KEY, false)) return
        val orphanMessages = if (tableExists(db, "chat_messages") && tableExists(db, "chat_sessions")) {
            db.rawQuery("SELECT COUNT(*) FROM chat_messages m LEFT JOIN chat_sessions s ON s.id = m.sessionId WHERE s.id IS NULL", null).use { if (it.moveToFirst()) it.getLong(0) else -1L }
        } else -1L
        val orphanPrivateSessions = if (tableExists(db, "chat_sessions") && tableExists(db, "operators")) {
            db.rawQuery("SELECT COUNT(*) FROM chat_sessions s LEFT JOIN operators o ON o.id = s.operatorId WHERE s.operatorId NOT LIKE 'group_%' AND o.id IS NULL", null).use { if (it.moveToFirst()) it.getLong(0) else -1L }
        } else -1L
        val integrity = db.rawQuery("PRAGMA integrity_check", null).use { if (it.moveToFirst()) it.getString(0) else "unknown" }
        val baselineCounts = baseline.split(',').associate { entry ->
            val (name, count) = entry.split('=', limit = 2)
            name to count.toLongOrNull().orEmptyCount()
        }
        val currentCounts = mapOf(
            "operators" to operators,
            "chat_sessions" to sessions,
            "chat_messages" to messages,
            "memories" to tableCount(db, "memories"),
            "memory_items" to tableCount(db, "memory_items"),
            "memory_anchors" to tableCount(db, "memory_anchors"),
            "relationships" to tableCount(db, "relationships"),
            "chat_archives" to tableCount(db, "chat_archives")
        )
        val reducedTables = baselineCounts.filter { (table, before) -> before >= 0 && (currentCounts[table] ?: -1L) < before }.keys
        val report = "baseline=$baseline, after=${currentCounts.entries.joinToString(",") { "${it.key}=${it.value}" }}, reduced=${reducedTables.joinToString("|")}, orphanMessages=$orphanMessages, orphanPrivateSessions=$orphanPrivateSessions, integrity=$integrity"
        val valid = integrity.equals("ok", true) && orphanMessages == 0L && orphanPrivateSessions == 0L && reducedTables.isEmpty()
        recordDiagnostic(context, if (valid) "Database/UpgradeVerified" else "Database/UpgradeVerificationFailed", report)
        if (valid) prefs.edit().putBoolean(VERIFIED_KEY, true).commit()
    }

    private fun Long?.orEmptyCount(): Long = this ?: -1L

    private fun isDatabaseHealthy(file: File): Boolean = try {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("PRAGMA integrity_check", null).use { it.moveToFirst() && it.getString(0).equals("ok", true) }
        }
    } catch (_: Exception) {
        false
    }

    fun markDerivedDataCleaned(context: Context) {
        context.getSharedPreferences(SETTINGS_SP, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(DERIVED_CLEAN_KEY, true)
            .apply()
    }

    /**
     * Restores only rows missing from the live database after SQLDelight has completed its
     * migrations. The upgrade backup is the source of truth for data removed by an earlier
     * 1.13 build; current rows are never replaced.
     */
    fun restoreMissingCoreDataFromPre113Backup(context: Context) {
        if (isFreshInstall(context)) return
        val prefs = context.getSharedPreferences(SETTINGS_SP, Context.MODE_PRIVATE)
        if (prefs.getBoolean(PRE_113_RECOVERY_KEY, false)) return

        val dbFile = context.getDatabasePath(DB_NAME)
        val backup = File(dbFile.parentFile, "$DB_NAME.pre_1_13")
        if (!dbFile.exists() || !backup.exists() || backup.length() == 0L || !isDatabaseHealthy(backup)) return

        var restoredOperators = 0L
        var restoredSessions = 0L
        var restoredMessages = 0L
        var restoredGroupMembers = 0
        try {
            SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.execSQL("ATTACH DATABASE ? AS pre113", arrayOf(backup.path))
                try {
                    if (!hasCoreBackupTables(db)) return
                    db.beginTransaction()
                    try {
                        restoredOperators = insertMissingRows(db, "operators", operatorColumns)
                        restoredSessions = insertMissingRows(db, "chat_sessions", sessionColumns)
                        restoredMessages = insertMissingRows(db, "chat_messages", messageColumns)
                        restoredGroupMembers = mergeMissingGroupMembers(db)
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                } finally {
                    db.execSQL("DETACH DATABASE pre113")
                }
            }
            prefs.edit().putBoolean(PRE_113_RECOVERY_KEY, true).commit()
            recordDiagnostic(
                context,
                "Database/Pre113CoreRecovery",
                "operators=$restoredOperators,sessions=$restoredSessions,messages=$restoredMessages,groupMembers=$restoredGroupMembers"
            )
        } catch (e: Exception) {
            recordDiagnostic(context, "Database/Pre113CoreRecoveryFailed", "error=${e.javaClass.simpleName}:${e.message?.take(180)}")
        }
    }

    private fun hasCoreBackupTables(db: SQLiteDatabase): Boolean = listOf("operators", "chat_sessions", "chat_messages")
        .all { table ->
            db.rawQuery("SELECT name FROM pre113.sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { it.moveToFirst() }
        }

    private fun isFreshInstall(context: Context): Boolean = context
        .getSharedPreferences(SETTINGS_SP, Context.MODE_PRIVATE)
        .getBoolean(FRESH_INSTALL_KEY, false)

    private fun insertMissingRows(db: SQLiteDatabase, table: String, columns: List<String>): Long {
        val columnList = columns.joinToString(", ")
        val before = tableCount(db, table)
        db.execSQL("INSERT OR IGNORE INTO $table ($columnList) SELECT $columnList FROM pre113.$table")
        return (tableCount(db, table) - before).coerceAtLeast(0L)
    }

    /** Preserve both the old member list and any members added after the upgrade. */
    private fun mergeMissingGroupMembers(db: SQLiteDatabase): Int {
        var restored = 0
        db.rawQuery(
            "SELECT id, members FROM pre113.chat_sessions WHERE operatorId LIKE 'group_%'",
            null
        ).use { source ->
            while (source.moveToNext()) {
                val groupId = source.getString(0)
                val backupMembers = source.getString(1).orEmpty().split(',').map(String::trim).filter(String::isNotBlank)
                val currentMembers = db.rawQuery("SELECT members FROM chat_sessions WHERE id=?", arrayOf(groupId)).use { current ->
                    if (current.moveToFirst()) current.getString(0).orEmpty().split(',').map(String::trim).filter(String::isNotBlank) else emptyList()
                }
                if (currentMembers.isEmpty() && backupMembers.isEmpty()) continue
                val merged = (backupMembers + currentMembers).distinct()
                val added = merged.count { it !in currentMembers }
                if (added > 0) {
                    db.execSQL("UPDATE chat_sessions SET members=? WHERE id=?", arrayOf(merged.joinToString(","), groupId))
                    restored += added
                }
            }
        }
        return restored
    }

    private val operatorColumns = listOf(
        "id", "name", "title", "description", "gender", "avatarUri", "location", "activity", "emotion", "intimacy",
        "privatePrompt", "groupPrompt", "memoryInjection", "userRelation", "lmb", "attack", "defense", "meldPref",
        "activityLevel", "voiceName", "voiceSpeed", "voicePitch"
    )
    private val sessionColumns = listOf(
        "id", "operatorId", "operatorName", "lastMessage", "lastTime", "mode", "isPinned", "unreadCount",
        "members", "rules", "avatarUri", "mutedMembers"
    )
    private val messageColumns = listOf(
        "id", "sessionId", "senderId", "senderName", "content", "type", "mode", "emotion", "activity", "location",
        "narration", "segmentGroup", "intimacyChange", "timestamp", "isMe"
    )

    private fun isDerivedDataCleaned(context: Context): Boolean = try {
        context.getSharedPreferences(SETTINGS_SP, Context.MODE_PRIVATE)
            .getBoolean(DERIVED_CLEAN_KEY, false)
    } catch (_: Exception) {
        false
    }

    private fun advanceUserVersionIfSchemaComplete(db: SQLiteDatabase, userVersion: Int) {
        if (userVersion >= TARGET_VERSION) return
        if (!tableExists(db, "memory_items")) return
        val miColumns = existingColumns(db, "memory_items")
        if ("topicKey" in miColumns) {
            db.execSQL("PRAGMA user_version = $TARGET_VERSION")
        }
    }

    /** Reads the version that is actually stored now, instead of trusting an earlier snapshot. */
    private fun currentUserVersion(db: SQLiteDatabase): Int = db.rawQuery("PRAGMA user_version", null).use { cursor ->
        if (cursor.moveToFirst()) cursor.getInt(0) else 0
    }

    /**
     * Runs additive schema repair (CREATE TABLE IF NOT EXISTS / ALTER TABLE ADD COLUMN) as one unit.
     * Nested calls are tolerated, so this stays safe if a caller already opened a transaction.
     */
    private inline fun runAdditiveTransaction(db: SQLiteDatabase, block: () -> Unit) {
        if (db.inTransaction()) {
            block()
            return
        }
        db.beginTransaction()
        try {
            block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun ensureCompatibilitySchema(db: SQLiteDatabase) {
        ensureMahjongSavesTable(db)
        ensureOperatorsCompatibility(db)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS daily_deliveries (
                deliveryId TEXT NOT NULL PRIMARY KEY,
                status TEXT NOT NULL DEFAULT 'pending',
                updatedAt INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS chat_display_events (
                messageId INTEGER NOT NULL,
                segmentIndex INTEGER NOT NULL DEFAULT -1,
                sessionId TEXT NOT NULL,
                revealOrder INTEGER NOT NULL,
                PRIMARY KEY (messageId, segmentIndex)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_chat_display_events_session_order ON chat_display_events(sessionId, revealOrder)")
        ensureColumns(
            db = db,
            table = "memory_anchors",
            createSql = """
                CREATE TABLE IF NOT EXISTS memory_anchors (
                    id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                    sessionId TEXT NOT NULL,
                    operatorId TEXT NOT NULL,
                    type TEXT NOT NULL,
                    content TEXT NOT NULL,
                    isPrivate INTEGER NOT NULL DEFAULT 0,
                    createdAt INTEGER NOT NULL DEFAULT 0,
                    expiresAt INTEGER NOT NULL DEFAULT 0,
                    source TEXT NOT NULL DEFAULT '',
                    sourceName TEXT NOT NULL DEFAULT '',
                    sourceActor TEXT NOT NULL DEFAULT '',
                    sourceTarget TEXT NOT NULL DEFAULT '',
                    importance TEXT NOT NULL DEFAULT '',
                    knownFrom TEXT NOT NULL DEFAULT ''
                )
            """.trimIndent(),
            columns = memoryAnchorCompatibilityColumns
        )
        ensureColumns(
            db = db,
            table = "memory_source_queue",
            createSql = """
                CREATE TABLE IF NOT EXISTS memory_source_queue (
                    id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                    sourceKind TEXT NOT NULL, ownerType TEXT NOT NULL, ownerId TEXT NOT NULL,
                    sourceRefId TEXT NOT NULL, contentText TEXT NOT NULL, timestamp INTEGER NOT NULL DEFAULT 0,
                    processedL1 INTEGER NOT NULL DEFAULT 0, processedVector INTEGER NOT NULL DEFAULT 0,
                    status TEXT NOT NULL DEFAULT 'pending', retryCount INTEGER NOT NULL DEFAULT 0,
                    nextRetryAt INTEGER NOT NULL DEFAULT 0, leaseUntil INTEGER NOT NULL DEFAULT 0,
                    claimToken TEXT NOT NULL DEFAULT '', lastError TEXT NOT NULL DEFAULT '', createdAt INTEGER NOT NULL DEFAULT 0
                )
            """.trimIndent(),
            columns = listOf(
                "status" to "TEXT NOT NULL DEFAULT 'pending'", "retryCount" to "INTEGER NOT NULL DEFAULT 0",
                "nextRetryAt" to "INTEGER NOT NULL DEFAULT 0", "leaseUntil" to "INTEGER NOT NULL DEFAULT 0",
                "claimToken" to "TEXT NOT NULL DEFAULT ''", "lastError" to "TEXT NOT NULL DEFAULT ''"
            )
        )
        db.execSQL("""
            DELETE FROM memory_source_queue
            AS duplicate
            WHERE EXISTS (
                SELECT 1 FROM memory_source_queue AS preferred
                WHERE preferred.sourceKind = duplicate.sourceKind
                  AND preferred.ownerType = duplicate.ownerType
                  AND preferred.ownerId = duplicate.ownerId
                  AND preferred.sourceRefId = duplicate.sourceRefId
                  AND preferred.contentText = duplicate.contentText
                  AND preferred.timestamp = duplicate.timestamp
                  AND (
                    preferred.processedL1 > duplicate.processedL1
                    OR (preferred.processedL1 = duplicate.processedL1 AND preferred.id < duplicate.id)
                  )
            )
        """.trimIndent())
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS memory_source_queue_identity ON memory_source_queue(sourceKind, ownerType, ownerId, sourceRefId, contentText, timestamp)")
        ensureColumns(
            db = db,
            table = "memory_items",
            createSql = """
                CREATE TABLE IF NOT EXISTS memory_items (
                    id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                    ownerType TEXT NOT NULL, ownerId TEXT NOT NULL,
                    memoryLevel TEXT NOT NULL, memoryType TEXT NOT NULL,
                    sourceKind TEXT NOT NULL, sourceRefId TEXT NOT NULL DEFAULT '',
                    sessionId TEXT NOT NULL DEFAULT '', content TEXT NOT NULL,
                    nickname TEXT NOT NULL DEFAULT '', importance INTEGER NOT NULL DEFAULT 0,
                    privacy TEXT, unmetNeed INTEGER NOT NULL DEFAULT 0,
                    location TEXT, emotionValence TEXT NOT NULL DEFAULT 'neutral',
                    eventTime TEXT, createdAt INTEGER NOT NULL DEFAULT 0,
                    updatedAt INTEGER NOT NULL DEFAULT 0,
                    expiresAt INTEGER NOT NULL DEFAULT 9223372036854775807,
                    status TEXT NOT NULL DEFAULT 'active',
                    scheduledTime TEXT, action TEXT NOT NULL DEFAULT '',
                    careType TEXT NOT NULL DEFAULT '',
                    topicKey TEXT NOT NULL DEFAULT '', sourceActor TEXT NOT NULL DEFAULT '',
                    sourceTarget TEXT NOT NULL DEFAULT '', lastUsedAt INTEGER NOT NULL DEFAULT 0,
                    usedCount INTEGER NOT NULL DEFAULT 0, confidence REAL NOT NULL DEFAULT 0.8,
                    rawJson TEXT NOT NULL DEFAULT '', vectorId TEXT NOT NULL DEFAULT ''
                )
            """.trimIndent(),
            columns = memoryItemCompatibilityColumns
        )
        val newTables = mapOf(
            "mahjong_saves" to """
                CREATE TABLE IF NOT EXISTS mahjong_saves (
                    id TEXT NOT NULL PRIMARY KEY DEFAULT 'current',
                    saveJson TEXT NOT NULL,
                    ruleType TEXT NOT NULL DEFAULT '',
                    savedAt INTEGER NOT NULL DEFAULT 0
                )
            """.trimIndent(),
            "memory_batches" to """
                CREATE TABLE IF NOT EXISTS memory_batches (
                    id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                    ownerType TEXT NOT NULL, ownerId TEXT NOT NULL,
                    sourceKind TEXT NOT NULL, targetLevel TEXT NOT NULL,
                    inputCount INTEGER NOT NULL DEFAULT 0, outputCount INTEGER NOT NULL DEFAULT 0,
                    windowStart INTEGER NOT NULL DEFAULT 0, windowEnd INTEGER NOT NULL DEFAULT 0,
                    promptVersion TEXT NOT NULL DEFAULT 'v1',
                    status TEXT NOT NULL DEFAULT 'done', createdAt INTEGER NOT NULL DEFAULT 0
                )
            """.trimIndent(),
            "memory_source_queue" to """
                CREATE TABLE IF NOT EXISTS memory_source_queue (
                    id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                    sourceKind TEXT NOT NULL, ownerType TEXT NOT NULL, ownerId TEXT NOT NULL,
                    sourceRefId TEXT NOT NULL, contentText TEXT NOT NULL,
                    timestamp INTEGER NOT NULL DEFAULT 0,
                    processedL1 INTEGER NOT NULL DEFAULT 0, processedVector INTEGER NOT NULL DEFAULT 0,
                    createdAt INTEGER NOT NULL DEFAULT 0
                )
            """.trimIndent(),
            "memory_links" to """
                CREATE TABLE IF NOT EXISTS memory_links (
                    id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                    parentMemoryId INTEGER NOT NULL, childMemoryId INTEGER NOT NULL,
                    linkType TEXT NOT NULL DEFAULT 'merge', createdAt INTEGER NOT NULL DEFAULT 0
                )
            """.trimIndent(),
            "vector_memories" to """
                CREATE TABLE IF NOT EXISTS vector_memories (
                    id TEXT NOT NULL PRIMARY KEY,
                    ownerType TEXT NOT NULL, ownerId TEXT NOT NULL,
                    sourceType TEXT NOT NULL, sourceId TEXT NOT NULL,
                    content TEXT NOT NULL, importance REAL NOT NULL DEFAULT 0,
                    embeddingJson TEXT NOT NULL DEFAULT '[]', tags TEXT NOT NULL DEFAULT '',
                    visibility TEXT NOT NULL DEFAULT 'public', embeddingSignature TEXT NOT NULL DEFAULT '',
                    createdAt INTEGER NOT NULL DEFAULT 0,
                    expiresAt INTEGER NOT NULL DEFAULT 9223372036854775807
                )
            """.trimIndent()
        )
        for ((table, ddl) in newTables) {
            if (!tableExists(db, table)) {
                db.execSQL(ddl)
            }
        }
        if (tableExists(db, "vector_memories") && "embeddingSignature" !in existingColumns(db, "vector_memories")) {
            db.execSQL("ALTER TABLE vector_memories ADD COLUMN embeddingSignature TEXT NOT NULL DEFAULT ''")
        }
    }

    /** Gives legacy rows with the schema default timestamp a stable chronological position. */
    private fun normalizeLegacyMessageTimestamps(context: Context, db: SQLiteDatabase) {
        val prefs = context.getSharedPreferences(SETTINGS_SP, Context.MODE_PRIVATE)
        if (prefs.getBoolean(MESSAGE_TIMESTAMPS_KEY, false) || !tableExists(db, "chat_messages")) return
        data class LegacyMessage(val id: Long, val timestamp: Long)
        val rowsBySession = linkedMapOf<String, MutableList<LegacyMessage>>()
        db.rawQuery("SELECT sessionId, id, timestamp FROM chat_messages ORDER BY sessionId ASC, id ASC", null).use { cursor ->
            val sessionIndex = cursor.getColumnIndexOrThrow("sessionId")
            val idIndex = cursor.getColumnIndexOrThrow("id")
            val timestampIndex = cursor.getColumnIndexOrThrow("timestamp")
            while (cursor.moveToNext()) {
                rowsBySession.getOrPut(cursor.getString(sessionIndex)) { mutableListOf() }
                    .add(LegacyMessage(cursor.getLong(idIndex), cursor.getLong(timestampIndex)))
            }
        }
        rowsBySession.forEach { (sessionId, messages) ->
            if (messages.none { it.timestamp <= 0L }) return@forEach
            // There is no safe calendar position to invent when every row lacks a timestamp.
            // The stable id ordering already fixes display order without changing the date.
            if (messages.all { it.timestamp <= 0L }) return@forEach
            val sessionLastTimeValue: Long = db.rawQuery("SELECT lastTime FROM chat_sessions WHERE id = ?", arrayOf(sessionId)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            }
            val sessionLastTime: Long = if (sessionLastTimeValue > 0L) sessionLastTimeValue else System.currentTimeMillis()
            var index = 0
            while (index < messages.size) {
                if (messages[index].timestamp > 0L) {
                    index++
                    continue
                }
                val start = index
                while (index < messages.size && messages[index].timestamp <= 0L) index++
                val endExclusive = index
                val previous = messages.getOrNull(start - 1)?.timestamp?.takeIf { it > 0L }
                val next = messages.getOrNull(endExclusive)?.timestamp?.takeIf { it > 0L }
                val count = endExclusive - start
                val firstTimestamp = when {
                    previous != null && next != null && next > previous -> previous + (next - previous) / (count + 1)
                    previous != null -> previous + 1_000L
                    next != null -> (next - count * 1_000L).coerceAtLeast(1L)
                    else -> (sessionLastTime - count * 1_000L).coerceAtLeast(1L)
                }
                for (offset in 0 until count) {
                    val timestamp: Long = when {
                        previous != null && next != null && next > previous -> previous + (next - previous) * (offset + 1) / (count + 1)
                        else -> firstTimestamp + offset * 1_000L
                    }
                    db.execSQL("UPDATE chat_messages SET timestamp = ? WHERE sessionId = ? AND id = ? AND timestamp <= 0", arrayOf<Any>(timestamp, sessionId, messages[start + offset].id))
                }
            }
        }
        prefs.edit().putBoolean(MESSAGE_TIMESTAMPS_KEY, true).apply()
    }

    private fun ensureMahjongSavesTable(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS mahjong_saves (
                id TEXT NOT NULL PRIMARY KEY DEFAULT 'current',
                saveJson TEXT NOT NULL,
                ruleType TEXT NOT NULL DEFAULT '',
                savedAt INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
    }

    private fun ensureCoreChatSchema(db: SQLiteDatabase) {
        ensureColumns(
            db = db,
            table = "operators",
            createSql = """
                CREATE TABLE IF NOT EXISTS operators (
                    id TEXT NOT NULL PRIMARY KEY,
                    name TEXT NOT NULL,
                    title TEXT NOT NULL DEFAULT '', description TEXT NOT NULL DEFAULT '',
                    gender TEXT NOT NULL DEFAULT '', avatarUri TEXT NOT NULL DEFAULT '',
                    location TEXT NOT NULL DEFAULT '宿舍', activity TEXT NOT NULL DEFAULT '休息',
                    emotion TEXT NOT NULL DEFAULT '平静', intimacy INTEGER NOT NULL DEFAULT 0,
                    privatePrompt TEXT NOT NULL DEFAULT '', groupPrompt TEXT NOT NULL DEFAULT '',
                    memoryInjection TEXT NOT NULL DEFAULT '', userRelation TEXT NOT NULL DEFAULT '',
                    lmb INTEGER NOT NULL DEFAULT 10000, attack REAL NOT NULL DEFAULT 0.5,
                    defense REAL NOT NULL DEFAULT 0.5, meldPref TEXT NOT NULL DEFAULT 'medium',
                    activityLevel REAL NOT NULL DEFAULT 0.5, voiceName TEXT NOT NULL DEFAULT '',
                    voiceSpeed TEXT NOT NULL DEFAULT '', voicePitch TEXT NOT NULL DEFAULT ''
                )
            """.trimIndent(),
            columns = listOf(
                "title" to "TEXT NOT NULL DEFAULT ''", "description" to "TEXT NOT NULL DEFAULT ''",
                "gender" to "TEXT NOT NULL DEFAULT ''", "avatarUri" to "TEXT NOT NULL DEFAULT ''",
                "location" to "TEXT NOT NULL DEFAULT '宿舍'", "activity" to "TEXT NOT NULL DEFAULT '休息'",
                "emotion" to "TEXT NOT NULL DEFAULT '平静'", "intimacy" to "INTEGER NOT NULL DEFAULT 0",
                "privatePrompt" to "TEXT NOT NULL DEFAULT ''", "groupPrompt" to "TEXT NOT NULL DEFAULT ''",
                "memoryInjection" to "TEXT NOT NULL DEFAULT ''", "userRelation" to "TEXT NOT NULL DEFAULT ''",
                "lmb" to "INTEGER NOT NULL DEFAULT 10000", "attack" to "REAL NOT NULL DEFAULT 0.5",
                "defense" to "REAL NOT NULL DEFAULT 0.5", "meldPref" to "TEXT NOT NULL DEFAULT 'medium'",
                "activityLevel" to "REAL NOT NULL DEFAULT 0.5", "voiceName" to "TEXT NOT NULL DEFAULT ''",
                "voiceSpeed" to "TEXT NOT NULL DEFAULT ''", "voicePitch" to "TEXT NOT NULL DEFAULT ''"
            )
        )
        ensureColumns(
            db = db,
            table = "chat_sessions",
            createSql = """
                CREATE TABLE IF NOT EXISTS chat_sessions (
                    id TEXT NOT NULL PRIMARY KEY, operatorId TEXT NOT NULL, operatorName TEXT NOT NULL,
                    lastMessage TEXT NOT NULL DEFAULT '', lastTime INTEGER NOT NULL DEFAULT 0,
                    mode TEXT NOT NULL DEFAULT 'online', isPinned INTEGER NOT NULL DEFAULT 0,
                    unreadCount INTEGER NOT NULL DEFAULT 0, members TEXT NOT NULL DEFAULT '',
                    rules TEXT NOT NULL DEFAULT '', avatarUri TEXT NOT NULL DEFAULT '', mutedMembers TEXT NOT NULL DEFAULT ''
                )
            """.trimIndent(),
            columns = listOf(
                "operatorName" to "TEXT NOT NULL DEFAULT ''", "lastMessage" to "TEXT NOT NULL DEFAULT ''",
                "lastTime" to "INTEGER NOT NULL DEFAULT 0", "mode" to "TEXT NOT NULL DEFAULT 'online'",
                "isPinned" to "INTEGER NOT NULL DEFAULT 0", "unreadCount" to "INTEGER NOT NULL DEFAULT 0",
                "members" to "TEXT NOT NULL DEFAULT ''", "rules" to "TEXT NOT NULL DEFAULT ''",
                "avatarUri" to "TEXT NOT NULL DEFAULT ''", "mutedMembers" to "TEXT NOT NULL DEFAULT ''"
            )
        )
        ensureColumns(
            db = db,
            table = "chat_messages",
            createSql = """
                CREATE TABLE IF NOT EXISTS chat_messages (
                    id INTEGER NOT NULL PRIMARY KEY, sessionId TEXT NOT NULL, senderId TEXT NOT NULL DEFAULT '',
                    senderName TEXT NOT NULL, content TEXT NOT NULL, type TEXT NOT NULL DEFAULT 'text',
                    mode TEXT NOT NULL DEFAULT 'online', emotion TEXT NOT NULL DEFAULT '', activity TEXT NOT NULL DEFAULT '',
                    location TEXT NOT NULL DEFAULT '', narration TEXT NOT NULL DEFAULT '', segmentGroup TEXT NOT NULL DEFAULT '',
                    intimacyChange INTEGER NOT NULL DEFAULT 0, timestamp INTEGER NOT NULL DEFAULT 0, isMe INTEGER NOT NULL DEFAULT 0
                )
            """.trimIndent(),
            columns = listOf(
                "senderId" to "TEXT NOT NULL DEFAULT ''", "type" to "TEXT NOT NULL DEFAULT 'text'",
                "mode" to "TEXT NOT NULL DEFAULT 'online'", "emotion" to "TEXT NOT NULL DEFAULT ''",
                "activity" to "TEXT NOT NULL DEFAULT ''", "location" to "TEXT NOT NULL DEFAULT ''",
                "narration" to "TEXT NOT NULL DEFAULT ''", "segmentGroup" to "TEXT NOT NULL DEFAULT ''",
                "intimacyChange" to "INTEGER NOT NULL DEFAULT 0", "timestamp" to "INTEGER NOT NULL DEFAULT 0",
                "isMe" to "INTEGER NOT NULL DEFAULT 0"
            )
        )
        Log.i(TAG, "核心聊天表已检查: operators=${existingColumns(db, "operators").size}, sessions=${existingColumns(db, "chat_sessions").size}, messages=${existingColumns(db, "chat_messages").size}")
    }

    private fun ensureOperatorsCompatibility(db: SQLiteDatabase) {
        if (!tableExists(db, "operators")) return
        ensureColumns(
            db = db,
            table = "operators",
            createSql = """
                CREATE TABLE IF NOT EXISTS operators (
                    id TEXT NOT NULL PRIMARY KEY,
                    name TEXT NOT NULL,
                    title TEXT NOT NULL DEFAULT '',
                    description TEXT NOT NULL DEFAULT '',
                    gender TEXT NOT NULL DEFAULT '',
                    avatarUri TEXT NOT NULL DEFAULT '',
                    location TEXT NOT NULL DEFAULT '宿舍',
                    activity TEXT NOT NULL DEFAULT '休息',
                    emotion TEXT NOT NULL DEFAULT '平静',
                    intimacy INTEGER NOT NULL DEFAULT 0,
                    privatePrompt TEXT NOT NULL DEFAULT '',
                    groupPrompt TEXT NOT NULL DEFAULT '',
                    memoryInjection TEXT NOT NULL DEFAULT '',
                    userRelation TEXT NOT NULL DEFAULT '',
                    lmb INTEGER NOT NULL DEFAULT 10000,
                    attack REAL NOT NULL DEFAULT 0.5,
                    defense REAL NOT NULL DEFAULT 0.5,
                    meldPref TEXT NOT NULL DEFAULT 'medium',
                    activityLevel REAL NOT NULL DEFAULT 0.5
                )
            """.trimIndent(),
            columns = listOf(
                "activityLevel" to "REAL NOT NULL DEFAULT 0.5",
                "gender" to "TEXT NOT NULL DEFAULT ''",
                "memoryInjection" to "TEXT NOT NULL DEFAULT ''",
                "voiceName" to "TEXT NOT NULL DEFAULT ''",
                "voiceSpeed" to "TEXT NOT NULL DEFAULT ''",
                "voicePitch" to "TEXT NOT NULL DEFAULT ''",
            )
        )
    }

    private fun hasFullCompatibilitySchema(db: SQLiteDatabase): Boolean {
        // Raising user_version tells SQLDelight that migrations up to TARGET_VERSION are already
        // applied. That is only safe when the tables those migrations operate on exist; otherwise the
        // first migration touching a missing table throws and the database can never be opened.
        if (!tableExists(db, "operators")) return false
        if (!tableExists(db, "chat_sessions")) return false
        if (!tableExists(db, "chat_messages")) return false
        if (!tableExists(db, "diaries")) return false
        val memoryColumns = existingColumns(db, "memory_anchors")
        val operatorColumns = existingColumns(db, "operators")
        return memoryAnchorCompatibilityColumns.all { it.first in memoryColumns } &&
            (operatorColumns.isEmpty() || "memoryInjection" in operatorColumns)
    }

    private fun hasPartialCompatibilityArtifacts(db: SQLiteDatabase): Boolean {
        val memoryColumns = existingColumns(db, "memory_anchors")
        val compatibilityMemoryColumns = memoryAnchorCompatibilityColumns.map { it.first }
        return memoryColumns.any { it in compatibilityMemoryColumns }
    }

    private val memoryAnchorCompatibilityColumns = listOf(
        "source" to "TEXT NOT NULL DEFAULT ''",
        "sourceName" to "TEXT NOT NULL DEFAULT ''",
        "sourceActor" to "TEXT NOT NULL DEFAULT ''",
        "sourceTarget" to "TEXT NOT NULL DEFAULT ''",
        "importance" to "TEXT NOT NULL DEFAULT ''",
        "knownFrom" to "TEXT NOT NULL DEFAULT ''"
    )

    private val memoryItemCompatibilityColumns = listOf(
        "topicKey" to "TEXT NOT NULL DEFAULT ''",
        "sourceActor" to "TEXT NOT NULL DEFAULT ''",
        "sourceTarget" to "TEXT NOT NULL DEFAULT ''",
        "lastUsedAt" to "INTEGER NOT NULL DEFAULT 0",
        "usedCount" to "INTEGER NOT NULL DEFAULT 0",
        "confidence" to "REAL NOT NULL DEFAULT 0.8"
    )

    private fun ensureColumns(
        db: SQLiteDatabase,
        table: String,
        createSql: String,
        columns: List<Pair<String, String>>
    ) {
        db.execSQL(createSql)
        val existing = existingColumns(db, table)
        for ((name, definition) in columns) {
            if (name !in existing) {
                db.execSQL("ALTER TABLE $table ADD COLUMN $name $definition")
            }
        }
    }

    private fun tableExists(db: SQLiteDatabase, table: String): Boolean =
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { cursor ->
            cursor.moveToFirst()
        }

    private fun tableCount(db: SQLiteDatabase, table: String): Long =
        if (!tableExists(db, table)) -1L else db.rawQuery("SELECT COUNT(*) FROM $table", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else -1L
        }

    private fun existingColumns(db: SQLiteDatabase, table: String): Set<String> {
        if (!tableExists(db, table)) return emptySet()
        val existing = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIndex >= 0) existing.add(cursor.getString(nameIndex))
            }
        }
        return existing
    }
}
