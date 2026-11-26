package com.rhodes.privatechat.viewmodel.shared

import com.rhodes.privatechat.shared.model.contextContent
import com.rhodes.privatechat.shared.model.MessageQuote
import com.rhodes.privatechat.shared.data.ChatRepository
import com.rhodes.privatechat.shared.model.AiMessage
import com.rhodes.privatechat.shared.model.ChatMessage
import com.rhodes.privatechat.shared.model.MomentComment
import com.rhodes.privatechat.shared.model.Moment
import com.rhodes.privatechat.shared.model.MemoryBatch
import com.rhodes.privatechat.shared.model.MemoryItem
import com.rhodes.privatechat.shared.model.MemoryLevel
import com.rhodes.privatechat.shared.model.MemoryLink
import com.rhodes.privatechat.shared.model.MemorySourceItem
import com.rhodes.privatechat.shared.model.MemorySourceKind
import com.rhodes.privatechat.shared.network.AIService
import com.rhodes.privatechat.shared.settings.SettingsRepository
import com.rhodes.privatechat.shared.vector.MemoryVectorService
import com.rhodes.privatechat.shared.vector.VectorMemory
import com.rhodes.privatechat.shared.vector.VectorSearchRequest
import com.rhodes.privatechat.util.DebugLogger
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.TimeSource

