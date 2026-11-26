package com.rhodes.privatechat.ui.chat.component

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.rhodes.privatechat.ui.common.OperatorAvatarImage
import com.rhodes.privatechat.ui.common.ThemedDropdownMenu
import com.rhodes.privatechat.ui.common.TerminalPanelShape
import com.rhodes.privatechat.ui.chat.formatChatTime
import com.rhodes.privatechat.ui.chat.model.ChatUiMessage
import com.rhodes.privatechat.ui.theme.*
import com.rhodes.privatechat.shared.data.ChatDisplayEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import com.rhodes.privatechat.util.orderChatBubbles
import com.rhodes.privatechat.util.chatBottomItemIndex
import kotlin.random.Random


/**
 * 私聊和群聊共用的消息列表。
 *
 * @param messages 已解析的 ChatUiMessage 列表
 * @param listState LazyListState
 * @param onRecall 撤回回调（传入 originalMessageId, segmentIndex）
 * @param onRegenerate 重说回调（私聊专用，null 则不显示）
 * @param onContinue 继续说回调（私聊专用，null 则不显示）
 * @param onSenderClick 点击发送者头像/名称回调（群聊专用，null 则不响应点击）
 * @param progressiveDisplay 是否启用 ai_json 分段渐进展示
 */
@Composable
fun MessageList(
    displaySessionKey: String,
    messages: List<ChatUiMessage>,
    listState: LazyListState,
    onRecall: (Long, Int) -> Unit,
    onRegenerate: ((Long) -> Unit)? = null,
    onContinue: ((Long) -> Unit)? = null,
    onQuote: ((ChatUiMessage) -> Unit)? = null,
    onRetry: ((Long) -> Unit)? = null,
    onSenderClick: ((String) -> Unit)? = null,
    progressiveDisplay: Boolean = false,
    displayEvents: List<ChatDisplayEvent> = emptyList(),
    displayEventsLoaded: Boolean = false,
    legacyMessageCutoff: Long = Long.MAX_VALUE,
    onReveal: (suspend (ChatUiMessage, Long) -> Long)? = null,
    onSegmentRevealed: ((ChatUiMessage) -> Unit)? = null,
    onLoadOlder: (() -> Unit)? = null,
    isLoadingOlder: Boolean = false,
    hasMore: Boolean = false,
    scrollToLatestRequest: Long = 0L,
    browsingHistory: Boolean = false,
    onReturnToLatest: (() -> Unit)? = null,
    scrollToMessageId: Long? = null,
    onScrollTargetConsumed: () -> Unit = {},
    onDisplayState: ((rawCount: Int, displayCount: Int) -> Unit)? = null,
    onPlay: ((ChatUiMessage) -> Unit)? = null,
    speakingMessageKey: String = "",
    modifier: Modifier = Modifier,
) {
    fun eventKey(message: ChatUiMessage) = "${message.originalMessageId}:${message.segmentIndex}"
    var localEvents by remember(displaySessionKey) { mutableStateOf(emptyList<ChatDisplayEvent>()) }
    var revealFailedReplyIds by remember(displaySessionKey) { mutableStateOf(emptySet<Long>()) }
    var lastRevealedMessage by remember(displaySessionKey) { mutableStateOf<ChatUiMessage?>(null) }
    LaunchedEffect(displayEvents) {
        localEvents = (displayEvents + localEvents)
            .distinctBy { "${it.messageId}:${it.segmentIndex}" }
    }

    val revealIndex by remember(displaySessionKey) {
        androidx.compose.runtime.derivedStateOf { localEvents.associateBy { it.messageId to it.segmentIndex } }
    }
    val progressiveReplyIds by remember(displaySessionKey) {
        androidx.compose.runtime.derivedStateOf {
            localEvents.filter { it.revealOrder >= 1_000_000_000_000L }.mapTo(hashSetOf()) { it.messageId }
        }
    }
    fun isRevealed(message: ChatUiMessage): Boolean =
        message.originalMessageId in revealFailedReplyIds || (message.originalMessageId to message.segmentIndex) in revealIndex

    fun needsProgressiveDisplay(message: ChatUiMessage): Boolean =
        message.isAiSegment && (message.timestamp >= legacyMessageCutoff || message.originalMessageId in progressiveReplyIds)

    LaunchedEffect(displaySessionKey, displayEventsLoaded, messages, displayEvents) {
        if (!progressiveDisplay || onReveal == null || !displayEventsLoaded) return@LaunchedEffect
        while (true) {
            val message = messages.firstOrNull { candidate ->
                needsProgressiveDisplay(candidate) && !isRevealed(candidate)
            } ?: return@LaunchedEffect
            val priorAiSegmentIsVisible = messages.indexOf(message).takeIf { it > 0 }?.let { index ->
                val previous = messages[index - 1]
                previous.isAiSegment && previous.originalMessageId == message.originalMessageId && isRevealed(previous)
            } == true
            if (priorAiSegmentIsVisible) delay(Random.nextLong(1_000L, 1_501L))
            if (isRevealed(message)) continue
            // Make the bubble visible first. Persisting the reveal must not delay the first frame.
            val revealedAt = System.currentTimeMillis()
            localEvents = localEvents + ChatDisplayEvent(message.originalMessageId, message.segmentIndex, revealedAt)
            lastRevealedMessage = message
            try {
                val order = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    kotlinx.coroutines.withTimeout(5_000L) { onReveal(message, revealedAt) }
                }
                localEvents = localEvents.filterNot {
                    it.messageId == message.originalMessageId && it.segmentIndex == message.segmentIndex
                } + ChatDisplayEvent(message.originalMessageId, message.segmentIndex, order)
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                revealFailedReplyIds = revealFailedReplyIds + message.originalMessageId
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A display-event failure must never leave part of a persisted reply invisible.
                revealFailedReplyIds = revealFailedReplyIds + message.originalMessageId
            }
        }
    }
    val displayMessages = remember(messages, progressiveDisplay, displayEventsLoaded, legacyMessageCutoff, revealIndex, progressiveReplyIds, revealFailedReplyIds) {
        val visible = if (!progressiveDisplay || !displayEventsLoaded) messages else messages.filter { message ->
            !message.isAiSegment || (message.timestamp < legacyMessageCutoff && message.originalMessageId !in progressiveReplyIds) ||
                message.originalMessageId in revealFailedReplyIds || (message.originalMessageId to message.segmentIndex) in revealIndex
        }
        orderChatBubbles(visible, timestamp = { it.timestamp }, messageId = { it.originalMessageId },
            segmentIndex = { it.segmentIndex }, revealOrder = { revealIndex[it.originalMessageId to it.segmentIndex]?.revealOrder })
    }
    LaunchedEffect(lastRevealedMessage?.let(::eventKey)) {
        val message = lastRevealedMessage ?: return@LaunchedEffect
        // Let LazyColumn apply the newly visible bubble before starting speech.
        delay(16)
        onSegmentRevealed?.invoke(message)
    }
    val latestRoleReplyId = displayMessages.lastOrNull { !it.isMe && !it.isSystem }?.originalMessageId
    LaunchedEffect(messages.size, displayMessages.size) {
        onDisplayState?.invoke(messages.size, displayMessages.size)
    }

    var lastBottomMessageId by remember(displaySessionKey) { mutableStateOf<Long?>(null) }
    var lastDisplayMessageCount by remember(displaySessionKey) { mutableStateOf(0) }
    var initialPositioned by remember(displaySessionKey) { mutableStateOf(false) }
    var prependAnchorKey by remember(displaySessionKey) { mutableStateOf<String?>(null) }
    var prependAnchorOffset by remember(displaySessionKey) { mutableStateOf(0) }
    var awaitingPrepend by remember(displaySessionKey) { mutableStateOf(false) }
    var prependLoadingStarted by remember(displaySessionKey) { mutableStateOf(false) }
    var initialContentSettled by remember(displaySessionKey) { mutableStateOf(false) }
    var followLatest by remember(displaySessionKey) { mutableStateOf(true) }
    var hasNewMessages by remember(displaySessionKey) { mutableStateOf(false) }
    val scrollScope = rememberCoroutineScope()
    // Scroll to the trailing spacer, not the start of a potentially screen-tall bubble.
    // Wait until LazyColumn has measured this revision of the content.
    suspend fun scrollToBottom() {
        val expectedItems = chatBottomItemIndex(displayMessages.size) + 1
        snapshotFlow { listState.layoutInfo.totalItemsCount }
            .first { it >= expectedItems }
        listState.scrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
    }
    LaunchedEffect(displaySessionKey, listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) followLatest = false
        }
    }
    LaunchedEffect(displaySessionKey, listState) {
        snapshotFlow { !listState.isScrollInProgress && !listState.canScrollForward }.collect { atBottom ->
            if (atBottom && initialContentSettled) {
                followLatest = true
                hasNewMessages = false
            }
        }
    }
    LaunchedEffect(displaySessionKey, scrollToLatestRequest) {
        if (scrollToLatestRequest > 0L) {
            followLatest = true
            hasNewMessages = false
            if (displayMessages.isNotEmpty()) scrollToBottom()
        }
    }
    LaunchedEffect(displaySessionKey, scrollToMessageId, displayMessages.size, initialContentSettled) {
        if (!initialContentSettled) return@LaunchedEffect
        val target = scrollToMessageId ?: return@LaunchedEffect
        val index = displayMessages.indexOfFirst { it.originalMessageId == target }
        if (index >= 0) {
            followLatest = false
            listState.scrollToItem(index + 1)
            onScrollTargetConsumed()
        }
    }

    // Hydration can replace the initial list. Mark positioning complete only after layout
    // and a successful bottom scroll; cancellation leaves the next revision free to retry.
    LaunchedEffect(displaySessionKey, displayEventsLoaded, displayMessages.lastOrNull()?.id, displayMessages.size) {
        if (!initialPositioned && displayEventsLoaded && displayMessages.isNotEmpty()) {
            initialContentSettled = false
            scrollToBottom()
            androidx.compose.runtime.withFrameNanos { }
            initialPositioned = true
            initialContentSettled = true
        }
    }
    LaunchedEffect(displayMessages.lastOrNull()?.id, displayMessages.size) {
        val lastId = displayMessages.lastOrNull()?.id ?: return@LaunchedEffect
        val isInitial = lastBottomMessageId == null
        val isRemoval = displayMessages.size < lastDisplayMessageCount
        if (!isInitial && !isRemoval && lastId != lastBottomMessageId && !followLatest) hasNewMessages = true
        if (initialContentSettled && !isRemoval && !isInitial && !isLoadingOlder && followLatest) {
            try {
                scrollToBottom()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {}
        }
        lastBottomMessageId = lastId
        lastDisplayMessageCount = displayMessages.size
    }

    // Keep a conversation already at the bottom visible when the IME reduces the viewport.
    val currentBottomScroll by androidx.compose.runtime.rememberUpdatedState<suspend () -> Unit>({ scrollToBottom() })
    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeInsets = WindowInsets.ime
    LaunchedEffect(displaySessionKey, density) {
        // Observe in a coroutine, not composition. Coalesce the animated height changes and
        // position once the viewport settles instead of repeatedly cancelling scrolls.
        snapshotFlow { imeInsets.getBottom(density) }
            .collectLatest { bottom ->
                if (bottom > 0) {
                    delay(100)
                    if (initialContentSettled && followLatest) currentBottomScroll()
                }
            }
    }

    LaunchedEffect(listState.firstVisibleItemIndex, displayMessages.size, isLoadingOlder, hasMore) {
        if (initialContentSettled && !awaitingPrepend && onLoadOlder != null && hasMore && !isLoadingOlder && displayMessages.isNotEmpty() && listState.firstVisibleItemIndex <= 1) {
            val anchorMessage = displayMessages.getOrNull((listState.firstVisibleItemIndex - 1).coerceAtLeast(0))
            prependAnchorKey = anchorMessage?.let(::eventKey)
            prependAnchorOffset = listState.firstVisibleItemScrollOffset
            awaitingPrepend = true
            prependLoadingStarted = false
            onLoadOlder()
        }
    }

    // Prepending an older page shifts every list index. Restore the previously visible message
    // and its pixel offset so scrolling upward never makes the reader lose their place.
    LaunchedEffect(isLoadingOlder, displayMessages.size, prependAnchorKey, awaitingPrepend, prependLoadingStarted) {
        if (awaitingPrepend && isLoadingOlder) {
            prependLoadingStarted = true
        }
        if (!isLoadingOlder && awaitingPrepend && prependLoadingStarted) {
            val key = prependAnchorKey ?: return@LaunchedEffect
            val index = displayMessages.indexOfFirst { eventKey(it) == key }
            if (index >= 0) {
                try {
                    listState.scrollToItem(index + 1, prependAnchorOffset)
                } catch (_: Exception) {
                }
            }
            prependAnchorKey = null
            awaitingPrepend = false
            prependLoadingStarted = false
        }
    }

    // Animation hydration must never make the conversation invisible. A delayed or failed
    // display-event query only disables polish; persisted messages remain visible.
    Box(modifier = modifier.fillMaxWidth()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().alpha(
            if (displayMessages.isEmpty() || initialContentSettled) 1f else 0f
        )) {
            item {
                Spacer(modifier = Modifier.height(8.dp))
                if (isLoadingOlder) {
                    Text("加载历史消息...", fontSize = 12.sp, color = TextTertiary, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), textAlign = TextAlign.Center)
                }
            }
            items(displayMessages.size, key = { i -> "${displayMessages[i].originalMessageId}_${displayMessages[i].segmentIndex}" }) { i ->
                val msg = displayMessages[i]
                val prevTime = if (i > 0) displayMessages[i - 1].timestamp else 0L
                val showTime = prevTime == 0L || (msg.timestamp - prevTime) > 3 * 60 * 1000
                MessageBubble(
                    message = msg,
                    showTime = showTime,
                    onRecall = { onRecall(msg.originalMessageId, msg.segmentIndex) },
                    onQuote = onQuote,
                    onRegenerate = if (onRegenerate != null && !msg.isMe) { { onRegenerate(msg.originalMessageId) } } else null,
                    onContinue = if (onContinue != null && !msg.isMe && !msg.isSystem && msg.originalMessageId == latestRoleReplyId) { { onContinue(msg.originalMessageId) } } else null,
                    onRetry = if (onRetry != null && (msg.isSendFailed || msg.giftReplyFailed)) { { onRetry(msg.originalMessageId) } } else null,
                    retryMayInterrupt = (msg.isSendFailed || msg.giftReplyFailed) && displayMessages.drop(i + 1).any { !it.isSendFailed && !it.giftReplyFailed && !it.isSystem },
                    onSenderClick = onSenderClick,
                    onPlay = onPlay,
                    isSpeaking = speakingMessageKey == "${msg.originalMessageId}:${msg.segmentIndex}:${msg.id}",
                )
            }
            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
        if (initialContentSettled && (browsingHistory || (!followLatest && listState.canScrollForward))) {
            TextButton(
                onClick = {
                    followLatest = true
                    hasNewMessages = false
                    if (browsingHistory) onReturnToLatest?.invoke() else scrollScope.launch { scrollToBottom() }
                },
                modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp)
                    .background(ElevatedSurface, RoundedCornerShape(24.dp))
                    .border(1.dp, Primary.copy(alpha = 0.4f), RoundedCornerShape(24.dp))
            ) {
                Text(if (browsingHistory) "回到最新消息" else if (hasNewMessages) "↓ 新消息 · 回到底部" else "↓ 回到底部", color = Primary)
            }
        }
    }
}

