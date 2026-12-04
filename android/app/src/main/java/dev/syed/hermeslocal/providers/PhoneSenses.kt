package dev.syed.hermeslocal.providers

import dev.syed.hermeslocal.AppController
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException

/** Status intentionally contains no credential or secret-bearing raw output. */
data class PhoneSensesStatus(
    val configured: Boolean = false,
    val helperUrl: String = DEFAULT_HELPER_URL,
    val connection: Connection = Connection.Unknown,
    val detail: String? = null,
) {
    enum class Connection { Unknown, Checking, Verified, Unreachable, NotPaired, Unauthorized, Error }

    companion object {
        const val DEFAULT_HELPER_URL = "http://127.0.0.1:8765"
        private const val INVALID_HELPER_ORIGIN = "The engine returned an invalid helper origin."
        // Keep this origin grammar in sync with hermes_local_phone_senses.py.
        private val origin = Regex("""([A-Za-z]+)://(\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9.-]+)(?::([0-9]+))?/?""")
        private val dnsLabel = Regex("""[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?""")
        private val loopback = setOf("127.0.0.1", "localhost", "[::1]")

        private fun isIpv4(host: String): Boolean {
            val octets = host.split('.')
            return octets.size == 4 && octets.all { part ->
                part.length in 1..3 && part.all { it in '0'..'9' } &&
                    (part.length == 1 || part[0] != '0') && part.toInt() <= 255
            }
        }

        private fun safeHelperUrl(raw: String): String? {
            val match = origin.matchEntire(raw.trim(' ', '\t', '\r', '\n')) ?: return null
            val (rawScheme, rawHost) = match.destructured
            val scheme = rawScheme.lowercase()
            val host = rawHost.lowercase()
            if (scheme != "http" && scheme != "https" || scheme == "http" && host !in loopback) return null
            if (host.startsWith('[')) {
                val literal = host.substring(1, host.lastIndex)
                if ('.' in literal && !isIpv4(literal.substringAfterLast(':'))) return null
                // URI validates the IPv6 syntax without DNS; the grammar already excludes scopes.
                try {
                    if (URI("$scheme://$host").host == null) return null
                } catch (_: URISyntaxException) {
                    return null
                }
            } else {
                val name = host.removeSuffix(".")
                val labels = name.split('.')
                if (name.length > 253 || !labels.all(dnsLabel::matches)) return null
                if (labels.size > 1 && labels.last()[0] !in 'a'..'z' && !isIpv4(host)) return null
            }
            val rawPort = match.groups[3]?.value ?: return "$scheme://$host"
            val port = rawPort.trimStart('0')
            if (port.isEmpty() || port.length > 5 || port.toInt() > 65535) return null
            return "$scheme://$host:$port"
        }

        fun parse(output: String): PhoneSensesStatus {
            val json = output.lineSequence().lastOrNull { it.trim().startsWith("{") }
                ?: return PhoneSensesStatus(connection = Connection.Error, detail = "The engine returned no status.")
            val obj = try {
                JSONObject(json)
            } catch (_: Exception) {
                return PhoneSensesStatus(connection = Connection.Error, detail = "Could not read the helper status.")
            }
            val connection = when (obj.optString("connection")) {
                "verified" -> Connection.Verified
                "unreachable" -> Connection.Unreachable
                "not_paired" -> Connection.NotPaired
                "unauthorized" -> Connection.Unauthorized
                "checking" -> Connection.Checking
                "error" -> Connection.Error
                else -> Connection.Error
            }
            val configured = obj.optBoolean("configured")
            val helperUrl = (obj.opt("helper_url") as? String)?.let(::safeHelperUrl)
            if (helperUrl == null && (connection == Connection.Verified || obj.has("helper_url"))) {
                return PhoneSensesStatus(configured = configured, connection = Connection.Error, detail = INVALID_HELPER_ORIGIN)
            }
            val detail = if (!obj.has("detail") || obj.isNull("detail")) null
                else obj.optString("detail").take(240).ifBlank { null }
            return PhoneSensesStatus(
                configured = configured, helperUrl = helperUrl ?: DEFAULT_HELPER_URL,
                connection = connection, detail = detail,
            )
        }
    }
}

object PhoneSenses {
    private val command = listOf("/bin/bash", "/opt/hermes-local/bin/hermes-local-phone-senses")
    private val _status = MutableStateFlow<PhoneSensesStatus?>(null)
    val status: StateFlow<PhoneSensesStatus?> = _status.asStateFlow()
    private var job: Job? = null

    fun refresh() {
        job?.cancel()
        job = AppController.scope.launch {
            try {
                val result = AppController.runner.run(command + "status", timeoutSec = 45)
                _status.value = PhoneSensesStatus.parse(result.output)
            } catch (_: Exception) {
                _status.value = PhoneSensesStatus(connection = PhoneSensesStatus.Connection.Error, detail = "Phone Senses status check failed.")
            }
        }
    }

    fun configure(helperUrl: String, pairingToken: String): String? {
        val token = pairingToken.trim()
        if (helperUrl.isBlank()) return "Enter the helper URL shown in Termux."
        if (token.isBlank()) return "Enter the existing pairing code."
        job?.cancel()
        _status.value = _status.value?.copy(connection = PhoneSensesStatus.Connection.Checking)
        job = AppController.scope.launch {
            try {
                val result = AppController.runner.run(command + listOf("configure", helperUrl.trim()), stdin = token + "\n", timeoutSec = 45)
                val parsed = PhoneSensesStatus.parse(result.output)
                _status.value = if (result.exitCode == 0 && parsed.connection == PhoneSensesStatus.Connection.Verified) parsed
                    else parsed.copy(configured = _status.value?.configured ?: false, helperUrl = _status.value?.helperUrl ?: PhoneSensesStatus.DEFAULT_HELPER_URL)
            } catch (_: Exception) {
                _status.value = PhoneSensesStatus(connection = PhoneSensesStatus.Connection.Error, detail = "Phone Senses pairing failed.")
            }
        }
        return null
    }

    fun check() {
        job?.cancel()
        _status.value = _status.value?.copy(connection = PhoneSensesStatus.Connection.Checking)
        job = AppController.scope.launch {
            try {
                val result = AppController.runner.run(command + "check", timeoutSec = 45)
                _status.value = PhoneSensesStatus.parse(result.output)
            } catch (_: Exception) {
                _status.value = PhoneSensesStatus(connection = PhoneSensesStatus.Connection.Error, detail = "Phone Senses check failed.")
            }
        }
    }

    fun forget() {
        job?.cancel()
        _status.value = _status.value?.copy(connection = PhoneSensesStatus.Connection.Checking)
        job = AppController.scope.launch {
            try {
                val result = AppController.runner.run(command + "forget", timeoutSec = 30)
                _status.value = PhoneSensesStatus.parse(result.output)
            } catch (_: Exception) {
                _status.value = PhoneSensesStatus(connection = PhoneSensesStatus.Connection.Error, detail = "Could not remove Phone Senses pairing.")
            }
        }
    }
}
