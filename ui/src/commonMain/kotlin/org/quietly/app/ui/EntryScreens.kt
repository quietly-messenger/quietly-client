package org.quietly.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.quietly.app.core.Answer
import org.quietly.app.core.NewDevice
import org.quietly.app.core.Problem
import org.quietly.app.core.Registration

/** A column 440 dp wide at most, in the middle of the window. */
@Composable
private fun Solo(bar: String, ui: AppUi, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize().background(Q.c.bg)) {
    Bar(bar, ui::back)
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        Column(Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.heightIn(min = this@BoxWithConstraints.maxHeight).widthIn(max = if (LocalWide.current) 440.dp else 2000.dp).fillMaxWidth().padding(bottom = LocalBars.current.bottom + 16.dp), content = content)
        }
    }
}

@Composable
fun WelcomeScreen(ui: AppUi) {
    val s = Q.s
    val bars = LocalBars.current
    LaunchedEffect(Unit) {
        ui.invite?.let {
            ui.invite = null
            ui.push(Route.Account(link = it))
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Q.c.bg)) {
        Column(Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                Modifier.heightIn(min = this@BoxWithConstraints.maxHeight).widthIn(max = if (LocalWide.current) 440.dp else 2000.dp).fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = bars.top + 24.dp, bottom = bars.bottom + 20.dp),
                Arrangement.spacedBy(14.dp),
            ) {
                Box(Modifier.weight(1f).padding(bottom = 10.dp), Alignment.CenterStart) {
                    Column {
                        val tile = if (Q.c.dark) Modifier else Modifier.clip(RoundedCornerShape(percent = 28)).background(Color(0xFF0B0B0A)).padding(24.dp)
                        Image(Icons.LogoTight, null, Modifier.size(132.dp, 131.dp).then(tile))
                        Txt(
                            s.welcomeTitle, Modifier.padding(top = 36.dp).semantics { heading() },
                            Q.t.h22.copy(fontSize = Q.t.h22.fontSize * 1.36f, lineHeight = DIGITS_LINE, letterSpacing = HEAD_SPACING * 2),
                        )
                        Box(Modifier.padding(top = 12.dp)) { Para(s.welcomeText) }
                    }
                }
                Button(s.createAccount, { ui.push(Route.Account()) }, look = ButtonLook.PRIMARY)
                Button(s.haveAccount, { ui.push(Route.Have) })
                Button(s.haveInvite, { ui.push(Route.Account(invited = true)) }, look = ButtonLook.GHOST)
            }
        }
    }
}

private sealed interface ServerState {
    data object Asking : ServerState
    data class Known(val how: Registration) : ServerState
    data class Bad(val why: Problem) : ServerState
}

