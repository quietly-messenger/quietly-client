package org.quietly.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.quietly.app.core.AppCore
import org.quietly.app.core.Invite
import org.quietly.app.core.PinKind
import org.quietly.app.core.Problem
import org.quietly.app.core.RestoreOffer
import org.quietly.app.core.SearchKind
import org.quietly.app.core.Stage

/** Where a screen stands when the window is wide enough for two or three columns. */
enum class Pane { LIST, CHAT, SIDE, SOLO }

sealed class Route(val pane: Pane) {
    data object Starting : Route(Pane.SOLO)
    data object Damaged : Route(Pane.SOLO)
    data object Chats : Route(Pane.LIST)
    data object Requests : Route(Pane.LIST)
    data class Search(val query: String = "", val kind: SearchKind = SearchKind.ALL) : Route(Pane.LIST)
    data class Add(val username: String = "") : Route(Pane.LIST)
    data object MyQr : Route(Pane.LIST)
    data object Settings : Route(Pane.LIST)
    data object Security : Route(Pane.LIST)
    data object Duress : Route(Pane.LIST)
    data object Recovery : Route(Pane.LIST)
    data object Notifications : Route(Pane.LIST)
    data object Appearance : Route(Pane.LIST)
    data object Devices : Route(Pane.LIST)
    data object LinkDevice : Route(Pane.LIST)

    data class Chat(val id: String, val at: String? = null, val find: String? = null) : Route(Pane.CHAT)
    data class Profile(val id: String) : Route(Pane.SIDE)
    data class Verify(val id: String) : Route(Pane.SIDE)

    data object Welcome : Route(Pane.SOLO)

    /** [invited]: the field for the code is there before the server has said that it wants one. */
    data class Account(val invited: Boolean = false, val link: Invite? = null) : Route(Pane.SOLO)
    data object Have : Route(Pane.SOLO)

    /** [here]: this linked computer becomes the main device. */
    data class Restore(val here: Boolean = false) : Route(Pane.SOLO)
    data class Lost(val here: Boolean, val offer: RestoreOffer) : Route(Pane.SOLO)
    /** Before every reset: with a code that was replaced it would lock the account for good (PROTOCOL.md §3.6). */
    data class NewerCode(val from: ResetFrom) : Route(Pane.SOLO)
    data class Keep(val here: Boolean, val offer: RestoreOffer) : Route(Pane.SOLO)
    data object WaitForLink : Route(Pane.SOLO)
    data class Making(val what: Work) : Route(Pane.SOLO)
    data class Code(val step: CodeStep) : Route(Pane.SOLO)
    data object Lock : Route(Pane.SOLO)

    /**
     * [then] gets what was entered. [previous] is the first of two entries, [main] the usual PIN that was asked for just
     * before a duress PIN. All of it lives in memory only, like every page.
     */
    class Pin(
        val step: PinStep,
        val first: Boolean = false,
        val kind: PinKind? = null,
        val previous: String = "",
        val main: String = "",
        val then: suspend (String) -> Unit,
    ) : Route(if (first) Pane.SOLO else Pane.LIST)

    class Phrase(val step: PhraseStep, val first: Boolean = false, val previous: String = "", val then: suspend (String) -> Unit) :
        Route(if (first || step == PhraseStep.START || step == PhraseStep.AFTER_FIVE) Pane.SOLO else Pane.LIST)
}

enum class Work { REGISTER, CHECK_CODE, RESTORE, NEW_KEYS, LINK }
enum class CodeStep { SHOW, FRESH, CHECK }
enum class ResetFrom { NEW_DEVICE, LINKED, SETTINGS }
enum class PinStep { NEW, REPEAT, CURRENT, BEFORE_LINK, DURESS_NEW, DURESS_REPEAT }
enum class PhraseStep { START, AFTER_FIVE, NEW, REPEAT, CURRENT, DURESS_NEW, DURESS_REPEAT }

/**
 * One screen on the back stack with everything typed into it. Kept in memory on purpose: Android's saved state would put
 * a PIN or a recovery code outside the app.
 */
@Stable
class Page(val route: Route) {
    val id: Long = ++lastId
    private val kept = HashMap<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    fun <T> keep(key: String, make: () -> T): T = kept.getOrPut(key) { make() } as T

    /** How far a back gesture had moved this page when it ended, so that the page leaves from there. */
    var pulled by mutableStateOf(0f)
    var pulledFromLeft by mutableStateOf(true)

    private companion object {
        var lastId = 0L
    }
}

sealed interface Overlay {
    class Sheet(val wide: Boolean = false, val content: @Composable () -> Unit) : Overlay

