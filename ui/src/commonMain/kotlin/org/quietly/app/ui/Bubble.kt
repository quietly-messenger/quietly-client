package org.quietly.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import org.quietly.app.core.AppCore
import org.quietly.app.core.ChatItem
import org.quietly.app.core.FileItem
import org.quietly.app.core.MessageItem
import org.quietly.app.core.MessageStatus
import org.quietly.app.core.PhotoItem
import org.quietly.app.core.PhotoState
import org.quietly.app.core.QuoteItem
import org.quietly.app.core.Unreadable

/** What can be tapped inside a bubble. */
class BubbleActions(
    val quote: (String) -> Unit = {},
    val photo: (PhotoItem) -> Unit = {},
    val file: (FileItem) -> Unit = {},
    val cancel: () -> Unit = {},
    val download: () -> Unit = {},
    val expand: () -> Unit = {},
    val link: (String) -> Unit = {},
    val long: () -> Unit = {},
)

/** Alone in a message, one to three emoji are shown large and without a bubble. */
fun isBigEmoji(m: MessageItem): Boolean {
    val text = m.text ?: return false
    if (!m.plain || m.photos.isNotEmpty() || m.file != null || m.quote != null || text.length > 30) return false
    return Emoji.count(text) in 1..3
}

private val LINK = Regex("https?://[^\\s<]+")
private const val LONG_TEXT = 900

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Bubble(core: AppCore, chat: ChatItem, m: MessageItem, maxWidth: Dp, first: Boolean, last: Boolean, query: String = "", expanded: Boolean = false, actions: BubbleActions = BubbleActions()) {
    val c = Q.c
    val s = Q.s
    val big = isBigEmoji(m)
    val join = 4.dp
    val round = 18.dp
    val shape = if (m.mine) {
        RoundedCornerShape(round, if (first) round else join, if (last) round else join, round)
    } else {
        RoundedCornerShape(if (first) round else join, round, round, if (last) round else join)
    }
    val metaColor = if (m.mine) c.outgoingMeta else c.incomingMeta
    val quoteBack = if (m.mine) c.outgoingQuote else c.incomingQuote
    val text = m.text?.takeIf { m.plain && it.isNotEmpty() }
    val long = text != null && text.length > LONG_TEXT && !expanded
    val pill = m.plain && m.photos.isNotEmpty() && text == null
    val meta: @Composable () -> Unit = { Meta(m, if (pill) Color.White else metaColor) }
    val photoWidth = if (LocalWide.current) 380.dp else 300.dp
    BubbleLayout(
        modifier = if (big) Modifier else Modifier.clip(shape).background(if (m.mine) c.outgoing else c.incoming),
        maxWidth = maxWidth,
        width = if (m.plain && m.photos.isNotEmpty()) minOf(photoWidth, maxWidth) else null,
        quote = m.quote?.takeIf { m.plain }?.let { q -> { QuoteBlock(core, chat, q, quoteBack, actions) } },
        media = if (m.plain && m.photos.isNotEmpty()) {
            {
                Box(Modifier.padding(4.dp)) {
                    Album(core, m, actions)
                    if (pill) {
                        Box(
                            Modifier.align(Alignment.BottomEnd).padding(end = 7.dp, bottom = 7.dp).clip(RoundedCornerShape(9.dp))
                                .background(Color(0x9E0E0E0C)).padding(horizontal = 7.dp, vertical = 2.dp),
                        ) { meta() }
                    }
                }
            }
        } else {
            null
        },
        file = m.file?.takeIf { m.plain }?.let { f -> { FileBlock(m, f, quoteBack, metaColor, text == null, actions) } },
        text = when {
            m.deleted -> ({ BodyText(AnnotatedString(s.messageDeleted), metaColor, it) })
            m.unreadable == Unreadable.NOT_DECRYPTED -> ({ BodyText(AnnotatedString(s.couldNotDecrypt), metaColor, it) })
            m.unreadable == Unreadable.NEWER_VERSION -> ({ BodyText(AnnotatedString(s.newerVersionNeeded), metaColor, it) })
            text != null && big -> ({
                BasicText(AnnotatedString(text).withEmojiFont(), style = Q.t.body.copy(fontSize = Q.t.body.fontSize * 2.4f, lineHeight = 1.15.em), onTextLayout = it)
            })
            text != null -> ({ BodyText(linked(text, query, actions.link.takeIf { !chat.request && !m.unconfirmed }), c.ink, it, if (long) 14 else Int.MAX_VALUE) })
            else -> null
        },
        big = big,
        lead = if (m.deleted) ({ Ico(Icons.Block, 16.dp, metaColor) }) else null,
        more = if (long) {
            { Txt(s.readMore, Modifier.combinedClickable(role = Role.Button, onLongClick = actions.long, onClick = actions.expand).heightIn(min = 32.dp).padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 8.dp), Q.t.bodyStrong) }
        } else {
            null
        },
        meta = if (pill) null else meta,
    )
}

