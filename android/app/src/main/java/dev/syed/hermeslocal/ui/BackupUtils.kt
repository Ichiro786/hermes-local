package dev.syed.hermeslocal.ui

internal enum class ArchiveKind(val extension: String, val mimeType: String) {
    FULL_ZIP(".zip", "application/zip"),
    PROFILE_TAR_GZ(".tar.gz", "application/gzip"),
}

internal fun archiveKind(fileName: String): ArchiveKind? =
    ArchiveKind.entries.firstOrNull { fileName.endsWith(it.extension, ignoreCase = true) }

private val ansiEscape = Regex(
    """(?:\x1B\[|\x9B)[0-?]*[ -/]*[@-~]|(?:\x1B\]|\x9D)[^\x07\x1B\x9C]*(?:\x07|\x1B\\|\x9C)|""" +
        """\x1B[PX^_][^\x1B\x9C]*(?:\x1B\\|\x9C)|\x1B[ -/]*[0-~]|[\x00-\x08\x0B-\x1F\x7F-\x9F]""",
)

/** Removes terminal control sequences while preserving the printable output and tabs. */
internal fun stripAnsi(line: String): String = ansiEscape.replace(line, "")

internal data class ProfileInfo(val name: String, val isActive: Boolean)

internal val profileId = Regex("[a-z0-9][a-z0-9_-]{0,63}")
private val profileHeader = Regex("""Profile\s+Model\s+Gateway\s+Alias\s+Distribution""")
// v0.23.5 pads the model column to 28 characters, even when a display label overruns its column.
private val profileRow = Regex(
    """\s*([◆*])?\s*(?:($profileId)|.*? \(($profileId)\)) * .{28} (?:running|stopped) +\S+ +.*""",
)

internal fun parseProfileList(output: String): List<ProfileInfo> = output.lineSequence()
    .map(::stripAnsi)
    .dropWhile { !profileHeader.matches(it.trim()) }
    .drop(2) // header and horizontal rule
    .takeWhile { it.isNotBlank() }
    .mapNotNull { line ->
        profileRow.matchEntire(line)?.let { row ->
            ProfileInfo(
                row.groupValues[2].ifEmpty { row.groupValues[3] },
                row.groupValues[1].isNotEmpty(),
            )
        }
    }
    .toList()