    /** Covers everything, such as a photo. */
    class Full(val content: @Composable () -> Unit) : Overlay

    /** Places itself. */
    class Free(val content: @Composable () -> Unit) : Overlay
}

class Toast(val text: String, val action: String? = null, val run: () -> Unit = {})

enum class ThemeChoice { SYSTEM, LIGHT, DARK }

data class Look(val theme: ThemeChoice = ThemeChoice.SYSTEM, val scale: TextScale = TextScale.DEFAULT, val english: Boolean = false)

/** What only the platform can do for the screens. */
interface Host {
    /** The phone has a camera, a gallery and a number pad; a computer has a keyboard, a mouse and windows. */
    val phone: Boolean
    val keyName: String get() = "Ctrl"
    fun saveLook(look: Look) {}
    fun copy(text: String, secret: Boolean = false)
    fun openLink(url: String)
    fun openNotificationSettings() {}
    fun buzz() {}
    /** Photos, a new photo or any file. Nothing chosen is an empty list. */
    suspend fun pick(source: PickSource): List<org.quietly.app.core.Pick>
    fun pictureFromClipboard(): org.quietly.app.core.Pick? = null
    /** Null if the user went back or there is no camera. */
    suspend fun scanQr(title: String): String?
    val canScan: Boolean
    suspend fun fingerprint(): Boolean = false

    /** Whether the system may stop the connection of this app in the background to save battery. */
    val restricted: Boolean get() = false
    fun askUnrestricted() {}
}

enum class PickSource { PHOTOS, CAMERA, FILE }