@Composable
private fun BodyText(text: AnnotatedString, color: Color, onLayout: (TextLayoutResult) -> Unit, lines: Int = Int.MAX_VALUE) =
    BasicText(text.withEmojiFont(), style = Q.t.body.merge(color = color), onTextLayout = onLayout, maxLines = lines)

/** Links lose their "https://" on screen. The whole address is shown before it opens. Strangers' links stay text. */
@Composable
private fun linked(text: String, query: String, open: ((String) -> Unit)?): AnnotatedString {
    val styles = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))
    if (open == null || !LINK.containsMatchIn(text)) return marked(text, query)
    val parts = ArrayList<Pair<String, String?>>()
    var at = 0
    for (match in LINK.findAll(text)) {
        val url = match.value.trimEnd('.', ',', ')', '!', '?', ';', ':', '»', '"')
        parts += text.substring(at, match.range.first) to null
        parts += url.substringAfter("://") to url
        at = match.range.first + url.length
    }
    parts += text.substring(at) to null
    val shown = parts.map { (t, url) -> marked(t, query) to url }
    return buildAnnotatedString {
        for ((t, url) in shown) {
            if (url == null) append(t) else withLink(LinkAnnotation.Clickable(url, styles) { open(url) }) { append(t) }
        }
    }
}

@Composable
private fun Meta(m: MessageItem, color: Color) {
    val failed = m.status == MessageStatus.FAILED && m.mine && m.plain
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        val edited = if (m.editedAtMs != null && m.plain) Q.s.edited + " " else ""
        Txt(edited + Q.s.time(momentOf(m.atMs)), style = Q.t.time.copy(lineHeight = META_LINE), color = if (failed) Q.c.error else color, lines = 1)
        if (m.mine && !m.deleted) Tick(m.status, color, Modifier.semantics { })
    }
}

/**
 * Puts the parts of a bubble under each other and the time into the last line of text if there is room, otherwise
 * below it.
 */
