package org.quietly.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.quietly.app.core.ChatItem
import org.quietly.app.core.EditItem
import org.quietly.app.core.MessageItem
import org.quietly.app.core.MessageStatus
import org.quietly.app.core.PhotoState

// ---- building blocks ----

@Composable
fun SheetTitle(text: String) = Txt(text, Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 4.dp).semantics { heading() }, Q.t.h18.copy(lineHeight = Q.t.tiny.lineHeight))

@Composable
fun SheetText(text: String, top: Dp = 2.dp) =
    Txt(text, Modifier.padding(start = 20.dp, end = 20.dp, top = top, bottom = 10.dp), Q.t.small.copy(lineHeight = Q.t.bodyLoose.lineHeight), Q.c.ink2)

@Composable
fun SheetActions(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp), Arrangement.spacedBy(8.dp), content = content)

@Composable
private fun DetailLine(name: String, value: String) = Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 9.dp), Arrangement.spacedBy(16.dp)) {
    val style = Q.t.small.copy(lineHeight = Q.t.body.lineHeight)
    Txt(name, style = style, color = Q.c.ink2)
    Txt(value, Modifier.weight(1f), style, align = androidx.compose.ui.text.style.TextAlign.End)
}

/** A question with a dangerous, or at least serious, first answer. */
fun AppUi.ask(title: String, text: String, yes: String, danger: Boolean = true, run: suspend () -> Unit) = sheet {
    SheetTitle(title)
    SheetText(text)
    SheetActions {
        Button(yes, {
            closeOverlay()
            scope.launch { run() }
        }, look = if (danger) ButtonLook.DANGER else ButtonLook.PLAIN)
        Button(strings.cancel, ::closeOverlay, look = ButtonLook.GHOST)
    }
}

/** The dark layer behind a sheet. A tap on it closes. */
@Composable
fun Scrim(color: Color, label: String, onClose: () -> Unit) = Box(
    Modifier.fillMaxSize().background(color).pointerInput(Unit) { detectTapGestures { onClose() } }
        .semantics {
            contentDescription = label
            onClick { onClose(); true }
        },
)

@Composable
fun Popup(modifier: Modifier, radius: Dp = 16.dp, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(radius)
    Box(modifier.floating(shape).clip(shape).background(Q.c.menu).pointerInput(Unit) { detectTapGestures { } }) { content() }
}

// ---- menus and questions of a chat ----

fun AppUi.leaveChat(id: String) {
    stack.removeAll { (it.route as? Route.Chat)?.id == id || (it.route as? Route.Profile)?.id == id || (it.route as? Route.Verify)?.id == id }
}

fun AppUi.chatMenu(chat: ChatItem) = show(
    Overlay.Free {
        Box(Modifier.fillMaxSize()) {
            Scrim(Color.Transparent, strings.close, ::closeOverlay)
            Popup(Modifier.align(Alignment.TopEnd).padding(top = LocalBars.current.top + 52.dp, end = 8.dp).width(232.dp)) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    if (!chat.request) {
                        MenuItem(Icons.Person, strings.profile) { push(Route.Profile(chat.id)) }
                        MenuItem(if (chat.muted) Icons.Notifications else Icons.NotificationsOff, if (chat.muted) strings.unmute else strings.mute) {
                            closeOverlay()
                            scope.launch { core.setMuted(chat.id, !chat.muted) }
                        }
                    }
                    MenuItem(Icons.Delete, strings.clearChat) { askClear(chat) }
                }
            }
        }
    },
)

fun AppUi.askClear(chat: ChatItem) = ask(strings.clearChatAsk, strings.clearChatText, strings.clear) { core.clear(chat.id) }

fun AppUi.askBlock(chat: ChatItem) = ask(strings.blockAsk, strings.blockText, strings.block) {
    core.setBlocked(chat.id, true)
    closeSide()
}

fun AppUi.askWriteAnyway(chat: ChatItem) = ask(strings.writeAnywayAsk, strings.writeAnywayText, strings.writeAnyway, danger = false) { core.acceptNewKeys(chat.id) }

/** Shows the whole address first, because the text of a message can hide where it leads. */
fun AppUi.askLink(url: String) = sheet {
    SheetTitle(strings.linkWarning)
    SheetText(url)
    SheetActions {
        Button(strings.openLink, {
            closeOverlay()
            host.openLink(url)
        }, look = ButtonLook.PRIMARY)
        Button(strings.copy, {
            closeOverlay()
            host.copy(url)
            say(strings.copied)
        })
        Button(strings.cancel, ::closeOverlay, look = ButtonLook.GHOST)
    }
}

fun AppUi.emojiSheet(onPick: (String) -> Unit) = sheet { EmojiGrid { onPick(it); closeOverlay() } }

