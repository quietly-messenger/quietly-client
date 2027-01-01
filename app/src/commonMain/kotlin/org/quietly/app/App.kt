package org.quietly.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.quietly.client.client.AppContent
import org.quietly.client.store.ContactState
import org.quietly.client.store.StoredMessage

@Composable
fun QuietlyApp(controller: AppController, dark: Boolean = false) {
    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
        Surface(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            val state by controller.state.collectAsState()
            Box(Modifier.fillMaxSize()) {
                when (state.screen) {
                    Screen.Register -> RegisterScreen(controller, state)
                    Screen.Unlock -> UnlockScreen(controller, state)
                    Screen.Chats -> ChatsScreen(controller, state)
                }
                Banner(state, controller::dismissMessages, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

@Composable
private fun Banner(state: UiState, dismiss: () -> Unit, modifier: Modifier) {
    val text = state.error ?: state.notice ?: return
    Card(
        modifier = modifier.padding(16.dp).widthIn(max = 560.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (state.error != null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f))
            TextButton(onClick = dismiss) { Text("OK") }
        }
    }
}

@Composable
private fun CenteredForm(title: String, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            content()
        }
    }
}

@Composable
private fun PassField(label: String, value: String, onChange: (String) -> Unit) = OutlinedTextField(
    value = value,
    onValueChange = onChange,
    label = { Text(label) },
    singleLine = true,
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    modifier = Modifier.fillMaxWidth(),
)

@Composable
private fun RegisterScreen(controller: AppController, state: UiState) {
    var server by remember { mutableStateOf(controller.defaultServer) }
    var username by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    CenteredForm("Create your Quietly account") {
        Text(
            "No phone number or e-mail. Your keys stay on this device, encrypted with your passphrase. " +
                "If you lose this device or forget the passphrase, the account cannot be recovered.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(server, { server = it.trim() }, label = { Text("Server") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            username, { username = it.trim().lowercase() }, label = { Text("Username") }, singleLine = true,
            supportingText = { Text("3–32 characters: a–z, 0–9, _") }, modifier = Modifier.fillMaxWidth(),
        )
        PassField("Passphrase", pass) { pass = it }
        PassField("Repeat passphrase", repeat) { repeat = it }
        Busy(state.busy) {
            Button(onClick = {
                controller.register(server, username, pass.toCharArray(), repeat.toCharArray())
                pass = ""; repeat = ""
            }, modifier = Modifier.fillMaxWidth()) { Text("Create account") }
        }
    }
}

@Composable
private fun UnlockScreen(controller: AppController, state: UiState) {
    var pass by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    CenteredForm("Unlock Quietly") {
        PassField("Passphrase", pass) { pass = it }
        Busy(state.busy) {
            Button(onClick = { controller.unlock(pass.toCharArray()); pass = "" }, modifier = Modifier.fillMaxWidth()) { Text("Unlock") }
        }
        TextButton(onClick = { confirmDelete = true }) { Text("Delete this profile…") }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this profile?") },
            text = {
                Text(
                    "This removes the keys stored on this device. The account cannot be used from here again, " +
                        "and there is no recovery. Use this only for a profile you no longer need or one whose registration failed.",
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; controller.deleteProfile() }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Busy(busy: String?, content: @Composable () -> Unit) {
    if (busy == null) {
        content()
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.width(24.dp).height(24.dp))
            Spacer(Modifier.width(12.dp))
            Text(busy)
        }
    }
}

@Composable
private fun ChatsScreen(controller: AppController, state: UiState) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 720.dp
        if (wide) {
            Row(Modifier.fillMaxSize()) {
                ContactList(controller, state, Modifier.width(300.dp).fillMaxHeight())
                Box(Modifier.fillMaxHeight().width(1.dp)) { HorizontalDivider(Modifier.fillMaxHeight()) }
                Conversation(controller, state, showBack = false, modifier = Modifier.weight(1f).fillMaxHeight())
            }
        } else if (state.selected == null) {
            ContactList(controller, state, Modifier.fillMaxSize())
        } else {
            Conversation(controller, state, showBack = true, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun ContactList(controller: AppController, state: UiState, modifier: Modifier) {
    var newContact by remember { mutableStateOf("") }
    Column(modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state.me, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(if (state.online) "online" else "offline", style = MaterialTheme.typography.labelSmall)
            TextButton(onClick = controller::lock) { Text("Lock") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                newContact, { newContact = it.trim().lowercase() }, label = { Text("Add contact by username") },
                singleLine = true, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { controller.addContact(newContact); newContact = "" }, enabled = newContact.length >= 3) { Text("Add") }
        }
        state.busy?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        LazyColumn(Modifier.fillMaxSize()) {
            items(state.contacts, key = { it.userId }) { c ->
                val changed = c.devices.any { !it.revoked && (it.pendingIkDh != null || !it.approved) }
                Column(
                    Modifier.fillMaxWidth().clickable { controller.select(c.userId) }.padding(vertical = 10.dp, horizontal = 4.dp),
                ) {
                    Text(
                        if (c.username.isEmpty()) "Unknown sender" else c.username,
                        fontWeight = if (c.userId == state.selected) FontWeight.Bold else FontWeight.Normal,
                    )
                    val active = c.devices.filter { !it.revoked }
                    val sub = when {
                        changed -> "Needs your approval"
                        c.username.isEmpty() -> c.userId
                        active.isNotEmpty() && active.all { it.verified } -> "Verified"
                        else -> "Not verified"
                    }
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = if (changed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun Conversation(controller: AppController, state: UiState, showBack: Boolean, modifier: Modifier) {
    val contact = state.contacts.firstOrNull { it.userId == state.selected }
    if (contact == null) {
        Box(modifier, contentAlignment = Alignment.Center) { Text("Add a contact by username to start a conversation.") }
        return
    }
    var draft by remember(contact.userId) { mutableStateOf("") }
    var showSafety by remember(contact.userId) { mutableStateOf(false) }
    Column(modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (showBack) TextButton(onClick = { controller.select(null) }) { Text("‹ Back") }
            Text(contact.username.ifEmpty { "Unknown sender" }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (contact.username.isNotEmpty()) OutlinedButton(onClick = { showSafety = true }) { Text("Safety number") }
        }
        if (contact.username.isEmpty()) NameUnknown(controller, contact)
        contact.devices.filter { !it.revoked && (it.pendingIkDh != null || !it.approved) }.forEach { d ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        if (d.pendingIkDh != null) {
                            "${contact.username}'s device ${d.deviceId} has new security keys. This happens after a reinstall, " +
                                "but it can also mean someone is intercepting. Messages to this device are paused."
                        } else {
                            "${contact.username} has a new device (${d.deviceId}). If they did not add one, someone may be " +
                                "listening in. Nothing is sent to it until you approve it."
                        },
                    )
                    if (contact.username.isNotEmpty()) {
                        TextButton(onClick = { controller.approveKeys(contact.username, d.deviceId) }) {
                            Text(if (d.pendingIkDh != null) "I checked with them, accept the new keys" else "I checked with them, approve this device")
                        }
                    }
                }
            }
        }
        val listState = rememberLazyListState()
        LaunchedEffect(state.messages.size) { if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.size - 1) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(state.messages, key = { i, _ -> i }) { _, m -> Bubble(m) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                draft, { if (it.length <= AppContent.MAX_TEXT_CHARS) draft = it },
                placeholder = { Text("Message") }, modifier = Modifier.weight(1f), maxLines = 5,
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { controller.send(draft); draft = "" },
                enabled = draft.isNotBlank() && contact.username.isNotEmpty(),
            ) { Text("Send") }
        }
    }
    if (showSafety) SafetyDialog(controller, contact) { showSafety = false }
}

@Composable
private fun NameUnknown(controller: AppController, contact: ContactState) {
    var name by remember(contact.userId) { mutableStateOf("") }
    Card {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("This person is not in your contacts. If you know their username, enter it; the server has to confirm it belongs to this account.")
            Text(contact.userId, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { name = it.trim().lowercase() }, label = { Text("Username") }, singleLine = true, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Button(onClick = { controller.nameContact(contact.userId, name) }, enabled = name.length >= 3) { Text("Save") }
            }
        }
    }
}

@Composable
private fun Bubble(m: StoredMessage) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.outgoing) Arrangement.End else Arrangement.Start) {
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (m.outgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            ),
            modifier = Modifier.widthIn(max = 480.dp),
        ) {
            Column(Modifier.padding(10.dp)) {
                if (m.fromUnapprovedDevice) {
                    Text("From a new device you have not approved", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
                // Bodies were sanitized on receipt; sanitize again in case of an older profile.
                Text(AppContent.sanitizeForDisplay(m.body))
            }
        }
    }
}

@Composable
private fun SafetyDialog(controller: AppController, contact: ContactState, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Safety number with ${contact.username}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Compare these numbers with ${contact.username} in person or over a call. If they match, nobody is in the middle.")
                contact.devices.filter { it.sendable }.forEach { d ->
                    Text("Device ${d.deviceId}${if (d.verified) " (verified)" else ""}", fontWeight = FontWeight.Bold)
                    Text(controller.safetyNumber(contact.username, d.deviceId), fontFamily = FontFamily.Monospace)
                    if (!d.verified) TextButton(onClick = { controller.markVerified(contact.username, d.deviceId) }) { Text("They match") }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}
