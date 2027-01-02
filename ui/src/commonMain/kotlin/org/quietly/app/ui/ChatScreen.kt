package org.quietly.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.quietly.app.core.ChatItem
import org.quietly.app.core.Conversation
import org.quietly.app.core.MessageItem
import org.quietly.app.core.MessageStatus
import org.quietly.app.core.Messages
import org.quietly.app.core.Note
import kotlin.math.roundToInt

/** One line of the message list, newest first because the list is drawn from the bottom up. */
sealed interface Line {
    val key: String

    data class Message(val m: MessageItem, val first: Boolean, val last: Boolean) : Line {
        override val key get() = "m" + m.id
    }
    data class Day(val at: Moment) : Line {
        override val key get() = "d" + at.epochDay
    }
    data object New : Line {
        override val key = "new"
    }
}

/** Puts messages into groups: the same person within three minutes, with nothing in between. */
fun linesOf(messages: Messages): List<Line> {
    val items = messages.items
    val out = ArrayList<Line>(items.size + 8)
    fun near(a: MessageItem?, b: MessageItem?) = a != null && b != null && a.note == null && b.note == null && a.mine == b.mine &&
        b.atMs - a.atMs in -Dimens.GROUP_MS..Dimens.GROUP_MS && momentOf(a.atMs).epochDay == momentOf(b.atMs).epochDay
    var day = Long.MIN_VALUE
    for ((i, m) in items.withIndex()) {
        val at = momentOf(m.atMs)
        if (at.epochDay != day) {
            out += Line.Day(at)
            day = at.epochDay
        }
        val newHere = m.id == messages.firstNew
        if (newHere) out += Line.New
        val next = items.getOrNull(i + 1)
        out += Line.Message(
            m,
            first = newHere || !near(items.getOrNull(i - 1), m),
            last = m.reactions.isNotEmpty() || next?.id == messages.firstNew && next != null || !near(m, next),
        )
    }
    out.reverse()
    return out
}

/** Everything a chat page remembers while it is on the stack. */
@Stable
class ChatState(val conversation: Conversation, draft: String) {
    val field = TextFieldState(draft)
    val list = LazyListState()
    var reply by mutableStateOf<MessageItem?>(null)
    var editing by mutableStateOf<MessageItem?>(null)
    var beforeEdit = ""
    var find by mutableStateOf<Find?>(null)
    var highlighted by mutableStateOf<String?>(null)
    var dropping by mutableStateOf(false)
    val expanded = mutableStateListOf<String>()
    val places = HashMap<String, LayoutCoordinates>()
    var placed = false

    /** Messages sent from here appear with a small movement. */
    val openedAt = mutableStateOf<String?>(null)

    class Find(query: String) {
        val field = TextFieldState(query)
        var hits by mutableStateOf<List<String>>(emptyList())
        var at by mutableStateOf(0)
    }

    fun place(id: String): Rect? = places[id]?.takeIf { it.isAttached }?.boundsInWindow()
}

@Composable
fun ChatScreen(ui: AppUi, page: Page) {
    val route = page.route as Route.Chat
    val chats by ui.core.chats.collectAsState()
    val chat = chats?.firstOrNull { it.id == route.id }
    if (chat == null) {
        Box(Modifier.fillMaxSize().background(Q.c.canvas))
        return
    }
    val state = page.keep("chat") {
        ChatState(ui.core.conversation(route.id), chat.draft.orEmpty()).also { if (route.find != null) it.find = ChatState.Find(route.find) }
    }
    val messages by state.conversation.messages.collectAsState()
    val network by ui.core.network.collectAsState()
    KeepDraft(state)
    FindInChat(state, route)
    Column(Modifier.fillMaxSize().background(Q.c.canvas)) {
        val find = state.find
        if (find != null) {
            Column(Modifier.background(Q.c.bg)) {
                SearchField(find.field, Q.s.searchInChat, Q.s.closeSearch, { state.find = null }, rememberFocus(route.find == null), onEnter = { state.stepBy(-1, ui) })
                Box(Modifier.fillMaxWidth().height(1.dp).background(Q.c.line))
            }
        } else {
            ChatBar(ui, chat, state)
        }
        if (!LocalWide.current) NetworkStrip(network)
        Box(Modifier.weight(1f).fileDrop({ state.dropping = it }) { if (chat.canSendFiles) ui.preview(chat, it, state) else ui.say(ui.strings.photosWhenAccepted) }) {
            MessageList(ui, chat, state, messages, route)
            if (state.dropping) DropHere()
        }
        Composer(ui, chat, state)
    }
}

