package org.quietly.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import org.quietly.app.core.Answer
import org.quietly.app.core.DeviceItem
import org.quietly.app.core.Entry
import org.quietly.app.core.NewDevice
import org.quietly.app.core.Problem
import org.quietly.app.core.Registration
import org.quietly.app.core.RestoreOffer
import org.quietly.client.api.ApiException
import org.quietly.client.api.Server
import org.quietly.client.api.ServerUrl
import org.quietly.client.crypto.CodeKind
import org.quietly.client.crypto.RecoveryStatus
import org.quietly.client.db.SqlDatabase
import org.quietly.client.engine.Recovered
import org.quietly.client.engine.RecoveryRefused

/** The way in: a new account, or the old one on a new device. */
class RealEntry internal constructor(private val core: RealCore) : Entry {
    override val defaultServer: String get() = core.device.defaultServer

    private class Refused(val why: Problem) : Exception()

    private fun parse(address: String): ServerUrl {
        val text = address.trim().trimEnd('/')
        // An invite names only the host. In a release build no host may use plain HTTP.
        val plain = core.device.addressRule.allowsPlainHttp(text.removePrefix("[").substringBefore(']').let { if (text.startsWith('[')) it else it.substringBefore(':') })
        val url = if ("://" in text) text else if (plain) "http://$text" else "https://$text"
        return try {
            ServerUrl.parse(url, core.device.addressRule)
        } catch (e: IllegalArgumentException) {
            throw Refused(if (url.startsWith("http://", ignoreCase = true)) Problem.NOT_SECURE else Problem.OTHER)
        }
    }

    private suspend fun <T> at(address: String, f: suspend (Server) -> T): Answer<T> = withContext(Dispatchers.IO) {
        try {
            val url = parse(address)
            Server(url, core.device.httpEngine(url), core.now).use { Answer.Ok(f(it)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Refused) {
            Answer.No(e.why)
        } catch (e: RecoveryRefused) {
            Answer.No(if (e.status == RecoveryStatus.REPLACED) Problem.CODE_REPLACED else Problem.CODE_OTHER_USER)
        } catch (e: Exception) {
            Answer.No(core.problem(e))
        }
    }

    override suspend fun askServer(address: String): Answer<Registration> = at(address) {
        when (core.entrance.info(it).registration) {
            "open" -> Registration.OPEN
            "invite" -> Registration.INVITE
            else -> Registration.CLOSED
        }
    }

    override fun tidyCode(text: String) = Codes.tidy(text)
    override fun inviteOk(code: String) = core.entrance.codeOk(CodeKind.INVITE, code)
    override fun recoveryOk(code: String) = core.entrance.codeOk(CodeKind.RECOVERY, code)
    override fun readInvite(text: String) = Codes.invite(text)

    /** An account whose registration got no answer. Its keys exist only here, so a second try begins by asking about it. */
    private class Pending(val server: String, val username: String, val db: SqlDatabase)

    private var pending: Pending? = null

    private suspend fun begin(): SqlDatabase = withContext(core.lockThread) {
        core.appLock.abandon()
        core.appLock.begin()
    }

    private suspend fun abandon() = withContext(core.lockThread) { core.appLock.abandon() }

    override suspend fun register(server: String, username: String, invite: String?): Answer<Unit> = at(server) { s ->
        val p = pending
        pending = null
        if (p != null && p.server == s.url.origin && p.username == username && core.entrance.arrived(p.db, s)) return@at
        val db = begin()
        try {
            core.entrance.register(db, s, username, invite)
        } catch (e: ApiException) {
            abandon()
            throw e
        } catch (e: Exception) {
            pending = Pending(s.url.origin, username, db)
            throw e
        }
    }

    private class Offer(val server: String, val recovered: Recovered)

    private var offer: Offer? = null

    override suspend fun checkRecovery(server: String?, username: String?, code: String): Answer<RestoreOffer> {
        if (server == null || username == null) return Answer.No(Problem.OTHER)
        return at(server) { s ->
            val r = core.entrance.checkRecovery(s, username, code)
            offer = Offer(s.url.origin, r)
            RestoreOffer(r.linked.map { DeviceItem(it.id, null, main = false, thisOne = false, sinceMs = it.sinceMs) }, r.oldMain)
        }
    }

    override suspend fun restore(keep: Set<Int>) = comeBack { db, s, r -> core.entrance.restore(db, s, r, keep) }

    /** The server hears of the new keys from the open account, when the new code is safely stored behind the PIN. */
    override suspend fun restoreWithNewKeys() = comeBack { db, s, r -> core.entrance.reset(db, s, r) }

    private suspend fun comeBack(f: suspend (SqlDatabase, Server, Recovered) -> Unit): Answer<Unit> {
        val o = offer ?: return Answer.No(Problem.OTHER)
        return at(o.server) { s ->
            val db = begin()
            try {
                f(db, s, o.recovered)
                offer = null
            } catch (e: Exception) {
                abandon()
                throw e
            }
        }
    }

    override fun waitForLink(): Flow<NewDevice> = flowOf(NewDevice.Failed(Problem.OTHER))
    override suspend fun linkConfirm(same: Boolean) = Unit

    override suspend fun finish() = withContext(core.lockThread) {
        core.appLock.finishSetup()
        core.small.save()
        core.openSession()
    }
}
