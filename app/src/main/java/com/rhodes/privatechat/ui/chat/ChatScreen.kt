package com.rhodes.privatechat.ui.chat
import com.rhodes.privatechat.shared.voice.createConfiguredAsrGateway
import com.rhodes.privatechat.ui.common.skinBackground
import com.rhodes.privatechat.shared.modelgateway.hasVisionConfiguration
import com.rhodes.privatechat.shared.modelgateway.visionConfigurationError
import com.rhodes.privatechat.util.DebugLogger

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import com.rhodes.privatechat.shared.settings.SettingsRepository
import com.rhodes.privatechat.ui.chat.component.ChatDropdownMenuItem
import com.rhodes.privatechat.ui.chat.component.ChatHeader
import com.rhodes.privatechat.ui.chat.component.ChatStatusDetails
import com.rhodes.privatechat.ui.chat.component.ChatInputBar
import com.rhodes.privatechat.ui.chat.component.MenuChip
import com.rhodes.privatechat.ui.chat.component.MessageList
import com.rhodes.privatechat.ui.chat.model.ChatUiMessage
import com.rhodes.privatechat.ui.chat.util.MessageParser
import com.rhodes.privatechat.ui.common.ThemedAlertDialog
import com.rhodes.privatechat.ui.common.softTextFieldColors
import com.rhodes.privatechat.ui.gift.GiftDialog
import com.rhodes.privatechat.ui.gift.GiftTarget
import com.rhodes.privatechat.shared.model.Operator
import com.rhodes.privatechat.ui.theme.*
import com.rhodes.privatechat.util.ChatTrace
import com.rhodes.privatechat.MainActivity
import com.rhodes.privatechat.audio.LocalAudioController
import com.rhodes.privatechat.audio.ChatSpeech
import com.rhodes.privatechat.audio.ChatTtsPlayer
import com.rhodes.privatechat.shared.voice.AsrRequest
import com.rhodes.privatechat.shared.voice.hasAsrConfiguration
import com.rhodes.privatechat.shared.voice.voiceCallSetupMessage
import com.rhodes.privatechat.shared.voice.hasTtsConfiguration
import com.rhodes.privatechat.viewmodel.MainViewModel
import com.rhodes.privatechat.data.backup.OperatorImportMode
import com.rhodes.privatechat.data.backup.OperatorPackage
import com.rhodes.privatechat.data.backup.OperatorPackageReader
import com.rhodes.privatechat.data.backup.OperatorPackageService
import com.rhodes.privatechat.data.backup.OperatorPackageWriter
import com.rhodes.privatechat.data.RelationshipExport
import org.koin.compose.koinInject
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PROP_PRICE = 100

private fun String.compactHeaderPart(maxChars: Int): String {
    val clean = trim().replace(Regex("\\s+"), " ")
    return if (clean.length <= maxChars) clean else clean.take(maxChars) + "..."
}

private fun privateTurnHeaderText(emotion: String, location: String, activity: String): String =
    listOf(
        emotion.compactHeaderPart(5),
        location.compactHeaderPart(5),
        activity.compactHeaderPart(10)
    ).filter { it.isNotBlank() && it != "未确认" }.joinToString(" | ")

