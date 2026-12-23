package dev.omadesk.settings

import dev.omadesk.termux.TermuxResult

/**
 * Pure helpers behind [TermuxCard]: status labels, bridge-error copy and the auto-launch result
 * text. Everything Android/Compose lives in [TermuxCard]. Kept free of Android and Compose so it
 * is unit-testable.
 */
object TermuxUiModel {
    /** Shared prefs file that stores the console-shell toggle, auto-launch command and history. */
    const val PREFS_NAME = "omadesk"

    /** Shared prefs key of the console-shell toggle (the listener needs the raw key). */
    const val PREF_TERMUX_SHELL = "termuxShell"

    /** Shared prefs key of the Quake console command history. */
    const val PREF_SHELL_HISTORY = "shellHistory"

    /** Shared prefs key of the Termux auto-launch command. */
    const val PREF_TERMUX_AUTO_LAUNCH = "termuxAutoLaunch"

    /** Asset that writes the managed block in Termux's `~/.bashrc`. */
    const val AUTO_LAUNCH_SCRIPT = "termux/omadesk-auto-launch.sh"

    /** The exact line Termux needs in `~/.termux/termux.properties`. */
    const val ALLOW_EXTERNAL_APPS_LINE =
        "echo \"allow-external-apps=true\" >> ~/.termux/termux.properties && termux-reload-settings"

    const val FDROID_TERMUX = "https://f-droid.org/packages/com.termux/"

    /**
     * The manual Termux checklist, with the exact commands for this build. Kept here (not in
     * [dev.omadesk.termux.TermuxBridge]) so the card owns its copy.
     */
    fun setupInstructions(packageName: String): String = buildString {
        appendLine("Termux setup:")
        appendLine("1. Install Termux (F-Droid/GitHub build) and open it once.")
        appendLine("2. Grant Omadesk the RUN_COMMAND permission (dangerous, under \"Additional permissions\"):")
        appendLine("   pm grant $packageName com.termux.permission.RUN_COMMAND")
        appendLine("   or Settings > Apps > Omadesk > Permissions.")
        appendLine("3. In Termux allow external commands, then reload:")
        appendLine("   $ALLOW_EXTERNAL_APPS_LINE")
        append("4. Optional: termux-setup-storage for commands that read shared storage.")
    }

    fun externalCommandsLabel(allowed: Boolean?): String = when (allowed) {
        true -> "Allowed"
        false -> "Blocked"
        null -> "Not checked yet"
    }

    /** Map a bridge error to actionable copy and the fix the card should offer. */
    fun errorCopy(error: TermuxResult.Error): TermuxErrorCopy = when {
        error.needInstall -> TermuxErrorCopy(
            "Termux is required. Install Termux from F-Droid, open it once, then retry.",
            TermuxFix.GET_TERMUX,
        )
        error.needPermission -> TermuxErrorCopy(
            "Termux permission missing. Allow “Run commands in Termux” for Omadesk.",
            TermuxFix.GRANT_PERMISSION,
        )
        error.needAllowExternalApps -> TermuxErrorCopy(
            "Termux blocks external commands. Run the allow-external-apps line in Termux, restart Termux, then retry.",
            TermuxFix.ALLOW_EXTERNAL_APPS,
        )
        error.message.contains("timed out", ignoreCase = true) -> TermuxErrorCopy(
            "Timed out. Termux may still be writing .bashrc; check Termux.",
            TermuxFix.OPEN_TERMUX,
        )
        error.message.contains("foreground", ignoreCase = true) ||
            error.message.contains("background", ignoreCase = true) -> TermuxErrorCopy(
            "Open Termux once, then retry.",
            TermuxFix.OPEN_TERMUX,
        )
        else -> TermuxErrorCopy(error.message.ifBlank { "Termux returned an error." })
    }

    /** Why Apply cannot run yet, or null when Termux is ready enough to try. */
    fun applyBlocker(installed: Boolean, permissionGranted: Boolean, allowExternalApps: Boolean?): String? = when {
        !installed -> "Install Termux first, then apply the auto-launch."
        !permissionGranted -> "Grant the Termux command permission first, then apply."
        allowExternalApps == false ->
            "Termux blocks external commands. Allow them in Termux, restart it, then apply."
        else -> null
    }

    /** Last non-blank line of command output, trimmed and capped for a status row. */
    fun lastLine(text: String, max: Int = 160): String =
        text.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }?.take(max) ?: ""

    /**
     * Status copy for an Apply run: the applied command, a failure line with the script's own
     * message, or the mapped bridge error.
     */
    fun autoLaunchCopy(command: String, result: TermuxResult): TermuxApplyCopy = when (result) {
        is TermuxResult.Ok -> when {
            result.exitCode == 0 -> TermuxApplyCopy(
                if (command.isEmpty()) "Auto-launch removed from ~/.bashrc." else "Applied: $command",
                ok = true,
            )
            else -> {
                val detail = lastLine(result.output)
                TermuxApplyCopy(
                    "Could not update ~/.bashrc" +
                        (result.exitCode?.let { " (exit $it)" } ?: "") +
                        (if (detail.isEmpty()) "." else ": $detail"),
                    ok = false,
                )
            }
        }
        is TermuxResult.Error -> TermuxApplyCopy(errorCopy(result).text, ok = false)
    }
}

/** A short status line for the auto-launch section; [ok] picks the colour. */
data class TermuxApplyCopy(val text: String, val ok: Boolean)

enum class TermuxFix { GET_TERMUX, GRANT_PERMISSION, ALLOW_EXTERNAL_APPS, OPEN_TERMUX, NONE }

data class TermuxErrorCopy(val text: String, val fix: TermuxFix = TermuxFix.NONE)
