package org.quietly.client.api

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import org.quietly.client.Quietly
import org.quietly.client.crypto.Encoding

/** Bytes that travel as base64url without padding. */
object B64 : KSerializer<ByteArray> {
    override val descriptor = PrimitiveSerialDescriptor("org.quietly.B64", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: ByteArray) = encoder.encodeString(Encoding.b64url(value))
    override fun deserialize(decoder: Decoder): ByteArray = Encoding.fromB64url(decoder.decodeString())
}

typealias Bytes = @Serializable(with = B64::class) ByteArray

// Bodies of api/v2/HTTP.md in quietly-server, in its order.

@Serializable
class ServerInfo(
    val v: String,
    val registration: String,
    val pow: Pow,
    val limits: Limits = Limits(),
    @SerialName("vapid_key") val vapidKey: String? = null,
    @SerialName("server_time") val serverTime: Long = 0,
) {
    @Serializable
    class Pow(val challenge: Bytes, val bits: Int)

    @Serializable
    class Limits(
        @SerialName("intro_pow_bits") val introPowBits: Int = 18,
        @SerialName("att_max_bytes") val attachmentMaxBytes: Long = 100L * 1024 * 1024,
        @SerialName("att_part_bytes") val attachmentPartBytes: Int = 512 * 1024,
    )
}

@Serializable
class OneTimePrekeyJson(val id: Long, val key: Bytes)

@Serializable
class TokenHash(val hash: Bytes, val ver: Long? = null)

@Serializable
class NewAccount(
    val username: String,
    val pow: Pow,
    val invite: Bytes? = null,
    val aik: Bytes,
    val record: Bytes,
    val list: Bytes,
    @SerialName("list_sig") val listSignature: Bytes,
    val manifest: Bytes,
    @SerialName("manifest_sig") val manifestSignature: Bytes,
    @SerialName("one_time_prekeys") val oneTime: List<OneTimePrekeyJson>,
    @SerialName("intro_token") val introToken: Bytes,
    @SerialName("contact_token") val contactToken: TokenHash,
    val v: String = Quietly.PROTOCOL_VERSION,
) {
    @Serializable
    class Pow(val challenge: Bytes, val nonce: Long)
}

@Serializable
class ResetJson(val statement: Bytes, val sig: Bytes)

@Serializable
class IdentityJson(
    val v: String,
    @SerialName("user_id") val userId: String,
    val username: String,
    val aik: Bytes,
    val resets: List<ResetJson> = emptyList(),
    val list: Bytes,
    @SerialName("list_sig") val listSignature: Bytes,
    val records: List<Bytes> = emptyList(),
    @SerialName("intro_token") val introToken: Bytes? = null,
)

@Serializable
class BundleJson(
    val v: String,
    val manifest: Bytes,
    @SerialName("manifest_sig") val manifestSignature: Bytes,
    @SerialName("one_time_prekey") val oneTime: OneTimePrekeyJson? = null,
)

@Serializable
class DeviceListJson(
    val list: Bytes,
    @SerialName("list_sig") val listSignature: Bytes,
    val records: List<Bytes> = emptyList(),
    val v: String = Quietly.PROTOCOL_VERSION,
)

@Serializable
class PrekeysJson(
    val manifest: Bytes,
    @SerialName("manifest_sig") val manifestSignature: Bytes,
    @SerialName("one_time_prekeys") val oneTime: List<OneTimePrekeyJson>,
    val v: String = Quietly.PROTOCOL_VERSION,
)

@Serializable
class IntroTokenJson(val token: Bytes, val ver: Long, val v: String = Quietly.PROTOCOL_VERSION)

@Serializable
class ContactTokenJson(
    val hash: Bytes,
    val ver: Long,
    @SerialName("stop_previous") val stopPrevious: Boolean = false,
    val v: String = Quietly.PROTOCOL_VERSION,
)

@Serializable
class AccountState(
    val v: String,
    val username: String,
    @SerialName("intro_token_ver") val introTokenVersion: Long,
    @SerialName("contact_token_ver") val contactTokenVersion: Long,
    @SerialName("device_list_version") val listVersion: Long,
    @SerialName("start_counter") val startCounter: Long,
    @SerialName("push_active") val pushActive: Boolean = false,
    @SerialName("intro_token_hash") val introTokenHash: Bytes? = null,
    @SerialName("contact_token_hash") val contactTokenHash: Bytes? = null,
    @SerialName("manifest_id") val manifestId: Long? = null,
)

