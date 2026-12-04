package dev.syed.hermeslocal.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.MainThread
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.syed.hermeslocal.AppController
import dev.syed.hermeslocal.engine.CommandRunner
import dev.syed.hermeslocal.engine.EngineState
import dev.syed.hermeslocal.engine.EngineStatus
import dev.syed.hermeslocal.engine.Phase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal const val BACKUP_STAGING_DIR = "/tmp/hermes-local-archive-save"
private const val SECRET_WARNING = "A full backup can contain sign-ins, API keys, and other private data. " +
    "Anyone with the archive may be able to access your accounts. Keep it private."
private const val PROFILE_WARNING = "A profile archive can contain private data. Keep it private. " +
    "To share it, use your Files app after saving."
private val backupStamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", java.util.Locale.ROOT)

/** User-initiated full backup and profile export through the guest CLI. */
@Composable
fun BackupScreen(status: EngineStatus, onBack: () -> Unit) {
    val exports = AppController.backupExport
    val exportState by exports.state.collectAsStateWithLifecycle()
    var total by remember { mutableStateOf<Long?>(null) }
    var sizeError by remember { mutableStateOf<String?>(null) }
    var profiles by remember { mutableStateOf<List<ProfileInfo>?>(null) }
    var profileError by remember { mutableStateOf<String?>(null) }
    var pendingFullExport by rememberSaveable { mutableStateOf(false) }
    var pendingProfileExport by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmBackup by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        launch {
            try {
                total = withContext(Dispatchers.IO) { AppController.storage.scan().total }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sizeError = e.message ?: "Could not measure app data."
            }
        }
        try {
            val listed = listProfiles()
            if (profiles == null) profiles = listed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (profiles == null) {
                profiles = emptyList()
                profileError = e.message ?: "Could not load profiles."
            }
        }
    }

    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        val awaitingFolder = pendingFullExport
        pendingFullExport = false
        if (folder != null && awaitingFolder) exports.saveFull(folder)
    }
    val saveProfile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        val profile = pendingProfileExport
        pendingProfileExport = null
        if (folder != null && profile != null) exports.saveProfile(folder, profile)
    }

    fun canChooseExport() = exports.state.value.work == null &&
        !pendingFullExport && pendingProfileExport == null

    val activeWork = exportState.work
    val idle = activeWork == null && !pendingFullExport && pendingProfileExport == null
    BackHandler(enabled = !idle) {}
    ScreenFrame("Backup & restore", onBack = { if (idle) onBack() }) {
        activeWork?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        SectionChip(Icons.Rounded.Download, "Full backup")
        BackupGroup {
            Text(total?.let { "App data on this phone: ${bytesLabel(it)}" } ?: sizeError ?: "Measuring app data…")
            if (status.phase != Phase.Running) Text("Start Hermes with the lever to make a full backup.")
            Button(enabled = idle && total != null && status.phase == Phase.Running, onClick = { confirmBackup = true }) {
                Text("Back up everything")
            }
        }

        SectionChip(Icons.Rounded.Download, "Export one bot")
        BackupGroup {
            Text(PROFILE_WARNING, style = MaterialTheme.typography.bodyMedium)
            when {
                profiles == null -> Text("Loading profiles…")
                profiles.isNullOrEmpty() -> Text(profileError?.let { "Profiles unavailable.\n$it" } ?: "No profiles found.")
                else -> profiles.orEmpty().forEach { profile ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (profile.isActive) "${profile.name} (active)" else profile.name,
                            Modifier.weight(1f),
                        )
                        TextButton(enabled = idle, onClick = {
                            if (canChooseExport()) {
                                pendingProfileExport = profile.name
                                saveProfile.launch(null)
                            }
                        }) { Text("Export") }
                    }
                }
            }
        }

        BackupGroup {
            Text("Restore is unavailable in this build. Your backups can still be saved.")
        }
    }

    if (confirmBackup) ConfirmDialog(
        "Back up everything?", "$SECRET_WARNING\n\nChoose a writable folder. To share the backup, use your Files app after saving.",
        "Choose location", { confirmBackup = false },
    ) {
        if (canChooseExport()) {
            pendingFullExport = true
            saveZip.launch(null)
        }
    }

    exportState.message?.let { details ->
        val dismiss = exports::dismissMessage
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("Backup & restore") },
            text = { Text(details, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = dismiss) { Text("OK") } },
        )
    }
}

