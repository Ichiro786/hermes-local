package dev.syed.hermeslocal.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.syed.hermeslocal.AppController
import dev.syed.hermeslocal.engine.CommandRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

private const val TERMINAL_LINES = 400

/** An on-screen guest shell backed by a single pipe session and an in-memory scrollback. */
@Composable
fun TerminalScreen(onBack: () -> Unit) {
    val settings by AppController.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var session by remember(attempt) { mutableStateOf<CommandRunner.Session?>(null) }
    var error by remember(attempt) { mutableStateOf<String?>(null) }
    var closed by remember(attempt) { mutableStateOf(false) }
    var sending by remember(attempt) { mutableStateOf(false) }
    var input by remember(attempt) { mutableStateOf("") }
    val output = remember(attempt) { MutableStateFlow<List<String>>(emptyList()) }
    val lines by output.collectAsStateWithLifecycle()
    val list = rememberLazyListState()

    LaunchedEffect(attempt) {
        var started: CommandRunner.Session? = null
        try {
            withContext(Dispatchers.IO) {
                // Retain the process here even if the screen leaves during startup.
                started = AppController.runner.startSession(listOf("/bin/bash", "-i")) { raw ->
                    val line = stripAnsi(raw)
                    if (line.isNotEmpty()) output.update { it.takeLast(TERMINAL_LINES - 1) + line }
                }
            }
            val active = checkNotNull(started)
            session = active
            runInterruptible(Dispatchers.IO) { active.waitFor() }
            started = null
            closed = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not open the terminal."
        } finally {
            session = null
            started?.let { active ->
                withContext(NonCancellable + Dispatchers.IO) { runCatching { active.cancel() } }
            }
        }
    }
    LaunchedEffect(lines) {
        if (lines.isNotEmpty()) list.scrollToItem(lines.lastIndex)
    }

    fun send() {
        val active = session ?: return
        if (sending) return
        val command = input
        input = ""
        sending = true
        scope.launch {
            try {
                val sent = withContext(Dispatchers.IO) { active.send(command + "\n") }
                if (!sent && session === active) {
                    session = null
                    withContext(Dispatchers.IO) { runCatching { active.cancel() } }
                    closed = true
                }
            } finally {
                sending = false
            }
        }
    }

    ScreenFrame("Terminal", onBack, scroll = false) {
        Text(
            "Pipe session. Full-screen apps and shell job control are unavailable.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Card(
            Modifier.weight(1f).fillMaxWidth(), shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            LazyColumn(
                state = list, modifier = Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(lines) { line ->
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, softWrap = true)
                }
                if (lines.isEmpty() && session == null && error == null && !closed) {
                    item { Text("Opening terminal…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
        val failure = error
        if (closed || failure != null) {
            Text(if (closed) "Terminal closed" else failure.orEmpty())
            FilledTonalButton(onClick = { attempt++ }) { Text(if (closed) "Reconnect" else "Retry") }
        } else {
            val ready = session != null && settings.terminalWarningShown
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    input, { input = it }, modifier = Modifier.weight(1f), enabled = ready,
                    singleLine = true, label = { Text("Command") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
                Button(enabled = ready && !sending, onClick = ::send) { Text("Send") }
            }
        }
    }

    if (!settings.terminalWarningShown) {
        AlertDialog(
            onDismissRequest = onBack,
            title = { Text("Open terminal?") },
            text = { Text("This is a root shell inside the engine. Commands here can delete your Hermes data.") },
            confirmButton = {
                TextButton(onClick = { AppController.settings.update { copy(terminalWarningShown = true) } }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = onBack) { Text("Cancel") } },
        )
    }
}
