package dev.omadesk.termux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxConsoleTest {
    private fun state(
        installed: Boolean = true,
        service: Boolean = true,
        permission: Boolean = true,
        external: Boolean? = true,
    ) = TermuxState(
        installed = installed,
        packageName = if (installed) TermuxProtocol.PACKAGE_TERMUX else null,
        runCommandServiceAvailable = service,
        permissionGranted = permission,
        allowExternalApps = external,
    )

    private fun route(
        command: String,
        termuxPref: Boolean = true,
        readiness: TermuxReadiness = TermuxReadiness.READY,
        override: ShellKind? = null,
    ) = TermuxConsole.route(command, readiness, termuxPref, override)

    @Test
    fun readinessOrder() {
        assertEquals(
            TermuxReadiness.NOT_INSTALLED,
            TermuxConsole.readiness(state(installed = false, service = false, permission = false, external = false)),
        )
        assertEquals(
            TermuxReadiness.OLD_TERMUX,
            TermuxConsole.readiness(state(service = false, permission = false, external = false)),
        )
        assertEquals(
            TermuxReadiness.PERMISSION_MISSING,
            TermuxConsole.readiness(state(permission = false, external = false)),
        )
        assertEquals(TermuxReadiness.EXTERNAL_APPS_BLOCKED, TermuxConsole.readiness(state(external = false)))
        assertEquals(TermuxReadiness.UNKNOWN_EXTERNAL_APPS, TermuxConsole.readiness(state(external = null)))
        assertEquals(TermuxReadiness.READY, TermuxConsole.readiness(state()))
    }

    @Test
    fun shellSelectionPrefersOverrideThenPreferenceThenReadiness() {
        assertEquals(ShellKind.HELPER, TermuxConsole.effectiveShell(true, TermuxReadiness.NOT_INSTALLED))
        assertEquals(ShellKind.HELPER, TermuxConsole.effectiveShell(true, TermuxReadiness.EXTERNAL_APPS_BLOCKED))
        assertEquals(ShellKind.TERMUX, TermuxConsole.effectiveShell(true, TermuxReadiness.UNKNOWN_EXTERNAL_APPS))
        assertEquals(ShellKind.TERMUX, TermuxConsole.effectiveShell(true, TermuxReadiness.READY))
        assertEquals(ShellKind.HELPER, TermuxConsole.effectiveShell(false, TermuxReadiness.READY))
        assertEquals(ShellKind.TERMUX, TermuxConsole.effectiveShell(false, TermuxReadiness.NOT_INSTALLED, ShellKind.TERMUX))
        assertEquals(ShellKind.HELPER, TermuxConsole.effectiveShell(true, TermuxReadiness.READY, ShellKind.HELPER))
    }

    @Test
    fun builtinsAndPrefixOverride() {
        assertEquals(ConsoleRoute.Builtin("shell", "helper"), route("shell helper"))
        assertEquals(ConsoleRoute.Builtin("history", "clear"), route("history clear"))
        assertEquals(ConsoleRoute.Builtin("termux"), route("termux"))
        assertEquals(ConsoleRoute.Builtin("clear"), route("clear"))
        assertEquals(ConsoleRoute.Builtin("help"), route("help"))
        assertEquals(ConsoleRoute.Builtin("", ""), route("   "))

        // ! forces the helper for one command and bypasses builtins.
        assertEquals(ConsoleRoute.Run("id", ShellKind.HELPER), route("!id"))
        assertEquals(ConsoleRoute.Run("clear", ShellKind.HELPER), route("!clear"))
        assertEquals(ConsoleRoute.Hint(listOf("· ! needs a command")), route("!"))
    }

    @Test
    fun terminalOpensThePlainTermuxWindow() {
        // An empty command means "just open Termux": Auto-launch decides what runs there.
        assertEquals(ConsoleRoute.OpenTermux(""), route("terminal"))
        assertEquals(ConsoleRoute.Run("terminal --help", ShellKind.TERMUX), route("terminal --help"))
    }

    @Test
    fun removedInstallerCommandsOnlyHint() {
        assertEquals(ConsoleRoute.Hint(listOf(TermuxConsole.HARNESS_HINT)), route("harnesses"))
        assertEquals(ConsoleRoute.Hint(listOf(TermuxConsole.HARNESS_HINT)), route("install-harness grok"))
        // The hint is available whatever the shell readiness: it is not a Termux error.
        assertEquals(
            ConsoleRoute.Hint(listOf(TermuxConsole.HARNESS_HINT)),
            route("install-harness grok", readiness = TermuxReadiness.NOT_INSTALLED),
        )
    }

    @Test
    fun openHarnessIsAnAliasForAnInteractiveCommand() {
        assertEquals(ConsoleRoute.OpenTermux("opencode"), route("open-harness opencode"))
        assertEquals(ConsoleRoute.OpenTermux("grok"), route("open-harness Grok"))
        assertEquals(
            ConsoleRoute.Hint(listOf("· usage: open-harness <command> · e.g. open-harness opencode")),
            route("open-harness"),
        )
    }

    @Test
    fun bareInteractiveCommandsOpenTermux() {
        for (cmd in TermuxConsole.INTERACTIVE_COMMANDS) {
            assertEquals(ConsoleRoute.OpenTermux(cmd), route(cmd))
        }
        // A typed name is not case-sensitive: run the real lowercase command.
        assertEquals(ConsoleRoute.OpenTermux("grok"), route("GROK"))
        // With arguments it is a one-shot, not a TUI.
        assertEquals(ConsoleRoute.Run("grok --version", ShellKind.TERMUX), route("grok --version"))
        assertEquals(ConsoleRoute.Run("opencode run hello", ShellKind.TERMUX), route("opencode run hello"))
        // An unknown bare word is an ordinary command.
        assertEquals(ConsoleRoute.Run("htop", ShellKind.TERMUX), route("htop"))
    }

    @Test
    fun adbPairWithAnAddressOpensAnInteractiveSession() {
        // adb pair asks for the pairing code on stdin: a background one-shot would hang until timeout.
        assertEquals(ConsoleRoute.OpenTermux("adb pair 127.0.0.1:41234"), route("adb pair 127.0.0.1:41234"))
        assertEquals(ConsoleRoute.OpenTermux("adb shell"), route("adb shell"))
        assertEquals(ConsoleRoute.OpenTermux("adb shell"), route("adb\tshell"))
        // adb shell <command> is not interactive, so it stays a one-shot.
        assertEquals(ConsoleRoute.Run("adb shell ls", ShellKind.TERMUX), route("adb shell ls"))
    }

    @Test
    fun adbShellIsInteractiveButDevicesRuns() {
        assertEquals(ConsoleRoute.OpenTermux("adb shell"), route("adb shell"))
        assertEquals(ConsoleRoute.OpenTermux("adb pair"), route("adb pair"))
        assertEquals(ConsoleRoute.Run("adb devices", ShellKind.TERMUX), route("adb devices"))
        assertEquals(ConsoleRoute.Run("adb install foo.apk", ShellKind.TERMUX), route("adb install foo.apk"))
    }

    @Test
    fun helperBackendHintsInsteadOfRunningTermuxOnlyTools() {
        assertEquals(
            ConsoleRoute.Hint(listOf("· npm runs in Termux · shell termux")),
            route("npm install -g x", termuxPref = false),
        )
        assertEquals(
            ConsoleRoute.Hint(listOf("· pkg runs in Termux · shell termux (Termux is not ready · termux for setup)")),
            route("pkg install nodejs", readiness = TermuxReadiness.NOT_INSTALLED),
        )
        assertEquals(
            ConsoleRoute.Hint(listOf("· pkg runs in Termux · shell termux")),
            route("pkg install nodejs", termuxPref = false),
        )
        // A CLI tool with arguments is one-shot, so the helper backend hints where it runs.
        assertEquals(
            ConsoleRoute.Hint(listOf("· opencode runs in Termux · shell termux or open-harness opencode")),
            route("opencode run hi", termuxPref = false),
        )
        assertEquals(
            ConsoleRoute.Hint(listOf("· adb runs in Termux · shell termux")),
            route("adb devices", termuxPref = false),
        )
        // Ordinary system tools still run in the helper: that is the point of the fallback.
        assertEquals(ConsoleRoute.Run("pm list packages", ShellKind.HELPER), route("pm list packages", termuxPref = false))
        assertEquals(ConsoleRoute.Run("echo hi", ShellKind.HELPER), route("echo hi", termuxPref = false))
    }

    @Test
    fun pkgInstallWithoutYesGetsANote() {
        assertEquals(
            ConsoleRoute.Run("pkg install nodejs", ShellKind.TERMUX, "· add -y to avoid Termux prompting"),
            route("pkg install nodejs"),
        )
        assertEquals(ConsoleRoute.Run("pkg install -y nodejs", ShellKind.TERMUX), route("pkg install -y nodejs"))
        assertEquals(ConsoleRoute.Run("pkg update", ShellKind.TERMUX), route("pkg update"))
        // Only the install subcommand prompts; `pkg installer` is a different command.
        assertEquals(ConsoleRoute.Run("pkg installer", ShellKind.TERMUX), route("pkg installer"))
        assertEquals(
            ConsoleRoute.Run("apt install x", ShellKind.TERMUX, "· add -y to avoid Termux prompting"),
            route("apt install x"),
        )
        assertEquals(
            ConsoleRoute.Run("pkg\tinstall\tnodejs", ShellKind.TERMUX, "· add -y to avoid Termux prompting"),
            route("pkg\tinstall\tnodejs"),
        )
    }

    @Test
    fun ansiIsStripped() {
        assertEquals("red", ConsoleText.stripAnsi("\u001B[31mred\u001B[0m"))
        assertEquals("", ConsoleText.stripAnsi("\u001B]0;title\u0007"))
        assertEquals("x", ConsoleText.stripAnsi("\u001B]8;;https://a\u001B\\x\u001B]8;;\u001B\\"))
        assertEquals("plain", ConsoleText.stripAnsi("plain"))
        assertEquals("a b", ConsoleText.stripAnsi("a\u001B[1;32m b"))
        assertEquals("", ConsoleText.stripAnsi("\u001B[0m"))
        // DCS/APC strings and charset designators are escape sequences too.
        assertEquals("x", ConsoleText.stripAnsi("\u001BP1;2qdata\u001B\\x"))
        assertEquals("x", ConsoleText.stripAnsi("\u001B_apc data\u001B\\x"))
        assertEquals("x", ConsoleText.stripAnsi("\u001B(Bx"))
    }

    @Test
    fun tabsExpandToStops() {
        assertEquals("    x", ConsoleText.expandTabs("\tx"))
        assertEquals("a   b", ConsoleText.expandTabs("a\tb"))
        assertEquals("1234    x", ConsoleText.expandTabs("1234\tx"))
        assertEquals("a\n    b", ConsoleText.expandTabs("a\n\tb"))
        assertEquals("x", ConsoleText.expandTabs("x"))
    }

    @Test
    fun tailsKeepTheLastLines() {
        val exact = ConsoleText.tailLines((1..5).map { "l$it" }, 5)
        assertEquals(0, exact.dropped)
        assertFalse(exact.truncated)

        val cut = ConsoleText.tailLines((1..7).map { "l$it" }, 5)
        assertEquals(listOf("l3", "l4", "l5", "l6", "l7"), cut.lines)
        assertEquals(2, cut.dropped)
        assertTrue(cut.truncated)

        assertEquals(emptyList<String>(), ConsoleText.tailLines("", 5).lines)
        assertEquals(listOf("a", "b"), ConsoleText.tailLines("a\nb\n", 5).lines)
        assertEquals(listOf("a", "", "b"), ConsoleText.tailLines("a\r\n\r\nb", 5).lines)
        assertEquals(0, ConsoleText.tailLines(emptyList(), 0).dropped)
    }

    @Test
    fun normalizeCapsLinesAndLength() {
        assertEquals(listOf("a", " ", "b"), ConsoleText.normalize("a\n\nb", maxLines = 10, maxLine = 1).lines)
        assertEquals(listOf("y".repeat(20)), ConsoleText.normalize("y".repeat(50), maxLines = 10, maxLine = 20).lines)
        assertEquals(listOf("ab"), ConsoleText.normalize("a\u0000b", maxLines = 10).lines)

        val capped = ConsoleText.normalize((1..600).joinToString("\n"))
        assertEquals(ConsoleText.MAX_LINES, capped.lines.size)
        assertEquals(100, capped.dropped)
        assertTrue(capped.truncated)
        assertEquals("101", capped.lines.first())
        assertEquals("600", capped.lines.last())
    }

    @Test
    fun normalizeCollapsesCarriageReturnProgress() {
        assertEquals(listOf("100%"), ConsoleText.normalize("10%\r50%\r100%\n").lines)
        assertEquals(listOf("b"), ConsoleText.normalize("a\rb").lines)
        // A CRLF is a newline, not a rewrite; a trailing CR only moved the cursor.
        assertEquals(listOf("a", "b"), ConsoleText.normalize("a\r\nb").lines)
        assertEquals(listOf("abc"), ConsoleText.normalize("abc\r").lines)
        // A backspace deletes the previous character of the line.
        assertEquals(listOf("ab"), ConsoleText.normalize("abc\b").lines)
    }

    @Test
    fun carriageReturnNormalizationMatchesTheTermuxResultCleaner() {
        // TermuxProtocol.stripAnsi is the reference for captured Termux output; the console must
        // not turn a progress rewrite into an extra line (or keep a segment the terminal erased).
        val samples = listOf(
            "10%\r50%\r100%\n",
            "a\rb",
            "a\r\nb",
            "abc\r",
            "a\r\rb",
            "p\r\nq\rr",
            "downloading 1/3\rfetching\r\ndone",
        )
        for (s in samples) {
            val expected = TermuxProtocol.stripAnsi(s)
                .split("\n")
                .let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
                .map { it.ifEmpty { " " } }
            assertEquals(
                "CR handling of ${s.replace("\r", "\\r").replace("\n", "\\n")}",
                expected,
                ConsoleText.normalize(s, maxLines = 20).lines,
            )
        }
    }

    @Test
    fun normalizeDropsUnprintableControls() {
        assertEquals(listOf("acd"), ConsoleText.normalize("a\u0007b\u0008c\u001B[31md").lines)
        assertEquals(listOf("x"), ConsoleText.normalize("x\u007F\u0085").lines)
    }

    @Test
    fun secretLikeCommands() {
        assertTrue(TermuxConsole.isSecretLike("export API_KEY=abc123"))
        assertTrue(TermuxConsole.isSecretLike("foo --token deadbeef"))
        assertTrue(TermuxConsole.isSecretLike("PASSWORD = hunter2"))
        assertTrue(TermuxConsole.isSecretLike("curl -H 'Authorization: Bearer abc'"))
        assertTrue(TermuxConsole.isSecretLike("tool --password hunter2"))
        assertTrue(TermuxConsole.isSecretLike("tool --api-key=abc"))
        assertTrue(TermuxConsole.isSecretLike("MY_TOKEN=abc"))
        assertTrue(TermuxConsole.isSecretLike("curl -u user:hunter2 https://x"))
        assertTrue(TermuxConsole.isSecretLike("curl --user user:hunter2 https://x"))
        assertFalse(TermuxConsole.isSecretLike("echo hello"))
        assertFalse(TermuxConsole.isSecretLike("opencode --version"))
        assertFalse(TermuxConsole.isSecretLike("git commit -m 'add token'"))
        assertFalse(TermuxConsole.isSecretLike("npm run secret-santa"))
        assertFalse(TermuxConsole.isSecretLike("opencode auth login"))
    }
}
