package com.rhodes.privatechat.viewmodel.shared

import com.rhodes.privatechat.shared.model.*
import com.rhodes.privatechat.shared.settings.SettingsRepository
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Testable purchase boundary. The caller owns the per-session mutex across capture and commit. */
class InnerThoughtReader(private val settings: SettingsRepository, private val store: InnerThoughtStore) {
    suspend fun read(sessionId: String, operatorId: String, anchor: ChatMessage, price: Int,
        request: suspend () -> List<AiMessage>,
        stillCurrent: suspend () -> Boolean,
        generate: suspend (List<AiMessage>, Int) -> String,
    ): String {
        val previous = store.read(sessionId)
        if (InnerThoughtContext.valid(previous, sessionId, operatorId, anchor, 0L)) return previous!!.text
        check(settings.lmb >= price) { "余额不足" }
        val messages = request()
        var text: String? = null
        repeat(2) { attempt ->
            if (text != null) return@repeat
            val batch = if (attempt == 0) messages else messages + AiMessage("user", InnerThoughtPrompts.REQUEST)
            text = withTimeoutOrNull(45_000) { generate(batch, attempt) }?.let(InnerThoughtPrompts::clean)
        }
        val clean = text ?: error("模型超时或返回内容异常，本次未扣费")
        check(stillCurrent()) { "聊天进度已变化，请重新读取，本次未扣费" }
        currentCoroutineContext().ensureActive()
        val snapshot = InnerThoughtSnapshot(sessionId, operatorId, anchor.id, anchor.content, System.currentTimeMillis(), clean)
        check(store.purchase(snapshot, price)) { "心声未能保存或余额不足，本次未扣费" }
        return clean
    }
}
