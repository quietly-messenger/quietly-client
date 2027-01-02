package org.quietly.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.quietly.app.core.ChatItem
import org.quietly.app.core.FileItem
import org.quietly.app.core.MessageItem
import org.quietly.app.core.PhotoItem
import org.quietly.app.core.PhotoState
import org.quietly.app.core.Pick
import org.quietly.app.core.Prepared
import kotlin.math.abs

// ---- choosing ----

fun AppUi.pickPhotos(chat: ChatItem, state: ChatState) = pickFrom(PickSource.PHOTOS, chat, state)

private fun AppUi.pickFrom(source: PickSource, chat: ChatItem, state: ChatState) {
    closeOverlay()
    scope.launch { host.pick(source).takeIf { it.isNotEmpty() }?.let { preview(chat, it, state) } }
}

/** The phone's own photo picker shows no other files, so the plus button asks first. A computer has one dialog for all. */
fun AppUi.attach(chat: ChatItem, state: ChatState) {
    if (!host.phone) return pickFrom(PickSource.FILE, chat, state)
    sheet {
        MenuItem(Icons.PhotoLibrary, strings.photos) { pickFrom(PickSource.PHOTOS, chat, state) }
        MenuItem(Icons.PhotoCamera, strings.takePhoto) { pickFrom(PickSource.CAMERA, chat, state) }
        MenuItem(Icons.Draft, strings.file) { pickFrom(PickSource.FILE, chat, state) }
    }
}

const val MAX_PHOTOS = 10

fun AppUi.preview(chat: ChatItem, picks: List<Pick>, state: ChatState) = show(Overlay.Full { Preview(this, chat, picks.take(MAX_PHOTOS), state) })

