package org.quietly.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.quietly.app.core.Answer
import org.quietly.app.core.FoundUser
import org.quietly.app.core.MessageItem
import org.quietly.app.core.PhotoItem
import org.quietly.app.core.Problem
import org.quietly.app.core.QrMatrix
import org.quietly.app.core.SafetyNumber
import org.quietly.app.core.ScanResult
import org.quietly.app.core.Stage

@Composable
fun ProfileScreen(ui: AppUi, page: Page) {
    val id = (page.route as Route.Profile).id
    val chats by ui.core.chats.collectAsState()
    val chat = chats?.firstOrNull { it.id == id }
    val s = Q.s
    val photos by produceState<List<Pair<MessageItem, PhotoItem>>>(emptyList(), id, chat?.last?.id) { value = ui.core.sharedPhotos(id, 6) }
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        Bar("", ui::back, close = LocalWide.current) { if (chat != null) IconButton(Icons.Edit, s.rename, { ui.askName(chat.id, chat.name, chat.username) }) }
        if (chat == null) return@Column
        Scroll(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                Avatar(chat, 88.dp)
                Txt(chat.name, Modifier.padding(top = 10.dp), Q.t.h22, align = TextAlign.Center)
                Txt("@" + chat.username, color = Q.c.ink2)
            }
            SettingRow(
                if (chat.stopped) Icons.GppMaybe else Icons.VerifiedUser,
                s.safetyNumber,
                if (chat.stopped) s.keysChangedCompare else chat.verifiedAtMs?.let { s.verifiedOn(momentOf(it)) } ?: s.notVerified,
                onClick = { ui.push(Route.Verify(id)) },
            )
            SwitchRow(Icons.Notifications, s.notifications, null, !chat.muted) { on -> ui.scope.launch { ui.core.setMuted(id, !on) } }
            if (photos.isNotEmpty()) {
                SectionLabel(s.photos)
                Column(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(4.dp)) {
                    for (row in photos.chunked(3)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for ((m, p) in row) SquarePhoto(ui, p, 120.dp, Modifier.weight(1f).clip(RoundedCornerShape(10.dp))) { ui.openViewer(chat, m, p) }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            Line(top = 20.dp)
            SettingRow(Icons.Delete, s.clearChat, s.onlyYours, onClick = { ui.askClear(chat) }, end = {})
            SettingRow(Icons.Block, if (chat.blocked) s.unblock else s.block, onClick = {
                if (chat.blocked) ui.scope.launch { ui.core.setBlocked(id, false) } else ui.askBlock(chat)
            }, end = {})
        }
    }
}

private fun AppUi.askName(id: String, name: String, username: String) = sheet {
    val field = remember { TextFieldState(name) }
    fun save() {
        closeOverlay()
        scope.launch { core.rename(id, field.text.toString().trim()) }
    }
    SheetTitle(strings.contactName)
    SheetText(strings.contactNameHint)
    Box(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp)) { Field("@$username", field, focus = rememberFocus(), keyboard = NAME_KEYBOARD, onDone = ::save) }
    SheetActions { Button(strings.save, ::save, look = ButtonLook.PRIMARY) }
}

@Composable
fun VerifyScreen(ui: AppUi, page: Page) {
    val id = (page.route as Route.Verify).id
    val chats by ui.core.chats.collectAsState()
    val chat = chats?.firstOrNull { it.id == id }
    var looks by remember { mutableIntStateOf(0) }
    val number by produceState<SafetyNumber?>(null, id, chat?.stopped, looks) { value = ui.core.safetyNumber(id) }
    val s = Q.s
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        Bar(s.safetyNumber, ui::back, close = LocalWide.current)
        if (chat == null) return@Column
        Scroll(Modifier.weight(1f).fillMaxWidth()) {
            Form(Modifier.fillMaxWidth(), center = true) {
                Qr(number?.qr)
                number?.let { Numbers(it.groups) }
                Para(s.verifyText, center = true)
                val at = chat.verifiedAtMs
                if (at != null && !chat.stopped) {
                    Txt(s.verifiedOn(momentOf(at)), style = Q.t.bodyStrong)
                    Button(s.clearVerification, { ui.scope.launch { ui.core.clearVerification(id) } })
                } else {
                    fun done() {
                        ui.back()
                        ui.say(s.verifiedShort)
                    }
                    if (ui.host.canScan) {
                        Button(s.scanCode, {
                            ui.scope.launch {
                                val text = ui.host.scanQr(s.scanCode) ?: return@launch
                                when (ui.core.scanned(text, id)) {
                                    ScanResult.VERIFIED -> done()
                                    ScanResult.DIFFERENT -> ui.warn(s.keyChangedShort, s.codeDiffers)
                                    ScanResult.OLD_CODE -> ui.warn(s.codeNotCurrent, s.codeNotCurrentText)
                                    ScanResult.NOT_OURS -> ui.say(s.notQuietlyCode)
                                    ScanResult.FAILED -> ui.say(s.failed)
                                }
                            }
                        }, look = ButtonLook.PRIMARY, icon = Icons.QrCodeScanner)
                    }
                    Button(s.numbersMatch, {
                        ui.scope.launch {
                            if (ui.core.verify(id, number ?: return@launch)) done()
                            else {
                                looks++ // The keys changed while this page was open.
                                ui.warn(s.keyChangedShort, s.codeDiffers)
                            }
                        }
                    }, look = if (ui.host.canScan) ButtonLook.PLAIN else ButtonLook.PRIMARY)
                }
            }
        }
    }
}

