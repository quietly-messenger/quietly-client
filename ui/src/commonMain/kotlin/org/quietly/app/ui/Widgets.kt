package org.quietly.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.quietly.app.core.ChatItem

@Composable
fun Txt(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = Q.t.body,
    color: Color = Q.c.ink,
    align: TextAlign = TextAlign.Unspecified,
    lines: Int = Int.MAX_VALUE,
) = Txt(AnnotatedString(text), modifier, style, color, align, lines)

@Composable
fun Txt(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = Q.t.body,
    color: Color = Q.c.ink,
    align: TextAlign = TextAlign.Unspecified,
    lines: Int = Int.MAX_VALUE,
) = BasicText(text.withEmojiFont(), modifier, style.merge(color = color, textAlign = align), overflow = TextOverflow.Ellipsis, maxLines = lines)

/** Text with parts in semibold and the ink colour. */
@Composable
fun strong(vararg parts: Pair<String, Boolean>): AnnotatedString {
    val ink = Q.c.ink
    return buildAnnotatedString {
        for ((text, bold) in parts) {
            if (bold) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = ink)) { append(text) } else append(text)
        }
    }
}

@Composable
fun Ico(icon: ImageVector, size: Dp = 24.dp, color: Color = Q.c.ink, modifier: Modifier = Modifier) =
    Image(icon, null, modifier.size(size), colorFilter = ColorFilter.tint(color))

@Composable
fun IconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 24.dp,
    color: Color = Q.c.ink,
    radius: Dp = 14.dp,
) = Box(
    modifier.size(size).clip(RoundedCornerShape(radius)).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
    Alignment.Center,
) { Ico(icon, iconSize, color) }

/** The logo on its tile. */
@Composable
fun Mark(size: Dp, modifier: Modifier = Modifier) = Image(
    Icons.Logo, null,
    modifier.size(size).clip(RoundedCornerShape(percent = 28)).background(Color(0xFF0B0B0A)),
)

// Light background, light letters, dark background, dark letters. The first is the user's own.
private val avatarColours = listOf(
    listOf(0xFF16150F, 0xFFFFC800, 0xFFFFC800, 0xFF16150F), listOf(0xFFF6D9CF, 0xFF7A2E17, 0xFF5A2A1B, 0xFFFFCDBD),
    listOf(0xFFD5E3F7, 0xFF1F4478, 0xFF22395C, 0xFFC6DCFB), listOf(0xFFDDE8CF, 0xFF3C5416, 0xFF34461A, 0xFFD9ECBF),
    listOf(0xFFE6DBF3, 0xFF54327F, 0xFF432F5E, 0xFFE2D2F8), listOf(0xFFFBE3B0, 0xFF6B4700, 0xFF54400E, 0xFFFFE2A0),
    listOf(0xFFCFE9E6, 0xFF0F5651, 0xFF17443F, 0xFFBFEDE7), listOf(0xFFF4D6E3, 0xFF7B2350, 0xFF57263F, 0xFFFBCBE0),
)

/** Colours 1 to 7 for other people, from the account number. */
fun colourOf(id: String): Int = 1 + (id.fold(0) { h, c -> h * 31 + c.code } and 0x7fffffff) % (avatarColours.size - 1)

fun initials(name: String): String =
    name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.first().uppercase() }

@Composable
fun Avatar(name: String, colour: Int, size: Dp = 52.dp, modifier: Modifier = Modifier) {
    val c = avatarColours[colour.coerceIn(avatarColours.indices)]
    val dark = if (Q.c.dark) 2 else 0
    val font = when {
        size >= 80.dp -> 32.dp
        size >= 52.dp -> 18.dp
        size >= 40.dp -> 15.dp
        else -> 13.dp
    }
    Box(modifier.size(size).clip(RoundedCornerShape(percent = 30)).background(Color(c[dark])).clearAndSetSemantics {}, Alignment.Center) {
        Txt(initials(name), style = Q.t.bodyStrong.copy(fontSize = font.fixedSp(), lineHeight = font.fixedSp()), color = Color(c[dark + 1]), lines = 1)
    }
}

@Composable
fun Avatar(chat: ChatItem, size: Dp = 52.dp) = Avatar(chat.name, chat.colour, size)

// ---- bars and rows ----

