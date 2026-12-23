package dev.omadesk.termux

/**
 * Pure console model for the Termux-backed Quake console: readiness, backend selection, command
 * routing and output cleanup. No Android type is touched here (the only shared type,
 * [TermuxState], is a plain data class), so every rule below is unit tested on the JVM.
 *
 * The UI owner ([dev.omadesk.wm.Desk]) executes a [ConsoleRoute]: it prints [ConsoleRoute.Hint]
 * lines, runs [ConsoleRoute.Builtin]s, opens Termux for [ConsoleRoute.OpenTermux], and sends
 * [ConsoleRoute.Run] to the named [ShellKind].
 */
object TermuxConsole {
    /**
     * CLI tools that are full-screen TUIs: a bare command opens a real Termux window instead of
     * being captured one-shot (RUN_COMMAND has no TTY and would print escape garbage). This is a
     * fixed list in code, not a catalog: the tools are installed by the user in Termux.
     */
    val INTERACTIVE_COMMANDS = listOf(
        "opencode", "grok", "claude", "codex", "pi", "agy", "gemini", "qwen", "crush", "aider",
    )

    /** True for a bare CLI tool that must run in a terminal window. */
    fun isInteractiveCommand(token: String): Boolean = token.trim().lowercase() in INTERACTIVE_COMMANDS

    /** What the console says for the removed installer commands. */
    const val HARNESS_HINT =
        "· install CLI tools yourself in Termux · set Auto-launch in Settings → Termux or use terminal"

    /** Order matters: an absent Termux is reported before a missing service or permission. */
    fun readiness(s: TermuxState): TermuxReadiness = when {
        !s.installed -> TermuxReadiness.NOT_INSTALLED
        !s.runCommandServiceAvailable -> TermuxReadiness.OLD_TERMUX
        !s.permissionGranted -> TermuxReadiness.PERMISSION_MISSING
        s.allowExternalApps == false -> TermuxReadiness.EXTERNAL_APPS_BLOCKED
        s.allowExternalApps == null -> TermuxReadiness.UNKNOWN_EXTERNAL_APPS
        else -> TermuxReadiness.READY
    }

    /**
     * Which shell runs the next console command: an explicit session [override] wins, then the
     * user's Termux preference, then readiness. [TermuxReadiness.UNKNOWN_EXTERNAL_APPS] is
     * Termux-eligible: the command is attempted and the result teaches the bridge the real state.
     */
    fun effectiveShell(
        termuxShellPref: Boolean,
        readiness: TermuxReadiness,
        override: ShellKind? = null,
    ): ShellKind {
        override?.let { return it }
        if (!termuxShellPref) return ShellKind.HELPER
        return when (readiness) {
            TermuxReadiness.NOT_INSTALLED,
            TermuxReadiness.OLD_TERMUX,
            TermuxReadiness.PERMISSION_MISSING,
            TermuxReadiness.EXTERNAL_APPS_BLOCKED,
            -> ShellKind.HELPER
            TermuxReadiness.UNKNOWN_EXTERNAL_APPS,
            TermuxReadiness.READY,
            -> ShellKind.TERMUX
        }
    }

    /**
     * Route one console line. Builtins are matched case-sensitively on the first word and are
     * bypassed by a leading `!`, which forces the helper for that one command. A bare CLI tool
     * (`opencode`, `grok`, …) opens an interactive Termux window instead of capturing a TUI; the
     * same command with arguments runs one-shot. `adb shell` / `adb pair` are interactive too.
     * When the effective shell is the helper, known Termux-only tools are not executed: a
     * [ConsoleRoute.Hint] explains where they run.
     */
    fun route(
        command: String,
        readiness: TermuxReadiness,
        termuxShellPref: Boolean = true,
        override: ShellKind? = null,
    ): ConsoleRoute {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return ConsoleRoute.Builtin("", "")

        if (trimmed.startsWith("!")) {
            val forced = trimmed.substring(1).trim()
            if (forced.isEmpty()) return ConsoleRoute.Hint(listOf("· ! needs a command"))
            return ConsoleRoute.Run(forced, ShellKind.HELPER)
        }

        val first = firstToken(trimmed)
        val rest = restAfterFirst(trimmed)
        val restTokens = rest.split(' ', '\t').filter { it.isNotEmpty() }

        when {
            first == "clear" && rest.isEmpty() -> return ConsoleRoute.Builtin("clear")
            first == "history" && rest == "clear" -> return ConsoleRoute.Builtin("history", "clear")
            first == "shell" -> return ConsoleRoute.Builtin("shell", rest.take(16))
            first == "termux" && rest.isEmpty() -> return ConsoleRoute.Builtin("termux")
            first == "help" && rest.isEmpty() -> return ConsoleRoute.Builtin("help")
            first == "terminal" && rest.isEmpty() -> return ConsoleRoute.OpenTermux("")
            first == "harnesses" || first == "install-harness" -> return ConsoleRoute.Hint(listOf(HARNESS_HINT))
            first == "open-harness" -> {
                val target = firstToken(rest).lowercase()
                if (target.isEmpty()) return ConsoleRoute.Hint(listOf("· usage: open-harness <command> · e.g. open-harness opencode"))
                return ConsoleRoute.OpenTermux(target.take(64))
            }
        }

        // A bare TUI command gets a real terminal; with arguments it is an ordinary one-shot.
        if (rest.isEmpty() && isInteractiveCommand(first)) return ConsoleRoute.OpenTermux(first.lowercase())

        if (first == "adb") {
            val sub = restTokens.firstOrNull()
            // adb pair prompts for the pairing code on stdin; a one-shot has no TTY and would hang.
            // A bare `adb shell` is interactive too, while `adb shell <command>` is a one-shot.
            if (sub == "pair" || (sub == "shell" && restTokens.size == 1)) {
                return ConsoleRoute.OpenTermux("adb $rest")
            }
        }

        val shell = effectiveShell(termuxShellPref, readiness, override)
        if (shell == ShellKind.HELPER) {
            termuxOnlyHint(first, readiness)?.let { return ConsoleRoute.Hint(it) }
            return ConsoleRoute.Run(trimmed, ShellKind.HELPER)
        }

        val note = if (
            (first == "pkg" || first == "apt") &&
            restTokens.firstOrNull() == "install" &&
            restTokens.none { it == "-y" || it == "--yes" }
        ) {
            "· add -y to avoid Termux prompting"
        } else {
            null
        }
        return ConsoleRoute.Run(trimmed, ShellKind.TERMUX, note)
    }