@Serializable
class RestoreJson(
    val list: Bytes,
    @SerialName("list_sig") val listSignature: Bytes,
    val record: Bytes? = null,
    val manifest: Bytes? = null,
    @SerialName("manifest_sig") val manifestSignature: Bytes? = null,
    @SerialName("one_time_prekeys") val oneTime: List<OneTimePrekeyJson>? = null,
    /** Of further devices that the server does not know. Only after it was set back. */
    val records: List<Bytes>? = null,
    /** The resets that the server does not know any more. Then [records] are those of all devices, and both tokens come along. */
    val resets: List<ResetJson>? = null,
    @SerialName("intro_token") val introToken: RestoredIntro? = null,
    @SerialName("contact_token") val contactToken: RestoredContact? = null,
    val v: String = Quietly.PROTOCOL_VERSION,
)

@Serializable
class RestoredIntro(val token: Bytes, val ver: Long)

@Serializable
class RestoredContact(val hash: Bytes, val ver: Long)

@Serializable
class ResetAccountJson(
    val reset: ResetJson,
    val list: Bytes,
    @SerialName("list_sig") val listSignature: Bytes,
    val record: Bytes,
    val manifest: Bytes,
    @SerialName("manifest_sig") val manifestSignature: Bytes,
    @SerialName("one_time_prekeys") val oneTime: List<OneTimePrekeyJson>,
    @SerialName("intro_token") val introToken: Bytes,
    @SerialName("contact_token") val contactToken: TokenHash,
    val v: String = Quietly.PROTOCOL_VERSION,
)

@Serializable
class ResetAnswer(
    val v: String,
    @SerialName("intro_token_ver") val introTokenVersion: Long,
    @SerialName("contact_token_ver") val contactTokenVersion: Long,
)

@Serializable
class DeleteAccountJson(val timestamp: Long, val sig: Bytes, val v: String = Quietly.PROTOCOL_VERSION)

@Serializable
class RecipientJson(@SerialName("user_id") val userId: String, @SerialName("device_id") val deviceId: Int)

@Serializable
class SubmitJson(
    val recipient: RecipientJson,
    val sealed: Bytes,
    val quiet: Boolean,
    val pow: Pow? = null,
    val v: String = Quietly.PROTOCOL_VERSION,
) {
    @Serializable
    class Pow(val ts: Long, val nonce: Long)
}

@Serializable
class SubmitAnswer(val v: String, val id: String, @SerialName("server_ts") val serverTs: Long)

@Serializable
class EnvelopeJson(
    val id: String,
    val tier: String = "contact",
    val quiet: Boolean = false,
    val sealed: Bytes,
    @SerialName("server_ts") val serverTs: Long,
)

@Serializable
class Gap(val id: Long, val contact: Long = 0, val intro: Long = 0, val since: Long = 0, val until: Long = 0)

@Serializable
class MessagesJson(val v: String, val remaining: Long = 0, val messages: List<EnvelopeJson> = emptyList(), val gap: Gap? = null)

@Serializable
class AckJson(val ids: List<String>, val gap: Long? = null, val v: String = Quietly.PROTOCOL_VERSION)

@Serializable
class WakeJson(val hash: Bytes?, val v: String = Quietly.PROTOCOL_VERSION)

@Serializable
class PushJson(
    val endpoint: String?,
    val p256dh: String? = null,
    val auth: String? = null,
    val activation: String? = null,
    val v: String = Quietly.PROTOCOL_VERSION,
)

@Serializable
class PushAnswer(val v: String, val active: Boolean = false)

@Serializable
class NewAttachment(
    val recipient: String,
    val size: Long,
    @SerialName("write_hash") val writeHash: Bytes,
    val v: String = Quietly.PROTOCOL_VERSION,
)

@Serializable
class AttachmentAnswer(val v: String, val id: Bytes, val parts: Int, @SerialName("part_bytes") val partBytes: Int, @SerialName("expires_at") val expiresAt: Long)

@Serializable
class PartsAnswer(val v: String, val size: Long, val parts: Int, val have: List<Int> = emptyList(), val complete: Boolean = false)

@Serializable
class SocketFrame(
    val type: String,
    val v: String? = null,
    val envelope: EnvelopeJson? = null,
    val code: String? = null,
    @SerialName("device_list_version") val listVersion: Long? = null,
)

@Serializable
internal class SocketAck(val ids: List<String>, val type: String = "ack")

@Serializable
class AccountDeleted(val timestamp: Long, val sig: Bytes, val resets: List<ResetJson> = emptyList())

@Serializable
class ErrorJson(val code: String = "", val message: String = "", @SerialName("account_deleted") val deleted: AccountDeleted? = null)
