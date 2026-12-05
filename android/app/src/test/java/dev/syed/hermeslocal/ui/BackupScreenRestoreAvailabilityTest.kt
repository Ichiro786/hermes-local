package dev.syed.hermeslocal.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import dev.syed.hermeslocal.AppController
import dev.syed.hermeslocal.engine.EngineStatus
import dev.syed.hermeslocal.engine.Phase
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class BackupScreenRestoreAvailabilityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun stoppedEngineDoesNotExposeAnInPlaceRestore() {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.nativeLibraryDir = app.cacheDir.path
        AppController.init(app)
        compose.setContent {
            HermesTheme(amoled = false, dynamic = false) {
                BackupScreen(EngineStatus(phase = Phase.Stopped), onBack = {})
            }
        }

        compose.onNodeWithText("Restore is unavailable in this build. Your backups can still be saved.").assertExists()
        compose.onNodeWithText("Import full backup (.zip)").assertDoesNotExist()
        compose.onNodeWithText("Import one bot (.tar.gz)").assertDoesNotExist()
        assertFalse(AppController.paths.guestFile("/tmp/hermes-local-import").exists())
    }
}