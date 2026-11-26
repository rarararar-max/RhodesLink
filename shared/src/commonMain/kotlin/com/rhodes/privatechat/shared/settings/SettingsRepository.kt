package com.rhodes.privatechat.shared.settings

import kotlinx.serialization.builtins.serializer

import com.russhwolf.settings.ObservableSettings
import com.russhwolf.settings.coroutines.toFlowSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.Serializable
import com.rhodes.privatechat.shared.model.PrivateTurnState
import com.rhodes.privatechat.shared.model.GroupTurnState
import kotlinx.coroutines.flow.map
import kotlin.math.max

object PromptTemplateMigration {
    /** Never overwrite a non-empty legacy template unless it was explicitly marked non-custom. */
    fun preserveLegacyTemplate(saved: String, isCustom: Boolean, savedVersion: Int, defaultVersion: Int): Boolean =
        saved.isNotBlank() && !isCustom && savedVersion < defaultVersion
}

@OptIn(com.russhwolf.settings.ExperimentalSettingsApi::class)
class SettingsRepository(private val settings: ObservableSettings) {

    private val flowSettings = settings.toFlowSettings()
    private val draftLock = Any()
    private var draftActive: Boolean = false
    private val draftValues = mutableMapOf<String, Any?>()

    fun beginDraft() = synchronized(draftLock) {
        draftActive = true
        draftValues.clear()
    }

    fun hasDraftChanges(): Boolean = synchronized(draftLock) { draftActive && draftValues.isNotEmpty() }

    fun saveDraft() = synchronized(draftLock) {
        if (!draftActive) return
        draftValues.forEach { (key, value) ->
            when (value) {
                is String -> settings.putString(key, value)
                is Int -> settings.putInt(key, value)
                is Boolean -> settings.putBoolean(key, value)
                is Long -> settings.putLong(key, value)
                null -> settings.remove(key)
            }
        }
        draftValues.clear()
        draftActive = false
    }

    fun discardDraft() = synchronized(draftLock) {
        draftValues.clear()
        draftActive = false
    }

    private fun draftString(key: String, default: String): String = synchronized(draftLock) {
        if (draftActive && draftValues.containsKey(key)) draftValues[key] as? String ?: default else safeGetString(key, default)
    }

    private fun draftInt(key: String, default: Int): Int = synchronized(draftLock) {
        if (draftActive && draftValues.containsKey(key)) draftValues[key] as? Int ?: default else safeGetInt(key, default)
    }

    private fun draftBoolean(key: String, default: Boolean): Boolean = synchronized(draftLock) {
        if (draftActive && draftValues.containsKey(key)) draftValues[key] as? Boolean ?: default else safeGetBoolean(key, default)
    }

    private fun draftLong(key: String, default: Long): Long = synchronized(draftLock) {
        if (draftActive && draftValues.containsKey(key)) draftValues[key] as? Long ?: default else safeGetLong(key, default)
    }

    private fun safeGetString(key: String, default: String): String = try {
        settings.getString(key, default)
    } catch (_: Exception) {
        default
    }

    private fun safeGetInt(key: String, default: Int): Int = try {
        settings.getInt(key, default)
    } catch (_: Exception) {
        val asString = try { settings.getString(key, default.toString()) } catch (_: Exception) { null }
        asString?.toIntOrNull() ?: default
    }

    private fun safeGetBoolean(key: String, default: Boolean): Boolean = try {
        settings.getBoolean(key, default)
    } catch (_: Exception) {
        val asString = try { settings.getString(key, default.toString()) } catch (_: Exception) { null }
        asString?.equals("true", true) ?: default
    }

    private fun safeGetLong(key: String, default: Long): Long = try {
        settings.getLong(key, default)
    } catch (_: Exception) {
        val asString = try { settings.getString(key, default.toString()) } catch (_: Exception) { null }
        asString?.toLongOrNull() ?: default
    }

    // === 模型设置 ===
    var provider: String
        get() = getString("provider", "deepseek")
        set(value) = putString("provider", value)

    var modelName: String
        get() = normalizeDeepSeekModel(provider, getString("model_name", "deepseek-v4-flash"))
        set(value) = putString("model_name", normalizeDeepSeekModel(provider, value))

    var customUrl: String
        get() = getString("custom_url", "")
        set(value) = putString("custom_url", value)

    // === API 设置 ===
    var apiKey: String
        get() = getString("api_key", "")
        set(value) = putString("api_key", value)

    val apiKeyFlow: Flow<String> = flowSettings.getStringFlow("api_key", "")

    var aiAvatarUri: String
        get() = getString("ai_avatar_uri", "")
        set(value) = putString("ai_avatar_uri", value)

    var bgUri: String
        get() = getString("bg_uri", "")
        set(value) = putString("bg_uri", value)

    // === 聊天设置 ===
    var debugLogEnabled: Boolean
        get() = getBoolean("debug_log_enabled", false)
        set(value) = putBoolean("debug_log_enabled", value)

    var debugLogPayloadsEnabled: Boolean
        get() = getBoolean("debug_log_payloads_enabled", false)
        set(value) = putBoolean("debug_log_payloads_enabled", value)

    var messageCounter: Int
        get() = getInt("msg_counter", 0)
        set(value) = putInt("msg_counter", value)

    var impressionMsgCounter: Int
        get() = getInt("impression_msg_counter", 0)
        set(value) = putInt("impression_msg_counter", value)

    var summaryThreshold: Int
        get() = getInt("summary_threshold", 20).coerceIn(3, 200)
        set(value) = putInt("summary_threshold", value.coerceIn(3, 200))

    var summaryRetain: Int
        get() = getInt("summary_retain", 5).coerceIn(1, 50)
        set(value) = putInt("summary_retain", value.coerceIn(1, 50))

    /** Rolling summaries retain complete recent interaction rounds as raw prompt context. */
    var privateSummaryTriggerRounds: Int
        get() = getInt("private_summary_trigger_rounds", summaryThreshold).coerceIn(3, 200)
        set(value) = putInt("private_summary_trigger_rounds", value.coerceIn(3, 200))

    var groupSummaryTriggerRounds: Int
        get() = getInt("group_summary_trigger_rounds", summaryThreshold).coerceIn(3, 200)
        set(value) = putInt("group_summary_trigger_rounds", value.coerceIn(3, 200))

    var privateSummaryRawTailRounds: Int
        get() = getInt("private_summary_raw_tail_rounds", 25).coerceIn(1, 100)
        set(value) = putInt("private_summary_raw_tail_rounds", value.coerceIn(1, 100))

    var groupSummaryRawTailRounds: Int
        get() = getInt("group_summary_raw_tail_rounds", 25).coerceIn(1, 100)
        set(value) = putInt("group_summary_raw_tail_rounds", value.coerceIn(1, 100))

    var summaryAutoRetryEnabled: Boolean
        get() = getBoolean("summary_auto_retry_enabled", true)
        set(value) = putBoolean("summary_auto_retry_enabled", value)

    @Serializable
    data class RollingSummaryStatus(
        val state: String = "idle",
        val pendingRounds: Int = 0,
        val lastSuccessAt: Long = 0L,
        val lastAttemptAt: Long = 0L,
        val failureCount: Int = 0,
        val nextRetryAt: Long = 0L,
        val failureCode: String = "",
        val operationId: String = "",
    )

    private fun summaryStatusKey(sessionId: String) = "rolling_summary_status_$sessionId"

    fun getRollingSummaryStatus(sessionId: String): RollingSummaryStatus =
        runCatching { Json.decodeFromString<RollingSummaryStatus>(getString(summaryStatusKey(sessionId), "")) }
            .getOrDefault(RollingSummaryStatus())

    fun putRollingSummaryStatus(sessionId: String, status: RollingSummaryStatus) =
        putString(summaryStatusKey(sessionId), Json.encodeToString(status))

    fun clearRollingSummaryStatus(sessionId: String) = remove(summaryStatusKey(sessionId))

    var impressionThreshold: Int
        get() = getInt("impression_threshold", 50).coerceIn(5, 500)
        set(value) = putInt("impression_threshold", value.coerceIn(5, 500))

    var historyMessages: Int
        // 30 轮历史（每条最多 1400 字）会让模型大量模仿自己过去的句式，越聊越像模板。
        // 15 轮足够维持承接感，同时显著降低"回声室"效应；玩家仍可在设置里自行调高。
        get() = getInt("history_messages", 15).coerceIn(0, 200)
        set(value) = putInt("history_messages", value.coerceIn(0, 200))

    var maxContextTokens: Int
        get() = getInt("max_context_tokens", 32000).coerceIn(5000, 1_000_000)
        set(value) = putInt("max_context_tokens", value.coerceIn(5000, 1_000_000))

    /** When enabled, the provider enforces its actual context capacity before local trimming. */
    var automaticContextWindow: Boolean
        get() = getBoolean("automatic_context_window", true)
        set(value) = putBoolean("automatic_context_window", value)

    /**
     * DeepSeek turns thinking on by default, which roughly triples latency and cost for structured roleplay
     * output that already complies without it. Off by default; the toggle only appears for that provider.
     * Reasoning text is never rendered or stored, whichever way this is set.
     */
    var deepseekThinkingEnabled: Boolean
        get() = getBoolean("deepseek_thinking_enabled", false)
        set(value) = putBoolean("deepseek_thinking_enabled", value)

    var supportKnowledgeBaseId: String
        get() = getString("support_knowledge_base_id", "")
        set(value) = putString("support_knowledge_base_id", value)

    var supportRemoteEmbeddingConfirmedSignature: String
        get() = getString("support_remote_embedding_confirmed_signature", "")
        set(value) = putString("support_remote_embedding_confirmed_signature", value)

    var supportManualContentHash: String
        get() = getString("support_manual_content_hash", "")
        set(value) = putString("support_manual_content_hash", value)

    var supportRemoteVectorEnabled: Boolean
        get() = getBoolean("support_remote_vector_enabled", false)
        set(value) = putBoolean("support_remote_vector_enabled", value)

    var supportPersistConversation: Boolean
        // Legacy versions always persisted support chat, so an absent key must preserve that behavior.
        get() = getBoolean("support_persist_conversation", true)
        set(value) = putBoolean("support_persist_conversation", value)

    var supportConversation: String
        get() = getString("support_conversation", "")
        set(value) = putString("support_conversation", value)

