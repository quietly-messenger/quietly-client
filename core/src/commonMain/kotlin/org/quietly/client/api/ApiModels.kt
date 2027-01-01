package org.quietly.client.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.quietly.client.Quietly

// JSON shapes of PROTOCOL.md §7, §11, §12 and §13. Binary values are base64url
// strings here; the API layer decodes and length-checks them before anything
// else sees them. Field names follow what quietly-server actually accepts, which
// in two places wraps the spec's body in an object (see QuietlyApi).

@Serializable
data class PowParams(
    val v: String,
    val algorithm: String,
    val difficulty: Int,
    @SerialName("window_ms") val windowMs: Long,
)

@Serializable
data class Pow(
    @SerialName("timestamp_ms") val timestampMs: Long,
    val nonce: ULong,
)

@Serializable
data class PreKeyJson(val id: UInt, @SerialName("public_key") val publicKey: String)

@Serializable
data class SignedPreKeyJson(
    val id: UInt,
    @SerialName("public_key") val publicKey: String,
    val signature: String,
)

@Serializable
data class DeviceRegistrationJson(
    @SerialName("identity_key_dh") val identityKeyDh: String,
    @SerialName("identity_key_sig") val identityKeySig: String,
    @SerialName("identity_binding") val identityBinding: String,
    @SerialName("signed_prekey") val signedPreKey: SignedPreKeyJson,
    @SerialName("one_time_prekeys") val oneTimePreKeys: List<PreKeyJson>,
    @SerialName("delivery_token") val deliveryToken: String,
)

@Serializable
data class AccountRequest(
    val v: String = Quietly.PROTOCOL_VERSION,
    val username: String,
    val pow: Pow,
    val device: DeviceRegistrationJson,
)

@Serializable
data class AccountResponse(
    val v: String,
    @SerialName("user_id") val userId: String,
    @SerialName("device_id") val deviceId: Int,
    val username: String,
)

@Serializable
data class UserResponse(
    val v: String,
    @SerialName("user_id") val userId: String,
    val username: String,
    val devices: List<Int>,
)

@Serializable
data class BundleResponse(
    val v: String,
    @SerialName("user_id") val userId: String,
    @SerialName("device_id") val deviceId: Int,
    @SerialName("identity_key_dh") val identityKeyDh: String,
    @SerialName("identity_key_sig") val identityKeySig: String,
    @SerialName("identity_binding") val identityBinding: String,
    @SerialName("signed_prekey") val signedPreKey: SignedPreKeyJson,
    @SerialName("one_time_prekey") val oneTimePreKey: PreKeyJson? = null,
    @SerialName("delivery_token") val deliveryToken: String,
    @SerialName("one_time_prekeys_remaining") val oneTimePreKeysRemaining: Int = 0,
)

@Serializable
data class DeliveryTokenResponse(
    val v: String,
    @SerialName("user_id") val userId: String,
    @SerialName("device_id") val deviceId: Int,
    @SerialName("delivery_token") val deliveryToken: String,
)

@Serializable
data class PrekeysRequest(
    val v: String = Quietly.PROTOCOL_VERSION,
    @SerialName("one_time_prekeys") val oneTimePreKeys: List<PreKeyJson>,
)

@Serializable
data class PrekeysResponse(
    val v: String,
    @SerialName("one_time_prekeys_remaining") val oneTimePreKeysRemaining: Int,
)

@Serializable
data class SignedPrekeyRequest(
    val v: String = Quietly.PROTOCOL_VERSION,
    @SerialName("signed_prekey") val signedPreKey: SignedPreKeyJson,
)

@Serializable
data class Recipient(@SerialName("user_id") val userId: String, @SerialName("device_id") val deviceId: Int)

@Serializable
data class MessageSubmit(
    val v: String = Quietly.PROTOCOL_VERSION,
    val recipient: Recipient,
    val sealed: String,
)

@Serializable
data class MessageSubmitResponse(
    val v: String,
    val id: String,
    @SerialName("server_ts") val serverTs: Long,
)

@Serializable
data class Envelope(
    val v: String,
    val id: String,
    val recipient: Recipient,
    val sealed: String,
    @SerialName("server_ts") val serverTs: Long = 0,
    @SerialName("ttl_expires_at") val ttlExpiresAt: Long = 0,
)

@Serializable
data class MessagesResponse(
    val v: String,
    val messages: List<Envelope> = emptyList(),
    val remaining: Int = 0,
)

@Serializable
data class ErrorResponse(
    val v: String? = null,
    val code: String = "",
    val message: String = "",
)

@Serializable
data class WsFrame(
    val type: String,
    val v: String? = null,
    val envelope: Envelope? = null,
    @SerialName("one_time_prekeys_remaining") val oneTimePreKeysRemaining: Int? = null,
    val code: String? = null,
    val message: String? = null,
    val id: String? = null,
)
