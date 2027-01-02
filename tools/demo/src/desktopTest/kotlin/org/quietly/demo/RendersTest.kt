package org.quietly.demo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.quietly.app.core.Answer
import org.quietly.app.core.Arrived
import org.quietly.app.core.Invite
import org.quietly.app.core.LinkOffer
import org.quietly.app.core.LockState
import org.quietly.app.core.Me
import org.quietly.app.core.Network
import org.quietly.app.core.NewDevice
import org.quietly.app.core.Pick
import org.quietly.app.core.PinKind
import org.quietly.app.core.Note
import org.quietly.app.core.MessageStatus
import org.quietly.app.core.Problem
import org.quietly.app.core.SearchKind
import org.quietly.app.core.Stage
import org.quietly.app.ui.*
import org.quietly.demo.resources.Res
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertTrue

/** Runs everything on the thread of the test, when the test says so. */
private class Queue : CoroutineDispatcher() {
    private val tasks = ConcurrentLinkedQueue<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        tasks += block
    }

    fun drain() {
        while (true) (tasks.poll() ?: return).run()
    }
}

/** One screen in one state, built without a window. */
class Shot(val phone: Boolean, val english: Boolean, val dark: Boolean, width: Int, height: Int, scale: TextScale) {
    private val queue = Queue()
    private val scope = CoroutineScope(SupervisorJob() + queue)
    val core = DemoCore(scope, phone, english, fast = true)
    private val host = object : Host {
        override val phone = this@Shot.phone
        override val canScan = phone
        override fun copy(text: String, secret: Boolean) = Unit
        override fun openLink(url: String) = Unit
        override suspend fun pick(source: PickSource) = emptyList<Pick>()
        override suspend fun scanQr(title: String): String? = null
    }
    private val look = Look(if (dark) ThemeChoice.DARK else ThemeChoice.LIGHT, scale, english)
    val ui = AppUi(core, host, look, scope, fresh = look)
    private val bars = if (phone) Bars(40.dp, 20.dp) else Bars()
    private val scene = ImageComposeScene(width, height, Density(1f), queue) {
        CompositionLocalProvider(LocalMotion provides false) { Box { QuietlyApp(ui, bars, now = DEMO_NOW) } }
    }
    private var time = 0L

    init {
        runBlocking { core.loadPictures() }
        ui.start()
        core.stage.value = Stage.Open(core.me)
        settle(3)
    }

    /** Waits for the answer of the made-up server, also on a busy machine. */
    fun answered() = settle(150)

    fun settle(frames: Int = 10) = repeat(frames) {
        queue.drain()
        Snapshot.sendApplyNotifications()
        queue.drain()
        scene.render(time)
        time += 16_000_000
        Thread.sleep(8)
    }

    /** Opens pages as the mockup does: a computer shows a chat next to every other page. */
    fun open(vararg routes: Route) {
        val chat = if (!phone && routes.none { it is Route.Chat || it.pane == Pane.SOLO }) arrayOf<Route>(Route.Chat("olena")) else emptyArray()
        ui.home((chat.toList() + routes))
        settle(4)
    }

    fun solo(route: Route) {
        ui.fresh(route)
        settle(4)
    }

    fun state(): ChatState = ui.chat!!.keep<ChatState>("chat") { error("no chat") }
    fun item(chat: String, id: String) = core.chats.value!!.first { it.id == chat } to state().conversation.messages.value.items.first { it.id == id }

    fun save(file: File) {
        settle()
        file.parentFile.mkdirs()
        file.writeBytes(scene.render(time).encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
        scope.cancel()
    }
}

/** The screens of the approved mockups under the names of their pictures. */
object Screens {
    private fun chat(id: String, find: String? = null) = Route.Chat(id, find = find)
    private fun pin(step: PinStep, first: Boolean = false, kind: PinKind? = null) = Route.Pin(step, first, kind, main = "111222") {}
    private fun phrase(step: PhraseStep, first: Boolean = false) = Route.Phrase(step, first) {}
    private val security = arrayOf<Route>(Route.Settings, Route.Security)

