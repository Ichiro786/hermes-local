package dev.syed.hermeslocal.ui

import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class StagedBackupTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun successfulSaveRemovesStagingButKeepsTheSelectedFile() {
        val staging = temp.newFolder("staging")
        val destination = File(temp.root, "selected.zip")
        val payload = byteArrayOf(1, 2, 3)

        runBlocking {
            saveStagedBackup(staging, "backup.zip", { it.writeBytes(payload) }, { destination.outputStream() })
        }

        assertArrayEquals(payload, destination.readBytes())
        assertEquals(emptyList<String>(), staging.list()!!.toList())
    }

    @Test fun cancellationAfterGenerationDoesNotOpenTheSelectedFile() {
        val staging = temp.newFolder("staging")
        val destination = temp.newFile("selected.zip").apply { writeText("preserve me") }

        runBlocking {
            launch {
                val job = coroutineContext.job
                saveStagedBackup(staging, "backup.zip", {
                    it.writeText("new contents")
                    job.cancel()
                }, { destination.outputStream() })
            }.join()
        }

        assertEquals("preserve me", destination.readText())
        assertEquals(emptyList<String>(), staging.list()!!.toList())
    }

    @Test fun cancellationWhileOpeningDestinationDoesNotStartTheCopy() {
        val staging = temp.newFolder("staging")
        val fresh = File(temp.root, "new.zip")

        runBlocking {
            launch {
                val job = coroutineContext.job
                saveStagedBackup(staging, "backup.zip", { it.writeText("private contents") }, {
                    fresh.outputStream().also { job.cancel() }
                })
            }.join()
        }

        assertEquals("", fresh.readText())
        assertEquals(emptyList<String>(), staging.list()!!.toList())
    }

    @Test fun missingArchiveDoesNotCreateADestination() {
        val staging = temp.newFolder("staging")
        assertThrows(IOException::class.java) {
            runBlocking {
                saveStagedBackup(staging, "backup.zip", {}, { error("Destination created without a readable source") })
            }
        }
        assertEquals(emptyList<String>(), staging.list()!!.toList())
    }

    @Test fun primaryFailureDoesNotHideTheStagingCleanupWarning() {
        val staging = temp.newFolder("staging")
        val moved = File(temp.root, "moved-staging")
        val thrown = assertThrows(IOException::class.java) {
            runBlocking {
                saveStagedBackup(staging, "backup.zip", { archive ->
                    archive.writeText("private contents")
                    Files.move(archive.toPath().parent, moved.toPath())
                    throw IOException("CLI failed")
                }, { error("Destination should not be opened") })
            }
        }
        assertEquals("CLI failed\n\nCould not remove the temporary backup from app storage.", backupOperationMessage(thrown))
    }

    @Test fun failedGenerationRemovesPartialStagingWithoutFollowingSymlinks() {
        val staging = temp.newFolder("staging")
        val original = temp.newFolder("user-data")
        File(original, "keep.txt").writeText("keep")
        val failure = IOException("CLI failed")

        val thrown = assertThrows(IOException::class.java) {
            runBlocking {
                saveStagedBackup(staging, "backup.zip", { archive ->
                    val nestedStage = File(archive.parentFile, "cli-stage").apply { mkdir() }
                    File(nestedStage, "archive.partial").writeText("incomplete archive")
                    Files.createSymbolicLink(File(nestedStage, "link").toPath(), original.toPath())
                    throw failure
                }, { error("No destination should be opened after a CLI failure") })
            }
        }

        assertSame(failure, thrown)
        assertEquals("keep", File(original, "keep.txt").readText())
        assertEquals(emptyList<String>(), staging.list()!!.toList())
    }
}
