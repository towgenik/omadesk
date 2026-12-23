package dev.omadesk.termux

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxProtocolTest {
    @Test fun quotesAPlainArgument() {
        assertEquals("'hello'", TermuxProtocol.quote("hello"))
    }

    @Test fun quotesAnEmptyArgument() {
        assertEquals("''", TermuxProtocol.quote(""))
    }

    @Test fun quotesAnEmbeddedSingleQuote() {
        assertEquals("'it'\\''s'", TermuxProtocol.quote("it's"))
    }

    @Test fun shellMetacharactersStayLiteral() {
        assertEquals("'\$(id) `id` ; & | > /tmp/x'", TermuxProtocol.quote("\$(id) `id` ; & | > /tmp/x"))
    }

    @Test fun joinsEveryArgumentQuoted() {
        assertEquals("'bash' '-c' 'echo hi'", TermuxProtocol.joinCommand("bash", "-c", "echo hi"))
    }

    @Test fun backgroundCommandUsesBashCWithoutSessionAction() {
        val spec = TermuxProtocol.backgroundCommand("echo hi", workdir = "~/work")
        assertEquals(TermuxProtocol.TERMUX_BASH_PATH, spec.executable)
        assertEquals(listOf("-c", "echo hi"), spec.arguments)
        assertNull(spec.stdin)
        assertEquals("~/work", spec.workdir)
        assertTrue(spec.background)
        assertNull(spec.sessionAction)
    }

    @Test fun backgroundScriptPassesScriptOnStdinAndArgsAsArgv() {
        val spec = TermuxProtocol.backgroundScript("echo \"\$1\"", listOf("install", "grok"))
        assertEquals(listOf("-s", "--", "install", "grok"), spec.arguments)
        assertEquals("echo \"\$1\"", spec.stdin)
        assertTrue(spec.background)
    }

    @Test fun interactiveCommandStartsANewSessionWithoutOpeningTermux() {
        val spec = TermuxProtocol.interactiveCommand("opencode")
        assertEquals(TermuxProtocol.TERMUX_BASH_PATH, spec.executable)
        assertArrayEquals(arrayOf("-c", "opencode"), spec.arguments.toTypedArray())
        assertFalse(spec.background)
        assertEquals(
            TermuxProtocol.SESSION_ACTION_SWITCH_TO_NEW_AND_DONT_OPEN,
            spec.sessionAction,
        )
        assertNull(spec.stdin)
    }

    @Test fun sessionActionsUseTermuxsStringValues() {
        // Termux reads EXTRA_SESSION_ACTION with getStringExtra and parses it as an int.
        assertEquals("0", TermuxProtocol.SESSION_ACTION_SWITCH_TO_NEW_AND_OPEN)
        assertEquals("1", TermuxProtocol.SESSION_ACTION_KEEP_CURRENT_AND_OPEN)
        assertEquals("2", TermuxProtocol.SESSION_ACTION_SWITCH_TO_NEW_AND_DONT_OPEN)
        assertEquals("3", TermuxProtocol.SESSION_ACTION_KEEP_CURRENT_AND_DONT_OPEN)
    }

    @Test fun parsesASuccessfulBackgroundResult() {
        val result = TermuxProtocol.parseResult(
            mapOf(
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT to "hello\n",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDERR to "",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_EXIT_CODE to 0,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to -1,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERRMSG to null,
            ),
        )
        assertEquals(TermuxResult.Ok("hello\n", 0), result)
    }

    @Test fun parsesACommandThatExitedNonZero() {
        val result = TermuxProtocol.parseResult(
            mapOf(
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT to "partial",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDERR to "boom",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_EXIT_CODE to 2,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to -1,
            ),
        )
        assertEquals(TermuxResult.Ok("partial", 2, "boom"), result)
    }

    @Test fun parsesAnAllowExternalAppsRejection() {
        val result = TermuxProtocol.parseResult(
            mapOf(
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to 2,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERRMSG to
                    "The allow-external-apps property is not set to \"true\" in termux.properties",
            ),
        )
        assertTrue(result is TermuxResult.Error)
        result as TermuxResult.Error
        assertTrue(result.needAllowExternalApps)
        assertFalse(result.needInstall)
        assertFalse(result.needPermission)
    }

    @Test fun aCanceledErrCodeIsAnErrorNotASuccess() {
        val result = TermuxProtocol.parseResult(
            mapOf(
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT to "half",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to 0,
            ),
        )
        assertTrue(result is TermuxResult.Error)
        result as TermuxResult.Error
        assertEquals("half", result.stdout)
    }

    @Test fun aMissingErrCodeWithoutMessageIsTolerated() {
        val result = TermuxProtocol.parseResult(
            mapOf(TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT to "ok"),
        )
        assertEquals(TermuxResult.Ok("ok", null), result)
    }

    @Test fun anErrorKeepsTheCapturedStreams() {
        val result = TermuxProtocol.parseResult(
            mapOf(
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT to "installing",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDERR to "fatal",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_EXIT_CODE to 3,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to 2,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERRMSG to "Command failed",
            ),
        )
        assertEquals(
            TermuxResult.Error("Command failed", stdout = "installing", stderr = "fatal", exitCode = 3),
            result,
        )
    }

    @Test fun parsesATruncatedResult() {
        val result = TermuxProtocol.parseResult(
            mapOf(
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT to "12345",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT_ORIGINAL_LENGTH to "500",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_EXIT_CODE to 0,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to -1,
            ),
        )
        assertEquals(TermuxResult.Ok("12345", 0, truncated = true), result)
    }

    @Test fun parsesTruncatedStderrWithANumericLength() {
        val result = TermuxProtocol.parseResult(
            mapOf(
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDERR to "err",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDERR_ORIGINAL_LENGTH to 900L,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to -1,
            ),
        )
        assertEquals(TermuxResult.Ok("", null, "err", truncated = true), result)
    }

    @Test fun aPositiveErrCodeWithoutMessageIsAnError() {
        val result = TermuxProtocol.parseResult(
            mapOf(TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to 2),
        )
        assertTrue(result is TermuxResult.Error)
    }

    @Test fun aBlankErrmsgDoesNotHideAPositiveErrCode() {
        val result = TermuxProtocol.parseResult(
            mapOf(
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to 2,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERRMSG to "  ",
            ),
        )
        assertEquals(
            TermuxResult.Error("Termux command failed (err=2)"),
            result,
        )
    }

    @Test fun anErrmsgIsAnErrorEvenWithTheSuccessErrCode() {
        val result = TermuxProtocol.parseResult(
            mapOf(
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to -1,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERRMSG to "Could not start command",
            ),
        )
        assertEquals(TermuxResult.Error("Could not start command"), result)
    }

    @Test fun parsesAnIntTypedOriginalLength() {
        val result = TermuxProtocol.parseResult(
            mapOf(
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT to "ab",
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_STDOUT_ORIGINAL_LENGTH to 200_000,
                TermuxProtocol.EXTRA_PLUGIN_RESULT_BUNDLE_ERR to -1,
            ),
        )
        assertEquals(TermuxResult.Ok("ab", null, truncated = true), result)
    }

    @Test fun outputCombinesStreamsWithASeparator() {
        assertEquals("out\nerr\n", TermuxResult.Ok("out\n", 0, "err\n").output)
        assertEquals("out\nerr\n", TermuxResult.Ok("out", 0, "err\n").output)
        assertEquals("out\n", TermuxResult.Ok("out\n", 0).output)
        assertEquals("err\n", TermuxResult.Ok("", 0, "err\n").output)
    }

    @Test fun stripsCsiColours() {
        assertEquals("red bold", TermuxProtocol.stripAnsi("\u001B[31mred\u001B[0m \u001B[1mbold\u001B[22m"))
    }

    @Test fun stripsOscTitlesAndHyperlinks() {
        assertEquals("hi", TermuxProtocol.stripAnsi("\u001B]0;title\u0007hi"))
        assertEquals(
            "link",
            TermuxProtocol.stripAnsi("\u001B]8;;https://example.com\u001B\\link\u001B]8;;\u001B\\"),
        )
    }

    @Test fun appliesCarriageReturnOverwrites() {
        assertEquals("100%", TermuxProtocol.stripAnsi("10%\r50%\r100%"))
        assertEquals("line1\nbar", TermuxProtocol.stripAnsi("line1\nfoo\rbar"))
    }

    @Test fun aTrailingCarriageReturnKeepsTheLine() {
        // A CR with nothing after it only moved the cursor; the text is still on screen.
        assertEquals("done", TermuxProtocol.stripAnsi("done\r"))
        assertEquals("done", TermuxProtocol.stripAnsi("done\r\u001B[0m"))
        assertEquals("done\n", TermuxProtocol.stripAnsi("done\r\n"))
    }

    @Test fun normalizesCrlfAndKeepsNewlinesAndTabs() {
        assertEquals("a\nb\tc", TermuxProtocol.stripAnsi("a\r\nb\tc"))
    }

    @Test fun dropsOtherControlCharacters() {
        assertEquals("ab", TermuxProtocol.stripAnsi("a\u0000\u0007b\u007F"))
        assertEquals("ab", TermuxProtocol.stripAnsi("abc\b"))
    }
}
