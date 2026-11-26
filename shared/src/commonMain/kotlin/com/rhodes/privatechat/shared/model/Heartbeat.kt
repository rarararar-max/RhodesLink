package com.rhodes.privatechat.shared.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.*

/** Optional presentation metadata must never invalidate an otherwise readable reply. */
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
object HeartbeatLevelSerializer : KSerializer<Int?> {
    override val descriptor: SerialDescriptor = Int.serializer().nullable.descriptor
    override fun deserialize(decoder: Decoder): Int? =
        if (decoder is JsonDecoder) HeartbeatRules.parse((decoder.decodeJsonElement() as? JsonPrimitive)?.content)
        else decoder.decodeNullableSerializableValue(Int.serializer())?.takeIf { it in 1..5 }
    override fun serialize(encoder: Encoder, value: Int?) =
        encoder.encodeNullableSerializableValue(Int.serializer(), value?.takeIf { it in 1..5 })
}

data class HeartbeatReading(val level: Int, val updatedAt: Long, val messageId: Long, val carriedForward: Boolean = false)

object HeartbeatRules {
    const val FRESH_MS = 30L * 60 * 1000
    private val json = Json { ignoreUnknownKeys = true }
    fun parse(raw: String?): Int? {
        val text = raw?.trim()?.removeSuffix("级")?.trim() ?: return null
        return text.takeIf { it.length == 1 }?.firstOrNull()?.let { c ->
            when (c) { in '1'..'5' -> c - '0'; in '１'..'５' -> c - '０'; else -> null }
        }
    }
    fun fromJson(raw: String): Int? = runCatching {
        val root = json.parseToJsonElement(raw) as? JsonObject
        val segments = root?.get("segments") as? JsonArray
        val fullyRecalled = !segments.isNullOrEmpty() && segments.all {
            ((it as? JsonObject)?.get("recalled") as? JsonPrimitive)?.content == "true"
        }
        if (fullyRecalled) null else parse((root?.get("heartbeat_level") as? JsonPrimitive)?.content)
    }.getOrNull()

    // Derive from committed messages: retry/deletion/archive restore follow the same source of truth.
    // No schema changes, no extra fields in legacy strict-decoded turn-state settings.
    fun latest(messages: List<ChatMessage>, sessionId: String, restartAt: Long): HeartbeatReading? {
        val candidates = messages.asSequence().filter { it.sessionId == sessionId && !it.isMe && it.type == "ai_json" && it.timestamp >= restartAt }
            .sortedWith(compareByDescending<ChatMessage> { it.timestamp }.thenByDescending { it.id })
            .take(20).toList()
        return candidates.mapIndexedNotNull { index, message ->
                fromJson(message.content)?.let { HeartbeatReading(it, message.timestamp, message.id, carriedForward = index > 0) }
            }.firstOrNull()
    }

    fun isFresh(reading: HeartbeatReading?, now: Long): Boolean =
        reading != null && now - reading.updatedAt in 0..FRESH_MS
}