/** Progress and outcome live for as long as the application-scoped export job. */
internal class BackupExport(context: Context, private val scope: CoroutineScope) {
    private val app = context.applicationContext

    data class State(val work: String? = null, val message: String? = null)

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    @MainThread
    fun saveFull(tree: Uri) = save("Saving full backup…", "full backup") {
        val estimate = AppController.storage.scan().total
        val usable = app.filesDir.usableSpace
        if (usable / 2 < estimate) {
            throw IOException("App data: ${bytesLabel(estimate)}. Free space: ${bytesLabel(usable)}. " +
                "A full backup needs at least twice the app data size free.")
        }
        if (EngineState.status.value.phase != Phase.Running) {
            throw IOException("Start Hermes with the lever to make a full backup.")
        }
        val name = "hermes-backup-${LocalDateTime.now().format(backupStamp)}.zip"
        saveBackupToTree(app, tree, ArchiveKind.FULL_ZIP, name) { guest ->
            AppController.runner.run(listOf("hermes", "backup", "-o", guest), timeoutSec = 1200).requireSuccess()
        }
    }

    @MainThread
    fun saveProfile(tree: Uri, profile: String) = save("Saving $profile…", "profile archive") {
        require(profileId.matches(profile))
        val name = "$profile-${LocalDateTime.now().format(backupStamp)}.tar.gz"
        saveBackupToTree(app, tree, ArchiveKind.PROFILE_TAR_GZ, name) { guest ->
            AppController.runner.run(listOf("hermes", "profile", "export", profile, "-o", guest), timeoutSec = 600).requireSuccess()
        }
    }

    @MainThread
    fun dismissMessage() {
        mutableState.value = mutableState.value.copy(message = null)
    }

    @MainThread
    private fun save(label: String, archive: String, block: suspend () -> Unit) {
        // Claim the shared slot before launching, even if the UI has not recomposed yet.
        if (mutableState.value.work != null) return
        mutableState.value = State(work = label)
        scope.launch {
            var message: String? = null
            try {
                withContext(Dispatchers.IO) { block() }
                message = "Saved the $archive in the selected folder. To share it, use your Files app."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = backupOperationMessage(e)
            } finally {
                mutableState.value = State(message = message)
            }
        }
    }
}

@Composable
private fun BackupGroup(content: @Composable () -> Unit) {
    Group {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
}

private fun CommandRunner.Result.details() = "Hermes exit code $exitCode\n$output"

private fun CommandRunner.Result.requireSuccess() {
    if (exitCode != 0) throw IOException(details())
}

private suspend fun listProfiles(): List<ProfileInfo> {
    val result = AppController.runner.run(listOf("hermes", "profile", "list"), timeoutSec = 60)
    result.requireSuccess()
    return parseProfileList(result.output)
}

private fun guestArchiveDirectory(base: String): File {
    val paths = AppController.paths
    val parent = paths.guestFile(base)
    check(parent.canonicalFile == File(paths.rootfs.canonicalFile, base.trimStart('/'))) { "Invalid guest archive directory." }
    if (!parent.mkdirs() && !parent.isDirectory) throw IOException("Could not create $base.")
    return parent
}

private suspend fun saveBackupToTree(
    context: Context,
    tree: Uri,
    kind: ArchiveKind,
    name: String,
    generate: suspend (String) -> Unit,
) = saveBackupToTree(context.contentResolver, tree, guestArchiveDirectory(BACKUP_STAGING_DIR), kind, name) { file ->
    generate("$BACKUP_STAGING_DIR/${file.parentFile!!.name}/${file.name}")
}
