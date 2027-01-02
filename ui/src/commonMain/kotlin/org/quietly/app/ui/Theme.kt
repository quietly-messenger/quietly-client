package org.quietly.app.ui

import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.jetbrains.compose.resources.Font
import org.quietly.app.resources.Res
import org.quietly.app.resources.inter_medium
import org.quietly.app.resources.inter_regular
import org.quietly.app.resources.inter_semibold

/** The colour roles of the approved design. Names follow its style sheet, so that both can be compared. */
@Immutable
class QuietlyColors(
    val dark: Boolean,
    val bg: Color, val canvas: Color, val s1: Color, val s2: Color, val line: Color,
    val ink: Color, val ink2: Color, val accentInk: Color,
    val incoming: Color, val incomingMeta: Color, val outgoing: Color, val outgoingMeta: Color,
    val incomingQuote: Color, val outgoingQuote: Color,
    val error: Color, val errorBg: Color, val ring: Color,
    val menu: Color, val press: Color, val scrim: Color, val chip: Color,
) {
    val yellow = Color(0xFFFFC800)
    val onYellow = Color(0xFF16150F)
}

val LightColors = QuietlyColors(
    dark = false,
    bg = Color(0xFFFFFFFF), canvas = Color(0xFFEEEEEB), s1 = Color(0xFFF3F3F0), s2 = Color(0xFFE6E6E1), line = Color(0xFFE0E0DB),
    ink = Color(0xFF16150F), ink2 = Color(0xFF5C5B54), accentInk = Color(0xFF725500),
    incoming = Color(0xFFFFFFFF), incomingMeta = Color(0xFF5C5B54), outgoing = Color(0xFFFFE491), outgoingMeta = Color(0xFF63541C),
    incomingQuote = Color(0xFFF1F1EE), outgoingQuote = Color(0xFFF5D56F),
    error = Color(0xFFB3261E), errorBg = Color(0xFFFBEAE8), ring = Color(0xFF16150F),
    menu = Color(0xFFFFFFFF), press = Color(0x1216150F), scrim = Color(0x6B0E0E0C), chip = Color(0xFFFFFFFF),
)

val DarkColors = QuietlyColors(
    dark = true,
    bg = Color(0xFF121211), canvas = Color(0xFF0A0A09), s1 = Color(0xFF1F1F1D), s2 = Color(0xFF2C2C29), line = Color(0xFF292926),
    ink = Color(0xFFF1F0EA), ink2 = Color(0xFFA6A59C), accentInk = Color(0xFFFFD54A),
    incoming = Color(0xFF21211F), incomingMeta = Color(0xFFA6A59C), outgoing = Color(0xFF4A390A), outgoingMeta = Color(0xFFD6C389),
    incomingQuote = Color(0xFF2E2E2B), outgoingQuote = Color(0xFF624E14),
    error = Color(0xFFFF9A8F), errorBg = Color(0xFF3A1D1A), ring = Color(0xFFFFC800),
    menu = Color(0xFF262624), press = Color(0x14FFFFFF), scrim = Color(0x99000000), chip = Color(0xFF2C2C29),
)

/** The photo screens are black in both themes. */
val PhotoColors = QuietlyColors(
    dark = true,
    bg = Color.Black, canvas = Color.Black, s1 = Color(0xFF232321), s2 = Color(0xFF2F2F2C), line = Color(0xFF2F2F2C),
    ink = Color.White, ink2 = Color(0xFFB9B8B0), accentInk = Color(0xFFFFD54A),
    incoming = Color(0xFF232321), incomingMeta = Color(0xFFB9B8B0), outgoing = Color(0xFF4A390A), outgoingMeta = Color(0xFFD6C389),
    incomingQuote = Color(0xFF2F2F2C), outgoingQuote = Color(0xFF624E14),
    error = Color(0xFFFF9A8F), errorBg = Color(0xFF3A1D1A), ring = Color(0xFFFFC800),
    menu = Color(0xFF232321), press = Color(0x1FFFFFFF), scrim = Color(0x99000000), chip = Color(0xFF2F2F2C),
)

/** Text size chosen in the app. The phone's own text size comes on top. Small text grows more than large text. */
enum class TextScale(val fs22: Float, val fs18: Float, val fs16: Float, val fs14: Float, val fs13: Float, val fs12: Float) {
    DEFAULT(22f, 18f, 16f, 14f, 13f, 12f),
    LARGE(25f, 21.6f, 20.2f, 18.8f, 17.2f, 15.6f),
    LARGEST(35f, 30f, 28f, 26f, 25f, 24f),
}