@Composable
fun AccountScreen(ui: AppUi, page: Page) {
    val route = page.route as Route.Account
    val s = Q.s
    val entry = ui.core.entry
    val link = page.keep("link") { mutableStateOf(route.link) }
    val server = page.keep("server") { TextFieldState(route.link?.server ?: if (route.invited) "" else entry.defaultServer) }
    val code = page.keep("code") { TextFieldState() }
    val name = page.keep("name") { TextFieldState() }
    val state = page.keep("state") { mutableStateOf<ServerState?>(null) }
    val taken = page.keep("taken") { mutableStateOf<String?>(null) }
    val rejected = page.keep("rejected") { mutableStateOf<String?>(null) }
    val asked = page.keep("asked") { mutableStateOf("") }
    LaunchedEffect(Unit) {
        snapshotFlow { server.text.toString().trim() }.collectLatest { address ->
            if (address == asked.value && state.value is ServerState.Known) return@collectLatest
            if (address.isEmpty()) {
                state.value = null
                return@collectLatest
            }
            state.value = ServerState.Asking
            if (asked.value.isNotEmpty()) delay(600)
            val answer = entry.askServer(address)
            asked.value = address
            state.value = when (answer) {
                is Answer.Ok -> ServerState.Known(answer.value)
                is Answer.No -> ServerState.Bad(answer.why)
            }
        }
    }
    val st = state.value
    val how = (st as? ServerState.Known)?.how
    val needsCode = link.value == null && (how == Registration.INVITE || route.invited && how != Registration.OPEN && how != Registration.CLOSED)
    val codeText = code.text.toString()
    val typo = codeText.length == INVITE_LENGTH && !entry.inviteOk(codeText)
    val codeDone = !needsCode || codeText.length == INVITE_LENGTH && !typo && rejected.value != codeText
    val nameText = name.text.toString()
    val asksName = link.value != null || how == Registration.OPEN || how == Registration.INVITE
    val ready = asksName && codeDone && nameText.length >= 3 && taken.value != nameText && how != Registration.CLOSED

    fun go() {
        if (!ready) return
        val invite = link.value?.code ?: codeText.takeIf { needsCode }
        ui.push(Route.Making(Work.REGISTER))
        ui.scope.launch {
            when (val a = entry.register(link.value?.server ?: server.text.toString().trim(), nameText, invite)) {
                is Answer.Ok -> ui.setUpLock(Route.Code(CodeStep.SHOW))
                is Answer.No -> {
                    ui.stack.removeAll { it.route is Route.Making }
                    when (a.why) {
                        Problem.TAKEN -> taken.value = nameText
                        Problem.INVITE -> {
                            link.value?.let { l -> code.set(l.code) }
                            link.value = null
                            rejected.value = invite
                        }
                        else -> ui.say(ui.explain(a.why))
                    }
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        Bar(s.newAccount, ui::back)
        SoloForm {
            val l = link.value
            if (l != null) {
                Info(Icons.PersonAdd, s.invitedTo(l.server), s.invitedText)
            } else {
                Field(s.server, server, bad = st is ServerState.Bad)
                when {
                    st is ServerState.Asking -> Hint(s.askingServer)
                    st is ServerState.Bad -> Hint(if (st.why == Problem.NETWORK) s.serverSilent else ui.explain(st.why), true)
                    how == Registration.INVITE -> Hint(s.serverNeedsInvite)
                    how == Registration.CLOSED -> {
                        Info(Icons.Lock, s.registrationOff, s.registrationOffText(server.text.toString().trim()))
                        Button(s.haveAccount, { ui.swap(Route.Have) })
                    }
                    else -> Unit
                }
                if (needsCode) {
                    val input = remember { CodeInput(INVITE_LENGTH, entry::tidyCode) { raw -> entry.readInvite(raw)?.let { link.value = it; server.set(it.server) } } }
                    Field(s.inviteCode, code, bad = typo || rejected.value == codeText && codeText.isNotEmpty(), style = codeStyle(), input = input, output = Groups, keyboard = CODE_KEYBOARD, multiLine = true)
                    when {
                        typo -> Hint(s.inviteTypo, true)
                        rejected.value == codeText && codeText.isNotEmpty() -> Hint(s.inviteRejected, true)
                        codeText.isEmpty() -> Hint(s.inviteHint)
                        codeText.length < INVITE_LENGTH -> Hint(s.ofChars(codeText.length, INVITE_LENGTH))
                        else -> Hint(s.codeComplete)
                    }
                    if (route.invited && ui.host.canScan && codeText.isEmpty()) {
                        Button(s.scanCode, {
                            ui.scope.launch {
                                val text = ui.host.scanQr(s.inviteCode) ?: return@launch
                                val found = entry.readInvite(text)
                                if (found == null) ui.say(s.notQuietlyCode) else { link.value = found; server.set(found.server) }
                            }
                        }, icon = Icons.QrCodeScanner)
                    }
                }
            }
            if (asksName) {
                val isTaken = taken.value == nameText && nameText.isNotEmpty()
                Field(s.username, name, bad = isTaken, input = UsernameInput, focus = rememberFocus(!needsCode), onDone = ::go)
                Hint(if (isTaken) s.usernameTaken else s.usernameRules, isTaken)
                Grow()
                Para(s.keysStay)
            } else {
                Grow()
            }
            Button(s.next, ::go, look = ButtonLook.PRIMARY, enabled = ready)
        }
    }
}

/** The keys cannot be read. Perhaps the file comes back, so nothing is deleted by itself. */
@Composable
fun DamagedScreen(ui: AppUi) {
    val s = Q.s
    Box(Modifier.fillMaxSize().background(Q.c.bg), Alignment.Center) {
        EmptyState(s.damagedTitle, s.damagedText, head = { Mark(64.dp) }) {
            Button(s.eraseAll, { ui.ask(s.eraseAllAsk, s.eraseAllText, s.eraseAll) { ui.core.eraseDevice() } }, Modifier, ButtonLook.DANGER)
        }
    }
}

private const val INVITE_LENGTH = 28
private const val RECOVERY_LENGTH = 34

@Composable
fun HaveScreen(ui: AppUi) {
    val s = Q.s
    Solo(s.haveAccount, ui) {
        Form(bottom = 6.dp) { Para(s.haveAccountText) }
        if (ui.core.linking) {
            SettingRow(Icons.QrCode2, if (ui.host.phone) s.linkToOther else s.linkToPhone, s.linkToPhoneHint, onClick = { ui.push(Route.WaitForLink) })
            Line()
        }
        SettingRow(Icons.Key, s.enterCode, s.enterCodeHint, onClick = { ui.push(Route.Restore()) })
    }
}

@Composable
fun RestoreScreen(ui: AppUi, page: Page) {
    val here = (page.route as Route.Restore).here
    val s = Q.s
    val entry = ui.core.entry
    val server = page.keep("server") { TextFieldState(entry.defaultServer) }
    val name = page.keep("name") { TextFieldState() }
    val code = page.keep("code") { TextFieldState() }
    val problem = page.keep("problem") { mutableStateOf<Problem?>(null) }
    val asked = page.keep("asked") { mutableStateOf("") } // the name that the problem is about
    LaunchedEffect(Unit) {
        // Whatever is changed, the old answer no longer applies.
        snapshotFlow { Triple(server.text.toString(), name.text.toString(), code.text.toString()) }.drop(1).collect { problem.value = null }
    }
    val text = code.text.toString()
    val whole = text.length == RECOVERY_LENGTH
    val typo = whole && !entry.recoveryOk(text)
    val p = problem.value
    val ready = whole && !typo && p == null && (here || name.text.length >= 3 && server.text.isNotBlank())

    fun go() {
        if (!ready) return
        val user = name.text.toString()
        ui.push(Route.Making(Work.CHECK_CODE))
        ui.scope.launch {
            val a = entry.checkRecovery(server.text.toString().trim().takeIf { !here }, user.takeIf { !here }, text)
            when (a) {
                is Answer.Ok -> ui.swap(Route.Lost(here, a.value))
                is Answer.No -> {
                    ui.stack.removeAll { it.route is Route.Making }
                    asked.value = user
                    if (a.why in listOf(Problem.CODE_REPLACED, Problem.CODE_OTHER_USER, Problem.NOT_FOUND, Problem.BAD_CODE)) problem.value = a.why else ui.say(ui.explain(a.why))
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        Bar(if (here) s.makeMain else s.restoreAccount, ui::back)
        SoloForm {
            if (here) {
                Para(s.makeMainText)
            } else {
                Field(s.server, server)
                Field(s.username, name, bad = p == Problem.NOT_FOUND || p == Problem.CODE_OTHER_USER, input = UsernameInput, focus = rememberFocus())
            }
            val input = remember { CodeInput(RECOVERY_LENGTH, entry::tidyCode) }
            Field(
                s.recoveryCode, code, bad = typo || p != null && p != Problem.NOT_FOUND, style = codeStyle(), input = input, output = Groups, keyboard = CODE_KEYBOARD,
                multiLine = true, focus = if (here) rememberFocus() else null,
            )
            val late = when (p) {
                Problem.CODE_REPLACED -> s.codeReplaced
                Problem.CODE_OTHER_USER -> if (here) s.codeNotThisAccount else s.codeNotThisUser(asked.value)
                Problem.NOT_FOUND -> s.restoreNoUser(asked.value)
                Problem.BAD_CODE -> s.codeTypo
                else -> null
            }
            when {
                late != null -> Hint(late, true)
                typo -> Hint(s.codeTypo, true)
                text.isEmpty() -> Hint(s.codeHint)
                !whole -> Hint(s.ofChars(text.length, RECOVERY_LENGTH))
                else -> Hint(s.codeComplete)
            }
            Grow()
            Button(s.next, ::go, look = ButtonLook.PRIMARY, enabled = ready)
        }
    }
}

@Composable
fun LostScreen(ui: AppUi, page: Page) {
    val route = page.route as Route.Lost
    val s = Q.s
    Solo("", ui) {
        Form(bottom = 6.dp) { Title(s.lostTitle) }
        SettingRow(Icons.Lock, s.lostNo, s.lostNoText, tall = true, onClick = {
            if (route.offer.linked.isEmpty()) ui.restore(route.here, emptySet()) else ui.push(Route.Keep(route.here, route.offer))
        })
        Line()
        SettingRow(Icons.Warning, s.lostYes, s.lostYesText, tall = true, onClick = { ui.push(Route.NewerCode(if (route.here) ResetFrom.LINKED else ResetFrom.NEW_DEVICE)) })
    }
}

/** A server that was set back takes a replaced code again, and then new keys would lock every friend out of the account. */
@Composable
fun NewerCodeScreen(ui: AppUi, from: ResetFrom) {
    val s = Q.s
    val security by ui.core.security.collectAsState()
    val since = security.codeSinceMs?.takeIf { from == ResetFrom.SETTINGS }
    Solo("", ui) {
        Form(bottom = 6.dp) {
            Title(s.newerCodeTitle)
            if (since != null) Para(strong(s.newerCodeHere + " " to false, s.date(momentOf(since), withYear = true) to true, ". " + s.newerCodeText to false)) else Para(s.newerCodeTyped)
        }
        SettingRow(Icons.Check, s.newerCodeNo, s.newerCodeNoText, tall = true, onClick = {
            if (from == ResetFrom.SETTINGS) ui.ask(s.replaceAsk, s.replaceText, s.replace) { ui.replaceCode() } else ui.restoreWithNewKeys(from == ResetFrom.LINKED)
        })
        Line()
        SettingRow(Icons.Key, s.newerCodeYes, s.newerCodeYesText, tall = true, onClick = {
            if (from == ResetFrom.SETTINGS) {
                ui.back()
                ui.say(s.newerCodeStop)
            } else {
                // Back to where the code is typed.
                ui.stack.removeAll { it.route is Route.NewerCode || it.route is Route.Lost }
                ui.say(s.newerCodeType)
            }
        })
    }
}

private fun AppUi.restore(here: Boolean, keep: Set<Int>) {
    push(Route.Making(Work.RESTORE))
    scope.launch {
        when (val a = core.entry.restore(keep)) {
            is Answer.Ok -> if (here) {
                home()
                say(strings.nowMain)
            } else {
                setUpLock(null)
            }
            is Answer.No -> {
                stack.removeAll { it.route is Route.Making }
                say(explain(a.why))
            }
        }
    }
}

private fun AppUi.restoreWithNewKeys(here: Boolean) {
    push(Route.Making(Work.NEW_KEYS))
    scope.launch {
        when (val a = core.entry.restoreWithNewKeys()) {
            is Answer.Ok -> if (here) fresh(Route.Code(CodeStep.FRESH)) else setUpLock(Route.Code(CodeStep.FRESH))
            is Answer.No -> {
                stack.removeAll { it.route is Route.Making }
                say(explain(a.why))
            }
        }
    }
}

@Composable
fun KeepScreen(ui: AppUi, page: Page) {
    val route = page.route as Route.Keep
    val s = Q.s
    val kept = page.keep("kept") { mutableStateOf<Set<Int>>(emptySet()) }
    Solo("", ui) {
        Form(bottom = 6.dp) {
            Title(s.keepTitle)
            Para(s.keepText)
        }
        for (d in route.offer.linked) {
            val on = d.number in kept.value
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { kept.value = if (on) kept.value - d.number else kept.value + d.number }
                    .semantics { toggleableState = if (on) ToggleableState.On else ToggleableState.Off }
                    .heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 10.dp),
                Arrangement.spacedBy(16.dp),
                Alignment.CenterVertically,
            ) {
                val shape = RoundedCornerShape(8.dp)
                Box(Modifier.size(24.dp).then(if (on) Modifier.background(Q.c.yellow, shape) else Modifier.border(2.dp, Q.c.ink2, shape)), Alignment.Center) {
                    if (on) Ico(Icons.Check, 20.dp, Q.c.onYellow)
                }
                Column(Modifier.weight(1f)) {
                    Txt(s.deviceNo(d.number), style = Q.t.body.copy(lineHeight = Q.t.tiny.lineHeight))
                    Txt(s.linkedOn(momentOf(d.sinceMs)), Modifier.padding(top = 1.dp), Q.t.small, Q.c.ink2)
                }
            }
        }
        Line()
        SettingRow(Icons.Mobile, s.oldPhone(route.offer.oldPhone), if (route.here) s.replacedByComputer else s.replacedByThis)
        Form(top = 12.dp, bottom = 14.dp) { Para(s.numberOnDevice) }
        Grow()
        Form(top = 0.dp) {
            Button(s.keepCount(kept.value.size), { ui.restore(route.here, kept.value) }, look = ButtonLook.PRIMARY)
        }
    }
}

/** This device shows a code for the phone, then the digits that both have to show. */
@Composable
fun WaitForLinkScreen(ui: AppUi, page: Page) {
    val s = Q.s
    val state = page.keep("state") { mutableStateOf<NewDevice>(NewDevice.Preparing) }
    val answered = page.keep("answered") { mutableStateOf(false) }
    val round = page.keep("round") { mutableStateOf(0) }
    val address = page.keep("address") { TextFieldState(ui.core.entry.defaultServer) }
    val asks = page.keep("asks") { mutableStateOf(ui.core.entry.defaultServer.isEmpty()) }
    if (asks.value) {
        Solo(s.linkServer, ui) {
            val ready = address.text.isNotBlank()
            fun go() {
                if (!ready) return
                state.value = NewDevice.Preparing
                round.value++
                asks.value = false
            }
            Form {
                Para(s.linkServerText)
                Field(s.server, address, focus = rememberFocus(), onDone = ::go)
                Button(s.next, ::go, look = ButtonLook.PRIMARY, enabled = ready)
            }
        }
        return
    }
    LaunchedEffect(round.value) {
        ui.core.entry.waitForLink(address.text.toString()).collect {
            state.value = it
            if (it is NewDevice.Linked) ui.setUpLock(null)
        }
    }
    val st = state.value
    if (st is NewDevice.Digits && answered.value) {
        Box(Modifier.fillMaxSize().background(Q.c.bg), Alignment.Center) { EmptyState(s.waitingForPhone, s.waitingForPhoneText, head = { Spinner(36.dp) }) }
        return
    }
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        if (st is NewDevice.Digits) Box(Modifier.height(if (LocalWide.current) 0.dp else LocalBars.current.top)) else Bar("", ui::back)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.verticalScroll(rememberScrollState()).heightIn(min = maxHeight).fillMaxWidth(), Arrangement.Center, Alignment.CenterHorizontally) {
                Form(Modifier.widthIn(max = 440.dp).fillMaxWidth(), center = true) {
                    when (st) {
                        is NewDevice.Digits -> {
                            Title(s.sameDigitsPhone, center = true)
                            Digits(st.digits)
                            Para(strong(s.opensAccount + " " to false, "@" + st.username to true, ". " + s.confirmOnBoth to false), center = true)
                            Button(s.theSame, {
                                answered.value = true
                                ui.scope.launch { ui.core.entry.linkConfirm(true) }
                            }, look = ButtonLook.PRIMARY)
                            Button(s.digitsDiffer, {
                                ui.scope.launch { ui.core.entry.linkConfirm(false) }
                                state.value = NewDevice.Preparing
                                round.value++
                                ui.say(s.nothingLinkedNewCode)
                            })
                        }
                        is NewDevice.Failed -> {
                            Title(s.nothingLinked, center = true)
                            Para(ui.explain(st.why), center = true)
                            Button(s.retry, { state.value = NewDevice.Preparing; round.value++ }, look = ButtonLook.PRIMARY)
                            Button(s.changeServer, { asks.value = true }, look = ButtonLook.GHOST)
                        }
                        else -> {
                            Qr((st as? NewDevice.Code)?.qr)
                            Title(s.scanWithPhone, center = true)
                            Para(s.scanWithPhoneText, center = true)
                            (st as? NewDevice.Code)?.let { code ->
                                Button(s.copyCode, {
                                    ui.host.copy(code.text, secret = true)
                                    ui.say(s.copied)
                                }, look = ButtonLook.GHOST, icon = Icons.ContentCopy)
                            }
                            Button(s.changeServer, { asks.value = true }, look = ButtonLook.GHOST)
                        }
                    }
                }
            }
        }
    }
}