    var supportAgentId: String
        get() = getString("support_agent_id", AgentProfiles.defaultId)
        set(value) = putString("support_agent_id", value)

    var supportConversationContextStartId: Long
        get() = getLong("support_conversation_context_start_id", 0L)
        set(value) = putLong("support_conversation_context_start_id", value.coerceAtLeast(0L))

    // === 聊天配置 ===
    var aiTemperature: Double
        get() = getInt("ai_temperature", 70).coerceIn(0, 200).toDouble() / 100.0
        set(value) = putInt("ai_temperature", (value.coerceIn(0.0, 2.0) * 100).toInt())

    var cleanDays: Int
        get() = getInt("clean_days", 30).coerceIn(0, 3650)
        set(value) = putInt("clean_days", value.coerceIn(0, 3650))

    // === 记忆注入设置 ===
    var sourceAwareMemoryEnabled: Boolean
        get() = getBoolean("source_aware_memory_enabled", true)
        set(value) = putBoolean("source_aware_memory_enabled", value)

    var distinguishPrivateMemory: Boolean
        get() = getBoolean("distinguish_private_memory", true)
        set(value) = putBoolean("distinguish_private_memory", value)

    var unifiedMemoryEnabled: Boolean
        get() = getBoolean("unified_memory_enabled", true)
        set(value) = putBoolean("unified_memory_enabled", value)

    var summaryCursorEnabled: Boolean
        get() = getBoolean("summary_cursor_enabled", true)
        set(value) = putBoolean("summary_cursor_enabled", value)

    var memoryV2Enabled: Boolean
        get() = getBoolean("memory_v2_enabled", true)
        set(value) = putBoolean("memory_v2_enabled", value)

    /** fast, balanced, or deep; controls candidate work, not what the character knows. */
    var memoryRecallMode: String
        get() = getString("memory_recall_mode", "balanced").takeIf { it in setOf("fast", "balanced", "deep") } ?: "balanced"
        set(value) = putString("memory_recall_mode", value.takeIf { it in setOf("fast", "balanced", "deep") } ?: "balanced")

    /** restrained, natural, or proactive references to a character's own past conversations. */
    var personalMemoryReferenceStyle: String
        get() = getString("personal_memory_reference_style", "natural").takeIf { it in setOf("restrained", "natural", "proactive") } ?: "natural"
        set(value) = putString("personal_memory_reference_style", value.takeIf { it in setOf("restrained", "natural", "proactive") } ?: "natural")

    var memoryRecallCandidateLimit: Int
        get() = getInt("memory_recall_candidate_limit", 160).coerceIn(50, 400)
        set(value) = putInt("memory_recall_candidate_limit", value.coerceIn(50, 400))

    var momentMemoryV2Enabled: Boolean
        get() = getBoolean("moment_memory_v2_enabled", true)
        set(value) = putBoolean("moment_memory_v2_enabled", value)

    /** Per-source generation switches. The old moment switch remains the fallback for upgrades. */
    var privateMemoryGenerationEnabled: Boolean
        get() = getBoolean("private_memory_generation_enabled", true)
        set(value) = putBoolean("private_memory_generation_enabled", value)

    var groupMemoryGenerationEnabled: Boolean
        get() = getBoolean("group_memory_generation_enabled", true)
        set(value) = putBoolean("group_memory_generation_enabled", value)

    var momentMemoryGenerationEnabled: Boolean
        get() = getBoolean("moment_memory_generation_enabled", momentMemoryV2Enabled)
        set(value) = putBoolean("moment_memory_generation_enabled", value)

    var momentCommentMemoryGenerationEnabled: Boolean
        get() = getBoolean("moment_comment_memory_generation_enabled", momentMemoryV2Enabled)
        set(value) = putBoolean("moment_comment_memory_generation_enabled", value)

    var diaryMemoryGenerationEnabled: Boolean
        get() = getBoolean("diary_memory_generation_enabled", true)
        set(value) = putBoolean("diary_memory_generation_enabled", value)

    var privateSummaryGenerationEnabled: Boolean
        get() = getBoolean("private_summary_generation_enabled", true)
        set(value) = putBoolean("private_summary_generation_enabled", value)
    var groupSummaryGenerationEnabled: Boolean
        get() = getBoolean("group_summary_generation_enabled", true)
        set(value) = putBoolean("group_summary_generation_enabled", value)
    var privateDailySummaryGenerationEnabled: Boolean
        get() = getBoolean("private_daily_summary_generation_enabled", true)
        set(value) = putBoolean("private_daily_summary_generation_enabled", value)
    var groupDailySummaryGenerationEnabled: Boolean
        get() = getBoolean("group_daily_summary_generation_enabled", true)
        set(value) = putBoolean("group_daily_summary_generation_enabled", value)

    var privateMemoryPromotionEnabled: Boolean
        get() = getBoolean("private_memory_promotion_enabled", true)
        set(value) = putBoolean("private_memory_promotion_enabled", value)

    var groupMemoryPromotionEnabled: Boolean
        get() = getBoolean("group_memory_promotion_enabled", true)
        set(value) = putBoolean("group_memory_promotion_enabled", value)

    var momentMemoryPromotionEnabled: Boolean
        get() = getBoolean("moment_memory_promotion_enabled", true)
        set(value) = putBoolean("moment_memory_promotion_enabled", value)

    var momentCommentMemoryPromotionEnabled: Boolean
        get() = getBoolean("moment_comment_memory_promotion_enabled", true)
        set(value) = putBoolean("moment_comment_memory_promotion_enabled", value)

    var diaryMemoryPromotionEnabled: Boolean
        get() = getBoolean("diary_memory_promotion_enabled", true)
        set(value) = putBoolean("diary_memory_promotion_enabled", value)

    var groupMemoryCopyToMembersEnabled: Boolean
        get() = getBoolean("group_memory_copy_to_members_enabled", false)
        set(value) = putBoolean("group_memory_copy_to_members_enabled", value)

    /** Per-surface source injection switches. */
    fun isMemoryInjectionAllowed(surface: String, source: String): Boolean =
        getBoolean("memory_inject_${surface}_${source.lowercase()}", legacyMemoryInjection(surface, source) ?: defaultMemoryInjection(surface, source))

    fun setMemoryInjectionAllowed(surface: String, source: String, enabled: Boolean) =
        putBoolean("memory_inject_${surface}_${source.lowercase()}", enabled)

    private fun defaultMemoryInjection(surface: String, source: String): Boolean = when (surface) {
        "private_chat" -> when (source) {
            "PRIVATE_CHAT", "GROUP_CHAT", "MOMENT", "MOMENT_COMMENT", "DIARY", "MANUAL_MEMORY", "RELATIONSHIP" -> true
            else -> false
        }
        "group_chat" -> source in setOf("GROUP_CHAT", "MOMENT", "MOMENT_COMMENT")
        "moment" -> source in setOf("GROUP_CHAT", "MOMENT", "MOMENT_COMMENT", "MANUAL_MEMORY")
        "comment" -> source in setOf("GROUP_CHAT", "MOMENT", "MOMENT_COMMENT", "MANUAL_MEMORY")
        "diary" -> source in setOf("PRIVATE_CHAT", "GROUP_CHAT", "MOMENT", "MOMENT_COMMENT", "DIARY", "MANUAL_MEMORY", "RELATIONSHIP")
        else -> false
    }

    private fun legacyMemoryInjection(surface: String, source: String): Boolean? =
        if (surface != "private_chat") null else when (source) {
            "PRIVATE_CHAT" -> privateRecallPrivateChatMemory
            "GROUP_CHAT" -> privateRecallGroupChatMemory
            "MOMENT" -> privateRecallMomentMemory
            "MOMENT_COMMENT" -> privateRecallMomentCommentMemory
            "DIARY" -> privateRecallDiaryMemory
            "MANUAL_MEMORY" -> privateRecallManualMemory
            "RELATIONSHIP" -> privateRecallRelationshipMemory
            else -> null
        }

    var globalPublicMemoryEnabled: Boolean
        get() = getBoolean("global_public_memory_enabled", true)
        set(value) = putBoolean("global_public_memory_enabled", value)

    var globalPublicMemoryCount: Int
        get() = getInt("global_public_memory_count", 5).coerceIn(0, 20)
        set(value) = putInt("global_public_memory_count", value.coerceIn(0, 20))

    // These switches only control what may be recalled into a private-chat prompt.
    // They do not stop source memories from being stored, indexed, or used in their own surfaces.
    var privateRecallPrivateChatMemory: Boolean
        get() = getBoolean("private_recall_private_chat_memory", true)
        set(value) = putBoolean("private_recall_private_chat_memory", value)

    var privateRecallGroupChatMemory: Boolean
        get() = getBoolean("private_recall_group_chat_memory", true)
        set(value) = putBoolean("private_recall_group_chat_memory", value)

    var privateRecallMomentMemory: Boolean
        get() = getBoolean("private_recall_moment_memory", true)
        set(value) = putBoolean("private_recall_moment_memory", value)

    var privateRecallMomentCommentMemory: Boolean
        get() = getBoolean("private_recall_moment_comment_memory", true)
        set(value) = putBoolean("private_recall_moment_comment_memory", value)

    var privateRecallRelationshipMemory: Boolean
        get() = getBoolean("private_recall_relationship_memory", true)
        set(value) = putBoolean("private_recall_relationship_memory", value)

    var privateRecallDiaryMemory: Boolean
        get() = getBoolean("private_recall_diary_memory", true)
        set(value) = putBoolean("private_recall_diary_memory", value)

    var privateRecallManualMemory: Boolean
        get() = getBoolean("private_recall_manual_memory", true)
        set(value) = putBoolean("private_recall_manual_memory", value)

    var memoryV2PromoteL1Threshold: Int
        get() = getInt("memory_v2_promote_l1_threshold", 20).coerceIn(5, 200)
        set(value) = putInt("memory_v2_promote_l1_threshold", value.coerceIn(5, 200))

    var memoryV2PromoteL2Threshold: Int
        get() = getInt("memory_v2_promote_l2_threshold", 10).coerceIn(3, 100)
        set(value) = putInt("memory_v2_promote_l2_threshold", value.coerceIn(3, 100))

    /** Repeated high-importance memories can settle sooner than ordinary memories. */
    var memoryV2ImportantPromotionThreshold: Int
        get() = getInt("memory_v2_important_promotion_threshold", 2).coerceIn(2, 20)
        set(value) = putInt("memory_v2_important_promotion_threshold", value.coerceIn(2, 20))

