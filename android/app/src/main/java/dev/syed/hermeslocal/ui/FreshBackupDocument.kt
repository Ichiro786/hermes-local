package dev.syed.hermeslocal.ui

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException

/** Save to a new provider document; a folder grant is never used as a write target. Run on IO. */
internal suspend fun saveBackupToTree(
    resolver: ContentResolver,
    tree: Uri,
    stagingParent: File,
    kind: ArchiveKind,
    name: String,
    generate: suspend (File) -> Unit,
) {
    if (tree.scheme != ContentResolver.SCHEME_CONTENT || !DocumentsContract.isTreeUri(tree)) {
        throw IOException("Choose a folder in the Android file picker.")
    }
    val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    var attemptedCreation = false
    try {
        saveStagedBackup(stagingParent, name, generate) {
            attemptedCreation = true
            // DocumentsProvider.createDocument requires a newly generated ID, even on a name collision.
            // Never look up or open an existing child by display name.
            val child = DocumentsContract.createDocument(resolver, parent, kind.mimeType, name)
                ?: throw IOException("Could not create a new archive in the selected folder.")
            resolver.openOutputStream(child, "w")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (!attemptedCreation || e is BackupStagingCleanupException) throw e
        val details = e.message ?: "Could not save the archive."
        val failure = IOException("$details\n\nThe selected folder may contain an incomplete new archive. Check it before retrying.", e)
        e.suppressed.forEach(failure::addSuppressed)
        throw failure
    }
}
