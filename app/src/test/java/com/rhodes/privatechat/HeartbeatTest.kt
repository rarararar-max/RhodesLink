package com.rhodes.privatechat

import com.rhodes.privatechat.shared.model.*
import com.rhodes.privatechat.ui.chat.component.*
import com.rhodes.privatechat.ui.theme.AppearanceSkin
import com.rhodes.privatechat.viewmodel.shared.HeartbeatProtocol
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class HeartbeatTest {
    @Test fun restoredMetadataAgeDoesNotDisableAnimation() {
        val now = 2 * HeartbeatRules.FRESH_MS
        val restored = HeartbeatReading(4, now - HeartbeatRules.FRESH_MS - 1, 42)
        assertFalse(HeartbeatRules.isFresh(restored, now))
        assertTrue(HeartbeatVisuals.canAnimate(restored, animated = true, motionAllowed = true))
        assertTrue(HeartbeatVisuals.canAnimate(restored.copy(carriedForward = true), true, true))
        assertTrue(HeartbeatVisuals.canAnimate(restored.copy(updatedAt = now + 1), true, true))
        assertFalse(HeartbeatVisuals.canAnimate(null, true, true))
        assertFalse(HeartbeatVisuals.canAnimate(restored, false, true))
        assertFalse(HeartbeatVisuals.canAnimate(restored, true, false))
        assertEquals(4, restored.level)
        assertEquals(now - HeartbeatRules.FRESH_MS - 1, restored.updatedAt)
    }
    private val json = Json { ignoreUnknownKeys = true }
    private fun row(id: Long, level: Int? = null, session: String = "a", at: Long = id, me: Boolean = false) =
        ChatMessage(id, session, senderName = "test", type = "ai_json", timestamp = at, isMe = me,
            content = json.encodeToString(OfflineModeResponse(heartbeatLevel = level, segments = listOf(Segment(content = "你好")))))

    @Test fun levelsAcceptOnlyTheFiveSupportedValues() {
        (1..5).forEach { n -> assertEquals(n, HeartbeatRules.parse(" $n 级 ")); assertEquals(n, HeartbeatRules.parse((('１'.code + n - 1).toChar()).toString())) }
        listOf(null, "", "0", "6", "99", "-1", "2.5", "true", "紧张", "3\n台词").forEach { assertNull(it, HeartbeatRules.parse(it)) }
    }
    @Test fun malformedOptionalJsonNeverLosesTheDialogue() {
        listOf("null", "true", "{}", "[]", "99", "-1", "2.5", "\"紧张\"").forEach { field ->
            val response = json.decodeFromString<OfflineModeResponse>("{\"heartbeat_level\":$field,\"dialogue\":\"你好\"}")
            assertNull(field, response.heartbeatLevel); assertEquals("你好", response.dialogue)
        }
    }
    @Test fun oldMessagesAndRoundTripsRemainReadable() {
        assertNull(json.decodeFromString<OfflineModeResponse>("{\"dialogue\":\"老记录\"}").heartbeatLevel)
        (1..5).forEach { n ->
            val message = row(n.toLong(), n)
            assertEquals(n, HeartbeatRules.fromJson(message.content))
            assertEquals(n, json.decodeFromString<OfflineModeResponse>(message.content).heartbeatLevel)
            assertEquals(n, json.decodeFromString<OfflineModeResponse>("{\"heartbeat_level\":\"$n\",\"dialogue\":\"你好\"}").heartbeatLevel)
        }
    }
    @Test fun sessionRestartFallbackDeletionAndRegenerationFollowCommittedMessages() {
        val rows = listOf(row(1, 2), row(2, 5, "other"), row(3, null), row(4, 4, me = true))
        assertEquals(1L, HeartbeatRules.latest(rows, "a", 0)!!.messageId)
        assertNull(HeartbeatRules.latest(rows, "a", 2))
        val newRows = rows + row(5, 4)
        assertEquals(4, HeartbeatRules.latest(newRows, "a", 0)!!.level)
        assertEquals(2, HeartbeatRules.latest(newRows.filterNot { it.id == 5L }, "a", 0)!!.level)
        assertEquals(1, HeartbeatRules.latest(newRows.map { if (it.id == 5L) row(5, 1) else it }, "a", 0)!!.level)
    }
    @Test fun freshnessDoesNotRefreshWhenModelsOmitMetadata() {
        val source = HeartbeatReading(5, 10_000, 1)
        assertTrue(HeartbeatRules.isFresh(source, 10_000))
        assertTrue(HeartbeatRules.isFresh(source, 10_000 + HeartbeatRules.FRESH_MS))
        assertFalse(HeartbeatRules.isFresh(source, 10_001 + HeartbeatRules.FRESH_MS))
        assertFalse(HeartbeatRules.isFresh(source, 9_999))
        assertFalse(HeartbeatRules.isFresh(null, 10_000))
    }
    @Test fun fullyRecalledRepliesDoNotDriveHeartbeat() {
        assertNull(HeartbeatRules.fromJson("{\"heartbeat_level\":5,\"segments\":[{\"recalled\":true,\"content\":\"旧话\"}]}"))
        assertEquals(5, HeartbeatRules.fromJson("{\"heartbeat_level\":5,\"segments\":[{\"recalled\":false,\"content\":\"保留\"}]}"))
    }
    @Test fun customRoleProtocolAndIntentionalEmptyModulesGetAnAdditiveRule() {
        listOf("", "只输出JSON，禁止额外字段", "自定义人设：保持冷静").forEach { original ->
            val result = HeartbeatProtocol.appendTo(original)
            assertTrue(result.startsWith(original)); assertTrue(result.contains("【心跳】")); assertTrue(result.contains("heartbeat_level"))
            assertEquals(original, result.substringBefore("\n\n"))
        }
    }
    @Test fun allSkinColorsAreOpaqueAndLevelsHaveDifferentRhythmAndAmplitude() {
        AppearanceSkin.entries.forEach { skin ->
            val palette = heartbeatPalette(skin)
            assertEquals(1f, palette.background.alpha); assertEquals(5, palette.levels.distinct().size)
            palette.levels.forEach { assertEquals(1f, it.alpha) }
        }
        (1..4).forEach { n ->
            assertTrue(HeartbeatVisuals.parameters(n).interval > HeartbeatVisuals.parameters(n + 1).interval)
            assertTrue(HeartbeatVisuals.parameters(n).amplitude < HeartbeatVisuals.parameters(n + 1).amplitude)
        }
        (-1000..1000).forEach { n -> assertTrue(HeartbeatVisuals.sample(n / 100f) in -.39f.. .96f) }
    }
    @Test fun highIntensityLevelsSurviveParsingSerializationAndHeaderSelection() {
        val service = com.rhodes.privatechat.shared.network.AIService::class.java.getDeclaredConstructor().newInstance()
        val descriptions = listOf(3 to "活动后仍能从容交谈", 4 to "持续剧烈运动，明显气喘", 5 to "全力冲刺后上气不接下气，说话断续")
        val saved = mutableListOf<ChatMessage>()
        descriptions.forEachIndexed { index, (level, description) ->
            val response = service.normalizeOfflineResponse("【状态】$description【心情】冷静【心跳】$level【位置】训练场【台词】我还在。")
            assertEquals(level, response.heartbeatLevel)
            val stored = row(index + 1L).copy(content = json.encodeToString(response))
            saved.add(stored)
            val selected = HeartbeatRules.latest(saved, "a", 0)!!
            assertEquals(level, selected.level); assertFalse(selected.carriedForward)
            assertEquals("我还在。", response.segments!!.single().content)
        }
        assertEquals(5, HeartbeatRules.latest(saved, "a", 0)!!.level)
        assertTrue(HeartbeatVisuals.parameters(5).interval < HeartbeatVisuals.parameters(3).interval)
    }
    @Test fun omittedOrInvalidNewMetadataReportsFallbackWithoutPretendingItWasUpdated() {
        val saved = row(1, 3)
        val invalid = row(2).copy(content = "{\"heartbeat_level\":\"5，剧烈\",\"dialogue\":\"你好\"}")
        val reading = HeartbeatRules.latest(listOf(saved, invalid), "a", 0)!!
        assertEquals(3, reading.level); assertEquals(1L, reading.messageId); assertTrue(reading.carriedForward)
        val updated = HeartbeatRules.latest(listOf(saved, invalid, row(3, 5)), "a", 0)!!
        assertEquals(5, updated.level); assertFalse(updated.carriedForward)
    }
    @Test fun scaleInstructionsDoNotTreatPhysicalEffortAsCalmDialogueOrRequireDangerForFive() {
        val rule = HeartbeatProtocol.appendTo("用户自定义人设：说话冷静。")
        assertTrue(rule.startsWith("用户自定义人设：说话冷静。"))
        assertTrue(rule.contains("取两者较高者")); assertTrue(rule.contains("不要求生命危险"))
        assertTrue(rule.contains("没有明确恢复过程")); assertTrue(rule.contains("用户独自运动"))
        assertTrue(HeartbeatProtocol.REMINDER.contains("明显气喘=4"))
        assertTrue(HeartbeatProtocol.REMINDER.contains("说话断续=5"))
    }
}