    private fun Shot.locked(state: LockState = LockState()) {
        core.lockState.value = state
        core.stage.value = Stage.Locked
        settle(4)
    }

    private fun Shot.pinState() = ui.top.keep<PinState>("pin") { error("no pin") }
    private fun <T> Shot.kept(key: String) = ui.top.keep<MutableState<T>>(key) { error("no $key") }
    private fun Shot.kept(key: String, text: String) = ui.top.keep<TextFieldState>(key) { error("no $key") }.set(text)

    private fun Shot.withChat(id: String, change: Chat.() -> Unit) {
        core.people.first { it.id == id }.change()
        core.publish()
    }

    private fun Shot.emptyHome(arrived: Arrived = Arrived.NEW) {
        core.people = mutableListOf()
        core.publish()
        core.me = Me("denys_p", "quietly.example", arrived, mainDevice = phone)
        core.stage.value = Stage.Open(core.me)
        settle(3)
    }

    private fun Shot.picks(vararg names: String) = names.map { n -> Pick("$n.webp", true) { take ->
        take(runBlocking { Res.readBytes("files/$n.webp") })
        true
    } }

    private fun Shot.preview(asFile: Boolean = false) {
        core.asFile = asFile
        open(chat("olena"))
        ui.preview(core.chats.value!!.first { it.id == "olena" }, picks("house", "stream", "lake"), state())
        settle(6)
    }

    private fun Shot.server(address: String) = kept("server", address)
    private fun Shot.field(key: String, text: String) {
        kept(key, text)
        settle(4)
    }

    private fun Shot.restore(name: String, code: String, go: Boolean) {
        solo(Route.Restore())
        field("name", name)
        field("code", code)
        if (go) {
            val p = runBlocking { core.entry.checkRecovery("quietly.example", name, code) } as Answer.No
            kept<String>("asked").value = name
            kept<Problem?>("problem").value = p.why
        }
    }

    private val both: Map<String, Shot.() -> Unit> = mapOf(
        "requests" to { open(Route.Requests) },
        "add-found" to { open(Route.Add("roman_h")); answered() },
        "settings" to { open(Route.Settings) },
        "security" to { open(*security) },
        "duress" to { open(*security, Route.Duress) },
        "devices" to { open(Route.Settings, Route.Devices) },
        "notif" to { open(Route.Settings, Route.Notifications) },
        "look" to { open(Route.Settings, Route.Appearance) },
        "welcome" to { solo(Route.Welcome) },
        "account" to { solo(Route.Account()) },
        "account-invite" to { solo(Route.Account()); server("family.example"); answered() },
        "have" to { solo(Route.Have) },
        "deskstart" to { solo(Route.WaitForLink); linking(false) },
        "deskstart-digits" to { solo(Route.WaitForLink); linking(true) },
        "lost" to { solo(Route.Lost(!phone, DemoCore.offer(!phone))) },
        "newer-code" to { solo(Route.NewerCode(if (phone) ResetFrom.NEW_DEVICE else ResetFrom.LINKED)) },
        "keep" to { solo(Route.Keep(!phone, DemoCore.offer(!phone))) },
        "code-show" to { solo(Route.Code(CodeStep.SHOW)) },
        "lock" to { locked() },
        "lock-wrong" to { locked(LockState(wrong = 1)); typeWrong() },
        "list-empty" to { emptyHome() },
    )

    private fun Shot.linking(digits: Boolean) {
        kept<NewDevice>("state").value =
            if (digits) NewDevice.Digits("482913", "denys_p") else NewDevice.Code(demoLinkQr, "")
    }

    private fun Shot.typeWrong() {
        pinState().fail(ui.strings.wrongPin)
        settle(2)
    }