class MemoryV2Pipeline(
    private val repository: ChatRepository,
    private val settings: SettingsRepository,
    private val aiService: AIService,
    private val memoryVectorService: MemoryVectorService? = null,
    private val userNicknameProvider: () -> String,
) {
    private val promotionLocks get() = MemoryPromotionLocks.locks

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val memoryRetryDelaysMs = longArrayOf(10_000L, 60_000L, 300_000L)

    private suspend fun scheduleMemoryRetry(sourceId: Long, token: String, priorFailures: Int, reason: String): String {
        return if (priorFailures < memoryRetryDelaysMs.size) {
            val delayMs = memoryRetryDelaysMs[priorFailures]
            repository.retryMemorySource(sourceId, token, System.currentTimeMillis() + delayMs, reason)
            "将在${delayMs / 1000}秒后进行第${priorFailures + 1}/${memoryRetryDelaysMs.size}次自动重试"
        } else {
            repository.failMemorySource(sourceId, token, reason)
            "已完成${memoryRetryDelaysMs.size}次自动重试，停止自动请求，保留失败窗口"
        }
    }

    private suspend fun requestMemoryModel(messages: List<AiMessage>, requestType: String): String {
        val startedAt = TimeSource.Monotonic.markNow()
        DebugLogger.log("AI/$requestType/请求", "记忆模型请求开始\n厂商=${settings.provider}\n模型=${settings.modelName}\n消息数=${messages.size}\n输入字符=${messages.sumOf { it.content.length }}")
        if (DebugLogger.allowSensitiveTrace) {
            DebugLogger.trace("AI/→$requestType", messages.joinToString("\n\n") { "【${it.role}】\n${it.content}" })
        }
        return try {
            val result = aiService.chat(
                settings.apiKey, messages, settings.provider, settings.modelName, settings.customUrl,
                temperature = settings.aiTemperature, requestType = requestType
            )
            DebugLogger.log("AI/$requestType/响应", "记忆模型请求成功\n耗时=${startedAt.elapsedNow().inWholeMilliseconds}ms\n输入Token=${result.inputTokens}\n输出Token=${result.outputTokens}\n输出字符=${result.content.length}")
            if (settings.provider == "deepseek") {
                val reasoning = result.reasoningContent.orEmpty()
                // 思维链原文不落任何日志：用户可能导出调试日志，思考过程不应出现在里面。
                DebugLogger.log(
                    "AI/$requestType/思维链状态",
                    "请求 thinking.type=${if (result.thinkingDisabled) "disabled" else "未显式设置"}\n" +
                        "响应 reasoning_content_present=${reasoning.isNotBlank()}\n" +
                        "reasoning_content_chars=${reasoning.length}\n" +
                        "思维链原文不写入日志（只保留状态与用量）",
                )
            }
            DebugLogger.trace("AI/←$requestType", result.content)
            result.content
        } catch (e: Exception) {
            DebugLogger.log("AI/$requestType/错误", "记忆模型请求失败\n耗时=${startedAt.elapsedNow().inWholeMilliseconds}ms\n异常=${e::class.simpleName}\n原因=${e.message ?: "未知错误"}")
            throw e
        }
    }

    suspend fun ingestPrivateChat(sessionId: String, operatorId: String, operatorName: String, messages: List<ChatMessage>, currentRound: Int): Boolean {
        if (!settings.memoryV2Enabled || !settings.privateMemoryGenerationEnabled) return false
        if (messages.isEmpty()) return true
        val operationId = DebugLogger.beginOperation("私聊记忆提取", operatorName, sessionId)
        DebugLogger.conversationStep(operationId, "私聊记忆提取", "提取窗口", "进行中", "消息=${messages.size}，范围=${messages.first().id}-${messages.last().id}，阈值=${settings.privateMemoryExtractionThreshold}")
        val sourceText = messages.joinToString("\n") { formatPrivateMessage(it) }
        val source = MemorySourceItem(
            sourceKind = MemorySourceKind.PRIVATE_CHAT,
            ownerType = "operator",
            ownerId = operatorId,
            sourceRefId = "$sessionId:epoch${settings.getMemoryTimelineEpoch(sessionId)}:${messages.first().id}-${messages.last().id}",
            contentText = sourceText,
            timestamp = messages.lastOrNull()?.timestamp ?: System.currentTimeMillis(),
            createdAt = System.currentTimeMillis()
        )
        val sourceId = repository.insertMemorySource(source)
        if (repository.isMemorySourceFinished(sourceId)) {
            DebugLogger.conversationStep(operationId, "私聊记忆提取", "本轮总览", "成功", "重复窗口已处理")
            return true
        }
        val claimToken = sourceId.takeIf { it > 0 }?.let { repository.claimMemorySource(it, System.currentTimeMillis()) }
            ?: run {
                DebugLogger.conversationStep(operationId, "私聊记忆提取", "本轮总览", "失败", "记忆队列正被其他任务处理")
                return false
            }
        val leaseRenewal = launchLeaseRenewal(sourceId, claimToken)
        kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { leaseRenewal.cancel() }

        val l1 = try {
            extractL1(
                sourceKind = MemorySourceKind.PRIVATE_CHAT,
                text = sourceText,
                ownerType = "operator",
                ownerId = operatorId,
                sourceRefId = source.sourceRefId,
                sessionId = sessionId,
                operatorName = operatorName
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            com.rhodes.privatechat.util.DebugLogger.log("MemoryV2", "私聊L1提取失败，已保留队列等待重试: ${e.message?.take(80)}")
            leaseRenewal.cancel()
            val retryMessage = scheduleMemoryRetry(sourceId, claimToken, priorFailures = 0, e.message?.take(160) ?: "提取失败")
            DebugLogger.conversationStep(operationId, "私聊记忆提取", "本轮总览", "失败", "${e.javaClass.simpleName}；$retryMessage")
            return false
        }
        if (settings.getMemoryTimelineEpoch(sessionId) > source.createdAt) {
            repository.skipMemorySource(sourceId, claimToken, "会话时间线已失效")
            leaseRenewal.cancel()
            DebugLogger.conversationStep(operationId, "私聊记忆提取", "本轮总览", "已跳过", "会话时间线已变化，本批记忆不再保存")
            return false
        }
        return try {
            if (l1.isNotEmpty()) {
                val saved = saveMemoryItems(withMessageEvidence(l1, messages))
                DebugLogger.conversationStep(operationId, "私聊记忆提取", "本地保存", "成功", "模型有效=${l1.size}条，新增=${saved.size}条，重复=${l1.size - saved.size}条")
                repository.saveMemoryBatch(MemoryBatch(
                    ownerType = "operator",
                    ownerId = operatorId,
                    sourceKind = MemorySourceKind.PRIVATE_CHAT,
                    targetLevel = MemoryLevel.L1,
                    inputCount = messages.size,
                    outputCount = l1.size,
                    windowStart = messages.first().timestamp,
                    windowEnd = messages.last().timestamp,
                    promptVersion = "memory_v2_l1_v2",
                    createdAt = System.currentTimeMillis()
                ))
            }
            repository.completeMemorySource(sourceId, claimToken)
            if (settings.privateMemoryPromotionEnabled) {
                runCatching {
                    maybePromotePrivateMemory(operatorId, thresholdL1 = settings.memoryV2PromoteL1Threshold, thresholdL2 = settings.memoryV2PromoteL2Threshold)
                }.onFailure { error ->
                    DebugLogger.log("MemoryV2", "私聊长期沉淀失败，将在后续提取时重试: ${error.message?.take(80)}")
                }
            }
            DebugLogger.conversationStep(operationId, "私聊记忆提取", "本轮总览", "成功", if (l1.isEmpty()) "提取完成，本批没有值得长期保存的信息" else "提取完成，已保存${l1.size}条有效记忆")
            true
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            val retryMessage = scheduleMemoryRetry(sourceId, claimToken, priorFailures = 0, e.message?.take(160) ?: "记忆保存失败")
            DebugLogger.conversationStep(operationId, "私聊记忆提取", "本轮总览", "失败", "${e.javaClass.simpleName}；保存失败，$retryMessage")
            false
        } finally {
            leaseRenewal.cancel()
        }
    }

    suspend fun ingestGroupChat(groupId: String, groupName: String, messages: List<ChatMessage>, memberIds: List<String>): Boolean {
        if (!settings.memoryV2Enabled || !settings.groupMemoryGenerationEnabled) return false
        if (messages.isEmpty()) return true
        val operationId = DebugLogger.beginOperation("群聊记忆提取", groupName, groupId)
        DebugLogger.conversationStep(operationId, "群聊记忆提取", "提取窗口", "进行中", "消息=${messages.size}，范围=${messages.first().id}-${messages.last().id}，阈值=${settings.groupMemoryExtractionThreshold}")
        val sourceText = messages.joinToString("\n") { formatGroupMessage(groupName, it) }
        // A group has many extraction windows.  Use the window identity rather than the group
        // identity so deleting one source in memory management cannot purge the whole group.
        val sourceRefId = "$groupId:epoch${settings.getMemoryTimelineEpoch(groupId)}:${messages.first().id}-${messages.last().id}"
        val source = MemorySourceItem(
            sourceKind = MemorySourceKind.GROUP_CHAT,
            ownerType = "group",
            ownerId = groupId,
            sourceRefId = sourceRefId,
            contentText = sourceText,
            timestamp = messages.lastOrNull()?.timestamp ?: System.currentTimeMillis(),
            createdAt = System.currentTimeMillis()
        )
        val sourceId = repository.insertMemorySource(source)
        if (repository.isMemorySourceFinished(sourceId)) {
            DebugLogger.conversationStep(operationId, "群聊记忆提取", "本轮总览", "成功", "重复窗口已处理")
            return true
        }
        val claimToken = sourceId.takeIf { it > 0 }?.let { repository.claimMemorySource(it, System.currentTimeMillis()) }
            ?: run {
                DebugLogger.conversationStep(operationId, "群聊记忆提取", "本轮总览", "失败", "记忆队列正被其他任务处理")
                return false
            }
        val leaseRenewal = launchLeaseRenewal(sourceId, claimToken)
        kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { leaseRenewal.cancel() }
        val l1 = try {
            extractGroupL1(groupId, groupName, sourceText, sourceRefId)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            com.rhodes.privatechat.util.DebugLogger.log("MemoryV2", "群聊L1提取失败，已保留队列等待重试: ${e.message?.take(80)}")
            leaseRenewal.cancel()
            val retryMessage = scheduleMemoryRetry(sourceId, claimToken, priorFailures = 0, e.message?.take(160) ?: "提取失败")
            DebugLogger.conversationStep(operationId, "群聊记忆提取", "本轮总览", "失败", "${e.javaClass.simpleName}；$retryMessage")
            return false
        }
        if (settings.getMemoryTimelineEpoch(groupId) > source.createdAt) {
            repository.skipMemorySource(sourceId, claimToken, "群聊时间线已失效")
            leaseRenewal.cancel()
            DebugLogger.conversationStep(operationId, "群聊记忆提取", "本轮总览", "已跳过", "群聊时间线已变化，本批记忆不再保存")
            return false
        }
        return try {
            if (l1.isNotEmpty()) {
                val savedGroupItems = saveMemoryItems(withMessageEvidence(l1, messages))
                DebugLogger.conversationStep(operationId, "群聊记忆提取", "本地保存", "成功", "模型有效=${l1.size}条，新增=${savedGroupItems.size}条，重复=${l1.size - savedGroupItems.size}条")
                repository.saveMemoryBatch(MemoryBatch(
                    ownerType = "group",
                    ownerId = groupId,
                    sourceKind = MemorySourceKind.GROUP_CHAT,
                    targetLevel = MemoryLevel.L1,
                    inputCount = messages.size,
                    outputCount = l1.size,
                    windowStart = messages.first().timestamp,
                    windowEnd = messages.last().timestamp,
                    promptVersion = "memory_v2_group_l1_v2",
                    createdAt = System.currentTimeMillis()
                ))
                copyGroupMemoriesToMembers(savedGroupItems, memberIds)
            }
            repository.completeMemorySource(sourceId, claimToken)
            if (settings.groupMemoryPromotionEnabled) {
                runCatching {
                    maybePromoteOwnerMemory("group", groupId, MemorySourceKind.GROUP_CHAT, settings.memoryV2PromoteL1Threshold, settings.memoryV2PromoteL2Threshold)
                }.onFailure { error ->
                    DebugLogger.log("MemoryV2", "群聊长期沉淀失败，将在后续提取时重试: ${error.message?.take(80)}")
                }
            }
            DebugLogger.conversationStep(operationId, "群聊记忆提取", "本轮总览", "成功", if (l1.isEmpty()) "提取完成，本批没有值得长期保存的信息" else "提取完成，已保存${l1.size}条有效记忆")
            true
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            val retryMessage = scheduleMemoryRetry(sourceId, claimToken, priorFailures = 0, e.message?.take(160) ?: "记忆保存失败")
            DebugLogger.conversationStep(operationId, "群聊记忆提取", "本轮总览", "失败", "${e.javaClass.simpleName}；保存失败，$retryMessage")
            false
        } finally {
            leaseRenewal.cancel()
        }
    }

    suspend fun ingestMoment(moment: Moment, contextGroup: String = "") {
        if (!settings.memoryV2Enabled || !settings.momentMemoryGenerationEnabled) return
        val sourceText = formatMoment(moment)
        val sourceId = repository.insertMemorySource(
            MemorySourceItem(
                sourceKind = MemorySourceKind.MOMENT,
                ownerType = "operator",
                ownerId = moment.operatorId,
                sourceRefId = moment.id.toString(),
                contentText = sourceText,
                timestamp = moment.createdAt,
                createdAt = System.currentTimeMillis()
            )
        )
        val l1 = listOf(publicEventItem(MemorySourceKind.MOMENT, moment.operatorId, moment.id.toString(), sourceText, moment.createdAt))
        if (l1.isNotEmpty()) {
            saveMemoryItems(l1)
            // Public posts are a shared information source.  The author keeps their own
            // record while all characters can discover the public copy when it is relevant.
            saveMemoryItems(l1.map { it.copy(ownerType = "global", ownerId = "public", sourceTarget = "public", vectorId = "") })
            repository.saveMemoryBatch(MemoryBatch(
                ownerType = "operator",
                ownerId = moment.operatorId,
                sourceKind = MemorySourceKind.MOMENT,
                targetLevel = MemoryLevel.L1,
                inputCount = 1,
                outputCount = l1.size,
                windowStart = moment.createdAt,
                windowEnd = moment.createdAt,
                promptVersion = "memory_v2_moment_l1_v2",
                createdAt = System.currentTimeMillis()
            ))
        }
        if (sourceId > 0) repository.markMemorySourceProcessedL1(sourceId)
        if (settings.momentMemoryPromotionEnabled) {
            maybePromoteOwnerMemory("operator", moment.operatorId, MemorySourceKind.MOMENT, settings.memoryV2PromoteL1Threshold, settings.memoryV2PromoteL2Threshold)
        }
    }

    suspend fun ingestMomentComment(comment: MomentComment, momentId: Long) {
        if (!settings.memoryV2Enabled || !settings.momentCommentMemoryGenerationEnabled) return
        val sourceText = formatMomentComment(comment, momentId)
        val sourceId = repository.insertMemorySource(
            MemorySourceItem(
                sourceKind = MemorySourceKind.MOMENT_COMMENT,
                ownerType = "operator",
                ownerId = comment.operatorId,
                sourceRefId = comment.id.toString(),
                contentText = sourceText,
                timestamp = comment.createdAt,
                createdAt = System.currentTimeMillis()
            )
        )
        val l1 = listOf(publicEventItem(MemorySourceKind.MOMENT_COMMENT, comment.operatorId, comment.id.toString(), sourceText, comment.createdAt))
        if (l1.isNotEmpty()) {
            // Ordinary public chatter is useful as shared short-lived context, but should not
            // also flood each author's personal vector history.
            if (isHighValueComment(comment)) saveMemoryItems(l1)
            saveMemoryItems(l1.map { it.copy(ownerType = "global", ownerId = "public", sourceTarget = "public", vectorId = "") })
            repository.saveMemoryBatch(MemoryBatch(
                ownerType = "operator",
                ownerId = comment.operatorId,
                sourceKind = MemorySourceKind.MOMENT_COMMENT,
                targetLevel = MemoryLevel.L1,
                inputCount = 1,
                outputCount = l1.size,
                windowStart = comment.createdAt,
                windowEnd = comment.createdAt,
                promptVersion = "memory_v2_comment_l1_v2",
                createdAt = System.currentTimeMillis()
            ))
        }
        if (sourceId > 0) repository.markMemorySourceProcessedL1(sourceId)
        if (settings.momentCommentMemoryPromotionEnabled) {
            maybePromoteOwnerMemory("operator", comment.operatorId, MemorySourceKind.MOMENT_COMMENT, settings.memoryV2PromoteL1Threshold, settings.memoryV2PromoteL2Threshold)
        }
    }

    suspend fun ingestDiary(operatorId: String, operatorName: String, diaryId: String, content: String) {
        if (!settings.memoryV2Enabled || !settings.diaryMemoryGenerationEnabled || content.isBlank()) return
        val now = System.currentTimeMillis()
        val originalDiary = diaryId.removePrefix("diary_").toLongOrNull()?.let { repository.diaries.getDiaryById(it) }
        val sourceId = repository.insertMemorySource(MemorySourceItem(
            sourceKind = MemorySourceKind.DIARY, ownerType = "operator", ownerId = operatorId,
            sourceRefId = diaryId, contentText = content, timestamp = originalDiary?.createdAt ?: now, createdAt = originalDiary?.createdAt ?: now))
        if (repository.isMemorySourceFinished(sourceId)) return
        val token = repository.claimMemorySource(sourceId, now) ?: return
        try {
            saveDiaryMemory(operatorId, operatorName, diaryId, content, now)
            repository.completeMemorySource(sourceId, token)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) {
            scheduleMemoryRetry(sourceId, token, 0, error.javaClass.simpleName)
        }
    }

    private suspend fun saveDiaryMemory(operatorId: String, operatorName: String, diaryId: String, content: String, now: Long) {
        saveMemoryItems(listOf(MemoryItem(
            ownerType = "operator", ownerId = operatorId, memoryLevel = MemoryLevel.L1,
            memoryType = "event", sourceKind = MemorySourceKind.DIARY, sourceRefId = diaryId,
            content = "$operatorName 的日记：${content.take(180)}", importance = 45, privacy = "private",
            sourceActor = operatorName, sourceTarget = operatorId, topicKey = topicKey("event", content),
            createdAt = now, updatedAt = now, expiresAt = now + 30L * 86_400_000L)))
        if (settings.diaryMemoryPromotionEnabled) {
            maybePromoteOwnerMemory("operator", operatorId, MemorySourceKind.DIARY,
                settings.memoryV2PromoteL1Threshold, settings.memoryV2PromoteL2Threshold)
        }
    }

    suspend fun maybePromotePrivateMemory(operatorId: String, thresholdL1: Int, thresholdL2: Int) {
        maybePromoteOwnerMemory("operator", operatorId, MemorySourceKind.PRIVATE_CHAT, thresholdL1, thresholdL2)
    }

    private suspend fun maybePromoteOwnerMemory(ownerType: String, ownerId: String, sourceKind: MemorySourceKind, thresholdL1: Int, thresholdL2: Int) {
        val lock = promotionLocks.computeIfAbsent("$ownerType:$ownerId:${sourceKind.name}") { kotlinx.coroutines.sync.Mutex() }
        lock.lock()
        try { maybePromoteOwnerMemoryLocked(ownerType, ownerId, sourceKind, thresholdL1, thresholdL2) }
        finally { lock.unlock() }
    }

    private suspend fun maybePromoteOwnerMemoryLocked(ownerType: String, ownerId: String, sourceKind: MemorySourceKind, thresholdL1: Int, thresholdL2: Int) {
        val now = System.currentTimeMillis()
        // Promotion must preserve the source boundary. In particular, group knowledge must not
        // become a character's private-chat impression just because it has a copied owner.
        val l1Items = repository.getActiveMemoryItemsByLevel(ownerType, ownerId, MemoryLevel.L1, now)
            .filter { it.sourceKind == sourceKind }
        val l1Topic = pickPromotionTopic(l1Items, thresholdL1)
        if (l1Topic != null) {
            val selected = l1Topic.items
            val messages = buildLevelMessages(MemoryV2PromptTemplates.L2, selected)
            val raw = withTimeout(50_000) { requestMemoryModel(messages, "MemoryL2") }
            val l2Items = parsePromotionItems(raw, ownerType, ownerId, MemoryLevel.L2, sourceKind, l1Topic.topicKey, selected)
            if (l2Items.isNotEmpty()) {
                val saved = saveMemoryItems(l2Items)
                if (saved.isNotEmpty()) linkAndArchiveParents(saved, selected, "merge_l1_to_l2")
                repository.saveMemoryBatch(MemoryBatch(
                    ownerType = ownerType,
                    ownerId = ownerId,
                    sourceKind = sourceKind,
                    targetLevel = MemoryLevel.L2,
                    inputCount = selected.size,
                    outputCount = saved.size,
                    windowStart = selected.minOfOrNull { it.createdAt } ?: System.currentTimeMillis(),
                    windowEnd = selected.maxOfOrNull { it.createdAt } ?: System.currentTimeMillis(),
                    promptVersion = "memory_v2_l2_v2",
                    createdAt = System.currentTimeMillis()
                ))
            }
        }

        val l2Items = repository.getActiveMemoryItemsByLevel(ownerType, ownerId, MemoryLevel.L2, now)
            .filter { it.sourceKind == sourceKind }
        val l2Topic = pickPromotionTopic(l2Items, thresholdL2, requireStable = true)
        if (l2Topic != null) {
            val selected = l2Topic.items
            val messages = buildLevelMessages(MemoryV2PromptTemplates.L3, selected)
            val raw = withTimeout(50_000) { requestMemoryModel(messages, "MemoryL3") }
            val l3Items = parsePromotionItems(raw, ownerType, ownerId, MemoryLevel.L3, sourceKind, l2Topic.topicKey, selected)
            if (l3Items.isNotEmpty()) {
                val saved = saveMemoryItems(l3Items)
                if (saved.isNotEmpty()) linkAndArchiveParents(saved, selected, "merge_l2_to_l3")
                repository.saveMemoryBatch(MemoryBatch(
                    ownerType = ownerType,
                    ownerId = ownerId,
                    sourceKind = sourceKind,
                    targetLevel = MemoryLevel.L3,
                    inputCount = selected.size,
                    outputCount = saved.size,
                    windowStart = selected.minOfOrNull { it.createdAt } ?: System.currentTimeMillis(),
                    windowEnd = selected.maxOfOrNull { it.createdAt } ?: System.currentTimeMillis(),
                    promptVersion = "memory_v2_l3_v2",
                    createdAt = System.currentTimeMillis()
                ))
            }
        }
    }

    suspend fun buildPrivateMemoryContext(
        operatorId: String,
        limitL1: Int,
        limitL2: Int,
        limitL3: Int,
        query: String = "",
        applyPrivateSourceFilter: Boolean = false,
        allowedSources: Set<String>? = null,
        visibilities: List<String> = emptyList(),
    ): String {
        if (!settings.memoryV2Enabled) return ""
        val sourcePolicy = allowedSources ?: if (applyPrivateSourceFilter) privateChatAllowedSources() else null
        if (sourcePolicy != null && sourcePolicy.isEmpty()) return ""
        val personal = buildOwnerMemoryContext(
            "operator", operatorId, limitL1, limitL2, limitL3, query,
            sourcePolicy, visibilities = visibilities
        )
        return listOf(
            personal.takeIf { it.isNotBlank() },
        ).filterNotNull().joinToString("\n")
    }

    /** Stores image recognition as a normal L1 item so it follows source permissions and cleanup. */
    suspend fun ingestVision(
        ownerType: String,
        ownerId: String,
        sourceKind: MemorySourceKind,
        sourceRefId: String,
        content: String,
        isPrivate: Boolean,
    ) {
        if (!settings.memoryV2Enabled || content.isBlank()) return
        val now = System.currentTimeMillis()
        val item = MemoryItem(
            ownerType = ownerType, ownerId = ownerId, memoryLevel = MemoryLevel.L1,
            memoryType = "event", sourceKind = sourceKind, sourceRefId = sourceRefId,
            sessionId = sourceRefId.substringBefore(':').takeIf { it.isNotBlank() }.orEmpty(),
            content = content.take(500), importance = 55,
            privacy = if (isPrivate) "private" else "public",
            topicKey = topicKey("vision", content), sourceTarget = ownerId,
            createdAt = now, updatedAt = now, expiresAt = now + 30L * 86_400_000L,
        )
        saveMemoryItems(listOf(item))
    }

    /** Private chat prioritizes recent facts without letting long-term memories fill the candidate pool. */
    suspend fun buildPrivateChatMemoryContext(
        operatorId: String,
        query: String,
        allowedSources: Set<String> = privateChatAllowedSources(),
        allowPrivateVisualRecall: Boolean = settings.privateRecallPrivateChatMemory,
        archiveSessionId: String? = null,
    ): String {
        if (!settings.memoryV2Enabled) return ""
        if (query.isBlank()) return ""
        val now = System.currentTimeMillis()
        val vectorService = memoryVectorService ?: return ""
        val budget = privateRecallBudget(settings.memoryRecallMode)
        val recentCutoff = now - 30L * 86_400_000L
        val candidates = buildList {
            addAll(recallPrivateTier(vectorService, operatorId, query, "memory_v2_l1", budget.recentL1, recentCutoff, Long.MAX_VALUE, true, now, allowedSources))
            addAll(recallPrivateTier(vectorService, operatorId, query, "memory_v2_l1", budget.olderL1, 0L, recentCutoff, false, now, allowedSources))
            addAll(recallPrivateTier(vectorService, operatorId, query, "memory_v2_l2", budget.l2, 0L, Long.MAX_VALUE, false, now, allowedSources))
            addAll(recallPrivateTier(vectorService, operatorId, query, "memory_v2_l3", budget.l3, 0L, Long.MAX_VALUE, false, now, allowedSources))
            if (MemorySourceKind.MANUAL_MEMORY.name in allowedSources) {
                addAll(recallPrivateTier(
                    vectorService, operatorId, query, "manual_memory", budget.manual, 0L,
                    Long.MAX_VALUE, false, now, setOf(MemorySourceKind.MANUAL_MEMORY.name)
                ))
            }
            if (isVisualRecallQuery(query) && allowPrivateVisualRecall) {
                // Legacy visual anchors predate source-kind tags; they are private owner-scoped records.
                addAll(recallPrivateTier(vectorService, operatorId, query, "anchor_vision", 10, recentCutoff, Long.MAX_VALUE, true, now, null))
            }
        }.distinctBy { it.id }

        val ranked = candidates.filter { memory ->
            archiveSessionId == null || memory.sourceId.startsWith("$archiveSessionId:epoch${settings.getMemoryTimelineEpoch(archiveSessionId)}:")
        }.mapNotNull { memory ->
            val type = memory.tags.split(',').getOrNull(1).orEmpty()
            val threshold = minimumPrivateSimilarity(memory.sourceType, type, query)
            if (memory.similarity < threshold) null else memory to privateRecallScore(memory, type, now)
        }.sortedByDescending { it.second }.map { it.first }

        val recallQuestion = UnifiedMemoryContext.shouldIncludeTimeSummary(query)
        val selected = selectPrivateInjection(ranked, recallQuestion, isVisualRecallQuery(query), now)
        val lines = selected.joinToString("\n") { "- ${it.content.take(180)}" }
        return lines.takeIf { it.isNotBlank() }?.let { "【与当前话题相关的经历】\n$it" }.orEmpty()
    }

    private data class PrivateRecallBudget(val recentL1: Int, val olderL1: Int, val l2: Int, val l3: Int, val manual: Int)

    private fun privateRecallBudget(mode: String): PrivateRecallBudget = when (mode) {
        "fast" -> PrivateRecallBudget(recentL1 = 80, olderL1 = 20, l2 = 30, l3 = 20, manual = 20)
        "deep" -> PrivateRecallBudget(recentL1 = 260, olderL1 = 100, l2 = 100, l3 = 40, manual = 40)
        else -> PrivateRecallBudget(recentL1 = 150, olderL1 = 50, l2 = 60, l3 = 30, manual = 30)
    }

    private suspend fun recallPrivateTier(
        vectorService: MemoryVectorService,
        operatorId: String,
        query: String,
        sourceType: String,
        limit: Int,
        minCreatedAt: Long,
        maxCreatedAt: Long,
        preferRecent: Boolean,
        now: Long,
        allowedSources: Set<String>?,
    ): List<VectorMemory> {
        if (limit <= 0 || allowedSources?.isEmpty() == true) return emptyList()
        return runCatching {
            vectorService.search(VectorSearchRequest(
                ownerType = "operator", ownerId = operatorId, query = query,
                limit = limit, sourceTypes = listOf(sourceType), minScore = 0.0, now = now,
                candidateLimit = limit, minCreatedAt = minCreatedAt,
                maxCreatedAt = maxCreatedAt, candidateSourceType = sourceType, preferRecentCandidates = preferRecent,
                sourceKinds = allowedSources?.toList().orEmpty(),
            ))
        }.getOrDefault(emptyList())
    }

    fun privateChatAllowedSources(): Set<String> = buildSet {
        listOf(
            MemorySourceKind.PRIVATE_CHAT,
            MemorySourceKind.GROUP_CHAT,
            MemorySourceKind.MOMENT,
            MemorySourceKind.MOMENT_COMMENT,
            MemorySourceKind.DIARY,
            MemorySourceKind.MANUAL_MEMORY,
        ).forEach { source ->
            if (settings.isMemoryInjectionAllowed("private_chat", source.name)) add(source.name)
        }
    }

    private fun minimumPrivateSimilarity(sourceType: String, memoryType: String, query: String): Double {
        val protected = memoryType in setOf("agreement_commitment", "care_reminder", "preference_expression")
        val recallQuestion = UnifiedMemoryContext.shouldIncludeTimeSummary(query)
        return when {
            protected && recallQuestion -> 0.14
            sourceType == "anchor_vision" -> 0.22
            sourceType == "memory_v2_l1" && memoryType in setOf("emotion_state", "behavior_state", "physiological_state", "event") -> 0.22
            sourceType in setOf("memory_v2_l3", "manual_memory") || protected -> 0.18
            else -> 0.20
        }
    }

    private fun isVisualRecallQuery(query: String): Boolean = listOf(
        "图片", "照片", "相片", "图里", "图中", "这张", "那张", "截图", "画面", "看见", "看到", "物品", "东西"
    ).any { query.contains(it) }

    private fun privateRecallScore(memory: VectorMemory, memoryType: String, now: Long): Double {
        val ageDays = ((now - memory.createdAt).coerceAtLeast(0L) / 86_400_000L).coerceAtMost(90L)
        val recency = when (memory.sourceType) {
            "memory_v2_l1" -> (30.0 - ageDays.coerceAtMost(30L)) / 30.0
            "memory_v2_l2" -> (45.0 - ageDays.coerceAtMost(45L)) / 45.0
            else -> 0.5
        }
        val typeBonus = when (memoryType) {
            "agreement_commitment", "care_reminder" -> 0.05
            "preference_expression" -> 0.03
            else -> 0.0
        }
        return memory.similarity * 0.70 + memory.importance * 0.15 + recency * 0.10 + typeBonus
    }

    private fun selectPrivateInjection(candidates: List<VectorMemory>, expanded: Boolean, visualQuery: Boolean, now: Long): List<VectorMemory> {
        val maxCount = if (expanded) 6 else 4
        val recentL1Limit = if (expanded) 3 else 2
        val selected = mutableListOf<VectorMemory>()
        val selectedTopics = mutableSetOf<String>()

        fun addMatching(limit: Int, predicate: (VectorMemory) -> Boolean) {
            candidates.asSequence().filter(predicate).forEach { memory ->
                if (selected.size >= maxCount || selected.count(predicate) >= limit) return@forEach
                val topic = normalizeForDedup("injected", memory.content)
                if (selectedTopics.add(topic)) selected += memory
            }
        }

        addMatching(recentL1Limit) { it.sourceType == "memory_v2_l1" && now - it.createdAt <= 30L * 86_400_000L }
        if (visualQuery) {
            // A directly relevant image should not be crowded out by generic long-term context.
            addMatching(1) { it.sourceType == "anchor_vision" }
        }
        addMatching(1) { it.sourceType in setOf("memory_v2_l2", "memory_v2_l3", "manual_memory") }
        addMatching(1) {
            val type = it.tags.split(',').getOrNull(1)
            type in setOf("agreement_commitment", "care_reminder", "preference_expression")
        }
        addMatching(maxCount) { true }
        return selected.take(maxCount)
    }

    /**
     * A relationship is a runtime knowledge channel, not a copied memory.  A -> B lets B
     * recall a small, relevant subset of A's private-chat memories for the current response.
     */
    suspend fun buildRelationshipPrivateMemoryContext(operatorId: String, query: String): String {
        if (!settings.memoryV2Enabled) return ""
        val vectorService = memoryVectorService ?: return ""
        if (query.isBlank()) return ""
        val now = System.currentTimeMillis()
        val relations = repository.getReverseRelationships(operatorId)
        if (relations.isEmpty()) return ""
        val candidates = mutableListOf<com.rhodes.privatechat.shared.vector.VectorMemory>()
        relations.forEach { relation ->
            val policy = relationshipRecallPolicy(relation.intimacy) ?: return@forEach
            val recalled = runCatching {
                vectorService.search(
                    VectorSearchRequest(
                        ownerType = "operator",
                        ownerId = relation.operatorId,
                        query = query,
                        limit = policy.candidateLimit,
                        sourceTypes = listOf("memory_v2_l1", "memory_v2_l2", "memory_v2_l3"),
                        sourceKinds = listOf(MemorySourceKind.PRIVATE_CHAT.name),
                        minScore = 0.16,
                        now = now,
                        candidateLimit = 50,
                        minImportance = policy.minImportance / 100.0,
                    )
                )
            }.getOrDefault(emptyList())
            candidates += recalled
                .asSequence()
                .filter { memory -> memory.tags.split(',').any { it == MemorySourceKind.PRIVATE_CHAT.name } }
                .take(2)
                .toList()
        }
        val lines = candidates
            .sortedWith(compareByDescending<com.rhodes.privatechat.shared.vector.VectorMemory> { it.importance }
                .thenByDescending { it.createdAt })
            .distinctBy { normalizeForDedup("relationship", it.content) }
            .take(3)
            .map { "- ${it.content.take(180)}" }
        return lines.takeIf { it.isNotEmpty() }
            ?.joinToString("\n")
            ?.let { "【与当前话题相关的关系网经历】\n$it" }
            .orEmpty()
    }

    suspend fun buildPrivateStableImpression(operatorId: String, limit: Int = 3): String {
        if (!settings.memoryV2Enabled) return ""
        val now = System.currentTimeMillis()
        val items = repository.getActiveMemoryItemsByLevel("operator", operatorId, MemoryLevel.L3, now)
            .filter { it.sourceKind == MemorySourceKind.PRIVATE_CHAT }
            .take(limit)
        return items.joinToString("\n") { "- ${it.content.take(180)}" }
            .takeIf { it.isNotBlank() }
            ?.let { "【该角色对用户的长期稳定印象】\n$it" }
            .orEmpty()
    }

    suspend fun buildPublicMemoryContext(
        query: String,
        limit: Int = 3,
        allowedSources: Set<String> = buildSet {
            if (settings.isMemoryInjectionAllowed("private_chat", "MOMENT")) add(MemorySourceKind.MOMENT.name)
            if (settings.isMemoryInjectionAllowed("private_chat", "MOMENT_COMMENT")) add(MemorySourceKind.MOMENT_COMMENT.name)
        },
    ): String {
        if (!settings.memoryV2Enabled) return ""
        return if (allowedSources.isEmpty()) "" else buildOwnerMemoryContext(
            "global", "public", limit, 0, 0, query, allowedSources
        )
    }

    suspend fun buildOwnerMemoryContext(ownerType: String, ownerId: String, limitL1: Int, limitL2: Int, limitL3: Int, query: String = "", allowedSources: Set<String>? = null, minCreatedAt: Long = 0L, visibilities: List<String> = emptyList()): String {
        if (!settings.memoryV2Enabled) return ""
        val now = System.currentTimeMillis()
        val vectorService = memoryVectorService ?: return ""
        if (query.isBlank() || allowedSources?.isEmpty() == true) return ""
        val candidateLimit = when (settings.memoryRecallMode) {
            "fast" -> 100
            "deep" -> 700
            else -> settings.memoryRecallCandidateLimit
        }
        suspend fun recallLevel(limit: Int, sourceTypes: List<String>): List<VectorMemory> {
            if (limit <= 0) return emptyList()
            return runCatching {
                vectorService.search(VectorSearchRequest(
                    ownerType = ownerType, ownerId = ownerId, query = query, limit = limit,
                    sourceTypes = sourceTypes, sourceKinds = allowedSources?.toList().orEmpty(),
                    candidateSourceType = sourceTypes.singleOrNull().orEmpty(),
                    visibilities = visibilities,
                    minScore = if (settings.memoryRecallMode == "fast") 0.24 else 0.16,
                    now = now, candidateLimit = candidateLimit,
                    minCreatedAt = maxOf(minCreatedAt, if (settings.memoryRecallMode == "fast") now - 30L * 86_400_000L else 0L),
                ))
            }.getOrDefault(emptyList())
        }
        val semantic = buildList {
            addAll(recallLevel(limitL1, listOf("memory_v2_l1")))
            // Manual entries are user-authored durable knowledge and belong with L2 recall.
            addAll(recallLevel(limitL2, listOf("memory_v2_l2", "manual_memory")))
            addAll(recallLevel(limitL3, listOf("memory_v2_l3")))
        }
        val semanticLines = semantic
            .distinctBy { normalizeForDedup("semantic", it.content) }
            .joinToString("\n") { "- ${it.content.take(180)}" }
        return semanticLines.takeIf { it.isNotBlank() }?.let { "【与当前话题相关的经历】\n$it" }.orEmpty()
    }

    private fun formatPrivateMessage(msg: ChatMessage): String {
        if (com.rhodes.privatechat.shared.model.isPrivateRedPacket(msg.type)) {
            return com.rhodes.privatechat.shared.model.PrivateRedPacket.parse(msg.content)
                ?.takeIf { it.status == "claimed" }?.contextText().orEmpty()
        }

        val time = if (msg.timestamp > 0) {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
            sdf.timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
            sdf.format(java.util.Date(msg.timestamp))
        } else "unknown"
        val speaker = if (msg.isMe) "用户" else msg.senderName.ifBlank { "AI" }
        val content = if (msg.type == "ai_json") runCatching {
            val obj = json.parseToJsonElement(msg.content).jsonObject
            val segments = obj["segments"]?.jsonArray ?: return@runCatching ""
            segments.mapNotNull { element ->
                val segment = element.jsonObject
                if (segment["recalled"]?.jsonPrimitive?.contentOrNull.equals("true", true)) null
                else segment["content"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            }.joinToString(" ")
        }.getOrDefault("") else msg.contextContent(400, 500)
        return content.takeIf { it.isNotBlank() }?.let { "[$time] $speaker：${if (msg.isMe && msg.quoteJson != null) it else it.take(240)}" }.orEmpty()
    }

    private suspend fun withSourceEvidence(items: List<MemoryItem>, sourceRefId: String): List<MemoryItem> {
        if (!sourceRefId.contains(":epoch")) return items // Legacy provenance is unknown, not fabricated.
        val range = sourceRefId.substringAfterLast(':').split('-')
        val first = range.getOrNull(0)?.toLongOrNull() ?: return items
        val last = range.getOrNull(1)?.toLongOrNull() ?: return items
        val sessionId = sourceRefId.substringBefore(":epoch")
        val messages = repository.getMessagesAfterCursor(sessionId, first - 1, 0L, (last - first + 1).coerceAtMost(10000L))
            .filter { it.id <= last }
        return if (messages.isEmpty()) items else withMessageEvidence(items, messages)
    }

    private fun withMessageEvidence(items: List<MemoryItem>, messages: List<ChatMessage>): List<MemoryItem> = items.map { item ->
        val existing = runCatching { json.parseToJsonElement(item.rawJson) as? JsonObject }.getOrNull().orEmpty()
        item.copy(rawJson = JsonObject(existing + ("sourceMessageIds" to kotlinx.serialization.json.JsonArray(messages.map { kotlinx.serialization.json.JsonPrimitive(it.id) })) ).toString())
    }

    private suspend fun extractL1(
        sourceKind: MemorySourceKind,
        text: String,
        ownerType: String,
        ownerId: String,
        sourceRefId: String,
        sessionId: String,
        operatorName: String
    ): List<MemoryItem> {
        val messages = listOf(
            AiMessage("system", MemoryV2PromptTemplates.getL1(sourceKind.name) + "\n" + MessageQuote.PROMPT_RULE),
            AiMessage("user", "【提取资料】\n系统提供的当前昵称：${userNicknameProvider()}\n干员：$operatorName\n内容：\n$text")
        )
        val raw = withTimeout(50_000) { requestMemoryModel(messages, "MemoryL1_${sourceKind.name}") }
        return parseExtractedL1(raw, ownerType, ownerId, sourceKind, sourceRefId, sessionId)
    }

    private suspend fun extractGroupL1(groupId: String, groupName: String, text: String, sourceRefId: String): List<MemoryItem> {
        val messages = listOf(
            AiMessage("system", MemoryV2PromptTemplates.getL1("GROUP_CHAT") + "\n" + MessageQuote.PROMPT_RULE),
            AiMessage("user", "【提取资料】\n系统提供的当前昵称：${userNicknameProvider()}\n群聊：$groupName\n内容：\n$text")
        )
        val raw = withTimeout(50_000) { requestMemoryModel(messages, "MemoryL1_GROUP_CHAT") }
        return parseExtractedL1(raw, "group", groupId, MemorySourceKind.GROUP_CHAT, sourceRefId, groupId)
    }

    private fun formatGroupMessage(groupName: String, msg: ChatMessage): String {
        val time = if (msg.timestamp > 0) {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
            sdf.timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
            sdf.format(java.util.Date(msg.timestamp))
        } else "unknown"
        if (msg.isMe) return "[$time] 群聊「$groupName」中，用户：${msg.contextContent()}"
        if (msg.type == "ai_json") {
            val items = runCatching {
                val root = json.parseToJsonElement(msg.content)
                val arr = root as? kotlinx.serialization.json.JsonArray
                    ?: (root as? JsonObject)?.get("messages")?.jsonArray
                    ?: (root as? JsonObject)?.get("segments")?.jsonArray
                    ?: kotlinx.serialization.json.JsonArray(emptyList())
                arr.mapNotNull { element ->
                    val obj = element.jsonObject
                    if (obj["recalled"]?.jsonPrimitive?.contentOrNull.equals("true", true)) return@mapNotNull null
                    val speaker = obj["speaker"]?.jsonPrimitive?.contentOrNull
                        ?: obj["sender"]?.jsonPrimitive?.contentOrNull
                        ?: return@mapNotNull null
                    val content = obj["message"]?.jsonPrimitive?.contentOrNull
                        ?: obj["content"]?.jsonPrimitive?.contentOrNull
                        ?: obj["text"]?.jsonPrimitive?.contentOrNull
                        ?: return@mapNotNull null
                    if (content.isBlank()) null else "${if (speaker == "旁白" || obj["type"]?.jsonPrimitive?.contentOrNull.equals("narration", true)) "旁白" else speaker}：${content.trim()}"
                }
            }.getOrDefault(emptyList())
            if (items.isNotEmpty()) return "[$time] 群聊「$groupName」中，${items.joinToString("\n").take(800)}"
        }
        if (msg.type == "ai_json") return ""
        return "[$time] 群聊「$groupName」中，${msg.senderName.ifBlank { "成员" }}：${msg.contextContent()}"
    }

    private fun formatMoment(moment: Moment): String {
        val time = if (moment.createdAt > 0) {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
            sdf.timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
            sdf.format(java.util.Date(moment.createdAt))
        } else "unknown"
        return "[$time] ${moment.operatorName}发布动态：${moment.content.take(240)}"
    }

    private fun formatMomentComment(comment: MomentComment, momentId: Long): String {
        val time = if (comment.createdAt > 0) {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
            sdf.timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
            sdf.format(java.util.Date(comment.createdAt))
        } else "unknown"
        return "[$time] ${comment.operatorName}评论动态#$momentId：${comment.content.take(240)}"
    }

    private fun buildLevelMessages(base: String, items: List<MemoryItem>): List<AiMessage> = listOf(
        AiMessage("system", base),
        AiMessage("user", "【待合并记忆 JSON】\n${json.encodeToString(ListSerializer(MemoryItem.serializer()), items)}")
    )

    private fun parseMemoryItems(raw: String, ownerType: String, ownerId: String, level: MemoryLevel, sourceKind: MemorySourceKind, sourceRefId: String = "", sessionId: String = ""): List<MemoryItem> {
        return try {
            val clean = aiService.cleanJson(raw)
            val arr = json.decodeFromString(ListSerializer(JsonObject.serializer()), clean)
            arr.mapNotNull { obj ->
                val type = textValue(obj["type"])?.takeIf { it in allowedTypes } ?: return@mapNotNull null
                val content = sanitizeContent(textValue(obj["content"]).orEmpty()).takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val nickname = textValue(obj["nickname"])?.takeIf { it.isNotBlank() } ?: userNicknameProvider()
                val importance = intValue(obj["importance"]).coerceIn(0, 100)
                val requestedPrivacy = textValue(obj["privacy"])?.takeIf { it in allowedPrivacy }
                val policy = MemoryPrivacyPolicy.forSource(sourceKind, ownerType, ownerId, content)
                // Source policy is authoritative: private chats never become public by model choice,
                // while public posts/comments cannot be downgraded into a private hidden record.
                val privacy = when (sourceKind) {
                    MemorySourceKind.PRIVATE_CHAT -> "private"
                    MemorySourceKind.MOMENT, MemorySourceKind.MOMENT_COMMENT, MemorySourceKind.GROUP_CHAT -> "public"
                    else -> requestedPrivacy ?: policy.privacy
                }
                val unmetNeed = booleanValue(obj["unmet_need"])
                val location = textValue(obj["location"])?.takeIf { it.isNotBlank() }
                val emotionValence = textValue(obj["emotion_valence"])?.takeIf { it in allowedEmotionValence } ?: "neutral"
                val eventTime = textValue(obj["event_time"])?.takeIf { it.isNotBlank() }
                val scheduledTime = textValue(obj["scheduled_time"])?.takeIf { it.isNotBlank() }
                val action = textValue(obj["action"]) ?: ""
                val careType = textValue(obj["care_type"])?.takeIf { it in allowedCareTypes } ?: "none"
                MemoryItem(
                    ownerType = ownerType,
                    ownerId = ownerId,
                    memoryLevel = level,
                    memoryType = type,
                    sourceKind = sourceKind,
                    sourceRefId = sourceRefId,
                    sessionId = sessionId,
                    content = content,
                    nickname = nickname,
                    importance = importance,
                    privacy = privacy,
                    unmetNeed = unmetNeed,
                    location = location,
                    emotionValence = emotionValence,
                    eventTime = eventTime,
                    scheduledTime = scheduledTime,
                    action = action,
                    careType = careType,
                    topicKey = if (level == MemoryLevel.L1) topicKey(type, content) else "",
                    sourceActor = nickname,
                    sourceTarget = ownerId,
                    lastUsedAt = 0L,
                    usedCount = 0,
                    confidence = if (level == MemoryLevel.L1) 0.8 else 0.85,
                    rawJson = obj.toString(),
                    createdAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis(),
                    expiresAt = expiresAtFor(type, level)
                )
            }.distinctBy { normalizeForDedup(it.memoryType, it.content) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** A legal empty array means no durable fact; malformed or unusable output must be retried. */
    private fun parseExtractedL1(
        raw: String,
        ownerType: String,
        ownerId: String,
        sourceKind: MemorySourceKind,
        sourceRefId: String,
        sessionId: String,
    ): List<MemoryItem> {
        val clean = aiService.cleanJson(raw)
        val objects = try {
            json.decodeFromString(ListSerializer(JsonObject.serializer()), clean)
        } catch (e: Exception) {
            throw IllegalStateException("记忆模型返回的 JSON 不是数组", e)
        }
        val parsed = parseMemoryItems(clean, ownerType, ownerId, MemoryLevel.L1, sourceKind, sourceRefId, sessionId)
        DebugLogger.log("Memory/Parse", "记忆内容解析完成：模型返回=${objects.size}条，有效记忆=${parsed.size}条")
        if (objects.isNotEmpty() && parsed.isEmpty()) {
            throw IllegalStateException("记忆模型返回了内容，但没有可用记忆项")
        }
        val discardedCount = objects.size - parsed.size
        if (discardedCount > 0) {
            DebugLogger.log("MemoryV2", "L1提取部分降级：总项=${objects.size}，有效=${parsed.size}，丢弃=$discardedCount")
        }
        if (objects.size >= 2 && parsed.size * 2 <= objects.size) {
            throw IllegalStateException("记忆模型有效项不足一半，等待重试（有效=${parsed.size}/${objects.size}）")
        }
        return parsed.take(MAX_L1_ITEMS_PER_EXTRACTION)
    }

    /** Replays unprocessed private/group source windows after transient model or network failures. */
    suspend fun retryPendingSources(limit: Int = 20): Int {
        if (!settings.memoryV2Enabled) return 0
        var succeeded = 0
        val now = System.currentTimeMillis()
        repository.claimPendingMemorySources(now, limit).forEach { (source, token) -> coroutineScope {
            val leaseRenewal = launch {
                while (true) {
                    delay(60_000L)
                    repository.renewMemorySourceLease(source.id, token, System.currentTimeMillis())
                }
            }
            try {
            val generationDisabled = when (source.sourceKind) {
                MemorySourceKind.PRIVATE_CHAT -> !settings.privateMemoryGenerationEnabled
                MemorySourceKind.GROUP_CHAT -> !settings.groupMemoryGenerationEnabled
                MemorySourceKind.DIARY -> !settings.diaryMemoryGenerationEnabled
                else -> false
            }
            if (generationDisabled) {
                // Keep the durable window for a later re-enable, but never make a model request
                // while the user has disabled generation for this source.
                repository.releaseMemorySource(source.id, token, System.currentTimeMillis() + 60_000L, "该来源的记忆生成已关闭")
                DebugLogger.log("MemoryV2", "记忆队列暂停 id=${source.id}: 该来源的记忆生成已关闭")
                return@coroutineScope
            }
            val timelineId = when (source.sourceKind) {
                MemorySourceKind.PRIVATE_CHAT -> source.sourceRefId.substringBefore(":epoch")
                MemorySourceKind.GROUP_CHAT -> source.ownerId
                else -> ""
            }
            if (timelineId.isNotBlank() && settings.getMemoryTimelineEpoch(timelineId) > source.createdAt) {
                repository.skipMemorySource(source.id, token, "来源时间线已失效")
                return@coroutineScope
            }
            var retryScheduled = false
            val completed = runCatching {
                when (source.sourceKind) {
                    MemorySourceKind.PRIVATE_CHAT -> {
                        val operator = repository.getOperator(source.ownerId) ?: return@runCatching false
                        val sessionId = source.sourceRefId.substringBefore(":epoch")
                        val l1 = extractL1(source.sourceKind, source.contentText, source.ownerType, source.ownerId, source.sourceRefId, sessionId, operator.name)
                        if (settings.getMemoryTimelineEpoch(sessionId) > source.createdAt) return@runCatching false
                        if (l1.isNotEmpty()) saveMemoryItems(withSourceEvidence(l1, source.sourceRefId))
                        if (settings.privateMemoryPromotionEnabled) maybePromotePrivateMemory(source.ownerId, settings.memoryV2PromoteL1Threshold, settings.memoryV2PromoteL2Threshold)
                        true
                    }
                    MemorySourceKind.GROUP_CHAT -> {
                        val group = repository.getSession(source.ownerId) ?: return@runCatching false
                        val l1 = extractGroupL1(source.ownerId, group.operatorName, source.contentText, source.sourceRefId)
                        if (settings.getMemoryTimelineEpoch(source.ownerId) > source.createdAt) return@runCatching false
                        if (l1.isNotEmpty()) {
                            val saved = saveMemoryItems(withSourceEvidence(l1, source.sourceRefId))
                            val memberIds = group.members.split(',').map { it.trim() }.filter { it.isNotBlank() }
                            copyGroupMemoriesToMembers(saved, memberIds)
                        }
                        if (settings.groupMemoryPromotionEnabled) maybePromoteOwnerMemory("group", source.ownerId, source.sourceKind, settings.memoryV2PromoteL1Threshold, settings.memoryV2PromoteL2Threshold)
                        true
                    }
                    MemorySourceKind.DIARY -> {
                        val op = repository.getOperator(source.ownerId) ?: return@runCatching false
                        val diary = source.sourceRefId.removePrefix("diary_").toLongOrNull()?.let { repository.diaries.getDiaryById(it) }
                            ?: return@runCatching false
                        if (diary.operatorId != source.ownerId) return@runCatching false
                        saveDiaryMemory(op.id, op.name, source.sourceRefId, source.contentText, source.createdAt)
                        true
                    }
                    else -> false
                }
            }.getOrElse { error ->
                if (error is kotlinx.coroutines.CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException) throw error
                val reason = error.message?.take(160) ?: "未知错误"
                retryScheduled = true
                val retryMessage = scheduleMemoryRetry(source.id, token, source.retryCount, reason)
                DebugLogger.log("MemoryV2", "记忆队列重试失败 id=${source.id}: $reason；$retryMessage")
                false
            }
            if (completed) {
                repository.completeMemorySource(source.id, token)
                succeeded++
            } else if (!retryScheduled) {
                repository.skipMemorySource(source.id, token, "来源已删除或类型不支持")
            }
            } finally {
                leaseRenewal.cancel()
            }
        } }
        return succeeded
    }

    private suspend fun copyGroupMemoriesToMembers(items: List<MemoryItem>, memberIds: List<String>) {
        if (!settings.groupMemoryCopyToMembersEnabled) return
        val longTermShared = items.filter {
            it.importance >= 70 && it.memoryType in setOf(
                "agreement_commitment", "care_reminder", "preference_expression",
                "evaluation_opinion", "self_cognition_statement"
            )
        }
        memberIds.distinct().filter { it.isNotBlank() }.forEach { memberId ->
            saveMemoryItems(longTermShared.map { item ->
                item.copy(
                    id = 0, ownerType = "operator", ownerId = memberId,
                    sourceTarget = memberId, vectorId = "",
                    createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis(),
                )
            })
        }
    }

    private fun launchLeaseRenewal(sourceId: Long, token: String): kotlinx.coroutines.Job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
        while (true) {
            delay(60_000L)
            repository.renewMemorySourceLease(sourceId, token, System.currentTimeMillis())
        }
    }

    private suspend fun saveMemoryItems(items: List<MemoryItem>): List<MemoryItem> {
        val saved = mutableListOf<MemoryItem>()
        items.forEach { item ->
            val id = try {
                repository.insertMemoryItemIfAbsent(item, System.currentTimeMillis()) ?: return@forEach
            } catch (e: Exception) {
                DebugLogger.log("Memory/SaveError", "记忆保存失败：${e::class.simpleName}，原因=${e.message?.take(160) ?: "未知原因"}")
                throw e
            }
            if (id > 0) {
                val withId = item.copy(id = id)
                saveMemoryItemToVector(id, withId)
                saved += withId
            }
        }
        DebugLogger.log("Memory/Save", "记忆保存完成：新增=${saved.size}条，输入=${items.size}条")
        return saved
    }

    private suspend fun linkAndArchiveParents(children: List<MemoryItem>, parents: List<MemoryItem>, linkType: String) {
        val now = System.currentTimeMillis()
        val parentIds = parents.filter { it.id > 0 }.map { it.id }.toSet()
        val links = children.filter { it.id > 0 }.flatMap { child ->
            evidenceIdsFrom(child.rawJson).filter { it in parentIds }.distinct().map { parentId ->
                MemoryLink(parentMemoryId = parentId, childMemoryId = child.id, linkType = linkType, createdAt = now)
            }
        }
        repository.memoryV2.finishPromotion(children, parents, links, memoryVectorService?.currentEmbeddingSignature().orEmpty(), now)
    }

    /** Public social activity is recorded directly.  It does not spend an AI call per post. */
    private fun publicEventItem(sourceKind: MemorySourceKind, ownerId: String, sourceRefId: String, content: String, eventAt: Long): MemoryItem {
        val now = System.currentTimeMillis()
        return MemoryItem(
            ownerType = "operator",
            ownerId = ownerId,
            memoryLevel = MemoryLevel.L1,
            memoryType = "event",
            sourceKind = sourceKind,
            sourceRefId = sourceRefId,
            content = content.take(180),
            importance = 35,
            privacy = "public",
            eventTime = eventAt.takeIf { it > 0 }?.let {
                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).apply {
                    timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
                }.format(java.util.Date(it))
            },
            sourceActor = ownerId,
            sourceTarget = ownerId,
            topicKey = topicKey("event", content),
            createdAt = now,
            updatedAt = now,
            expiresAt = now + 30L * 86_400_000L,
        )
    }

    private fun parsePromotionItems(
        raw: String,
        ownerType: String,
        ownerId: String,
        level: MemoryLevel,
        sourceKind: MemorySourceKind,
        topicKey: String,
        parents: List<MemoryItem>
    ): List<MemoryItem> {
        val parsed = parseMemoryItems(raw, ownerType, ownerId, level, sourceKind)
        val objects = runCatching { json.decodeFromString(ListSerializer(JsonObject.serializer()), aiService.cleanJson(raw)) }.getOrDefault(emptyList())
        val allowedIds = parents.map { it.id }.filter { it > 0 }.toSet()
        return parsed.mapIndexedNotNull { index, item ->
            val evidenceIds = objects.getOrNull(index)?.let { obj: JsonObject -> evidenceIdsFrom(obj) }
                ?.filter { it in allowedIds }
                ?.distinct()
                .orEmpty()
            if (evidenceIds.isEmpty()) null else withPromotionMeta(item, topicKey, parents.filter { it.id in evidenceIds }, level)
        }.take(if (level == MemoryLevel.L2) MAX_L2_ITEMS_PER_PROMOTION else MAX_L3_ITEMS_PER_PROMOTION)
    }

    private fun evidenceIdsFrom(jsonText: String): List<Long> = runCatching<List<Long>> {
        val obj = json.parseToJsonElement(jsonText).jsonObject
        evidenceIdsFrom(obj)
    }.getOrDefault(emptyList())

    private fun evidenceIdsFrom(obj: JsonObject): List<Long> {
        val value = obj["evidence_ids"] ?: return emptyList()
        return runCatching {
            value.jsonArray.mapNotNull { it.jsonPrimitive.longOrNull ?: it.jsonPrimitive.contentOrNull?.toLongOrNull() }
        }.getOrElse {
            value.jsonPrimitive.contentOrNull.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }
        }
    }

    private suspend fun saveMemoryItemToVector(id: Long, item: MemoryItem) {
        val service = memoryVectorService ?: return
        if (item.content.isBlank()) return
        val indexed = item.copy(id = id)
        val vectorId = MemoryVectorFormatter.vectorId(indexed)
        try {
            service.saveMemory(
                VectorMemory(
                    id = vectorId,
                    ownerType = item.ownerType,
                    ownerId = item.ownerId,
                    sourceType = MemoryVectorFormatter.sourceType(indexed),
                    sourceId = item.sourceRefId.ifBlank { item.sessionId },
                    content = MemoryVectorFormatter.content(indexed), originMemoryId = id, originContent = item.content,
                    importance = item.importance.coerceIn(0, 100) / 100.0,
                    tags = MemoryVectorFormatter.tags(indexed),
                    visibility = item.privacy ?: defaultPrivacy(item.sourceKind),
                    createdAt = item.createdAt,
                    expiresAt = item.expiresAt,
                )
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            com.rhodes.privatechat.util.DebugLogger.log("Vector/Save", "记忆向量写入失败 owner=${item.ownerId} level=${item.memoryLevel} err=${e.message?.take(80)}")
        }
    }

    private fun textValue(element: JsonElement?): String? = element?.jsonPrimitive?.contentOrNull?.trim()

    private fun intValue(element: JsonElement?): Int {
        val primitive = element?.jsonPrimitive ?: return 0
        return primitive.intOrNull ?: primitive.contentOrNull?.toIntOrNull() ?: 0
    }

    private fun booleanValue(element: JsonElement?): Boolean {
        val primitive = element?.jsonPrimitive ?: return false
        return primitive.booleanOrNull ?: primitive.contentOrNull?.equals("true", true) == true
    }

    private fun sanitizeContent(value: String): String {
        return value
            .replace("系统记录", "")
            .replace("记忆锚点", "")
            .replace("锚点", "")
            .replace("摘要", "")
            .replace("好感度", "")
            .replace("affection", "", ignoreCase = true)
            .trim(' ', '，', '。', ',', ';', '；')
            .take(120)
    }

    private fun normalizeForDedup(type: String, content: String): String {
        return type + ":" + content.lowercase().filterNot { it.isWhitespace() || it in "，。！？；,.!?;：:" }
    }

    private fun defaultPrivacy(sourceKind: MemorySourceKind): String = when (sourceKind) {
        MemorySourceKind.PRIVATE_CHAT -> "private"
        MemorySourceKind.GROUP_CHAT, MemorySourceKind.MOMENT, MemorySourceKind.MOMENT_COMMENT -> "public"
        else -> "shared"
    }

    private fun isHighValueComment(comment: MomentComment): Boolean {
        if (comment.operatorId == "user") return true
        val text = comment.content
        return HIGH_VALUE_COMMENT_TERMS.any { it in text }
    }


    private fun expiresAtFor(type: String, level: MemoryLevel): Long {
        val configuredDays = settings.cleanDaysMemoryItems
        return if (configuredDays < 0) Long.MAX_VALUE else System.currentTimeMillis() + configuredDays * 86_400_000L
    }

    private data class PromotionTopic(val topicKey: String, val items: List<MemoryItem>)

    private data class RelationshipRecallPolicy(val candidateLimit: Int, val minImportance: Int)

    private fun relationshipRecallPolicy(intimacy: Int): RelationshipRecallPolicy? = when (intimacy) {
        in 0..19 -> null
        in 20..39 -> RelationshipRecallPolicy(candidateLimit = 1, minImportance = 80)
        in 40..59 -> RelationshipRecallPolicy(candidateLimit = 2, minImportance = 65)
        in 60..79 -> RelationshipRecallPolicy(candidateLimit = 3, minImportance = 50)
        else -> RelationshipRecallPolicy(candidateLimit = 5, minImportance = 35)
    }

    private fun pickPromotionTopic(items: List<MemoryItem>, threshold: Int, requireStable: Boolean = false): PromotionTopic? {
        if (items.size < threshold) return null
        val grouped = items
            .filter { it.content.isNotBlank() && it.importance >= 20 }
            .groupBy { topicKey(it.memoryType, it.content) }
            .mapValues { (_, values) -> values.sortedByDescending { promotionItemScore(it) } }
            .filterValues { values -> values.size >= topicThreshold(threshold, values) }
        if (grouped.isEmpty()) return null
        val picked = grouped.maxByOrNull { (_, values) -> values.sumOf { it.importance } + values.size * 10 } ?: return null
        val selected = picked.value.take(12)
        if (requireStable && !isStableEnoughForL3(selected)) return null
        return PromotionTopic(picked.key, selected)
    }

    private fun topicThreshold(baseThreshold: Int, values: List<MemoryItem>): Int {
        val strong = values.any { it.importance >= 80 || it.unmetNeed || it.memoryType == "agreement_commitment" || it.memoryType == "care_reminder" }
        return if (strong) settings.memoryV2ImportantPromotionThreshold else baseThreshold
    }

    private fun promotionItemScore(item: MemoryItem): Long {
        val ageDays = ((System.currentTimeMillis() - item.createdAt).coerceAtLeast(0L) / 86_400_000L).coerceAtMost(30L)
        val recency = 30L - ageDays
        return item.importance * 100L + recency
    }

    private fun isStableEnoughForL3(items: List<MemoryItem>): Boolean {
        if (items.size < 3 && items.none { it.importance >= 85 }) return false
        val times = items.map { it.createdAt }.filter { it > 0 }
        val span = if (times.size >= 2) (times.maxOrNull() ?: 0L) - (times.minOrNull() ?: 0L) else 0L
        val stableType = items.any { it.memoryType in stableMemoryTypes }
        return stableType && (span >= 3L * 86_400_000L || items.size >= 4 || items.any { it.importance >= 90 })
    }

    private fun topicKey(memoryType: String, content: String): String {
        val typeGroup = when (memoryType) {
            "preference_expression" -> "preference"
            "agreement_commitment", "care_reminder", "intent_wish" -> "plan"
            "emotion_state", "behavior_state", "physiological_state" -> "state"
            "evaluation_opinion", "self_cognition_statement" -> "relation"
            "external_knowledge" -> "knowledge"
            else -> "event"
        }
        val tokens = content
            .replace(Regex("""[\s，。！？；,.!?;：:\"'“”‘’【】\[\]（）()]"""), "")
            .windowed(2, 1, partialWindows = false)
            .filterNot { token -> commonTopicNoise.any { token.contains(it) } }
            .take(8)
            .joinToString("")
            .take(24)
        return "$typeGroup:${tokens.ifBlank { memoryType }}"
    }

    private fun withPromotionMeta(item: MemoryItem, topicKey: String, parents: List<MemoryItem>, targetLevel: MemoryLevel): MemoryItem {
        val primarySource = parents.firstOrNull()
        val meta = buildJsonObject {
            put("topic_key", topicKey)
            put("evidence_count", parents.size)
            put("evidence_ids", parents.map { it.id }.filter { it > 0 }.joinToString(","))
            put("promoted_to", targetLevel.name)
            put("source_levels", parents.map { it.memoryLevel.name }.distinct().joinToString(","))
            put("last_evidence_at", parents.maxOfOrNull { it.createdAt } ?: item.createdAt)
            put("source_kinds", parents.map { it.sourceKind.name }.distinct().joinToString(","))
        }.toString()
        val maxImportance = maxOf(item.importance, parents.maxOfOrNull { it.importance } ?: item.importance)
        val privacy = if (parents.any { it.privacy == "private" }) "private" else item.privacy
        return item.copy(
            importance = maxImportance.coerceIn(0, 100),
            privacy = privacy,
            // Derived memory must retain a deletable source/session identity.  Without this,
            // clearing a conversation could leave its promoted L2/L3 facts recallable.
            sourceRefId = primarySource?.sourceRefId.orEmpty(),
            sessionId = primarySource?.sessionId.orEmpty(),
            topicKey = topicKey,
            sourceActor = parents.firstOrNull()?.sourceActor ?: item.sourceActor,
            sourceTarget = parents.firstOrNull()?.sourceTarget ?: item.sourceTarget,
            lastUsedAt = 0L,
            usedCount = 0,
            confidence = (0.8 + parents.size * 0.02).coerceAtMost(0.95),
            rawJson = meta,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
    }

    private companion object {
        const val MAX_L1_ITEMS_PER_EXTRACTION = 5
        const val MAX_L2_ITEMS_PER_PROMOTION = 2
        const val MAX_L3_ITEMS_PER_PROMOTION = 1
        val HIGH_VALUE_COMMENT_TERMS = setOf("答应", "约定", "承诺", "计划", "决定", "以后", "生日", "搬家", "住在", "工作")
        val allowedTypes = setOf(
            "emotion_state", "behavior_state", "physiological_state", "event", "agreement_commitment",
            "intent_wish", "preference_expression", "evaluation_opinion", "self_cognition_statement",
            "external_knowledge", "care_reminder"
        )
        val allowedPrivacy = setOf("public", "private", "shared")
        val allowedEmotionValence = setOf("positive", "neutral", "negative", "mixed")
        val allowedCareTypes = setOf("comfort", "remind", "celebrate", "accompany", "none")
        val stableMemoryTypes = setOf("preference_expression", "agreement_commitment", "care_reminder", "evaluation_opinion", "self_cognition_statement")
        val commonTopicNoise = setOf("用户", "今天", "昨天", "最近", "表示", "觉得", "希望", "提到", "自己", "没有", "可以")
    }
}
