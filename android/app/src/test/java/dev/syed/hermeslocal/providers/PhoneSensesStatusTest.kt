package dev.syed.hermeslocal.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSensesStatusTest {
    @Test fun parsesVerifiedStatusWithoutCredentialFields() {
        val status = PhoneSensesStatus.parse("""{"ok":true,"configured":true,"helper_url":"http://127.0.0.1:8765","connection":"verified","detail":"Signed pairing verified."}""")
        assertTrue(status.configured)
        assertEquals(PhoneSensesStatus.Connection.Verified, status.connection)
        assertFalse(status.toString().contains("token", ignoreCase = true))
    }

    @Test fun parsesExpectedStatesAndFailsClosedOnUnknown() {
        val states = mapOf(
            "unreachable" to PhoneSensesStatus.Connection.Unreachable,
            "unauthorized" to PhoneSensesStatus.Connection.Unauthorized,
            "not_paired" to PhoneSensesStatus.Connection.NotPaired,
            "checking" to PhoneSensesStatus.Connection.Checking,
            "future" to PhoneSensesStatus.Connection.Error,
        )
        states.forEach { (value, expected) ->
            assertEquals(expected, PhoneSensesStatus.parse("""{"connection":"$value"}""").connection)
        }
    }

    @Test fun malformedOutputDoesNotLeakRawText() {
        val status = PhoneSensesStatus.parse("token=super-secret-value")
        assertEquals(PhoneSensesStatus.Connection.Error, status.connection)
        assertEquals("The engine returned no status.", status.detail)
        assertFalse(status.toString().contains("super-secret-value"))
    }

    @Test fun emptyDetailIsNull() {
        assertNull(PhoneSensesStatus.parse("""{"connection":"future","detail":""}""").detail)
    }
}
