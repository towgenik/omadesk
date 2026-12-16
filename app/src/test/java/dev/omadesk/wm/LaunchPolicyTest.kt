package dev.omadesk.wm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchPolicyTest {
    @Test fun windowExtrasAskForMultiWindowMode() {
        assertEquals(
            mapOf(LaunchPolicy.WINDOWING_MODE_KEY to 6),
            LaunchPolicy.windowExtras(),
        )
        assertEquals("android.activity.windowingMode", LaunchPolicy.WINDOWING_MODE_KEY)
        assertEquals(6, LaunchPolicy.WINDOW_MODE)
        assertEquals(5, LaunchPolicy.FREEFORM_MODE)
    }

    @Test fun cleanManagedTaskIsNotTracked() {
        assertFalse(LaunchPolicy.isFreeformTracked(mode = 6, ffmode = -1, remembered = false))
        assertTrue(LaunchPolicy.isCleanManaged(mode = 6, ffmode = -1, remembered = false))
    }

    @Test fun freeformModeOrStackInfoMarksTaskTracked() {
        assertTrue(LaunchPolicy.isFreeformTracked(mode = 5, ffmode = -1, remembered = false))
        assertTrue(LaunchPolicy.isFreeformTracked(mode = 6, ffmode = 0, remembered = false))
        assertTrue(LaunchPolicy.isFreeformTracked(mode = 6, ffmode = 3, remembered = false))
        assertFalse(LaunchPolicy.isCleanManaged(mode = 5, ffmode = -1, remembered = false))
        assertFalse(LaunchPolicy.isCleanManaged(mode = 6, ffmode = 0, remembered = false))
    }

    @Test fun rememberedTaskStaysTrackedAfterMiuiInfoDisappears() {
        // WMShell keeps a stale freeform id after mode 5 -> 6, while system_server's stack info is gone.
        assertTrue(LaunchPolicy.isFreeformTracked(mode = 6, ffmode = -1, remembered = true))
        assertFalse(LaunchPolicy.isCleanManaged(mode = 6, ffmode = -1, remembered = true))
    }

    @Test fun launcherClassNamesCoverAliasAndTarget() {
        val names = LaunchPolicy.launcherClassNames("com.example", ".LauncherLight", ".MainActivity")
        assertEquals(setOf("com.example.LauncherLight", "com.example.MainActivity"), names)
    }

    @Test fun launcherClassNamesAcceptAbsoluteAndRelativeNames() {
        assertEquals(
            setOf("com.example.Launcher", "com.other.Target"),
            LaunchPolicy.launcherClassNames("com.example", "com.example.Launcher", "com.other.Target"),
        )
        assertEquals(
            setOf("com.example.MainActivity"),
            LaunchPolicy.launcherClassNames("com.example", "MainActivity", null),
        )
        assertTrue(LaunchPolicy.launcherClassNames("com.example", null, null).isEmpty())
        assertEquals(setOf(".Dot"), LaunchPolicy.launcherClassNames("", ".Dot", null))
    }

    @Test fun launcherRootCheckIsExact() {
        val roots = LaunchPolicy.launcherClassNames("com.example", ".LauncherLight", ".MainActivity")
        assertTrue(LaunchPolicy.isLauncherRoot("com.example.MainActivity", roots))
        assertTrue(LaunchPolicy.isLauncherRoot("com.example.LauncherLight", roots))
        assertFalse(LaunchPolicy.isLauncherRoot("com.example.SessionActivity", roots))
        assertFalse(LaunchPolicy.isLauncherRoot("com.example.SubSettings", roots))
        assertFalse(LaunchPolicy.isLauncherRoot("", roots))
        assertFalse(LaunchPolicy.isLauncherRoot("com.example.MainActivity", emptySet()))
    }

    @Test fun sanitizeReplyParsingMatchesHelperStatuses() {
        assertEquals(LaunchPolicy.SanitizeResult.OK, LaunchPolicy.parseSanitize("ok"))
        assertEquals(LaunchPolicy.SanitizeResult.OK, LaunchPolicy.parseSanitize(" ok\tmode6"))
        assertEquals(LaunchPolicy.SanitizeResult.GONE, LaunchPolicy.parseSanitize("gone"))
        assertEquals(LaunchPolicy.SanitizeResult.BUSY, LaunchPolicy.parseSanitize("busy"))
        assertEquals(LaunchPolicy.SanitizeResult.FAILED, LaunchPolicy.parseSanitize("timeout"))
        assertEquals(LaunchPolicy.SanitizeResult.FAILED, LaunchPolicy.parseSanitize("timeout-nofs"))
        assertEquals(LaunchPolicy.SanitizeResult.FAILED, LaunchPolicy.parseSanitize("error"))
        assertEquals(LaunchPolicy.SanitizeResult.FAILED, LaunchPolicy.parseSanitize("ok-nofs"))
        assertEquals(LaunchPolicy.SanitizeResult.FAILED, LaunchPolicy.parseSanitize(""))
        assertEquals(LaunchPolicy.SanitizeResult.FAILED, LaunchPolicy.parseSanitize(null))
    }

    @Test fun cleanRelaunchRequiresTopActivityNotBaseOrNull() {
        assertTrue(LaunchPolicy.canCleanRelaunch("com.example.MainActivity", "com.example", ".LauncherLight", ".MainActivity"))
        assertTrue(LaunchPolicy.canCleanRelaunch("com.example.LauncherLight", "com.example", ".LauncherLight", ".MainActivity"))
        assertFalse(LaunchPolicy.canCleanRelaunch("com.example.SessionActivity", "com.example", ".LauncherLight", ".MainActivity"))
        assertFalse(LaunchPolicy.canCleanRelaunch("", "com.example", ".LauncherLight", ".MainActivity"))
        assertFalse(LaunchPolicy.canCleanRelaunch(null, "com.example", ".LauncherLight", ".MainActivity"))
        assertFalse(LaunchPolicy.canCleanRelaunch("com.example.MainActivity", "com.example", null, null))
    }

    @Test fun closeReplyMustBeLiteralTrue() {
        assertTrue(LaunchPolicy.closeRemovedTask("true"))
        assertFalse(LaunchPolicy.closeRemovedTask("false"))
        assertFalse(LaunchPolicy.closeRemovedTask(" true"))
        assertFalse(LaunchPolicy.closeRemovedTask(""))
        assertFalse(LaunchPolicy.closeRemovedTask(null))
    }

    @Test fun inPlaceMigrationNeedsVisibleNormalActiveWindow() {
        fun allowed(
            minimized: Boolean = false, parked: Boolean = false, groupHidden: Boolean = false,
            fullscreen: Boolean = false, maximized: Boolean = false,
            activeWorkspace: Boolean = true, onScreen: Boolean = true,
        ) = LaunchPolicy.inPlaceMigrationAllowed(
            minimized, parked, groupHidden, fullscreen, maximized, activeWorkspace, onScreen,
        )

        assertTrue(allowed())
        assertFalse(allowed(minimized = true))
        assertFalse(allowed(parked = true))
        assertFalse(allowed(groupHidden = true))
        assertFalse(allowed(fullscreen = true))
        assertFalse(allowed(maximized = true))
        assertFalse(allowed(activeWorkspace = false))
        assertFalse(allowed(onScreen = false))
    }

    @Test fun inPlaceBudgetIsOncePerTaskAndPrunesDeadIds() {
        val b = LaunchPolicy.MigrationBudget()
        assertTrue(b.claimInPlace(10))
        assertFalse(b.claimInPlace(10))
        assertTrue(b.claimInPlace(11))
        b.retain(setOf(11))
        // A task id that vanished and somehow reappeared in a later query can be attempted once again,
        // while the live task stays bounded.
        assertTrue(b.claimInPlace(10))
        assertFalse(b.claimInPlace(11))
    }

    @Test fun inPlaceBudgetCanBeReleasedOnBusyAndForgottenWhenGone() {
        val b = LaunchPolicy.MigrationBudget()
        assertTrue(b.claimInPlace(20))
        assertEquals(setOf(20), b.activeTaskIds())
        b.releaseInPlace(20)
        assertTrue(b.activeTaskIds().isEmpty())
        assertTrue(b.claimInPlace(20))
        b.forgetTask(20)
        assertTrue(b.activeTaskIds().isEmpty())
        assertTrue(b.claimInPlace(20))
    }

    @Test fun relaunchBudgetIsOncePerPackageAndResetClearsIt() {
        val b = LaunchPolicy.MigrationBudget()
        assertTrue(b.claimRelaunch("com.example.a"))
        assertFalse(b.claimRelaunch("com.example.a"))
        assertTrue(b.claimRelaunch("com.example.b"))
        assertFalse(b.claimRelaunch(""))
        b.reset()
        assertTrue(b.claimRelaunch("com.example.a"))
        assertTrue(b.claimInPlace(10))
    }
}
