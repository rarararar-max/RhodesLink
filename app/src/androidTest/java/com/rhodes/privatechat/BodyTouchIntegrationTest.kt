package com.rhodes.privatechat

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.rhodes.privatechat.shared.model.*
import com.rhodes.privatechat.ui.bodytouch.*
import com.rhodes.privatechat.ui.common.AppBackground
import com.rhodes.privatechat.ui.theme.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class BodyTouchIntegrationTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private fun find(node: AccessibilityNodeInfo?, value: String): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.contentDescription?.toString() == value || node.text?.toString() == value) return node
        for (i in 0 until node.childCount) find(node.getChild(i), value)?.let { return it }
        return null
    }
    private fun await(value: String): AccessibilityNodeInfo {
        repeat(100) { find(inst.uiAutomation.rootInActiveWindow, value)?.let { return it }; SystemClock.sleep(50) }
        error("Missing $value")
    }
    private fun click(value: String) {
        var node: AccessibilityNodeInfo? = await(value)
        while (node != null && !node.isClickable) node = node.parent
        assertTrue("Cannot click $value", node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
    }
    private fun image(): File {
        val file = File(inst.targetContext.cacheDir, "touch-source-${UUID.randomUUID()}.png")
        Bitmap.createBitmap(240, 480, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(95, 135, 165))
            file.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }; recycle()
        }
        return file
    }
    private fun finger(action: Int, time: Long, x: Float, y: Float) {
        MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, y, 0).apply {
            this.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue("Injection failed: action=$action x=$x y=$y", inst.uiAutomation.injectInputEvent(this, true)); recycle()
        }
    }
    private fun press(ms: Long, release: Boolean = true) {
        val rect = Rect(); await("正面体感立绘").getBoundsInScreen(rect)
        val x = rect.exactCenterX(); val y = rect.top + rect.height() * .25f
        val time = SystemClock.uptimeMillis()
        finger(MotionEvent.ACTION_DOWN, time, x, y)
        SystemClock.sleep(ms)
        if (release) finger(MotionEvent.ACTION_UP, time, x, y)
    }
    @Test fun editorRendersEverySkinAndSaveRetainsRoleConfiguration() {
        val settings = org.koin.core.context.GlobalContext.get().get<com.rhodes.privatechat.shared.settings.SettingsRepository>()
        val id = "touch-test-${UUID.randomUUID()}"
        val source = image()
        val config = BodyTouchConfig(Uri.fromFile(source).toString(), regions = listOf(BodyTouchRegion("head", name = "头部")))
        val store = BodyTouchStore(settings)
        store.save(id, config)
        var skin by mutableStateOf(AppearanceSkin.ClassicLight)
        var frame by mutableIntStateOf(0)
        var saved = false
        val prior = currentAppearanceSkin
        try { ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                currentAppearanceSkin = skin
                罗德岛终端Theme {
                    Column {
                        androidx.compose.material3.Text("编辑测试 $frame")
                        BodyTouchEditorScreen(id, "测试角色") { saved = true }
                    }
                }
            } }
            for (variant in AppearanceSkin.entries) {
                scenario.onActivity { skin = variant; frame++ }; await("编辑测试 $frame"); await("体感编辑"); await("头部")
                SystemClock.sleep(150)
                inst.uiAutomation.takeScreenshot()!!.let { shot ->
                    File(inst.targetContext.filesDir, "touch-editor-${variant.storageValue}.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    shot.recycle()
                }
            }
            click("保存")
            repeat(50) { if (!saved) SystemClock.sleep(30) }
            assertTrue(saved); assertEquals(config, store.read(id))
        } } finally { settings.remove(BodyTouchCodec.key(id)); source.delete(); inst.runOnMainSync { currentAppearanceSkin = prior } }
    }
    @Test fun importOwnsTheImageAndRejectsInvalidFiles() = runBlocking {
        val source = image()
        val imported = importBodyTouchImage(inst.targetContext, Uri.fromFile(source))
        source.delete()
        val owned = File(Uri.parse(imported).path!!)
        try {
            assertTrue(owned.isFile); assertTrue(owned.path.startsWith(inst.targetContext.filesDir.path))
            val bad = File(inst.targetContext.cacheDir, "invalid-touch.png").apply { writeText("not an image") }
            try { assertTrue(runCatching { importBodyTouchImage(inst.targetContext, Uri.fromFile(bad)) }.isFailure) }
            finally { bad.delete() }
        } finally { owned.delete() }
    }
    @Test fun regionOverlaysTapHoldStopAndLifecycleStopWorkAcrossSkins() {
        val source = image()
        val oldSkin = currentAppearanceSkin
        val events = CopyOnWriteArrayList<BodyTouchEvent>()
        var skin by mutableStateOf(AppearanceSkin.ClassicLight)
        var frame by mutableIntStateOf(0)
        val region = BodyTouchRegion("head", name = "头部", tapAction = "摸头", holdAction = "一直摸头", x = .2f, y = .1f, width = .6f, height = .3f)
        val config = BodyTouchConfig(Uri.fromFile(source).toString(), Uri.fromFile(source).toString(), .75f, listOf(region))
        try { ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                currentAppearanceSkin = skin
                罗德岛终端Theme {
                    AppBackground { Column(Modifier.fillMaxSize()) {
                        androidx.compose.material3.Text("体感测试 $frame")
                        BodyTouchPanel(config, Modifier.fillMaxWidth().height(360.dp), onClose = {}, onEvent = { events += it; true })
                    } }
                }
            } }
            await("正面体感立绘"); await("背面体感立绘")
            inst.waitForIdleSync(); SystemClock.sleep(500)
            assertNull(find(inst.uiAutomation.rootInActiveWindow, "头部"))
            for (variant in AppearanceSkin.entries) {
                scenario.onActivity { skin = variant; frame++ }; await("体感测试 $frame")
                val before = events.size
                press(100)
                repeat(50) { if (events.size == before) SystemClock.sleep(30) }
                assertEquals("${variant.storageValue} tap", before + 1, events.size)
                assertEquals("tap", events.last().phase)
            }
            events.clear()
            press(10_600)
            repeat(50) { if (events.lastOrNull()?.phase != "ended") SystemClock.sleep(30) }
            val progresses = events.filter { it.phase == "ongoing" }
            assertEquals(listOf(3, 5, 10), progresses.map { it.elapsedSeconds })
            assertEquals(1, events.map { it.interactionId }.distinct().size)
            assertEquals("ended", events.last().phase); assertEquals(10, events.last().elapsedSeconds)
            assertFalse(events.any { it.phase == "tap" })
            events.clear()
            press(3400, release = false)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            repeat(50) { if (events.lastOrNull()?.phase != "ended") SystemClock.sleep(30) }
            assertEquals("ended", events.last().phase)
            assertTrue(events.last().elapsedSeconds >= 3)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            val rect = Rect(); await("正面体感立绘").getBoundsInScreen(rect)
            finger(MotionEvent.ACTION_CANCEL, SystemClock.uptimeMillis(), rect.exactCenterX(), rect.exactCenterY())
        } } finally {
            MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 200f, 400f, 0).apply {
                this.source = InputDevice.SOURCE_TOUCHSCREEN
                inst.uiAutomation.injectInputEvent(this, true); recycle()
            }
            source.delete(); inst.runOnMainSync { currentAppearanceSkin = oldSkin }
        }
    }
}