@Composable
private fun Preview(ui: AppUi, chat: ChatItem, picks: List<Pick>, state: ChatState) {
    val s = ui.strings
    val items = remember { mutableStateListOf<Prepared>() }
    var ready by remember { mutableStateOf(false) }
    var at by remember { mutableStateOf(0) }
    var turn by remember { mutableStateOf(0) } // asFile is a plain field
    val caption = remember { TextFieldState() }
    LaunchedEffect(Unit) {
        for (p in picks) ui.core.prepare(p)?.let { items += it }
        ready = true
        if (items.isEmpty()) {
            ui.closeOverlay()
            ui.say(ui.strings.fileRefused)
        } else if (items.size < picks.size) {
            ui.say(ui.strings.fileRefused)
        }
    }
    val close = {
        ui.core.discard(items.toList())
        ui.closeOverlay()
    }
    var sent by remember { mutableStateOf(false) }
    val send = {
        if (ready && items.isNotEmpty() && !sent) {
            sent = true
            val reply = state.reply?.id
            state.reply = null
            ui.closeOverlay()
            ui.scope.launch { state.conversation.sendPrepared(items.toList(), caption.text.toString().trim(), reply) }
        }
    }
    val focus = if (ui.host.phone) null else rememberFocus() // on a phone the keyboard would cover the photo
    val item = items.getOrNull(at)
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        Row(
            Modifier.fillMaxWidth().padding(top = LocalBars.current.top).heightIn(min = if (LocalWide.current) 60.dp else 64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(Icons.ArrowBack, s.back, close)
            Txt(chat.name, Modifier.weight(1f).padding(start = 4.dp), Q.t.h18, lines = 1)
            if (item != null) {
                IconButton(Icons.Delete, s.removePhoto, {
                    ui.core.discard(listOf(item))
                    items.remove(item)
                    at = 0
                    if (items.isEmpty()) ui.closeOverlay()
                })
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            when {
                item == null -> if (!ready) Spinner(36.dp)
                item.preview != null -> Image(item.preview, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                else -> Column(Modifier.padding(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                    Tile(RoundedCornerShape(20.dp), Q.c.s2, Modifier.size(88.dp)) { Ico(Icons.Draft, 40.dp) }
                    Txt(item.name, style = Q.t.bodyMedium, align = TextAlign.Center)
                }
            }
        }
        if (items.size > 1) Thumbs(items.size, at, { items[it].preview }) { at = it }
        if (item != null) {
            turn.let {
                val photo = item.photoSize
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
                    Arrangement.spacedBy(8.dp, Alignment.End),
                    Alignment.CenterVertically,
                ) {
                    val text = if (item.asFile) s.metadataKept else s.metadataRemoved
                    Txt(if (photo != null) text else "", Modifier.weight(1f), Q.t.labelPlain.copy(lineHeight = Q.t.body.lineHeight), Q.c.ink2)
                    Button(
                        if (item.asFile || photo == null) s.asFile(s.size(item.fileSize)) else s.asPhoto(s.size(photo)),
                        {
                            val next = !item.asFile
                            items.forEach { if (it.photoSize != null) it.asFile = next }
                            turn++
                        },
                        Modifier, enabled = photo != null, small = true,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = LocalBars.current.bottom + 8.dp), Arrangement.spacedBy(6.dp), Alignment.Bottom) {
            Box(Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).background(Q.c.s1)) {
                TextArea(
                    caption, s.caption,
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp).then(if (focus != null) Modifier.focusRequester(focus) else Modifier).onPreviewKeyEvent { e ->
                        val go = focus != null && e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed
                        if (go) send()
                        go
                    },
                )
            }
            RoundButton(Icons.ArrowUpward, s.send, true, ready && items.isNotEmpty(), onClick = send)
        }
    }
}

@Composable
private fun Thumbs(count: Int, at: Int, picture: @Composable (Int) -> ImageBitmap?, onPick: (Int) -> Unit) = Box(Modifier.fillMaxWidth(), Alignment.Center) {
    LazyRow(Modifier.padding(vertical = 8.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy((-2).dp)) {
        itemsIndexed(List(count) { it }) { _, i ->
            val on = i == at
            Box(
                Modifier.size(50.dp).then(if (on) Modifier.border(2.dp, Color(0xFFFFC800), RoundedCornerShape(13.dp)) else Modifier).padding(3.dp)
                    .clip(RoundedCornerShape(10.dp)).background(Q.c.s2).clickable(role = Role.Button) { onPick(i) }.semantics { contentDescription = "${i + 1}" }.alpha(if (on) 1f else .55f),
                Alignment.Center,
            ) { picture(i)?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } ?: Ico(Icons.Draft, 20.dp) }
        }
    }
}

// ---- looking ----

/** Files that install or run something when they are opened. */
private val RUNNABLE = setOf(
    "apk", "apks", "xapk", "aab", "jar", "exe", "msi", "bat", "cmd", "com", "scr", "ps1", "vbs", "js", "jse", "wsf", "hta", "lnk", "reg", "sh", "run", "bin",
    "deb", "rpm", "appimage", "flatpakref", "desktop", "py", "pl", "command", "app", "dmg", "pkg", "html", "htm", "svg", "docm", "xlsm", "pptm",
)

fun AppUi.openFile(chat: ChatItem, m: MessageItem, file: FileItem, state: ChatState) {
    scope.launch {
        when (file.state) {
            PhotoState.READY -> {
                val open = suspend { if (!core.openFile(file)) say(strings.failed) }
                if (file.name.substringAfterLast('.', "").lowercase() in RUNNABLE) ask(strings.runsCode, "${file.name}\n\n${strings.runsCodeText}", strings.openLink, run = open) else open()
            }
            PhotoState.ON_SERVER -> state.conversation.download(m.id)
            PhotoState.EXPIRED -> say(strings.expired)
            PhotoState.LOADING -> Unit
        }
    }
}

fun AppUi.savePhotos(photos: List<PhotoItem>) {
    closeOverlay()
    scope.launch {
        val ok = photos.filter { it.state == PhotoState.READY }.all { core.savePhoto(it) }
        say(if (!ok) strings.failed else if (host.phone) strings.savedToGallery else strings.saved)
    }
}

/** Opens a photo among all photos of the chat that are on this device. */
fun AppUi.openViewer(chat: ChatItem, m: MessageItem, photo: PhotoItem, state: ChatState? = null) {
    scope.launch {
        val near = state?.conversation?.messages?.value?.items?.filter { it.plain }?.flatMap { x -> x.photos.filter { it.state == PhotoState.READY }.map { x to it } }
        val all = near ?: core.sharedPhotos(chat.id, 500).reversed()
        val list = all.ifEmpty { listOf(m to photo) }
        show(Overlay.Full { Viewer(this@openViewer, chat, list, list.indexOfFirst { it.second.id == photo.id }.coerceAtLeast(0), state) })
    }
}

@Composable
private fun Viewer(ui: AppUi, chat: ChatItem, photos: List<Pair<MessageItem, PhotoItem>>, start: Int, state: ChatState?) {
    val s = ui.strings
    val pager = rememberPagerState(start) { photos.size }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var zoomed by remember { mutableStateOf(false) }
    val pull = remember { Animatable(0f) }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val (m, photo) = photos[pager.currentPage.coerceIn(photos.indices)]
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 1f - (abs(pull.value) / 1200f).coerceAtMost(.7f))).focusRequester(focus).focusTarget()
            .onPreviewKeyEvent { e ->
                val to = when (e.key) {
                    Key.DirectionLeft -> pager.currentPage - 1
                    Key.DirectionRight -> pager.currentPage + 1
                    else -> return@onPreviewKeyEvent false
                }
                if (e.type == KeyEventType.KeyDown && to in photos.indices) scope.launch { pager.animateScrollToPage(to) }
                true
            },
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(top = LocalBars.current.top).heightIn(min = if (LocalWide.current) 60.dp else 64.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(Icons.ArrowBack, s.close, { ui.closeOverlay() })
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Txt(if (m.mine) s.you else chat.name, style = Q.t.bodyStrong, lines = 1)
                    Txt(s.dayAndTime(momentOf(m.atMs), LocalNow.current), style = Q.t.labelPlain.copy(lineHeight = Q.t.body.lineHeight), color = Q.c.ink2, lines = 1)
                }
                IconButton(Icons.Download, s.save, { ui.savePhotos(listOf(photo)) })
                if (state != null) {
                    if (chat.canWrite) {
                        IconButton(Icons.Reply, s.reply, {
                            ui.closeOverlay()
                            state.startReply(m)
                        })
                    }
                    IconButton(Icons.Delete, s.delete, { ui.askDelete(m, state) })
                }
            }
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !zoomed, key = { photos[it].second.id }) { i ->
                Zoomable(ui, photos[i].second, onZoom = { zoomed = it }, pull) { ui.closeOverlay() }
            }
            val group = remember(pager.currentPage) { photos.indices.filter { photos[it].first.id == m.id } }
            Column(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = LocalBars.current.bottom + 14.dp).heightIn(min = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                m.text?.let { Txt(it, align = TextAlign.Center, lines = 4) }
                if (group.size > 1) {
                    Thumbs(group.size, group.indexOf(pager.currentPage), { ui.core.thumb(photos[group[it]].second, 44.dp) }) { scope.launch { pager.animateScrollToPage(group[it]) } }
                }
            }
        }
    }
}