@Immutable
class QuietlyType(inter: FontFamily, val scale: TextScale) {
    private val base = TextStyle(
        fontFamily = inter,
        fontWeight = FontWeight.Normal,
        fontSize = scale.fs16.sp,
        lineHeight = 1.375.em,
        fontFeatureSettings = "calt, ss03",
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None, LineHeightStyle.Mode.Tight),
    )
    val h22 = base.copy(fontWeight = FontWeight.SemiBold, fontSize = scale.fs22.sp, lineHeight = 1.3.em)
    val h18 = base.copy(fontWeight = FontWeight.SemiBold, fontSize = scale.fs18.sp, lineHeight = 1.3.em)
    val body = base
    val bodyLoose = base.copy(lineHeight = 1.5.em)
    val bodyMedium = base.copy(fontWeight = FontWeight.Medium)
    val bodyStrong = base.copy(fontWeight = FontWeight.SemiBold)
    val small = base.copy(fontSize = scale.fs14.sp, lineHeight = 1.43.em)
    val smallMedium = small.copy(fontWeight = FontWeight.Medium)
    val label = base.copy(fontSize = scale.fs13.sp, lineHeight = 1.4.em, fontWeight = FontWeight.Medium)
    val labelPlain = label.copy(fontWeight = FontWeight.Normal)
    val labelStrong = label.copy(fontWeight = FontWeight.SemiBold, lineHeight = 1.36.em)
    val tiny = base.copy(fontSize = scale.fs12.sp, lineHeight = 1.35.em)
    val time = tiny.copy(fontFeatureSettings = TABULAR)
    val code = base.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR_ZERO)

    companion object {
        const val TABULAR = "calt, ss03, tnum"
        const val TABULAR_ZERO = "calt, ss03, tnum, zero"
    }
}

internal val LocalColors = staticCompositionLocalOf { LightColors }
internal val LocalType = staticCompositionLocalOf<QuietlyType> { error("no theme") }
internal val LocalStrings = staticCompositionLocalOf { Strings(english = false) }

/** `Q.c.ink`, `Q.t.body`, `Q.s.search`. */
object Q {
    val c: QuietlyColors @Composable @ReadOnlyComposable get() = LocalColors.current
    val t: QuietlyType @Composable @ReadOnlyComposable get() = LocalType.current
    val s: Strings @Composable @ReadOnlyComposable get() = LocalStrings.current
}

@Composable
fun QuietlyTheme(dark: Boolean, scale: TextScale, strings: Strings, content: @Composable () -> Unit) {
    val inter = FontFamily(
        Font(Res.font.inter_regular, FontWeight.Normal),
        Font(Res.font.inter_medium, FontWeight.Medium),
        Font(Res.font.inter_semibold, FontWeight.SemiBold),
    )
    val type = remember(inter, scale) { QuietlyType(inter, scale) }
    CompositionLocalProvider(LocalType provides type, LocalStrings provides strings) {
        Colors(if (dark) DarkColors else LightColors, content)
    }
}

@Composable
fun Colors(colors: QuietlyColors, content: @Composable () -> Unit) {
    val press = remember(colors) { PressIndication(colors.press, colors.ring) }
    CompositionLocalProvider(
        LocalColors provides colors,
        LocalIndication provides press,
        LocalTextSelectionColors provides TextSelectionColors(handleColor = colors.accentInk, backgroundColor = colors.yellow.copy(alpha = .4f)),
        content = content,
    )
}

/** For text that is part of a drawing, such as the letters in an avatar, and does not grow with the text size. */
@Composable
@ReadOnlyComposable
fun Dp.fixedSp(): TextUnit = with(LocalDensity.current) { this@fixedSp.toSp() }

object Dimens {
    val twoPaneFrom = 840.dp
    val threePaneFrom = 1100.dp
    val listPane = 340.dp
    val sidePane = 340.dp
    const val BUBBLE_MAX = 0.78f
    const val GROUP_MS = 3 * 60_000L
    val swipeReply = 56.dp
}

/** The standard motion scheme of Material 3: nothing bounces. */
object Motion {
    fun <T> fast() = spring<T>(dampingRatio = 0.9f, stiffness = 1400f) // switch, send button, swipe back to place
    fun <T> default() = spring<T>(dampingRatio = 0.9f, stiffness = 700f) // sheet, new bubble, photo opening
    fun <T> slow() = spring<T>(dampingRatio = 0.9f, stiffness = 300f) // full-screen change
}

internal val HEAD_SPACING = (-0.01).em
internal val HINT_LINE = 1.45.em

/** At least two columns. */
val LocalWide = androidx.compose.runtime.compositionLocalOf { false }
internal val FIELD_LINE = 1.625.em
internal val META_LINE = 1.334.em
internal val ONE_LINE = 1.em
internal val DIGIT_SPACING = 0.02.em
internal val CODE_SPACING = 0.08.em
internal val CODE_FIELD_SPACING = 0.05.em
internal val DIGITS_LINE = 1.2.em
internal val DIGITS_SPACING = 0.06.em
internal val FILE_LINE = 1.7.em