    var privateGroupContextCount: Int
        get() = getInt("private_group_context_count", 2).coerceIn(0, 10)
        set(value) = putInt("private_group_context_count", value.coerceIn(0, 10))

    var groupMemberMemoryCount: Int
        get() = getInt("group_member_memory_count", 2).coerceIn(0, 2)
        set(value) = putInt("group_member_memory_count", value.coerceIn(0, 2))

    var privateMemoryExtractionThreshold: Int
        get() = getInt("private_memory_extraction_threshold", 12).coerceIn(3, 30)
        set(value) = putInt("private_memory_extraction_threshold", value.coerceIn(3, 30))

    var groupMemoryExtractionThreshold: Int
        get() = getInt("group_memory_extraction_threshold", 12).coerceIn(3, 30)
        set(value) = putInt("group_memory_extraction_threshold", value.coerceIn(3, 30))

    var groupUserEventCount: Int
        get() = getInt("group_user_event_count", 3).coerceIn(0, 10)
        set(value) = putInt("group_user_event_count", value.coerceIn(0, 10))

    var momentUserPostObserverCount: Int
        get() = getInt("moment_user_post_observer_count", groupUserEventCount).coerceIn(0, 10)
        set(value) = putInt("moment_user_post_observer_count", value.coerceIn(0, 10))

    var groupRelationshipHintCount: Int
        get() = settings.getInt("group_relationship_hint_count", 10).coerceIn(0, 30)
        set(value) = settings.putInt("group_relationship_hint_count", value.coerceIn(0, 30))

    var momentRecentPostCount: Int
        get() = getInt("moment_recent_post_count", 3).coerceIn(0, 10)
        set(value) = putInt("moment_recent_post_count", value.coerceIn(0, 10))

    var momentUserRelatedRate: Int
        get() = settings.getInt("moment_user_related_rate", 20).coerceIn(0, 100)
        set(value) = settings.putInt("moment_user_related_rate", value.coerceIn(0, 100))

    var commentContextCount: Int
        get() = getInt("comment_context_count", 5).coerceIn(0, 20)
        set(value) = putInt("comment_context_count", value.coerceIn(0, 20))

    var commentMemoryCount: Int
        get() = settings.getInt("comment_memory_count", 2).coerceIn(0, 10)
        set(value) = settings.putInt("comment_memory_count", value.coerceIn(0, 10))

    var commentBystanderMin: Int
        get() = settings.getInt("comment_bystander_min", 1).coerceIn(0, 10)
        set(value) = settings.putInt("comment_bystander_min", value.coerceIn(0, 10))

    var commentBystanderMax: Int
        get() = settings.getInt("comment_bystander_max", 3).coerceIn(0, 10)
        set(value) = settings.putInt("comment_bystander_max", value.coerceIn(0, 10))

    var diaryGroupSummaryCount: Int
        get() = settings.getInt("diary_group_summary_count", 3).coerceIn(0, 10)
        set(value) = settings.putInt("diary_group_summary_count", value.coerceIn(0, 10))

    var diaryRelationEventCount: Int
        get() = settings.getInt("diary_relation_event_count", 3).coerceIn(0, 10)
        set(value) = settings.putInt("diary_relation_event_count", value.coerceIn(0, 10))

    // === 自动内容设置 ===
    var autoAiEnabled: Boolean
        get() = getBoolean("auto_ai_enabled", true)
        set(value) = putBoolean("auto_ai_enabled", value)

    var dailyAutoMomentEnabled: Boolean
        get() = getBoolean("daily_auto_moment_enabled", true)
        set(value) = putBoolean("daily_auto_moment_enabled", value)

    var idleProactiveChatEnabled: Boolean
        get() = getBoolean("idle_proactive_chat_enabled", false)
        set(value) = putBoolean("idle_proactive_chat_enabled", value)

    var autoMomentEnabled: Boolean
        get() = getBoolean("auto_moment_enabled", false)
        set(value) = putBoolean("auto_moment_enabled", value)

    var autoDiaryEnabled: Boolean
        get() = getBoolean("auto_diary_enabled", false)
        set(value) = putBoolean("auto_diary_enabled", value)

    var dailyDiaryOperatorLimit: Int
        get() = settings.getInt("daily_diary_operator_limit", 3).coerceIn(0, 20)
        set(value) = settings.putInt("daily_diary_operator_limit", value.coerceIn(0, 20))

    var dailyProactiveLimit: Int
        get() = settings.getInt("daily_proactive_limit", 3).coerceIn(0, 20)
        set(value) = settings.putInt("daily_proactive_limit", value.coerceIn(0, 20))

    var proactiveQuietAfterUserMinutes: Int
        get() = settings.getInt("proactive_quiet_after_user_minutes", 15).coerceIn(0, 1440)
        set(value) = settings.putInt("proactive_quiet_after_user_minutes", value.coerceIn(0, 1440))

    var contextMode: String
        get() = getString("context_mode", "custom")
        set(value) = putString("context_mode", value)

    fun getLastMode(operatorId: String): String =
        getString("last_mode_$operatorId", "online").trim().lowercase().takeIf { it in setOf("online", "offline", "director") } ?: "online"

    fun putLastMode(operatorId: String, value: String) =
        putString("last_mode_$operatorId", value.trim().lowercase().takeIf { it in setOf("online", "offline", "director") } ?: "online")

    // === 旁白设置 ===
    var narSegMin: Int
        get() = getInt("nar_seg_min", 1).coerceIn(1, getInt("nar_seg_max", 3).coerceIn(1, 20))
        set(value) = putInt("nar_seg_min", value.coerceIn(1, getInt("nar_seg_max", 3).coerceIn(1, 20)))

    var narSegMax: Int
        get() = getInt("nar_seg_max", 3).coerceIn(getInt("nar_seg_min", 1).coerceIn(1, 20), 20)
        set(value) = putInt("nar_seg_max", value.coerceIn(getInt("nar_seg_min", 1).coerceIn(1, 20), 20))

    var narMin: Int
        get() = settings.getInt("nar_min", 50).coerceIn(0, settings.getInt("nar_max", 300).coerceIn(0, 2000))
        set(value) = settings.putInt("nar_min", value.coerceIn(0, settings.getInt("nar_max", 300).coerceIn(0, 2000)))

    var narMax: Int
        get() = settings.getInt("nar_max", 300).coerceIn(settings.getInt("nar_min", 50).coerceIn(0, 2000), 2000)
        set(value) = settings.putInt("nar_max", value.coerceIn(settings.getInt("nar_min", 50).coerceIn(0, 2000), 2000))

    var diaSegMin: Int
        get() = settings.getInt("dia_seg_min", 1).coerceIn(0, settings.getInt("dia_seg_max", 3).coerceIn(0, 20))
        set(value) = settings.putInt("dia_seg_min", value.coerceIn(0, settings.getInt("dia_seg_max", 3).coerceIn(0, 20)))

    var diaSegMax: Int
        get() = settings.getInt("dia_seg_max", 3).coerceIn(settings.getInt("dia_seg_min", 1).coerceIn(0, 20), 20)
        set(value) = settings.putInt("dia_seg_max", value.coerceIn(settings.getInt("dia_seg_min", 1).coerceIn(0, 20), 20))

    var diaMin: Int
        get() = settings.getInt("dia_min", 10).coerceIn(0, settings.getInt("dia_max", 300).coerceIn(0, 2000))
        set(value) = settings.putInt("dia_min", value.coerceIn(0, settings.getInt("dia_max", 300).coerceIn(0, 2000)))

    var diaMax: Int
        get() = settings.getInt("dia_max", 300).coerceIn(settings.getInt("dia_min", 10).coerceIn(0, 2000), 2000)
        set(value) = settings.putInt("dia_max", value.coerceIn(settings.getInt("dia_min", 10).coerceIn(0, 2000), 2000))

    // === 派遣设置 ===
    var dispatchFastMode: Boolean
        get() = getBoolean("dispatch_fast_mode", false)
        set(value) = putBoolean("dispatch_fast_mode", value)

    var dispatchMinChars: Int
        get() = settings.getInt("dispatch_min_chars", 50).coerceAtLeast(0)
        set(value) = settings.putInt("dispatch_min_chars", value.coerceAtLeast(0))

    var dispatchMaxChars: Int
        get() = settings.getInt("dispatch_max_chars", 300).coerceAtLeast(0)
        set(value) = settings.putInt("dispatch_max_chars", value.coerceAtLeast(0))

    // === 动态/日记设置 ===
    var momentMinChars: Int
        get() = getInt("moment_min_chars", 50).coerceAtLeast(0)
        set(value) = putInt("moment_min_chars", value.coerceAtLeast(0))

    var momentMaxChars: Int
        get() = getInt("moment_max_chars", 200).coerceAtLeast(0)
        set(value) = putInt("moment_max_chars", value.coerceAtLeast(0))

    var diaryMinChars: Int
        get() = settings.getInt("diary_min_chars", 50).coerceAtLeast(0)
        set(value) = settings.putInt("diary_min_chars", value.coerceAtLeast(0))

    var diaryMaxChars: Int
        get() = settings.getInt("diary_max_chars", 300).coerceAtLeast(0)
        set(value) = settings.putInt("diary_max_chars", value.coerceAtLeast(0))

    // === 群聊设置 ===
    var groupChatMinInterval: Int
        get() = settings.getInt("group_chat_min_interval", 60).coerceIn(5, settings.getInt("group_chat_max_interval", 180).coerceIn(5, 86400))
        set(value) = settings.putInt("group_chat_min_interval", value.coerceIn(5, settings.getInt("group_chat_max_interval", 180).coerceIn(5, 86400)))

    var groupChatMaxInterval: Int
        get() = settings.getInt("group_chat_max_interval", 180).coerceIn(settings.getInt("group_chat_min_interval", 60).coerceIn(5, 86400), 86400)
        set(value) = settings.putInt("group_chat_max_interval", value.coerceIn(settings.getInt("group_chat_min_interval", 60).coerceIn(5, 86400), 86400))

    var groupAutoMaxRounds: Int
        get() = settings.getInt("group_auto_max_rounds", 20).coerceIn(1, 500)
        set(value) = settings.putInt("group_auto_max_rounds", value.coerceIn(1, 500))

    var autoStatusRefresh: Boolean
        get() = settings.getBoolean("auto_status_refresh", true)
        set(value) = settings.putBoolean("auto_status_refresh", value)

