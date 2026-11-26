package com.rhodes.privatechat

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.rhodes.privatechat.shared.network.AIService
import com.rhodes.privatechat.shared.model.*
import com.rhodes.privatechat.ui.chat.component.*
import com.rhodes.privatechat.ui.theme.*
import com.rhodes.privatechat.ui.common.AppBackground
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class HeartbeatIntegrationTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private fun find(node: AccessibilityNodeInfo?, description: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.contentDescription?.toString()?.contains(description) == true || node.text?.toString() == description) return node
        for (i in 0 until node.childCount) find(node.getChild(i), description)?.let { return it }
        return null
    }
    private fun await(description: String): AccessibilityNodeInfo {
        repeat(60) { find(inst.uiAutomation.rootInActiveWindow, description)?.let { return it }; SystemClock.sleep(50) }
        error("Missing $description")
    }
    private fun awaitAbsent(description: String) {
        repeat(60) { if (find(inst.uiAutomation.rootInActiveWindow, description) == null) return; SystemClock.sleep(50) }
        error("Still visible: $description")
    }
    @Test fun tagAndJsonRepliesRoundTripWithoutExposingHeartbeatInDialogue() {
        val ai = AIService()
        (1..5).forEach { n ->
            listOf("【心跳】$n", "[心跳: $n]", "【心跳】${n}级").forEach { tag ->
                val result = ai.normalizeOfflineResponse("【状态】交谈【心情】紧张${tag}【位置】罗德岛【台词】你好。")
                assertEquals(n, result.heartbeatLevel); assertEquals("紧张", result.emotion)
                assertEquals("你好。", result.segments!!.single().content)
                assertEquals(n, ai.normalizeOfflineResponse(Json.encodeToString(result)).heartbeatLevel)
            }
        }
        listOf("", "【心跳】", "【心跳】999", "【心跳】紧张").forEach { bad ->
            val result = ai.normalizeOfflineResponse("【心情】平静${bad}【台词】可读台词")
            assertNull(result.heartbeatLevel); assertEquals("可读台词", result.segments!!.single().content)
        }
        listOf("{}", "[]", "true", "2.5", "99", "null").forEach { field ->
            val result = ai.normalizeOfflineResponse("{\"heartbeat_level\":$field,\"segments\":[{\"type\":\"dialogue\",\"content\":\"正常正文\"}]}")
            assertNull(result.heartbeatLevel); assertEquals("正常正文", result.segments!!.single().content)
        }
    }
    @Test fun paletteContrastCoversEverySkinAndEveryLevel() {
        AppearanceSkin.entries.forEach { skin ->
            val palette = heartbeatPalette(skin)
            palette.levels.forEachIndexed { index, color ->
                val ratio = ColorUtils.calculateContrast(color.toArgb(), palette.background.toArgb())
                assertTrue("${skin.storageValue} level ${index + 1} contrast=$ratio", ratio >= 3.0)
            }
        }
    }
    @Test fun customPromptModulesStayUnchangedWhenHeartbeatRulesAreAdded() {
        val context = inst.targetContext
        val prefs = context.getSharedPreferences("heartbeat-test-fixture", 0)
        prefs.edit().clear().commit()
        try {
            val settings = com.rhodes.privatechat.shared.settings.SettingsRepository(com.russhwolf.settings.SharedPreferencesSettings(prefs))
            val custom = "只输出JSON，禁止添加额外字段。保留我的自定义语气。"
            for (mode in listOf("online", "offline", "director", "proactive")) {
                settings.saveCustomPromptTemplate("private", mode, custom, 1)
                settings.savePromptModule("protocol", "private", mode, custom, 1)
                settings.savePromptModule("behavior", "private", mode, "", 1)
                val resolved = settings.resolvePromptTemplate("private", mode, "新版默认", 999)
                val protocol = settings.getCustomPromptModuleOrNull("protocol", "private", mode)
                assertEquals(custom, resolved); assertEquals(custom, protocol)
                assertEquals("", settings.getCustomPromptModuleOrNull("behavior", "private", mode))
                val request = com.rhodes.privatechat.viewmodel.shared.HeartbeatProtocol.appendTo(resolved + "\n" + protocol)
                assertTrue(request.contains("【心跳】")); assertTrue(request.contains("heartbeat_level"))
                assertEquals(custom, settings.getPromptTemplate("private", mode))
                assertEquals(custom, settings.getCustomPromptModuleOrNull("protocol", "private", mode))
            }
        } finally { prefs.edit().clear().commit() }
    }
    @Test fun sixSkinsFiveLevelsLongNameAndLargeFontKeepHeartbeatAndActionsVisible() {
        val prior = currentAppearanceSkin
        var skin by mutableStateOf(AppearanceSkin.ClassicLight)
        var level by mutableIntStateOf(1)
        var large by mutableStateOf(false)
        var group by mutableStateOf(false)
        var visible by mutableStateOf(true)
        var running by mutableStateOf(false)
        var frame by mutableIntStateOf(0)
        var narrow by mutableStateOf(false)
        try { ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                currentAppearanceSkin = skin
                罗德岛终端Theme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 1.5f else 1f)) {
                        AppBackground {
                            Column(Modifier.fillMaxSize()) {
                                Box(if (narrow) Modifier.width(320.dp) else Modifier.fillMaxWidth()) {
                                ChatHeader("凯尔希·罗德岛医疗部门负责人", showGroupIcon = group, onBack = {},
                                    showHeartbeat = visible, heartbeatReading = HeartbeatReading(level, System.currentTimeMillis(), 1),
                                    heartbeatAnimated = running, mode = "online", voiceEnabled = true, onVoiceToggle = {}, onModeClick = {},
                                    subtitleText = "紧张 · 罗德岛 · 与你交谈", statusDetails = ChatStatusDetails("紧张", "罗德岛", "交谈"))
                                }
                                androidx.compose.material3.Text("测试帧 $frame")
                            }
                        }
                    }
                }
            } }
            for (variant in AppearanceSkin.entries) for (n in 1..5) {
                scenario.onActivity { skin = variant; level = n; frame++ }
                await("心跳${n}级")
                await("关闭自动语音"); await("返回")
                val heartbeat = await("心跳${n}级")
                val bounds = android.graphics.Rect(); heartbeat.getBoundsInScreen(bounds)
                assertTrue("${variant.storageValue} clipped pulse: $bounds", bounds.width() > 30 && bounds.left >= 0 && bounds.right <= inst.targetContext.resources.displayMetrics.widthPixels)
                if (n == 5) {
                    capture("heartbeat-${variant.storageValue}")
                    var statusNode: AccessibilityNodeInfo? = await("紧张 · 罗德岛 · 与你交谈")
                    while (statusNode != null && !statusNode.isClickable) statusNode = statusNode.parent
                    assertTrue(statusNode!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    await("角色状态"); await("情绪"); await("位置"); await("状态")
                    await("紧张"); await("罗德岛"); await("交谈"); await("5级")
                    capture("status-dialog-${variant.storageValue}")
                    inst.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                    awaitAbsent("角色状态")
                }
            }
            scenario.onActivity { large = true; frame++ }; await("心跳5级"); await("关闭自动语音");capture("heartbeat-large-font")
            // Detail interaction and recovery after lifecycle pause/resume.
            var node: AccessibilityNodeInfo? = await("心跳5级")
            while (node != null && !node.isClickable) node = node.parent
            assertTrue(node!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)); await("角色状态"); await("5级"); await("罗德岛")
            inst.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            scenario.onActivity { running = true; frame++ }; await("心跳5级")
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); await("心跳5级")
            for (variant in AppearanceSkin.entries) {
                scenario.onActivity { skin = variant; narrow = true; frame++ }
                await("心跳5级"); await("关闭自动语音")
                capture("heartbeat-narrow-${variant.storageValue}")
            }
            scenario.onActivity { running = false; visible = false; frame++ }; await("测试帧 $frame")
            awaitAbsent("心跳5级")
            scenario.onActivity { visible = true; group = true; frame++ }; await("测试帧 $frame")
            awaitAbsent("心跳5级")
        } } finally { inst.runOnMainSync { currentAppearanceSkin = prior } }
    }
    @Test fun heartbeatAnimationInvalidatesDrawingWithoutRecomposingItsParent() {
        val count = java.util.concurrent.atomic.AtomicInteger()
        val reading = HeartbeatReading(5, System.currentTimeMillis(), 1)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                Column {
                    SideEffect { count.incrementAndGet() }
                    androidx.compose.material3.Text("心跳局部刷新检查")
                    HeartbeatIndicator(reading, true, Modifier.width(64.dp))
                }
            } }
            await("心跳5级")
            SystemClock.sleep(200)
            val before = count.get()
            SystemClock.sleep(700)
            assertEquals("Heartbeats must only invalidate their drawing", before, count.get())
        }
    }
    @Test fun restoredOldReadingKeepsMovingAfterResumeReentryAndRecreation() {
        // Old records must keep their age and level while the ECG continues animating.
        val reading = HeartbeatReading(4, System.currentTimeMillis() - HeartbeatRules.FRESH_MS - 60_000, 7)
        var visible by mutableStateOf(true)
        fun install(activity: ComponentActivity) { activity.setContent {
            Column {
                androidx.compose.material3.Text("心跳恢复回归")
                if (visible) HeartbeatIndicator(reading, true, Modifier.width(120.dp))
            }
        } }
        fun trace(): Bitmap {
            val node = await("心跳4级")
            val bounds = android.graphics.Rect().also { node.getBoundsInScreen(it) }
            val shot = inst.uiAutomation.takeScreenshot()!!
            return try { Bitmap.createBitmap(shot, bounds.left, bounds.top, bounds.width(), bounds.height()) }
            finally { shot.recycle() }
        }
        fun assertMoving(label: String) {
            await("上次互动状态")
            val before = trace()
            try {
                var changed = false
                repeat(4) {
                    SystemClock.sleep(110)
                    val after = trace()
                    try { if (!before.sameAs(after)) changed = true } finally { after.recycle() }
                }
                assertTrue("ECG froze: $label", changed)
            } finally { before.recycle() }
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { install(it) }
            assertMoving("restored reading older than 30 minutes")
            repeat(3) { round ->
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                assertMoving("pause/resume $round")
            }
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            assertMoving("stop/start")
            scenario.onActivity { visible = false }; awaitAbsent("心跳4级")
            scenario.onActivity { visible = true }; assertMoving("leave/reenter composition")
            scenario.recreate()
            scenario.onActivity { install(it) }
            assertMoving("activity recreation with restored metadata")
        }
    }
    private fun capture(name: String) {
        SystemClock.sleep(100)
        inst.uiAutomation.takeScreenshot()!!.let { shot ->
            File(inst.targetContext.getExternalFilesDir(null), "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }; shot.recycle()
        }
    }
}
