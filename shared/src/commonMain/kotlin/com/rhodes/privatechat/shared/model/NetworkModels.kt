package com.rhodes.privatechat.shared.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class ChatCompletionRequest(
    val model: String = "deepseek-v4-flash",
    val messages: List<AiMessage>,
    val stream: Boolean = false,
    val temperature: Double = 0.95,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val max_tokens: Int? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val response_format: ResponseFormat? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val thinking: ThinkingParam? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val enable_thinking: Boolean? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val reasoning_effort: String? = null
)

@Serializable
data class ThinkingParam(val type: String)

@Serializable
data class ResponseFormat(
    val type: String
)

@Serializable
data class AiMessage(
    val role: String,
    val content: String,
    @SerialName("reasoning_content") val reasoningContent: String? = null
)

@Serializable
data class StreamChunk(
    val choices: List<StreamChoice>? = null
)

@Serializable
data class StreamChoice(
    val delta: Delta? = null
)

@Serializable
data class Delta(
    val content: String? = null
)

@Serializable
data class NonStreamResponse(
    val choices: List<NonStreamChoice>? = null,
    val usage: Usage? = null
)

@Serializable
data class Usage(
    @SerialName("prompt_tokens") val promptTokens: Int = 0,
    @SerialName("completion_tokens") val completionTokens: Int = 0,
    @SerialName("total_tokens") val totalTokens: Int = 0,
    @SerialName("prompt_cache_hit_tokens") val promptCacheHitTokens: Int? = null,
    @SerialName("prompt_cache_miss_tokens") val promptCacheMissTokens: Int? = null,
    /**
     * 思维链 token 明细。DeepSeek 官方文档并未承诺该字段，OpenAI 兼容服务商可能返回也可能不返回，
     * 因此保持可空：缺失时调用方按 reasoning_content 长度做“估算”，绝不把估算值当成服务端统计。
     */
    @SerialName("completion_tokens_details") val completionTokensDetails: CompletionTokensDetails? = null
)

@Serializable
data class CompletionTokensDetails(
    @SerialName("reasoning_tokens") val reasoningTokens: Int? = null
)

@Serializable
data class NonStreamChoice(
    val message: AiMessage? = null,
    /** "stop" 正常结束；"length" 说明输出被 max_tokens 截断，用于判断是否需要调整输出预算。 */
    @SerialName("finish_reason") val finishReason: String? = null
)

@Serializable
data class StreamError(
    val error: StreamErrorDetail? = null
)

@Serializable
data class StreamErrorDetail(
    val message: String? = null
)

@Serializable
data class OfflineModeResponse(
    val emotion: String = "",
    val state: String = "",
    val location: String = "",
    val continuity: String = "",
    @SerialName("user_intent_analysis") val userIntentAnalysis: String = "",
    @SerialName("turn_user_type") val turnUserType: String = "",
    @SerialName("turn_anchor") val turnAnchor: String = "",
    @SerialName("turn_advance") val turnAdvance: String = "",
    @SerialName("turn_status") val turnStatus: String = "",
    @SerialName("turn_unresolved") val turnUnresolved: String = "",
    val narration: String = "",
    val dialogue: String = "",
    val affection_mod: Int = 0,
    val segments: List<Segment>? = null,
    @SerialName("heartbeat_level")
    @Serializable(with = HeartbeatLevelSerializer::class)
    val heartbeatLevel: Int? = null
)

@Serializable
data class Segment(
    val type: String = "dialogue",
    val content: String = "",
    val speaker: String = ""
)

@Serializable
data class AnalysisResult(
    val intent_analysis: String = "",
    val user_emotion: String = "",
    val user_need: String = "",
    val suggested_emotion: String = "",
    val suggested_location: String = "",
    val suggested_state: String = "",
    val reply_guidance: String = "",
    val affection_mod: Int = 0
)

@Serializable
data class OnlineModeResponse(
    val emotion: String = "",
    val dialogue: String = "",
    val affection_mod: Int = 0
)

@Serializable
data class SummaryResponse(
    val summary: String = "",
    val keywords: List<String> = emptyList(),
    val anchors: List<AnchorItem> = emptyList()
)

@Serializable
data class AnchorItem(
    val type: String = "event",
    val content: String = "",
    val isPrivate: Boolean = false,
    val importance: String = "",
    val sourceActor: String = "",
    val sourceTarget: String = ""
)

