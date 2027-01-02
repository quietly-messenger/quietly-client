package org.quietly.cli

import org.quietly.client.api.HttpEngines
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.quietly.client.api.AddressRule
import org.quietly.client.api.ApiException
import org.quietly.client.api.HttpsOnly
import org.quietly.client.api.QuietlyApi
import org.quietly.client.api.ServerUrl
import org.quietly.client.client.AppContent
import org.quietly.client.client.ClientEvent
import org.quietly.client.client.ClientException
import org.quietly.client.client.QuietlyClient
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.JnaQuietlyCrypto
import org.quietly.client.store.EncryptedProfileStore
import org.quietly.client.store.JvmProfileFile
import org.quietly.client.store.ProfileInUseException
import org.quietly.client.store.WrongPassphraseException
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

private const val USAGE = """Quietly command-line client

Usage:
  quietly register <username> --server https://host[:port] [--profile name] [--insecure-local]
  quietly chat [--profile name]
  quietly whoami [--profile name]
  quietly delete-profile [--profile name]

--insecure-local allows plain http:// to a server on this machine (development only).
The profile is stored encrypted under your passphrase in:
  ${'$'}XDG_DATA_HOME/quietly/<profile>.qstate (Linux) or ~/.quietly/<profile>.qstate
"""

private const val HELP = """Commands:
  /add <username>            add a contact (fetches and pins their keys)
  /to <username>             choose who plain lines are sent to
  /contacts                  list contacts and their devices
  /history [username]        show the conversation
  /verify <username>         show safety numbers to compare in person
  /verified <username> <dev> mark a device as verified after comparing
  /approve <username> <dev>  accept a contact's new keys or new device after checking
  /name <user-id> <username> name an unknown sender (checked with the server)
  /sync                      fetch queued messages now
  /help                      this list
  /quit                      lock the profile and exit
Anything else is sent to the chosen contact."""

/** The command line is a development tool. A plain HTTP profile exists only if --insecure-local created it. */
private val loopbackHttp = AddressRule { it in setOf("localhost", "127.0.0.1", "::1") }

fun main(args: Array<String>) {
    useUtf8Output()
    locateNativeLibrary()
    val opts = Args(args.toList())
    val code = try {
        when (opts.command) {
            "register" -> runBlocking { register(opts) }
            "chat" -> runBlocking { chat(opts) }
            "whoami" -> whoami(opts)
            "delete-profile" -> deleteProfile(opts)
            else -> {
                print(USAGE)
                if (opts.command == null || opts.command == "help") 0 else 2
            }
        }
    } catch (e: UsageException) {
        System.err.println("error: ${e.message}\n")
        System.err.print(USAGE)
        2
    }
    exitProcess(code)
}

private class UsageException(message: String) : Exception(message)

private class Args(raw: List<String>) {
    val command: String? = raw.firstOrNull()
    val positional = ArrayList<String>()
    val flags = HashMap<String, String?>()

    init {
        var i = 1
        while (i < raw.size) {
            val a = raw[i]
            when {
                a == "--insecure-local" -> flags[a] = null
                a.startsWith("--") -> {
                    if (i + 1 >= raw.size) throw UsageException("$a needs a value")
                    flags[a] = raw[++i]
                }
                else -> positional += a
            }
            i++
        }
    }

    val profile: String get() = flags["--profile"] ?: "default"
}

/** A POSIX/C locale makes the JVM print non-ASCII text as '?'; messages are UTF-8, so print UTF-8. */
private fun useUtf8Output() {
    val enc = System.getProperty("stdout.encoding") ?: return
    if (enc.equals("US-ASCII", true) || enc.equals("ANSI_X3.4-1968", true)) {
        System.setOut(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, Charsets.UTF_8))
        System.setErr(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.err), true, Charsets.UTF_8))
    }
}

