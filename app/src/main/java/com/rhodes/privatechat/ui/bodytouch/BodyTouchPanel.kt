package com.rhodes.privatechat.ui.bodytouch

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rhodes.privatechat.shared.model.*
import com.rhodes.privatechat.ui.theme.*
import java.util.UUID

@Composable
fun BodyTouchPanel(config: BodyTouchConfig, modifier: Modifier = Modifier, preview: Boolean = false,
    onClose: () -> Unit, onEvent: (BodyTouchEvent) -> Boolean) {
    var activeSide by remember { mutableStateOf<String?>(null) }
    Column(modifier.alpha(config.opacity).background(Surface)) {
        Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (preview) "体感预览" else "体感", color = TextSecondary, fontSize = 12.sp,
                modifier = Modifier.weight(1f).padding(start = 10.dp))
            IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, "关闭体感页面", tint = TextSecondary, modifier = Modifier.size(18.dp))
            }
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (side in listOf("front", "back")) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Text(if (side == "front") "正面" else "背面", color = TextTertiary, fontSize = 10.sp,
                        modifier = Modifier.align(Alignment.CenterHorizontally))
                    TouchPicture(config, side, Modifier.weight(1f).fillMaxWidth(), onEvent,
                        onClaim = { if (activeSide == null) { activeSide = side; true } else false },
                        onRelease = { if (activeSide == side) activeSide = null })
                }
            }
        }
    }
}

@Composable
private fun TouchPicture(config: BodyTouchConfig, side: String, modifier: Modifier, onEvent: (BodyTouchEvent) -> Boolean, onClaim: () -> Boolean, onRelease: () -> Unit) {
    val claim by rememberUpdatedState(onClaim)
    val release by rememberUpdatedState(onRelease)
    val callback by rememberUpdatedState(onEvent)
    val context = LocalContext.current
    var active by remember { mutableStateOf<BodyTouchRegion?>(null) }
    var seconds by remember { mutableIntStateOf(0) }
    var gestureId by remember { mutableStateOf("") }
    var start by remember { mutableLongStateOf(0L) }
    var accepting by remember { mutableStateOf(true) }
    val finish: (Boolean) -> Unit = { allowTap ->
        val region = active
        if (region != null) {
            val elapsed = ((SystemClock.uptimeMillis() - start) / 1000).toInt().coerceIn(0, 60)
            active = null
            release()
            if (elapsed >= 3 && region.holdEnabled) callback(BodyTouchEvent(gestureId, region, "ended", elapsed))
            else if (allowTap) callback(BodyTouchEvent(gestureId, region, "tap"))
        }
    }
    val currentFinish by rememberUpdatedState(finish)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) { accepting = false; currentFinish(false) }
            if (event == Lifecycle.Event.ON_RESUME) accepting = true
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); currentFinish(false) }
    }
    BodyTouchPicture(config.image(side), modifier) {
        val imageWidth = maxWidth
        val imageHeight = maxHeight
        Box(Modifier.fillMaxSize().semantics { contentDescription = if (side == "front") "正面体感立绘" else "背面体感立绘" }.pointerInput(config, side) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (!accepting || active != null) return@awaitEachGesture
                val region = config.hit(side, down.position.x / size.width, down.position.y / size.height)
                    ?: return@awaitEachGesture
                if (!claim()) return@awaitEachGesture
                active = region; seconds = 0; gestureId = UUID.randomUUID().toString(); start = SystemClock.uptimeMillis()
                down.consume()
                var next = 3000L
                try {
                    while (active != null && accepting) {
                        val wait = (start + next - SystemClock.uptimeMillis()).coerceAtLeast(1L)
                        val event = withTimeoutOrNull(wait) { awaitPointerEvent() }
                        // Lifecycle/disposal may have ended the gesture while this wait was suspended.
                        if (active == null || !accepting) break
                        if (event == null) {
                            seconds = ((SystemClock.uptimeMillis() - start) / 1000).toInt().coerceAtMost(60)
                            if (seconds >= 60) {
                                currentFinish(false)
                                Toast.makeText(context, "持续动作已达60秒，已自动结束", Toast.LENGTH_SHORT).show()
                                break
                            }
                            if (region.holdEnabled && !callback(BodyTouchEvent(gestureId, region, "ongoing", seconds))) {
                                // Rejected before the first update: do not later invent a stop for an unaccepted action.
                                if (next == 3000L) { active = null; release() } else currentFinish(false)
                                break
                            }
                            next = ((SystemClock.uptimeMillis() - start) / 5000L + 1) * 5000L
                        } else {
                            val pointer = event.changes.firstOrNull { it.id == down.id }
                            if (pointer == null) { currentFinish(false); break }
                            if (!pointer.pressed) { currentFinish(true); break }
                            if (!region.contains(pointer.position.x / size.width, pointer.position.y / size.height)) {
                                currentFinish(false); break
                            }
                            pointer.consume()
                        }
                    }
                } finally { currentFinish(false) }
            }
        }) {
            config.regions.filter { it.side == side }.forEach { region ->
                val pressed = active?.id == region.id
                val shape = if (region.ellipse) androidx.compose.foundation.shape.CircleShape else androidx.compose.foundation.shape.RoundedCornerShape(6.dp)
                Box(Modifier.offset(imageWidth * region.x, imageHeight * region.y)
                    .size(imageWidth * region.width, imageHeight * region.height)
                    .background(Primary.copy(alpha = if (pressed) .30f else .12f), shape)
                    .border(if (pressed) 2.dp else 1.dp, Primary.copy(alpha = if (pressed) .9f else .55f), shape))
            }
            if (active?.holdEnabled == true && seconds >= 3) {
                Text("${seconds}秒", color = TextPrimary, fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).background(ElevatedSurface).padding(4.dp))
            }
        }
    }
}
