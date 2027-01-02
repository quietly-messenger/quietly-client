package org.quietly.app.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.quietly.app.core.Arrived
import org.quietly.app.core.ChatItem
import org.quietly.app.core.MessageItem
import org.quietly.app.core.Network
import org.quietly.app.core.Note
import org.quietly.app.core.Stage
import org.quietly.app.core.Trouble
import org.quietly.app.core.Unreadable

/** A tappable row of a list of people. In a wide window it is a rounded tile. */
@Composable
fun PersonRow(onClick: () -> Unit, selected: Boolean = false, minHeight: Dp = 72.dp, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val wide = LocalWide.current
    Row(
        modifier.fillMaxWidth().padding(horizontal = if (wide) 6.dp else 0.dp)
            .clip(RoundedCornerShape(if (wide) 14.dp else 0.dp))
            .background(if (selected) Q.c.s2 else Q.c.bg)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = if (wide) 68.dp else minHeight)
            .padding(horizontal = if (wide) 10.dp else 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
        content,
    )
}

/** What a message says in one line: in the list, in a quote, above the field. */
fun Strings.summary(m: MessageItem): String = when {
    m.deleted -> messageDeleted
    m.unreadable == Unreadable.NOT_DECRYPTED -> couldNotDecryptShort
    m.unreadable == Unreadable.NEWER_VERSION -> newerVersionNeeded
    m.note != null -> note(m.note)
    !m.text.isNullOrBlank() -> m.text.replace('\n', ' ')
    m.photos.size > 1 -> photoCount(m.photos.size)
    m.photos.size == 1 -> photo
    m.file != null -> m.file.name
    else -> ""
}

private fun Strings.note(n: Note) = when (n) {
    Note.KEYS_CHANGED, Note.KEYS_CHANGED_UNVERIFIED -> keyChangedShort
    Note.DEVICE_ADDED -> noteDevice.removePrefix(": ").replaceFirstChar { it.uppercase() }
    Note.KEYS_ACCEPTED -> noteKeysAccepted
    Note.VERIFIED -> noteVerified
    Note.WAITING_FOR_ACCEPT, Note.ACCEPTED -> ""
}

@Composable
fun ChatsScreen(ui: AppUi, page: Page) {
    val all by ui.core.chats.collectAsState()
    val network by ui.core.network.collectAsState()
    val stage by ui.core.stage.collectAsState()
    val me = (stage as? Stage.Open)?.me
    val s = Q.s
    val chats = all?.filter { !it.request }
    val requests = all?.filter { it.request }.orEmpty()
    val selected = if (LocalWide.current) (ui.chat?.route as? Route.Chat)?.id else null
    Box(Modifier.fillMaxSize().background(Q.c.bg)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.padding(start = 12.dp, end = 12.dp, top = LocalBars.current.top + 8.dp, bottom = 8.dp),
                Arrangement.spacedBy(4.dp),
                Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Q.c.s1)
                        .clickable(role = Role.Button) { ui.push(Route.Search()) }.heightIn(min = 48.dp).padding(start = 12.dp, end = 14.dp),
                    Arrangement.spacedBy(12.dp),
                    Alignment.CenterVertically,
                ) {
                    Mark(26.dp)
                    Txt(s.search, color = Q.c.ink2, lines = 1)
                }
                IconButton(Icons.Lock, s.lockNow, { ui.core.lock.lockNow() })
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button) { ui.push(Route.Settings) }
                        .semantics { contentDescription = s.settings },
                    Alignment.Center,
                ) { Avatar(me?.username ?: "", 0, 32.dp) }
            }
            NetworkStrip(network)
            if (chats != null) Notices(ui)
            when {
                chats == null -> Loading()
                chats.isEmpty() && requests.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) { FirstRun(ui, me?.arrived ?: Arrived.NEW) }
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    page.keep("scroll") { LazyListState() },
                    PaddingValues(bottom = LocalBars.current.bottom + 92.dp),
                ) {
                    if (requests.isNotEmpty()) item(key = "requests") { RequestsRow(requests) { ui.push(Route.Requests) } }
                    items(chats, key = { it.id }) { c ->
                        ChatRow(ui, c, c.id == selected, if (LocalMotion.current) Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null) else Modifier)
                    }
                }
            }
        }
        if (!chats.isNullOrEmpty() || requests.isNotEmpty()) {
            val wide = LocalWide.current
            val shape = RoundedCornerShape(if (wide) 16.dp else 19.dp)
            Box(
                Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = LocalBars.current.bottom + 16.dp)
                    .floating(shape).size(if (wide) 52.dp else 60.dp).clip(shape).background(Q.c.yellow)
                    .clickable(role = Role.Button) { ui.push(Route.Add()) }.semantics { contentDescription = s.newChat },
                Alignment.Center,
            ) { Ico(Icons.EditSquare, color = Q.c.onYellow) }
        }
    }
}

