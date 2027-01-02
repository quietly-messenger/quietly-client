package org.quietly.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import org.quietly.app.core.ChatItem
import org.quietly.app.core.Hit
import org.quietly.app.core.MessageItem
import org.quietly.app.core.PhotoItem
import org.quietly.app.core.SearchKind
import org.quietly.app.core.SearchResult

/** The grey field that stands in place of a bar, with an arrow in front. */
@Composable
fun SearchField(
    state: TextFieldState,
    hint: String,
    backLabel: String,
    onBack: () -> Unit,
    focus: FocusRequester,
    onEnter: () -> Unit = {},
    onClear: (() -> Unit)? = null,
) = Row(
    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = LocalBars.current.top + 8.dp, bottom = 8.dp)
        .clip(RoundedCornerShape(16.dp)).background(Q.c.s1).heightIn(min = 48.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    IconButton(Icons.ArrowBack, backLabel, onBack, color = Q.c.ink2)
    BasicTextField(
        state,
        Modifier.weight(1f).padding(start = 4.dp).focusRequester(focus).semantics { contentDescription = hint },
        textStyle = Q.t.body.merge(color = Q.c.ink),
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(Q.c.ink),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, imeAction = ImeAction.Search),
        onKeyboardAction = { onEnter() },
        decorator = { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (state.text.isEmpty()) Txt(hint, color = Q.c.ink2, lines = 1)
                field()
            }
        },
    )
    if (onClear != null) IconButton(Icons.Close, Q.s.clear, onClear, iconSize = 20.dp, color = Q.c.ink2) else Gap(14.dp)
}

/** Marks every place where [query] stands in the text. */
@Composable
fun marked(text: String, query: String): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    val style = SpanStyle(background = Q.c.yellow, color = Q.c.onYellow)
    return buildAnnotatedString {
        var at = 0
        while (true) {
            val i = text.indexOf(query, at, ignoreCase = true)
            if (i < 0) break
            append(text, at, i)
            withStyle(style) { append(text, i, i + query.length) }
            at = i + query.length
        }
        append(text, at, text.length)
    }
}

/** Starts a little before the match when that is far into the text. */
private fun around(text: String, query: String): String {
    val flat = text.replace('\n', ' ')
    val i = flat.indexOf(query, ignoreCase = true)
    if (i <= 26) return flat
    return "…" + flat.substring(flat.indexOf(' ', i - 22).coerceAtLeast(i - 23) + 1)
}

@Composable
fun SearchScreen(ui: AppUi, page: Page) {
    val route = page.route as Route.Search
    val s = Q.s
    val field = page.keep("query") { TextFieldState(route.query) }
    val kind = page.keep("kind") { mutableStateOf(route.kind) }
    val result = page.keep("result") { mutableStateOf<SearchResult?>(null) }
    LaunchedEffect(Unit) {
        snapshotFlow { field.text.toString().trim() to kind.value }.collectLatest { (q, k) -> result.value = ui.core.search(q, k) }
    }
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        // Not when the user comes back from a result. Decided once, or the next frame would take the question back.
        val fresh = remember { page.keep("fresh") { mutableStateOf(true) }.let { f -> f.value.also { f.value = false } } }
        val focus = rememberFocus(fresh)
        SearchField(field, s.searchHint, s.back, { ui.backInList() }, focus, onClear = {
            field.clearText()
            runCatching { focus.requestFocus() }
        })
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp),
            Arrangement.spacedBy(4.dp),
        ) {
            for ((k, name) in listOf(SearchKind.ALL to s.filterAll, SearchKind.PHOTOS to s.photos, SearchKind.FILES to s.filterFiles, SearchKind.LINKS to s.filterLinks)) {
                Tab(name, kind.value == k, { kind.value = k })
            }
        }
        val r = result.value
        if (r != null) Results(ui, r)
    }
}

