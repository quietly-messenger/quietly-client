package org.quietly.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.quietly.app.core.PinAnswer
import org.quietly.app.core.PinKind
import kotlin.math.roundToInt

/** Rules for a new PIN that need no stored secret. */
object PinRules {
    const val MIN = 6
    const val MAX_DIGITS = 16

    fun weak(pin: String): Boolean {
        for (part in 1..3) if (pin.length % part == 0 && pin.length > part && pin.chunked(part).distinct().size == 1) return true
        return pin in "01234567890123456789" || pin in "98765432109876543210"
    }

    /** One slip on the usual PIN must not be the PIN that erases everything. */
    fun tooClose(pin: String, main: String): Boolean {
        val common = minOf(pin.length, main.length)
        return kotlin.math.abs(pin.length - main.length) + (0 until common).count { pin[it] != main[it] } < 3
    }
}

@Stable
class PinState {
    var digits by mutableStateOf("")
    val field = TextFieldState()
    var error by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var kind by mutableStateOf<PinKind?>(null)
    var shakes by mutableStateOf(0)

    fun fail(text: String) {
        error = text
        digits = ""
        field.clearText()
        shakes++
    }
}

private const val TRIES = 10

@Composable
fun LockScreen(ui: AppUi, page: Page) = PinPage(ui, page, null)

@Composable
fun PinScreen(ui: AppUi, page: Page) = PinPage(ui, page, page.route as Route.Pin)

/** [route] is null on the lock screen. */
@Composable
private fun PinPage(ui: AppUi, page: Page, route: Route.Pin?) {
    val s = Q.s
    val lock = ui.core.lock
    val state = page.keep("pin") { PinState() }
    val security by ui.core.security.collectAsState()
    val tries by lock.state.collectAsState()
    val step = route?.step
    val phone = ui.host.phone
    val kind = if (phone) state.kind ?: route?.kind ?: security.pinKind else PinKind.TEXT
    val asks = step == null || step == PinStep.CURRENT || step == PinStep.BEFORE_LINK
    var now by remember { mutableStateOf(lock.now()) }
    val wait = if (asks) ((tries.waitUntil - now + 999) / 1000).coerceAtLeast(0) else 0
    LaunchedEffect(tries.waitUntil) {
        now = lock.now()
        while (tries.waitUntil > now) {
            delay(200)
            now = lock.now()
        }
    }

    fun accept(pin: String) {
        if (state.busy || wait > 0 || pin.isEmpty()) return
        fun problem(): String? = when (step) {
            PinStep.NEW, PinStep.DURESS_NEW -> when {
                pin.length < PinRules.MIN -> if (kind == PinKind.TEXT) ui.strings.pinTooShortText else ui.strings.pinTooShortDigits
                PinRules.weak(pin) -> ui.strings.pinWeak
                step == PinStep.DURESS_NEW && PinRules.tooClose(pin, route.main) -> ui.strings.pinTooClose
                else -> null
            }
            PinStep.REPEAT, PinStep.DURESS_REPEAT -> if (pin != route.previous) ui.strings.pinNoMatch else null
            else -> null
        }
        problem()?.let { return state.fail(it) }
        ui.scope.launch {
            state.busy = true
            state.error = null
            when (step) {
                null, PinStep.CURRENT, PinStep.BEFORE_LINK -> when (if (step == null) lock.unlock(pin) else lock.confirmPin(pin)) {
                    PinAnswer.OK -> if (route != null) route.then(pin)
                    PinAnswer.WRONG -> state.fail(ui.strings.wrongPin)
                    PinAnswer.FAILED -> state.fail(ui.strings.failed)
                    // For the other answers the page changes by itself: to the lock screen, the passphrase or the start.
                    PinAnswer.WAIT, PinAnswer.LOCKED, PinAnswer.ERASED -> state.digits = ""
                }
                PinStep.NEW -> ui.swap(Route.Pin(PinStep.REPEAT, route.first, kind, previous = pin, then = route.then))
                PinStep.DURESS_NEW -> ui.swap(Route.Pin(PinStep.DURESS_REPEAT, route.first, kind, previous = pin, main = route.main, then = route.then))
                PinStep.REPEAT -> if (lock.setPin(pin, if (phone) kind else PinKind.TEXT)) {
                    route.then(pin)
                } else {
                    val again = Page(Route.Pin(PinStep.NEW, route.first, kind, then = route.then))
                    again.keep("pin") { PinState() }.fail(ui.strings.pinIsDuress)
                    ui.swap(again)
                }
                PinStep.DURESS_REPEAT -> route.then(pin)
            }
            state.busy = false
        }
    }

    val text = kind == PinKind.TEXT
    val (title, hint) = when (step) {
        null -> s.pinEnter to ""
        PinStep.NEW -> s.pinCreate to if (text) s.pinCreateText else s.pinCreateDigits
        PinStep.REPEAT -> s.pinRepeat to ""
        PinStep.CURRENT -> s.pinCurrent to ""
        PinStep.BEFORE_LINK -> s.pinEnter to s.pinBeforeLink
        PinStep.DURESS_NEW -> s.pinDuressNew to if (text) s.pinDuressText else s.pinDuressDigits
        PinStep.DURESS_REPEAT -> s.pinDuressRepeat to ""
    }
    val error = state.error ?: s.lockedAfterThree.takeIf { step == null && tries.lockedAfterThree }
    val left = TRIES - tries.wrong
    val warning = if (asks && phone && security.wipeAfterTen && tries.wrong >= 4) (if (left <= 1) s.lastTry else s.triesLeft(left)) else null
    val message = @Composable { center: Boolean -> Messages(if (state.busy) s.unlockingNow.takeIf { asks } ?: "" else null, wait, error, hint, warning, center, !text) }

    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        if (route == null || route.first) Box(Modifier.height(LocalBars.current.top)) else Bar("", ui::back)
        if (text) {
            SecretForm(
                title, "PIN", state.field, error != null, wait == 0L && !state.busy, mark = step == null, center = step == null,
                button = if (step == null) s.unlock else s.next, onDone = { accept(state.field.text.toString()) }, message = { message(step == null) },
            ) {
                if (step == PinStep.NEW && phone && !security.duress) Button(s.digitsOnly, { state.kind = PinKind.DIGITS }, look = ButtonLook.GHOST, icon = Icons.Dialpad)
            }
        } else {
            val finger = step == null && tries.fingerprintNow && state.digits.isEmpty()
            Pad(ui, state, title, mark = step == null, enabled = wait == 0L && !state.busy, label = if (step == null) s.unlock else s.next, onOk = ::accept, message = { message(true) },
                onFinger = if (finger) ({ ui.scope.launch { lock.unlockWithFingerprint() } }) else null) {
                if (step == PinStep.NEW && !security.duress) { // both PINs are typed in the same place
                    Button(s.pinWithLetters, {
                        state.digits = ""
                        state.error = null
                        state.kind = PinKind.TEXT
                    }, Modifier.padding(bottom = 10.dp), ButtonLook.GHOST, Icons.Keyboard)
                }
            }
        }
    }
}

