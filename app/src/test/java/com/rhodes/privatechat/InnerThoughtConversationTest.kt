package com.rhodes.privatechat

import com.rhodes.privatechat.shared.model.*
import com.rhodes.privatechat.shared.network.AIService
import com.rhodes.privatechat.shared.settings.*
import com.rhodes.privatechat.viewmodel.shared.*
import com.russhwolf.settings.ObservableSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import java.lang.reflect.Proxy

/** Real loopback HTTP/serialization, deterministic model fixture, no external API or credentials. */
@OptIn(com.russhwolf.settings.ExperimentalSettingsApi::class)
class InnerThoughtConversationTest {
    @Test fun generationAndThreeFollowingRequestsCarryPrivateStateOverTheWire() = runBlocking {
        val thought = "我希望他能再陪我一会儿，却不好意思主动挽留。"
        val data = mutableMapOf<String, Any>("lmb" to 500)
        val backend = Proxy.newProxyInstance(ObservableSettings::class.java.classLoader,
            arrayOf(ObservableSettings::class.java, AtomicSettingsBatch::class.java)) { _, method, args ->
            val a = args.orEmpty()
            when {
                method.name == "commitSupportState" -> {
                    @Suppress("UNCHECKED_CAST") val strings = a[0] as Map<String, String>
                    @Suppress("UNCHECKED_CAST") val ints = a[1] as Map<String, Int>
                    data.putAll(strings); data.putAll(ints); true
                }
                method.name.startsWith("get") -> data[a[0]] ?: a.getOrNull(1)
                method.name.startsWith("put") -> { data[a[0] as String] = a[1]; null }
                method.name == "remove" -> { data.remove(a[0]); null }
                else -> null
            }
        } as ObservableSettings
        val settings = SettingsRepository(backend)
        val store = InnerThoughtStore(settings)
        val seen = CopyOnWriteArrayList<JsonObject>()
        val failure = AtomicReference<Throwable?>()
        val server = ServerSocket(0).apply { soTimeout = 15_000 }
        val worker = thread {
            try { repeat(4) { index ->
                server.accept().use { socket ->
                    socket.soTimeout = 10_000
                    val input = socket.getInputStream().buffered()
                    fun line(): String {
                        val buffer = java.io.ByteArrayOutputStream()
                        while (true) { val value = input.read(); if (value < 0 || value == 10) break; if (value != 13) buffer.write(value) }
                        return buffer.toString("UTF-8")
                    }
                    assertTrue(line().startsWith("POST "))
                    var length = 0
                    while (true) { val header = line(); if (header.isBlank()) break
                        if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                    }
                    val bytes = ByteArray(length); var read = 0
                    while (read < length) { val count = input.read(bytes, read, length - read); check(count > 0); read += count }
                    seen.add(Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject)
                    val responseText = if (index == 0) thought else listOf("那就再坐一会儿吧。", "工作今天还算顺利。", "嗯，安静坐一会儿也好。")[index - 1]
                    val body = buildJsonObject {
                        putJsonArray("choices") { addJsonObject { putJsonObject("message") { put("role", "assistant"); put("content", responseText) }; put("finish_reason", "stop") } }
                        putJsonObject("usage") { put("prompt_tokens", 50); put("completion_tokens", 10); put("total_tokens", 60) }
                    }.toString().toByteArray()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush()
                    }
                }
            } } catch (error: Throwable) { failure.set(error) }
        }
        try {
            // Reflection avoids exposing the shared module's implementation-only HttpClient in this test's compile API.
            val ai = AIService::class.java.getDeclaredConstructor().newInstance()
            val endpoint = "http://127.0.0.1:${server.localPort}/v1/chat/completions"
            val anchor = ChatMessage(5, "s", senderName = "阿米娅", type = "ai_json", content = "你要走了吗？", isMe = false)
            val read = InnerThoughtReader(settings, store).read("s", "amiya", anchor, 100,
                { listOf(AiMessage("system", InnerThoughtPrompts.SYSTEM), AiMessage("user", "角色阿米娅，刚问用户是否要走。")) }, { true },
                { messages, _ -> ai.chat("local-fixture", messages, "custom", "fixture-model", endpoint, requestType = "InnerThoughts").content })
            assertEquals(thought, read)
            val history = mutableListOf(AiMessage("assistant", anchor.content))
            for (user in listOf("那我再陪你一会儿", "今天工作怎么样", "先不说工作，坐一会儿吧")) {
                val request = mutableListOf(AiMessage("system", "自定义角色设定，不含占位符"))
                request.addAll(history)
                InnerThoughtContext.inject(request, InnerThoughtStore(settings).read("s"))
                request.add(AiMessage("user", user))
                val reply = ai.chat("local-fixture", request, "custom", "fixture-model", endpoint).content
                history.add(AiMessage("user", user)); history.add(AiMessage("assistant", reply))
            }
            worker.join(5_000); failure.get()?.let { throw AssertionError("Loopback fixture failed", it) }
            assertEquals(4, seen.size); assertEquals(400, settings.lmb)
            seen.drop(1).forEach { body ->
                val messages = body["messages"]!!.jsonArray.map { it.jsonObject }
                assertEquals(1, messages.count { it["content"]!!.jsonPrimitive.content.contains(thought) })
                assertTrue(messages.first()["content"]!!.jsonPrimitive.content.contains("愿望不是承诺"))
                assertFalse(messages.filter { it["role"]!!.jsonPrimitive.content == "assistant" }.any { it["content"]!!.jsonPrimitive.content.contains(thought) })
                assertTrue(messages[messages.lastIndex - 1]["content"]!!.jsonPrimitive.content.contains(thought))
            }
        } finally { server.close(); worker.join(1_000) }
    }
}
