package org.quietly.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.quietly.app.core.Answer
import org.quietly.app.core.Stage

@Composable
private fun Page(title: String, ui: AppUi, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize().background(Q.c.bg)) {
    Bar(title, ui::backInList)
    Scroll(Modifier.weight(1f).fillMaxWidth(), content = content)
}

@Composable
fun SettingsScreen(ui: AppUi) {
    val s = Q.s
    val stage by ui.core.stage.collectAsState()
    val devices by ui.core.devices.collectAsState()
    val me = (stage as? Stage.Open)?.me ?: return
    val phone = ui.host.phone
    Page(s.settings, ui) {
        PersonRow({ ui.push(Route.MyQr) }) {
            Avatar(me.username, 0)
            Column(Modifier.weight(1f)) {
                Txt(me.username, style = Q.t.bodyStrong, lines = 1)
                Txt(me.server, style = Q.t.small, color = Q.c.ink2, lines = 1)
            }
            Ico(Icons.QrCode2)
        }
        Line()
        SettingRow(Icons.Lock, s.security, if (phone) s.securityPhone else s.securityDesktop, onClick = { ui.push(Route.Security) })
        SettingRow(Icons.Notifications, s.notifications, onClick = { ui.push(Route.Notifications) })
        SettingRow(
            Icons.Devices, s.devices,
            if (devices.size > 1) (if (phone) s.devicesPhoneAndComputer else s.devicesDesktop) else if (phone) s.devicesPhone else s.devicesDesktopOnly,
            onClick = { ui.push(Route.Devices) },
        )
        SettingRow(Icons.Palette, s.appearance, s.appearanceHint, onClick = { ui.push(Route.Appearance) })
        if (!phone) SettingRow(Icons.Keyboard, s.shortcuts, onClick = ui::shortcuts)
        Line()
        SettingRow(Icons.Delete, s.deleteAccount, s.deleteAccountHint, onClick = ui::askDeleteAccount)
    }
}

private fun AppUi.askDeleteAccount() = ask(strings.deleteAccountAsk, strings.deleteAccountText, strings.deleteAccount) {
    push(Route.Pin(PinStep.CURRENT) {
        when (val a = core.deleteAccount()) {
            is Answer.Ok -> Unit
            is Answer.No -> {
                back()
                say(explain(a.why))
            }
        }
    })
}

@Composable
fun NotificationsScreen(ui: AppUi) {
    val s = Q.s
    val push by ui.core.push.collectAsState()
    Page(s.notifications, ui) {
        Form(bottom = 4.dp) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Q.c.s1).padding(horizontal = 16.dp, vertical = 14.dp),
                Arrangement.spacedBy(14.dp),
                Alignment.CenterVertically,
            ) {
                Mark(38.dp)
                Column {
                    val style = Q.t.body.copy(fontSize = 15.dp.fixedSp(), lineHeight = Q.t.tiny.lineHeight)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Txt("Quietly", Modifier.alignByBaseline(), style.copy(fontWeight = FontWeight.SemiBold))
                        Txt(s.now, Modifier.alignByBaseline(), style.copy(fontSize = 13.dp.fixedSp()), Q.c.ink2)
                    }
                    Txt(s.newMessage, style = style)
                }
            }
            Txt(if (ui.host.phone) s.notificationsHint else s.notificationsHintDesktop, Modifier.padding(horizontal = 4.dp), Q.t.small.copy(lineHeight = HINT_LINE), Q.c.ink2)
        }
        if (ui.host.phone) {
            SettingRow(Icons.Notifications, s.sound, s.soundHint, onClick = ui.host::openNotificationSettings) { Ico(Icons.OpenInNew, 20.dp, Q.c.ink2) }
            SettingRow(Icons.Dns, s.delivery, if (push) "UnifiedPush" else s.ownConnectionLong, onClick = { ui.chooseDelivery(push) })
            if (!push && ui.host.restricted) SettingRow(Icons.Warning, s.batteryRow, s.batteryHint, onClick = { ui.askUnrestricted() }) { Ico(Icons.OpenInNew, 20.dp, Q.c.ink2) }
        }
    }
}

