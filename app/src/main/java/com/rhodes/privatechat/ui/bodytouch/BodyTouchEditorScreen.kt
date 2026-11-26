package com.rhodes.privatechat.ui.bodytouch

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.rhodes.privatechat.shared.model.*
import com.rhodes.privatechat.shared.settings.SettingsRepository
import com.rhodes.privatechat.ui.common.AppBackground
import com.rhodes.privatechat.ui.theme.*
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.util.UUID

@Composable
fun BodyTouchEditorScreen(operatorId: String, operatorName: String, onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val store = remember(settings) { BodyTouchStore(settings) }
    val original = remember(operatorId) { store.read(operatorId) }
    var config by rememberSaveable(operatorId, stateSaver = Saver<BodyTouchConfig, String>(
        save = { BodyTouchCodec.encode(it) }, restore = { BodyTouchCodec.decode(it) })) { mutableStateOf(original) }
    var side by rememberSaveable { mutableStateOf("front") }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var showExit by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    var deleteRegion by remember { mutableStateOf(false) }
    var removeImage by remember { mutableStateOf(false) }
    var replacement by remember { mutableStateOf<Pair<String, String>?>(null) }
    var importing by remember { mutableStateOf(false) }
    var importSide by rememberSaveable { mutableStateOf("front") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exit = { if (config != original) showExit = true else onBack() }
    BackHandler(onBack = exit)
    fun update(region: BodyTouchRegion) { config = config.copy(regions = config.regions.map { if (it.id == region.id) region.normalized() else it }) }
    fun setImage(targetSide: String, uri: String, clear: Boolean) {
        config = (if (targetSide == "front") config.copy(frontImage = uri) else config.copy(backImage = uri))
            .let { if (clear) it.copy(regions = it.regions.filter { r -> r.side != targetSide }) else it }
        if (clear) selectedId = null
    }
    fun save() {
        if (importing) return
        if (config.regions.any { it.name.isBlank() || it.tapAction.isBlank() || (it.holdEnabled && it.holdAction.isBlank()) }) {
            Toast.makeText(context, "请填写区域名称和动作", Toast.LENGTH_SHORT).show(); return
        }
        runCatching { store.save(operatorId, config) }.onSuccess { onBack() }
            .onFailure { Toast.makeText(context, it.message ?: "保存失败", Toast.LENGTH_LONG).show() }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val targetSide = importSide
            importing = true
            scope.launch {
                runCatching { importBodyTouchImage(context, uri) }
                    .onSuccess { image ->
                        if (config.regions.any { it.side == targetSide }) replacement = targetSide to image
                        else setImage(targetSide, image, false)
                    }.onFailure { Toast.makeText(context, it.message ?: "图片导入失败", Toast.LENGTH_LONG).show() }
                importing = false
            }
        }
    }
    AppBackground {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().background(Surface).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = exit) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = TextPrimary) }
                Column(Modifier.weight(1f)) {
                    Text("体感编辑", color = TextPrimary, fontSize = 18.sp)
                    Text(operatorName, color = TextTertiary, fontSize = 12.sp)
                }
                TextButton(onClick = { save() }, enabled = !importing) { Text("保存", color = Primary) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = side == "front", onClick = { side = "front"; selectedId = null }, label = { Text("正面") })
                    FilterChip(selected = side == "back", onClick = { side = "back"; selectedId = null }, label = { Text("背面") })
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { preview = true }) { Text("预览", color = Primary) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = !importing, onClick = { importSide = side; picker.launch("image/*") }) {
                        Icon(Icons.Default.Image, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                        Text(if (importing) "导入中…" else if (config.image(side).isBlank()) "上传立绘" else "替换立绘")
                    }
                    if (config.image(side).isNotBlank()) TextButton(onClick = { removeImage = true }) { Text("删除图片", color = ErrorRed) }
                }
                BodyTouchPicture(config.image(side), Modifier.fillMaxWidth().height(360.dp)) {
                    val w = maxWidth
                    val h = maxHeight
                    val density = LocalDensity.current
                    val wp = with(density) { w.toPx() }
                    val hp = with(density) { h.toPx() }
                    config.regions.filter { it.side == side }.forEach { region ->
                        val latest by rememberUpdatedState(region)
                        val selected = region.id == selectedId
                        val shape = if (region.ellipse) CircleShape else RoundedCornerShape(6.dp)
                        Box(Modifier.offset(w * region.x, h * region.y).size(w * region.width, h * region.height)
                            .background(Primary.copy(alpha = if (selected) .3f else .12f), shape)
                            .border(if (selected) 2.dp else 1.dp, Primary, shape)
                            .clickable { selectedId = region.id }
                            .pointerInput(region.id, wp, hp) {
                                detectDragGestures(onDragStart = { selectedId = region.id }) { change, delta ->
                                    change.consume(); update(latest.copy(x = latest.x + delta.x / wp, y = latest.y + delta.y / hp))
                                }
                            }) {
                            Text(region.name, color = TextPrimary, fontSize = 11.sp, maxLines = 1,
                                modifier = Modifier.align(Alignment.Center).background(ElevatedSurface.copy(alpha = .8f)))
                            if (selected) Box(Modifier.align(Alignment.BottomEnd).size(24.dp).background(Primary, CircleShape)
                                .pointerInput(region.id, wp, hp) {
                                    detectDragGestures { change, delta ->
                                        change.consume(); update(latest.copy(width = (latest.width + delta.x / wp).coerceIn(.04f, 1f - latest.x),
                                            height = (latest.height + delta.y / hp).coerceIn(.04f, 1f - latest.y)))
                                    }
                                }, contentAlignment = Alignment.Center) { Icon(Icons.Default.OpenInFull, "调整区域大小", Modifier.size(14.dp), tint = OnPrimary) }
                        }
                    }
                }
                Text("拖动区域移动，拖动右下角调整大小。正反面合计最多10个区域。", color = TextTertiary, fontSize = 12.sp)
                OutlinedButton(enabled = config.regions.size < 10 && config.image(side).isNotBlank(), onClick = {
                    val region = BodyTouchRegion(UUID.randomUUID().toString(), side, "区域${config.regions.size + 1}")
                    config = config.copy(regions = config.regions + region); selectedId = region.id
                }) { Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Text("新增区域 ${config.regions.size}/10") }
                config.regions.filter { it.side == side }.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { region -> FilterChip(selected = selectedId == region.id, onClick = { selectedId = region.id }, label = { Text(region.name.take(10)) }) }
                    }
                }
                config.regions.firstOrNull { it.id == selectedId }?.let { region ->
                    Column(Modifier.fillMaxWidth().background(Card, RoundedCornerShape(12.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = region.name, onValueChange = { update(region.copy(name = it.take(40))) }, label = { Text("区域名称") }, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = region.tapAction, onValueChange = { update(region.copy(tapAction = it.take(200))) }, label = { Text("点按动作") }, modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("启用长按", color = TextPrimary, modifier = Modifier.weight(1f))
                            Switch(checked = region.holdEnabled, onCheckedChange = { update(region.copy(holdEnabled = it)) })
                        }
                        if (region.holdEnabled) OutlinedTextField(value = region.holdAction, onValueChange = { update(region.copy(holdAction = it.take(200))) }, label = { Text("持续动作") }, modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("椭圆区域", color = TextPrimary, modifier = Modifier.weight(1f))
                            Switch(checked = region.ellipse, onCheckedChange = { update(region.copy(ellipse = it)) })
                        }
                        Text("宽度 ${(region.width * 100).toInt()}%", color = TextSecondary)
                        Slider(value = region.width, valueRange = .04f..(1f - region.x).coerceAtLeast(.04f), onValueChange = { update(region.copy(width = it)) })
                        Text("高度 ${(region.height * 100).toInt()}%", color = TextSecondary)
                        Slider(value = region.height, valueRange = .04f..(1f - region.y).coerceAtLeast(.04f), onValueChange = { update(region.copy(height = it)) })
                        if (config.regions.any { other -> other.id != region.id && other.side == region.side &&
                            other.x < region.x + region.width && other.x + other.width > region.x && other.y < region.y + region.height && other.y + other.height > region.y })
                            Text("区域有重叠，使用时优先触发较小的区域", color = TextTertiary, fontSize = 12.sp)
                        TextButton(onClick = { deleteRegion = true }) { Icon(Icons.Default.Delete, null, tint = ErrorRed); Text("删除区域", color = ErrorRed) }
                    }
                }
                Text("聊天面板透明度 ${(config.opacity * 100).toInt()}%", color = TextPrimary)
                Slider(value = config.opacity, onValueChange = { config = config.copy(opacity = it) }, valueRange = .2f..1f)
                Text("预览不会发送消息或调用AI。聊天中区域以半透明轮廓显示，不显示区域名称，按中时高亮。", color = TextTertiary, fontSize = 12.sp)
                Spacer(Modifier.height(24.dp))
            }
        }
    }
    if (showExit) AlertDialog(onDismissRequest = { showExit = false }, containerColor = ElevatedSurface,
        title = { Text("保存体感修改？", color = TextPrimary) },
        confirmButton = { TextButton(onClick = { save() }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onBack) { Text("放弃修改") } })
    if (deleteRegion) AlertDialog(onDismissRequest = { deleteRegion = false }, containerColor = ElevatedSurface,
        title = { Text("删除此区域？", color = TextPrimary) },
        confirmButton = { TextButton(onClick = { config = config.copy(regions = config.regions.filter { it.id != selectedId }); selectedId = null; deleteRegion = false }) { Text("删除", color = ErrorRed) } },
        dismissButton = { TextButton(onClick = { deleteRegion = false }) { Text("取消") } })
    if (removeImage || replacement != null) {
        val target = replacement?.first ?: side
        val nextImage = replacement?.second.orEmpty()
        AlertDialog(onDismissRequest = { removeImage = false; replacement = null }, containerColor = ElevatedSurface,
            title = { Text(if (removeImage) "删除立绘和对应区域？" else "检查新立绘的区域位置", color = TextPrimary) },
            text = { Text(if (removeImage) "另一面的图片和区域会保留。" else "更换图片后区域可能不再对准原来的部位。", color = TextSecondary) },
            confirmButton = { TextButton(onClick = { setImage(target, nextImage, true); removeImage = false; replacement = null }) { Text(if (removeImage) "删除" else "清空此面区域") } },
            dismissButton = { TextButton(onClick = { if (!removeImage) setImage(target, nextImage, false); removeImage = false; replacement = null }) { Text(if (removeImage) "取消" else "保留区域") } })
    }
    if (preview) Dialog(onDismissRequest = { preview = false }) {
        BodyTouchPanel(config, Modifier.fillMaxWidth().height(420.dp), preview = true, onClose = { preview = false }, onEvent = {
            Toast.makeText(context, "预览：${if (it.phase == "tap") it.region.tapAction else "${it.region.holdAction} ${it.elapsedSeconds}秒${if (it.phase == "ended") "，已停止" else ""}"}", Toast.LENGTH_SHORT).show(); true
        })
    }
}