    /** Conservative "this command carries a credential" check used before saving history. */
    fun isSecretLike(command: String): Boolean =
        SECRET_ASSIGN.containsMatchIn(command) ||
            SECRET_FLAG.containsMatchIn(command) ||
            SECRET_USER_FLAG.containsMatchIn(command)

    private val SECRET_ASSIGN = Regex(
        "(?i)(api[_-]?key|access[_-]?token|auth[_-]?token|token|secret|password|passwd|authorization)\\s*[:=]\\s*\\S+",
    )
    private val SECRET_FLAG = Regex(
        "(?i)--(api-key|apikey|token|secret|password|passwd)\\b\\s*\\S+",
    )

    /** `curl -u user:password` / `--user user:password`. */
    private val SECRET_USER_FLAG = Regex("(?i)(?:^|\\s)(?:-u|--user)\\s+\\S+:\\S+")

    /** Tools that only exist in Termux; the helper shell must not pretend to run them. */
    private val TERMUX_TOOLS = setOf("pkg", "apt", "npm", "npx", "pip", "pip3", "adb")

    private fun termuxOnlyHint(first: String, readiness: TermuxReadiness): List<String>? {
        if (isInteractiveCommand(first)) return listOf("· $first runs in Termux · shell termux or open-harness $first")
        if (first == "pkg" || first == "apt") {
            val notReady = readiness != TermuxReadiness.READY && readiness != TermuxReadiness.UNKNOWN_EXTERNAL_APPS
            val suffix = if (notReady) " (Termux is not ready · termux for setup)" else ""
            return listOf("· $first runs in Termux · shell termux$suffix")
        }
        if (first == "adb") return listOf("· adb runs in Termux · shell termux")
        if (first in TERMUX_TOOLS || first.startsWith("termux-")) {
            return listOf("· $first runs in Termux · shell termux")
        }
        return null
    }

    private fun firstToken(s: String): String {
        val t = s.trim()
        var i = 0
        while (i < t.length && !t[i].isWhitespace()) i++
        return t.substring(0, i)
    }

    private fun restAfterFirst(s: String): String {
        val t = s.trim()
        var i = 0
        while (i < t.length && !t[i].isWhitespace()) i++
        return if (i >= t.length) "" else t.substring(i).trim()
    }
}

/** Why (or whether) Termux can run a command right now; derived from [TermuxState]. */
enum class TermuxReadiness {
    NOT_INSTALLED,
    OLD_TERMUX,
    PERMISSION_MISSING,
    EXTERNAL_APPS_BLOCKED,
    UNKNOWN_EXTERNAL_APPS,
    READY,
}

/** The backend of one console command. */
enum class ShellKind { TERMUX, HELPER }

/** What the console should do with one input line. */
sealed interface ConsoleRoute {
    /** Run an Omadesk builtin: `shell helper`, `history clear`, `termux`, … */
    data class Builtin(val name: String, val arg: String = "") : ConsoleRoute

    /** Open Termux with [command]; an empty command is the plain terminal (Auto-launch runs). */
    data class OpenTermux(val command: String) : ConsoleRoute

    /** Run [command] one-shot in [shell]; [note] is a meta line to print first. */
    data class Run(val command: String, val shell: ShellKind, val note: String? = null) : ConsoleRoute

    /** Do not run: print these meta lines instead (Termux-only tool with a helper backend). */
    data class Hint(val lines: List<String>) : ConsoleRoute
}

/** Output cleanup for the console: ANSI stripping, tab expansion and the line tail cap. */
object ConsoleText {
    /** Lines kept by the console. */
    const val MAX_LINES = 500