@Composable
private fun Results(ui: AppUi, r: SearchResult) {
    val s = Q.s
    val bottom = PaddingValues(bottom = LocalBars.current.bottom + 16.dp)
    when {
        r.kind == SearchKind.ALL && r.query.isEmpty() -> LazyColumn(Modifier.fillMaxSize(), contentPadding = bottom) {
            item { SectionLabel(s.recent) }
            items(r.chats, key = { it.id }) { c ->
                PersonRow({ ui.push(Route.Chat(c.id)) }, minHeight = 60.dp) {
                    Avatar(c, 40.dp)
                    Txt(c.name, Modifier.weight(1f), Q.t.bodyStrong, lines = 1)
                }
            }
            item { Txt(s.searchIsLocal, Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp), Q.t.labelPlain, Q.c.ink2) }
        }
        r.chats.isEmpty() && r.hits.isEmpty() -> Box(Modifier.fillMaxWidth().padding(top = 92.dp), Alignment.TopCenter) {
            EmptyState(s.nothingFound, if (r.query.isEmpty()) s.nothingYet else s.nothingFor(r.query), head = { Ico(Icons.Search) })
        }
        r.kind == SearchKind.PHOTOS -> {
            val photos = r.hits.flatMap { h -> h.message.photos.map { h to it } }
            PhotoGrid(photos, { it.first.message to it.second }, ui, bottom) { (hit, photo) ->
                if (ui.wide) ui.push(Route.Chat(hit.chat.id, at = hit.message.id))
                ui.openViewer(hit.chat, hit.message, photo)
            }
        }
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = bottom) {
            if (r.chats.isNotEmpty()) {
                item { SectionLabel(s.chats) }
                items(r.chats, key = { "c" + it.id }) { ChatResult(ui, it, r.query) }
            }
            if (r.hits.isNotEmpty()) {
                item { SectionLabel(if (r.kind == SearchKind.FILES) s.fileCount(r.hits.size) else s.messageCount(r.hits.size)) }
                items(r.hits, key = { it.chat.id + it.message.id }) { HitRow(ui, it, r.query) }
            }
        }
    }
}

@Composable
private fun ChatResult(ui: AppUi, c: ChatItem, q: String) = PersonRow({ ui.push(Route.Chat(c.id)) }, minHeight = 60.dp) {
    Avatar(c, 40.dp)
    Column(Modifier.weight(1f)) {
        Txt(marked(c.name, q), style = Q.t.bodyStrong, lines = 1)
        Txt(marked("@" + c.username, q), style = Q.t.small, color = Q.c.ink2, lines = 1)
    }
}

@Composable
private fun HitRow(ui: AppUi, hit: Hit, q: String) {
    val m = hit.message
    PersonRow({ ui.push(Route.Chat(hit.chat.id, at = m.id, find = q.ifEmpty { null })) }) {
        if (m.file != null) Tile(RoundedCornerShape(percent = 30), Q.c.s2, Modifier.size(52.dp)) { Ico(Icons.Draft) } else Avatar(hit.chat)
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Txt(hit.chat.name, Modifier.weight(1f).alignByBaseline(), Q.t.bodyStrong, lines = 1)
                Txt(Q.s.short(momentOf(m.atMs), LocalNow.current), Modifier.alignByBaseline(), Q.t.time, Q.c.ink2)
            }
            val words = listOfNotNull(m.text, m.file?.name).joinToString(" ").trim()
            val line = (if (m.mine) AnnotatedString(Q.s.youPrefix) else AnnotatedString("")) + marked(around(words, q), q)
            Txt(line, Modifier.padding(top = 1.dp).heightIn(min = 22.dp), Q.t.small, Q.c.ink2, lines = 1)
        }
    }
}

/** Square pictures side by side: three in a phone's width, five in a wide sheet. */
@Composable
fun <T> PhotoGrid(all: List<T>, of: (T) -> Pair<MessageItem, PhotoItem>, ui: AppUi, padding: PaddingValues, onClick: (T) -> Unit) = LazyVerticalGrid(
    GridCells.Fixed(3),
    Modifier.fillMaxSize(),
    contentPadding = padding,
    horizontalArrangement = Arrangement.spacedBy(2.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
) {
    items(all, key = { of(it).second.id }) { item -> SquarePhoto(ui, of(item).second, 140.dp) { onClick(item) } }
}

@Composable
fun SquarePhoto(ui: AppUi, photo: PhotoItem, size: Dp, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val label = Q.s.openPhoto
    Box(modifier.fillMaxWidth().aspectRatio(1f).background(Q.c.s2).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }) {
        Picture(ui.core, photo, size, Modifier.fillMaxSize())
    }
}