@Composable
fun Bar(title: String, onBack: (() -> Unit)?, close: Boolean = false, line: Boolean = false, right: @Composable RowScope.() -> Unit = {}) {
    val colors = Q.c
    Column(Modifier.background(colors.bg)) {
        Row(
            Modifier.fillMaxWidth().padding(top = LocalBars.current.top).heightIn(min = if (LocalWide.current) 60.dp else 64.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) IconButton(if (close) Icons.Close else Icons.ArrowBack, Q.s.back, onBack)
            Txt(title, Modifier.weight(1f).padding(start = 4.dp).semantics { heading() }, Q.t.h18, lines = 1)
            right()
        }
        if (line) Box(Modifier.fillMaxWidth().height(1.dp).background(colors.line))
    }
}

@Composable
fun Scroll(modifier: Modifier = Modifier, bottom: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = LocalBars.current.bottom + bottom), content = content)

@Composable
fun SectionLabel(text: String) = Txt(
    text,
    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp).semantics { heading() },
    Q.t.label,
    Q.c.ink2,
)

@Composable
fun Line(top: Dp = 8.dp) = Box(Modifier.padding(start = 20.dp, end = 20.dp, top = top, bottom = 8.dp).fillMaxWidth().height(1.dp).background(Q.c.line))

/** A row of the settings: icon, title, explanation and something at the end. */
@Composable
fun SettingRow(
    icon: ImageVector,
    title: String,
    hint: String? = null,
    hintBad: Boolean = false,
    tall: Boolean = false,
    onClick: (() -> Unit)? = null,
    role: Role = Role.Button,
    lead: (@Composable () -> Unit)? = null,
    end: @Composable RowScope.() -> Unit = { if (onClick != null) Ico(Icons.ChevronRight, color = Q.c.ink2) },
) = Row(
    Modifier.fillMaxWidth()
        .then(if (onClick != null) Modifier.clickable(role = role, onClick = onClick) else Modifier)
        .heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = if (tall) 16.dp else 10.dp),
    Arrangement.spacedBy(16.dp),
    if (tall) Alignment.Top else Alignment.CenterVertically,
) {
    if (lead != null) lead() else Ico(icon, color = Q.c.ink2)
    Column(Modifier.weight(1f)) {
        Txt(title, style = (if (tall) Q.t.bodyStrong else Q.t.body).copy(lineHeight = Q.t.tiny.lineHeight))
        if (hint != null) Txt(hint, Modifier.padding(top = if (tall) 4.dp else 1.dp), Q.t.small, if (hintBad) Q.c.error else Q.c.ink2)
    }
    if (tall) Box(Modifier.align(Alignment.CenterVertically)) { this@Row.end() } else end()
}

@Composable
fun Switch(on: Boolean) {
    val fast = LocalMotion.current
    val c = Q.c
    val x by animateDpAsState(if (on) 24.dp else 7.dp, if (fast) Motion.fast() else tween(0))
    val d by animateDpAsState(if (on) 22.dp else 16.dp, if (fast) Motion.fast() else tween(0))
    val track by animateColorAsState(if (on) c.yellow else c.s2)
    Box(
        Modifier.size(52.dp, 32.dp).clip(RoundedCornerShape(11.dp)).background(track)
            .border(2.dp, if (on) c.yellow else c.ink2, RoundedCornerShape(11.dp)),
        Alignment.CenterStart,
    ) { Box(Modifier.offset(x = x).size(d).clip(RoundedCornerShape(if (on) 7.dp else 6.dp)).background(if (on) c.onYellow else c.ink2)) }
}

@Composable
fun SwitchRow(icon: ImageVector, title: String, hint: String?, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth()
        .clickable(role = Role.Switch) { onChange(!on) }
        .semantics { toggleableState = if (on) ToggleableState.On else ToggleableState.Off }
        .heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 10.dp),
    Arrangement.spacedBy(16.dp),
    Alignment.CenterVertically,
) {
    Ico(icon, color = Q.c.ink2)
    Column(Modifier.weight(1f)) {
        Txt(title, style = Q.t.body.copy(lineHeight = Q.t.tiny.lineHeight))
        if (hint != null) Txt(hint, Modifier.padding(top = 1.dp), Q.t.small, Q.c.ink2)
    }
    Switch(on)
}

// ---- buttons ----

enum class ButtonLook { PRIMARY, PLAIN, DANGER, GHOST }

