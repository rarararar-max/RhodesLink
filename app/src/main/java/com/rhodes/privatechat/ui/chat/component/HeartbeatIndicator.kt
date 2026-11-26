package com.rhodes.privatechat.ui.chat.component

import android.animation.ValueAnimator
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.rhodes.privatechat.shared.model.HeartbeatReading
import com.rhodes.privatechat.shared.model.HeartbeatRules
import com.rhodes.privatechat.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.exp

data class HeartbeatVisual(val interval: Float, val amplitude: Float)
object HeartbeatVisuals {
    fun canAnimate(reading: HeartbeatReading?, animated: Boolean, motionAllowed: Boolean) =
        reading != null && animated && motionAllowed
    private val intervals = floatArrayOf(1.5f, 1.15f, .88f, .64f, .44f)
    private val amplitudes = floatArrayOf(.18f, .24f, .31f, .38f, .44f)
    val labels = listOf("平静", "微动", "明显激动", "高度激动", "强烈激活")
    fun parameters(level: Int) = (level.coerceIn(1, 5) - 1).let { HeartbeatVisual(intervals[it], amplitudes[it]) }
    private val knots = arrayOf(0f to 0f, .12f to 0f, .17f to .12f, .22f to 0f, .34f to 0f,
        .39f to -.18f, .43f to .95f, .47f to -.38f, .52f to 0f, .65f to 0f, .73f to .22f, .81f to 0f, 1f to 0f)
    fun sample(phase: Float): Float {
        val p = ((phase % 1f) + 1f) % 1f
        for (i in 1 until knots.size) if (p <= knots[i].first) {
            val (x0, y0) = knots[i - 1]; val (x1, y1) = knots[i]
            return y0 + (y1 - y0) * (p - x0) / (x1 - x0)
        }
        return 0f
    }
}

data class HeartbeatPalette(val background: Color, val levels: List<Color>)
fun heartbeatPalette(skin: AppearanceSkin): HeartbeatPalette = when (skin) {
    AppearanceSkin.ClassicLight -> HeartbeatPalette(Color(0xFFF4F7FA), lightPulseColors)
    AppearanceSkin.RhodesDay -> HeartbeatPalette(Color(0xFFF4F5F2), lightPulseColors)
    AppearanceSkin.FrostedGlass -> HeartbeatPalette(Color(0xFFF0F0FF), lightPulseColors)
    AppearanceSkin.ClassicDark -> HeartbeatPalette(Color(0xFF232832), darkPulseColors)
    AppearanceSkin.RhodesNight -> HeartbeatPalette(Color(0xFF20242B), darkPulseColors)
    AppearanceSkin.LiquidGlass -> HeartbeatPalette(Color(0xFF202C47), darkPulseColors)
}
private val lightPulseColors = listOf(Color(0xFF08788C), Color(0xFF137A57), Color(0xFF916008), Color(0xFFB34D12), Color(0xFFC42F4C))
private val darkPulseColors = listOf(Color(0xFF62D4E4), Color(0xFF68DBAB), Color(0xFFF3CA61), Color(0xFFFFAB68), Color(0xFFFF718A))