@Composable
fun NetworkStrip(network: Network) = when (network) {
    Network.ONLINE -> Unit
    Network.OFFLINE -> Strip(Q.s.offline, Icons.WifiOff)
    Network.CONNECTING -> Strip(Q.s.connecting) { Spinner(18.dp) }
}

@Composable
private fun Notices(ui: AppUi) {
    val security by ui.core.security.collectAsState()
    val linked by ui.core.linkedNotice.collectAsState()
    val now = LocalNow.current
    val trouble by ui.core.trouble.collectAsState()
    when (trouble) {
        Trouble.KEY_CHANGED -> Strip(Q.s.troubleKeys, Icons.Warning)
        Trouble.REMOVED -> Strip(Q.s.troubleRemoved, Icons.Warning)
        Trouble.NEEDS_CODE -> Strip(Q.s.troubleNeedsCode, Icons.Warning)
        Trouble.CLOCK -> Strip(Q.s.troubleClock, Icons.Warning)
        Trouble.GAP -> Strip(Q.s.troubleGap, Icons.Warning)
        Trouble.NOT_ACCEPTED -> Strip(Q.s.troubleNotAccepted, Icons.Warning)
        null -> Unit
    }
    if (!security.codeSaved) ActionStrip(Q.s.codeNotSaved, Icons.Key, { ui.viewRecoveryCode() })
    linked?.let { d ->
        ActionStrip(Q.s.deviceLinked(d.name ?: Q.s.deviceNo(d.number), momentOf(d.sinceMs), now), Icons.Computer, { ui.push(Route.Devices) }, { ui.core.closeLinkedNotice() })
    }
}

@Composable
private fun FirstRun(ui: AppUi, arrived: Arrived) {
    val s = Q.s
    val (title, text) = when (arrived) {
        Arrived.NEW -> s.emptyTitle to s.emptyText
        Arrived.RESTORED -> s.restoredTitle to s.restoredText
        Arrived.RESTORED_WITH_DEVICES -> s.restoredTitle to s.keptText
        Arrived.LINKED -> s.joinedTitle to s.joinedText
    }
    EmptyState(title, text, head = { Mark(64.dp) }) {
        Button(s.addContact, { ui.push(Route.Add()) }, Modifier, ButtonLook.PRIMARY)
        Button(s.myQr, { ui.push(Route.MyQr) }, Modifier)
    }
}

