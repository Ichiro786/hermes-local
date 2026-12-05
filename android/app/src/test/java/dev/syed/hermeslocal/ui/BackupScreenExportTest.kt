package dev.syed.hermeslocal.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.syed.hermeslocal.AppController
import dev.syed.hermeslocal.engine.EngineStatus
import dev.syed.hermeslocal.engine.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivity.IntentForResult
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class BackupScreenExportTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.nativeLibraryDir = app.cacheDir.path
        AppController.init(app)
    }

    @Test fun fullBackupPicksADirectoryBeforeStagingAnything() {
        val staging = listOf("/tmp/hermes-local-full-save", "/tmp/hermes-local-archive-save")
            .map(AppController.paths::guestFile)
        compose.setContent {
            HermesTheme(amoled = false, dynamic = false) {
                BackupScreen(EngineStatus(phase = Phase.Running), onBack = {})
            }
        }
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Back up everything").assertIsEnabled() }.isSuccess
        }
        compose.onNodeWithText("Back up everything").performClick()
        compose.onNodeWithText("Choose location").performClick()
        val shadow = shadowOf(compose.activity)
        val launch = shadow.nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, launch.intent.action)
        assertFalse("Waiting for folder selection must not generate an archive", staging.any(File::exists))
        compose.runOnIdle { shadow.receiveResult(launch.intent, Activity.RESULT_CANCELED, null) }
        assertFalse("Canceling the picker must not generate an archive", staging.any(File::exists))
    }

    @Test fun enteringBackupScreenDoesNotRemoveAnOldProfileShare() {
        val dir = File(RuntimeEnvironment.getApplication().cacheDir, "share").apply { mkdirs() }
        val legacy = File(dir, "old-profile.tar.gz").apply { writeText("old share") }
        compose.setContent {
            HermesTheme(amoled = false, dynamic = false) {
                BackupScreen(EngineStatus(phase = Phase.NotInstalled), onBack = {})
            }
        }
        // Wait for the screen's background initialization, rather than checking before it runs.
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithText("Profiles unavailable.", substring = true).fetchSemanticsNode() }.isSuccess
        }
        assertEquals("old share", legacy.readText())
    }

    @Test fun profileExportRemainsBusyAfterRecreationAndShowsItsFailure() {
        val (started, finish) = installProfileCli()
        mountProfileScreen()
        val launch = openProfilePicker()
        val tree = DocumentsContract.buildTreeDocumentUri("test.backup", "root")
        try {
            compose.runOnIdle {
                shadowOf(compose.activity).receiveResult(launch.intent, Activity.RESULT_OK, Intent().setData(tree))
            }
            compose.waitUntil(5_000) { started.exists() }
            compose.activityRule.scenario.recreate()
            mountProfileScreen()
            compose.onNodeWithText("Export").assertIsNotEnabled()
            compose.onNodeWithText("Saving test-bot…").assertExists()
            assertTrue(finish.createNewFile())
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasText("synthetic export failure", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("OK").performClick()
            compose.onNodeWithText("Export").assertIsEnabled()
            assertTrue(AppController.paths.guestFile(BACKUP_STAGING_DIR).list().orEmpty().isEmpty())
        } finally {
            finish.createNewFile()
            compose.waitUntil(5_000) { AppController.paths.guestFile(BACKUP_STAGING_DIR).list().orEmpty().isEmpty() }
        }
    }

    @Test fun cancelingRestoredProfilePickerDoesNotStartExportAndAllowsRetry() {
        val (started, _) = installProfileCli()
        val staging = AppController.paths.guestFile(BACKUP_STAGING_DIR)
        mountProfileScreen()
        val launch = openProfilePicker()
        compose.activityRule.scenario.recreate()
        mountProfileScreen()
        compose.onNodeWithText("Export").assertIsNotEnabled()
        compose.runOnIdle {
            assertTrue(compose.activity.activityResultRegistry.dispatchResult(launch.requestCode, Activity.RESULT_CANCELED, null))
        }
        compose.onNodeWithText("Export").assertIsEnabled()
        assertFalse("Canceling a restored picker must not start generation", started.exists())
        assertFalse("Canceling a restored picker must not create staging", staging.exists())
        val retry = openProfilePicker()
        compose.runOnIdle { shadowOf(compose.activity).receiveResult(retry.intent, Activity.RESULT_CANCELED, null) }
    }

    private fun mountProfileScreen() {
        compose.activityRule.scenario.onActivity {
            it.setContent {
                HermesTheme(amoled = false, dynamic = false) {
                    BackupScreen(EngineStatus(phase = Phase.Stopped), onBack = {})
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText("Export")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openProfilePicker(): IntentForResult {
        compose.onNodeWithText("Export").performClick()
        return shadowOf(compose.activity).nextStartedActivityForResult.also {
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, it.intent.action)
        }
    }

    /** Substitute the guest CLI with a bounded host fixture; never runs a real engine. */
    private fun installProfileCli(): Pair<File, File> {
        val paths = AppController.paths
        val started = File(paths.nativeLibDir, "export-started")
        val finish = File(paths.nativeLibDir, "finish-export")
        paths.startScript.apply { parentFile!!.mkdirs(); writeText("") }
        paths.loader.writeText("")
        File(paths.nativeLibDir, "libtalloc.so").writeText("")
        paths.proot.writeText("""
            #!/bin/sh
            case " ${'$'}* " in
              *" hermes profile list "*)
                printf '%s\n' 'Profile Model Gateway Alias Distribution' '---'
                printf 'test-bot %-28s stopped test-bot local\n' model ;;
              *" hermes profile export test-bot "*)
                : > '${started.path}'
                i=0
                while [ ! -f '${finish.path}' ] && [ "${'$'}i" -lt 600 ]; do
                    /bin/sleep 0.05
                    i=${'$'}((i + 1))
                done
                printf '%s\n' 'synthetic export failure'
                exit 19 ;;
              *) exit 20 ;;
            esac
        """.trimIndent())
        assertTrue(paths.proot.setExecutable(true))
        return started to finish
    }
}
