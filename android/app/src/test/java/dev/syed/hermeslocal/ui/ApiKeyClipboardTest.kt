package dev.syed.hermeslocal.ui

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ApiKeyClipboardTest {
    @Test fun copyMarksClipboardSensitiveWithoutChangingPayload() {
        val app = RuntimeEnvironment.getApplication()
        val dummyKey = "test-only-clipboard-payload"
        copySensitiveText(app, "Hermes API key", dummyKey)

        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals(dummyKey, clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
    }
}