/** Says why before the system asks. */
fun AppUi.askUnrestricted() = sheet {
    SheetTitle(strings.batteryTitle)
    SheetText(strings.batteryText)
    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(8.dp)) {
        Button(strings.allow, {
            closeOverlay()
            host.askUnrestricted()
        }, look = ButtonLook.PRIMARY)
        Button(strings.later, { closeOverlay() }, look = ButtonLook.PLAIN)
    }
}

fun AppUi.chooseDelivery(push: Boolean) = sheet {
    fun set(on: Boolean) {
        closeOverlay()
        core.setPush(on)
    }
    SheetTitle(strings.delivery)
    SheetText(strings.deliveryText)
    MenuItem(if (push) Icons.Notifications else Icons.Check, strings.ownConnection, hint = strings.ownConnectionHint, tall = true) { set(false) }
    MenuItem(if (push) Icons.Check else Icons.Notifications, "UnifiedPush", hint = strings.unifiedPushHint, tall = true) { set(true) }
}

@Composable
fun AppearanceScreen(ui: AppUi) {
    val s = Q.s
    val look = ui.look
    Page(s.appearance, ui) {
        SectionLabel(s.theme)
        Choices(listOf(ThemeChoice.SYSTEM to s.themeSystem, ThemeChoice.LIGHT to s.themeLight, ThemeChoice.DARK to s.themeDark), look.theme) { v -> ui.changeLook { copy(theme = v) } }
        SectionLabel(s.textSize)
        Choices(listOf(TextScale.DEFAULT to s.textDefault, TextScale.LARGE to s.textLarge, TextScale.LARGEST to s.textLargest), look.scale) { v -> ui.changeLook { copy(scale = v) } }
        SectionLabel(s.language)
        Choices(listOf(false to "Українська", true to "English"), look.english) { v -> ui.changeLook { copy(english = v) } }
    }
}

@Composable
private fun <T> Choices(all: List<Pair<T, String>>, chosen: T, onChoose: (T) -> Unit) = FlowRow(
    Modifier.padding(start = 20.dp, end = 20.dp, bottom = 6.dp),
    Arrangement.spacedBy(4.dp),
    Arrangement.spacedBy(4.dp),
) { for ((value, name) in all) Tab(name, value == chosen, { onChoose(value) }, filled = true) }

// ---- security ----

@Composable
fun SecurityScreen(ui: AppUi) {
    val s = Q.s
    val st by ui.core.security.collectAsState()
    val lock = ui.core.lock
    val phone = ui.host.phone
    val main = isMain(ui)
    Page(s.security, ui) {
        SectionLabel(s.unlocking)
        if (!phone) SettingRow(Icons.Password, s.changePassphrase, s.changePassphraseHint, onClick = ui::changePassphrase)
        SettingRow(Icons.Pin, s.changePin, if (phone) s.changePinPhone else s.changePinDesktop, onClick = ui::changePin)
        if (phone && st.fingerprintPossible) {
            SwitchRow(Icons.Fingerprint, s.fingerprint, s.fingerprintHint, st.fingerprint) { on ->
                if (on) ui.push(Route.Pin(PinStep.CURRENT) { ui.back(); lock.setFingerprint(true) }) else ui.scope.launch { lock.setFingerprint(false) }
            }
        }
        SettingRow(Icons.Timer, s.autoLock, s.autoLockOptions[st.autoLock], onClick = { ui.chooseAutoLock(st.autoLock) })
        if (phone) {
            SwitchRow(Icons.Block, s.wipeAfterTen, if (st.wipeAfterTen) s.wipeAfterTenOn else s.wipeAfterTenOff, st.wipeAfterTen) { on ->
                ui.push(Route.Pin(PinStep.CURRENT) { ui.back(); lock.setWipeAfterTen(on) })
            }
            Txt(
                if (st.countedInHardware) s.countHardware else s.countSoftware,
                Modifier.padding(start = 60.dp, end = 20.dp, top = 4.dp, bottom = 8.dp), Q.t.small.copy(lineHeight = HINT_LINE), Q.c.ink2,
            )
        }
        if (main) {
            SectionLabel(if (phone) s.ifPhoneLost else s.ifComputerLost)
            SettingRow(Icons.Key, s.recoveryCode, if (st.codeSaved) s.recoveryCodeHint else s.notWrittenYet, hintBad = !st.codeSaved, onClick = ui::viewRecoveryCode)
        }
        SectionLabel(s.ifForced)
        SettingRow(Icons.Warning, s.duressPin, if (phone) s.duressHintPhone else s.duressHintDesktop, onClick = { ui.openDuress(st.duress) })
        if (phone) {
            SectionLabel(s.screen)
            SwitchRow(Icons.VisibilityOff, s.hideContents, s.hideContentsHint, st.hideContents, lock::setHideContents)
        }
    }
}