    /** Characters kept per line. */
    const val MAX_LINE = 2000

    /** The kept lines and how many were dropped from the front. */
    data class Tail(val lines: List<String>, val dropped: Int = 0) {
        val truncated: Boolean get() = dropped > 0
    }

    /**
     * Remove ANSI escape sequences: CSI (`ESC [ … final`), OSC/DCS/SOS/PM/APC (`ESC ]`/`P`/`X`/`^`/`_`
     * up to BEL or ST), charset designators and the two-character escapes. Other control characters
     * are left for [normalize].
     */
    fun stripAnsi(s: String): String {
        if ('\u001B' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch != '\u001B') {
                sb.append(ch)
                i++
                continue
            }
            i++
            if (i >= s.length) break
            when (s[i]) {
                '[' -> {
                    i++
                    while (i < s.length && s[i] !in '@'..'~') i++
                    if (i < s.length) i++ // final byte
                }
                ']', 'P', 'X', '^', '_' -> {
                    i++
                    while (i < s.length) {
                        if (s[i] == '\u0007') {
                            i++
                            break
                        }
                        if (s[i] == '\u001B' && i + 1 < s.length && s[i + 1] == '\\') {
                            i += 2
                            break
                        }
                        i++
                    }
                }
                '(', ')', '*', '+', '-', '.', '/', '#', '%' -> i = minOf(s.length, i + 2) // charset
                else -> i++ // two-character escape (ESC =, ESC >, …)
            }
        }
        return sb.toString()
    }

    /** Expand tabs to the next multiple of [width] columns; a newline resets the column. */
    fun expandTabs(s: String, width: Int = 4): String {
        if ('\t' !in s) return s
        val w = width.coerceAtLeast(1)
        val sb = StringBuilder(s.length + 16)
        var column = 0
        for (ch in s) {
            when (ch) {
                '\t' -> {
                    val n = w - (column % w)
                    repeat(n) { sb.append(' ') }
                    column += n
                }
                '\n' -> {
                    sb.append(ch)
                    column = 0
                }
                else -> {
                    sb.append(ch)
                    column++
                }
            }
        }
        return sb.toString()
    }

    /** Keep the last [max] lines of [lines]. */
    fun tailLines(lines: List<String>, max: Int): Tail {
        require(max >= 0) { "max must not be negative" }
        if (lines.size <= max) return Tail(lines)
        return Tail(lines.takeLast(max), lines.size - max)
    }

    /**
     * Split [text] into lines (CRLF/CR normalised, one trailing newline ignored) and keep the last
     * [max]. Interior blank lines are preserved.
     */
    fun tailLines(text: String, max: Int): Tail {
        if (text.isEmpty()) return Tail(emptyList())
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            .let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
        return tailLines(lines, max)
    }

    /**
     * Console-ready output: ANSI stripped, `\r` progress rewrites collapsed, remaining control
     * characters dropped, tabs expanded, the last [maxLines] lines kept and each line capped at
     * [maxLine]. Blank lines become a single space so a BasicText line keeps its height.
     */
    fun normalize(text: String, maxLines: Int = MAX_LINES, maxLine: Int = MAX_LINE): Tail {
        val clean = expandTabs(printable(collapseRewrites(stripAnsi(text))))
        val tail = tailLines(clean, maxLines)
        return Tail(tail.lines.map { it.take(maxLine).ifEmpty { " " } }, tail.dropped)
    }

    /** Drop the C0/C1 controls a terminal would not print; newlines and tabs survive. */
    private fun printable(s: String): String = s.filter { ch ->
        ch == '\n' || ch == '\t' || (ch >= ' ' && ch.code !in 0x7F..0x9F)
    }

    /**
     * Collapse terminal rewrites before the tail cap: text after a carriage return replaces the
     * current line (the last progress segment wins, a CRLF is a plain newline, a trailing CR only
     * moved the cursor so the line is kept) and a backspace deletes the previous character of the
     * line. This is the same policy as [TermuxProtocol.stripAnsi], so the console and the bridge
     * never disagree about captured output.
     */
    private fun collapseRewrites(s: String): String {
        if ('\r' !in s && '\b' !in s) return s
        val sb = StringBuilder(s.length)
        var lineStart = 0
        var pendingCarriageReturn = false
        for (ch in s) {
            when {
                ch == '\r' -> pendingCarriageReturn = true
                ch == '\n' -> {
                    pendingCarriageReturn = false
                    sb.append('\n')
                    lineStart = sb.length
                }
                ch == '\t' -> {
                    if (pendingCarriageReturn) {
                        sb.setLength(lineStart)
                        pendingCarriageReturn = false
                    }
                    sb.append('\t')
                }
                ch == '\b' -> if (sb.length > lineStart) sb.setLength(sb.length - 1)
                ch < ' ' || ch == '\u007F' -> Unit // dropped by printable() after this
                else -> {
                    if (pendingCarriageReturn) {
                        sb.setLength(lineStart)
                        pendingCarriageReturn = false
                    }
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }
}