@Serializable
data class UnifiedMemoryResponse(
    val summary: String = "",
    val keywords: List<String> = emptyList(),
    val anchors: List<AnchorItem> = emptyList(),
    val impression_update: ImpressionUpdate = ImpressionUpdate()
)

@Serializable
data class ImpressionUpdate(
    val should_update: Boolean = false,
    val impression: String = "",
    val keywords: List<String> = emptyList(),
    val preferences: List<String> = emptyList(),
    val taboos: List<String> = emptyList()
)

@Serializable
data class ProviderConfig(
    val id: String,
    val name: String,
    val baseUrl: String,
    val models: List<String>,
    val isOpenAICompat: Boolean = true
)

// === Google Gemini 请求/响应模型 ===

@Serializable
data class GoogleGenerationRequest(
    val contents: List<GoogleContent>,
    @SerialName("system_instruction") val systemInstruction: GoogleContent? = null,
    @SerialName("generationConfig") val generationConfig: GoogleGenerationConfig? = null
)

@Serializable
data class PrivateTurnState(
    val emotion: String = "平静",
    val location: String = "未确认",
    val activity: String = "未确认",
    val updatedAt: Long = 0L,
    val currentTopic: String = "当前话题未明确",
    val unresolvedThread: String = "无",
    val pendingAction: String = "无",
    val userIntentAnalysis: String = "",
    val userTurnType: String = "",
    val currentAnchor: String = "",
    val turnAdvance: String = "",
    val threadStatus: String = ""
)

@Serializable
data class GroupTurnState(
    val currentTopic: String = "",
    val userTurnType: String = "",
    val currentAnchor: String = "",
    val turnAdvance: String = "",
    val threadStatus: String = "",
    val nextFocus: String = "",
    /** 本轮每位已发言成员的【成员心情】快照：`标识=心情`，分号分隔。老存档没有该字段时为空。 */
    val memberEmotions: String = "",
    /** memberEmotions 中属于“上一轮没有写、沿用旧值”的标识，用于下一轮标注（沿用上一轮）。 */
    val emotionFallbackKeys: String = "",
    val updatedAt: Long = 0L
)

@Serializable
data class GoogleGenerationConfig(
    @SerialName("maxOutputTokens") val maxOutputTokens: Int? = null,
    val temperature: Double = 0.95
)

@Serializable
data class GoogleContent(
    val parts: List<GooglePart>,
    val role: String = "user"
)

@Serializable
data class GooglePart(
    val text: String
)

@Serializable
data class GoogleGenerateResponse(
    val candidates: List<GoogleCandidate>? = null,
    @SerialName("usageMetadata") val usageMetadata: GoogleUsage? = null
)

@Serializable
data class GoogleCandidate(
    val content: GoogleContent? = null
)

@Serializable
data class GoogleUsage(
    @SerialName("promptTokenCount") val promptTokenCount: Int = 0,
    @SerialName("candidatesTokenCount") val candidatesTokenCount: Int = 0,
    @SerialName("totalTokenCount") val totalTokenCount: Int = 0
)

@Serializable
data class DispatchSegment(
    val type: String = "",
    val content: String = "",
    val operator_states: List<DispatchOperatorState>? = null
)

@Serializable
data class DispatchOperatorState(
    val name: String = "",
    val emotion: String = ""
)

@Serializable
data class DispatchResponse(
    val segments: List<DispatchSegment>? = null,
    val items: List<String>? = null,
    val currency_reward: Int? = 0,
    val net_profit: Int? = 0
)

@Serializable
data class GroupMsgResult(
    val speaker: String = "",
    val message: String = "",
    val type: String = "dialogue",
    /** 本轮该成员的心情短词（2~6 字）。老数据缺少该字段时为空，表示本轮没有解析到心情。 */
    val emotion: String = "",
    /** 该成员的发言标识（稳定 id），用于改名后仍能正确归属；旁白为空。 */
    val speakerId: String = ""
)

@Serializable
data class DispatchEnd(
    val ending_content: String = "",
    val items: List<String> = emptyList(),
    val currency_reward: Int = 0,
    val net_profit: Int = 0
)

@Serializable
data class SuggestionResponse(
    val suggestions: List<String> = emptyList()
)

@Serializable
data class ImpressionResponse(
    val impression: String = "",
    val keywords: List<String> = emptyList(),
    val preferences: List<String> = emptyList(),
    val taboos: List<String> = emptyList()
)