@Composable
private fun BubbleLayout(
    modifier: Modifier,
    maxWidth: Dp,
    width: Dp?,
    quote: (@Composable () -> Unit)?,
    media: (@Composable () -> Unit)?,
    file: (@Composable () -> Unit)?,
    text: (@Composable (onLayout: (TextLayoutResult) -> Unit) -> Unit)?,
    big: Boolean,
    lead: (@Composable () -> Unit)?,
    more: (@Composable () -> Unit)?,
    meta: (@Composable () -> Unit)?,
) {
    val layout = remember { arrayOfNulls<TextLayoutResult>(1) }
    val none: @Composable () -> Unit = {}
    Layout(
        contents = listOf(
            quote ?: none, media ?: none, file ?: none,
            { if (text != null) text { layout[0] = it } },
            lead ?: none, more ?: none, meta ?: none,
        ),
        modifier = modifier,
    ) { parts, _ ->
        val (quotes, medias, files, texts, leads) = parts
        val mores = parts[5]
        val metas = parts[6]
        val padX = if (big) 8.dp.roundToPx() else 12.dp.roundToPx()
        val padTop = if (big) 4.dp.roundToPx() else 7.dp.roundToPx()
        val padBottom = if (big) 24.dp.roundToPx() else 7.dp.roundToPx()
        val max = (width ?: maxWidth).roundToPx()
        val loose = Constraints()
        val metaP = metas.firstOrNull()?.measure(loose)
        val leadP = leads.firstOrNull()?.measure(loose)
        val indent = if (leadP != null) leadP.width + 6.dp.roundToPx() else 0
        val room = max - 2 * padX - indent
        val textP = texts.firstOrNull()?.measure(Constraints(maxWidth = room))
        val clamped = mores.isNotEmpty()
        var textWidth = textP?.width ?: 0
        var textHeight = textP?.height ?: 0
        if (textP != null && metaP != null && !big && !clamped) {
            val lines = layout[0]!!
            val end = kotlin.math.ceil(lines.getLineRight(lines.lineCount - 1)).toInt()
            val need = end + 10.dp.roundToPx() + metaP.width
            if (need <= room) {
                textWidth = maxOf(textWidth, need)
            } else {
                textWidth = room
                textHeight += kotlin.math.round(lines.getLineBottom(0) - lines.getLineTop(0)).toInt()
            }
        }
        fun wish(m: androidx.compose.ui.layout.Measurable) = minOf(m.maxIntrinsicWidth(Constraints.Infinity), max)
        val full = width?.roundToPx() ?: maxOf(
            if (textP != null) textWidth + indent + 2 * padX else 0,
            maxOf(quotes.maxOfOrNull { wish(it) } ?: 0, files.maxOfOrNull { wish(it) } ?: 0),
            if (metaP != null) metaP.width + 22.dp.roundToPx() else 0,
            64.dp.roundToPx(),
        )
        val fill = Constraints.fixedWidth(full)
        val quoteP = quotes.firstOrNull()?.measure(fill)
        val mediaP = medias.firstOrNull()?.measure(fill)
        val fileP = files.firstOrNull()?.measure(Constraints(maxWidth = minOf(full, 290.dp.roundToPx())))
        val moreP = mores.firstOrNull()?.measure(fill)
        val above = (quoteP?.height ?: 0) + (mediaP?.height ?: 0) + (fileP?.height ?: 0)
        val textBlock = if (textP != null) padTop + textHeight + if (clamped) 0 else padBottom else 0
        val height = above + textBlock + (moreP?.height ?: 0)
        layout(full, height) {
            var y = 0
            for (p in listOfNotNull(quoteP, mediaP, fileP)) {
                p.placeRelative(0, y)
                y += p.height
            }
            if (textP != null) {
                leadP?.placeRelative(padX, y + padTop + 3.dp.roundToPx())
                textP.placeRelative(padX + indent, y + padTop)
                y += textBlock
            }
            moreP?.placeRelative(0, y)
            metaP?.placeRelative(full - 11.dp.roundToPx() - metaP.width, height - 6.dp.roundToPx() - metaP.height)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuoteBlock(core: AppCore, chat: ChatItem, q: QuoteItem, back: Color, actions: BubbleActions) = Row(
    Modifier.padding(start = 5.dp, end = 5.dp, top = 5.dp).clip(RoundedCornerShape(13.dp)).background(back)
        .combinedClickable(role = Role.Button, onLongClick = actions.long) { actions.quote(q.id) }.heightIn(min = 44.dp)
        .padding(start = 10.dp, end = if (q.message?.photos.isNullOrEmpty()) 10.dp else 5.dp, top = 6.dp, bottom = 6.dp),
    Arrangement.spacedBy(10.dp),
    Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Txt(if (q.mine == true) Q.s.you else chat.name, style = Q.t.labelStrong, lines = 1)
        Txt(q.message?.let(Q.s::summary) ?: Q.s.messageDeleted, style = Q.t.small.copy(lineHeight = Q.t.labelStrong.lineHeight), lines = 1)
    }
    q.message?.takeIf { it.plain }?.photos?.firstOrNull()?.let { p ->
        Picture(core, p, 36.dp, Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)))
    }
}

private class Cell(val ratio: Float)