@Stable
class AppUi(
    val core: AppCore,
    val host: Host,
    look: Look,
    val scope: CoroutineScope,
    private val first: Route? = null,
    /** How it looks on a new installation, and after everything was erased. */
    private val fresh: Look = Look(),
) {
    val stack = mutableStateListOf(Page(first ?: Route.Starting))
    var overlay by mutableStateOf<Overlay?>(null)
        private set
    var toast by mutableStateOf<Toast?>(null)
        private set
    var look by mutableStateOf(look)
        private set
    var wide by mutableStateOf(false)
    val strings get() = if (look.english) english else ukrainian

    /** Opens first once the account does: the recovery code after a registration. */
    private var afterOpen: Route? = null

    /** An invite that opened the app from a link. */
    var invite: Invite? = null

    /** Also while the app is already open. Somebody with an account has no use for an invite. */
    fun openInvite(i: Invite) {
        if (top.route == Route.Welcome) push(Route.Account(link = i)) else if (core.stage.value !is Stage.Open) invite = i
    }

    private var resume: List<Route> = emptyList()
    private var toastEnd: Job? = null

    val top get() = stack.last()
    val chat: Page? get() = stack.lastOrNull { it.route is Route.Chat }

    fun start() = scope.launch {
        launch { core.failures.collect { say(explain(it)) } }
        core.stage.collect { stage ->
            if (stage !is Stage.Open) rememberChat()
            when (stage) {
                Stage.Starting -> reset(Route.Starting)
                Stage.Welcome -> {
                    resume = emptyList()
                    look = fresh
                    reset(Route.Welcome)
                }
                is Stage.NeedPassphrase -> reset(Route.Phrase(if (stage.afterWrongPins) PhraseStep.AFTER_FIVE else PhraseStep.START) {})
                Stage.Locked -> reset(Route.Lock)
                Stage.Damaged -> reset(Route.Damaged)
                is Stage.Open -> {
                    val next = afterOpen
                    afterOpen = null
                    if (next != null) reset(next) else home(resume)
                }
            }
        }
    }

    private fun rememberChat() {
        val open = (chat?.route as? Route.Chat) ?: return
        resume = listOf(Route.Chat(open.id))
    }

    fun home(more: List<Route> = emptyList()) {
        resume = emptyList()
        reset(Route.Chats, *more.toTypedArray())
    }

    private fun reset(vararg routes: Route) {
        closeOverlay()
        val pages = routes.map { Page(it) }
        stack.add(pages.first())
        stack.removeRange(0, stack.size - 1)
        pages.drop(1).forEach { stack.add(it) }
    }

    fun push(route: Route) {
        closeOverlay()
        if (route is Route.Chat) {
            // A conversation is open in one place. An older page of it would not hear of new messages.
            stack.removeAll { (it.route as? Route.Chat)?.id == route.id }
            if (wide) {
                stack.removeAll { it.route.pane == Pane.CHAT || it.route.pane == Pane.SIDE || it.route is Route.Add }
            } else if (route.at == null) {
                // From "New chat" or the search, back leads to the list and not through the form again.
                val i = stack.indexOfFirst { it.route is Route.Search || it.route is Route.Add || it.route == Route.Requests }
                if (i > 0) {
                    stack.add(Page(route))
                    stack.removeRange(i, stack.size - 1)
                    return
                }
            }
        }
        if (route is Route.Profile && stack.any { it.route is Route.Profile }) return closeSide()
        stack.add(Page(route))
    }

    fun closeSide() {
        stack.removeAll { it.route.pane == Pane.SIDE }
    }

    /** Puts another page in place of the top one. */
    fun swap(route: Route) = swap(Page(route))

    fun swap(page: Page) {
        closeOverlay()
        stack.add(page)
        stack.removeAt(stack.size - 2)
    }

    /** False if there is nothing to go back to, and the system may close the app. */
    val canGoBack: Boolean
        get() = overlay != null || previous() != null

    /** The page that "back" closes. An open chat stays where it is next to the list. */
    private fun previous(): Page? = when {
        stack.size < 2 || top.route is Route.Making -> null
        wide && top.route is Route.Chat -> stack.drop(1).lastOrNull { it.route.pane == Pane.LIST }
        else -> top
    }

    fun back(): Boolean {
        if (overlay != null) {
            closeOverlay()
            return true
        }
        stack.remove(previous() ?: return false)
        return true
    }

    /** The arrow above the list: with several panes it does not close what is open in another one. */
    fun backInList() {
        if (!wide) back() else stack.drop(1).lastOrNull { it.route.pane == Pane.LIST }?.let(stack::remove)
    }

    /** With a list next to the chat, nobody needs the page with the requests once it is empty. */
    suspend fun accept(chat: String) {
        core.acceptRequest(chat)
        if (wide && core.chats.value.orEmpty().none { it.request && it.id != chat }) stack.removeAll { it.route == Route.Requests }
    }

    /** Leaves a page that may no longer be on top. */
    fun close(page: Page) {
        if (stack.size > 1) stack.remove(page)
    }

    fun show(o: Overlay) {
        lifted = null
        overlay = o
    }

    fun sheet(wide: Boolean = false, content: @Composable () -> Unit) = show(Overlay.Sheet(wide, content))

    /** The message that is drawn above the scrim at the moment instead of in its chat. */
    var lifted by mutableStateOf<String?>(null)

    fun closeOverlay() {
        overlay = null
        lifted = null
    }

    fun say(text: String, action: String? = null, run: () -> Unit = {}) {
        val t = Toast(text, action, run)
        toast = t
        toastEnd?.cancel()
        toastEnd = scope.launch {
            delay(if (action == null) 3_600 else 6_000)
            if (toast === t) toast = null
        }
    }

    fun closeToast() {
        toast = null
    }

    fun changeLook(change: Look.() -> Look) {
        look = look.change()
        host.saveLook(look)
    }

    fun explain(why: Problem): String = when (why) {
        Problem.NETWORK -> strings.failedNetwork
        Problem.LIMIT -> strings.failedLimit
        Problem.TAKEN -> strings.usernameTaken
        Problem.INVITE -> strings.inviteRejected
        Problem.CLOSED -> strings.registrationOff
        Problem.YOURSELF -> strings.thatIsYou
        Problem.VERSION -> strings.serverVersion
        Problem.NOT_SECURE -> strings.addressNotSecure
        Problem.CODE_REPLACED -> strings.codeReplaced
        Problem.NO_PUSH_APP -> strings.noPushApp
        Problem.CLOCK -> strings.clockWrong
        Problem.BAD_CODE -> strings.notQuietlyCode
        Problem.EXPIRED -> strings.linkExpired
        Problem.CODE_USED -> strings.linkUsed
        Problem.OTHER_SERVER -> strings.linkOtherServer
        Problem.TOO_MANY_DEVICES -> strings.tooManyDevices
        Problem.NOT_FOUND, Problem.CODE_OTHER_USER, Problem.OTHER -> strings.failed
    }

    /** After an account exists on this device: a passphrase on a computer, then the PIN, then [next]. */
    fun setUpLock(next: Route?) {
        fun pin() = fresh(
            Route.Pin(PinStep.NEW, first = true) {
                afterOpen = next
                core.entry.finish()
            },
        )
        if (host.phone) pin() else fresh(Route.Phrase(PhraseStep.NEW, first = true) { pin() })
    }

    /** Leaves nothing to go back to. */
    fun fresh(route: Route) = reset(route)

    companion object {
        val ukrainian = Strings(english = false)
        val english = Strings(english = true)
    }
}