val ChatItem.canSendFiles get() = !waiting && !request && !blocked && !stopped

@Composable
private fun KeepDraft(state: ChatState) {
    val save = { if (state.editing == null) state.conversation.saveDraft(state.field.text.toString()) }
    LaunchedEffect(state) {
        snapshotFlow { state.field.text.toString() }.distinctUntilChanged().collectLatest {
            delay(800) // not on every key
            save()
        }
    }
    DisposableEffect(state) { onDispose { save() } }
}

@Composable
private fun FindInChat(state: ChatState, route: Route.Chat) {
    val find = state.find ?: return
    LaunchedEffect(find) {
        var opening = route.at != null && find.field.text.toString() == route.find
        snapshotFlow { find.field.text.toString().trim() }.collectLatest { q ->
            find.hits = if (q.isEmpty()) emptyList() else state.conversation.find(q)
            val at = if (opening) find.hits.indexOf(route.at).coerceAtLeast(0) else 0
            find.at = at
            if (!opening) find.hits.getOrNull(at)?.let { state.show(it) }
            opening = false
        }
    }
}

/** [by] is 1 for an older match and -1 for a newer one. Hits are newest first. */
fun ChatState.stepBy(by: Int, ui: AppUi) {
    val f = find ?: return
    if (f.hits.isEmpty()) return
    f.at = (f.at + by).mod(f.hits.size)
    ui.scope.launch { show(f.hits[f.at]) }
}

/** Brings a message to the middle of the screen and lets it light up. */
suspend fun ChatState.show(id: String) {
    conversation.showAround(id)
    val lines = linesOf(conversation.messages.value)
    val i = lines.indexOfFirst { it is Line.Message && it.m.id == id }
    if (i < 0) return
    val height = list.layoutInfo.viewportSize.height
    val visible = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "m$id" }
    if (visible == null || visible.offset < height / 8 || visible.offset + visible.size > height * 7 / 8) {
        list.scrollToItem(i, -(height / 2 - (visible?.size ?: 80) / 2).coerceAtLeast(0))
    }
    highlighted = null
    highlighted = id
}

@Composable
private fun ChatBar(ui: AppUi, chat: ChatItem, state: ChatState) {
    val s = Q.s
    val wide = LocalWide.current
    Column(Modifier.background(Q.c.bg)) {
        Row(
            Modifier.fillMaxWidth().padding(top = LocalBars.current.top).heightIn(min = if (wide) 59.dp else 63.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (wide) Gap(10.dp) else IconButton(Icons.ArrowBack, s.back, { ui.back() })
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(!chat.request, role = Role.Button) { ui.push(Route.Profile(chat.id)) }
                    .heightIn(min = 52.dp).padding(horizontal = 6.dp, vertical = 4.dp),
                Arrangement.spacedBy(12.dp),
                Alignment.CenterVertically,
            ) {
                Avatar(chat, 40.dp)
                Column {
                    Txt(chat.name, style = Q.t.bodyStrong.copy(lineHeight = Q.t.h18.lineHeight), lines = 1)
                    if (chat.stopped) Txt(s.keyChangedShort, style = Q.t.tiny, color = Q.c.error, lines = 1)
                    else if (chat.verifiedAtMs != null) Txt(s.verifiedShort, style = Q.t.tiny, color = Q.c.ink2, lines = 1)
                }
            }
            IconButton(Icons.Search, s.searchInChat, { state.find = ChatState.Find("") })
            IconButton(Icons.MoreVert, s.chatMenu, { ui.chatMenu(chat) })
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Q.c.line))
    }
}