    val onPhone: Map<String, Shot.() -> Unit> = both + mapOf(
        "list" to { open() },
        "chat-olena" to { open(chat("olena")) },
        "chat-maksym" to { open(chat("maksym")) },
        "chat-taras" to { open(chat("taras")) },
        "chat-iryna" to { open(chat("iryna")) },
        "chat-andrii" to { open(chat("andrii")) },
        "chat-sofia" to { open(chat("sofia")) },
        "chat-marko" to { open(chat("marko")) },
        "first" to { core.people += roman(); core.publish(); open(chat("roman")) },
        "actions-olena-m13" to { open(chat("olena")); settle(); item("olena", "m12").let { (c, m) -> ui.messageActions(c, m, state()) } },
        "delete-olena-m11" to { open(chat("olena")); item("olena", "m10").let { (_, m) -> ui.askDelete(m, state()) } },
        "details-olena-m11" to { open(chat("olena")); item("olena", "m10").let { (_, m) -> ui.showDetails(m, state()) } },
        "preview-olena" to { preview() },
        "photo-preview-file" to { preview(asFile = true) },
        "viewer-olena-m2-1" to { open(chat("olena")); item("olena", "m2").let { (c, m) -> ui.openViewer(c, m, m.photos[1], state()) } },
        "search-text" to { open(Route.Search(if (english) "server" else "сервер")) },
        "search-ph" to { open(Route.Search("", SearchKind.PHOTOS)) },
        "search-nothing" to { open(Route.Search(if (english) "piano" else "піаніно")) },
        "find" to { open(chat("maksym", find = if (english) "server" else "сервер")) },
        "profile-olena" to { open(chat("olena"), Route.Profile("olena")) },
        "verify-olena" to { open(chat("olena"), Route.Verify("olena")) },
        "add" to { open(Route.Add()) },
        "add-missing" to { open(Route.Add("nobody_here")); answered() },
        "myqr" to { open(Route.MyQr) },
        "lock-text" to { core.security.value = core.security.value.copy(pinKind = PinKind.TEXT); locked() },
        "lock-wait" to { locked(LockState(wrong = 4, waitUntil = elapsedMs() + 29_900)) },
        "lock-last" to { locked(LockState(wrong = 9)) },
        "lock-fingerprint" to { locked(LockState(fingerprintNow = true)) },
        "lock-typed" to { locked(); pinState().digits = "12345678" },
        "lock-inside-three" to { locked(LockState(wrong = 3, lockedAfterThree = true)) },
        "pin-new" to { open(*security, pin(PinStep.NEW)) },
        "pin-new-text" to { open(*security, pin(PinStep.NEW, kind = PinKind.TEXT)) },
        "pin-new-weak" to { open(*security, pin(PinStep.NEW)); pinState().fail(ui.strings.pinWeak) },
        "pin-repeat" to { open(*security, pin(PinStep.REPEAT)) },
        "pin-current" to { open(*security, pin(PinStep.CURRENT)) },
        "pin-link" to { open(*security, pin(PinStep.BEFORE_LINK)) },
        "pin-duress-new" to { open(*security, pin(PinStep.DURESS_NEW)) },
        "security" to { core.security.value = core.security.value.copy(countedInHardware = true); open(*security) },
        "security-soft" to { open(*security) },
        "security-wipe-off" to { core.security.value = core.security.value.copy(wipeAfterTen = false, fingerprint = true, codeSaved = false, countedInHardware = true); open(*security) },
        "duress-on" to { core.security.value = core.security.value.copy(duress = true, fingerprint = true); open(*security, Route.Duress) },
        "code-check" to { solo(Route.Code(CodeStep.SHOW)); ui.push(Route.Code(CodeStep.CHECK)) },
        "code-check-wrong" to {
            solo(Route.Code(CodeStep.SHOW)); ui.push(Route.Code(CodeStep.CHECK)); settle(3); field("third", "9HBD"); field("seventh", "6FS0")
            kept<List<Int>>("wrong").value = listOf(7)
        },
        "code-fresh" to { runBlocking { core.resetIdentity() }; solo(Route.Code(CodeStep.FRESH)) },
        "recover" to { open(*security, Route.Recovery) },
        "recover-newer" to { open(*security, Route.Recovery, Route.NewerCode(ResetFrom.SETTINGS)) },
        "recover-replace" to { open(*security, Route.Recovery); ui.ask(ui.strings.replaceAsk, ui.strings.replaceText, ui.strings.replace) {} },
        "restore" to { solo(Route.Restore()) },
        "restore-full" to { restore("denys_p", DemoCore.RECOVERY, false) },
        "restore-bad" to { restore("denys_p", DemoCore.RECOVERY.replace("J5N8", "J5H8"), false) },
        "restore-old" to { restore("denys_p", DemoCore.RECOVERY_2, true) },
        "restore-mis" to { restore("olena_k", DemoCore.RECOVERY, true) },
        "restore-no-user" to { restore("denis_p", DemoCore.RECOVERY, true) },
        "keep-one" to { solo(Route.Keep(false, DemoCore.offer(false))); kept<Set<Int>>("kept").value = setOf(2) },
        "account-link" to { solo(Route.Account(link = Invite("family.example", DemoCore.INVITE))); field("name", "denys_p") },
        "account-bad" to { solo(Route.Account()); server("family.example"); answered(); field("code", DemoCore.INVITE.replace("EJ0C", "EJ0D")) },
        "account-old" to {
            solo(Route.Account()); server("family.example"); answered(); field("code", DemoCore.INVITE_OLD)
            kept<String?>("rejected").value = DemoCore.INVITE_OLD
        },
        "account-closed" to { solo(Route.Account()); server("closed.example"); answered() },
        "account-taken" to { solo(Route.Account()); field("name", "olena_k"); kept<String?>("taken").value = "olena_k" },
        "account-no-server" to { solo(Route.Account()); server("nope.example"); answered() },
        "devices-two" to { core.linkComputer(); open(Route.Settings, Route.Devices) },
        "devices-remove" to { core.linkComputer(); open(Route.Settings, Route.Devices); ui.ask(ui.strings.removeDeviceAsk("openSUSE"), ui.strings.removeDeviceText, ui.strings.removeDevice) {} },
        "link" to { open(Route.Settings, Route.Devices, Route.LinkDevice) },
        "link-digits" to { open(Route.Settings, Route.Devices, Route.LinkDevice); kept<Linking>("state").value = Linking.Compare(LinkOffer("openSUSE", "482913")) },
        "link-bad" to { open(Route.Settings, Route.Devices, Route.LinkDevice); kept<Linking>("state").value = Linking.Refused },
        "notif-delivery" to { open(Route.Settings, Route.Notifications); ui.chooseDelivery(false) },
        "list-loading" to { open(); core.loading() },
        "list-offline" to { core.network.value = Network.OFFLINE; open() },
        "list-connecting" to { core.network.value = Network.CONNECTING; open() },
        "list-code-not-saved" to { core.recoveryLater(); open() },
        "list-device-linked" to { core.linkComputer(); open() },
        "list-restored" to { emptyHome(Arrived.RESTORED) },
        "list-kept" to { emptyHome(Arrived.RESTORED_WITH_DEVICES) },
        "chat-reply" to { open(chat("olena")); item("olena", "cond").let { (_, m) -> state().startReply(m) } },
        "chat-edit" to { open(chat("olena")); item("olena", "m10").let { (_, m) -> state().startEdit(m) } },
        "chat-offline" to { core.network.value = Network.OFFLINE; open(chat("olena")) },
        "chat-blocked" to { withChat("nazar") { blocked = true }; open(chat("nazar")) },
        "chat-menu" to { open(chat("olena")); ui.chatMenu(core.chats.value!!.first { it.id == "olena" }) },
        "chat-accepted" to {
            core.people += roman().apply {
                waiting = false
                messages[1].status = MessageStatus.DELIVERED
                messages += Msg("w1", DEMO_NOW + 60_000, false, note = Note.ACCEPTED)
            }
            core.publish()
            open(chat("roman"))
        },
        "chat-keys-anyway" to { open(chat("marko")); ui.askWriteAnyway(core.chats.value!!.first { it.id == "marko" }) },
        "chat-delete-other" to { open(chat("olena")); item("olena", "m13").let { (_, m) -> ui.askDelete(m, state()) } },
        "chat-clear" to { open(chat("olena")); ui.askClear(core.chats.value!!.first { it.id == "olena" }) },
        "chat-block" to { open(chat("olena"), Route.Profile("olena")); ui.askBlock(core.chats.value!!.first { it.id == "olena" }) },
        "making" to { solo(Route.Making(Work.REGISTER)) },
        "making-check" to { solo(Route.Making(Work.CHECK_CODE)) },
        "making-restore" to { solo(Route.Making(Work.RESTORE)) },
        "making-keys" to { solo(Route.Making(Work.NEW_KEYS)) },
        "making-link" to { solo(Route.Making(Work.LINK)) },
    )

