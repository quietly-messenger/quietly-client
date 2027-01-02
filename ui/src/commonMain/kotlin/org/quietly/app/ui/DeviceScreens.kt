package org.quietly.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.quietly.app.core.Answer
import org.quietly.app.core.DeviceItem
import org.quietly.app.core.LinkOffer

@Composable
fun DevicesScreen(ui: AppUi) {
    val s = Q.s
    val devices by ui.core.devices.collectAsState()
    val now = LocalNow.current
    val main = devices.firstOrNull { it.thisOne }?.main == true
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        Bar(s.devices, ui::backInList)
        Scroll(Modifier.weight(1f).fillMaxWidth()) {
            for (d in devices.sortedByDescending { it.main }) {
                val name = when {
                    d.thisOne -> if (ui.host.phone) s.thisPhone else s.thisComputer
                    d.main -> s.phone
                    else -> d.name ?: s.deviceNo(d.number)
                }
                SettingRow(
                    if (d.main && !(d.thisOne && !ui.host.phone)) Icons.Mobile else Icons.Computer,
                    name,
                    if (d.main) s.mainDevice(d.number, momentOf(d.sinceMs)) else s.linkedDevice(d.number, momentOf(d.sinceMs), now),
                    onClick = if (main && !d.thisOne) ({ ui.askRemove(d, name) }) else null,
                )
            }
            if (!ui.core.linking) return@Scroll
            Line()
            if (main) {
                Form {
                    Para(s.devicesText)
                    Button(s.linkDevice, { ui.push(Route.Pin(PinStep.BEFORE_LINK) { ui.swap(Route.LinkDevice) }) }, look = ButtonLook.PRIMARY, icon = Icons.QrCodeScanner)
                }
            } else {
                Form(bottom = 4.dp) { Para(s.onlyPhoneLinks) }
                SettingRow(Icons.Key, s.phoneLost, s.phoneLostHint, onClick = { ui.push(Route.Restore(here = true)) })
            }
        }
    }
}

private fun AppUi.askRemove(d: DeviceItem, name: String) = ask(strings.removeDeviceAsk(name), strings.removeDeviceText, strings.removeDevice) {
    when (val a = core.removeDevice(d.number)) {
        is Answer.Ok -> say(strings.computerRemoved)
        is Answer.No -> say(explain(a.why))
    }
}

sealed interface Linking {
    data object Scanning : Linking
    data class Compare(val offer: LinkOffer) : Linking
    data object Refused : Linking
    data object Working : Linking
}

/** On the phone: the camera, the six digits, the answer. */
@Composable
fun LinkDeviceScreen(ui: AppUi, page: Page) {
    val s = Q.s
    val state = page.keep("state") { mutableStateOf<Linking>(Linking.Scanning) }
    val typed = page.keep("typed") { TextFieldState() }
    fun take(text: String) {
        if (state.value != Linking.Scanning) return
        state.value = Linking.Working
        ui.scope.launch {
            when (val a = ui.core.linkScanned(text)) {
                is Answer.Ok -> state.value = Linking.Compare(a.value)
                is Answer.No -> {
                    state.value = Linking.Scanning
                    ui.say(ui.explain(a.why))
                }
            }
        }
    }
    fun scan() {
        if (ui.host.canScan) ui.scope.launch { ui.host.scanQr(ui.strings.linkDevice)?.let(::take) }
    }
    if (LocalMotion.current) LaunchedEffect(Unit) { if (state.value == Linking.Scanning) scan() }
    fun answer(same: Boolean) {
        state.value = if (same) Linking.Working else Linking.Refused
        ui.scope.launch {
            val a = ui.core.linkConfirm(same)
            if (!same) return@launch
            ui.close(page)
            ui.say(if (a is Answer.No) ui.explain(a.why) else ui.strings.computerLinked)
        }
    }
    Column(Modifier.fillMaxSize().background(Q.c.bg)) {
        Bar(if (state.value == Linking.Refused) "" else s.linkDevice, ui::backInList)
        when (val st = state.value) {
            Linking.Scanning -> if (!ui.host.canScan) SoloForm {
                Para(s.linkPasteText)
                Field(s.linkCode, typed, focus = rememberFocus(), onDone = { take(typed.text.toString()) })
                Para(s.linkOnlyInFront)
                Grow()
                Button(s.next, { take(typed.text.toString()) }, look = ButtonLook.PRIMARY, enabled = typed.text.isNotBlank())
            } else SoloForm {
                Para(s.linkScanText)
                Grow()
                Button(s.scanCode, ::scan, look = ButtonLook.PRIMARY, icon = Icons.QrCodeScanner)
            }
            is Linking.Compare -> SoloForm {
                Title(s.sameDigitsComputer)
                Digits(st.offer.digits)
                Para(s.computerCalls(st.offer.deviceName))
                Para(s.linkOnlyInFront)
                Grow()
                Button(s.sameLink, { answer(true) }, look = ButtonLook.PRIMARY)
                Button(s.digitsDiffer, { answer(false) })
            }
            Linking.Working -> Box(Modifier.fillMaxSize(), Alignment.Center) { Spinner(36.dp) }
            Linking.Refused -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                EmptyState(s.nothingLinked, s.nothingLinkedText, head = { Ico(Icons.LinkOff, 40.dp, Q.c.ink2) }) {
                    Button(s.scanNewCode, {
                        state.value = Linking.Scanning
                        scan()
                    }, Modifier, ButtonLook.PRIMARY)
                }
            }
        }
    }
}
