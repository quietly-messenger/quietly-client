package org.quietly.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.quietly.app.core.ChatItem
import org.quietly.app.core.MessageItem

/** What stands under the messages: the field, or the reason why there is none. */
@Composable
fun Composer(ui: AppUi, chat: ChatItem, state: ChatState) = Box(
    Modifier.fillMaxWidth().background(Q.c.canvas).padding(start = 8.dp, end = 8.dp, bottom = LocalBars.current.bottom + 8.dp),
    Alignment.TopCenter,
) {
    Box(Modifier.widthIn(max = if (LocalWide.current) 844.dp else 2000.dp).fillMaxWidth()) {
        val s = Q.s
        val find = state.find
        when {
            chat.request -> Hold(s.acceptAsk(chat.username), s.acceptText) {
                Button(s.accept, { ui.scope.launch { ui.core.acceptRequest(chat.id) } }, look = ButtonLook.PRIMARY)
                Button(s.delete, { ui.scope.launch { ui.core.deleteChat(chat.id); ui.leaveChat(chat.id) } }, Modifier.weight(1f))
                Button(s.block, { ui.scope.launch { ui.core.setBlocked(chat.id, true); ui.leaveChat(chat.id) } }, Modifier.weight(1f))
            }
            chat.blocked -> Hold(s.blockedTitle, s.blockedText) {
                Button(s.unblock, { ui.scope.launch { ui.core.setBlocked(chat.id, false) } }, Modifier)
            }
            chat.stopped -> Hold(s.keyStopTitle(chat.name), s.keyStopText) {
                Button(s.compareCode, { ui.push(Route.Verify(chat.id)) }, Modifier, ButtonLook.PRIMARY)
                Button(s.writeAnyway, { ui.askWriteAnyway(chat) }, Modifier)
            }
            find != null -> FindBar(ui, state, find)
            else -> Input(ui, chat, state)
        }
    }
}

@Composable
private fun Hold(title: String, text: String, buttons: @Composable androidx.compose.foundation.layout.FlowRowScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(fieldBack()).padding(horizontal = 16.dp, vertical = 14.dp),
    Arrangement.spacedBy(10.dp),
) {
    Txt(title, style = Q.t.bodyStrong)
    Txt(text, style = Q.t.small.copy(lineHeight = Q.t.bodyLoose.lineHeight), color = Q.c.ink2)
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), content = buttons)
}

@Composable
private fun fieldBack() = if (Q.c.dark) Q.c.s1 else Q.c.bg

@Composable
private fun FindBar(ui: AppUi, state: ChatState, find: ChatState.Find) = Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    val s = Q.s
    val n = find.hits.size
    Txt(
        if (find.field.text.isBlank()) s.typeToSearch else if (n == 0) s.noMatches else s.hitOf(find.at + 1, n),
        Modifier.weight(1f).padding(start = 8.dp),
        Q.t.small.copy(fontFeatureSettings = QuietlyType.TABULAR),
        Q.c.ink2,
    )
    IconButton(Icons.KeyboardArrowUp, s.older, { state.stepBy(1, ui) })
    IconButton(Icons.KeyboardArrowDown, s.newer, { state.stepBy(-1, ui) })
}

