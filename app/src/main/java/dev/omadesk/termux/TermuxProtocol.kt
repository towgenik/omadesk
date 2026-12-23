package dev.omadesk.termux

/**
 * Constants and pure helpers for Termux's `RUN_COMMAND` intent API (Termux >= 0.95, result extras
 * >= 0.109). No Android types are used here so command specs, quoting, result parsing and terminal
 * text cleanup can be unit tested on the JVM.
 *
 * Reference: https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent and
 * `com.termux.shared.termux.TermuxConstants` in the termux-app source.
 */
object TermuxProtocol {
    /** Main Termux package (F-Droid, GitHub and Play Store builds). */
    const val PACKAGE_TERMUX = "com.termux"

    /** Debug build package, handled as a fallback when some Termux fork uses an id suffix. */
    const val PACKAGE_TERMUX_DEBUG = "com.termux.debug"

    /** Packages checked for an installed Termux, in priority order. */
    val TERMUX_PACKAGES = listOf(PACKAGE_TERMUX, PACKAGE_TERMUX_DEBUG)

    /** Permission Termux defines (protection level `dangerous`) and the client must be granted. */
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"

    const val RUN_COMMAND_SERVICE_CLASS = "com.termux.app.RunCommandService"
    const val TERMUX_ACTIVITY_CLASS = "com.termux.app.TermuxActivity"

    /** Action handled by `RunCommandService`. */
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"

    const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_STDIN = "com.termux.RUN_COMMAND_STDIN"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"

    /** Optional session title. Only newer Termux (master) reads it; 0.118.3 ignores it. */
    const val EXTRA_SHELL_NAME = "com.termux.RUN_COMMAND_SHELL_NAME"
    const val EXTRA_COMMAND_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
    const val EXTRA_COMMAND_DESCRIPTION = "com.termux.RUN_COMMAND_COMMAND_DESCRIPTION"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"

    /** Bundle key of the result sent back through the caller's PendingIntent. */
    const val EXTRA_PLUGIN_RESULT_BUNDLE = "result"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT = "stdout"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT_ORIGINAL_LENGTH = "stdout_original_length"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_STDERR = "stderr"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_STDERR_ORIGINAL_LENGTH = "stderr_original_length"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_EXIT_CODE = "exitCode"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_ERR = "err"
    const val EXTRA_PLUGIN_RESULT_BUNDLE_ERRMSG = "errmsg"

    /**
     * `EXTRA_SESSION_ACTION`: create a new session, make it current and let Termux open its
     * activity. Termux reads the extra as a String and parses it as an int.
     */
    const val SESSION_ACTION_SWITCH_TO_NEW_AND_OPEN = "0"

    /** `EXTRA_SESSION_ACTION`: keep the current session and open Termux's activity. */
    const val SESSION_ACTION_KEEP_CURRENT_AND_OPEN = "1"

    /**
     * `EXTRA_SESSION_ACTION`: create a new session and make it current without opening Termux.
     * The caller opens `TermuxActivity` itself, so the window lands where it wants (the desk
     * display) instead of wherever Termux's service starts it.
     */
    const val SESSION_ACTION_SWITCH_TO_NEW_AND_DONT_OPEN = "2"

    /** `EXTRA_SESSION_ACTION`: keep the current session and do not open Termux. */
    const val SESSION_ACTION_KEEP_CURRENT_AND_DONT_OPEN = "3"

    /** Termux `$HOME`; documentation default only, execution lets Termux decide. */
    const val TERMUX_HOME_PATH = "/data/data/com.termux/files/home"

    /** `$PREFIX/bin/bash` is expanded by Termux itself, so it also fits a differently named install. */
    const val TERMUX_BASH_PATH = "\$PREFIX/bin/bash"

    /** Android's `Activity.RESULT_OK`, the `err` value Termux sends when nothing failed. */
    private const val RESULT_OK = -1

    /**
     * Everything needed to build one RUN_COMMAND intent, kept Android-free so it can be tested.
     * Termux expands `$PREFIX` in [executable] and [workdir] itself.
     */
    data class RunCommandSpec(
        val executable: String,
        val arguments: List<String> = emptyList(),
        val stdin: String? = null,
        val workdir: String? = null,
        val background: Boolean = true,
        val sessionAction: String? = null,
        val shellName: String? = null,
        val label: String? = null,
        val description: String? = null,
    )

    /** Background `bash -c <command>` whose result comes back through the pending intent. */
    fun backgroundCommand(command: String, workdir: String? = null): RunCommandSpec = RunCommandSpec(
        executable = TERMUX_BASH_PATH,
        arguments = listOf("-c", command),
        workdir = workdir,
        background = true,
        label = "Omadesk command",
        description = "Sent by Omadesk",
    )

    /** Background `bash -s -- <args>` that reads the script itself from stdin. */
    fun backgroundScript(
        script: String,
        args: List<String> = emptyList(),
        workdir: String? = null,
    ): RunCommandSpec = RunCommandSpec(
        executable = TERMUX_BASH_PATH,
        arguments = listOf("-s", "--") + args,
        stdin = script,
        workdir = workdir,
        background = true,
        label = "Omadesk script",
        description = "Sent by Omadesk",
    )

