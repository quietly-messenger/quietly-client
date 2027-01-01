package org.quietly.client.client

import org.quietly.client.store.StoredMessage

/** Things the UI should know about. Nothing here is attributed to a sender whose message did not authenticate. */
sealed interface ClientEvent {
    data class MessageReceived(val message: StoredMessage, val fromUsername: String?) : ClientEvent
    data class MessageSent(val message: StoredMessage, val deliveredTo: Int, val failedDevices: Int) : ClientEvent

    /** A contact's device now presents different identity keys; messaging that device waits for the user. */
    data class IdentityChanged(val username: String, val userId: String, val deviceId: Int) : ClientEvent

    /** The contact restarted and could not read some recent messages from this device; they may need resending. */
    data class PeerCouldNotDecrypt(val username: String, val userId: String) : ClientEvent

    /** A contact has a device you have not approved; nothing is sent to it until you do (audit C3). */
    data class NewDevice(val username: String, val userId: String, val deviceId: Int) : ClientEvent

    /** A first message from an account that is not in the contact list. */
    data class UnknownSender(val userId: String, val deviceId: Int) : ClientEvent

    /** A message arrived that could not be decrypted. Deliberately carries no sender (§10.4). */
    data object UndecryptableMessage : ClientEvent

    data class Connection(val online: Boolean, val error: String? = null) : ClientEvent
    data class PreKeysReplenished(val uploaded: Int, val remainingOnServer: Int) : ClientEvent
    data object SignedPreKeyRotated : ClientEvent
}

class ClientException(message: String) : Exception(message)