@Composable
private fun Input(ui: AppUi, chat: ChatItem, state: ChatState) {
    val s = Q.s
    val phone = ui.host.phone
    val full by remember(state) { derivedStateOf { state.field.text.isNotBlank() } }
    val editing = state.editing
    val focus = remember { FocusRequester() }
    val context = editing ?: state.reply
    LaunchedEffect(context?.id) { if (context != null) runCatching { focus.requestFocus() } }
    if (!phone && LocalMotion.current) LaunchedEffect(chat.id) { runCatching { focus.requestFocus() } }

    fun send() {
        val text = state.field.text.toString().trim()
        val target = state.editing
        if (target != null) {
            if (text.isEmpty()) return
            if (text != target.text) ui.scope.launch { state.conversation.edit(target.id, text) }
            state.stopContext()
        } else {
            if (text.isEmpty()) return
            val reply = state.reply?.id
            state.reply = null
            state.field.set("")
            state.conversation.saveDraft("")
            ui.scope.launch { state.conversation.send(text, reply) }
        }
    }

    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.Bottom) {
        Column(Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).background(fieldBack())) {
            if (context != null) ContextBlock(ui, chat, context, editing != null) { state.stopContext() }
            Row(verticalAlignment = Alignment.Bottom) {
                val files = !chat.waiting && editing == null
                if (files) IconButton(Icons.Add, s.attach, { ui.attach(chat, state) }, Modifier.size(46.dp, 48.dp), color = Q.c.ink2, radius = 20.dp)
                TextArea(
                    state.field, s.messageHint,
                    Modifier.weight(1f).padding(start = if (files) 2.dp else 16.dp, end = 6.dp).focusRequester(focus).onPreviewKeyEvent { e ->
                        when {
                            phone || e.type != KeyEventType.KeyDown -> false
                            (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed -> {
                                send()
                                true
                            }
                            e.key == Key.DirectionUp && state.field.text.isEmpty() -> {
                                val own = state.conversation.messages.value.items.lastOrNull { it.mine && it.plain && it.canEdit(nowMs()) }
                                own?.let(state::startEdit)
                                own != null
                            }
                            e.key == Key.Escape && context != null -> {
                                state.stopContext()
                                true
                            }
                            else -> false
                        }
                    },
                )
                if (!phone) IconButton(Icons.Mood, s.emoji, { ui.emojiSheet { e -> state.field.edit { replace(selection.min, selection.max, e) } } }, Modifier.size(46.dp, 48.dp), color = Q.c.ink2, radius = 20.dp)
            }
        }
        if (full || editing != null || chat.waiting) {
            RoundButton(if (editing != null) Icons.Check else Icons.ArrowUpward, if (editing != null) s.saveEdit else s.send, true, full) { send() }
        } else {
            RoundButton(Icons.PhotoLibrary, s.sendPhoto, false, true) { ui.pickPhotos(chat, state) }
        }
    }
}

/** A text can be changed for a day. */
fun MessageItem.canEdit(nowMs: Long) = mine && plain && !text.isNullOrEmpty() && nowMs - atMs < 24 * 3_600_000L &&
    status != org.quietly.app.core.MessageStatus.SENDING && file == null

@Composable
fun TextArea(state: TextFieldState, hint: String, modifier: Modifier = Modifier) = BasicTextField(
    state,
    modifier.semantics { contentDescription = hint },
    textStyle = Q.t.body.merge(color = Q.c.ink),
    lineLimits = TextFieldLineLimits.MultiLine(1, 6),
    cursorBrush = SolidColor(Q.c.ink),
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, keyboardType = KeyboardType.Text),
    decorator = { field ->
        Box(Modifier.padding(vertical = 13.dp), Alignment.CenterStart) {
            if (state.text.isEmpty()) Txt(hint, color = Q.c.ink2, lines = 1)
            field()
        }
    },
)

@Composable
private fun ContextBlock(ui: AppUi, chat: ChatItem, m: MessageItem, editing: Boolean, onClose: () -> Unit) = Row(
    Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (Q.c.dark) Q.c.s2 else Q.c.s1)
        .heightIn(min = 52.dp).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
    Arrangement.spacedBy(10.dp),
    Alignment.CenterVertically,
) {
    Ico(if (editing) Icons.Edit else Icons.Reply, 20.dp)
    Column(Modifier.weight(1f)) {
        Txt(if (editing) Q.s.editing else if (m.mine) Q.s.replyToSelf else Q.s.replyTo(chat.name), style = Q.t.labelStrong, lines = 1)
        Txt(Q.s.summary(m), style = Q.t.small.copy(lineHeight = Q.t.labelStrong.lineHeight), lines = 1)
    }
    m.photos.firstOrNull()?.let { p ->
        Picture(ui.core, p, 36.dp, Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)))
    }
    IconButton(Icons.Close, Q.s.cancel, onClose, size = 44.dp, iconSize = 20.dp)
}

/** The button at the right end: send, save or photos. */
@Composable
fun RoundButton(icon: ImageVector, label: String, main: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    val size by animateFloatAsState(if (down) .92f else 1f, Motion.fast())
    val yellow = main && enabled
    Box(
        Modifier.scale(size).size(48.dp).clip(RoundedCornerShape(16.dp)).background(if (yellow) Q.c.yellow else fieldBack())
            .clickable(source, androidx.compose.foundation.LocalIndication.current, enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        Alignment.Center,
    ) { Ico(icon, color = if (yellow) Q.c.onYellow else if (enabled) Q.c.ink else Q.c.ink2) }
}
