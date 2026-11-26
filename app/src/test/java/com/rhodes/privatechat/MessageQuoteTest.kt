package com.rhodes.privatechat

import com.rhodes.privatechat.shared.model.*
import com.rhodes.privatechat.data.MessageExport
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class MessageQuoteTest {
    private val json=Json { ignoreUnknownKeys=true }
    private fun message(quote: String?=null)=ChatMessage(1,"session",senderName="我",content="写完就休息",isMe=true,quoteJson=quote)
    @Test fun oldMessagesRemainPlainAndMissingFieldDefaultsToNull() {
        val m=json.decodeFromString<ChatMessage>("""{"id":1,"sessionId":"s","senderName":"我","content":"原文","isMe":true}""")
        assertNull(m.quoteJson);assertEquals("原文",m.contextContent())
    }
    @Test fun malformedOrUnknownQuoteNeverBreaksBody() {
        for(raw in listOf("not json","{}","""{"version":2,"senderName":"a","text":"b"}""")) {
            assertNull(MessageQuote.parse(raw));assertEquals("写完就休息",message(raw).contextContent())
        }
    }
    @Test fun identityAndEscapingAndBoundsAreStable() {
        val q=MessageQuote(senderName="凯尔希",text="原话\n含\"引号\"")
        val m=message(q.encoded());val rendered=m.contextContent()
        assertTrue(rendered.contains("凯尔希"));assertTrue(rendered.endsWith("【用户本次输入】\n写完就休息"))
        assertTrue(message(q.copy(isUser=true).encoded()).contextContent().contains("用户自己"))
        assertEquals(2000,MessageQuote.parse(q.copy(text="长".repeat(3000)).encoded())!!.text.length)
    }
    @Test fun backupAndArchiveSerializationPreserveSnapshot() {
        val m=message(MessageQuote(senderName="阿米娅",text="去甲板吧").encoded())
        val backup=json.decodeFromString<MessageExport>(json.encodeToString(MessageExport.fromEntity(m))).toEntity()
        val archive=json.decodeFromString<ChatMessage>(json.encodeToString(m))
        assertEquals(m,backup);assertEquals(m,archive);assertEquals("写完就休息",m.content)
    }
}