@Composable
fun Button(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    look: ButtonLook = ButtonLook.PLAIN,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    small: Boolean = false,
) {
    val c = Q.c
    val (back, front) = when {
        !enabled -> c.s1 to c.ink2
        look == ButtonLook.PRIMARY -> c.yellow to c.onYellow
        look == ButtonLook.DANGER -> c.error to c.bg
        look == ButtonLook.GHOST -> Color.Transparent to c.ink
        else -> c.s2 to c.ink
    }
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    val size by animateFloatAsState(if (down && LocalMotion.current) .98f else 1f, Motion.fast())
    val shape = RoundedCornerShape(if (small) 12.dp else 14.dp)
    Row(
        modifier.scale(size).clip(shape).background(back)
            .clickable(source, androidx.compose.foundation.LocalIndication.current, enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = if (small) 40.dp else 48.dp)
            .padding(horizontal = if (small) 12.dp else 18.dp, vertical = if (small) 6.dp else 8.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        Alignment.CenterVertically,
    ) {
        if (icon != null) Ico(icon, color = front)
        Txt(text, style = if (small) Q.t.smallMedium else Q.t.bodyStrong, color = front, align = TextAlign.Center)
    }
}

@Composable
fun Badge(count: Int, muted: Boolean = false) {
    val font = Q.t.scale.fs12
    val h = (font * 1.84f).dp
    Box(
        Modifier.widthIn(min = h).height(h).clip(RoundedCornerShape((font * .66f).dp)).background(if (muted) Q.c.s2 else Q.c.yellow).padding(horizontal = 6.dp),
        Alignment.Center,
    ) {
        Txt(
            if (count > 999) "999+" else count.toString(),
            style = Q.t.time.copy(fontWeight = FontWeight.SemiBold),
            color = if (muted) Q.c.ink2 else Q.c.onYellow,
            lines = 1,
        )
    }
}

@Composable
fun Spinner(size: Dp = 22.dp) {
    val turn = if (LocalMotion.current) {
        rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(800, easing = LinearEasing), RepeatMode.Restart)).value
    } else {
        0f
    }
    val c = Q.c
    Canvas(Modifier.size(size)) {
        val w = 3.dp.toPx()
        val inset = w / 2
        val box = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w)
        val at = androidx.compose.ui.geometry.Offset(inset, inset)
        drawArc(c.s2, 0f, 360f, false, at, box, style = Stroke(w))
        drawArc(c.ink, turn - 135f, 90f, false, at, box, style = Stroke(w, cap = StrokeCap.Butt))
    }
}

@Composable
fun EmptyState(title: String?, text: String, modifier: Modifier = Modifier, head: @Composable () -> Unit = {}, actions: (@Composable RowScope.() -> Unit)? = null) = Column(
    modifier.widthIn(max = 320.dp).padding(horizontal = 24.dp, vertical = 32.dp),
    Arrangement.spacedBy(8.dp),
    Alignment.CenterHorizontally,
) {
    head()
    if (title != null) Txt(title, Modifier.padding(top = 8.dp).semantics { heading() }, Q.t.h18, align = TextAlign.Center)
    Txt(text, style = Q.t.small.copy(lineHeight = Q.t.bodyLoose.lineHeight), color = Q.c.ink2, align = TextAlign.Center)
    if (actions != null) Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp), content = actions)
}