fun AppUi.warn(title: String, text: String) = sheet {
    SheetTitle(title)
    SheetText(text)
    SheetActions { Button(strings.close, ::closeOverlay) }
}

/** Twelve groups of five digits in columns. */
@Composable
private fun Numbers(groups: List<String>) {
    val columns = if (Q.t.scale == TextScale.LARGEST) 2 else 4
    Row(Modifier.clearAndSetSemantics { contentDescription = groups.joinToString(" ") }, Arrangement.spacedBy(18.dp)) {
        for (c in 0 until columns) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (i in c until groups.size step columns) Txt(groups[i], style = Q.t.code.copy(letterSpacing = DIGIT_SPACING), lines = 1)
            }
        }
    }
}

private sealed interface Found {
    data object Nothing : Found
    data class Looking(val name: String) : Found
    data class Here(val user: FoundUser) : Found
    data class Problem(val text: String) : Found
}

@Composable
fun AddScreen(ui: AppUi, page: Page) {
    val s = Q.s
    val field = page.keep("field") { TextFieldState((page.route as Route.Add).username) }
    val found = page.keep("found") { mutableStateOf<Found>(Found.Nothing) }
    LaunchedEffect(Unit) {
        snapshotFlow { field.text.toString() }.collectLatest { name ->
            found.value = Found.Nothing
            if (name.length < 3) return@collectLatest
            found.value = Found.Looking(name)
            delay(600) // the server is asked for whole names only, not for every letter
            found.value = when (val a = ui.core.findUser(name)) {
                is Answer.Ok -> Found.Here(a.value)
                is Answer.No -> Found.Problem(if (a.why == Problem.NOT_FOUND) ui.strings.noSuchUser(name) else ui.explain(a.why))
            }
        }
    }
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        Bar(s.newChat, ui::backInList)
        Scroll(Modifier.weight(1f).fillMaxWidth()) {
            val f = found.value
            Form(bottom = 8.dp) {
                Field(s.friendUsername, field, bad = f is Found.Problem, input = UsernameInput, focus = rememberFocus())
                Hint((f as? Found.Problem)?.text ?: s.friendUsernameHint, f is Found.Problem)
            }
            when (f) {
                is Found.Looking -> Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                    Spinner()
                    Txt(s.lookingFor(f.name))
                }
                is Found.Here -> {
                    val u = f.user
                    val open: () -> Unit = {
                        ui.scope.launch {
                            when (val a = ui.core.startChat(u)) {
                                is Answer.Ok -> ui.push(Route.Chat(a.value))
                                is Answer.No -> ui.say(ui.explain(a.why))
                            }
                        }
                    }
                    PersonRow(open) {
                        Avatar(u.name, u.colour)
                        Column(Modifier.weight(1f)) {
                            Txt(u.name, style = Q.t.bodyStrong, lines = 1)
                            Txt("@" + u.username, style = Q.t.small, color = Q.c.ink2, lines = 1)
                        }
                        Box(Modifier.clip(RoundedCornerShape(14.dp)).background(Q.c.yellow).heightIn(min = 40.dp).padding(horizontal = 18.dp, vertical = 8.dp), Alignment.Center) {
                            Txt(s.write, style = Q.t.bodyStrong, color = Q.c.onYellow)
                        }
                    }
                }
                else -> Unit
            }
            Line()
            if (ui.host.canScan) SettingRow(Icons.QrCodeScanner, s.scanFriend, s.scanFriendHint, onClick = { ui.scanFriend() }, end = {})
            SettingRow(Icons.QrCode2, s.showMyQr, onClick = { ui.push(Route.MyQr) }, end = {})
        }
    }
}

private fun AppUi.scanFriend() {
    scope.launch {
        val text = host.scanQr(strings.scanFriend) ?: return@launch
        when (core.scanned(text, null)) {
            ScanResult.VERIFIED -> {
                say(strings.verifiedShort)
                home()
            }
            ScanResult.DIFFERENT -> warn(strings.keyChangedShort, strings.codeDiffers)
            ScanResult.OLD_CODE -> warn(strings.codeNotCurrent, strings.codeNotCurrentText)
            ScanResult.NOT_OURS -> say(strings.notQuietlyCode)
            ScanResult.FAILED -> say(strings.failedNetwork)
        }
    }
}

@Composable
fun MyQrScreen(ui: AppUi) {
    val s = Q.s
    val stage by ui.core.stage.collectAsState()
    val name = (stage as? Stage.Open)?.me?.username.orEmpty()
    val qr by produceState<QrMatrix?>(null) { value = ui.core.myQr() }
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        Bar(s.myQr, ui::backInList)
        Scroll(Modifier.weight(1f).fillMaxWidth()) {
            Form(Modifier.fillMaxWidth(), center = true) {
                Qr(qr)
                Title("@$name", center = true)
                Para(s.myQrText, center = true)
                Button(s.copyUsername, {
                    ui.host.copy("@$name")
                    ui.say(s.usernameCopied)
                }, icon = Icons.ContentCopy)
            }
        }
    }
}