/** Lets an installed distribution find libquietly_crypto in <install>/native without extra flags. */
private fun locateNativeLibrary() {
    if (System.getProperty("jna.library.path") != null || System.getProperty("quietly.crypto.library") != null) return
    val jar = File(QuietlyClient::class.java.protectionDomain.codeSource.location.toURI())
    val native = jar.parentFile?.parentFile?.resolve("native")
    if (native != null && native.isDirectory) System.setProperty("jna.library.path", native.absolutePath)
}

private fun readPassphrase(prompt: String): CharArray {
    val console = System.console()
    if (console != null) return console.readPassword(prompt) ?: CharArray(0)
    // No terminal (piped input): read one line, without echoing anything back.
    System.err.print(prompt)
    return readlnOrNull()?.toCharArray() ?: CharArray(0)
}

private fun storeFor(profile: String, crypto: JnaQuietlyCrypto) =
    EncryptedProfileStore(JvmProfileFile(JvmProfileFile.defaultPath(profile)), crypto)

private suspend fun register(opts: Args): Int {
    val username = opts.positional.singleOrNull() ?: throw UsageException("register needs exactly one username")
    val serverText = opts.flags["--server"] ?: throw UsageException("register needs --server")
    val server = try {
        ServerUrl.parse(serverText, if (opts.flags.containsKey("--insecure-local")) loopbackHttp else HttpsOnly)
    } catch (e: IllegalArgumentException) {
        throw UsageException(e.message ?: "bad server URL")
    }
    val crypto = JnaQuietlyCrypto.load()
    val store = storeFor(opts.profile, crypto)
    if (store.exists()) {
        System.err.println("profile '${opts.profile}' already exists at ${JvmProfileFile.defaultPath(opts.profile)}")
        return 1
    }
    val pass = readPassphrase("New passphrase (at least ${EncryptedProfileStore.MIN_PASSPHRASE} characters): ")
    val again = readPassphrase("Repeat passphrase: ")
    if (!pass.contentEquals(again)) {
        System.err.println("passphrases do not match")
        return 1
    }
    again.fill(' ')
    println("Generating keys and solving the proof of work...")
    return try {
        val client = QuietlyClient.register(crypto, QuietlyApi(server, crypto, HttpEngines.create()), store, username, pass)
        println("Registered ${client.username} on $server (device ${client.deviceId}).")
        println("Start chatting with: quietly chat${if (opts.profile != "default") " --profile ${opts.profile}" else ""}")
        client.shutdown()
        0
    } catch (e: Exception) {
        System.err.println("registration failed: ${describe(e)}")
        if (store.exists()) {
            System.err.println("The server may have created the account anyway; run quietly chat to finish it, or quietly delete-profile.")
        }
        1
    } finally {
        pass.fill(' ')
    }
}

private fun whoami(opts: Args): Int {
    val crypto = JnaQuietlyCrypto.load()
    val store = storeFor(opts.profile, crypto)
    if (!store.exists()) {
        System.err.println("no profile '${opts.profile}'; run quietly register first")
        return 1
    }
    val pass = readPassphrase("Passphrase: ")
    return try {
        val s = store.unlock(pass)
        println("${s.username} on ${s.server}, user id ${s.userId}, device ${s.deviceId}")
        0
    } catch (e: WrongPassphraseException) {
        System.err.println(e.message)
        1
    } catch (e: ProfileInUseException) {
        System.err.println(e.message)
        1
    } finally {
        pass.fill(' ')
        store.lock()
    }
}

private fun deleteProfile(opts: Args): Int {
    val path = JvmProfileFile.defaultPath(opts.profile)
    val store = storeFor(opts.profile, JnaQuietlyCrypto.load())
    if (!store.exists()) {
        System.err.println("no profile '${opts.profile}'")
        return 1
    }
    println("This deletes $path and every key in it. The account cannot be used again from this device.")
    print("Type the profile name (${opts.profile}) to confirm: ")
    if (readlnOrNull()?.trim() != opts.profile) {
        println("Not deleted.")
        return 1
    }
    return try {
        store.deleteProfile()
        println("Deleted.")
        0
    } catch (e: ProfileInUseException) {
        System.err.println(e.message)
        1
    }
}