    val defaultStatusLocations: String
        get() = "宿舍\n训练室\n食堂\n医疗部\n甲板\n办公室\n花园\n走廊\n图书室"

    val defaultStatusActivities: String
        get() = "休息\n训练\n吃饭\n工作\n散步\n聊天\n发呆\n阅读\n整理装备"

    val defaultStatusEmotions: String
        get() = "平静\n开心\n疲惫\n专注\n放松\n兴奋\n低落"

    var statusLocationPool: String
        get() = getString("status_location_pool", defaultStatusLocations)
        set(value) = putString("status_location_pool", value)

    var statusActivityPool: String
        get() = getString("status_activity_pool", defaultStatusActivities)
        set(value) = putString("status_activity_pool", value)

    var statusEmotionPool: String
        get() = getString("status_emotion_pool", defaultStatusEmotions)
        set(value) = putString("status_emotion_pool", value)

    fun parseStatusPool(value: String, defaultValue: String): List<String> =
        value.lines().map { it.trim() }.filter { it.isNotBlank() }.ifEmpty {
            defaultValue.lines().map { it.trim() }.filter { it.isNotBlank() }
        }

    // === 好感度设置 ===
    var dailyIntimacyCap: Int
        get() = settings.getInt("daily_intimacy_cap", 5)
        set(value) = settings.putInt("daily_intimacy_cap", value)

    var todayDate: String
        get() = settings.getString("today_date", "")
        set(value) = settings.putString("today_date", value)

    var todayIntimacyCount: Int
        get() = settings.getInt("today_intimacy_count", 0)
        set(value) = settings.putInt("today_intimacy_count", value)

    // === 龙门币 ===
    var lmb: Int
        get() = settings.getInt("lmb", 1000)
        set(value) = settings.putInt("lmb", value)

    @Synchronized
    fun addLmb(delta: Int): Int {
        val next = max(0, settings.getInt("lmb", 1000) + delta)
        settings.putInt("lmb", next)
        return next
    }

    @Synchronized
    fun trySpendLmb(amount: Int): Boolean {
        val current = settings.getInt("lmb", 1000)
        if (current < amount) return false
        settings.putInt("lmb", current - amount)
        return true
    }

    /** A displayed thought and its one-time price must commit together, or neither changes. */
    @Synchronized
    fun commitInnerThoughtPurchase(sessionId: String, serialized: String, price: Int): Boolean {
        require(price >= 0 && sessionId.isNotBlank() && serialized.isNotBlank())
        val backend = settings as? AtomicSettingsBatch ?: return false
        val balance = settings.getInt("lmb", 1000)
        if (balance < price) return false
        return backend.commitSupportState(mapOf("inner_thought_$sessionId" to serialized), mapOf("lmb" to balance - price))
    }

    @Synchronized
    fun grantDailyLmb(date: String, amount: Int, dailyLimit: Int = 5000): Boolean {
        val safeAmount = amount.coerceAtLeast(0)
        if (safeAmount == 0) return false
        val safeDailyLimit = dailyLimit.coerceAtLeast(0)
        if (settings.getString("reward_date", "") != date) {
            settings.putString("reward_date", date)
            settings.putInt("daily_lmb_count", 0)
        }
        val count = settings.getInt("daily_lmb_count", 0)
        if (count + safeAmount > safeDailyLimit) return false
        settings.putInt("lmb", settings.getInt("lmb", 1000) + safeAmount)
        settings.putInt("daily_lmb_count", count + safeAmount)
        return true
    }

    @Synchronized
    fun saveSupportReply(expected: String, updated: String, agentId: String, date: String, amount: Int): Boolean {
        if (settings.getString("support_conversation", "") != expected || amount !in 0..200) return false
        val suffix = agentId.ifBlank { "default" }
        val sent = if (settings.getString("support_lmb_date_$suffix", "") == date) settings.getInt("support_lmb_sent_$suffix", 0) else 0
        if (sent + amount > 500) return false
        val backend = settings as? AtomicSettingsBatch ?: return false
        return backend.commitSupportState(mapOf("support_conversation" to updated, "support_lmb_date_$suffix" to date),
            mapOf("support_lmb_sent_$suffix" to sent + amount))
    }

    /** Compare the complete stored transcript, then atomically persist wallet and claim marker. */
    @Synchronized
    fun claimSupportPacket(expectedTranscript: String, updatedTranscript: String, amount: Int): Boolean {
        if (amount !in 1..200 || settings.getString("support_conversation", "") != expectedTranscript) return false
        val backend = settings as? AtomicSettingsBatch ?: return false
        val balance = settings.getInt("lmb", 1000)
        if (balance > Int.MAX_VALUE - amount) return false
        return backend.commitSupportState(mapOf("support_conversation" to updatedTranscript), mapOf("lmb" to balance + amount))
    }