private fun clock(seconds: Long): String {
    val h = seconds / 3600
    val m = seconds / 60 % 60
    val s = (seconds % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$s" else "$m:$s"
}

@Composable
private fun Messages(busy: String?, wait: Long, error: String?, hint: String, warning: String?, center: Boolean, pad: Boolean) {
    val align = if (center) TextAlign.Center else TextAlign.Unspecified
    val style = Q.t.small.copy(lineHeight = HINT_LINE)
    Column(
        Modifier.widthIn(max = if (pad) 300.dp else 440.dp).heightIn(min = if (pad) 46.dp else 0.dp).semantics { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(6.dp),
        if (center) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        when {
            busy != null -> Txt(busy, style = style, color = Q.c.ink2, align = align)
            wait > 0 -> {
                val line = buildAnnotatedString {
                    append(Q.s.nextTryIn)
                    append(' ')
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontFeatureSettings = QuietlyType.TABULAR)) { append(clock(wait)) }
                }
                Txt(line, style = style, color = Q.c.error, align = align)
                if (warning != null) Txt(warning, style = style, color = Q.c.ink2, align = align)
            }
            else -> {
                if (error != null || hint.isNotEmpty()) Txt(error ?: hint, style = style, color = if (error != null) Q.c.error else Q.c.ink2, align = align)
                if (warning != null) Txt(warning, style = style, color = Q.c.ink2, align = align)
            }
        }
    }
}

/** A PIN with letters, every PIN on a computer, and the passphrase. */
@Composable
fun SecretForm(
    title: String,
    label: String,
    field: TextFieldState,
    bad: Boolean,
    enabled: Boolean,
    mark: Boolean,
    center: Boolean,
    button: String,
    onDone: () -> Unit,
    message: @Composable () -> Unit,
    shown: Boolean = false,
    more: @Composable ColumnScope.() -> Unit = {},
) = BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = LocalBars.current.bottom)) {
    Column(Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).fillMaxWidth(), Arrangement.Center, Alignment.CenterHorizontally) {
        Form(Modifier.widthIn(max = if (LocalWide.current) 440.dp else 2000.dp).fillMaxWidth(), center = center) {
            if (mark) Mark(64.dp)
            Title(title, center)
            SecretField(label, field, Modifier.fillMaxWidth(), bad, enabled, shown, rememberFocus(), onDone)
            message()
            Button(button, onDone, look = ButtonLook.PRIMARY, enabled = enabled)
            more()
        }
    }
}