/** Pinch and double tap enlarge. A pull up or down closes. */
@Composable
private fun Zoomable(ui: AppUi, photo: PhotoItem, onZoom: (Boolean) -> Unit, pull: Animatable<Float, *>, onClose: () -> Unit) {
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val scope = rememberCoroutineScope()
    fun set(s: Float, o: Offset) {
        scale = s.coerceIn(1f, 6f)
        val x = size.width * (scale - 1) / 2
        val y = size.height * (scale - 1) / 2
        offset = Offset(o.x.coerceIn(-x, x), o.y.coerceIn(-y, y))
        onZoom(scale > 1.01f)
    }
    Box(
        Modifier.fillMaxSize().onSizeChanged { size = it }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { at -> if (scale > 1f) set(1f, Offset.Zero) else set(2.5f, (Offset(size.width / 2f, size.height / 2f) - at) * 1.5f) }) }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var vertical = false
                    var moved = Offset.Zero
                    do {
                        val e = awaitPointerEvent()
                        val fingers = e.changes.count { it.pressed }
                        if (fingers >= 2 || scale > 1f) {
                            val zoom = e.calculateZoom()
                            val center = e.calculateCentroid(useCurrent = false)
                            val middle = Offset(size.width / 2f, size.height / 2f)
                            val about = if (center == Offset.Unspecified) Offset.Zero else center - middle
                            set(scale * zoom, (offset - about) * zoom + about + e.calculatePan())
                            e.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (fingers == 1) {
                            moved += e.calculatePan()
                            if (!vertical && abs(moved.y) > viewConfiguration.touchSlop && abs(moved.y) > 1.5f * abs(moved.x)) vertical = true
                            if (vertical) {
                                scope.launch { pull.snapTo(moved.y) }
                                e.changes.forEach { it.consume() }
                            }
                        }
                    } while (e.changes.any { it.pressed })
                    if (vertical) {
                        if (abs(moved.y) > 90.dp.toPx()) onClose() else scope.launch { pull.animateTo(0f, Motion.default()) }
                    }
                }
            },
        Alignment.Center,
    ) {
        ui.core.thumb(photo, PHOTO_VIEW)?.let {
            Image(
                it, null,
                Modifier.fillMaxSize().graphicsLayer {
                    val k = 1 - (abs(pull.value) / 2400f).coerceAtMost(.25f)
                    scaleX = scale * k
                    scaleY = scale * k
                    translationX = offset.x
                    translationY = offset.y + pull.value
                },
                contentScale = ContentScale.Fit,
            )
        }
    }
}

private val PHOTO_VIEW: Dp = 1000.dp