@Composable
fun ChatScreen(
    viewModel: MainViewModel, onBack: () -> Unit,
    operator: Operator,
    onEditOperator: () -> Unit = {}, onEditBodyTouch: () -> Unit = {}, onViewStatus: () -> Unit = {},
    onViewHistory: () -> Unit = {}, onViewArchives: () -> Unit = {}, onVoiceCall: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val settings: SettingsRepository = koinInject()
    val rawMessages by viewModel.messages.collectAsState()
    val browsingHistory by viewModel.chatViewModel.browsingHistory.collectAsState()
    val isLoadingOlder by viewModel.isLoadingOlderMessages.collectAsState()
    val hasMoreMessages by viewModel.hasMoreMessages.collectAsState()
    val inputText by viewModel.inputText.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val currentMode by viewModel.currentMode.collectAsState()
    val sessionRestartAt by viewModel.sessionRestartAt.collectAsState()
    val scrollToMessageId by viewModel.scrollToMessageId.collectAsState()
    val currentOp by viewModel.selectedOperator.collectAsState()
    val currentSession by viewModel.currentSession.collectAsState()
    val displaySessionId = currentSession?.id.orEmpty()
    var showBodyTouch by remember(operator.id, displaySessionId, sessionRestartAt, browsingHistory) { mutableStateOf(false) }
    val bodyTouchRevision by com.rhodes.privatechat.ui.bodytouch.BodyTouchStore.revision.collectAsState()
    val bodyTouchConfig = remember(operator.id, bodyTouchRevision) { com.rhodes.privatechat.ui.bodytouch.BodyTouchStore(settings).read(operator.id) }
    val heartbeatReading = remember(rawMessages, displaySessionId, sessionRestartAt, currentSession?.operatorId, operator.id) {
        if (currentSession?.operatorId == operator.id) com.rhodes.privatechat.shared.model.HeartbeatRules.latest(rawMessages, displaySessionId, sessionRestartAt) else null
    }
    var pendingQuote by remember(displaySessionId, sessionRestartAt, browsingHistory) { mutableStateOf<com.rhodes.privatechat.shared.model.MessageQuote?>(null) }
    var quoteSource by remember(displaySessionId, sessionRestartAt, browsingHistory) { mutableStateOf<Pair<Long,Int>?>(null) }
    var quoteSaving by remember(displaySessionId) { mutableStateOf(false) }

    val messageListOpenedAt = remember(displaySessionId) { System.currentTimeMillis() }
    var displayEvents by remember(displaySessionId) { mutableStateOf(emptyList<com.rhodes.privatechat.shared.data.ChatDisplayEvent>()) }
    var displayEventsLoaded by remember(displaySessionId) { mutableStateOf(false) }
    val privateTurnState by remember(displaySessionId) {
        viewModel.observePrivateTurnStateForHeader(displaySessionId)
    }.collectAsState()
    val displayOp = currentOp ?: operator
    val canSend = currentSession?.operatorId == operator.id
    val listState = rememberLazyListState()
    val op = operator
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedCardForImport by remember { mutableStateOf<OperatorPackage?>(null) }
    var showImportModePicker by remember { mutableStateOf(false) }
    var pendingCardExport by remember { mutableStateOf(false) }
    var importCandidates by remember { mutableStateOf(emptyList<Operator>()) }
    var relationshipMappings by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var mappingRelationship by remember { mutableStateOf<RelationshipExport?>(null) }
    val exportOperatorCard = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null || !pendingCardExport) return@rememberLauncherForActivityResult
        pendingCardExport = false
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val (payload, avatar) = OperatorPackageService(viewModel.repository, settings).exportCard(context, op.id)
                    context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                        OperatorPackageWriter(context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown").write(output, payload, avatar)
                    } ?: error("无法写入所选位置")
                    avatar != null
                }
            }.onSuccess { includedAvatar -> Toast.makeText(context, if (includedAvatar) "角色设定已导出，头像已包含" else "角色设定已导出，头像未包含", Toast.LENGTH_LONG).show() }
                .onFailure { Toast.makeText(context, it.message ?: "导出角色设定失败", Toast.LENGTH_LONG).show() }
        }
    }
    val importOperatorCard = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { OperatorPackageReader().readCompatible(it) }
                        ?: error("无法读取所选文件")
                }
            }
                .onSuccess {
                    selectedCardForImport = it
                    relationshipMappings = emptyMap()
                    importCandidates = withContext(Dispatchers.IO) { viewModel.repository.getAllOperatorsSync().filter { operator -> operator.id != op.id } }
                    showImportModePicker = true
                }
                .onFailure { Toast.makeText(context, it.message ?: "角色设定包无效", Toast.LENGTH_LONG).show() }
        }
    }
    val userProfile by viewModel.userProfile.collectAsState()
    val visionReady = settings.hasVisionConfiguration()

    LaunchedEffect(displaySessionId) {
        val sessionId = displaySessionId.ifBlank { return@LaunchedEffect }
        displayEvents = withTimeoutOrNull(1_500L) { viewModel.getDisplayEvents(sessionId) }.orEmpty()
        displayEventsLoaded = true
    }

    LaunchedEffect(rawMessages, currentSession?.id) {
        currentSession?.id?.let { sessionId ->
            displayEvents = withTimeoutOrNull(1_500L) { viewModel.getDisplayEvents(sessionId) }.orEmpty()
        }
    }

    // 使用 MessageParser 将原始消息转换为统一 UI 模型
    val parseCache = remember(displaySessionId, op.name, op.avatarUri, userProfile.avatarUri, sessionRestartAt, Primary, TextTertiary) {
        com.rhodes.privatechat.util.IncrementalMessageCache<Long, com.rhodes.privatechat.shared.model.ChatMessage, List<com.rhodes.privatechat.ui.chat.model.ChatUiMessage>>()
    }
    val parsedState = remember(displaySessionId, parseCache) { mutableStateOf(emptyList<com.rhodes.privatechat.ui.chat.model.ChatUiMessage>()) }
    val messages by parsedState
    LaunchedEffect(rawMessages, parseCache) {
        parsedState.value = withContext(Dispatchers.Default) {
            try {
                val parsed = parseCache.map(rawMessages, { it.id }) { source ->
                    MessageParser.parse(
                        messages = listOf(source),
                        isGroup = false,
                        aiName = op.name,
                        aiAvatarUri = op.avatarUri,
                        userAvatarUri = userProfile.avatarUri,
                        restartAt = sessionRestartAt
                    )
                }.flatten()
                val safeParsed = if (parsed.isEmpty() && rawMessages.isNotEmpty()) {
                    rawMessages.map { raw ->
                        com.rhodes.privatechat.ui.chat.model.ChatUiMessage(
                            id = raw.id,
                            senderName = if (raw.isMe) "我" else op.name,
                            senderColor = Primary,
                            content = raw.content.take(1000),
                            timestamp = raw.timestamp,
                            isMe = raw.isMe,
                            avatarUri = if (raw.isMe) userProfile.avatarUri else op.avatarUri,
                            mode = raw.mode,
                            originalMessageId = raw.id, quoteJson = raw.quoteJson
                        )
                    }
                } else parsed
                ChatTrace.d("ChatScreen", "parsed op=${op.id} raw=${rawMessages.size} parsed=${safeParsed.size}")
                safeParsed
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ChatTrace.e("ChatScreen", "parse.ERROR op=${op.id} raw=${rawMessages.size} err=${e.message}", e)
                rawMessages.map { raw ->
                    com.rhodes.privatechat.ui.chat.model.ChatUiMessage(
                        id = raw.id,
                        senderName = if (raw.isMe) "我" else op.name,
                        senderColor = Primary,
                        content = raw.content.take(1000),
                        timestamp = raw.timestamp,
                        isMe = raw.isMe,
                        avatarUri = if (raw.isMe) userProfile.avatarUri else op.avatarUri,
                        mode = raw.mode,
                        originalMessageId = raw.id, quoteJson = raw.quoteJson
                    )
                }
            }
        }
    }

    LaunchedEffect(messages, pendingQuote, quoteSource) {
        val source = quoteSource
        if (pendingQuote != null && source != null && messages.none { it.originalMessageId == source.first && it.segmentIndex == source.second }) {
            pendingQuote=null; quoteSource=null
            Toast.makeText(context,"原台词已不可用，已取消未发送的引用",Toast.LENGTH_SHORT).show()
        }
    }

    androidx.compose.runtime.LaunchedEffect(rawMessages.size, messages.size, isLoading) {
        ChatTrace.d("ChatScreen", "op=${op.id} raw=${rawMessages.size} parsed=${messages.size} loading=$isLoading")
    }

    var bgUri by remember(op.id) { mutableStateOf<String?>(settings.getString("bg_${op.id}", "")) }
    var cropTarget by remember { mutableStateOf<Uri?>(null) }
    val bgPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            try {
                cropTarget = com.rhodes.privatechat.util.copyToCache(context, uri)
                if (cropTarget == null) android.widget.Toast.makeText(context, "无法读取此图片，请尝试选择JPG/PNG图片", android.widget.Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                com.rhodes.privatechat.util.DebugLogger.log("ChatScreen/ERROR", "选图失败: ${e.message}")
                android.widget.Toast.makeText(context, "无法加载此图片，请尝试其他图片", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
    var showBgReset by rememberSaveable { mutableStateOf(false) }
    var showRestartChoices by rememberSaveable { mutableStateOf(false) }
    var showEraseConfirm by rememberSaveable { mutableStateOf(false) }
    val showModePicker = remember { mutableStateOf(false) }
    var showPropShop by rememberSaveable { mutableStateOf(false) }
    var showRedPacketDialog by rememberSaveable { mutableStateOf(false) }
    var showGiftDialog by rememberSaveable { mutableStateOf(false) }
    var pendingImageUri by rememberSaveable { mutableStateOf("") }
    var imageSending by rememberSaveable { mutableStateOf(false) }
    var scrollToLatestRequest by remember(displaySessionId) { mutableStateOf(0L) }
    var recordingVoice by remember(op.id) { mutableStateOf(false) }
    var recognizingVoice by remember(op.id) { mutableStateOf(false) }
    var recognitionJob by remember(op.id) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val audioController = remember { LocalAudioController(context) }
    fun stopAndRecognizeVoice() {
        if (recognizingVoice) return
        recognizingVoice = true
        recordingVoice = false
        recognitionJob = scope.launch {
            var recorded: com.rhodes.privatechat.audio.RecordedAudio? = null
            try {
                // Assign within NonCancellable so disposal cannot lose the generated WAV path.
                withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { recorded = audioController.stopRecording() }
                kotlinx.coroutines.yield()
                val clip = recorded
                if (clip == null) {
                    Toast.makeText(context, "没有录到声音，请检查麦克风后重试", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val pcm = withContext(Dispatchers.IO) { audioController.readPcmFromWav(clip.path) }
                val asr = settings.createConfiguredAsrGateway()
                val text = asr.transcribe(AsrRequest(pcm)).text.trim()
                if (text.isBlank()) {
                    Toast.makeText(context, "没有识别到文字", Toast.LENGTH_SHORT).show()
                } else {
                    if (viewModel.selectedOperator.value?.id == op.id) {
                        val current = viewModel.inputText.value
                        viewModel.updateInputText(if (current.isBlank()) text else "$current\n$text")
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                Toast.makeText(context, "语音识别失败：${e.message?.take(240) ?: "未知错误"}", Toast.LENGTH_LONG).show()
            } finally {
                recorded?.let { audioController.deleteAudio(it.path) }
                recognizingVoice = false
            }
        }
    }

    LaunchedEffect(pendingImageUri, recordingVoice) { if(pendingImageUri.isNotBlank() || recordingVoice) pendingQuote=null }
    LaunchedEffect(recordingVoice) {
        while (recordingVoice) {
            if (audioController.hasReachedRecordingLimit() || audioController.hasRecordingStopped()) { stopAndRecognizeVoice(); break }
            kotlinx.coroutines.delay(200)
        }
    }

    var voiceEnabled by rememberSaveable(op.id) { mutableStateOf(settings.getBoolean("chat_tts_${op.id}", false)) }
    val enteredAt = remember(op.id) { System.currentTimeMillis() }
    var seenSpeechKeys by remember(op.id) { mutableStateOf(emptySet<String>()) }
    val chatTtsPlayer = remember(op.id) {
        ChatTtsPlayer(context, settings, scope) { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    val speakingMessageKey by chatTtsPlayer.speakingMessageKey.collectAsState()

    DisposableEffect(op.id) {
        onDispose {
            // The role reply may finish after navigation; clear the viewed session so it becomes unread.
            if (viewModel.currentSession.value?.operatorId == op.id) viewModel.clearSelection()
        }
    }

    DisposableEffect(audioController, chatTtsPlayer) {
        onDispose { recognitionJob?.cancel(); audioController.release(); chatTtsPlayer.release() }
    }

    LaunchedEffect(messages, voiceEnabled, displayOp.voiceName, displayOp.voiceSpeed) {
        val unseen = messages.filter { message ->
            val key = "${message.originalMessageId}:${message.segmentIndex}:${message.id}"
            key !in seenSpeechKeys
        }
        if (unseen.isNotEmpty()) {
            seenSpeechKeys = seenSpeechKeys + unseen.map { "${it.originalMessageId}:${it.segmentIndex}:${it.id}" }
            if (voiceEnabled && displayOp.voiceName.isNotBlank()) {
                val speeches = unseen
                    .filter { !it.isMe && !it.isSystem && !it.isNarration && it.timestamp >= enteredAt }
                        .map { message -> ChatSpeech(message.content, displayOp.voiceName, displayOp.voiceSpeed.toDoubleOrNull() ?: 1.0, settings.getOperatorVoiceVolume(displayOp.id), "${message.originalMessageId}:${message.segmentIndex}:${message.id}") }
                if (speeches.isNotEmpty()) chatTtsPlayer.enqueue(speeches)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Box(modifier = Modifier.fillMaxSize().skinBackground().systemBarsPadding()) {
        bgUri?.let { AsyncImage(model = it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }

        Column(modifier = modifier.fillMaxSize()) {
            ChatHeader(
                showHeartbeat = !browsingHistory,
                heartbeatReading = heartbeatReading,
                heartbeatAnimated = true,
                title = displayOp.name.compactHeaderPart(12),
                avatarUri = displayOp.avatarUri,
                mode = currentMode,
                isLoading = isLoading,
                 subtitleText = privateTurnState?.let {
                     privateTurnHeaderText(it.emotion, it.location, it.activity)
                 }.orEmpty(),
                 statusDetails = privateTurnState?.let {
                     ChatStatusDetails(
                         emotion = it.emotion,
                         location = it.location,
                         activity = it.activity,
                     )
                 },
                onBack = onBack,
                onModeClick = { showModePicker.value = true },
                voiceEnabled = voiceEnabled,
                onVoiceToggle = {
                    if (!voiceEnabled && displayOp.voiceName.isBlank()) {
                        Toast.makeText(context, "请在编辑页面配置音色。", Toast.LENGTH_LONG).show()
                    } else if (!voiceEnabled && !settings.hasTtsConfiguration()) {
                        Toast.makeText(context, "请先在模型设置中填写文字转语音模型和密钥。", Toast.LENGTH_LONG).show()
                    } else {
                        voiceEnabled = !voiceEnabled
                        settings.putBoolean("chat_tts_${op.id}", voiceEnabled)
                        if (!voiceEnabled) chatTtsPlayer.stop()
                    }
                },
                menuContent = {
                    ChatDropdownMenuItem(
                        text = { Text("编辑体感页面") },
                        leadingIcon = { Icon(Icons.Default.Edit, null, tint = TextPrimary) },
                        onClick = onEditBodyTouch
                    )
                    ChatDropdownMenuItem(
                        text = { Text(if (showBodyTouch) "关闭体感页面" else "展示体感页面") },
                        leadingIcon = { Icon(Icons.Default.Image, null, tint = TextPrimary) },
                        enabled = !browsingHistory,
                        onClick = { showBodyTouch = !showBodyTouch }
                    )
                    HorizontalDivider(color = Stroke)
                    ChatDropdownMenuItem(
                        text = { Text("聊天记录") },
                        leadingIcon = { Icon(Icons.Default.DateRange, null, tint = TextPrimary) },
                        onClick = { onViewHistory() }
                    )
                    ChatDropdownMenuItem(
                        text = { Text("剧情存档") },
                        leadingIcon = { Icon(Icons.Default.Restore, null, tint = TextPrimary) },
                        onClick = onViewArchives
                    )
                    HorizontalDivider(color = Stroke)
                    ChatDropdownMenuItem(
                        text = { Text("编辑干员") },
                        leadingIcon = { Icon(Icons.Default.Edit, null, tint = TextPrimary) },
                        onClick = { onEditOperator() }
                    )
                    ChatDropdownMenuItem(
                        text = { Text("导出当前角色设定") },
                        leadingIcon = { Icon(Icons.Default.FileDownload, null, tint = TextPrimary) },
                        onClick = { pendingCardExport = true; exportOperatorCard.launch("${op.name}_角色包_${System.currentTimeMillis()}.roperator") }
                    )
                    ChatDropdownMenuItem(
                        text = { Text("导入角色设定") },
                        leadingIcon = { Icon(Icons.Default.FileUpload, null, tint = TextPrimary) },
                        onClick = { importOperatorCard.launch(arrayOf("application/zip", "application/json", "application/octet-stream", "*/*")) }
                    )
                    ChatDropdownMenuItem(
                        text = { Text("更换背景图") },
                        leadingIcon = { Icon(Icons.Default.Image, null, tint = TextPrimary) },
                        onClick = { bgPicker.launch("image/*") }
                    )
                    if (bgUri != null) {
                        ChatDropdownMenuItem(
                            text = { Text("恢复默认背景") },
                            leadingIcon = { Icon(Icons.Default.Restore, null, tint = TextTertiary) },
                            onClick = { showBgReset = true }
                        )
                    }
                    HorizontalDivider(color = Stroke)
                    ChatDropdownMenuItem(
                        text = { Text("重新开始会话") },
                        leadingIcon = { Icon(Icons.Default.Refresh, null, tint = ErrorRed) },
                        onClick = { showRestartChoices = true }
                    )
                }
            )

            Column(modifier = Modifier.weight(1f).imePadding().clipToBounds()) {
            if (showBodyTouch && !browsingHistory) {
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    com.rhodes.privatechat.ui.bodytouch.BodyTouchPanel(bodyTouchConfig, Modifier.fillMaxSize(),
                        onClose = { showBodyTouch = false },
                        onEvent = { event -> viewModel.chatViewModel.sendBodyTouchEvent(event, displaySessionId, sessionRestartAt) })
                }
            }
            Box(Modifier.weight(1f)) {
            MessageList(
                    displaySessionKey = displaySessionId,
                    messages = messages,
                    listState = listState,
                    progressiveDisplay = true,
                    displayEvents = displayEvents,
                    displayEventsLoaded = displayEventsLoaded,
                    legacyMessageCutoff = messageListOpenedAt,
                    onReveal = { message, revealedAt ->
                        val order = viewModel.addDisplayEventIfAbsent(displaySessionId, message.originalMessageId, message.segmentIndex, revealedAt)
                        displayEvents = viewModel.getDisplayEvents(displaySessionId)
                        order
                    },
                    onRecall = { msgId, segIdx -> viewModel.recallMessageSegment(msgId, segIdx) },
                    onRegenerate = { viewModel.regenerateAiMessage(it) },
                    onContinue = { viewModel.continueAiMessage(it) },
                    onQuote = { selected ->
                        quoteSource=selected.originalMessageId to selected.segmentIndex
                        pendingQuote = com.rhodes.privatechat.shared.model.MessageQuote(senderName=if(selected.isMe) userProfile.nickname.ifBlank { "我" } else selected.senderName, isUser=selected.isMe, text=selected.content).normalized()
                        if(selected.content.length > 2000) Toast.makeText(context,"引用已截取前2000字符",Toast.LENGTH_SHORT).show()
                    },
                    onRetry = { viewModel.retryFailedMessage(it) },
                    onPlay = { message ->
                        if (displayOp.voiceName.isBlank()) {
                            Toast.makeText(context, "请在编辑页面配置音色。", Toast.LENGTH_LONG).show()
                        } else if (!settings.hasTtsConfiguration()) {
                            Toast.makeText(context, "请先在模型设置中填写文字转语音模型和密钥。", Toast.LENGTH_LONG).show()
                        } else {
                            chatTtsPlayer.play(listOf(ChatSpeech(message.content, displayOp.voiceName, displayOp.voiceSpeed.toDoubleOrNull() ?: 1.0, settings.getOperatorVoiceVolume(displayOp.id), "${message.originalMessageId}:${message.segmentIndex}:${message.id}")))
                        }
                    },
                    speakingMessageKey = speakingMessageKey,
                    onLoadOlder = { viewModel.loadOlderMessages() },
                    isLoadingOlder = isLoadingOlder,
                    hasMore = hasMoreMessages,
                    scrollToLatestRequest = scrollToLatestRequest,
                    browsingHistory = browsingHistory,
                    onReturnToLatest = {
                        viewModel.chatViewModel.returnToLatestMessages()
                        scrollToLatestRequest += 1L
                    },
                    scrollToMessageId = scrollToMessageId,
                    onScrollTargetConsumed = { viewModel.consumeChatScrollTarget() },
                    onDisplayState = { parsedCount, displayCount ->
                        val detail = "sessionId=$displaySessionId, rawCount=${rawMessages.size}, parsedCount=$parsedCount, displayCount=$displayCount"
                        if (rawMessages.isNotEmpty() && parsedCount == 0) DebugLogger.diagnostic("PrivateChat/UiRenderFallback", detail)
                        else DebugLogger.log("PrivateChat/UiRenderState", detail)
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

                val hypnosisRounds by viewModel.hypnosisRounds.collectAsState()
                if (pendingImageUri.isNotBlank()) {
                    Row(modifier = Modifier.fillMaxWidth().background(ElevatedSurface.copy(alpha = 0.96f)).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(model = pendingImageUri, contentDescription = "待发送图片", modifier = Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
                        Spacer(Modifier.width(10.dp))
                        Text("图片待发送", fontSize = 13.sp, color = TextSecondary, modifier = Modifier.weight(1f))
                        TextButton(onClick = { pendingImageUri = "" }) { Text("移除", color = ErrorRed) }
                    }
                }
                ChatInputBar(
                    quote = pendingQuote,
                    onCancelQuote = { pendingQuote=null },
                    text = inputText,
                    onTextChange = { viewModel.updateInputText(it) },
                    onSend = {
                        DebugLogger.diagnostic("PrivateChat/SendRequested", "operatorId=${operator.id}, sessionId=${currentSession?.id ?: "none"}, canSend=$canSend, textLength=${inputText.length}")
                        if (pendingImageUri.isNotBlank()) {
                            val imageUri = pendingImageUri
                            imageSending = true
                            if (browsingHistory) viewModel.chatViewModel.returnToLatestMessages()
                            scrollToLatestRequest += 1L
                            viewModel.chatViewModel.sendImageMessage(imageUri, MainActivity.imageForModel(imageUri), inputText, onResult = { success ->
                                imageSending = false
                                if (success && pendingImageUri == imageUri) pendingImageUri = ""
                            })
                        } else {
                            // One user row and one AI container row are added for a normal turn.
                            if (browsingHistory) viewModel.chatViewModel.returnToLatestMessages()
                            scrollToLatestRequest += 1L
                            val submittedQuote = pendingQuote
                            quoteSaving = true
                            val saveReceipt = com.rhodes.privatechat.util.MessagePersistenceReceipt { saved ->
                                if(saved && pendingQuote === submittedQuote) pendingQuote=null
                                quoteSaving=false
                            }
                            viewModel.chatViewModel.sendMessage(quoteJson=submittedQuote?.encoded(),
                                onMessageSaved={saveReceipt.complete(true)},
                                onResponseComplete={saveReceipt.complete(false)})
                        }
                    },
                    // Sending again intentionally cancels the unfinished request; do not trap users in image analysis.
                    enabled = !imageSending && !quoteSaving && canSend,
                    forceSendEnabled = pendingImageUri.isNotBlank(),
                    currentMode = currentMode,
                    onModeChange = { viewModel.setMode(it) },
                    placeholder = if (hypnosisRounds > 0) "催眠中 · 剩余${hypnosisRounds}轮" else "消息...",
                    indicatorBanner = if (hypnosisRounds > 0) {
                        { Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
                            Text("🧠 催眠剩余${hypnosisRounds}轮", fontSize = 11.sp, color = Color(0xFFE65100).copy(alpha = 0.8f))
                        } }
                    } else null,
                    onGenerateSuggestions = { callback -> viewModel.generateInspirations(callback) },
                    showModePicker = showModePicker,
                    menuItems = {
                        MenuChip("🔄 模式", Primary) { showModePicker.value = true }
                         MenuChip("🎒 道具", AccentOrange) { showPropShop = true }
                         MenuChip("🎁 送礼", AccentOrange) { showGiftDialog = true }
                         MenuChip("🧧 红包", AccentOrange) {
                             if (isLoading) Toast.makeText(context, "请等待当前回复完成后再发红包", Toast.LENGTH_SHORT).show()
                             else showRedPacketDialog = true
                         }
                        MenuChip("🖼 相册", Primary) {
                            if (visionReady) MainActivity.pickImage { pendingImageUri = it }
                            else Toast.makeText(context, settings.visionConfigurationError().orEmpty(), Toast.LENGTH_LONG).show()
                        }
                        MenuChip("📷 拍照", Primary) {
                            if (visionReady) MainActivity.takePhoto { pendingImageUri = it }
                            else Toast.makeText(context, settings.visionConfigurationError().orEmpty(), Toast.LENGTH_LONG).show()
                        }
                        MenuChip(if (recognizingVoice) "识别中…" else if (recordingVoice) "⏹ 录音" else "🎤 输入", if (recordingVoice) ErrorRed else Primary) {
                            if (recognizingVoice) {
                                // One recording/recognition at a time.
                            } else if (!recordingVoice && !settings.hasAsrConfiguration()) {
                                Toast.makeText(context, "请先在模型设置中填写语音识别模型和密钥。", Toast.LENGTH_LONG).show()
                            } else if (!recordingVoice) {
                                MainActivity.requestMicrophonePermission { granted ->
                                    if (!granted) Toast.makeText(context, "需要允许麦克风权限才能使用语音输入。", Toast.LENGTH_LONG).show()
                                    else {
                                        recordingVoice = audioController.startRecording()
                                        if (!recordingVoice) Toast.makeText(context, "无法开始录音，请检查麦克风权限", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            } else {
                                stopAndRecognizeVoice()
                            }
                        }
                        MenuChip("📞 通话", AccentOrange) {
                            settings.voiceCallSetupMessage(op.voiceName)?.let {
                                Toast.makeText(context, it, Toast.LENGTH_LONG).show()
                            } ?: onVoiceCall()
                        }
                        MenuChip("📒 档案", Primary) { onViewStatus() }
                    }
                )
            }
        }
    }
    if (showImportModePicker) {
        val card = selectedCardForImport
        AlertDialog(
            onDismissRequest = { showImportModePicker = false; selectedCardForImport = null },
            title = { Text("导入角色设定") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("将“${card?.payload?.operator?.name.orEmpty()}”的设定导入到当前角色“${op.name}”。")
                    Text("会导入角色包中的 1/2/3 号私聊和群聊人设槽及当前选中槽。不会影响当前私聊、记忆、日记、动态、群聊或聊天背景。", fontSize = 12.sp, color = TextSecondary)
                    val unmatched = card?.payload?.relationships.orEmpty().filter { relation ->
                        importCandidates.none { it.id == relation.relatedOperatorId } && relation.relatedOperatorId !in relationshipMappings
                    }
                    if (unmatched.isEmpty()) Text("角色关系可直接匹配，或已完成映射。", fontSize = 12.sp, color = TextSecondary)
                    else {
                        Text("以下关系在本机未找到同一角色 ID。可手动映射，未映射的关系会跳过。", fontSize = 12.sp, color = TextSecondary)
                        unmatched.forEach { relation ->
                            TextButton(onClick = { mappingRelationship = relation }, modifier = Modifier.fillMaxWidth()) {
                                Text("为「${relation.relatedOperatorName}」选择本机角色")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val source = card ?: return@TextButton
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { OperatorPackageService(viewModel.repository, settings).importCard(context, source, OperatorImportMode.PERSONA_AND_APPEARANCE, op.id, relationshipMappings) } }
                            .onSuccess { result -> viewModel.selectOperator(viewModel.repository.getOperator(op.id) ?: op); Toast.makeText(context, "已导入人设、外观和提示词槽；关系未导入", Toast.LENGTH_LONG).show() }
                            .onFailure { Toast.makeText(context, it.message ?: "导入失败", Toast.LENGTH_LONG).show() }
                        showImportModePicker = false; selectedCardForImport = null
                    }
                }) { Text("仅人设与外观") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val source = card ?: return@TextButton
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { OperatorPackageService(viewModel.repository, settings).importCard(context, source, OperatorImportMode.FULL_REPLACE, op.id, relationshipMappings) } }
                                .onSuccess { result -> viewModel.selectOperator(viewModel.repository.getOperator(op.id) ?: op); Toast.makeText(context, "已覆盖角色资料；关系 ${result.importedRelationships} 条，跳过 ${result.skippedRelationships} 条", Toast.LENGTH_LONG).show() }
                                .onFailure { Toast.makeText(context, it.message ?: "导入失败", Toast.LENGTH_LONG).show() }
                            showImportModePicker = false; selectedCardForImport = null
                        }
                    }) { Text("覆盖全部资料") }
                    TextButton(onClick = { showImportModePicker = false; selectedCardForImport = null }) { Text("取消") }
                }
            },
        )
    }
    mappingRelationship?.let { relationship ->
        AlertDialog(
            onDismissRequest = { mappingRelationship = null },
            title = { Text("映射「${relationship.relatedOperatorName}」") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    item { TextButton(onClick = { relationshipMappings = relationshipMappings - relationship.relatedOperatorId; mappingRelationship = null }, modifier = Modifier.fillMaxWidth()) { Text("不导入这条关系") } }
                    items(importCandidates, key = { it.id }) { candidate ->
                        TextButton(onClick = {
                            relationshipMappings = relationshipMappings + (relationship.relatedOperatorId to candidate.id)
                            mappingRelationship = null
                        }, modifier = Modifier.fillMaxWidth()) {
                            Column { Text(candidate.name); candidate.title.takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 11.sp, color = TextSecondary) } }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { mappingRelationship = null }) { Text("取消") } },
        )
    }
    }

    if (showBgReset) {
        ThemedAlertDialog("恢复默认背景", "将移除当前背景图", { showBgReset = false }, "确认", { bgUri = null; settings.remove("bg_${op.id}"); showBgReset = false })
    }
    if (showRestartChoices) {
        AlertDialog(
            onDismissRequest = { showRestartChoices = false },
            title = { Text("重新开始会话", color = TextPrimary) },
            text = { Text("选择如何开始新的会话。", color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = { showRestartChoices = false; showEraseConfirm = true }) {
                    Text("彻底清空", color = ErrorRed)
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { viewModel.restartSession(); showRestartChoices = false }) { Text("仅重新开始", color = Primary) }
                    TextButton(onClick = { showRestartChoices = false }) { Text("取消", color = TextSecondary) }
                }
            }
        )
    }
    if (showEraseConfirm) ThemedAlertDialog(
        "彻底清空并重新开始",
        "这会删除与${op.name}的全部私聊关系记录、摘要、长期印象和私密记忆（包括手动添加的私密记忆），无法恢复。公开动态、公开评论和群聊记录不会受影响。",
        { showEraseConfirm = false },
        "确认清空",
        { viewModel.erasePrivateSessionAndRestart(); showEraseConfirm = false },
        danger = true
    )
    if (showPropShop) {
        PropShopDialog(viewModel = viewModel, context = context, scope = scope, onDismiss = { showPropShop = false })
    }
    if (showRedPacketDialog) {
        PrivateRedPacketDialog(op.name, settings, onDismiss = { showRedPacketDialog = false }) { amount, wish ->
            viewModel.chatViewModel.sendPrivateRedPacket(amount, wish) {
                showRedPacketDialog = false
                if (browsingHistory) viewModel.chatViewModel.returnToLatestMessages()
            }
        }
    }
    if (showGiftDialog) {
        GiftDialog(viewModel = viewModel, targets = listOf(GiftTarget(op.id, op.name)), onDismiss = { showGiftDialog = false }) { imageUri, giftName, _ ->
            viewModel.sendPrivateGift(op.id, imageUri, giftName)
        }
    }
    cropTarget?.let { uri ->
        com.rhodes.privatechat.ui.common.ImageCropperDialog(
            imageUri = uri, aspectX = 9f, aspectY = 16f,
            onConfirm = { cropped -> scope.launch { val s = com.rhodes.privatechat.util.copyToInternalStorageAsync(context, cropped); bgUri = s; settings.putString("bg_${op.id}", s); cropTarget = null } },
            onCancel = { cropTarget = null }
        )
    }
}

@Composable
private fun PropShopDialog(
    viewModel: MainViewModel, context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope, onDismiss: () -> Unit
) {
    var hypnotizeInput by remember { mutableStateOf("") }
    var showHypnotizeInput by remember { mutableStateOf(false) }
    val thoughtSession by viewModel.currentSession.collectAsState()
    val thoughtRows by viewModel.messages.collectAsState()
    val thoughtRestart by viewModel.sessionRestartAt.collectAsState()
    val thoughtOperator by viewModel.selectedOperator.collectAsState()
    var innerThoughts by remember(thoughtSession?.id) { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    val settings: SettingsRepository = koinInject()
    val balance by settings.lmbFlow.collectAsState(initial = settings.lmb)
    val hypnosisRounds by viewModel.hypnosisRounds.collectAsState()
    val hypnosisCommand by viewModel.hypnosisCommand.collectAsState()
    LaunchedEffect(thoughtSession?.id, thoughtRows, thoughtRestart, thoughtOperator?.privatePrompt, thoughtOperator?.description) {
        val session = thoughtSession ?: return@LaunchedEffect
        val latest = thoughtRows.lastOrNull { it.type !in setOf("system", "send_failed", "gift_reply_failed") }
        innerThoughts = viewModel.chatViewModel.privateInnerThought(session)?.takeIf { it.anchorId == latest?.id }?.text
    }

    AlertDialog(onDismissRequest = onDismiss, containerColor = ElevatedSurface, shape = RoundedCornerShape(24.dp), title = { Row { Icon(Icons.Default.ShoppingCart, null, tint = AccentOrange, modifier = Modifier.size(20.dp)); Spacer(modifier = Modifier.width(6.dp)); Text("道具商店", color = TextPrimary) } },
        text = {
            Column {
                Text("余额：${balance} 龙门币", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = AccentOrange)
                Spacer(modifier = Modifier.height(12.dp))
                // 催眠怀表
                Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Card).padding(12.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("催眠怀表", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                            Text(if (hypnosisRounds > 0) "催眠中 · 剩余${hypnosisRounds}轮" else "对干员施加催眠指令，持续10轮", fontSize = 12.sp, color = TextSecondary)
                        }
                        if (hypnosisRounds == 0) Text("${PROP_PRICE}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AccentOrange)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (hypnosisRounds > 0) {
                        if (hypnosisCommand.isNotBlank()) {
                            Text("当前指令：${hypnosisCommand.take(80)}", fontSize = 12.sp, color = TextSecondary, maxLines = 2)
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                        Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(ErrorRed.copy(alpha = 0.12f)).clickable {
                            viewModel.cancelHypnosis()
                            Toast.makeText(context, "催眠效果已中断", Toast.LENGTH_SHORT).show()
                        }.padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center) {
                            Text("中断催眠", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ErrorRed)
                        }
                    } else if (showHypnotizeInput) {
                        OutlinedTextField(value = hypnotizeInput, onValueChange = { hypnotizeInput = it },
                            modifier = Modifier.fillMaxWidth(), singleLine = true,
                            placeholder = { Text("输入催眠指令...", color = TextTertiary) }, shape = RoundedCornerShape(8.dp),
                            colors = softTextFieldColors())
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = { showHypnotizeInput = false }) { Text("取消") }
                            TextButton(onClick = {
                                val command = hypnotizeInput.trim()
                                if (command.isBlank()) { Toast.makeText(context, "请输入催眠指令", Toast.LENGTH_SHORT).show(); return@TextButton }
                                val err = viewModel.buyProp("催眠怀表", context)
                                if (err != null) { Toast.makeText(context, err, Toast.LENGTH_SHORT).show(); return@TextButton }
                                viewModel.setHypnosis(command)
                                Toast.makeText(context, "催眠怀表已生效，持续10轮", Toast.LENGTH_SHORT).show()
                                showHypnotizeInput = false; hypnotizeInput = ""
                                onDismiss()
                            }) { Text("确认", color = Primary) }
                        }
                    } else {
                        Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(PrimaryContainer).clickable {
                            if (balance < PROP_PRICE) { Toast.makeText(context, "余额不足", Toast.LENGTH_SHORT).show(); return@clickable }
                            showHypnotizeInput = true
                        }.padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center) {
                            Text("购买", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Primary)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                // 看穿眼镜
                Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Card).padding(12.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("看穿眼镜", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                            Text("读取并保留此刻心声，影响后续相关互动", fontSize = 12.sp, color = TextSecondary)
                        }
                        Text(if (innerThoughts != null) "已读取" else "${PROP_PRICE}", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AccentOrange)
                    }
                    if (loading) {
                        Text("正在读取内心想法…", fontSize = 13.sp, color = TextSecondary, modifier = Modifier.padding(top = 8.dp))
                    } else if (innerThoughts != null) {
                        Column(modifier = Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
                            Text(innerThoughts!!, fontSize = 14.sp, color = TextPrimary, lineHeight = 22.sp, fontStyle = FontStyle.Italic)
                        }
                    } else {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(PrimaryContainer).clickable {
                            if (loading) return@clickable
                            val ownerSession = thoughtSession?.id
                            loading = true
                            scope.launch {
                                try {
                                    val text = viewModel.chatViewModel.readInnerThought(expectedSessionId = ownerSession.orEmpty())
                                    if (viewModel.currentSession.value?.id == ownerSession) innerThoughts = text
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    if (viewModel.currentSession.value?.id == ownerSession) {
                                        Toast.makeText(context, error.message ?: "读取失败，本次未扣费", Toast.LENGTH_LONG).show()
                                    }
                                } finally { loading = false }
                            }
                        }.padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center) {
                            Text("购买", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Primary)
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("关闭", color = TextSecondary) } })
}
