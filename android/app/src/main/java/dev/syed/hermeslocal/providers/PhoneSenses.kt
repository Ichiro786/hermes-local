package dev.syed.hermeslocal.providers

import dev.syed.hermeslocal.AppController
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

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

        private fun safeHelperUrl(raw: String): String {
            val uri = java.net.URI(raw.trim())
            require(uri.scheme == "http" || uri.scheme == "https")
            require(uri.rawUserInfo == null && uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null)
            require(uri.scheme == "https" || uri.host in setOf("127.0.0.1", "localhost", "::1"))
            return uri.toASCIIString().trimEnd('/')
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
            val helperUrl = try {
                safeHelperUrl(obj.optString("helper_url", DEFAULT_HELPER_URL))
            } catch (_: Exception) {
                DEFAULT_HELPER_URL
            }
            val detail = if (!obj.has("detail") || obj.isNull("detail")) null
                else obj.optString("detail").take(240).ifBlank { null }
            return PhoneSensesStatus(
                configured = obj.optBoolean("configured"), helperUrl = helperUrl,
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
