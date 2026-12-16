package dev.omadesk.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RulesTest {
    @Test
    fun noRuleForAnUnknownApp() = assertNull(Rules.resolve("com.example.app", emptyList()))

    @Test
    fun shippedRulesFloatSettingsAndPrompts() {
        assertEquals(FloatMode.Always, Rules.resolve("com.android.settings", emptyList())?.float)
        assertEquals(FloatMode.Always, Rules.resolve("com.android.permissioncontroller", emptyList())?.float)
        assertNull(Rules.resolve("com.discord", emptyList()))
    }

    @Test
    fun aUserRuleBeatsTheShippedOne() {
        val user = listOf(AppRule("com.android.settings", float = FloatMode.Never))
        assertEquals(FloatMode.Never, Rules.resolve("com.android.settings", user)?.float)
    }

    @Test
    fun actionsMergeAcrossRules() {
        val user = listOf(AppRule("com.android.settings", workspace = 3))
        val r = Rules.resolve("com.android.settings", user)!!
        assertEquals(FloatMode.Always, r.float) // from the shipped rule
        assertEquals(3, r.workspace) // from the user's
    }

    @Test
    fun theFirstOpinionWins() {
        val user = listOf(AppRule("com.example", float = FloatMode.Never), AppRule("com.example", float = FloatMode.Always))
        assertEquals(FloatMode.Never, Rules.resolve("com.example", user)?.float)
    }

    @Test
    fun putReplacesAndDropsEmptyRules() {
        var list = Rules.put(emptyList(), AppRule("com.example", workspace = 2))
        assertEquals(1, list.size)
        list = Rules.put(list, AppRule("com.example", float = FloatMode.Always))
        assertEquals(1, list.size)
        assertEquals(FloatMode.Always, list.single().float)
        assertEquals(0, list.single().workspace) // a rule is replaced as a whole
        list = Rules.put(list, AppRule("com.example"))
        assertEquals(emptyList<AppRule>(), list)
    }

    @Test
    fun userDpiMergesWithDefaultMaxWidth() {
        val defaults = listOf(AppRule("com.example.wide", maxWidth = 540))
        val user = listOf(AppRule("com.example.wide", dpi = 320))
        val r = Rules.resolve("com.example.wide", user, defaults)!!
        assertEquals(320, r.dpi)
        assertEquals(540, r.maxWidth)
    }

    @Test
    fun userCanDisableDefaultMaxWidth() {
        val defaults = listOf(AppRule("com.example.wide", maxWidth = 540))
        val list = Rules.put(emptyList(), AppRule("com.example.wide", maxWidth = -1))
        assertEquals(1, list.size)
        assertEquals(-1, Rules.resolve("com.example.wide", list, defaults)?.maxWidth)
        assertEquals("no max width", Rules.summary(AppRule("com.example.wide", maxWidth = -1)))
    }

    @Test
    fun fullscreenIsAnIndependentActionThatMergesAndSurvivesPut() {
        val user = listOf(AppRule("com.example.game", fullscreen = true))
        assertEquals(true, Rules.resolve("com.example.game", user)?.fullscreen)
        val merged = Rules.resolve(
            "com.example.game",
            user,
            listOf(AppRule("com.example.game", maximize = true)),
        )!!
        assertEquals(true, merged.fullscreen)
        assertEquals(true, merged.maximize)
        var list = Rules.put(emptyList(), AppRule("com.example.game", fullscreen = true))
        assertEquals(1, list.size)
        assertEquals(true, list.single().fullscreen)
        assertEquals("full screen", Rules.summary(AppRule("a", fullscreen = true)))
        list = Rules.put(list, AppRule("com.example.game"))
        assertEquals(emptyList<AppRule>(), list)
    }

    @Test
    fun summaryNamesTheActions() {
        assertEquals(
            "floats · opens on workspace 2 · remembers its size · phone DPI · max 540dp wide",
            Rules.summary(AppRule("a", FloatMode.Always, 2, remember = true, dpi = -1, maxWidth = 540)),
        )
        assertEquals(
            "maximizes · full screen",
            Rules.summary(AppRule("a", maximize = true, fullscreen = true)),
        )
        assertEquals(
            "320 DPI",
            Rules.summary(AppRule("a", dpi = 320)),
        )
        assertEquals("no actions", Rules.summary(AppRule("a")))
    }
}