@Composable
private fun DropHere() = Box(Modifier.fillMaxSize().padding(12.dp).clip(RoundedCornerShape(20.dp)).background(Q.c.bg).dashed(Q.c.ink, 20.dp), Alignment.Center) {
    Txt(Q.s.dropToSend, style = Q.t.bodyStrong)
}

@Composable
private fun MessageList(ui: AppUi, chat: ChatItem, state: ChatState, messages: Messages, route: Route.Chat) {
    val lines = remember(messages) { linesOf(messages) }
    val list = state.list
    if (!messages.loaded) return
    Placement(state, lines, messages, route)
    val motion = LocalMotion.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = LocalWide.current
        val column = if (wide) minOf(maxWidth, 860.dp) else maxWidth
        val bubbleMax = if (wide) minOf(560.dp, (column - 16.dp) * .72f) else (column - 16.dp) * Dimens.BUBBLE_MAX
        LazyColumn(
            Modifier.align(Alignment.TopCenter).fillMaxSize(),
            list,
            PaddingValues(top = 8.dp, bottom = 10.dp),
            reverseLayout = true,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            itemsIndexed(lines, key = { _, l -> l.key }, contentType = { _, l -> l::class }) { _, line ->
                Box(Modifier.widthIn(max = column).fillMaxWidth()) {
                    when (line) {
                        is Line.Day -> Box(Modifier.fillMaxWidth(), Alignment.Center) { DayLabel(line.at, Modifier.padding(top = 12.dp, bottom = 8.dp)) }
                        Line.New -> Txt(
                            Q.s.newMessages,
                            Modifier.padding(top = 10.dp, bottom = 6.dp).fillMaxWidth().background(Q.c.s2).padding(5.dp),
                            Q.t.label,
                            align = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                        is Line.Message -> {
                            val note = line.m.note
                            if (note != null) Column(Modifier.fillMaxWidth()) { NoteLine(noteText(note, chat)) } else MessageRow(ui, chat, state, line, bubbleMax)
                        }
                    }
                }
            }
        }
        if (motion) PinnedDay(list, lines)
        val away by remember { derivedStateOf { list.firstVisibleItemIndex > 2 || list.firstVisibleItemIndex * 100 + list.firstVisibleItemScrollOffset > 480 } }
        val scope = rememberCoroutineScope()
        AnimatedVisibility(away || messages.hasNewer, Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 12.dp), fadeIn() + scaleIn(Motion.fast(), .7f), fadeOut() + scaleOut(Motion.fast(), .7f)) {
            val shape = RoundedCornerShape(15.dp)
            Box(
                Modifier.floating(shape).size(48.dp).clip(shape).background(Q.c.menu).clickable(role = Role.Button) {
                    scope.launch {
                        state.conversation.showLatest()
                        list.animateScrollToItem(0)
                    }
                }.semantics { contentDescription = ui.strings.toLatest },
                Alignment.Center,
            ) { Ico(Icons.KeyboardArrowDown) }
        }
    }
}

/** Where the list starts, when it moves by itself, and when more is loaded. */
@Composable
private fun Placement(state: ChatState, lines: List<Line>, messages: Messages, route: Route.Chat) {
    val list = state.list
    val now by rememberUpdatedState(lines)
    LaunchedEffect(Unit) {
        if (state.placed) return@LaunchedEffect
        state.placed = true
        if (route.at != null) {
            snapshotFlow { list.layoutInfo.viewportSize.height }.collectLatest { h -> if (h > 0) { state.show(route.at); throw Done() } }
        }
    }
    LaunchedEffect(Unit) {
        // A chat with many new messages opens where they begin.
        val i = now.indexOf(Line.New)
        if (route.at == null && i > 0 && list.firstVisibleItemIndex == 0) {
            list.scrollToItem(i)
            val info = list.layoutInfo
            list.scrollToItem(i, -(info.viewportSize.height - 130).coerceAtLeast(0))
        }
    }
    val newest = (lines.firstOrNull { it is Line.Message } as? Line.Message)?.m
    LaunchedEffect(newest?.id) {
        if (newest == null || messages.hasNewer) return@LaunchedEffect
        val before = state.openedAt.value
        state.openedAt.value = newest.id
        if (before != null && before != newest.id && (newest.mine || list.firstVisibleItemIndex <= 2)) {
            if (list.firstVisibleItemIndex > 8) list.scrollToItem(0) else list.animateScrollToItem(0)
        }
    }
    LaunchedEffect(messages.hasOlder, messages.hasNewer, lines.size) {
        snapshotFlow { list.firstVisibleItemIndex to (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) }.collect { (low, high) ->
            if (messages.hasOlder && high > lines.size - 25) state.conversation.loadOlder()
            if (messages.hasNewer && low < 15) state.conversation.loadNewer()
            if (!messages.hasNewer && low <= 1) state.conversation.read()
        }
    }
}

