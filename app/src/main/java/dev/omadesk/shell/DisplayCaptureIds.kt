package dev.omadesk.shell

/**
 * Pure-JVM resolution of the SurfaceFlinger display ids used by `screencap -d <id>`.
 *
 * Physical displays expose their numeric id directly in `DisplayInfo.uniqueId` (`local:<id>`).
 * Virtual displays do not: Android 16+ lists them in `dumpsys SurfaceFlinger --display-id` as
 * `Display <id> (Virtual display)`, while Android 15 only includes them in
 * `dumpsys SurfaceFlinger --displays` as `Virtual Display <id>` blocks with a `name="..."` line.
 */
object DisplayCaptureIds {
    private val NUMERIC = Regex("[0-9]+")
    private val DISPLAY_ID_VIRTUAL = Regex("""Display\s+(\d+)\s+\(Virtual display\)""")
    private val VIRTUAL_HEADER = Regex("""^\s*Virtual Display\s+(\d+)\s*$""")

    /** User-facing failure when screen recording is requested on an Android 15 virtual display. */
    const val RECORD_VIRTUAL_UNSUPPORTED_A15 = "Recording is not supported on this display on Android 15"

    /** One virtual display block from `dumpsys SurfaceFlinger --displays` (Android 15). */
    data class VirtualDisplay(val id: String, val name: String?)

    /** The numeric SurfaceFlinger id embedded in a physical display's `local:<id>` uniqueId, or null. */
    fun localPhysicalId(uniqueId: String?): String? {
        if (uniqueId == null || !uniqueId.startsWith("local:")) return null
        return uniqueId.removePrefix("local:").takeIf { NUMERIC.matches(it) }
    }

    /** True for virtual displays (anything whose uniqueId is not a `local:` physical display id). */
    fun isVirtual(uniqueId: String?): Boolean = uniqueId != null && !uniqueId.startsWith("local:")

    /**
     * Android 15's `screenrecord --display-id` only accepts physical display ids (it fails with
     * "Invalid physical display ID" for a virtual display). Android 16+ is left untouched.
     */
    fun recordingUnsupportedOnVirtual(uniqueId: String?, sdkInt: Int): Boolean =
        isVirtual(uniqueId) && sdkInt < 36

    /**
     * Virtual display ids from `Display <id> (Virtual display)` lines in
     * `dumpsys SurfaceFlinger --display-id` (Android 16+). Returns them in dump order.
     */
    fun parseDisplayIdVirtuals(dump: String): List<String> =
        DISPLAY_ID_VIRTUAL.findAll(dump).map { it.groupValues[1] }.toList()

    /**
     * Parses `Virtual Display <numeric id>` blocks from `dumpsys SurfaceFlinger --displays`
     * (Android 15), capturing the quoted `name="..."` value that follows each header:
     *
     * ```
     * Virtual Display 11529215046664542483
     *     name="scrcpy"
     *     powerMode=On
     * ```
     */
    fun parseVirtualDisplays(displaysDump: String): List<VirtualDisplay> {
        val out = ArrayList<VirtualDisplay>()
        var id: String? = null
        var name: String? = null
        fun flush() {
            val current = id ?: return
            out += VirtualDisplay(current, name)
            id = null
            name = null
        }
        for (line in displaysDump.lineSequence()) {
            val header = VIRTUAL_HEADER.matchEntire(line)
            if (header != null) {
                flush()
                id = header.groupValues[1]
                continue
            }
            if (id == null) continue
            // A new top-level section ends the current block; indented fields belong to it.
            if (line.isNotEmpty() && !line[0].isWhitespace()) {
                flush()
                continue
            }
            if (name == null) {
                val trimmed = line.trimStart()
                if (trimmed.startsWith("name=")) name = parseAttributeValue(trimmed.substring("name=".length))
            }
        }
        flush()
        return out
    }

    /**
     * Picks a virtual display id from [displays]: an exact [targetName] match when it uniquely
     * identifies one block, otherwise the last virtual display block (matching the historical
     * "newest virtual display" fallback). Null when there are no blocks.
     */
    fun matchVirtualByName(displays: List<VirtualDisplay>, targetName: String?): String? {
        if (displays.isEmpty()) return null
        if (!targetName.isNullOrEmpty()) {
            val matches = displays.filter { it.name == targetName }
            if (matches.size == 1) return matches.single().id
        }
        return displays.last().id
    }

    /**
     * Resolves the numeric SurfaceFlinger display id string for [uniqueId]/[displayName].
     * [displayIdDump] and [displaysDump] are evaluated lazily so physical displays never run dumpsys,
     * and `--displays` is only queried when `--display-id` has no virtual display line.
     */
    fun resolve(
        uniqueId: String?,
        displayName: String?,
        displayIdDump: () -> String,
        displaysDump: () -> String,
    ): String {
        if (uniqueId == null) throw IllegalStateException("no display")
        if (uniqueId.startsWith("local:")) {
            return localPhysicalId(uniqueId) ?: throw IllegalStateException("bad display id")
        }
        val displayIdVirtuals = parseDisplayIdVirtuals(displayIdDump())
        if (displayIdVirtuals.isNotEmpty()) {
            if (displayIdVirtuals.size == 1) return displayIdVirtuals.single()
            // Multiple virtual displays (e.g. scrcpy + bridge): match by name via --displays when
            // that id is also one of the --display-id entries, otherwise keep the newest one.
            if (!displayName.isNullOrEmpty()) {
                val named = try {
                    parseVirtualDisplays(displaysDump()).filter { it.name == displayName }
                } catch (_: Throwable) {
                    emptyList()
                }
                named.singleOrNull()?.id?.takeIf { it in displayIdVirtuals }?.let { return it }
            }
            return displayIdVirtuals.last()
        }
        return matchVirtualByName(parseVirtualDisplays(displaysDump()), displayName)
            ?: throw IllegalStateException("no surfaceflinger id for display")
    }

    /** Parses `"value"` (with `\"` / `\\` escapes) or a bare token from a `key=value` field. */
    private fun parseAttributeValue(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        if (!s.startsWith("\"")) return s.substringBefore(' ').takeIf { it.isNotEmpty() }
        val sb = StringBuilder()
        var i = 1
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length -> {
                    sb.append(s[i + 1])
                    i += 2
                }
                c == '"' -> return sb.toString()
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        // Unterminated quote: take the rest of the line rather than failing the whole display.
        return sb.toString()
    }
}
