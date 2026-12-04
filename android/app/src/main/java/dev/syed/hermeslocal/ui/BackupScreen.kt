package dev.syed.hermeslocal.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.syed.hermeslocal.AppController
import dev.syed.hermeslocal.engine.CommandRunner
import dev.syed.hermeslocal.engine.EngineState
import dev.syed.hermeslocal.engine.EngineStatus
import dev.syed.hermeslocal.engine.NativeFs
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
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipFile

internal const val BACKUP_STAGING_DIR = "/tmp/hermes-local-archive-save"
private const val IMPORT_DIR = "/tmp/hermes-local-import"
private const val COPY_BUFFER = 64 * 1024
private const val STOP_FIRST = "Stop Hermes with the lever first."
private const val SECRET_WARNING = "A full backup can contain sign-ins, API keys, and other private data. " +
    "Anyone with the archive may be able to access your accounts. Keep it private."
private const val PROFILE_WARNING = "A profile archive can contain private data. Keep it private. " +
    "To share it, use your Files app after saving."
private val backupStamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", java.util.Locale.ROOT)
private val backupDate = Regex("""hermes-backup-(\d{8}|\d{4}-\d{2}-\d{2})-(\d{6})\.zip""", RegexOption.IGNORE_CASE)
private val importedId = Regex("""(?m)^✓ Imported profile '($profileId)' at """)
private val importPrefix = Regex("""(?m)^Detected archive prefix: '(\.?hermes/)'""")
private val archivedProfile = Regex("""profiles/($profileId)/(?:config\.yaml|\.env|SOUL\.md|profile\.yaml|auth\.json|state\.db)""")

private data class ImportArchive(val uri: Uri, val name: String, val kind: ArchiveKind)

private val Phase.blocksImport get() = this == Phase.Running || this == Phase.Starting || this == Phase.Stopping