    /**
     * Foreground terminal session running [command] in a new Termux session.
     *
     * Session action `2` makes the new session current but does not open Termux: the caller opens
     * `TermuxActivity` itself (on the desk display through `Desk.startOnDesk`). Action `0` would
     * let Termux's service start its own activity first, which needs the draw-over-apps
     * permission and can put the window on the phone display before it is moved.
     */
    fun interactiveCommand(command: String, workdir: String? = null): RunCommandSpec = RunCommandSpec(
        executable = TERMUX_BASH_PATH,
        arguments = listOf("-c", command),
        workdir = workdir,
        background = false,
        sessionAction = SESSION_ACTION_SWITCH_TO_NEW_AND_DONT_OPEN,
        label = "Omadesk",
        description = "Opened by Omadesk",
    )

    /**
     * Quote one argument for a POSIX shell. Single quotes are closed, escaped and reopened, so the
     * result is safe for arbitrary text including newlines and `$`.
     */
    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** Join arguments into a POSIX shell command line, quoting every part. */
    fun joinCommand(args: List<String>): String = args.joinToString(" ") { quote(it) }

    /** Join arguments into a POSIX shell command line, quoting every part. */
    fun joinCommand(vararg args: String): String = joinCommand(args.asList())

    /**
     * Turn the values of Termux's result Bundle into a [TermuxResult].
     *
     * [values] maps the `EXTRA_PLUGIN_RESULT_BUNDLE_*` keys to their Bundle values. Termux puts
     * `err = Activity.RESULT_OK` (-1) on success; any other non-null `err` (including 0,
     * `RESULT_CANCELED`) and/or an `errmsg` means the command did not complete normally.
     */
    fun parseResult(values: Map<String, Any?>): TermuxResult {
        val stdout = values[EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT] as? String ?: ""
        val stderr = values[EXTRA_PLUGIN_RESULT_BUNDLE_STDERR] as? String ?: ""
        val exitCode = (values[EXTRA_PLUGIN_RESULT_BUNDLE_EXIT_CODE] as? Number)?.toInt()
        val errCode = (values[EXTRA_PLUGIN_RESULT_BUNDLE_ERR] as? Number)?.toInt()
        val errmsg = (values[EXTRA_PLUGIN_RESULT_BUNDLE_ERRMSG] as? String)?.takeIf { it.isNotBlank() }

        val stdoutOriginal = lengthOf(values[EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT_ORIGINAL_LENGTH])
        val stderrOriginal = lengthOf(values[EXTRA_PLUGIN_RESULT_BUNDLE_STDERR_ORIGINAL_LENGTH])
        val truncated = (stdoutOriginal != null && stdoutOriginal > stdout.length) ||
            (stderrOriginal != null && stderrOriginal > stderr.length)

        val failed = errmsg != null || (errCode != null && errCode != RESULT_OK)
        if (!failed) return TermuxResult.Ok(stdout, exitCode, stderr, truncated)

        val allowExternalApps = errmsg != null &&
            (errmsg.contains("allow-external-apps", ignoreCase = true) ||
                errmsg.contains("allow external apps", ignoreCase = true))
        return TermuxResult.Error(
            message = errmsg ?: "Termux command failed (err=$errCode)",
            needAllowExternalApps = allowExternalApps,
            stdout = stdout,
            stderr = stderr,
            exitCode = exitCode,
        )
    }

    private fun lengthOf(value: Any?): Long? = when (value) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull()
        else -> null
    }

    /**
     * Remove terminal escape sequences and control characters from captured output: CSI colours,
     * OSC titles/hyperlinks, other ESC sequences, NUL/BEL and carriage-return progress rewrites
     * (the last segment of a line wins, CRLF becomes LF). Newlines and tabs are kept. A trailing
     * carriage return only moved the cursor, so the line before it is kept.
     */
    fun stripAnsi(text: String): String {
        val out = StringBuilder(text.length)
        var lineStart = 0
        var pendingCarriageReturn = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\u001B' -> i = skipEscape(text, i)
                c == '\r' -> {
                    // Defer the rewrite: only text that follows the CR overwrites the line.
                    pendingCarriageReturn = true
                    i++
                }
                c == '\n' -> {
                    pendingCarriageReturn = false
                    out.append(c)
                    lineStart = out.length
                    i++
                }
                c == '\t' -> {
                    if (pendingCarriageReturn) {
                        out.setLength(lineStart)
                        pendingCarriageReturn = false
                    }
                    out.append(c)
                    i++
                }
                c == '\b' -> {
                    if (out.length > lineStart) out.setLength(out.length - 1)
                    i++
                }
                c < ' ' || c == '\u007F' -> i++ // Other C0 controls and DEL.
                else -> {
                    if (pendingCarriageReturn) {
                        out.setLength(lineStart) // A CR rewrites the current line.
                        pendingCarriageReturn = false
                    }
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    /** Returns the index just past the escape sequence starting at [start]. */
    private fun skipEscape(text: String, start: Int): Int {
        var i = start + 1
        if (i >= text.length) return i
        when (text[i]) {
            '[' -> { // CSI: parameter/intermediate bytes then one final byte.
                i++
                while (i < text.length && text[i] in '\u0020'..'\u003F') i++
                if (i < text.length && text[i] in '\u0040'..'\u007E') i++
                return i
            }
            ']', 'P', '^', '_', 'X' -> { // OSC/DCS/SOS/PM/APC: terminated by BEL or ST (ESC \\).
                i++
                while (i < text.length) {
                    if (text[i] == '\u0007') return i + 1
                    if (text[i] == '\u001B' && i + 1 < text.length && text[i + 1] == '\\') return i + 2
                    i++
                }
                return i
            }
            '(', ')', '*', '+', '-', '.', '/', '#', '%' -> return minOf(text.length, i + 2) // Charset etc.
            else -> return i + 1
        }
    }
}
