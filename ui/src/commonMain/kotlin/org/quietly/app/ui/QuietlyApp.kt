package org.quietly.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.quietly.app.core.ChatItem

/** The whole window. [now] stands still in screenshots. */
@Composable
fun QuietlyApp(ui: AppUi, bars: Bars, gesture: BackGesture? = null, now: Long? = null) {
    val look = ui.look
    val dark = when (look.theme) {
        ThemeChoice.SYSTEM -> isSystemInDarkTheme()
        ThemeChoice.LIGHT -> false
        ThemeChoice.DARK -> true
    }
    val minute by produceState(momentOf(now ?: nowMs()), now) {
        while (now == null) {
            val ms = nowMs()
            value = momentOf(ms)
            delay(60_000 - ms % 60_000 + 50)
        }
    }
    QuietlyTheme(dark, look.scale, ui.strings) {
        PrivateKeyboard {
            BoxWithConstraints(Modifier.fillMaxSize().background(Q.c.bg)) {
                val wide = maxWidth >= Dimens.twoPaneFrom
                val three = maxWidth >= Dimens.threePaneFrom
                SideEffect { if (ui.wide != wide) ui.wide = wide }
                CompositionLocalProvider(LocalBars provides bars, LocalWide provides wide, LocalNow provides minute) {
                    val plain by ui.core.plainHttp.collectAsState()
                    Panes(ui, wide, three, gesture)
                    Overlays(ui)
                    ui.toast?.let { t ->
                        key(t) { ToastView(ui, t, Modifier.align(Alignment.BottomCenter)) }
                    }
                    if (plain) TestBuild(Modifier.align(Alignment.TopCenter).padding(top = if (bars.top > 14.dp) bars.top - 14.dp else 0.dp))
                }
            }
        }
    }
}

/** Only development builds can use plain HTTP, and then nobody should mistake them for the real app. */
@Composable
private fun TestBuild(modifier: Modifier) = Box(modifier.background(Color(0xFFB3261E), RoundedCornerShape(bottomStart = 6.dp, bottomEnd = 6.dp)).padding(horizontal = 8.dp)) {
    Txt(Q.s.testBuild, style = Q.t.time.copy(fontSize = 10.dp.fixedSp(), lineHeight = 14.dp.fixedSp()), color = Color.White, lines = 1)
}

@Composable
private fun Panes(ui: AppUi, wide: Boolean, three: Boolean, gesture: BackGesture?) {
    val pages = ui.stack.toList()
    val solo = pages.last().route.pane == Pane.SOLO
    if (!wide || solo) {
        PaneStack(pages, Modifier.fillMaxSize(), gesture.takeIf { !wide }) { Screen(ui, it) }
        return
    }
    val list = pages.filter { it.route.pane == Pane.LIST }
    val side = pages.filter { it.route.pane == Pane.SIDE }
    val middle = pages.filter { it.route.pane == Pane.CHAT || it.route.pane == Pane.SIDE && !three }
    Row(Modifier.fillMaxSize()) {
        PaneStack(list, Modifier.width(Dimens.listPane - 1.dp).fillMaxHeight()) { Screen(ui, it) }
        Box(Modifier.width(1.dp).fillMaxHeight().background(Q.c.line))
        if (middle.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxHeight().background(Q.c.canvas), Alignment.Center) {
                EmptyState(null, Q.s.pickChat("${ui.host.keyName}+N"), head = { Mark(64.dp) })
            }
        } else {
            PaneStack(middle, Modifier.weight(1f).fillMaxHeight()) { Screen(ui, it) }
        }
        if (three && side.isNotEmpty()) {
            Box(Modifier.width(1.dp).fillMaxHeight().background(Q.c.line))
            PaneStack(side, Modifier.width(Dimens.sidePane - 1.dp).fillMaxHeight()) { Screen(ui, it) }
        }
    }
}

@Composable
private fun Screen(ui: AppUi, page: Page) = when (page.route) {
    Route.Starting -> Box(Modifier.fillMaxSize().background(Q.c.bg))
    Route.Damaged -> DamagedScreen(ui)
    Route.Chats -> ChatsScreen(ui, page)
    Route.Requests -> RequestsScreen(ui, page)
    is Route.Search -> SearchScreen(ui, page)
    is Route.Add -> AddScreen(ui, page)
    Route.MyQr -> MyQrScreen(ui)
    Route.Settings -> SettingsScreen(ui)
    Route.Security -> SecurityScreen(ui)
    Route.Duress -> DuressScreen(ui)
    Route.Recovery -> RecoveryScreen(ui)
    Route.Notifications -> NotificationsScreen(ui)
    Route.Appearance -> AppearanceScreen(ui)
    Route.Devices -> DevicesScreen(ui)
    Route.LinkDevice -> LinkDeviceScreen(ui, page)
    is Route.Chat -> ChatScreen(ui, page)
    is Route.Profile -> ProfileScreen(ui, page)
    is Route.Verify -> VerifyScreen(ui, page)
    Route.Welcome -> WelcomeScreen(ui)
    is Route.Account -> AccountScreen(ui, page)
    Route.Have -> HaveScreen(ui)
    is Route.Restore -> RestoreScreen(ui, page)
    is Route.Lost -> LostScreen(ui, page)
    is Route.NewerCode -> NewerCodeScreen(ui, (page.route as Route.NewerCode).from)
    is Route.Keep -> KeepScreen(ui, page)
    Route.WaitForLink -> WaitForLinkScreen(ui, page)
    is Route.Making -> MakingScreen(page)
    is Route.Code -> CodeScreen(ui, page)
    Route.Lock -> LockScreen(ui, page)
    is Route.Pin -> PinScreen(ui, page)
    is Route.Phrase -> PhraseScreen(ui, page)
}