private suspend fun chat(opts: Args): Int {
    val crypto = JnaQuietlyCrypto.load()
    val store = storeFor(opts.profile, crypto)
    if (!store.exists()) {
        System.err.println("no profile '${opts.profile}'; run quietly register first")
        return 1
    }
    val pass = readPassphrase("Passphrase: ")
    val client = try {
        val state = store.unlock(pass)
        val api = QuietlyApi(QuietlyClient.serverOf(state, loopbackHttp), crypto, HttpEngines.create())
        if (QuietlyClient.isRegistered(state)) {
            QuietlyClient.open(crypto, api, store, state)
        } else {
            println("Finishing an interrupted registration...")
            QuietlyClient.resumeRegistration(crypto, api, store, state)
        }
    } catch (e: WrongPassphraseException) {
        System.err.println(e.message)
        return 1
    } catch (e: ProfileInUseException) {
        System.err.println(e.message)
        return 1
    } catch (e: Exception) {
        System.err.println(describe(e))
        System.err.println("If the registration never completed, remove the profile with: quietly delete-profile")
        store.lock()
        return 1
    } finally {
        pass.fill(' ')
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    var target: String? = client.contacts().lastOrNull { it.username.isNotEmpty() }?.username
    scope.launch {
        client.events.collect { e -> println(render(client, e)) }
    }
    val sync = scope.launch {
        try {
            client.runSync()
        } catch (e: ClientException) {
            println("! ${e.message}")
        }
    }
    println("Signed in as ${client.username} on ${client.server}. Type /help for commands.")
    target?.let { println("Sending to $it.") }

    while (true) {
        val line = withContext(Dispatchers.IO) { readlnOrNull() } ?: break
        val text = line.trim()
        if (text.isEmpty()) continue
        try {
            if (!text.startsWith("/")) {
                val to = target ?: run {
                    println("! choose a contact first: /to <username>")
                    null
                } ?: continue
                client.sendText(to, text)
                continue
            }
            val parts = text.split(Regex("\\s+"))
            when (parts[0]) {
                "/quit", "/exit" -> break
                "/help" -> println(HELP)
                "/add" -> {
                    val c = client.addContact(parts.getOrNull(1) ?: throw ClientException("usage: /add <username>"))
                    target = c.username
                    println("Added ${c.username} (${c.devices.size} device(s)). Compare safety numbers with /verify ${c.username}.")
                }
                "/to" -> {
                    val name = parts.getOrNull(1) ?: throw ClientException("usage: /to <username>")
                    if (client.contacts().none { it.username == name.lowercase() }) throw ClientException("$name is not a contact; /add it first")
                    target = name.lowercase()
                    println("Sending to $target.")
                }
                "/contacts" -> client.contacts().forEach { c ->
                    val name = c.username.ifEmpty { "(unknown) ${c.userId}" }
                    val devs = c.devices.joinToString(", ") { d ->
                        "${d.deviceId}" + when {
                            d.revoked -> " removed"
                            d.pendingIkDh != null -> " KEYS CHANGED"
                            !d.approved -> " NEW, NOT APPROVED"
                            d.verified -> " verified"
                            else -> ""
                        }
                    }
                    println("  $name  [devices: $devs]")
                }
                "/history" -> {
                    val name = parts.getOrNull(1) ?: target ?: throw ClientException("usage: /history <username>")
                    val c = client.contacts().firstOrNull { it.username == name.lowercase() } ?: throw ClientException("$name is not a contact")
                    client.conversation(c.userId).forEach {
                        println(line(client, it.outgoing, c.userId, it.body, it.receivedAtMs, it.fromUnapprovedDevice))
                    }
                }
                "/verify" -> {
                    val name = parts.getOrNull(1) ?: target ?: throw ClientException("usage: /verify <username>")
                    val c = client.contacts().firstOrNull { it.username == name.lowercase() } ?: throw ClientException("$name is not a contact")
                    for (d in c.devices) println("  device ${d.deviceId}: ${client.safetyNumber(c.username, d.deviceId)}")
                    println("Compare these with ${c.username} in person or by a call, then run /verified ${c.username} <device>.")
                }
                "/verified" -> {
                    client.markVerified(parts.getOrNull(1) ?: "", parts.getOrNull(2)?.toIntOrNull() ?: -1)
                    println("Marked as verified.")
                }
                "/approve" -> {
                    client.approveKeyChange(parts.getOrNull(1) ?: "", parts.getOrNull(2)?.toIntOrNull() ?: -1)
                    println("New keys accepted. Compare safety numbers again with /verify.")
                }
                "/name" -> {
                    val c = client.nameUnknownContact(parts.getOrNull(1) ?: "", parts.getOrNull(2) ?: "")
                    println("This contact is ${c.username}.")
                }
                "/sync" -> println("Fetched ${client.syncBacklog()} message(s).")
                else -> println("! unknown command; /help lists them")
            }
        } catch (e: Exception) {
            println("! ${describe(e)}")
        }
    }
    // Stop syncing and wait until nothing is mid-save before locking the profile.
    sync.cancelAndJoin()
    client.shutdown()
    scope.cancel()
    return 0
}

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())