/** User-initiated backup, profile export and restore through the guest CLI. */
@Composable
fun BackupScreen(status: EngineStatus, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val exports = AppController.backupExport
    val exportState by exports.state.collectAsStateWithLifecycle()
    var total by remember { mutableStateOf<Long?>(null) }
    var sizeError by remember { mutableStateOf<String?>(null) }
    var profiles by remember { mutableStateOf<List<ProfileInfo>?>(null) }
    var profileError by remember { mutableStateOf<String?>(null) }
    var work by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var pendingFullExport by rememberSaveable { mutableStateOf(false) }
    var pendingProfileExport by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmBackup by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<ImportArchive?>(null) }
    var keepHost by remember { mutableStateOf(false) }
    var renameError by remember { mutableStateOf<String?>(null) }
    var newName by remember { mutableStateOf("") }

    fun workOn(label: String, block: suspend () -> Unit) {
        if (work != null || exports.state.value.work != null) return
        work = label
        message = null
        AppController.scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = backupOperationMessage(e)
            } finally {
                work = null
            }
        }
    }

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

    fun selectArchive(uri: Uri, kind: ArchiveKind) = workOn("Reading archive…") {
        if (EngineState.status.value.phase.blocksImport) throw IOException(STOP_FIRST)
        val name = withContext(Dispatchers.IO) {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }
        if (name == null || archiveKind(name) != kind) {
            throw IOException("Choose a ${kind.extension} archive.")
        }
        keepHost = false
        renameError = null
        newName = ""
        pendingImport = ImportArchive(uri, name, kind)
    }

    fun importArchive(archive: ImportArchive, name: String?) {
        val preserveHost = keepHost
        pendingImport = null
        workOn("Importing…") {
            val (result, expected) = restoreArchive(app, archive, preserveHost, name)
            if (result.exitCode != 0 && archive.kind == ArchiveKind.PROFILE_TAR_GZ &&
                result.output.lineSequence().any {
                    it.startsWith("Error: ") && (it.contains("already exists") || it.contains("--name"))
                }
            ) {
                renameError = result.details()
                newName = name.orEmpty()
                pendingImport = archive
                return@workOn
            }
            result.requireSuccess()
            try {
                val listed = listProfiles()
                profiles = listed
                profileError = null
                if (expected.isNullOrEmpty()) throw IOException("Could not identify the imported profiles.")
                val missing = expected - listed.map { it.name }.toSet()
                if (missing.isNotEmpty()) throw IOException("Missing from the profile list: ${missing.joinToString()}")
                message = "Import complete. Verified ${expected.joinToString()}. Start Hermes with the lever when you’re ready."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Import exited with code 0. Profile verification failed.\n${e.message.orEmpty()}\n\n${result.output}"
            }
        }
    }

    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri -> selectArchive(uri, ArchiveKind.FULL_ZIP) }
    }
    val pickProfile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri -> selectArchive(uri, ArchiveKind.PROFILE_TAR_GZ) }
    }
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        val awaitingFolder = pendingFullExport
        pendingFullExport = false
        if (folder != null && awaitingFolder && work == null) exports.saveFull(folder)
    }
    val saveProfile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        val profile = pendingProfileExport
        pendingProfileExport = null
        if (folder != null && profile != null && work == null) exports.saveProfile(folder, profile)
    }

    fun canChooseExport() = work == null && exports.state.value.work == null &&
        !pendingFullExport && pendingProfileExport == null

    val activeWork = work ?: exportState.work
    val idle = activeWork == null && !pendingFullExport && pendingProfileExport == null
    val canImport = idle && !status.phase.blocksImport && status.phase != Phase.Installing && status.phase != Phase.NotInstalled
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

        SectionChip(Icons.Rounded.FileOpen, "Import")
        BackupGroup {
            if (status.phase.blocksImport) Text(STOP_FIRST, color = MaterialTheme.status.busy)
            if (status.phase == Phase.NotInstalled) Text("Install the engine before importing.")
            FilledTonalButton(enabled = canImport, onClick = { pickZip.launch(arrayOf("application/zip")) }) {
                Text("Import full backup (.zip)")
            }
            FilledTonalButton(enabled = canImport, onClick = {
                pickProfile.launch(arrayOf("application/gzip", "application/x-gzip", "application/x-tar"))
            }) { Text("Import one bot (.tar.gz)") }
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

    pendingImport?.let { archive ->
        val full = archive.kind == ArchiveKind.FULL_ZIP
        val error = renameError
        val name = newName.trim().lowercase()
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text(if (error == null) "Import archive?" else "Import with a different name") },
            text = {
                Column(
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Source: ${archive.name}\nDestination: This phone (/root/.hermes)")
                    backupDate.matchEntire(archive.name)?.destructured?.let { (day, time) ->
                        val stamp = "${day.replace("-", "")}-$time"
                        runCatching { LocalDateTime.parse(stamp, backupStamp) }.getOrNull()?.let {
                            Text("Backup date: ${it.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))}")
                        }
                    }
                    if (full) {
                        Text(SECRET_WARNING)
                        Text("Importing can overwrite this phone’s existing Hermes files.")
                    }
                    Text("Archives can contain hooks, scripts or plugins the gateway will load. Import only archives you created or trust.")
                    Text("If the Hermes versions differ, update the engine first.")
                    if (full) {
                        Row(
                            Modifier.fillMaxWidth().toggleable(keepHost, role = Role.Checkbox, onValueChange = { keepHost = it }),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = keepHost, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                            Text("Ask Hermes to preserve this phone’s Nous sign-in and host-managed settings")
                        }
                        if (keepHost) {
                            Text("Other provider credentials can still come from the archive.")
                            Text("Hermes first makes a safety backup of this phone’s data. This uses disk space and takes time.")
                        }
                    }
                    if (error != null) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        OutlinedTextField(
                            newName, { newName = it }, singleLine = true, label = { Text("New profile name") },
                            supportingText = { Text("Use up to 64 letters, digits, hyphens or underscores. Start with a letter or digit.") },
                        )
                    }
                    if (status.phase.blocksImport) Text(STOP_FIRST, color = MaterialTheme.status.busy)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canImport && (error == null || (name != "default" && profileId.matches(name))),
                    onClick = { importArchive(archive, name.takeIf { error != null }) },
                ) { Text(if (error == null) "Import" else "Retry import") }
            },
            dismissButton = { TextButton(onClick = { pendingImport = null }) { Text("Cancel") } },
        )
    }

    (message ?: exportState.message)?.let { details ->
        val dismiss = { if (message != null) message = null else exports.dismissMessage() }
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

private fun freshGuestDir(base: String): String =
    "$base/${Files.createTempDirectory(guestArchiveDirectory(base).toPath(), "archive-").fileName}"

private suspend fun saveBackupToTree(
    context: Context,
    tree: Uri,
    kind: ArchiveKind,
    name: String,
    generate: suspend (String) -> Unit,
) = saveBackupToTree(context.contentResolver, tree, guestArchiveDirectory(BACKUP_STAGING_DIR), kind, name) { file ->
    generate("$BACKUP_STAGING_DIR/${file.parentFile!!.name}/${file.name}")
}

private suspend fun restoreArchive(
    context: Context,
    archive: ImportArchive,
    keepHost: Boolean,
    newName: String?,
): Pair<CommandRunner.Result, Set<String>?> = withContext(Dispatchers.IO) {
    fun checkStopped() {
        val phase = EngineState.status.value.phase
        if (phase.blocksImport) throw IOException(STOP_FIRST)
        if (phase == Phase.Installing) throw IOException("Wait for the engine installation to finish.")
        if (phase == Phase.NotInstalled) throw IOException("Install the engine before importing.")
    }
    checkStopped()
    val full = archive.kind == ArchiveKind.FULL_ZIP
    val dir = freshGuestDir(IMPORT_DIR)
    try {
        // Document providers control the display name. Use a bounded leaf within the fresh directory.
        val leaf = archive.name.substringAfterLast('/').substringAfterLast('\\')
            .dropLast(archive.kind.extension.length).take(60).replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifEmpty { "restore" } + archive.kind.extension
        val guest = "$dir/$leaf"
        val file = AppController.paths.guestFile(guest)
        val source = context.contentResolver.openInputStream(archive.uri)
            ?: throw IOException("Could not open ${archive.name}.")
        source.use { input -> file.outputStream().use { out -> input.copyTo(out, COPY_BUFFER) } }
        checkStopped()
        val command = if (full) {
            listOf("hermes", "import", guest, "--force") + if (keepHost) listOf("--keep-host") else emptyList()
        } else {
            listOf("hermes", "profile", "import", guest) + if (newName != null) listOf("--name", newName) else emptyList()
        }
        val result = AppController.runner.run(command, timeoutSec = if (full) 1200 else 600)
        val expected = if (result.exitCode != 0) null else if (full) {
            val prefix = importPrefix.find(result.output)?.groupValues?.get(1).orEmpty()
            try {
                ZipFile(file).use { zip ->
                    zip.entries().asSequence().mapNotNull {
                        if (it.isDirectory) null else archivedProfile.matchEntire(it.name.removePrefix(prefix))?.groupValues?.get(1)
                    }.toSet() + "default"
                }
            } catch (_: IOException) {
                null // The CLI reported success, but the app cannot confirm which profiles to look for.
            }
        } else {
            (newName ?: importedId.find(result.output)?.groupValues?.get(1))?.let { setOf(it) }
        }
        result to expected
    } finally {
        NativeFs.deleteTree(AppController.paths.guestFile(dir))
    }
}
