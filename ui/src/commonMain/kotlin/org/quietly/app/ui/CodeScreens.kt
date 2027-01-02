package org.quietly.app.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.quietly.app.core.Answer
import org.quietly.app.core.Stage

/** A page of its own with a button at the bottom: as tall as the window, 440 dp wide at most. */
@Composable
fun SoloForm(top: Dp = 8.dp, gap: Dp = 14.dp, content: @Composable ColumnScope.() -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    Column(Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.heightIn(min = this@BoxWithConstraints.maxHeight).widthIn(max = if (LocalWide.current) 440.dp else 2000.dp).fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = top, bottom = LocalBars.current.bottom + 40.dp),
            Arrangement.spacedBy(gap),
            content = content,
        )
    }
}

/** The recovery code in three columns. It cannot be selected or copied. */
@Composable
private fun CodeBox(code: String) {
    val groups = code.chunked(4)
    val columns = if (Q.t.scale == TextScale.LARGEST) 2 else 3
    val style = Q.t.h18.copy(letterSpacing = CODE_SPACING, fontFeatureSettings = QuietlyType.TABULAR_ZERO)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Q.c.s1).padding(horizontal = 22.dp, vertical = 20.dp)
            .clearAndSetSemantics { contentDescription = groups.joinToString(" ") },
        Arrangement.SpaceBetween,
    ) {
        for (c in 0 until columns) {
            Column(Modifier.widthIn(min = (Q.t.scale.fs18 * 4.1f).dp), Arrangement.spacedBy(14.dp)) {
                for (i in c until groups.size step columns) Txt(groups[i], style = style, lines = 1)
            }
        }
    }
}

@Composable
private fun whereFrom(ui: AppUi): AnnotatedString {
    val stage by ui.core.stage.collectAsState()
    val me = (stage as? Stage.Open)?.me
    val security by ui.core.security.collectAsState()
    val since = security.codeSinceMs?.let { Q.s.date(momentOf(it), withYear = true) }
    return strong(
        (if (since == null) Q.s.writeNext else Q.s.writeNextDate) + " " to false,
        me?.username.orEmpty() to true, ", " to false, me?.server.orEmpty() to true, (if (since == null) "" else ", ") to false, since.orEmpty() to true, "." to false,
    )
}

@Composable
private fun rememberCode(ui: AppUi): String {
    val code by produceState("") { value = ui.core.recoveryCode() }
    return code
}

/** Shown once after registration or after new keys, then checked. */
@Composable
fun CodeScreen(ui: AppUi, page: Page) {
    val s = Q.s
    val step = (page.route as Route.Code).step
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        if (step == CodeStep.CHECK) {
            Bar("", ui::back)
            CheckCode(ui, page)
            return@Column
        }
        Box(Modifier.height(if (LocalWide.current) 0.dp else LocalBars.current.top))
        val fresh = step == CodeStep.FRESH
        SoloForm(top = 20.dp) {
            Title(if (fresh) s.newRecoveryCode else s.recoveryCode)
            Para(if (fresh) s.newRecoveryCodeText else s.recoveryCodeText)
            CodeBox(rememberCode(ui))
            Hint(s.noOil)
            Para(whereFrom(ui))
            Para(s.codeIsAccount)
            Grow()
            Button(s.codeWritten, { ui.push(Route.Code(CodeStep.CHECK)) }, look = ButtonLook.PRIMARY)
            if (!fresh) {
                Button(s.later, {
                    ui.core.recoveryLater()
                    ui.home()
                }, look = ButtonLook.GHOST)
            }
        }
    }
}