private fun line(client: QuietlyClient, outgoing: Boolean, peerUserId: String, body: String, atMs: Long, unapproved: Boolean = false): String {
    val who = if (outgoing) "you" else client.displayName(peerUserId) + if (unapproved) " (UNAPPROVED NEW DEVICE)" else ""
    // Continuation lines are indented, so a body cannot fake a line that looks like another sender.
    val text = AppContent.sanitizeForDisplay(body).replace("\t", "    ").lines().joinToString("\n        | ")
    return "[${timeFormat.format(Instant.ofEpochMilli(atMs))}] $who: $text"
}

private fun render(client: QuietlyClient, e: ClientEvent): String = when (e) {
    is ClientEvent.MessageReceived ->
        line(client, false, e.message.peerUserId, e.message.body, e.message.receivedAtMs, e.message.fromUnapprovedDevice)
    is ClientEvent.MessageSent -> if (e.failedDevices > 0) "  (delivered to ${e.deliveredTo} device(s), ${e.failedDevices} failed)" else "  (sent)"
    is ClientEvent.IdentityChanged ->
        "! ${e.username.ifEmpty { e.userId }} device ${e.deviceId} has NEW identity keys. This can mean a reinstall or an attack. " +
            "Check with them, then /approve ${e.username} ${e.deviceId}."
    is ClientEvent.NewDevice ->
        "! ${e.username.ifEmpty { e.userId }} has a NEW device ${e.deviceId}. Nothing is sent to it until you check with them " +
            "and run /approve ${e.username} ${e.deviceId}."
    is ClientEvent.UnknownSender -> "! first message from an account not in your contacts: ${e.userId} (name it with /name ${e.userId} <username>)"
    ClientEvent.UndecryptableMessage -> "! a message could not be decrypted and was dropped"
    is ClientEvent.PeerCouldNotDecrypt ->
        "! ${e.username.ifEmpty { e.userId }} could not read your recent messages (their app restarted); resend anything important"
    is ClientEvent.Connection -> if (e.online) "* online" else "* offline${e.error?.let { " ($it)" } ?: ""}"
    is ClientEvent.PreKeysReplenished -> "* uploaded ${e.uploaded} new one-time prekeys"
    ClientEvent.SignedPreKeyRotated -> "* rotated the signed prekey"
}

private fun describe(e: Exception): String = when (e) {
    is ApiException -> "${e.code}${if (e.message.isNotEmpty()) ": ${org.quietly.client.text.sanitizeForDisplay(e.message, keepNewlines = false)}" else ""}"
    is ClientException, is CryptoException, is IllegalArgumentException -> e.message ?: e.toString()
    else -> e.message ?: e::class.simpleName ?: "error"
}