/** A strip across the screen, such as "no network". */
@Composable
fun Strip(text: String, icon: ImageVector? = null, back: Color = Q.c.s1, lead: (@Composable () -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().background(back).padding(horizontal = 16.dp, vertical = 10.dp),
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    if (lead != null) lead() else if (icon != null) Ico(icon, 20.dp, Q.c.ink2)
    Txt(text, Modifier.weight(1f), Q.t.small)
}

/** A strip that leads somewhere and can be closed. */
@Composable
fun ActionStrip(text: String, icon: ImageVector, onClick: () -> Unit, onClose: (() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().background(Q.c.s1).padding(end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Row(
        Modifier.weight(1f).clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Ico(icon, 20.dp, Q.c.ink2)
        Txt(text, Modifier.weight(1f), Q.t.small)
        Ico(Icons.ChevronRight, 20.dp, Q.c.ink2)
    }
    if (onClose != null) IconButton(Icons.Close, Q.s.close, onClose, iconSize = 20.dp, color = Q.c.ink2)
}

@Composable
fun Tab(text: String, on: Boolean, onClick: () -> Unit, filled: Boolean = false) = Box(
    Modifier.clip(RoundedCornerShape(12.dp)).background(if (on) Q.c.ink else if (filled) Q.c.s1 else Color.Transparent)
        .clickable(role = Role.Tab, onClick = onClick).semantics { toggleableState = if (on) ToggleableState.On else ToggleableState.Off }
        .heightIn(min = 40.dp).padding(horizontal = 14.dp),
    Alignment.Center,
) { Txt(text, style = Q.t.smallMedium.copy(lineHeight = Q.t.body.lineHeight), color = if (on) Q.c.bg else if (filled) Q.c.ink else Q.c.ink2, lines = 1) }

@Composable
fun MenuItem(icon: ImageVector, text: String, danger: Boolean = false, hint: String? = null, tall: Boolean = false, onClick: () -> Unit) {
    val color = if (danger) Q.c.error else Q.c.ink
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = if (tall) 64.dp else 50.dp).padding(horizontal = 18.dp, vertical = 6.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        Ico(icon, color = if (danger) Q.c.error else Q.c.ink2)
        Column(Modifier.weight(1f)) {
            Txt(text, color = color)
            if (hint != null) Txt(hint, style = Q.t.small.copy(lineHeight = Q.t.label.lineHeight), color = Q.c.ink2)
        }
    }
}

// ---- forms ----

/** The column of a form: 440 dp at most in a wide window. */
@Composable
fun Form(modifier: Modifier = Modifier, center: Boolean = false, top: Dp = 8.dp, bottom: Dp = 24.dp, gap: Dp = 14.dp, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.padding(start = 20.dp, end = 20.dp, top = top, bottom = bottom),
    Arrangement.spacedBy(gap),
    if (center) Alignment.CenterHorizontally else Alignment.Start,
    content,
)

@Composable
fun Title(text: String, center: Boolean = false) =
    Txt(text, Modifier.semantics { heading() }, Q.t.h22.copy(letterSpacing = HEAD_SPACING), align = if (center) TextAlign.Center else TextAlign.Unspecified)

@Composable
fun Para(text: String, center: Boolean = false, color: Color = Q.c.ink2) = Para(AnnotatedString(text), center, color)

@Composable
fun Para(text: AnnotatedString, center: Boolean = false, color: Color = Q.c.ink2) =
    Txt(text, style = Q.t.bodyLoose, color = color, align = if (center) TextAlign.Center else TextAlign.Unspecified)

/** The line under a field. It moves closer to the field than the next part of the form. */
@Composable
fun Hint(text: String, bad: Boolean = false, modifier: Modifier = Modifier) = Txt(
    text,
    modifier.pullUp(6.dp).padding(horizontal = 4.dp),
    Q.t.small.copy(lineHeight = HINT_LINE),
    if (bad) Q.c.error else Q.c.ink2,
)

@Composable
fun ColumnScope.Grow() = Spacer(Modifier.weight(1f))

@Composable
fun Tile(shape: Shape, color: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Box(modifier.clip(shape).background(color), Alignment.Center) { content() }

@Composable
fun Info(icon: ImageVector, title: String, text: String) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Q.c.s1).padding(horizontal = 16.dp, vertical = 14.dp),
    Arrangement.spacedBy(14.dp),
) {
    Ico(icon, color = Q.c.ink2)
    Column(Modifier.weight(1f)) {
        Txt(title, style = Q.t.bodyStrong.copy(lineHeight = Q.t.label.lineHeight))
        Txt(text, Modifier.padding(top = 2.dp), Q.t.small.copy(lineHeight = HINT_LINE), Q.c.ink2)
    }
}

@Composable
fun Gap(w: Dp) = Spacer(Modifier.width(w))

/** Like a negative margin on top. */
fun Modifier.pullUp(by: Dp) = layout { measurable, constraints ->
    val p = measurable.measure(constraints)
    val px = by.roundToPx()
    layout(p.width, (p.height - px).coerceAtLeast(0)) { p.place(0, -px) }
}

@Composable
fun Modifier.clickableButton(label: String, onClick: () -> Unit) = clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }

/** Text with no space above or below its line, which the font would add. */
fun Modifier.tightLine(height: Dp) = height(height).wrapContentHeight(unbounded = true)
