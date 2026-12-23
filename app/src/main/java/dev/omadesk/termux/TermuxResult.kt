package dev.omadesk.termux

/**
 * Outcome of a command sent to Termux through [TermuxBridge].
 *
 * Termux reports `stdout`/`stderr`/`exitCode` for background commands; the strings may have been
 * truncated by Termux to keep the result Binder transaction under its size limit (100 KB combined).
 * [Ok.truncated] is set when Termux reported that the original output was longer.
 */
sealed class TermuxResult {
    data class Ok(
        val stdout: String,
        val exitCode: Int?,
        val stderr: String = "",
        val truncated: Boolean = false,
    ) : TermuxResult() {
        /**
         * stdout followed by stderr, for a console that shows a single stream. UI that needs to
         * style errors separately should use [stdout] and [stderr] directly.
         */
        val output: String
            get() = when {
                stderr.isEmpty() -> stdout
                stdout.isEmpty() -> stderr
                stdout.endsWith("\n") -> stdout + stderr
                else -> "$stdout\n$stderr"
            }
    }

    /**
     * The command did not produce a usable result.
     *
     * [needPermission] means Omadesk lacks `com.termux.permission.RUN_COMMAND`;
     * [needInstall] means no Termux package is installed; [needAllowExternalApps] means Termux
     * rejected the intent because `allow-external-apps=true` is missing from its properties.
     * [stdout], [stderr] and [exitCode] carry whatever Termux returned alongside the error so an
     * installer log is not lost when the command fails.
     */
    data class Error(
        val message: String,
        val needPermission: Boolean = false,
        val needInstall: Boolean = false,
        val needAllowExternalApps: Boolean = false,
        val stdout: String = "",
        val stderr: String = "",
        val exitCode: Int? = null,
    ) : TermuxResult()
}

/**
 * Outcome of dispatching an interactive Termux session. This is a launch status, not command
 * output: an interactive session runs in Termux's terminal and reports nothing back to Omadesk.
 */
sealed class TermuxLaunch {
    data object Started : TermuxLaunch()

    data class Failed(
        val message: String,
        val needInstall: Boolean = false,
        val needPermission: Boolean = false,
        val needAllowExternalApps: Boolean = false,
        /** Termux's UI was opened anyway so the user can fix settings or run the command by hand. */
        val activityOpened: Boolean = false,
    ) : TermuxLaunch()
}
