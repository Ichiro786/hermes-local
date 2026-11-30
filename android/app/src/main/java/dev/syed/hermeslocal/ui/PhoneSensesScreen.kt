package dev.syed.hermeslocal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.syed.hermeslocal.providers.PhoneSenses
import dev.syed.hermeslocal.providers.PhoneSensesStatus

@Composable
fun PhoneSensesScreen(onBack: () -> Unit) {
    val status by PhoneSenses.status.collectAsStateWithLifecycle()
    var helperUrl by remember { mutableStateOf(PhoneSensesStatus.DEFAULT_HELPER_URL) }
    var pairingToken by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf("idle") }
    var message by remember { mutableStateOf<String?>(null) }
    var forgetConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { PhoneSenses.refresh() }
    LaunchedEffect(status?.connection) {
        if (status?.connection == PhoneSensesStatus.Connection.Checking) {
            busy = true
        } else {
            busy = false
            when (operation) {
                "configure" -> if (status?.connection != PhoneSensesStatus.Connection.Verified) {
                    message = status?.detail ?: "Pairing failed. Previous settings were kept."
                }
                "check" -> message = status?.detail?.takeIf { status?.connection != PhoneSensesStatus.Connection.Verified }
                "forget" -> if (status?.configured == false) message = status?.detail
            }
            operation = "idle"
        }
    }
    LaunchedEffect(status?.helperUrl) { status?.let { helperUrl = it.helperUrl } }

    ScreenFrame("Phone Senses", onBack) {
        SectionChip(Icons.Rounded.Hub, "Secure pairing")
        Card(
            Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Connect the Termux helper", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Keep the Phone Senses helper running in Termux. Enter the helper URL and its existing pairing code here. " +
                        "The code is sent directly to Hermes over stdin, checked with a signed ping, then saved only if verification succeeds.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = helperUrl, onValueChange = { helperUrl = it.trim(); message = null },
                    label = { Text("Helper URL") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false), enabled = !busy,
                )
                OutlinedTextField(
                    value = pairingToken, onValueChange = { pairingToken = it.filterNot(Char::isWhitespace); message = null },
                    label = { Text(if (status?.configured == true) "Replace pairing code" else "Pairing code") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    supportingText = { Text("Hidden while typing; never shown again after saving.") },
                )
                Text(statusLine(status), style = MaterialTheme.typography.bodyMedium, color = statusColor(status))
                status?.detail?.takeIf { status?.connection != PhoneSensesStatus.Connection.Verified }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Button(
                    onClick = {
                        operation = "configure"
                        message = PhoneSenses.configure(helperUrl, pairingToken)
                        pairingToken = ""
                        busy = message == null
                    }, enabled = !busy && helperUrl.isNotBlank() && pairingToken.isNotBlank(),
                    shapes = ButtonDefaults.shapes(),
                ) { Text(if (busy) "Verifying…" else "Save & verify") }
                FilledTonalButton(
                    onClick = { operation = "check"; message = null; PhoneSenses.check() },
                    enabled = !busy && status?.configured == true, shapes = ButtonDefaults.shapes(),
                ) { Text(if (busy) "Checking…" else "Check connection") }
                if (status?.configured == true) {
                    TextButton(onClick = { forgetConfirm = true }, enabled = !busy) { Text("Forget pairing") }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "The pairing code is stored in Hermes' profile secret file (not ordinary app settings). " +
                "Remote helpers require HTTPS; plain HTTP is accepted only for loopback on this phone.",
            Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (forgetConfirm) AlertDialog(
        onDismissRequest = { if (!busy) forgetConfirm = false },
        title = { Text("Forget Phone Senses pairing?") },
        text = { Text("This removes the saved pairing code from this Hermes profile. It does not revoke or rotate the code in Termux.") },
        confirmButton = {
            TextButton(onClick = { forgetConfirm = false; operation = "forget"; message = null; PhoneSenses.forget() }, enabled = !busy) { Text("Forget") }
        },
        dismissButton = { TextButton(onClick = { forgetConfirm = false }, enabled = !busy) { Text("Cancel") } },
    )
}

@Composable
private fun statusLine(status: PhoneSensesStatus?): String = when {
    status == null -> "Reading pairing status…"
    status.connection == PhoneSensesStatus.Connection.Checking -> "Checking signed connection…"
    status.connection == PhoneSensesStatus.Connection.Verified -> "Connected · pairing verified"
    status.connection == PhoneSensesStatus.Connection.Unreachable -> "Helper unavailable"
    status.connection == PhoneSensesStatus.Connection.Unauthorized -> "Pairing code rejected"
    status.connection == PhoneSensesStatus.Connection.NotPaired -> "Not paired yet"
    status.connection == PhoneSensesStatus.Connection.Error -> "Could not verify connection"
    status.configured -> "Pairing saved · not yet verified"
    else -> "Pairing code not set"
}

@Composable
private fun statusColor(status: PhoneSensesStatus?) = when (status?.connection) {
    PhoneSensesStatus.Connection.Verified -> MaterialTheme.colorScheme.primary
    PhoneSensesStatus.Connection.Unreachable, PhoneSensesStatus.Connection.Unauthorized, PhoneSensesStatus.Connection.Error -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