fun AppUi.askDelete(m: MessageItem, state: ChatState) = sheet {
    val both = m.mine && m.status != MessageStatus.FAILED && m.status != MessageStatus.WAITING
    SheetTitle(strings.deleteAsk)
    SheetText(if (both) strings.deleteOwnText else strings.deleteOtherText)
    SheetActions {
        if (both) {
            Button(strings.deleteForBoth, {
                closeOverlay()
                scope.launch { state.conversation.delete(m.id, forBoth = true) }
            }, look = ButtonLook.DANGER)
        }
        Button(strings.deleteForMe, {
            closeOverlay()
            scope.launch {
                state.conversation.delete(m.id, forBoth = false)
                say(strings.deletedForMe, strings.undo) { scope.launch { state.conversation.undoDelete(m.id) } }
            }
        })
        Button(strings.cancel, ::closeOverlay, look = ButtonLook.GHOST)
    }
}

fun AppUi.showDetails(m: MessageItem, state: ChatState) = sheet {
    val s = strings
    val now = LocalNow.current
    var edits by remember { mutableStateOf<List<EditItem>>(emptyList()) }
    if (m.editedAtMs != null) LaunchedEffect(m.id) { edits = state.conversation.edits(m.id) }
    SheetTitle(s.aboutMessage)
    DetailLine(s.written, s.dayAndTime(momentOf(m.atMs), now))
    if (m.mine) DetailLine(s.status, s.statusName(m.status))
    m.editedAtMs?.let { DetailLine(s.changed, momentOf(it).let { at -> if (at.epochDay == momentOf(m.atMs).epochDay) s.time(at) else s.dayAndTime(at, now) }) }
    for (e in edits) DetailLine(s.before, e.text)
    if (m.photos.isNotEmpty()) DetailLine(s.photo, (if (m.photos.size > 1) "${m.photos.size} × " else "") + s.standardQuality)
    SheetText(if (m.mine) s.detailsOwn else s.detailsOther, top = 12.dp)
}

// ---- actions for one message ----

fun AppUi.messageActions(chat: ChatItem, m: MessageItem, state: ChatState, at: Offset? = null) {
    val from = state.place(m.id) ?: return
    host.buzz()
    val ui = this
    show(Overlay.Free { ActionsOverlay(ui, chat, m, state, from, at) })
    if (host.phone) lifted = m.id
}

@Composable
private fun ActionsOverlay(ui: AppUi, chat: ChatItem, m: MessageItem, state: ChatState, from: Rect, at: Offset?) {
    val s = ui.strings
    var origin by remember { mutableStateOf<Offset?>(null) }
    var menuSize by remember { mutableStateOf(IntSize.Zero) }
    var rowSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val phone = ui.host.phone
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
        Scrim(if (phone) Q.c.scrim else Color.Transparent, s.close, ui::closeOverlay)
        val o = origin ?: Offset.Zero
        val box = from.translate(-o.x, -o.y)
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val ready = origin != null && menuSize != IntSize.Zero
        fun px(d: Dp) = with(density) { d.roundToPx() }
        val menuAt: IntOffset
        val rowAt: IntOffset
        if (phone) {
            val bubbleHeight = minOf(box.height.toInt(), h - menuSize.height - px(64.dp) - px(112.dp)).coerceAtLeast(px(40.dp))
            val y = box.top.toInt().coerceAtMost(h - menuSize.height - px(28.dp) - bubbleHeight).coerceAtLeast(px(104.dp))
            if (ready) {
                Box(
                    Modifier.offset { IntOffset(box.left.toInt(), y) }.size(with(density) { box.width.toDp() }, with(density) { bubbleHeight.toDp() }).clipToBounds()
                        .layout { child, c ->
                            val p = child.measure(c.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
                            layout(c.maxWidth, c.maxHeight) { p.place(0, 0) }
                        },
                ) { Bubble(ui.core, chat, m, with(density) { box.width.toDp() }, first = true, last = true, expanded = m.id in state.expanded) }
            }
            menuAt = IntOffset(if (m.mine) w - menuSize.width - px(12.dp) else px(12.dp), y + bubbleHeight + px(8.dp))
            rowAt = IntOffset(if (m.mine) w - rowSize.width - px(12.dp) else px(12.dp), y - px(64.dp))
        } else {
            val x = (if (at != null) box.left + at.x else box.right - menuSize.width).toInt()
            val y = (if (at != null) box.top + at.y else box.bottom).toInt()
            val top = y.coerceAtMost(h - menuSize.height - px(8.dp)).coerceAtLeast(px(68.dp))
            menuAt = IntOffset(x.coerceAtMost(w - menuSize.width - px(8.dp)).coerceAtLeast(px(8.dp)), top)
            rowAt = IntOffset(x.coerceAtMost(w - rowSize.width - px(8.dp)).coerceAtLeast(px(8.dp)), top - px(64.dp))
        }
        val hidden = Modifier.layout { p, c -> p.measure(c).let { layout(it.width, it.height) { if (ready) it.place(0, 0) } } }
        Popup(Modifier.offset { rowAt }.onSizeChanged { rowSize = it }.then(hidden), 18.dp) {
            val own = m.reactions.firstOrNull { it.mine }?.emoji
            Row(Modifier.padding(4.dp)) {
                fun react(e: String) {
                    ui.closeOverlay()
                    ui.host.buzz()
                    ui.scope.launch { state.conversation.react(m.id, e) }
                }
                for (e in Emoji.quick) {
                    Box(
                        Modifier.size(44.dp, 48.dp).clip(RoundedCornerShape(13.dp)).background(if (e == own) Q.c.yellow else Color.Transparent)
                            .clickableButton(e) { react(e) },
                        Alignment.Center,
                    ) { Txt(e, style = Q.t.body.copy(fontSize = 26.dp.fixedSp(), lineHeight = 32.dp.fixedSp()), lines = 1) }
                }
                IconButton(Icons.Add, s.moreEmoji, { ui.emojiSheet(::react) }, Modifier.size(44.dp, 48.dp), radius = 13.dp)
            }
        }
        Popup(Modifier.offset { menuAt }.width(232.dp).onSizeChanged { menuSize = it }.then(hidden)) {
            Column(Modifier.padding(vertical = 6.dp)) {
                if (chat.canWrite && m.plain) {
                    MenuItem(Icons.Reply, s.reply) {
                        ui.closeOverlay()
                        state.startReply(m)
                    }
                }
                if (m.plain && !m.text.isNullOrEmpty()) {
                    MenuItem(Icons.ContentCopy, s.copy) {
                        ui.closeOverlay()
                        ui.host.copy(m.text)
                        ui.say(s.copied)
                    }
                }
                if (chat.canWrite && m.photos.isEmpty() && m.canEdit(nowMs())) {
                    MenuItem(Icons.Edit, s.change) {
                        ui.closeOverlay()
                        state.startEdit(m)
                    }
                }
                if (m.photos.any { it.state == PhotoState.READY }) MenuItem(Icons.Download, s.savePhoto) { ui.savePhotos(m.photos) }
                if (m.file?.state == PhotoState.READY) {
                    MenuItem(Icons.Download, s.saveFile) {
                        ui.closeOverlay()
                        ui.scope.launch { if (ui.core.saveFile(m.file)) ui.say(s.saved) }
                    }
                }
                MenuItem(Icons.Info, s.details) { ui.showDetails(m, state) }
                MenuItem(Icons.Delete, s.delete, danger = true) { ui.askDelete(m, state) }
            }
        }
    }
}

