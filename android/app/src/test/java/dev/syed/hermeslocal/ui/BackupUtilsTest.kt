package dev.syed.hermeslocal.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupUtilsTest {
    @Test fun stripsTerminalControlsAndKeepsPromptText() {
        assertEquals(
            "root@hermes:~# ",
            stripAnsi("\u001b]0;Hermes\u0007\u001b[?2004h\u001b[32mroot@hermes\u001b[0m:\u001b[34m~\u001b[0m# "),
        )
        assertEquals("docs", stripAnsi("\u001b]8;;https://example.com\u001b\\docs\u001b]8;;\u001b\\\u001b[2K"))
        assertEquals("ready", stripAnsi("\u001b(B\u001b>ready"))
        assertEquals("plain [text]", stripAnsi("plain [text]"))
    }

    @Test fun parsesProfileIdsAndIgnoresRecoveryRowsAndWarnings() {
        val output = listOf(
            "Warning: profile cache unavailable",
            "",
            " Profile          Model                        Gateway      Alias        Distribution",
            " ───────────────    ───────────────────────────    ───────────    ───────────    ────────────────────",
            " ◆%-15s %-28s %-12s %-12s %s".format("default", "claude-sonnet-4-6", "running", "—", "—"),
            "  %-15s %-28s %-12s %-12s %s".format("Research Bot (research-bot)", "a model with spaces", "stopped", "research", "lab@1.0"),
            "  %-15s %-28s %s".format("old-bot", "—", "delete incomplete"),
            "",
            "Warning: shared credentials",
        ).joinToString("\n")
        val expected = listOf(ProfileInfo("default", true), ProfileInfo("research-bot", false))
        assertEquals(expected, parseProfileList(output))
        assertEquals(expected, parseProfileList(output.replace('◆', '*')))
        assertEquals(emptyList<ProfileInfo>(), parseProfileList("No profiles found."))
    }

    @Test fun recognizesOnlySupportedArchiveExtensions() {
        assertEquals(ArchiveKind.FULL_ZIP, archiveKind("hermes-backup-20261201-100000.ZIP"))
        assertEquals(ArchiveKind.PROFILE_TAR_GZ, archiveKind("research-bot.tar.gz"))
        assertNull(archiveKind("research-bot.gz"))
        assertNull(archiveKind("backup.zip.exe"))
        assertNull(archiveKind("backup"))
    }
}