@Composable
fun HeartbeatIndicator(reading: HeartbeatReading?, animated: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var motionAllowed by remember { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            motionAllowed = ValueAnimator.areAnimatorsEnabled()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var now by remember(reading) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(resumed, reading) {
        if (resumed) while (isActive) { now = System.currentTimeMillis(); delay(15_000) }
    }
    val fresh = HeartbeatRules.isFresh(reading, now)
    val level = reading?.level?.coerceIn(1, 5) ?: 1
    val target by rememberUpdatedState(HeartbeatVisuals.parameters(level))
    val phase = remember { mutableFloatStateOf(.5f) }
    val interval = remember { mutableFloatStateOf(target.interval) }
    val amplitude = remember { mutableFloatStateOf(target.amplitude) }
    // Metadata age changes the label/opacity, not whether a restored reading beats.
    val animationEnabled = HeartbeatVisuals.canAnimate(reading, animated, motionAllowed)
    val running = animationEnabled && resumed
    LaunchedEffect(lifecycle, animationEnabled) {
        if (!animationEnabled) { interval.floatValue = target.interval; amplitude.floatValue = target.amplitude; return@LaunchedEffect }
        // Reset the frame baseline on each resume; background time is not animation time.
        // Lifecycle collection also handles pause/resume between recompositions.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var previous = 0L
            while (isActive) withFrameNanos { frame ->
                val dt = if (previous == 0L) 0f else ((frame - previous) / 1_000_000_000f).coerceAtMost(.08f)
                previous = frame
                val blend = 1f - exp(-dt * 4f)
                interval.floatValue += (target.interval - interval.floatValue) * blend
                amplitude.floatValue += (target.amplitude - amplitude.floatValue) * blend
                phase.floatValue = (phase.floatValue + dt / interval.floatValue) % 1f
            }
        }
    }
    // Static/reduced-motion mode still reflects new levels.
    SideEffect { if (!running) { interval.floatValue = target.interval; amplitude.floatValue = target.amplitude } }
    val palette = heartbeatPalette(currentAppearanceSkin)
    val tint by animateColorAsState(if (reading == null) TextTertiary else palette.levels[level - 1],
        tween(if (motionAllowed) 650 else 0), label = "heartbeatColor")
    val status = when { reading == null -> "等待角色状态同步"; reading.carriedForward -> "本轮未提供有效心跳，沿用上次状态"; !fresh -> "上次互动状态"; else -> "当前互动状态" }
    val description = if (reading == null) "心跳，$status" else "心跳${level}级，${HeartbeatVisuals.labels[level - 1]}，$status"
    val tracePath = remember { Path() }
    Box(modifier.height(32.dp).background(palette.background, RoundedCornerShape(5.dp))
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).semantics { contentDescription = description }.padding(horizontal = 3.dp, vertical = 4.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val alpha = if (reading == null) .5f else if (fresh) 1f else .55f
            val mid = size.height * .55f
            drawLine(tint.copy(alpha = .12f), Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx())
            tracePath.reset()
            val speed = 38.dp.toPx() // Stable scan speed: faster beats produce shorter visible spacing.
            val steps = (size.width / .5.dp.toPx()).toInt().coerceAtLeast(1)
            for (i in 0..steps) {
                val x = size.width * i / steps
                val p = phase.floatValue - (size.width - x) / (speed * interval.floatValue)
                val y = mid - HeartbeatVisuals.sample(p) * size.height * amplitude.floatValue
                if (i == 0) tracePath.moveTo(x, y) else tracePath.lineTo(x, y)
            }
            drawPath(tracePath, tint.copy(alpha = alpha), style = Stroke(width = 1.5.dp.toPx()))
        }
    }

}

/** Shares constrained title space across both header layouts; mode and essential actions stay visible. */
@Composable
fun HeartbeatHeaderIdentity(title: String, reading: HeartbeatReading?, animated: Boolean,
    subtitle: String, onStatusClick: () -> Unit, modeLabel: String? = null, onModeClick: (() -> Unit)? = null, isLoading: Boolean = false) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val width = if (maxWidth < 140.dp || fontScale > 1.3f) 40.dp else 64.dp
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                Spacer(Modifier.width(6.dp))
                HeartbeatIndicator(reading, animated, Modifier.width(width), onClick = onStatusClick)
                Box(Modifier.width(10.dp), contentAlignment = Alignment.Center) {
                    if (isLoading) Text("·", color = Primary, modifier = Modifier.semantics { contentDescription = "输入中" })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (modeLabel != null) {
                    Text(modeLabel, color = Primary, fontSize = 10.sp, modifier = Modifier
                        .clickable(enabled = onModeClick != null) { onModeClick?.invoke() }.padding(end = 5.dp))
                }
                Box(Modifier.weight(1f)) {
                    HeaderSubtitle(subtitle.ifBlank { "专属通讯" }, 10.sp, onStatusClick)
                }
            }
        }
    }
}