private fun AppUi.chooseAutoLock(now: Int) = sheet {
    SheetTitle(strings.autoLock)
    strings.autoLockOptions.forEachIndexed { i, name ->
        MenuItem(if (i == now) Icons.Check else Icons.Timer, name) {
            closeOverlay()
            core.lock.setAutoLock(i)
        }
    }
}

private fun AppUi.changePin() = push(
    Route.Pin(PinStep.CURRENT) {
        swap(Route.Pin(PinStep.NEW) {
            back()
            say(strings.pinChanged)
        })
    },
)

private fun AppUi.changePassphrase() = push(
    Route.Phrase(PhraseStep.CURRENT) {
        swap(Route.Phrase(PhraseStep.NEW) {
            back()
            say(strings.phraseChanged)
        })
    },
)

fun AppUi.viewRecoveryCode() = push(Route.Pin(PinStep.CURRENT) { swap(Route.Recovery) })

private fun AppUi.openDuress(isSet: Boolean) = push(if (isSet) Route.Pin(PinStep.CURRENT) { swap(Route.Duress) } else Route.Duress)

/** The usual PIN, then on a computer a passphrase for the start, then the new PIN. Both are saved together. */
private fun AppUi.setDuress() = push(
    Route.Pin(PinStep.CURRENT) { main ->
        fun pin(phrase: String?) = swap(
            Route.Pin(PinStep.DURESS_NEW, kind = core.security.value.pinKind, main = main) { pin ->
                core.lock.setDuress(pin, phrase)
                back()
                say(if (host.phone) strings.duressIsSet else strings.duressIsSetDesktop)
            },
        )
        if (host.phone) pin(null) else swap(Route.Phrase(PhraseStep.DURESS_NEW) { pin(it) })
    },
)

/** The account was made or restored here, so this device has the recovery code. */
@Composable
private fun isMain(ui: AppUi): Boolean {
    val stage by ui.core.stage.collectAsState()
    return (stage as? Stage.Open)?.me?.mainDevice == true
}

@Composable
fun DuressScreen(ui: AppUi) {
    val s = Q.s
    val main = isMain(ui)
    val st by ui.core.security.collectAsState()
    val phone = ui.host.phone
    Page(s.duressPin, ui) {
        Form {
            Para(if (phone) s.duressIntroPhone else s.duressIntroDesktop, color = Q.c.ink)
            Column {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Q.c.line))
                Loss(Icons.Delete, s.duressErased, s.duressErasedText)
                if (main) Loss(Icons.Key, s.duressCode, s.duressCodeText)
                Loss(Icons.Devices, s.duressStays, if (phone) s.duressStaysPhone else if (main) s.duressStaysMain else s.duressStaysDesktop)
            }
            Para(s.duressHidden)
            if (phone) Para(s.duressWaits)
            if (phone && st.fingerprint) Para(strong(s.duressFingerprintBold to true, s.duressFingerprint to false))
            Spacer(Modifier.height(1.dp))
            if (st.duress) {
                Button(s.change, ui::setDuress)
                Button(s.turnOff, {
                    ui.scope.launch {
                        ui.core.lock.clearDuress()
                        ui.say(s.duressOff)
                    }
                }, look = ButtonLook.GHOST)
            } else {
                Button(s.duressSetUp, ui::setDuress, look = ButtonLook.PRIMARY)
            }
        }
    }
}

@Composable
private fun Loss(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String) = Column {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), Arrangement.spacedBy(14.dp)) {
        Ico(icon, color = Q.c.ink2)
        Column(Modifier.weight(1f)) {
            Txt(title, style = Q.t.body.copy(lineHeight = HINT_LINE))
            Txt(text, style = Q.t.small.copy(lineHeight = HINT_LINE), color = Q.c.ink2)
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Q.c.line))
}
