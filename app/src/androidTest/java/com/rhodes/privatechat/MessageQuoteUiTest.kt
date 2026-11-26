package com.rhodes.privatechat
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.rhodes.privatechat.ui.chat.component.*
import com.rhodes.privatechat.ui.chat.model.ChatUiMessage
import com.rhodes.privatechat.ui.theme.*
import com.rhodes.privatechat.shared.model.MessageQuote
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MessageQuoteUiTest {
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private fun find(node: AccessibilityNodeInfo?, text: String): AccessibilityNodeInfo? {
        if(node == null) return null
        if(node.text?.toString() == text) return node
        for(i in 0 until node.childCount) find(node.getChild(i), text)?.let { return it }
        return null
    }
    private fun await(text: String): AccessibilityNodeInfo {
        repeat(100) { find(inst.uiAutomation.rootInActiveWindow,text)?.let { return it }; SystemClock.sleep(100) }
        error("Missing $text")
    }
    private fun action(text: String, action: Int) {
        var node: AccessibilityNodeInfo? = await(text)
        while(node != null && if(action == AccessibilityNodeInfo.ACTION_LONG_CLICK) !node.isLongClickable else !node.isClickable) node=node.parent
        assertNotNull(node); assertTrue(node!!.performAction(action))
    }

    @Test fun quoteMenuPreviewCancelAndSentBubble() = exerciseSkin(AppearanceSkin.LiquidGlass, false)
    @Test fun groupAndOtherSkinsHaveReadableQuoteUi() {
        AppearanceSkin.entries.filter { it != AppearanceSkin.LiquidGlass }.forEach { exerciseSkin(it, true) }
    }
    private fun exerciseSkin(skin: AppearanceSkin, group: Boolean) {
        val prior=currentAppearanceSkin
        var quote by mutableStateOf<MessageQuote?>(null)
        var input by mutableStateOf("好的，马上就来。")
        var rows by mutableStateOf(listOf(ChatUiMessage(1,"凯尔希",Color.Cyan,"先坐一会儿，茶还热着。",1)))
        try { ActivityScenario.launch(ComponentActivity::class.java).use {scenario ->
            scenario.onActivity {a->a.setContent {
                currentAppearanceSkin=skin
                罗德岛终端Theme {
                    com.rhodes.privatechat.ui.common.AppBackground {
                    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
                        ChatHeader(if(group) "罗德岛群聊" else "凯尔希",showGroupIcon=group,onBack={})
                        MessageList("quote-ui",rows,rememberLazyListState(),{_,_->},displayEventsLoaded=true,
                            onSenderClick=if(group) ({_:String ->}) else null, onQuote={quote=MessageQuote(senderName=it.senderName,isUser=it.isMe,text=it.content)},modifier=Modifier.weight(1f))
                        ChatInputBar(input,{input=it},{text->rows=rows+ChatUiMessage(2,"我",Color.Cyan,text,2,isMe=true,quoteJson=quote?.encoded());quote=null;input=""},quote=quote,onCancelQuote={quote=null})
                    }
                    }
                }
            }}
            await("先坐一会儿，茶还热着。")
            action("先坐一会儿，茶还热着。",AccessibilityNodeInfo.ACTION_LONG_CLICK)
            action("引用",AccessibilityNodeInfo.ACTION_CLICK)
            await("引用 · 凯尔希");await("取消")
            SystemClock.sleep(200)
            inst.uiAutomation.takeScreenshot()!!.let { shot ->
                File(inst.targetContext.getExternalFilesDir(null),"quote-preview-${skin.storageValue}.png").outputStream().use {shot.compress(Bitmap.CompressFormat.PNG,100,it)};shot.recycle()
            }
            assertNotNull(quote)
            action("取消",AccessibilityNodeInfo.ACTION_CLICK)
            SystemClock.sleep(250);assertNull(quote);assertEquals("好的，马上就来。",input)
            action("先坐一会儿，茶还热着。",AccessibilityNodeInfo.ACTION_LONG_CLICK)
            action("引用",AccessibilityNodeInfo.ACTION_CLICK)
            await("取消")
            // Submit through the real button by its accessibility description.
            fun send(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if(node==null)return null
                if(node.contentDescription?.toString()in listOf("发送","发送通讯"))return node
                for(i in 0 until node.childCount)send(node.getChild(i))?.let{return it}
                return null
            }
            var button=send(inst.uiAutomation.rootInActiveWindow);assertNotNull(button)
            while(button!=null&&!button.isClickable)button=button.parent
            assertTrue(button!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("引用 · 凯尔希")
            SystemClock.sleep(600)
            assertEquals(2,rows.size);assertNull(quote);assertEquals("好的，马上就来。",rows.last().content)
            scenario.onActivity { activity ->
                (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(activity.window.decorView.windowToken,0)
                activity.currentFocus?.clearFocus()
            }
            SystemClock.sleep(800)
            val image=inst.uiAutomation.takeScreenshot()!!
            File(inst.targetContext.getExternalFilesDir(null),"quote-chat-${skin.storageValue}.png").outputStream().use {image.compress(Bitmap.CompressFormat.PNG,100,it)}
            image.recycle()
        }} finally {inst.runOnMainSync {currentAppearanceSkin=prior}}
    }
}