    val onComputer: Map<String, Shot.() -> Unit> = both + mapOf(
        "chat" to { open() ; open(chat("olena")) },
        "chat-profile" to { open(chat("sofia"), Route.Profile("sofia")) },
        "chat-verify" to { open(chat("olena"), Route.Verify("olena")) },
        "chat-keys" to { open(chat("marko")) },
        "chat-first" to { core.people += roman(); core.publish(); open(chat("roman")) },
        "chat-request" to { open(chat("andrii")) },
        "chat-actions" to { open(chat("olena")); settle(); item("olena", "m12").let { (c, m) -> ui.messageActions(c, m, state()) } },
        "chat-delete" to { open(chat("olena")); item("olena", "m10").let { (_, m) -> ui.askDelete(m, state()) } },
        "chat-preview" to { preview() },
        "chat-viewer" to { open(chat("olena")); item("olena", "m2").let { (c, m) -> ui.openViewer(c, m, m.photos[1], state()) } },
        "find" to { open(chat("maksym", find = if (english) "server" else "сервер")) },
        "search" to { open(Route.Search(if (english) "server" else "сервер")) },
        "keys" to { open(chat("olena")); ui.shortcuts() },
        "restore-here" to { solo(Route.Restore(here = true)) },
        "phrase" to { solo(phrase(PhraseStep.START)) },
        "phrase-after-five" to { solo(phrase(PhraseStep.AFTER_FIVE)) },
        "phrase-new" to { solo(phrase(PhraseStep.NEW, first = true)) },
        "phrase-repeat" to { solo(phrase(PhraseStep.REPEAT, first = true)) },
        "phrase-duress" to { open(*security, phrase(PhraseStep.DURESS_NEW)) },
        "list-joined" to { emptyHome(Arrived.LINKED) },
        "pin-new" to { solo(pin(PinStep.NEW, first = true)) },
    )
}

class RendersTest {
    /** Draws every screen once. With -Prenders=folder it is done in both themes and languages and the pictures are kept, to be laid next to the mockups. */
    @Test
    fun everyScreenDraws() {
        val out = System.getProperty("renders")?.let(::File) ?: File("build/renders")
        val only = System.getProperty("only")?.split(',')
        val large = listOf("chat-olena", "list", "security", "duress", "code-show", "lock-wait", "account-old", "link-digits", "settings", "keep-one")
        val small = listOf("chat-olena", "lock", "pin-new", "duress", "code-show", "link-digits")
        var n = 0
        fun draw(folder: String, name: String, phone: Boolean, w: Int, h: Int, scale: TextScale, run: Shot.() -> Unit, variants: List<Pair<String, String>>) {
            if (only != null && only.none { it == name || it == folder || it == "$folder/$name" }) return
            for ((theme, lang) in variants) {
                val shot = Shot(phone, lang == "en", theme == "dark", w, h, scale)
                try {
                    shot.run()
                } catch (e: Exception) {
                    throw AssertionError("$folder/$name.$theme.$lang", e)
                }
                shot.save(File(out, "$folder/$name.$theme.$lang.png"))
                n++
            }
        }
        val kept = System.getProperty("renders") != null
        val all = listOf("light" to "uk", "dark" to "uk", "light" to "en").let { if (kept) it else it.take(1) }
        for ((name, run) in Screens.onPhone) draw("phone", name, true, 412, 892, TextScale.DEFAULT, run, all)
        for ((name, run) in Screens.onComputer) draw("desktop", name, false, 1240, 744, TextScale.DEFAULT, run, all)
        for (name in large) draw("phone200", name, true, 412, 892, TextScale.LARGEST, Screens.onPhone.getValue(name), all.take(1))
        for (name in small) draw("small", name, true, 360, 640, TextScale.DEFAULT, Screens.onPhone.getValue(name), all.take(1))
        assertTrue(n > 0)
    }
}
