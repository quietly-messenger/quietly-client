package org.quietly.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.insert
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Asks for the keyboard once, when a page opens. Screenshots stay without a caret. */
@Composable
fun rememberFocus(ask: Boolean = true): FocusRequester {
    val focus = remember { FocusRequester() }
    if (ask && LocalMotion.current) {
        LaunchedEffect(Unit) {
            delay(120)
            runCatching { focus.requestFocus() }
        }
    }
    return focus
}

/** A labelled field on a grey tile. */
@Composable
fun Field(
    label: String,
    state: TextFieldState,
    modifier: Modifier = Modifier,
    bad: Boolean = false,
    enabled: Boolean = true,
    style: TextStyle = Q.t.body,
    focus: FocusRequester? = null,
    input: InputTransformation? = null,
    output: OutputTransformation? = null,
    keyboard: KeyboardOptions = PLAIN_KEYBOARD,
    multiLine: Boolean = false,
    onDone: () -> Unit = {},
) = FieldTile(label, bad, modifier) { source ->
    BasicTextField(
        state,
        Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier).semantics { contentDescription = label },
        enabled = enabled,
        inputTransformation = input,
        outputTransformation = output,
        textStyle = style.merge(color = Q.c.ink, lineHeight = FIELD_LINE),
        keyboardOptions = keyboard,
        onKeyboardAction = { onDone() },
        lineLimits = if (multiLine) TextFieldLineLimits.MultiLine() else TextFieldLineLimits.SingleLine,
        interactionSource = source,
        cursorBrush = SolidColor(Q.c.ink),
    )
}

@Composable
private fun FieldTile(label: String, bad: Boolean, modifier: Modifier, field: @Composable (MutableInteractionSource) -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val c = Q.c
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.fillMaxWidth().background(if (focused) c.bg else c.s1, shape)
            .border(2.dp, if (focused) c.ink else if (bad) c.error else Color.Transparent, shape)
            .padding(start = 18.dp, end = 18.dp, top = 11.dp, bottom = 12.dp),
    ) {
        Txt(label, style = Q.t.labelPlain.copy(lineHeight = Q.t.body.lineHeight), color = c.ink2)
        Box(Modifier.heightIn(min = 26.dp), Alignment.CenterStart) { field(source) }
    }
}

/** A PIN or passphrase with a button that shows it. The keyboard is told not to learn. */
@Composable
fun SecretField(
    label: String,
    state: TextFieldState,
    modifier: Modifier = Modifier,
    bad: Boolean = false,
    enabled: Boolean = true,
    shownAtFirst: Boolean = false,
    focus: FocusRequester? = null,
    onDone: () -> Unit,
) {
    var shown by remember(shownAtFirst) { mutableStateOf(shownAtFirst) }
    Box(modifier) {
        FieldTile(label, bad, Modifier) { source ->
            Row(Modifier.fillMaxWidth().padding(end = 40.dp), Arrangement.Start, Alignment.CenterVertically) {
                BasicSecureTextField(
                    state,
                    Modifier.weight(1f).then(if (focus != null) Modifier.focusRequester(focus) else Modifier).semantics { contentDescription = label },
                    enabled = enabled,
                    textStyle = Q.t.body.merge(color = Q.c.ink, lineHeight = FIELD_LINE),
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Password, ImeAction.Done),
                    onKeyboardAction = { onDone() },
                    interactionSource = source,
                    cursorBrush = SolidColor(Q.c.ink),
                    textObfuscationMode = if (shown) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                )
            }
        }
        IconButton(
            if (shown) Icons.VisibilityOff else Icons.Visibility,
            if (shown) Q.s.hide else Q.s.show,
            { shown = !shown },
            Modifier.align(Alignment.CenterEnd).padding(end = 6.dp),
            color = Q.c.ink2,
        )
    }
}

val PLAIN_KEYBOARD = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Ascii, ImeAction.Done)
val NAME_KEYBOARD = KeyboardOptions(KeyboardCapitalization.Words, false, KeyboardType.Text, ImeAction.Done)
val CODE_KEYBOARD = KeyboardOptions(KeyboardCapitalization.Characters, false, KeyboardType.Password, ImeAction.Done)

/** Usernames: a–z, 0–9 and _, 32 at most. Capitals become small. */
object UsernameInput : InputTransformation {
    override fun androidx.compose.foundation.text.input.TextFieldBuffer.transformInput() {
        replaceIfChanged(asCharSequence().toString().lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }.take(32))
    }
}

/** A recovery or invite code. What is kept has no gaps; [Groups] shows it in groups of four. */
class CodeInput(private val length: Int, private val tidy: (String) -> String, private val onRaw: (String) -> Unit = {}) : InputTransformation {
    override fun androidx.compose.foundation.text.input.TextFieldBuffer.transformInput() {
        onRaw(asCharSequence().toString()) // a pasted link is more than a code
        replaceIfChanged(tidy(asCharSequence().toString()).take(length))
    }
}

private fun androidx.compose.foundation.text.input.TextFieldBuffer.replaceIfChanged(wanted: String) {
    val now = asCharSequence().toString()
    if (now == wanted) return
    // Letters are only dropped or changed in place, so what stands before the caret keeps its length after tidying.
    val before = now.length - selection.end
    replace(0, length, wanted)
    val at = (wanted.length - before).coerceIn(0, wanted.length)
    selection = androidx.compose.ui.text.TextRange(at)
}

object Groups : OutputTransformation {
    override fun androidx.compose.foundation.text.input.TextFieldBuffer.transformOutput() {
        var at = (length - 1) / 4 * 4
        while (at >= 4) {
            insert(at, " ")
            at -= 4
        }
    }
}

fun TextFieldState.set(text: String) = setTextAndPlaceCursorAtEnd(text)
fun TextFieldState.toEnd() = edit { placeCursorAtEnd() }