@Composable
private fun Loading() {
    val pulse = if (LocalMotion.current) {
        rememberInfiniteTransition().animateFloat(1f, .45f, infiniteRepeatable(tween(700), RepeatMode.Reverse)).value
    } else {
        1f
    }
    Column(Modifier.alpha(pulse).semantics { contentDescription = "…" }) {
        repeat(9) { i ->
            Row(Modifier.heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Spacer(Modifier.size(52.dp).clip(RoundedCornerShape(6.dp)).background(Q.c.s2))
                Column(Modifier.weight(1f)) {
                    Spacer(Modifier.fillMaxWidth((38 + i * 17 % 30) / 100f).height(15.dp).clip(RoundedCornerShape(6.dp)).background(Q.c.s2))
                    Spacer(Modifier.padding(top = 9.dp).fillMaxWidth((60 + i * 23 % 32) / 100f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(Q.c.s2))
                }
            }
        }
    }
}

@Composable
private fun RequestsRow(requests: List<ChatItem>, onClick: () -> Unit) = PersonRow(onClick) {
    Tile(RoundedCornerShape(percent = 30), Q.c.s2, Modifier.size(52.dp)) { Ico(Icons.PersonAdd) }
    Column(Modifier.weight(1f)) {
        Txt(Q.s.requests, style = Q.t.bodyStrong, lines = 1)
        Row(Modifier.padding(top = 1.dp).heightIn(min = 22.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Txt(requests.first().name, Modifier.weight(1f), Q.t.small, Q.c.ink2, lines = 1)
            Badge(requests.size)
        }
    }
}

@Composable
private fun ChatRow(ui: AppUi, c: ChatItem, selected: Boolean, modifier: Modifier) = PersonRow({ ui.push(Route.Chat(c.id)) }, selected, modifier = modifier) {
    val s = Q.s
    val m = c.last
    Avatar(c)
    Column(Modifier.weight(1f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).alignByBaseline(), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                Txt(c.name, Modifier.weight(1f, fill = false), Q.t.bodyStrong, lines = 1)
                if (c.muted) Ico(Icons.NotificationsOff, 16.dp, Q.c.ink2)
            }
            if (m != null) Txt(s.short(momentOf(m.atMs), LocalNow.current), Modifier.alignByBaseline(), Q.t.time, Q.c.ink2, lines = 1)
        }
        Row(Modifier.padding(top = 1.dp).heightIn(min = 22.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            val color = if (c.unread > 0 || selected) Q.c.ink else Q.c.ink2
            Row(Modifier.weight(1f), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
                if (c.draft != null) {
                    Txt(s.draft, style = Q.t.small.copy(fontWeight = FontWeight.Medium), color = Q.c.accentInk, lines = 1)
                    Txt(c.draft.replace('\n', ' '), Modifier.weight(1f), Q.t.small, color, lines = 1)
                } else if (m != null) {
                    m.photos.firstOrNull()?.let { p ->
                        Picture(ui.core, p, 20.dp, Modifier.size(20.dp).clip(RoundedCornerShape(5.dp)))
                    }
                    if (m.file != null && m.photos.isEmpty()) Ico(Icons.Draft, 18.dp, color)
                    Txt((if (m.mine && m.plain) s.youPrefix else "") + s.summary(m), Modifier.weight(1f), Q.t.small, color, lines = 1)
                }
            }
            if (c.stopped) Ico(Icons.GppMaybe, 20.dp, Q.c.error)
            if (m != null && m.mine && c.draft == null && c.unread == 0 && m.plain) Tick(m.status, Q.c.ink2)
            if (c.unread > 0) Badge(c.unread, c.muted)
        }
    }
}

@Composable
fun RequestsScreen(ui: AppUi, page: Page) {
    val all by ui.core.chats.collectAsState()
    val requests = all.orEmpty().filter { it.request }
    val s = Q.s
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        Bar(s.requests, ui::backInList)
        Scroll(Modifier.weight(1f).fillMaxWidth()) {
            Txt(s.requestsHint, Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp), Q.t.labelPlain, Q.c.ink2)
            for (c in requests) {
                PersonRow({ ui.push(Route.Chat(c.id)) }) {
                    Avatar(c)
                    Column(Modifier.weight(1f)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Txt(c.name, Modifier.weight(1f).alignByBaseline(), Q.t.bodyStrong, lines = 1)
                            c.last?.let { Txt(s.short(momentOf(it.atMs), LocalNow.current), Modifier.alignByBaseline(), Q.t.time, Q.c.ink2) }
                        }
                        Txt(c.last?.let(s::summary).orEmpty(), Modifier.padding(top = 2.dp), Q.t.small, Q.c.ink2, lines = 1)
                    }
                }
            }
            if (requests.isEmpty() && all != null) EmptyState(null, s.noRequests, Modifier.align(Alignment.CenterHorizontally))
        }
    }
}