@Composable
private fun CheckCode(ui: AppUi, page: Page) {
    val s = Q.s
    val third = page.keep("third") { TextFieldState() }
    val seventh = page.keep("seventh") { TextFieldState() }
    val wrong = page.keep("wrong") { mutableStateOf<List<Int>>(emptyList()) }
    val focus = rememberFocus()
    val second = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        snapshotFlow { third.text.toString() to seventh.text.toString() }.drop(1).collect { (a, b) ->
            wrong.value = emptyList()
            if (a.length == 4 && b.isEmpty()) runCatching { second.requestFocus() }
        }
    }
    fun check() {
        ui.scope.launch {
            val bad = ui.core.checkRecoveryGroups(third.text.toString(), seventh.text.toString())
            wrong.value = bad
            if (bad.isNotEmpty()) return@launch
            // From the settings back to where it started, from the first run to the chats.
            if (ui.stack.any { it.route == Route.Chats }) {
                ui.stack.removeAll { it.route is Route.Code }
                ui.say(ui.strings.codeChecked)
            } else {
                ui.home()
            }
        }
    }
    SoloForm {
        Title(s.checkNote)
        Para(s.checkNoteText)
        val input = remember { CodeInput(4, ui.core.entry::tidyCode) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(s.group(3), third, Modifier.weight(1f), 3 in wrong.value, style = codeStyle(), focus = focus, input = input, keyboard = CODE_KEYBOARD)
            Field(s.group(7), seventh, Modifier.weight(1f), 7 in wrong.value, style = codeStyle(), focus = second, input = input, keyboard = CODE_KEYBOARD, onDone = ::check)
        }
        Hint(if (wrong.value.size > 1) s.bothGroupsWrong else wrong.value.firstOrNull()?.let(s::groupWrong) ?: "", true)
        Grow()
        Button(s.done, ::check, look = ButtonLook.PRIMARY)
        Button(s.showCodeAgain, { ui.back() }, look = ButtonLook.GHOST)
    }
}

@Composable
fun codeStyle() = Q.t.code.copy(letterSpacing = CODE_FIELD_SPACING)

/** The code in the settings, after the PIN. */
@Composable
fun RecoveryScreen(ui: AppUi) {
    val s = Q.s
    val security by ui.core.security.collectAsState()
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        Bar(s.recoveryCode, ui::back)
        Scroll(Modifier.weight(1f).fillMaxWidth()) {
            Form(bottom = 8.dp) {
                Para(s.recoverText)
                CodeBox(rememberCode(ui))
                Hint(s.noOil)
                Para(whereFrom(ui))
                if (!security.codeSaved) Button(s.codeWritten, { ui.push(Route.Code(CodeStep.CHECK)) }, look = ButtonLook.PRIMARY)
            }
            if (!ui.core.linking) return@Scroll
            Line()
            SettingRow(Icons.Refresh, s.replaceCode, s.replaceCodeHint, onClick = { ui.push(Route.NewerCode(ResetFrom.SETTINGS)) })
        }
    }
}

internal suspend fun AppUi.replaceCode() {
    swap(Route.Making(Work.NEW_KEYS))
    when (val a = core.resetIdentity()) {
        is Answer.Ok -> swap(Route.Code(CodeStep.FRESH))
        is Answer.No -> {
            stack.removeAll { it.route is Route.Making }
            say(explain(a.why))
        }
    }
}

/** Something takes a while and cannot be interrupted. */
@Composable
fun MakingScreen(page: Page) {
    val s = Q.s
    val (title, text) = when ((page.route as Route.Making).what) {
        Work.REGISTER -> s.makingKeys to s.makingKeysText
        Work.CHECK_CODE -> s.checkingCode to s.checkingCodeText
        Work.RESTORE -> s.restoring to s.restoringText
        Work.NEW_KEYS -> s.newKeys to s.newKeysText
        Work.LINK -> s.waitingForPhone to s.waitingForPhoneText
    }
    Box(Modifier.fillMaxSize().background(Q.c.bg), Alignment.Center) { EmptyState(title, text, head = { Spinner(36.dp) }) }
}

/** Two groups of three digits that have to be the same on both devices. */
@Composable
fun Digits(digits: String) {
    val size = Q.t.scale.fs22 * if (Q.t.scale == TextScale.LARGEST) 1.55f else 2.1f
    val style = Q.t.h22.copy(
        fontSize = androidx.compose.ui.unit.TextUnit(size, androidx.compose.ui.unit.TextUnitType.Sp), lineHeight = DIGITS_LINE, letterSpacing = DIGITS_SPACING,
        fontWeight = FontWeight.SemiBold, fontFeatureSettings = QuietlyType.TABULAR,
    )
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp).clearAndSetSemantics { contentDescription = digits.toList().joinToString(" ") }, Arrangement.spacedBy((size * .45f).dp, Alignment.CenterHorizontally)) {
        for (part in digits.chunked(3)) Txt(part, style = style, lines = 1)
    }
}
