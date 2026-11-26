package com.rhodes.privatechat

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Runs once against the installed old APK, then again after adb install -r. No data writes. */
class HeartbeatUpgradeTest {
    @Test fun captureOrVerifyExistingData() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val output = File(context.getExternalFilesDir(null), "heartbeat-upgrade-baseline.json")
        val result = JSONObject()
        val database = context.getDatabasePath("rhodes_terminal.db")
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name", null).use { tables ->
                while (tables.moveToNext()) {
                    val table = tables.getString(0)
                    val digest = MessageDigest.getInstance("SHA-256")
                    db.rawQuery("SELECT * FROM \"${table.replace("\"", "\"\"")}\" ORDER BY rowid", null).use { cursor ->
                        while (cursor.moveToNext()) for (column in 0 until cursor.columnCount) {
                            digest.update(cursor.getType(column).toByte())
                            val bytes = if (cursor.isNull(column)) byteArrayOf() else if (cursor.getType(column) == android.database.Cursor.FIELD_TYPE_BLOB) cursor.getBlob(column) else cursor.getString(column).toByteArray()
                            digest.update(bytes.size.toString().toByteArray());digest.update(0.toByte());digest.update(bytes)
                        }
                        result.put(table, JSONObject().put("count", cursor.count).put("sha256", digest.digest().joinToString("") { "%02x".format(it) }))
                    }
                }
            }
            result.put("schema", db.version)
        }
        // Compare only user prompt/appearance values; never export their plaintext or API credentials.
        val backend = com.rhodes.privatechat.shared.settings.AndroidSettingsFactory.createSettings()
        val keys = backend.keys.filter { it.startsWith("prompt_") || it == "appearance_skin" }.associateWith { key ->
            runCatching { backend.getString(key, "") }.getOrElse {
                runCatching { backend.getInt(key, 0).toString() }.getOrElse { backend.getBoolean(key, false).toString() }
            }
        }
        val settingsDigest = MessageDigest.getInstance("SHA-256")
        keys.toSortedMap().forEach { (k, v) -> settingsDigest.update("$k=$v\n".toByteArray()) }
        result.put("promptAndSkinCount", keys.size)
        result.put("promptAndSkinHash", settingsDigest.digest().joinToString("") { "%02x".format(it) })
        if (InstrumentationRegistry.getArguments().getString("heartbeatUpgradeStage") == "before") {
            output.writeText(result.toString(2))
        } else {
            assertTrue("Missing pre-upgrade baseline", output.exists())
            val baseline = JSONObject(output.readText())
            baseline.keys().forEach { key -> assertEquals("Upgrade changed $key", baseline.get(key).toString(), result.get(key).toString()) }
            File(context.getExternalFilesDir(null), "heartbeat-upgrade-verified.json").writeText(result.toString(2))
        }
    }
}