@Composable
private fun Overlays(ui: AppUi) {
    val overlay = ui.overlay ?: return
    key(overlay) {
        val motion = LocalMotion.current
        val shown = remember { MutableTransitionState(!motion).apply { targetState = true } }
        when (overlay) {
            is Overlay.Sheet -> {
                AnimatedVisibility(shown, enter = fadeIn(), exit = fadeOut()) { Scrim(Q.c.scrim, Q.s.close, ui::closeOverlay) }
                val enter = if (LocalWide.current) fadeIn() + scaleIn(Motion.default(), .95f) else slideInVertically(Motion.default()) { it * 6 / 10 } + fadeIn()
                AnimatedVisibility(shown, enter = enter, exit = fadeOut()) { SheetFrame(overlay.wide, overlay.content) }
            }
            is Overlay.Full -> AnimatedVisibility(shown, enter = fadeIn(), exit = fadeOut()) { Colors(PhotoColors, overlay.content) }
            is Overlay.Free -> AnimatedVisibility(shown, enter = fadeIn(), exit = fadeOut()) { overlay.content() }
        }
    }
}

/** Ukrainian and English layouts give different codes for the same key. */
private fun KeyEvent.isLetter(latin: Key, cyrillic: Char) =
    key == latin || (key.nativeKeyCode and 0xFFFF) == cyrillic.code || (key.nativeKeyCode and 0xFFFF) == cyrillic.uppercaseChar().code

/** The shortcuts of a computer. True if the key was used. */
fun AppUi.onKey(e: KeyEvent): Boolean {
    if (e.type != KeyEventType.KeyDown) return false
    val ctrl = e.isCtrlPressed || e.isMetaPressed
    val page = chat
    val state = page?.keep<ChatState?>("chat") { null }
    if (e.key == Key.Escape) {
        when {
            overlay != null -> closeOverlay()
            state?.find != null && page === top -> state.find = null
            state != null && page === top && (state.reply != null || state.editing != null) -> state.stopContext()
            else -> return back()
        }
        return true
    }
    if (top.route.pane == Pane.SOLO || overlay != null) return false
    fun run(f: () -> Unit): Boolean {
        f()
        return true
    }
    val item: ChatItem? = (page?.route as? Route.Chat)?.let { r -> core.chats.value?.firstOrNull { it.id == r.id } }
    return when {
        ctrl && e.isShiftPressed && e.isLetter(Key.F, 'а') -> run { state?.find = ChatState.Find("") }
        ctrl && e.isLetter(Key.F, 'а') -> run { if (top.route !is Route.Search) push(Route.Search()) }
        ctrl && e.isLetter(Key.L, 'д') -> run { core.lock.lockNow() }
        ctrl && e.isLetter(Key.N, 'т') -> run { if (top.route !is Route.Add) push(Route.Add()) }
        ctrl && e.isLetter(Key.U, 'г') -> run { if (item != null && state != null) if (item.canSendFiles) attach(item, state) else say(strings.photosWhenAccepted) }
        ctrl && (e.key == Key.Slash || e.key == Key.Period) -> run { shortcuts() }
        ctrl && e.isLetter(Key.V, 'м') -> {
            val picture = if (item != null && state != null) host.pictureFromClipboard() else null
            picture != null && run { if (item!!.canSendFiles) preview(item, listOf(picture), state!!) else say(strings.photosWhenAccepted) }
        }
        e.isAltPressed && (e.key == Key.DirectionUp || e.key == Key.DirectionDown) -> run {
            val all = core.chats.value.orEmpty().filter { !it.request }
            if (all.isNotEmpty()) {
                val i = all.indexOfFirst { it.id == (page?.route as? Route.Chat)?.id }
                push(Route.Chat(all[(i + if (e.key == Key.DirectionDown) 1 else -1).mod(all.size)].id))
            }
        }
        else -> false
    }
}