@Composable
private fun Pad(
    ui: AppUi,
    state: PinState,
    title: String,
    mark: Boolean,
    enabled: Boolean,
    label: String,
    onOk: (String) -> Unit,
    message: @Composable () -> Unit,
    onFinger: (() -> Unit)?,
    above: @Composable ColumnScope.() -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val s = Q.s
    val small = maxHeight < 680.dp
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun type(d: Char) {
        if (!enabled || state.digits.length >= PinRules.MAX_DIGITS) return
        ui.host.buzz()
        state.error = null
        state.digits += d
    }
    fun remove() {
        if (!enabled) return
        ui.host.buzz()
        state.digits = state.digits.dropLast(1)
    }
    fun ok() = if (state.digits.length >= PinRules.MIN) onOk(state.digits) else Unit
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).focusRequester(focus).focusTarget().onPreviewKeyEvent { e ->
            // A keyboard works as well.
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val c = e.utf16CodePoint
            when {
                c in '0'.code..'9'.code -> type(c.toChar())
                e.key == Key.Backspace -> remove()
                e.key == Key.Enter && onFinger == null -> ok()
                else -> return@onPreviewKeyEvent false
            }
            true
        }.padding(start = 24.dp, end = 24.dp, bottom = LocalBars.current.bottom + 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.weight(1f).padding(vertical = 16.dp), Alignment.Center) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (mark) Mark(64.dp)
                Txt(title, Modifier.semantics { heading() }, Q.t.h18.copy(lineHeight = Q.t.tiny.lineHeight), align = TextAlign.Center)
                Dots(state.digits.length, state.shakes)
                message()
            }
        }
        above()
        val w = 76.dp
        val h = if (small) 52.dp else 62.dp
        Column(Modifier.alpha(if (enabled) 1f else .35f), Arrangement.spacedBy(if (small) 8.dp else 10.dp)) {
            for (row in listOf("123", "456", "789", " 0 ")) {
                Row(horizontalArrangement = Arrangement.spacedBy(if (small) 16.dp else 18.dp)) {
                    row.forEachIndexed { i, d ->
                        val size = Modifier.size(w, h)
                        when {
                            d != ' ' -> DigitKey(d, size, small) { type(d) }
                            i == 0 -> if (state.digits.isEmpty()) Box(size) else SignKey(Icons.Backspace, s.deleteDigit, size, small, false, true, ::remove)
                            onFinger != null -> SignKey(Icons.Fingerprint, s.fingerprintShort, size, small, false, enabled, onFinger)
                            else -> SignKey(Icons.Check, label, size, small, state.digits.length >= PinRules.MIN, state.digits.length >= PinRules.MIN, ::ok)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DigitKey(d: Char, modifier: Modifier, small: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val down by source.collectIsPressedAsState()
    Box(
        modifier.clip(RoundedCornerShape(if (small) 17.dp else 20.dp)).background(if (down) Q.c.yellow else Q.c.s1).clickable(source, null, role = Role.Button, onClick = onClick),
        Alignment.Center,
    ) { Txt(d.toString(), style = Q.t.bodyMedium.copy(fontSize = 26.dp.fixedSp(), lineHeight = 32.dp.fixedSp()), color = if (down) Q.c.onYellow else Q.c.ink) }
}

@Composable
private fun SignKey(icon: ImageVector, label: String, modifier: Modifier, small: Boolean, go: Boolean, enabled: Boolean, onClick: () -> Unit) = Box(
    modifier.clip(RoundedCornerShape(if (small) 17.dp else 20.dp)).background(if (go) Q.c.yellow else Color.Transparent)
        .clickable(enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
    Alignment.Center,
) { Ico(icon, color = if (go) Q.c.onYellow else if (enabled) Q.c.ink else Q.c.ink2.copy(alpha = .4f)) }

@Composable
private fun Dots(count: Int, shakes: Int) {
    val shift = remember { Animatable(0f) }
    LaunchedEffect(shakes) {
        if (shakes > 0) {
            shift.animateTo(0f, keyframes {
                durationMillis = 320
                -8f at 64
                7f at 144
                -4f at 224
            })
        }
    }
    val n = maxOf(6, count)
    val many = n > 10
    val label = Q.s.digitsEntered(count)
    Row(
        Modifier.padding(top = 10.dp, bottom = 2.dp).height(16.dp).offset { IntOffset((shift.value * density).roundToInt(), 0) }.semantics { contentDescription = label },
        Arrangement.spacedBy(if (many) 7.dp else 14.dp),
        Alignment.CenterVertically,
    ) {
        for (i in 0 until n) {
            val on = i < count
            val shape = RoundedCornerShape(if (many) 4.dp else 5.dp)
            Box(
                Modifier.size(if (many) 11.dp else 14.dp).scale(if (on) 1.1f else 1f)
                    .then(if (on) Modifier.background(Q.c.ink, shape) else Modifier.border(2.dp, Q.c.ink2, shape)),
            )
        }
    }
}

// ---- passphrase, on a computer only ----

@Composable
fun PhraseScreen(ui: AppUi, page: Page) {
    val route = page.route as Route.Phrase
    val s = Q.s
    val lock = ui.core.lock
    val field = page.keep("field") { TextFieldState() }
    val error = page.keep("error") { mutableStateOf<String?>(null) }
    val busy = page.keep("busy") { mutableStateOf(false) }
    val suggested = page.keep("suggested") { mutableStateOf(false) }
    val step = route.step
    val start = step == PhraseStep.START || step == PhraseStep.AFTER_FIVE

    fun fail(text: String) {
        error.value = text
        suggested.value = false
        field.clearText()
    }

    fun accept() {
        val phrase = field.text.toString().trim()
        if (busy.value || phrase.isEmpty()) return
        ui.scope.launch {
            busy.value = true
            error.value = null
            when (step) {
                PhraseStep.START, PhraseStep.AFTER_FIVE -> when (lock.openWithPassphrase(phrase)) {
                    PinAnswer.WRONG -> fail(ui.strings.phraseWrong)
                    PinAnswer.FAILED -> fail(ui.strings.failed)
                    else -> Unit
                }
                PhraseStep.CURRENT -> if (lock.confirmPassphrase(phrase) == PinAnswer.OK) route.then(phrase) else fail(ui.strings.phraseWrong)
                PhraseStep.NEW, PhraseStep.DURESS_NEW -> when {
                    phrase.length < 12 -> error.value = ui.strings.phraseShort(phrase.length)
                    step == PhraseStep.DURESS_NEW && lock.isPassphrase(phrase) -> fail(ui.strings.phraseIsUsual)
                    else -> ui.swap(Route.Phrase(if (step == PhraseStep.NEW) PhraseStep.REPEAT else PhraseStep.DURESS_REPEAT, route.first, phrase, route.then))
                }
                PhraseStep.REPEAT -> when {
                    phrase != route.previous -> fail(ui.strings.phraseNoMatch)
                    !lock.setPassphrase(phrase) -> fail(ui.strings.phraseIsDuress)
                    else -> route.then(phrase)
                }
                PhraseStep.DURESS_REPEAT -> if (phrase != route.previous) fail(ui.strings.phraseNoMatch) else route.then(phrase)
            }
            busy.value = false
        }
    }

    val (title, hint) = when (step) {
        PhraseStep.START -> s.phraseEnter to s.phraseEnterText
        PhraseStep.AFTER_FIVE -> s.phraseEnter to s.phraseAfterFive
        PhraseStep.NEW -> s.phraseCreate to s.phraseCreateText
        PhraseStep.REPEAT -> s.phraseRepeat to ""
        PhraseStep.CURRENT -> s.phraseCurrent to ""
        PhraseStep.DURESS_NEW -> s.phraseDuress to s.phraseDuressText
        PhraseStep.DURESS_REPEAT -> s.phraseDuressRepeat to ""
    }
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        if (start) Box(Modifier.height(LocalBars.current.top)) else Bar("", if (route.first) null else ({ ui.back() }))
        SecretForm(
            title, s.passphrase, field, error.value != null, !busy.value, mark = start, center = start,
            button = if (start) s.openQuietly else s.next, onDone = ::accept, shown = suggested.value,
            message = {
                val text = when {
                    busy.value && start -> s.opening
                    suggested.value -> s.phraseSixHint
                    else -> error.value ?: hint
                }
                if (text.isNotEmpty()) {
                    Txt(
                        text, Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, Q.t.small.copy(lineHeight = HINT_LINE),
                        if (error.value != null) Q.c.error else Q.c.ink2, if (start) TextAlign.Center else TextAlign.Unspecified,
                    )
                }
            },
        ) {
            if (step == PhraseStep.NEW || step == PhraseStep.DURESS_NEW) {
                Button(s.suggestSix, {
                    error.value = null
                    field.set(lock.suggestPassphrase(s.english))
                    suggested.value = true
                }, icon = Icons.Casino)
            }
        }
    }
}
