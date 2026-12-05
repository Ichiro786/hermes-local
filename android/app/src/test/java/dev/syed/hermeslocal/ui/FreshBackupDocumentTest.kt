package dev.syed.hermeslocal.ui

import android.app.Application
import android.content.ContentResolver
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FreshBackupDocumentTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun createsASeparateDocumentEvenWhenTheRequestedNameExists() {
        val old = temp.newFile("backup.zip").apply { writeText("original backup") }
        val fresh = File(temp.root, "backup (1).zip")
        val provider = installProvider(fresh)
        val staging = temp.newFolder("staging")
        val data = byteArrayOf(8, 9, 10)
        runBlocking {
            saveBackupToTree(resolver, tree, staging, ArchiveKind.FULL_ZIP, old.name) { it.writeBytes(data) }
        }
        assertEquals(listOf("create:root:application/zip:backup.zip", "open:fresh:w"), provider.operations)
        assertEquals("original backup", old.readText())
        assertArrayEquals(data, fresh.readBytes())
        assertTrue(staging.list()!!.isEmpty())
    }

    @Test fun failingToOpenTheNewDocumentLeavesOlderExportAndReportsIncompleteFile() {
        val old = temp.newFile("bot.tar.gz").apply { writeText("original profile") }
        val fresh = File(temp.root, "bot-copy.tar.gz")
        val provider = installProvider(fresh, failOpen = true)
        val staging = temp.newFolder("staging")
        val failure = assertThrows(IOException::class.java) {
            runBlocking {
                saveBackupToTree(resolver, tree, staging, ArchiveKind.PROFILE_TAR_GZ, old.name) { it.writeText("new profile") }
            }
        }
        assertEquals(listOf("create:root:application/gzip:bot.tar.gz", "open:fresh:w"), provider.operations)
        assertEquals("original profile", old.readText())
        assertEquals("", fresh.readText())
        assertTrue(failure.message.orEmpty().contains("incomplete new archive"))
        assertTrue(staging.list()!!.isEmpty())
    }

    private val resolver: ContentResolver get() = RuntimeEnvironment.getApplication().contentResolver
    private val tree get() = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")

    private fun installProvider(fresh: File, failOpen: Boolean = false) = TestDocumentsProvider(fresh, failOpen).also {
        it.attachInfo(RuntimeEnvironment.getApplication(), ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
            writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
        })
        ShadowContentResolver.registerProviderInternal(AUTHORITY, it)
    }

    private class TestDocumentsProvider(val fresh: File, val failOpen: Boolean) : DocumentsProvider() {
        val operations = mutableListOf<String>()
        override fun onCreate() = true
        override fun isChildDocument(parentDocumentId: String, documentId: String) =
            parentDocumentId == "root" && documentId == "fresh"

        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
            operations += "create:$parentDocumentId:$mimeType:$displayName"
            check(fresh.createNewFile())
            return "fresh"
        }

        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            operations += "open:$documentId:$mode"
            if (failOpen || documentId != "fresh") throw FileNotFoundException("Could not write document")
            return ParcelFileDescriptor.open(fresh, ParcelFileDescriptor.MODE_WRITE_ONLY)
        }

        override fun queryRoots(projection: Array<out String>?): Cursor = error("Unexpected queryRoots")
        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = error("Unexpected queryDocument")
        override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
            error("Unexpected queryChildDocuments")
    }

    private companion object {
        const val AUTHORITY = "dev.syed.hermeslocal.test.documents"
    }
}