private class Done : kotlin.coroutines.cancellation.CancellationException()

@Composable
private fun DayLabel(at: Moment, modifier: Modifier = Modifier) = Txt(
    Q.s.day(at, LocalNow.current),
    modifier.background(Q.c.s2, RoundedCornerShape(10.dp)).padding(horizontal = 11.dp, vertical = 7.dp).tightLine(Q.t.scale.fs12.dp),
    Q.t.tiny.copy(fontWeight = FontWeight.Medium, lineHeight = ONE_LINE),
    Q.c.ink2,
)

/** The date of what is on top, only while the list moves, so that it does not cover the text at rest. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.PinnedDay(list: LazyListState, lines: List<Line>) {
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(list.isScrollInProgress) {
        if (list.isScrollInProgress) {
            on = true
        } else {
            delay(900)
            on = false
        }
    }
    val at by remember(lines) {
        derivedStateOf {
            val top = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf null
            if (lines.getOrNull(top) is Line.Day) return@derivedStateOf null
            (lines.drop(top).firstOrNull { it is Line.Day } as? Line.Day)?.at
        }
    }
    AnimatedVisibility(on && at != null, Modifier.align(Alignment.TopCenter).padding(top = 4.dp), fadeIn(), fadeOut()) { at?.let { DayLabel(it) } }
}

@Composable
private fun noteText(note: Note, chat: ChatItem): AnnotatedString {
    val s = Q.s
    val name = chat.name to true
    return when (note) {
        Note.KEYS_CHANGED -> strong(name, s.noteKeyChanged to false)
        Note.KEYS_CHANGED_UNVERIFIED -> strong(name, s.noteKeyChangedUnverified to false)
        Note.DEVICE_ADDED -> strong(name, s.noteDevice to false)
        Note.KEYS_ACCEPTED -> AnnotatedString(s.noteKeysAccepted)
        Note.VERIFIED -> AnnotatedString(s.noteVerified)
        Note.WAITING_FOR_ACCEPT -> strong(s.noteWaitBefore to false, name, s.noteWaitAfter to false)
        Note.ACCEPTED -> strong(name, s.noteAccepted to false)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageRow(ui: AppUi, chat: ChatItem, state: ChatState, line: Line.Message, bubbleMax: Dp) {
    val m = line.m
    val s = Q.s
    val phone = ui.host.phone
    val scope = rememberCoroutineScope()
    val drag = remember { Animatable(0f) }
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val open = { at: Offset? -> if (!m.deleted) ui.messageActions(chat, m, state, at) }
    val answer = { if (m.plain && chat.canWrite) state.startReply(m) }
    val yellow = Q.c.yellow
    val glow = remember { Animatable(0f) }
    LaunchedEffect(state.highlighted) {
        if (state.highlighted == m.id) {
            glow.snapTo(1f)
            delay(720)
            glow.animateTo(0f, tween(880))
        }
    }
    val pop = remember { Animatable(if (m.mine && state.openedAt.value != null && state.openedAt.value != m.id && m.status == MessageStatus.WAITING) 0f else 1f) }
    LaunchedEffect(Unit) { if (pop.value < 1f) pop.animateTo(1f, Motion.default()) }
    Box(
        Modifier.fillMaxWidth().hoverable(hover, !phone)
            .then(if (phone) Modifier.swipeToReply(drag, m.plain && chat.canWrite, ui.host::buzz, scope, answer) else Modifier)
            .pointerInput(m.id, m.deleted) { detectTapGestures(onLongPress = { if (phone) open(null) }) }
            .then(if (phone) Modifier else Modifier.onSecondaryClick { open(state.places[m.id]?.takeIf { c -> c.isAttached }?.let { _ -> it }) })
            .padding(start = 8.dp, end = 8.dp, top = if (line.first) 9.dp else 1.dp, bottom = 1.dp),
    ) {
        if (drag.value > 0f) SwipeMark(drag.value, Modifier.align(Alignment.CenterStart))
        Column(
            Modifier.fillMaxWidth().offset { IntOffset(drag.value.roundToInt(), 0) }.graphicsLayer {
                if (pop.value < 1f) {
                    transformOrigin = TransformOrigin(1f, 1f)
                    scaleX = .94f + .06f * pop.value
                    scaleY = .94f + .06f * pop.value
                    alpha = pop.value
                    translationY = 18.dp.toPx() * (1 - pop.value)
                }
            },
            horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start,
        ) {
            val label = "${if (m.mine) s.you else chat.name}, ${s.time(momentOf(m.atMs))}. ${s.summary(m)}. ${if (m.mine) s.statusName(m.status) else ""}"
            val (actionsName, replyName) = s.more to s.reply
            val tools = @Composable {
                if (!phone && hovered && !m.deleted && state.find == null) {
                    Row(Modifier.padding(horizontal = 6.dp)) {
                        IconButton(Icons.AddReaction, s.react, { open(null) }, size = 38.dp, iconSize = 20.dp, color = Q.c.ink2, radius = 12.dp)
                        if (chat.canWrite) IconButton(Icons.Reply, s.reply, { state.startReply(m) }, size = 38.dp, iconSize = 20.dp, color = Q.c.ink2, radius = 12.dp)
                        IconButton(Icons.MoreVert, s.more, { open(null) }, size = 38.dp, iconSize = 20.dp, color = Q.c.ink2, radius = 12.dp)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (m.mine) tools()
                Box(
                    Modifier.onGloballyPositioned { state.places[m.id] = it }
                        .semantics {
                            contentDescription = label
                            customActions = listOf(
                                CustomAccessibilityAction(replyName) { answer(); true },
                                CustomAccessibilityAction(actionsName) { open(null); true },
                            )
                        }
                        .then(
                            if (phone) Modifier else Modifier.onKeyEvent {
                                val menu = it.key == Key.Enter || it.key == Key.Menu || it.key == Key.F10 && it.isShiftPressed
                                if (menu && it.type == KeyEventType.KeyDown) open(null)
                                menu
                            }.focusable(),
                        )
                        .alpha(if (ui.lifted == m.id) 0f else 1f)
                        .drawBehind {
                            if (glow.value > 0f) {
                                val w = 3.dp.toPx()
                                drawRoundRect(yellow.copy(alpha = glow.value), Offset(-w, -w), Size(size.width + 2 * w, size.height + 2 * w), CornerRadius(20.dp.toPx()))
                            }
                        },
                ) {
                    Bubble(
                        ui.core, chat, m, bubbleMax, line.first, line.last,
                        query = state.find?.field?.text?.toString()?.trim().orEmpty(),
                        expanded = m.id in state.expanded,
                        actions = BubbleActions(
                            quote = { id -> scope.launch { state.show(id) } },
                            photo = { ui.openViewer(chat, m, it, state) },
                            file = { ui.openFile(chat, m, it, state) },
                            cancel = {
                                scope.launch { state.conversation.cancel(m.id) }
                                ui.say(ui.strings.sendingCancelled)
                            },
                            download = { scope.launch { state.conversation.download(m.id) } },
                            expand = { state.expanded += m.id },
                            link = ui::askLink,
                            long = { if (phone) open(null) },
                        ),
                    )
                }
                if (!m.mine) tools()
            }
            if (m.reactions.isNotEmpty()) Reactions(m) { e -> scope.launch { state.conversation.react(m.id, e) } }
            if (m.unconfirmed) Txt(s.unconfirmed, Modifier.padding(horizontal = 6.dp, vertical = 4.dp), Q.t.label, Q.c.error)
            if (m.mine && m.status == MessageStatus.FAILED) {
                Row(
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { scope.launch { state.conversation.retry(m.id) } }
                        .heightIn(min = 32.dp).padding(horizontal = 6.dp, vertical = 4.dp),
                    Arrangement.spacedBy(6.dp),
                    Alignment.CenterVertically,
                ) {
                    Ico(Icons.Refresh, 18.dp, Q.c.error)
                    Txt(s.notSentRetry, style = Q.t.label, color = Q.c.error)
                }
            }
        }
    }
}

val ChatItem.canWrite get() = !request && !blocked && !stopped

fun ChatState.startReply(m: MessageItem) {
    if (editing != null) stopContext()
    find = null
    reply = m
}

fun ChatState.startEdit(m: MessageItem) {
    if (editing == null) beforeEdit = field.text.toString()
    reply = null
    find = null
    editing = m
    field.set(m.text.orEmpty())
}

fun ChatState.stopContext() {
    if (editing != null) field.set(beforeEdit)
    editing = null
    reply = null
}

@Composable
private fun Reactions(m: MessageItem, onClick: (String) -> Unit) = FlowRow(
    Modifier.pullUp(5.dp).padding(horizontal = 10.dp),
    Arrangement.spacedBy(4.dp),
    Arrangement.spacedBy(4.dp),
) {
    for (r in m.reactions) {
        Row(
            Modifier.height(28.dp).clip(RoundedCornerShape(10.dp)).background(if (r.mine) Q.c.yellow else Q.c.chip).border(2.dp, Q.c.canvas, RoundedCornerShape(10.dp))
                .clickable(role = Role.Button) { onClick(r.emoji) }.padding(horizontal = 10.dp),
            Arrangement.spacedBy(4.dp),
            Alignment.CenterVertically,
        ) {
            val style = Q.t.label.copy(fontSize = 13.dp.fixedSp(), lineHeight = 20.dp.fixedSp())
            Txt(r.emoji, style = style, lines = 1)
            if (r.count > 1) Txt(r.count.toString(), style = style, color = if (r.mine) Q.c.onYellow else Q.c.ink, lines = 1)
        }
    }
}

@Composable
private fun SwipeMark(px: Float, modifier: Modifier) {
    val reached = with(androidx.compose.ui.platform.LocalDensity.current) { px / Dimens.swipeReply.toPx() }.coerceAtMost(1f)
    val done = reached >= 1f
    Box(
        modifier.padding(start = 6.dp).size(34.dp).scale(.6f + .4f * reached).alpha(reached).clip(RoundedCornerShape(11.dp)).background(if (done) Q.c.yellow else Q.c.s2),
        Alignment.Center,
    ) { Ico(Icons.Reply, 20.dp, if (done) Q.c.onYellow else Q.c.ink) }
}

/** A pull to the right answers once it has passed 56 dp. Beyond that it gets harder to move. */
private fun Modifier.swipeToReply(drag: Animatable<Float, *>, enabled: Boolean, buzz: () -> Unit, scope: kotlinx.coroutines.CoroutineScope, answer: () -> Unit): Modifier =
    if (!enabled) {
        this
    } else {
        pointerInput(enabled) {
            val edge = Dimens.swipeReply.toPx()
            var pulled = 0f
            detectHorizontalDragGestures(
                onDragStart = { pulled = 0f },
                onDragCancel = { scope.launch { drag.animateTo(0f, Motion.fast()) } },
                onDragEnd = {
                    if (pulled >= edge) answer()
                    scope.launch { drag.animateTo(0f, Motion.fast()) }
                },
            ) { change, by ->
                val before = pulled
                pulled = (pulled + by).coerceAtLeast(0f)
                if (pulled > 0f) change.consume()
                if (before < edge && pulled >= edge) buzz()
                scope.launch { drag.snapTo(if (pulled < edge) pulled else (edge + (pulled - edge) * .35f).coerceAtMost(88.dp.toPx())) }
            }
        }
    }

private fun Modifier.onSecondaryClick(run: (Offset) -> Unit): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent()
            if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) {
                e.changes.forEach { it.consume() }
                run(e.changes.first().position)
            }
        }
    }
}
