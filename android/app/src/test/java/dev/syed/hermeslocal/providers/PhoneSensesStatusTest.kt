package dev.syed.hermeslocal.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject

class PhoneSensesStatusTest {
    private fun verifiedStatus(url: Any) = PhoneSensesStatus.parse(
        JSONObject().put("connection", "verified").put("configured", true)
            .put("helper_url", url).put("detail", "Engine fixture detail").toString(),
    )

    @Test fun acceptsLoopbackHttpAndWellFormedHttpsOrigins() {
        mapOf(
            "http://127.0.0.1:9876" to "http://127.0.0.1:9876",
            "http://localhost:8765" to "http://localhost:8765",
            "http://[::1]:8765" to "http://[::1]:8765",
            "  HTTPS://Helper.Example:00443/  " to "https://helper.example:443",
            "https://[2001:DB8::1]:8765" to "https://[2001:db8::1]:8765",
            "https://192.0.2.1" to "https://192.0.2.1",
        ).forEach { (input, expected) ->
            val status = verifiedStatus(input)
            assertEquals(input, PhoneSensesStatus.Connection.Verified, status.connection)
            assertEquals(input, expected, status.helperUrl)
        }
    }

    @Test fun rejectsUrlsWithoutAValidCredentialFreeOrigin() {
        listOf(
            "https:opaque", "https:/", "https:///", "https://:443", "https://bad_host",
            "https://helper%2eexample", "https://helper.example:", "https://helper.example:0",
            "https://helper.example:65536", "https://helper.example:-1", "https://helper.example:port",
            "https://user:secret@helper.example", "https://@helper.example", "https://helper.example/path",
            "https://helper.example//", "https://helper.example?", "https://helper.example#",
            "https://helper.example/?token=secret", "https://helper.example/#secret", "https://helper.example\\x",
            "https://hel\tper.example", "https://[::1", "https://[::1%lo]",
            "https://192.0.002.1", "https://192.0.2.999", "", JSONObject.NULL, 443,
            "http://example.test", "http://localhost.example", "http://127.0.0.2", "http://127.1",
            "http://[::2]", "http://[::ffff:127.0.0.1]", "http://[::1%lo]", "ftp://localhost",
        ).forEach { input ->
            val status = verifiedStatus(input)
            assertEquals(PhoneSensesStatus.Connection.Error, status.connection)
            assertEquals(PhoneSensesStatus.DEFAULT_HELPER_URL, status.helperUrl)
            assertEquals("The engine returned an invalid helper origin.", status.detail)
            assertTrue(status.configured)
        }
    }

    @Test fun verifiedStatusRequiresReportedOrigin() {
        val status = PhoneSensesStatus.parse("""{"connection":"verified","configured":true}""")
        assertEquals(PhoneSensesStatus.Connection.Error, status.connection)
        assertEquals("The engine returned an invalid helper origin.", status.detail)
    }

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