// ---- the sheet and the short message at the bottom ----

@Composable
fun SheetFrame(wideSheet: Boolean, content: @Composable () -> Unit) {
    val wide = LocalWide.current
    val shape = if (wide) RoundedCornerShape(20.dp) else RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    BoxWithConstraints(Modifier.fillMaxSize(), if (wide) Alignment.Center else Alignment.BottomCenter) {
        Column(
            (if (wide) Modifier.padding(16.dp).width(if (wideSheet) 620.dp else 420.dp).floating(shape) else Modifier.fillMaxWidth())
                .heightIn(max = maxHeight * .88f).clip(shape).background(Q.c.menu).pointerInput(Unit) { detectTapGestures { } }
                .padding(top = if (wide) 16.dp else 8.dp, bottom = if (wide) 16.dp else LocalBars.current.bottom + 12.dp),
        ) {
            if (!wide) Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp, bottom = 8.dp).size(32.dp, 4.dp).background(Q.c.s2, RoundedCornerShape(2.dp)))
            Column(Modifier.verticalScroll(rememberScrollState())) { content() }
        }
    }
}

@Composable
fun ToastView(ui: AppUi, toast: Toast, modifier: Modifier) = Row(
    modifier.padding(start = 16.dp, end = 16.dp, bottom = LocalBars.current.bottom + 84.dp).widthIn(max = 480.dp).clip(RoundedCornerShape(14.dp)).background(Q.c.ink)
        .padding(horizontal = 16.dp, vertical = 12.dp),
    Arrangement.spacedBy(14.dp),
    Alignment.CenterVertically,
) {
    val style = Q.t.small.copy(lineHeight = Q.t.label.lineHeight)
    Txt(toast.text, Modifier.weight(1f, fill = false), style, Q.c.bg)
    if (toast.action != null) {
        Txt(
            toast.action,
            Modifier.clickableButton(toast.action) {
                ui.closeToast()
                toast.run()
            },
            style.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
            if (Q.c.dark) Color(0xFF725500) else Q.c.yellow,
        )
    }
}

fun AppUi.shortcuts() = sheet {
    SheetTitle(strings.shortcuts)
    Column(Modifier.padding(top = 6.dp)) {
        for ((keys, what) in strings.keys) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 9.dp), Arrangement.spacedBy(16.dp)) {
                val style = Q.t.small.copy(lineHeight = Q.t.body.lineHeight)
                Txt(what, Modifier.weight(1f), style)
                Txt(keys, style = style, color = Q.c.ink2)
            }
        }
    }
}

fun Modifier.dashed(color: Color, radius: Dp) = drawBehind {
    val w = 2.dp.toPx()
    drawRoundRect(color, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(radius.toPx()), Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))))
}
