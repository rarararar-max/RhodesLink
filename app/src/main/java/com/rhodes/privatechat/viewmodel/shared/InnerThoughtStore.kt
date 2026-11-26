package com.rhodes.privatechat.viewmodel.shared

import com.rhodes.privatechat.shared.model.*
import com.rhodes.privatechat.shared.settings.SettingsRepository
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap

/** Bounded private state, deliberately separate from shared/long-term memories and turn cards. */
class InnerThoughtStore(private val settings: SettingsRepository) {
    companion object { private val locks = ConcurrentHashMap<String, Mutex>() }
    private val json = Json { ignoreUnknownKeys = true }
    fun lock(sessionId: String) = locks.getOrPut(sessionId) { Mutex() }
    fun read(sessionId: String): InnerThoughtSnapshot? = runCatching {
        json.decodeFromString<InnerThoughtSnapshot>(settings.getString("inner_thought_$sessionId", ""))
    }.getOrNull()
    fun token(sessionId: String) = settings.getLong("inner_thought_epoch_$sessionId", 0L)
    fun clear(sessionId: String) {
        settings.putLong("inner_thought_epoch_$sessionId", token(sessionId) + 1)
        settings.remove("inner_thought_$sessionId")
    }
    fun invalidateFrom(sessionId: String, changedMessageId: Long) {
        settings.putLong("inner_thought_epoch_$sessionId", token(sessionId) + 1)
        if ((read(sessionId)?.anchorId ?: Long.MAX_VALUE) >= changedMessageId) settings.remove("inner_thought_$sessionId")
    }
    fun purchase(snapshot: InnerThoughtSnapshot, price: Int): Boolean {
        require(snapshot.text.isNotBlank() && snapshot.text.length <= InnerThoughtContext.MAX_TEXT)
        return settings.commitInnerThoughtPurchase(snapshot.sessionId, json.encodeToString(snapshot), price)
    }
    fun save(snapshot: InnerThoughtSnapshot) {
        require(snapshot.text.isNotBlank() && snapshot.text.length <= InnerThoughtContext.MAX_TEXT)
        settings.putString("inner_thought_${snapshot.sessionId}", json.encodeToString(snapshot))
        check(read(snapshot.sessionId) == snapshot) { "心声保存失败" }
    }
    fun restore(sessionId: String, snapshot: InnerThoughtSnapshot?) {
        clear(sessionId)
        if (snapshot != null && snapshot.sessionId == sessionId) save(snapshot)
    }
}