    // Wallet and transaction marker are committed together. The database card is a recoverable projection.
    @Synchronized
    fun reservePrivateRedPacket(packet: com.rhodes.privatechat.shared.model.PrivateRedPacket): Boolean {
        if (!packet.valid() || packet.messageId <= 0 || packet.createdAt <= 0 || packet.status != "sent") return false
        val key = "private_packet_${packet.id}"
        val existing = settings.getString(key, "")
        if (existing.isNotBlank()) return existing == com.rhodes.privatechat.shared.model.redPacketJson.encodeToString(
            com.rhodes.privatechat.shared.model.PrivateRedPacket.serializer(), packet)
        val pending = pendingPrivateRedPackets() ?: return false
        val balance = settings.getInt("lmb", 1000)
        if (balance < packet.amount) return false
        val backend = settings as? AtomicSettingsBatch ?: return false
        return backend.commitSupportState(mapOf(key to com.rhodes.privatechat.shared.model.redPacketJson.encodeToString(
            com.rhodes.privatechat.shared.model.PrivateRedPacket.serializer(), packet),
            "private_packet_pending" to com.rhodes.privatechat.shared.model.redPacketJson.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(String.serializer()), pending + packet.id)),
            mapOf("lmb" to balance - packet.amount))
    }

    fun privateRedPacket(id: String): com.rhodes.privatechat.shared.model.PrivateRedPacket? =
        com.rhodes.privatechat.shared.model.PrivateRedPacket.parse(settings.getString("private_packet_$id", ""))

    fun pendingPrivateRedPackets(): List<String>? = runCatching {
        com.rhodes.privatechat.shared.model.redPacketJson.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(String.serializer()),
            settings.getString("private_packet_pending", "[]").ifBlank { "[]" })
    }.getOrNull()

    @Synchronized
    fun settlePrivateRedPacket(id: String, claim: Boolean, now: Long): com.rhodes.privatechat.shared.model.PrivateRedPacket? {
        if (claim && now <= 0) return null
        val current = privateRedPacket(id) ?: return null
        if (current.status != "sent") return current.takeIf { it.status == if (claim) "claimed" else "refunded" }
        val next = current.copy(status = if (claim) "claimed" else "refunded", claimedAt = if (claim) now else 0)
        val backend = settings as? AtomicSettingsBatch ?: return null
        val balance = settings.getInt("lmb", 1000)
        if (!claim && balance > Int.MAX_VALUE - current.amount) return null
        return next.takeIf { backend.commitSupportState(mapOf("private_packet_$id" to
            com.rhodes.privatechat.shared.model.redPacketJson.encodeToString(com.rhodes.privatechat.shared.model.PrivateRedPacket.serializer(), next)),
            if (claim) emptyMap() else mapOf("lmb" to balance + current.amount)) }
    }

    @Synchronized
    fun acknowledgePrivateRedPacket(id: String): Boolean {
        val pending = pendingPrivateRedPackets() ?: return false
        val backend = settings as? AtomicSettingsBatch ?: return false
        return backend.commitSupportState(mapOf("private_packet_pending" to com.rhodes.privatechat.shared.model.redPacketJson.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(String.serializer()), pending - id)), emptyMap())
    }

    val lmbFlow: Flow<Int> = flowSettings.getIntFlow("lmb", 1000)

    /** Publish the purchase marker and wallet debit together after the edition file is durable. */
    @Synchronized
    fun purchaseNewspaper(date: String, price: Int): Boolean {
        if (!Regex("\\d{4}-\\d{2}-\\d{2}(?:_[a-f0-9]{12})?").matches(date) || price <= 0 ||
            runCatching { kotlinx.datetime.LocalDate.parse(date.take(10)) }.isFailure) return false
        val marker = "newspaper_purchased_$date"
        if (settings.getString(marker, "") == "paid") return true
        val balance = settings.getInt("lmb", 1000)
        if (balance < price) return false
        val backend = settings as? AtomicSettingsBatch ?: return false
        return backend.commitSupportState(mapOf(marker to "paid"), mapOf("lmb" to balance - price))
    }

    fun isNewspaperPurchased(date: String): Boolean =
        settings.getString("newspaper_purchased_$date", "") == "paid"

    var lmbRefreshDate: String
        get() = settings.getString("lmb_refresh_date", "")
        set(value) = settings.putString("lmb_refresh_date", value)

    var dailyLmbCount: Int
        get() = settings.getInt("daily_lmb_count", 0).coerceAtLeast(0)
        set(value) = settings.putInt("daily_lmb_count", value.coerceAtLeast(0))

    var rewardDate: String
        get() = settings.getString("reward_date", "")
        set(value) = settings.putString("reward_date", value)

    /** Each support persona has an independent daily red-packet allowance. */
    @Synchronized
    fun supportLmbRemaining(agentId: String, date: String, dailyLimit: Int = 500): Int {
        val suffix = agentId.ifBlank { "default" }
        val limit = dailyLimit.coerceAtLeast(0)
        if (settings.getString("support_lmb_date_$suffix", "") != date) {
            settings.putString("support_lmb_date_$suffix", date)
            settings.putInt("support_lmb_sent_$suffix", 0)
        }
        return (limit - settings.getInt("support_lmb_sent_$suffix", 0)).coerceAtLeast(0)
    }

    /** Reserves a support red-packet amount before it is displayed, so unclaimed packets cannot exceed the daily cap. */
    @Synchronized
    fun reserveSupportLmb(agentId: String, date: String, requestedAmount: Int, dailyLimit: Int = 500, perPacketLimit: Int = 200): Int {
        val suffix = agentId.ifBlank { "default" }
        val remaining = supportLmbRemaining(suffix, date, dailyLimit)
        val amount = requestedAmount.coerceIn(0, perPacketLimit.coerceAtLeast(0)).coerceAtMost(remaining)
        if (amount == 0) return 0
        settings.putInt("support_lmb_sent_$suffix", settings.getInt("support_lmb_sent_$suffix", 0) + amount)
        return amount
    }

    // === 动态设置 ===
    var dailyMomentTarget: Int
        get() = settings.getInt("daily_moment_target", 1).coerceIn(0, 3)
        set(value) = settings.putInt("daily_moment_target", value.coerceIn(0, 3))

    var dailyProactiveChance: Int
        get() = settings.getInt("daily_proactive_chance", 100).coerceIn(0, 100)
        set(value) = settings.putInt("daily_proactive_chance", value.coerceIn(0, 100))

    /**
     * 每天最多发出几条主动私聊消息。
     *
     * 语义在 2.x 起从"每天最多几个角色"改为"每天最多几条消息"：允许同一角色一天说两句话之后，
     * 只有"条数"才能真实反映打扰程度。旧键值继续沿用，玩家调过的数字不会被重置。
     */
    var dailyProactiveMax: Int
        get() = settings.getInt("daily_proactive_max", 8).coerceIn(0, 30)
        set(value) = settings.putInt("daily_proactive_max", value.coerceIn(0, 30))

    /** 同一角色一天最多主动几次。 */
    var proactivePerOperatorDailyMax: Int
        get() = settings.getInt("proactive_per_operator_daily_max", 2).coerceIn(1, 5)
        set(value) = settings.putInt("proactive_per_operator_daily_max", value.coerceIn(1, 5))

    /** 主动消息发出后，同一角色再补一句的概率（百分比）。0 表示不补。 */
    var proactiveFollowUpChance: Int
        get() = settings.getInt("proactive_followup_chance", 15).coerceIn(0, 100)
        set(value) = settings.putInt("proactive_followup_chance", value.coerceIn(0, 100))

    /**
     * 距"任意一方最后一条消息"至少间隔多少分钟才允许主动联系。
     *
     * 与 [proactiveQuietAfterUserMinutes] 的区别：那个只看玩家自己的发言，这个两边都看。
     * 只按玩家发言判断时，角色刚回复完几分钟就可能又发来一条，玩家会觉得黏人或复读。
     */
    var proactiveMinGapMinutes: Int
        get() = settings.getInt("proactive_min_gap_minutes", 45).coerceIn(0, 1440)
        set(value) = settings.putInt("proactive_min_gap_minutes", value.coerceIn(0, 1440))

    /**
     * 主动消息权限的全局默认值，未单独设置过的角色跟随它。
     *
     * 早期版本在首次安装时把所有角色的权限批量写成"无授权"，147 个内置角色里只有 10 个会主动联系，
     * 玩家几乎感知不到这个功能。改为跟随全局后，这类由应用批量写入的历史值不再永久生效；
     * 玩家自己动过的开关会被标记为"显式设置"，永远优先。
     */
    var proactivePermissionAll: Boolean
        get() = settings.getBoolean("proactive_permission_all", true)
        set(value) = settings.putBoolean("proactive_permission_all", value)

    var quietHoursEnabled: Boolean
        get() = getBoolean("quiet_hours_enabled", false)
        set(value) = putBoolean("quiet_hours_enabled", value)

    var quietHoursStart: Int
        get() = settings.getInt("quiet_hours_start", 1).coerceIn(0, 23)
        set(value) = settings.putInt("quiet_hours_start", value.coerceIn(0, 23))

    var quietHoursEnd: Int
        get() = settings.getInt("quiet_hours_end", 9).coerceIn(0, 23)
        set(value) = settings.putInt("quiet_hours_end", value.coerceIn(0, 23))

    // === 用户资料 ===
    var userName: String
        get() = settings.getString("user_name", "博士")
        set(value) = settings.putString("user_name", value)

    var userGender: String
        get() = settings.getString("user_gender", "男")
        set(value) = settings.putString("user_gender", value)

    var userSignature: String
        get() = settings.getString("user_signature", "")
        set(value) = settings.putString("user_signature", value)

    var userAvatarUri: String
        get() = settings.getString("user_avatar_uri", "")
        set(value) = settings.putString("user_avatar_uri", value)

    // === 深色模式 ===
    var darkMode: Boolean
        get() = getBoolean("dark_mode", true)
        set(value) = settings.putBoolean("dark_mode", value)

    // Empty values come from installs created before selectable appearance skins.
    var appearanceSkin: String
        get() = settings.getString("appearance_skin", "rhodes_night")
        set(value) = settings.putString("appearance_skin", value)

    var vectorProviderMode: String
        get() = getString("vector_provider_mode", "local")
        set(value) = putString("vector_provider_mode", value)

    var vectorProvider: String
        get() = getString("vector_provider", "ali")
        set(value) = putString("vector_provider", value)

    /** Legacy installs used the OpenAI-compatible Alibaba endpoint. Keep that as the default. */
    var vectorProtocol: String
        get() = getString("vector_protocol", "openai_compat")
        set(value) = putString("vector_protocol", value)

    var vectorModelName: String
        get() = getString("vector_model_name", "text-embedding-v4")
        set(value) = putString("vector_model_name", value)

    var vectorBaseUrl: String
        get() = getString("vector_base_url", "https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/embeddings").ifBlank { "https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/embeddings" }
        set(value) = putString("vector_base_url", value)

    var vectorApiKey: String
        get() = getString("vector_api_key", "")
        set(value) = putString("vector_api_key", value)

    var vectorIndexSignature: String
        get() = getString("vector_index_signature", "")
        set(value) = putString("vector_index_signature", value)

    /** Prevent paid remote embedding jobs from starting on cellular data when enabled. */
    var knowledgeBaseRemoteIndexWifiOnly: Boolean
        get() = getBoolean("knowledge_base_remote_index_wifi_only", false)
        set(value) = putBoolean("knowledge_base_remote_index_wifi_only", value)

    fun isKnowledgeBaseEnabled(surface: String): Boolean = getBoolean("knowledge_base_$surface", surface in setOf("private_chat", "group_chat"))
    fun setKnowledgeBaseEnabled(surface: String, enabled: Boolean) = putBoolean("knowledge_base_$surface", enabled)

    fun isKnowledgeBaseEnabledForBook(knowledgeBaseId: String, surface: String): Boolean =
        getBoolean("knowledge_base_surface_${knowledgeBaseId}_$surface", surface in setOf("private_chat", "group_chat"))

    fun setKnowledgeBaseEnabledForBook(knowledgeBaseId: String, surface: String, enabled: Boolean) =
        putBoolean("knowledge_base_surface_${knowledgeBaseId}_$surface", enabled)

    fun clearKnowledgeBaseSurfaceSettings(knowledgeBaseId: String) {
        listOf("private_chat", "group_chat", "moment", "comment", "diary").forEach { remove("knowledge_base_surface_${knowledgeBaseId}_$it") }
    }

    // Absence of this key must preserve legacy independent vision settings.
    var asrMode: String
        get() = getString("asr_mode", if (listOf("asr_provider", "asr_base_url", "asr_model_name", "asr_api_key").any { settings.hasKey(it) }) "independent" else "auto")
        set(value) = putString("asr_mode", value)

    // Kept in the same protected settings store as api_key; never logged or exported.
    fun markDeepSeekChatVerified(key: String, model: String) {
        settings.putString("deepseek_verified_key", key.trim())
        settings.putString("deepseek_verified_model", model.trim())
    }
    val deepSeekAutoReady: Boolean
        get() = provider == "deepseek" && apiKey.isNotBlank() &&
            getString("deepseek_verified_key", "") == apiKey.trim() &&
            getString("deepseek_verified_model", "") == modelName.trim()

    var visionMode: String
        get() = getString("vision_mode", if (settings.hasKey("provider") || settings.hasKey("api_key") ||
            settings.hasKey("model_name") || settings.hasKey("vision_provider") ||
            settings.hasKey("vision_base_url") || settings.hasKey("vision_model_name") ||
            settings.hasKey("vision_api_key")) "independent" else "auto")
        set(value) = putString("vision_mode", value)

    fun voiceProviderConfigurations(kind: String): Map<String, com.rhodes.privatechat.shared.voice.VoiceProviderConfiguration> {
        require(kind == "asr" || kind == "tts")
        val saved = runCatching {
            Json.decodeFromString<Map<String, com.rhodes.privatechat.shared.voice.VoiceProviderConfiguration>>(
                getString("${kind}_provider_configurations", "{}"))
        }.getOrDefault(emptyMap())
        val provider = if (kind == "asr") asrProvider else ttsProvider
        val current = if (kind == "asr") com.rhodes.privatechat.shared.voice.VoiceProviderConfiguration(asrBaseUrl, asrModelName, asrApiKey)
            else com.rhodes.privatechat.shared.voice.VoiceProviderConfiguration(ttsBaseUrl, ttsModelName, ttsApiKey)
        return saved + (provider to current)
    }

    var visionProvider: String
        get() = getString("vision_provider", "ali")
        set(value) = putString("vision_provider", value)

    var visionModelName: String
        get() = getString("vision_model_name", "qwen3-vl-plus")
        set(value) = putString("vision_model_name", value)

    var visionBaseUrl: String
        get() = getString("vision_base_url", "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation")
        set(value) = putString("vision_base_url", value)

    var visionApiKey: String
        get() = getString("vision_api_key", "")
        set(value) = putString("vision_api_key", value)

    var asrModelName: String
        get() = getString("asr_model_name", "qwen3-asr-flash-realtime")
        set(value) = putString("asr_model_name", value)

    var asrBaseUrl: String
        get() = getString("asr_base_url", "wss://dashscope.aliyuncs.com/api-ws/v1/realtime")
        set(value) = putString("asr_base_url", value)

    var asrApiKey: String
        get() = getString("asr_api_key", "")
        set(value) = putString("asr_api_key", value)

    var asrProvider: String
        get() = getString("asr_provider", "ali")
        set(value) = putString("asr_provider", value)

    var ttsModelName: String
        get() = getString("tts_model_name", "speech-2.8-hd").ifBlank { "speech-2.8-hd" }
        set(value) = putString("tts_model_name", value)

    var ttsBaseUrl: String
        get() = getString("tts_base_url", "wss://api.minimaxi.com/ws/v1/t2a_v2").ifBlank { "wss://api.minimaxi.com/ws/v1/t2a_v2" }
        set(value) = putString("tts_base_url", value)

    var ttsApiKey: String
        get() = getString("tts_api_key", "")
        set(value) = putString("tts_api_key", value)

    var ttsProvider: String
        get() = getString("tts_provider", "minimax")
        set(value) = putString("tts_provider", value)

    // === 陪睡设置 ===
    var sleepAlarmHour: Int
        get() = getInt("sleep_alarm_hour", 7)
        set(value) = putInt("sleep_alarm_hour", value.coerceIn(0, 23))

    var sleepAlarmMinute: Int
        get() = getInt("sleep_alarm_minute", 30)
        set(value) = putInt("sleep_alarm_minute", value.coerceIn(0, 59))

    var sleepFixedWakeText: String
        get() = getString("sleep_fixed_wake_text", "时间到了。该醒了，我在这里。")
        set(value) = putString("sleep_fixed_wake_text", value)

    var sleepWakeTextMode: String
        get() = getString("sleep_wake_text_mode", "ai")
        set(value) = putString("sleep_wake_text_mode", if (value == "fixed") "fixed" else "ai")

    var sleepInactivityMinutes: Int
        get() = getInt("sleep_inactivity_minutes", 5).coerceIn(1, 60)
        set(value) = putInt("sleep_inactivity_minutes", value.coerceIn(1, 60))

    var sleepDimAfterSeconds: Int
        get() = getInt("sleep_dim_after_seconds", 60).coerceIn(10, 600)
        set(value) = putInt("sleep_dim_after_seconds", value.coerceIn(10, 600))

    var sleepSnoozeMinutes: Int
        get() = getInt("sleep_snooze_minutes", 5).coerceIn(1, 30)
        set(value) = putInt("sleep_snooze_minutes", value.coerceIn(1, 30))

    // === 清理设置 ===
    // -1 is the only permanent-retention sentinel. Old builds could persist 0 even though it
    // was not a selectable rule; normalize it here without touching the legacy clean_days key.
    private fun cleanupRetentionDays(key: String, defaultDays: Int): Int =
        settings.getInt(key, defaultDays).coerceIn(-1, 3650).let { if (it == 0) -1 else it }

    /** Migrates only Data Management's historical unsupported zero values to the permanent sentinel. */
    fun normalizeDataManagementRetentionValues() {
        listOf(
            "clean_days_messages" to -1,
            "clean_days_anchors" to -1,
            "clean_days_diaries" to -1,
            "clean_days_moments" to -1,
            "clean_days_dispatches" to -1,
            "clean_days_memory_items" to -1,
        ).forEach { (key, defaultDays) ->
            if (settings.getInt(key, defaultDays) == 0) settings.putInt(key, -1)
        }
    }

    var cleanDaysMessages: Int
        get() = cleanupRetentionDays("clean_days_messages", -1)
        set(value) = settings.putInt("clean_days_messages", value.coerceIn(-1, 3650))

    var cleanDaysAnchors: Int
        get() = cleanupRetentionDays("clean_days_anchors", -1)
        set(value) = settings.putInt("clean_days_anchors", value.coerceIn(-1, 3650))

    var cleanDaysDiaries: Int
        get() = cleanupRetentionDays("clean_days_diaries", -1)
        set(value) = settings.putInt("clean_days_diaries", value.coerceIn(-1, 3650))

    var cleanDaysMoments: Int
        get() = cleanupRetentionDays("clean_days_moments", -1)
        set(value) = settings.putInt("clean_days_moments", value.coerceIn(-1, 3650))

    var cleanDaysDispatches: Int
        get() = cleanupRetentionDays("clean_days_dispatches", -1)
        set(value) = settings.putInt("clean_days_dispatches", value.coerceIn(-1, 3650))

    /** Retention for structured L1/L2/L3 vector memories. -1 keeps them permanently. */
    var cleanDaysMemoryItems: Int
        get() = cleanupRetentionDays("clean_days_memory_items", -1)
        set(value) = settings.putInt("clean_days_memory_items", value.coerceIn(-1, 3650))

    // === 催眠设置 ===
    var hypnosisCmd: String
        get() = settings.getString("hypnosis_cmd", "")
        set(value) = settings.putString("hypnosis_cmd", value)

    var hypnosisRound: Int
        get() = settings.getInt("hypnosis_round", 0).coerceIn(0, 100)
        set(value) = settings.putInt("hypnosis_round", value.coerceIn(0, 100))

    // === 每日总结 ===
    var dailySummaryDate: String
        get() = settings.getString("daily_summary_date", "")
        set(value) = settings.putString("daily_summary_date", value)

    // === 隐藏会话 ===
    var hiddenIds: Set<String>
        get() = getStringSet("hidden_ids")
        set(value) = putStringSet("hidden_ids", value)

    // === 动态 ID 计数 ===
    var lastSeenMomentId: Long
        get() = getLong("last_seen_moment_id", 0)
        set(value) = putLong("last_seen_moment_id", value)

    var lastSeenCommentId: Long
        get() = getLong("last_seen_comment_id", 0)
        set(value) = putLong("last_seen_comment_id", value)

    fun getDiaryReadAt(operatorId: String): Long =
        getLong("diary_read_at_$operatorId", 0L)

    fun putDiaryReadAt(operatorId: String, value: Long) =
        putLong("diary_read_at_$operatorId", value)

    // === 麻将历史 ===
    var mahjongHistoryJson: String
        get() = getString("mahjong_history_json", "")
        set(value) = putString("mahjong_history_json", value)

    var groupMsgMin: Int
        get() = getInt("group_msg_min", 10).coerceIn(5, getInt("group_msg_max", 100).coerceIn(30, 200))
        set(value) = putInt("group_msg_min", value.coerceIn(5, getInt("group_msg_max", 100).coerceIn(30, 200)))

    var groupMsgMax: Int
        get() = getInt("group_msg_max", 100).coerceIn(getInt("group_msg_min", 10).coerceIn(5, 50), 200)
        set(value) = putInt("group_msg_max", value.coerceIn(getInt("group_msg_min", 10).coerceIn(5, 50), 200))

    var groupSpeechMin: Int
        get() = getInt("group_speech_min", 1).coerceIn(1, getInt("group_speech_max", 2).coerceIn(1, 20))
        set(value) = putInt("group_speech_min", value.coerceIn(1, getInt("group_speech_max", 2).coerceIn(1, 20)))

    var groupSpeechMax: Int
        get() = getInt("group_speech_max", 2).coerceIn(getInt("group_speech_min", 1).coerceIn(1, 20), 20)
        set(value) = putInt("group_speech_max", value.coerceIn(getInt("group_speech_min", 1).coerceIn(1, 20), 20))

    // Legacy versions allowed 0. Read old 0/0 values as 1/1 without changing keys or requiring a migration.
    var groupNarSegMin: Int
        get() = getInt("group_nar_seg_min", 1).coerceIn(1, getInt("group_nar_seg_max", 1).coerceIn(1, 20))
        set(value) = putInt("group_nar_seg_min", value.coerceIn(1, getInt("group_nar_seg_max", 1).coerceIn(1, 20)))

    var groupNarSegMax: Int
        get() = getInt("group_nar_seg_max", 1).coerceIn(getInt("group_nar_seg_min", 1).coerceIn(1, 20), 20)
        set(value) = putInt("group_nar_seg_max", value.coerceIn(getInt("group_nar_seg_min", 1).coerceIn(1, 20), 20))

    var groupNarMin: Int
        get() = getInt("group_nar_min", 20).coerceIn(0, getInt("group_nar_max", 100).coerceIn(0, 300))
        set(value) = putInt("group_nar_min", value.coerceIn(0, getInt("group_nar_max", 100).coerceIn(0, 300)))

    var groupNarMax: Int
        get() = getInt("group_nar_max", 100).coerceIn(getInt("group_nar_min", 20).coerceIn(0, 200), 300)
        set(value) = putInt("group_nar_max", value.coerceIn(getInt("group_nar_min", 20).coerceIn(0, 200), 300))

    /** Maximum vector candidates compared per knowledge base during private-chat retrieval. */
    var knowledgeBasePrivateCandidateLimit: Int
        get() = getInt("knowledge_base_private_candidate_limit", 100)
            .coerceIn(100, com.rhodes.privatechat.shared.knowledge.KnowledgeBaseTextProcessor.MAX_CHUNKS)
        set(value) = putInt(
            "knowledge_base_private_candidate_limit",
            value.coerceIn(100, com.rhodes.privatechat.shared.knowledge.KnowledgeBaseTextProcessor.MAX_CHUNKS)
        )

    var commentMinChars: Int
        get() = getInt("comment_min_chars", 10).coerceAtLeast(0)
        set(value) = putInt("comment_min_chars", value.coerceAtLeast(0))

    var commentMaxChars: Int
        get() = getInt("comment_max_chars", 40).coerceAtLeast(0)
        set(value) = putInt("comment_max_chars", value.coerceAtLeast(0))

    // === 动态键方法（per-operator, per-group）===

    fun getOperatorMsgPermission(operatorId: String): Boolean =
        resolveMsgPermission(
            explicit = hasOperatorMsgPermissionOverride(operatorId),
            storedValue = getBoolean("msg_$operatorId", true),
            globalDefault = proactivePermissionAll,
        )

    /** 玩家是否单独设置过这个角色的主动消息权限；只有这类设置才永久优先于全局开关。 */
    fun hasOperatorMsgPermissionOverride(operatorId: String): Boolean =
        getBoolean("msg_${operatorId}_explicit", false)

    /**
     * 写入角色主动消息权限。默认同时记为"显式设置"（界面上手动切换就是这个语义），
     * 备份恢复时按原样回填显式值，避免恢复后的权限被全局开关悄悄改掉。
     */
    fun putOperatorMsgPermission(operatorId: String, value: Boolean, explicit: Boolean = true) {
        putBoolean("msg_$operatorId", value)
        if (explicit) putBoolean("msg_${operatorId}_explicit", true)
    }

    fun getOperatorDynPermission(operatorId: String): Boolean =
        getBoolean("dyn_$operatorId", true)

    fun putOperatorDynPermission(operatorId: String, value: Boolean) =
        putBoolean("dyn_$operatorId", value)

    fun getOperatorVoiceVolume(operatorId: String): Float =
        getString("voice_volume_$operatorId", "1.0").toFloatOrNull()?.coerceIn(0.2f, 1.0f) ?: 1.0f

    fun putOperatorVoiceVolume(operatorId: String, value: Float) =
        putString("voice_volume_$operatorId", value.coerceIn(0.2f, 1.0f).toString())

    fun getGroupAuto(groupId: String): Boolean =
        getBoolean("group_auto_$groupId", false)

    fun putGroupAuto(groupId: String, value: Boolean) =
        putBoolean("group_auto_$groupId", value)

    /** Invalidates background memory work from a discarded conversation timeline. */
    fun getMemoryTimelineEpoch(timelineId: String): Long =
        getLong("memory_timeline_epoch_$timelineId", 0L)

    fun advanceMemoryTimelineEpoch(timelineId: String): Long {
        val next = maxOf(System.currentTimeMillis(), getMemoryTimelineEpoch(timelineId) + 1L)
        putLong("memory_timeline_epoch_$timelineId", next)
        return next
    }

    /** Durable one-turn plan shared by the foreground timer and WorkManager fallback. */
    @Serializable
    data class GroupAutoChatPlan(
        val token: String = "",
        val dueAt: Long = 0L,
        val round: Int = 0,
        val state: String = "pending",
        val claimedAt: Long = 0L,
        val leaseExpiresAt: Long = 0L,
        val revision: Long = 0L,
    )

    private fun groupAutoPlanKey(groupId: String) = "group_auto_plan_$groupId"

    fun getGroupAutoChatPlan(groupId: String): GroupAutoChatPlan {
        val encoded = getString(groupAutoPlanKey(groupId), "")
        runCatching { Json.decodeFromString<GroupAutoChatPlan>(encoded) }.getOrNull()?.let { return it }
        val legacy = GroupAutoChatPlan(
            token = getString("group_auto_plan_token_$groupId", ""),
            dueAt = getLong("group_auto_plan_due_$groupId", 0L),
            round = getInt("group_auto_plan_round_$groupId", 0),
        )
        if (legacy.token.isNotBlank()) putGroupAutoChatPlan(groupId, legacy)
        return legacy
    }

    fun putGroupAutoChatPlan(groupId: String, plan: GroupAutoChatPlan) {
        putString(groupAutoPlanKey(groupId), Json.encodeToString(plan))
        remove("group_auto_plan_token_$groupId")
        remove("group_auto_plan_due_$groupId")
        remove("group_auto_plan_round_$groupId")
    }

    fun clearGroupAutoChatPlan(groupId: String) {
        remove(groupAutoPlanKey(groupId))
        remove("group_auto_plan_token_$groupId")
        remove("group_auto_plan_due_$groupId")
        remove("group_auto_plan_round_$groupId")
    }

    fun isGroupAutoChatComplete(groupId: String): Boolean = getBoolean("group_auto_plan_complete_$groupId", false)
    fun putGroupAutoChatComplete(groupId: String, value: Boolean) = putBoolean("group_auto_plan_complete_$groupId", value)

    fun getGroupEventAuto(groupId: String): Boolean =
        getBoolean("group_event_auto_$groupId", false)

    fun putGroupEventAuto(groupId: String, value: Boolean) =
        putBoolean("group_event_auto_$groupId", value)

    fun getGroupMode(groupId: String): String =
        getString("group_mode_$groupId", "online").trim().lowercase().takeIf { it in setOf("online", "offline", "director") } ?: "online"

    fun putGroupMode(groupId: String, value: String) =
        putString("group_mode_$groupId", value.trim().lowercase().takeIf { it in setOf("online", "offline", "director") } ?: "online")

    /** One neutral bridge for the next generated group turn after its interaction form changes. */
    fun getPendingGroupModeTransition(groupId: String): String =
        getString("group_mode_transition_$groupId", "").trim()

    fun putPendingGroupModeTransition(groupId: String, transition: String) =
        putString("group_mode_transition_$groupId", transition.trim())

    fun clearPendingGroupModeTransition(groupId: String) =
        remove("group_mode_transition_$groupId")

    fun getPendingPrivateModeTransition(sessionId: String): String =
        getString("private_mode_transition_$sessionId", "").trim()

    fun putPendingPrivateModeTransition(sessionId: String, transition: String) =
        putString("private_mode_transition_$sessionId", transition.trim())

    fun clearPendingPrivateModeTransition(sessionId: String) =
        remove("private_mode_transition_$sessionId")

    fun getSessionMessageCounter(sessionId: String): Int =
        getInt("msg_counter_$sessionId", 0)

    fun putSessionMessageCounter(sessionId: String, value: Int) =
        putInt("msg_counter_$sessionId", value)

    fun getPromptTemplate(type: String, mode: String = ""): String {
        val key = if (mode.isNotBlank()) "prompt_${type}_${mode}" else "prompt_$type"
        return getString(key, "")
    }

    fun putPromptTemplate(type: String, mode: String, value: String) {
        val key = if (mode.isNotBlank()) "prompt_${type}_${mode}" else "prompt_$type"
        putString(key, value)
    }

    fun saveCustomPromptTemplate(type: String, mode: String, value: String, version: Int) {
        val key = if (mode.isNotBlank()) "prompt_${type}_${mode}" else "prompt_$type"
        putPromptTemplate(type, mode, value)
        putBoolean("${key}_custom", true)
        putPromptTemplateVersion(type, mode, version)
    }

    fun isPromptTemplateCustom(type: String, mode: String = ""): Boolean {
        val key = if (mode.isNotBlank()) "prompt_${type}_${mode}" else "prompt_$type"
        return getBoolean("${key}_custom", false)
    }

    /**
     * Applies a new shipped template only to legacy saved defaults. Templates explicitly saved
     * from the editor are marked custom and are never replaced during an app upgrade.
     */
    fun resolvePromptTemplate(type: String, mode: String, defaultTemplate: String, defaultVersion: Int): String {
        val key = if (mode.isNotBlank()) "prompt_${type}_${mode}" else "prompt_$type"
        val saved = getString(key, "").orEmpty()
        if (getBoolean("${key}_custom", false)) return saved
        if (saved.isBlank()) return defaultTemplate
        // A saved template without the custom marker is an old shipped default. Upgrade it so
        // protocol fixes reach users, while explicitly custom templates remain untouched.
        return if (getPromptTemplateVersion(type, mode) < defaultVersion) defaultTemplate else saved
    }

    fun getPromptTemplateVersion(type: String, mode: String = ""): Int {
        val key = if (mode.isNotBlank()) "prompt_${type}_${mode}_version" else "prompt_${type}_version"
        return getInt(key, 0)
    }

    fun putPromptTemplateVersion(type: String, mode: String, version: Int) {
        val key = if (mode.isNotBlank()) "prompt_${type}_${mode}_version" else "prompt_${type}_version"
        putInt(key, version)
    }

    fun removePromptTemplate(type: String, mode: String = "") {
        val key = if (mode.isNotBlank()) "prompt_${type}_${mode}" else "prompt_$type"
        remove(key)
        remove(if (mode.isNotBlank()) "prompt_${type}_${mode}_version" else "prompt_${type}_version")
        remove("${key}_custom")
    }

    private fun promptModuleKey(module: String, type: String, mode: String): String =
        if (mode.isBlank()) "prompt_${module}_${type}" else "prompt_${module}_${type}_${mode}"

    fun getPromptModule(module: String, type: String, mode: String = ""): String =
        getString(promptModuleKey(module, type, mode), "")

    /**
     * Returns null only when the module has never been customized. An empty string is a
     * deliberate user configuration and must not fall back to the shipped default.
     */
    fun getCustomPromptModuleOrNull(module: String, type: String, mode: String = ""): String? =
        getPromptModule(module, type, mode).takeIf { isPromptModuleCustom(module, type, mode) }

    fun savePromptModule(module: String, type: String, mode: String, value: String, version: Int) {
        val key = promptModuleKey(module, type, mode)
        putString(key, value)
        putBoolean("${key}_custom", true)
        putPromptModuleVersion(module, type, mode, version)
    }

    fun isPromptModuleCustom(module: String, type: String, mode: String = ""): Boolean =
        getBoolean("${promptModuleKey(module, type, mode)}_custom", false)

    fun getPromptModuleVersion(module: String, type: String, mode: String = ""): Int =
        getInt("${promptModuleKey(module, type, mode)}_version", 0)

    fun putPromptModuleVersion(module: String, type: String, mode: String, version: Int) =
        putInt("${promptModuleKey(module, type, mode)}_version", version)

    fun removePromptModule(module: String, type: String, mode: String = "") {
        val key = promptModuleKey(module, type, mode)
        remove(key)
        remove("${key}_custom")
        remove("${key}_version")
    }

    fun getMomentCount(operatorId: String, date: String): Int =
        getInt("moment_count_${operatorId}_$date", 0)

    fun putMomentCount(operatorId: String, date: String, value: Int) =
        putInt("moment_count_${operatorId}_$date", value)

    fun removeMomentCount(operatorId: String, date: String) =
        remove("moment_count_${operatorId}_$date")

    // === Token 追踪（输入/输出分离）===

    fun getInputTokenCount(category: String): Int =
        getInt("token_in_$category", 0)

    fun getOutputTokenCount(category: String): Int =
        getInt("token_out_$category", 0)

    fun addInputTokenCount(category: String, delta: Int) =
        putInt("token_in_$category", getInputTokenCount(category) + delta)

    fun addOutputTokenCount(category: String, delta: Int) =
        putInt("token_out_$category", getOutputTokenCount(category) + delta)

    fun getDailyInputTokenCount(category: String, date: String): Int =
        getInt("daily_in_${category}_$date", 0)

    fun getDailyOutputTokenCount(category: String, date: String): Int =
        getInt("daily_out_${category}_$date", 0)

    fun addDailyInputTokenCount(category: String, date: String, delta: Int) =
        putInt("daily_in_${category}_$date", getDailyInputTokenCount(category, date) + delta)

    fun addDailyOutputTokenCount(category: String, date: String, delta: Int) =
        putInt("daily_out_${category}_$date", getDailyOutputTokenCount(category, date) + delta)

    fun clearTokenStats(categories: List<String>) {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        }.format(java.util.Date())
        for (cat in categories) {
            remove("token_in_$cat")
            remove("token_out_$cat")
            remove("daily_in_${cat}_$today")
            remove("daily_out_${cat}_$today")
        }
    }

    /** Model settings must persist immediately even when a parent settings screen has an open draft. */
    fun saveModelConfiguration(
        provider: String,
        modelName: String,
        customUrl: String,
        apiKey: String,
        visionBaseUrl: String,
        visionProvider: String,
        visionModelName: String,
        visionApiKey: String,
        vectorProviderMode: String,
        vectorProvider: String,
        vectorBaseUrl: String,
        vectorModelName: String,
        vectorApiKey: String,
        asrBaseUrl: String,
        asrProvider: String,
        asrModelName: String,
        asrApiKey: String,
        ttsBaseUrl: String,
        ttsProvider: String,
        ttsModelName: String,
        ttsApiKey: String,
        visionMode: String = this.visionMode,
        asrConfigurations: Map<String, com.rhodes.privatechat.shared.voice.VoiceProviderConfiguration> = emptyMap(),
        ttsConfigurations: Map<String, com.rhodes.privatechat.shared.voice.VoiceProviderConfiguration> = emptyMap(),
        vectorProtocol: String = this.vectorProtocol,
        asrMode: String = this.asrMode,
    ) {
        val asrProfiles = voiceProviderConfigurations("asr") + asrConfigurations +
            (asrProvider to com.rhodes.privatechat.shared.voice.VoiceProviderConfiguration(asrBaseUrl, asrModelName, asrApiKey))
        val ttsProfiles = voiceProviderConfigurations("tts") + ttsConfigurations +
            (ttsProvider to com.rhodes.privatechat.shared.voice.VoiceProviderConfiguration(ttsBaseUrl, ttsModelName, ttsApiKey))
        val values = mapOf(
            "vision_mode" to visionMode, "asr_mode" to asrMode,
            "asr_provider_configurations" to Json.encodeToString(asrProfiles),
            "tts_provider_configurations" to Json.encodeToString(ttsProfiles),
            "provider" to provider, "model_name" to normalizeDeepSeekModel(provider, modelName), "custom_url" to customUrl, "api_key" to apiKey,
            "vision_base_url" to visionBaseUrl, "vision_provider" to visionProvider, "vision_model_name" to visionModelName, "vision_api_key" to visionApiKey,
            "vector_provider_mode" to vectorProviderMode, "vector_provider" to vectorProvider, "vector_protocol" to vectorProtocol, "vector_base_url" to vectorBaseUrl, "vector_model_name" to vectorModelName, "vector_api_key" to vectorApiKey,
            "asr_base_url" to asrBaseUrl, "asr_provider" to asrProvider, "asr_model_name" to asrModelName, "asr_api_key" to asrApiKey,
            "tts_base_url" to ttsBaseUrl, "tts_provider" to ttsProvider, "tts_model_name" to ttsModelName, "tts_api_key" to ttsApiKey,
        )
        synchronized(draftLock) {
            values.forEach { (key, value) ->
                draftValues.remove(key)
                settings.putString(key, value)
            }
        }
    }

    // === 通用方法 ===
    fun getString(key: String, default: String = ""): String =
        draftString(key, default)

    fun putString(key: String, value: String) = synchronized(draftLock) {
        if (draftActive) draftValues[key] = value else settings.putString(key, value)
    }

    private fun normalizeDeepSeekModel(provider: String, model: String): String =
        if (provider == "deepseek" && model in setOf("deepseek-chat", "deepseek-reasoner")) "deepseek-v4-flash" else model

    fun getInt(key: String, default: Int = 0): Int =
        draftInt(key, default)

    fun putInt(key: String, value: Int) = synchronized(draftLock) {
        if (draftActive) draftValues[key] = value else settings.putInt(key, value)
    }

    fun getBoolean(key: String, default: Boolean = false): Boolean =
        draftBoolean(key, default)

    fun putBoolean(key: String, value: Boolean) = synchronized(draftLock) {
        if (draftActive) draftValues[key] = value else settings.putBoolean(key, value)
    }

    fun getLong(key: String, default: Long = 0L): Long =
        draftLong(key, default)

    fun putLong(key: String, value: Long) = synchronized(draftLock) {
        if (draftActive) draftValues[key] = value else settings.putLong(key, value)
    }

    fun getSessionRestartAt(sessionId: String): Long = getLong("session_restart_at_$sessionId", 0L)

    fun putSessionRestartAt(sessionId: String, value: Long) = putLong("session_restart_at_$sessionId", value)

    fun getPrivateTurnState(sessionId: String): PrivateTurnState? {
        val raw = getString("private_turn_state_$sessionId", "")
        return raw.takeIf { it.isNotBlank() }?.let { runCatching { Json.decodeFromString<PrivateTurnState>(it) }.getOrNull() }
    }

    fun putPrivateTurnState(sessionId: String, value: PrivateTurnState) =
        putString("private_turn_state_$sessionId", Json.encodeToString(value))

    fun clearPrivateTurnState(sessionId: String) = remove("private_turn_state_$sessionId")

    fun getGroupTurnState(groupId: String): GroupTurnState? {
        val raw = getString("group_turn_state_$groupId", "")
        return raw.takeIf { it.isNotBlank() }?.let { runCatching { Json.decodeFromString<GroupTurnState>(it) }.getOrNull() }
    }

    fun putGroupTurnState(groupId: String, value: GroupTurnState) =
        putString("group_turn_state_$groupId", Json.encodeToString(value))

    fun clearGroupTurnState(groupId: String) = remove("group_turn_state_$groupId")

    fun getGroupPlotSummary(groupId: String): String = getString("group_plot_summary_$groupId", "")

    fun putGroupPlotSummary(groupId: String, value: String) = putString("group_plot_summary_$groupId", value.take(220))

    fun clearGroupPlotSummary(groupId: String) = remove("group_plot_summary_$groupId")

    fun getSummaryCursor(sessionId: String): Long = getLong("summary_cursor_session_$sessionId", 0L)

    fun putSummaryCursor(sessionId: String, value: Long) = putLong("summary_cursor_session_$sessionId", value)

    fun getMemoryExtractionCursor(sessionId: String): Long = getLong("memory_extraction_cursor_session_$sessionId", 0L)

    fun putMemoryExtractionCursor(sessionId: String, value: Long) = putLong("memory_extraction_cursor_session_$sessionId", value)

    fun getStringSet(key: String, default: Set<String> = emptySet()): Set<String> {
        val json = safeGetString(key, "")
        return if (json.isBlank()) default
        else try { Json.decodeFromString<Set<String>>(json) } catch (_: Exception) { default }
    }

    fun putStringSet(key: String, value: Set<String>) =
        putString(key, Json.encodeToString(value))

    fun remove(key: String) = synchronized(draftLock) {
        if (draftActive) draftValues[key] = null else settings.remove(key)
    }

    fun applyContextMode(mode: String) {
        contextMode = mode
        when (mode) {
            "economy" -> {
                historyMessages = 15
                putInt("private_memory_extraction_threshold", 20)
                putInt("group_memory_extraction_threshold", 20)
                putInt("private_group_context_count", 1)
                putInt("group_member_memory_count", 1)
                putInt("event_context_count", 2)
                putInt("daily_moment_target", 1)
                // 省流档：主动消息保持克制（3 条/天），不补句、间隔更长。动态相关设置不动。
                putInt("daily_proactive_chance", 60)
                putInt("daily_proactive_max", 3)
                putInt("proactive_per_operator_daily_max", 1)
                putInt("proactive_followup_chance", 0)
                putInt("proactive_min_gap_minutes", 90)
                putInt("proactive_quiet_after_user_minutes", 20)
                idleProactiveChatEnabled = true
                quietHoursEnabled = true
                momentMemoryV2Enabled = false
                momentMemoryGenerationEnabled = false
                momentCommentMemoryGenerationEnabled = false
                autoDiaryEnabled = false
                putInt("comment_bystander_max", 1)
            }
            "standard" -> {
                historyMessages = 30
                putInt("private_memory_extraction_threshold", 12)
                putInt("group_memory_extraction_threshold", 12)
                putInt("private_group_context_count", 2)
                putInt("group_member_memory_count", 2)
                putInt("event_context_count", 5)
                putInt("daily_moment_target", 1)
                // 标准档（推荐）：每天 8 条上限，最多 6 个角色、其中 2 个会说两句。
                putInt("daily_proactive_chance", 100)
                putInt("daily_proactive_max", 8)
                putInt("proactive_per_operator_daily_max", 2)
                putInt("proactive_followup_chance", 15)
                putInt("proactive_min_gap_minutes", 45)
                putInt("proactive_quiet_after_user_minutes", 15)
                idleProactiveChatEnabled = true
                quietHoursEnabled = true
                momentMemoryV2Enabled = true
                momentMemoryGenerationEnabled = true
                momentCommentMemoryGenerationEnabled = true
                autoDiaryEnabled = false
                putInt("comment_bystander_max", 3)
            }
            "full" -> {
                historyMessages = 60
                putInt("private_memory_extraction_threshold", 8)
                putInt("group_memory_extraction_threshold", 8)
                putInt("private_group_context_count", 4)
                putInt("group_member_memory_count", 2)
                putInt("event_context_count", 8)
                putInt("daily_moment_target", 3)
                // 完整档：最热闹，但仍然有总量与间隔闸门，避免刷屏。
                putInt("daily_proactive_chance", 100)
                putInt("daily_proactive_max", 12)
                putInt("proactive_per_operator_daily_max", 2)
                putInt("proactive_followup_chance", 30)
                putInt("proactive_min_gap_minutes", 25)
                putInt("proactive_quiet_after_user_minutes", 10)
                idleProactiveChatEnabled = true
                quietHoursEnabled = true
                momentMemoryV2Enabled = true
                momentMemoryGenerationEnabled = true
                momentCommentMemoryGenerationEnabled = true
                autoDiaryEnabled = false
                putInt("comment_bystander_max", 4)
            }
        }
    }

    fun clear() =
        settings.clear()

    companion object {
        /**
         * 主动消息权限解析：玩家显式设置过就听玩家的，否则跟随全局开关。
         *
         * 纯函数，便于单元测试。之所以需要它：早期版本在首次安装时把 147 个角色的权限批量写成
         * "无授权"，如果继续把数据库里的旧值当成玩家的真实意愿，绝大多数角色永远不会主动联系。
         */
        fun resolveMsgPermission(explicit: Boolean, storedValue: Boolean, globalDefault: Boolean): Boolean =
            if (explicit) storedValue else globalDefault
    }
}