/**
 * 单条消息气泡，根据 ChatUiMessage 的属性自动选择渲染方式。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    message: ChatUiMessage,
    showTime: Boolean,
    onRecall: () -> Unit,
    onQuote: ((ChatUiMessage) -> Unit)?,
    onRegenerate: (() -> Unit)?,
    onContinue: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    retryMayInterrupt: Boolean,
    onSenderClick: ((String) -> Unit)?,
    onPlay: ((ChatUiMessage) -> Unit)?,
    isSpeaking: Boolean,
) {
    val archivedAlpha = if (message.isArchived) 0.45f else 1f
    if (message.redPacket != null) {
        PrivateRedPacketCard(message, archivedAlpha, onRetry)
        return
    }
    if (message.isGift) {
        GiftMessageCard(message, showTime, archivedAlpha, onRetry = if (message.giftReplyFailed) onRetry else null)
        return
    }
    if (message.isSystem) {
        if (message.isNarration) {
            // 旁白 stays separate from dialogue so offline and director scenes retain their stage direction.
            val context = LocalContext.current
            var showNarrationMenu by remember { mutableStateOf(false) }
            Box(modifier = Modifier.fillMaxWidth().alpha(archivedAlpha).padding(horizontal = 12.dp, vertical = 6.dp).combinedClickable(onLongClick = { showNarrationMenu = true }, onClick = {}), contentAlignment = Alignment.Center) {
                Box(modifier = Modifier.fillMaxWidth(0.9f)
                    .clip(if (isRhodesTerminal) TerminalPanelShape else RoundedCornerShape(16.dp))
                    .background(Card.copy(alpha = 0.88f))
                    .border(1.dp, if (isRhodesTerminal) AccentBlue.copy(alpha = 0.35f) else Stroke, if (isRhodesTerminal) TerminalPanelShape else RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Column {
                        if (isRhodesTerminal) Text("SCENE LOG // 旁白", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = AccentBlue, letterSpacing = 0.5.sp)
                        Text(message.content, modifier = Modifier.padding(top = if (isRhodesTerminal) 3.dp else 0.dp), fontSize = 14.sp, color = TextPrimary, fontStyle = FontStyle.Italic, textAlign = TextAlign.Start, lineHeight = 20.sp)
                    }
                }
                ThemedDropdownMenu(expanded = showNarrationMenu, onDismissRequest = { showNarrationMenu = false }) {
                    DropdownMenuItem(text = { Row { Icon(Icons.Default.ContentCopy, null, tint = TextPrimary, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("复制", color = TextPrimary) } },
                        onClick = {
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                                ?.setPrimaryClip(ClipData.newPlainText("msg", message.content))
                            Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                            showNarrationMenu = false
                        })
                    DropdownMenuItem(text = { Row { Icon(Icons.Default.Delete, null, tint = ErrorRed, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("撤回", color = ErrorRed) } },
                        onClick = { onRecall(); showNarrationMenu = false })
                }
            }
        } else {
            // 系统消息：居中
            Text(message.content, fontSize = 12.sp, color = TextTertiary,
                modifier = Modifier.fillMaxWidth().alpha(archivedAlpha).padding(horizontal = 32.dp, vertical = 6.dp),
                textAlign = TextAlign.Center)
        }
        return
    }

    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    var continuePending by remember { mutableStateOf(false) }
    val latestContinue by androidx.compose.runtime.rememberUpdatedState(onContinue)
    LaunchedEffect(continuePending) {
        if (continuePending) {
            // Material dropdown exit takes 120 ms. Let its popup disappear before loading updates.
            delay(180)
            try { latestContinue?.invoke() } finally { continuePending = false }
        }
    }
    var showRetryConfirm by remember { mutableStateOf(false) }
    val isMe = message.isMe
    val bubbleColor = if (isMe) BubbleMine else BubbleOther
    val bubbleShape = if (isFrostedGlass || isLiquidGlass) RoundedCornerShape(24.dp) else if (isRhodesTerminal) TerminalPanelShape else if (isMe) RoundedCornerShape(16.dp, 4.dp, 16.dp, 16.dp) else RoundedCornerShape(4.dp, 16.dp, 16.dp, 16.dp)

    Column(modifier = Modifier.fillMaxWidth().alpha(archivedAlpha).padding(horizontal = 12.dp, vertical = 2.dp)) {
        if (showTime) {
            Text(formatChatTime(message.timestamp), fontSize = 12.sp, color = TextTertiary,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), textAlign = TextAlign.Center)
        }

        Box {
            Row(
                modifier = Modifier.fillMaxWidth().combinedClickable(onLongClick = { showMenu = true }, onClick = {}),
                horizontalArrangement = if (isMe) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.Top
            ) {
                if (!isMe) {
                    val avatarModifier = if (onSenderClick != null) {
                        Modifier.size(36.dp).clickable { onSenderClick(message.senderName) }
                    } else {
                        Modifier.size(36.dp)
                    }
                    OperatorAvatarImage(avatarUri = message.avatarUri, name = message.senderName, modifier = avatarModifier)
                    Spacer(modifier = Modifier.width(8.dp))
                }

                Column(horizontalAlignment = if (isMe) Alignment.End else Alignment.Start) {
                    // 群聊：显示发送者名称 + 时间
                    if (!isMe && onSenderClick != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(message.senderName, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                color = message.senderColor,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false).clickable { onSenderClick(message.senderName) })
                            // 群聊成员心情：本轮真实写出的用 TextSecondary，“沿用上一轮”的回退值用更淡的 TextTertiary。
                            if (message.emotion.isNotBlank()) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("【${message.emotion}】", fontSize = 10.sp,
                                    color = if (message.isEmotionFallback) TextTertiary else TextSecondary,
                                    maxLines = 1, softWrap = false)
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(formatChatTime(message.timestamp), fontSize = 10.sp, color = TextTertiary)
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                    }
                    if (isRhodesTerminal) {
                        val direction = if (isMe) "OUTBOUND" else "INBOUND"
                        Text("${message.senderName} // $direction", fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.35.sp, color = if (isMe) Primary else AccentBlue, modifier = Modifier.padding(bottom = 2.dp, start = 2.dp))
                    }
                    // Dialogue is kept compact but uses a hard-cut terminal panel for the Rhodes skins.
                    Box(modifier = Modifier.widthIn(max = if (onSenderClick != null) 240.dp else 260.dp)
                        .clip(bubbleShape)
                        .background(if (isMe) Brush.linearGradient(listOf(BubbleMine, BubbleMineEnd)) else Brush.linearGradient(listOf(bubbleColor, bubbleColor)))
                        .border(1.dp, if (isRhodesTerminal) (if (isMe) Primary else AccentBlue).copy(alpha = 0.42f) else if (isMe) Primary.copy(alpha = 0.20f) else Stroke, bubbleShape)
                        .padding(horizontal = if (onSenderClick != null) 12.dp else 14.dp, vertical = if (onSenderClick != null) 8.dp else 10.dp)) {
                        if (message.imageUri.isNotBlank()) {
                            Column {
                                AsyncImage(model = message.imageUri, contentDescription = "图片消息", modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
                                 if (message.content.isNotBlank()) {
                                    Spacer(Modifier.height(6.dp))
                                     Text(message.content, fontSize = if (onSenderClick != null) 15.sp else 16.sp, color = TextPrimary, fontWeight = FontWeight.Normal)
                                 }
                                if (message.imageStatus == "failed") {
                                    Spacer(Modifier.height(6.dp))
                                    Text("图片识别失败，点击重试", fontSize = 12.sp, color = ErrorRed,
                                        modifier = Modifier.clickable { if (retryMayInterrupt) showRetryConfirm = true else onRetry?.invoke() })
                                 }
                            }
                        } else {
                            Column {
                            com.rhodes.privatechat.shared.model.MessageQuote.parse(message.quoteJson)?.let { QuotePreview(it) }
                            Text(message.content.ifEmpty { if (isMe) "" else "..." },
                                fontSize = if (onSenderClick != null) 15.sp else 16.sp,
                                color = if (isMe) TextPrimary else TextPrimary,
                                fontWeight = FontWeight.Normal)
                            }
                        }
                    }
                    if (isSpeaking) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp, start = 2.dp, end = 2.dp)) {
                            Icon(Icons.Default.GraphicEq, contentDescription = "正在朗读", tint = Primary, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("朗读中", fontSize = 10.sp, color = Primary)
                        }
                    }
                    if (message.isSendFailed) {
                        Text("未送达，点击重试", fontSize = 11.sp, color = ErrorRed,
                            modifier = Modifier.padding(top = 4.dp).clickable {
                                if (retryMayInterrupt) showRetryConfirm = true else onRetry?.invoke()
                            })
                    }
                }

                if (isMe) {
                    Spacer(modifier = Modifier.width(8.dp))
                    if (message.avatarUri.isNotBlank()) {
                        AsyncImage(model = message.avatarUri, contentDescription = null,
                            modifier = Modifier.size(36.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                    } else {
                        Box(modifier = Modifier.size(36.dp).clip(CircleShape).background(Color(0xFF6B7280)),
                            contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Person, "我的头像", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }

            // 上下文菜单
            ThemedDropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                if (onQuote != null && message.imageUri.isBlank() && message.content.isNotBlank() && !message.isSendFailed && !message.isArchived) {
                    DropdownMenuItem(text = { Row { Icon(Icons.Default.FormatQuote, null, tint = TextPrimary, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("引用", color = TextPrimary) } }, onClick = { showMenu = false; onQuote(message) })
                }
                DropdownMenuItem(text = { Row { Icon(Icons.Default.ContentCopy, null, tint = TextPrimary, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("复制", color = TextPrimary) } },
                    onClick = {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                            ?.setPrimaryClip(ClipData.newPlainText("msg", message.content))
                        Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                        showMenu = false
                    })
                DropdownMenuItem(text = { Row { Icon(Icons.Default.Delete, null, tint = ErrorRed, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("撤回", color = ErrorRed) } },
                    onClick = { onRecall(); showMenu = false })
                if (onRegenerate != null) {
                    DropdownMenuItem(text = { Row { Icon(Icons.Default.Refresh, null, tint = Primary, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("重说", color = Primary) } },
                        onClick = { onRegenerate(); showMenu = false })
                }
                if (onContinue != null) {
                    DropdownMenuItem(text = { Row { Icon(Icons.Default.SkipNext, null, tint = Primary, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("继续说", color = Primary) } },
                        enabled = !continuePending,
                        onClick = { showMenu = false; continuePending = true })
                }
                if (onPlay != null && !message.isMe && !message.isNarration && message.imageUri.isBlank()) {
                    DropdownMenuItem(text = { Row { Icon(Icons.Default.VolumeUp, null, tint = Primary, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(8.dp)); Text("播放", color = Primary) } },
                        onClick = { onPlay(message); showMenu = false })
                }
            }
            if (showRetryConfirm) {
                AlertDialog(
                    onDismissRequest = { showRetryConfirm = false },
                    title = { Text("重新发送这条消息？", color = TextPrimary) },
                    text = { Text("这条消息此前未送达，对方没有看到。当前对话已继续，重新发送可能打断当前话题。", color = TextSecondary) },
                    confirmButton = {
                        TextButton(onClick = { showRetryConfirm = false; onRetry?.invoke() }) { Text("仍要发送", color = ErrorRed) }
                    },
                    dismissButton = { TextButton(onClick = { showRetryConfirm = false }) { Text("取消", color = TextSecondary) } }
                )
            }
        }
    }
}

@Composable
private fun GiftMessageCard(message: ChatUiMessage, showTime: Boolean, alpha: Float, onRetry: (() -> Unit)?) {
    val recipients = when {
        message.giftRecipients.size <= 4 -> message.giftRecipients.joinToString("、")
        else -> message.giftRecipients.take(3).joinToString("、") + " 等 ${message.giftRecipients.size} 人"
    }.ifBlank { "角色" }
    Column(
        modifier = Modifier.fillMaxWidth().alpha(alpha).padding(horizontal = 32.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (showTime) {
            Text(formatChatTime(message.timestamp), fontSize = 11.sp, color = TextTertiary, modifier = Modifier.padding(bottom = 6.dp))
        }
        Column(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(AccentOrange.copy(alpha = 0.14f))
                .border(1.dp, AccentOrange.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (message.imageUri.isNotBlank()) {
                AsyncImage(
                    model = message.imageUri,
                    contentDescription = message.giftName,
                    modifier = Modifier.size(116.dp).clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.Crop
                )
                Spacer(Modifier.height(10.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Favorite, contentDescription = null, tint = AccentOrange, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("赠予 $recipients", fontSize = 13.sp, color = TextSecondary)
            }
            Spacer(Modifier.height(4.dp))
            Text("「${message.giftName}」", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
            if (onRetry != null) {
                Text("角色回复生成失败，点击重试", fontSize = 12.sp, color = ErrorRed,
                    modifier = Modifier.padding(top = 8.dp).clickable { onRetry() })
            }
        }
    }
}


@Composable
private fun PrivateRedPacketCard(message: ChatUiMessage, alpha: Float, onRetry: (() -> Unit)?) {
    val packet = message.redPacket ?: return
    var details by remember { mutableStateOf(false) }
    val claimed = packet.status == "claimed"
    val red = if (claimed) Color(0xFF9B453A) else Color(0xFFC64A36)
    Column(Modifier.fillMaxWidth().alpha(alpha).padding(horizontal = 16.dp, vertical = 8.dp), horizontalAlignment = Alignment.End) {
        Column(Modifier.widthIn(min = 220.dp, max = 285.dp).clip(RoundedCornerShape(15.dp))
            .background(Brush.linearGradient(listOf(red, red.copy(alpha = 0.85f))))
            .border(1.dp, Color(0xFFECC48D).copy(alpha = 0.5f), RoundedCornerShape(15.dp))
            .clickable { details = true }.padding(16.dp)) {
            Text("🧧  ${packet.amount} 龙门币", fontSize = 20.sp, color = Color(0xFFFFE2AE), fontWeight = FontWeight.Bold)
            Text(packet.wish, modifier = Modifier.padding(top = 10.dp), color = Color.White, fontSize = 14.sp)
            Text(when (packet.status) { "claimed" -> "已领取 · ${packet.recipientName}"; "refunded" -> "未送达 · 已退回"; else -> "等待领取" },
                modifier = Modifier.padding(top = 15.dp), color = Color(0xFFFFE2AE), fontSize = 11.sp)
        }
        if (claimed) Text("${packet.recipientName}领取了你的红包", color = TextTertiary, fontSize = 11.sp,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp), textAlign = TextAlign.Center)
        if (message.isSendFailed && onRetry != null) Text("回复未完成 · 点击补回（不会重复扣币）", color = AccentOrange,
            modifier = Modifier.padding(top = 6.dp).clickable { onRetry() }, fontSize = 12.sp)
    }
    if (details) AlertDialog(onDismissRequest = { details = false }, containerColor = ElevatedSurface,
        title = { Text("发给${packet.recipientName}的红包", color = TextPrimary) },
        text = { Column {
            Text("${packet.amount} 龙门币", color = AccentOrange, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(packet.wish, modifier = Modifier.padding(vertical = 12.dp), color = TextPrimary)
            Text(when (packet.status) { "claimed" -> "已领取，不能撤回。回复失败可重试，无需再发红包。"; "refunded" -> "红包未送达，龙门币已退回。"; else -> "红包已发送，正在等待领取。" }, color = TextSecondary)
        } }, confirmButton = { TextButton(onClick = { details = false }) { Text("知道了", color = Primary) } })
}
