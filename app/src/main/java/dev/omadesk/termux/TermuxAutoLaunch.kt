package dev.omadesk.termux

/**
 * Pure helpers for the "Auto-launch in Termux" option: validate the user's command and manage the
 * marked block Omadesk keeps in Termux's `~/.bashrc`.
 *
 * The block only runs in interactive shells (`[[ $- == *i* ]]`), so scp/rsync style non-interactive
 * sessions never start a TUI. Everything outside the markers is preserved verbatim (line endings
 * are normalized to LF); with an empty command the markers and their content are removed.
 *
 * The same block format is written by `assets/termux/omadesk-auto-launch.sh`, which runs inside
 * Termux as its own user. [applyToBashrc] is the JVM-tested reference for what that script does.
 */
object TermuxAutoLaunch {
    /** First line of the managed block. */
    const val START_MARKER = "# >>> omadesk auto-launch >>>"

    /** Last line of the managed block. */
    const val END_MARKER = "# <<< omadesk auto-launch <<<"

    /** Longest accepted command; the pref and the Termux script enforce the same limit. */
    const val MAX_COMMAND_LENGTH = 256

    /** A suggested command for the Settings chips. */
    data class Preset(val id: String, val label: String, val command: String)

    /** Chips shown in Settings, in order. [Preset.command] is what the field stores. */
    val presets: List<Preset> = listOf(
        Preset("none", "None", ""),
        Preset("fastfetch", "fastfetch", "fastfetch"),
        Preset("opencode", "opencode", "opencode"),
        Preset("grok", "grok", "grok"),
        Preset("claude", "claude", "claude"),
        Preset("codex", "codex", "codex"),
        Preset("pi", "pi", "pi"),
    )

    /**
     * The command to store, or "" when [raw] is not usable.
     *
     * Trims surrounding whitespace and accepts only a single line of at most
     * [MAX_COMMAND_LENGTH] characters. Newlines and other control characters are rejected
     * (they would break out of the managed `if` block), and shell syntax such as `&&`, `|` or
     * quotes is deliberately allowed: it is the user's own interactive shell.
     */
    fun sanitizeCommand(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.length > MAX_COMMAND_LENGTH) return ""
        if (trimmed.any { it.isISOControl() }) return ""
        return trimmed
    }

    /**
     * The managed block for [command], markers included and no trailing newline; "" when the
     * sanitized command is empty.
     */
    fun bashrcBlock(command: String): String {
        val cmd = sanitizeCommand(command)
        if (cmd.isEmpty()) return ""
        return buildString {
            appendLine(START_MARKER)
            appendLine("if [[ \$- == *i* ]]; then")
            appendLine("  $cmd")
            appendLine("fi")
            append(END_MARKER)
        }
    }

    /**
     * Remove every managed block (including a start marker without its end marker, which drops
     * the rest of the file, and an orphan end marker) and normalize CRLF/CR to LF. The remaining
     * lines keep their order and content.
     */
    fun stripManagedBlock(existing: String): String {
        val lines = existing.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val kept = ArrayList<String>(lines.size)
        var inside = false
        for (line in lines) {
            when (line.trim()) {
                START_MARKER -> inside = true
                END_MARKER -> inside = false
                else -> if (!inside) kept.add(line)
            }
        }
        return kept.joinToString("\n")
    }

    /**
     * [existing] with exactly one managed block for [command], or with the block removed when the
     * sanitized command is empty. Idempotent: applying the same command twice returns the same
     * text, and applying a new command replaces the old block instead of stacking a second one.
     */
    fun applyToBashrc(existing: String, command: String): String {
        val cmd = sanitizeCommand(command)
        val rest = stripManagedBlock(existing)
        if (cmd.isEmpty()) return rest
        val prefix = if (rest.isEmpty() || rest.endsWith("\n")) rest else rest + "\n"
        return prefix + bashrcBlock(cmd) + "\n"
    }
}
