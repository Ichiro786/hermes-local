package dev.syed.hermeslocal.ui

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

private const val SAVE_BUFFER = 64 * 1024
private const val CLEANUP_WARNING = "Could not remove the temporary backup from app storage."

internal class BackupStagingCleanupException(cause: Exception) : IOException(CLEANUP_WARNING, cause)

internal fun backupOperationMessage(error: Exception): String = when {
    error is BackupStagingCleanupException -> "The archive was saved. $CLEANUP_WARNING"
    error.suppressed.any { it is BackupStagingCleanupException } ->
        "${error.message ?: "The operation failed."}\n\n$CLEANUP_WARNING"
    else -> error.message ?: "The operation failed."
}

/** Owns only a fresh staging directory. The caller owns the destination document. Run on IO. */
internal suspend fun saveStagedBackup(
    stagingParent: File,
    name: String,
    generate: suspend (File) -> Unit,
    openDestination: () -> OutputStream?,
) {
    require(name.isNotBlank() && File(name).name == name && name != "." && name != "..")
    val staging = Files.createTempDirectory(stagingParent.toPath(), "archive-")
    var failure: Throwable? = null
    try {
        val archive = staging.resolve(name)
        generate(archive.toFile())
        currentCoroutineContext().ensureActive()
        if (!Files.isRegularFile(archive, NOFOLLOW_LINKS)) throw IOException("Hermes did not create the archive.")
        Files.newInputStream(archive, NOFOLLOW_LINKS).use { input ->
            val coroutine = currentCoroutineContext()
            coroutine.ensureActive()
            val destination = openDestination() ?: throw IOException("Could not open the destination file.")
            destination.use { out ->
                val buffer = ByteArray(SAVE_BUFFER)
                while (true) {
                    coroutine.ensureActive()
                    val size = input.read(buffer)
                    if (size == -1) break
                    coroutine.ensureActive()
                    out.write(buffer, 0, size)
                }
            }
        }
    } catch (e: Throwable) {
        failure = e
        throw e
    } finally {
        try {
            // The guest CLI can also leave hidden partial files. Never follow staging symlinks.
            Files.walkFileTree(staging, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            })
        } catch (cleanup: Exception) {
            val details = BackupStagingCleanupException(cleanup)
            if (failure != null) failure.addSuppressed(details) else throw details
        }
    }
}
