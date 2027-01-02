package org.quietly.client.engine

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.quietly.client.api.Server
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.Encoding
import org.quietly.client.db.MessageRef

/** Message content (PROTOCOL.md §9): JSON inside the encryption. */
internal object Kind {
    const val TEXT = "text"
    const val MEDIA = "media"
    const val REACT = "react"
    const val EDIT = "edit"
    const val DEL = "del"
    const val RECEIPT = "rcpt"
    const val HELLO = "hello"
    const val IDENT = "ident"
    const val ACK = "ack"
    const val RESET = "reset"

    /** What a person wrote, and what wakes the other phone. */
    fun wakes(kind: String) = kind == TEXT || kind == MEDIA

    /** What the own devices get a copy of (§12.4). */
    fun copied(kind: String) = kind in setOf(TEXT, MEDIA, REACT, EDIT, DEL)

    /** What goes out again when a conversation moves to another session (§5.7). */
    fun repeats(kind: String) = kind in setOf(TEXT, MEDIA, EDIT, DEL, REACT, HELLO) || kind.startsWith("sync.")
}

internal object Limits {
    const val CONTENT_BYTES = 60_000
    const val TEXT_POINTS = 4000
    const val TEXT_BYTES = 11_000
    const val DEPTH = 8
    const val QUOTE = 80
    const val EMOJI_BYTES = 32
    const val EDITS = 10
    const val RECEIPT_IDS = 16
}

/** Counts code points, which is what the limits are given in. */
fun codePoints(text: String): Int = text.count { !it.isLowSurrogate() }

fun textFits(text: String) = codePoints(text) <= Limits.TEXT_POINTS && text.encodeToByteArray().size <= Limits.TEXT_BYTES

/** The first code points of [text], without cutting a pair in two. */
fun take(text: String, points: Int): String {
    var n = 0
    for ((i, c) in text.withIndex()) if (!c.isLowSurrogate() && n++ == points) return text.substring(0, i)
    return text
}

internal fun newId(crypto: Crypto) = Encoding.b64url(crypto.random(16))

private val ID = Regex("^[A-Za-z0-9_-]{22}$")

internal fun JsonObjectBuilder.ref(name: String, ref: MessageRef, quote: String? = null) = put(
    name,
    buildJsonObject {
        put("u", ref.sender)
        put("id", ref.id)
        if (quote != null) put("q", quote)
    },
)

/** Content that decrypted. Every read is checked, because a contact's app may be modified. */
internal class Incoming(private val json: JsonObject) {
    override fun toString() = json.toString()

    val type: String = text("t")?.takeIf { it.length <= 32 }.orEmpty()
    val id: String? = text("id")?.takeIf(ID::matches)
    val ts: Long = number("ts") ?: 0
    val recovery: Boolean get() = (json["rs"] as? JsonPrimitive)?.contentOrNull == "true"
    val show: Boolean get() = flag("show")
    fun flag(name: String): Boolean = (json[name] as? JsonPrimitive)?.contentOrNull == "true"

    /** What an own device sent to somebody: [name] with the id and time of this content (§12.4). */
    fun original(name: String): Incoming? = (json[name] as? JsonObject)?.let { Incoming(JsonObject(it + json.filterKeys { k -> k == "id" || k == "ts" })) }

    /** The sender's own list, and the list of ours that the sender used. */
    val ownList: String? get() = text("dl")
    val ourList: String? get() = text("pl")

    fun text(name: String): String? = (json[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
    fun number(name: String): Long? = (json[name] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
    fun isNull(name: String) = json[name] is JsonNull
    fun bytes(name: String, size: Int): ByteArray? = text(name)?.let {
        try {
            Encoding.fromB64url(it).takeIf { b -> b.size == size }
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    fun inner(name: String): Incoming? = (json[name] as? JsonObject)?.let(::Incoming)
    fun inners(name: String): List<Incoming> = (json[name] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::Incoming) }
    fun texts(name: String): List<String> = (json[name] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

    /** Points at a message by author and id. */
    fun ref(name: String): MessageRef? {
        val r = inner(name) ?: return null
        val user = r.text("u")?.takeIf(Encoding::isCanonicalUuid) ?: return null
        return MessageRef(user, r.id ?: return null)
    }

    companion object {
        private val JSON = Json { isLenient = false }

        /** One line of a list, kept until what it is about arrives. */
        fun of(type: String, id: String) = Incoming(buildJsonObject { put("t", type); put("ids", JsonArray(listOf(JsonPrimitive(id)))) })

        fun parse(content: ByteArray): Incoming? = if (content.size > Limits.CONTENT_BYTES) null else parseLarge(content)

        /** For what the main device gives a new one, which is longer than any message. */
        fun parseLarge(content: ByteArray): Incoming? {
            if (tooDeep(content)) return null
            return try {
                (JSON.parseToJsonElement(content.decodeToString(throwOnInvalidSequence = true)) as? JsonObject)?.let(::Incoming)
            } catch (e: SerializationException) {
                null
            } catch (e: CharacterCodingException) {
                null
            }
        }

        /** Before parsing, because a parser may run out of stack. */
        private fun tooDeep(content: ByteArray): Boolean {
            var depth = 0
            var string = false
            var escaped = false
            for (b in content) {
                val c = b.toInt().toChar()
                when {
                    escaped -> escaped = false
                    string -> if (c == '\\') escaped = true else if (c == '"') string = false
                    c == '"' -> string = true
                    c == '{' || c == '[' -> if (++depth > Limits.DEPTH) return true
                    c == '}' || c == ']' -> depth--
                }
            }
            return false
        }
    }
}

/** The body that is stored, with what depends on the receiving device. */
internal fun assemble(kind: String, id: String, ts: Long, body: String, ownList: String, theirList: String, recovery: Boolean): ByteArray {
    val fields = LinkedHashMap<String, JsonElement>()
    fields["t"] = JsonPrimitive(kind)
    fields["id"] = JsonPrimitive(id)
    fields["ts"] = JsonPrimitive(ts)
    fields["dl"] = JsonPrimitive(ownList)
    fields["pl"] = JsonPrimitive(theirList)
    if (recovery) fields["rs"] = JsonPrimitive(true)
    for ((k, v) in Server.JSON.parseToJsonElement(body) as JsonObject) if (k !in fields) fields[k] = v
    return JsonObject(fields).toString().encodeToByteArray()
}