/** How many photos stand side by side, and in what shape. */
private fun plan(photos: List<PhotoItem>): List<List<Cell>> {
    val wide = photos.map { it.ratio > 1f }
    return when (photos.size) {
        1 -> listOf(listOf(Cell(photos[0].ratio.coerceIn(.78f, 1.7f))))
        2 -> if (wide[0] && wide[1]) listOf(listOf(Cell(1.75f)), listOf(Cell(1.75f))) else listOf(listOf(Cell(.8f), Cell(.8f)))
        3 -> listOf(listOf(Cell(1.6f)), listOf(Cell(1.15f), Cell(1.15f)))
        4 -> List(2) { listOf(Cell(1.1f), Cell(1.1f)) }
        else -> listOf(List(2) { Cell(1.15f) }, List(3) { Cell(.95f) })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Album(core: AppCore, m: MessageItem, actions: BubbleActions) = Box(Modifier.clip(RoundedCornerShape(14.dp))) {
    val sending = m.status == MessageStatus.SENDING
    val waiting = m.photos.filter { it.state == PhotoState.ON_SERVER }
    val loading = m.photos.any { it.state == PhotoState.LOADING }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        var i = 0
        for (row in plan(m.photos)) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (cell in row) {
                    val n = i++
                    val photo = m.photos[n]
                    val label = "${Q.s.openPhoto} ${n + 1}"
                    Box(
                        Modifier.weight(1f).aspectRatio(cell.ratio).background(Q.c.s2)
                            .combinedClickable(role = Role.Button, onLongClick = actions.long) { if (photo.state == PhotoState.READY) actions.photo(photo) }
                            .semantics { contentDescription = label },
                        Alignment.Center,
                    ) {
                        Picture(core, photo, if (row.size == 1) 300.dp else 190.dp, Modifier.fillMaxSize())
                        if (n == 4 && m.photos.size > 5) {
                            Box(Modifier.fillMaxSize().background(Color(0x80000000)), Alignment.Center) {
                                Txt("+${m.photos.size - 5}", style = Q.t.bodyStrong.copy(fontSize = 24.dp.fixedSp()), color = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
    val cover = Modifier.matchParentSize().background(Color(0x470E0E0C))
    when {
        sending -> Box(cover.combinedClickable(onClickLabel = Q.s.cancelSending, role = Role.Button, onLongClick = actions.long, onClick = actions.cancel), Alignment.Center) {
            ProgressTile(m.progress) { Ico(Icons.Close, color = Color.White) }
        }
        loading -> Box(cover, Alignment.Center) { ProgressTile(m.progress) { Ico(Icons.ArrowDownward, color = Color.White) } }
        waiting.isNotEmpty() -> Box(cover.combinedClickable(role = Role.Button, onLongClick = actions.long, onClick = actions.download), Alignment.Center) {
            Row(
                Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xA80E0E0C)).padding(horizontal = 14.dp, vertical = 12.dp),
                Arrangement.spacedBy(8.dp),
                Alignment.CenterVertically,
            ) {
                Ico(Icons.ArrowDownward, 20.dp, Color.White)
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    val one = Q.t.smallMedium.copy(fontSize = 14.dp.fixedSp(), lineHeight = 1.em)
                    Txt(Q.s.size(waiting.sumOf { it.sizeBytes }), Modifier.tightLine(14.dp), one, color = Color.White)
                    waiting.mapNotNull { it.expiresAtMs }.minOrNull()?.let {
                        Txt(Q.s.until(momentOf(it)), Modifier.alpha(.9f).tightLine(12.dp), one.copy(fontSize = 12.dp.fixedSp(), fontWeight = FontWeight.Normal), Color.White)
                    }
                }
            }
        }
        m.photos.any { it.state == PhotoState.EXPIRED } -> Box(cover.padding(16.dp), Alignment.Center) {
            Txt(Q.s.expired, Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xA80E0E0C)).padding(horizontal = 14.dp, vertical = 10.dp), Q.t.small, Color.White)
        }
    }
}

/** The edge of a rounded tile fills up with the progress. */
@Composable
private fun ProgressTile(percent: Int, content: @Composable () -> Unit) {
    val path = remember { Path() }
    val part = remember { Path() }
    val measure = remember { PathMeasure() }
    Box(
        Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xA80E0E0C)).drawBehind {
            val a = 4.dp.toPx()
            path.rewind()
            path.addRoundRect(RoundRect(a, a, size.width - a, size.height - a, CornerRadius(13.dp.toPx())))
            measure.setPath(path, false)
            part.rewind()
            measure.getSegment(0f, measure.length * percent / 100f, part, true)
            drawPath(part, Color.White, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
        },
        Alignment.Center,
    ) { content() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileBlock(m: MessageItem, f: FileItem, tile: Color, metaColor: Color, alone: Boolean, actions: BubbleActions) {
    val sending = m.status == MessageStatus.SENDING
    val loading = f.state == PhotoState.LOADING
    Column(Modifier.padding(bottom = if (alone) 20.dp else 0.dp)) {
        Row(
            Modifier.combinedClickable(role = Role.Button, onLongClick = actions.long) { if (sending) actions.cancel() else actions.file(f) }
                .padding(start = 9.dp, top = 9.dp, end = 14.dp, bottom = 4.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            Tile(RoundedCornerShape(13.dp), tile, Modifier.size(46.dp)) {
                Ico(if (sending) Icons.Close else if (f.state == PhotoState.ON_SERVER) Icons.ArrowDownward else Icons.Draft)
            }
            Column(Modifier.weight(1f)) {
                FileName(f.name)
                val size = Q.s.size(f.sizeBytes)
                Txt(if (sending || loading) Q.s.progressOf(m.progress, size) else size, style = Q.t.labelPlain.copy(lineHeight = FILE_LINE), color = metaColor, lines = 1)
            }
        }
    }
}


@Composable
private fun FileName(name: String, modifier: Modifier = Modifier) {
    val cut = (name.lastIndexOf('.').let { if (it < 0) name.length else it } - 5).coerceAtLeast(0)
    val style = Q.t.bodyMedium.copy(lineHeight = Q.t.h18.lineHeight)
    Row(modifier) {
        Txt(name.substring(0, cut), Modifier.weight(1f, fill = false), style, lines = 1)
        Txt(name.substring(cut), style = style, lines = 1)
    }
}

/** A line between the messages. */
@Composable
fun ColumnScope.NoteLine(text: AnnotatedString) = Txt(
    text,
    Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 24.dp, vertical = 10.dp).widthIn(max = 320.dp),
    Q.t.labelPlain.copy(lineHeight = HINT_LINE),
    Q.c.ink2,
    androidx.compose.ui.text.style.TextAlign.Center,
)
