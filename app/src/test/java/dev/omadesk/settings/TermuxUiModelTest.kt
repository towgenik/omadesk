package dev.omadesk.settings

import dev.omadesk.termux.TermuxResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxUiModelTest {
    @Test
    fun labelsExternalCommands() {
        assertEquals("Allowed", TermuxUiModel.externalCommandsLabel(true))
        assertEquals("Blocked", TermuxUiModel.externalCommandsLabel(false))
        assertEquals("Not checked yet", TermuxUiModel.externalCommandsLabel(null))
    }

    @Test
    fun mapsBridgeErrorsToActionableCopy() {
        assertEquals(TermuxFix.GET_TERMUX, TermuxUiModel.errorCopy(TermuxResult.Error("x", needInstall = true)).fix)
        assertEquals(TermuxFix.GRANT_PERMISSION, TermuxUiModel.errorCopy(TermuxResult.Error("x", needPermission = true)).fix)
        assertEquals(
            TermuxFix.ALLOW_EXTERNAL_APPS,
            TermuxUiModel.errorCopy(TermuxResult.Error("x", needAllowExternalApps = true)).fix,
        )
        assertEquals(TermuxFix.OPEN_TERMUX, TermuxUiModel.errorCopy(TermuxResult.Error("Timed out after 20000 ms")).fix)
        assertEquals(TermuxFix.NONE, TermuxUiModel.errorCopy(TermuxResult.Error("weird failure")).fix)
        assertEquals("weird failure", TermuxUiModel.errorCopy(TermuxResult.Error("weird failure")).text)
    }

    @Test
    fun applyBlockerNamesTheMissingSetupStep() {
        assertTrue(TermuxUiModel.applyBlocker(installed = false, permissionGranted = false, allowExternalApps = null)!!.contains("Install Termux"))
        assertTrue(TermuxUiModel.applyBlocker(installed = true, permissionGranted = false, allowExternalApps = null)!!.contains("permission"))
        assertTrue(TermuxUiModel.applyBlocker(installed = true, permissionGranted = true, allowExternalApps = false)!!.contains("blocks external commands"))
        // Not checked yet (null) is not a blocker: the run itself tells us.
        assertNull(TermuxUiModel.applyBlocker(installed = true, permissionGranted = true, allowExternalApps = null))
        assertNull(TermuxUiModel.applyBlocker(installed = true, permissionGranted = true, allowExternalApps = true))
    }

    @Test
    fun takesTheLastNonBlankOutputLine() {
        assertEquals("", TermuxUiModel.lastLine(""))
        assertEquals("", TermuxUiModel.lastLine(" \n\n "))
        assertEquals("done", TermuxUiModel.lastLine("first\n  done  \n"))
        assertEquals("x".repeat(160), TermuxUiModel.lastLine("x".repeat(200)))
        assertEquals("abc", TermuxUiModel.lastLine("a\nb\nabc", max = 3))
    }

    @Test
    fun autoLaunchCopyReportsTheAppliedCommand() {
        val applied = TermuxUiModel.autoLaunchCopy("fastfetch", TermuxResult.Ok("Applied: fastfetch\n", exitCode = 0))
        assertTrue(applied.ok)
        assertEquals("Applied: fastfetch", applied.text)

        val removed = TermuxUiModel.autoLaunchCopy("", TermuxResult.Ok("Auto-launch removed from ~/.bashrc.\n", exitCode = 0))
        assertTrue(removed.ok)
        assertTrue(removed.text.contains("removed"))

        val failed = TermuxUiModel.autoLaunchCopy(
            "fastfetch",
            TermuxResult.Ok("omadesk-auto-launch: could not write /data/x/.bashrc\n", exitCode = 1, stderr = "boom"),
        )
        assertFalse(failed.ok)
        assertTrue(failed.text.contains("exit 1"))
        assertTrue(failed.text.contains("boom"))

        val empty = TermuxUiModel.autoLaunchCopy("fastfetch", TermuxResult.Ok("", exitCode = 2))
        assertFalse(empty.ok)
        assertEquals("Could not update ~/.bashrc (exit 2).", empty.text)

        val error = TermuxUiModel.autoLaunchCopy("fastfetch", TermuxResult.Error("x", needPermission = true))
        assertFalse(error.ok)
        assertTrue(error.text.contains("permission"))
    }

    @Test
    fun setupInstructionsNameTheGrantCommand() {
        val text = TermuxUiModel.setupInstructions("dev.omadesk")
        assertTrue(text.contains("pm grant dev.omadesk com.termux.permission.RUN_COMMAND"))
        assertTrue(text.contains("allow-external-apps=true"))
        assertEquals("termux/omadesk-auto-launch.sh", TermuxUiModel.AUTO_LAUNCH_SCRIPT)
    }
}
