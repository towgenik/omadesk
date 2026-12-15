package dev.omadesk.ui

import dev.omadesk.wm.LayoutKind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemesTest {
    @Test fun everyOmarchyThemeIsThere() {
        assertEquals(24, Themes.all.size)
        assertEquals(Themes.all.size, Themes.all.map { it.id }.distinct().size)
        assertEquals(Themes.all.size, Themes.all.map { it.name }.distinct().size)
        assertTrue(Themes.all.none { it.id == Themes.DYNAMIC })
    }

    @Test fun theDefaultThemeExists() {
        assertEquals(Themes.DYNAMIC, Themes.DEFAULT)
        assertTrue(Themes.all.any { it.id == Themes.FALLBACK })
    }

    @Test fun palettesAreCompleteAndOpaqueWhereTheyShouldBe() {
        for (t in Themes.all) {
            assertTrue("${t.id} bg", t.bg ushr 24 == 0xFFL)
            assertTrue("${t.id} text", t.text ushr 24 == 0xFFL)
            assertTrue("${t.id} accent", t.accent ushr 24 == 0xFFL)
            // Text and background must not be the same colour, or the theme is unreadable.
            assertTrue("${t.id} contrast", t.bg and 0xFFFFFF != t.text and 0xFFFFFF)
        }
    }

    @Test fun thereIsALightAndADarkTheme() {
        assertTrue(Themes.all.any { it.dark })
        assertTrue(Themes.all.any { !it.dark })
    }

    @Test fun dynamicLightAndDarkPolaritiesAreDistinctAndOpaque() {
        fun shadeN1(t: Int): Int = when (t) {
            0 -> 0xFF000000.toInt()
            10 -> 0xFF1A1B1E.toInt()
            20 -> 0xFF2E3036.toInt()
            30 -> 0xFF44474E.toInt()
            50 -> 0xFF74777F.toInt()
            90 -> 0xFFE2E2E9.toInt()
            95 -> 0xFFF0F0F7.toInt()
            99 -> 0xFFFDFBFF.toInt()
            else -> 0xFFFFFFFF.toInt()
        }
        fun shadeN2(t: Int): Int = when (t) {
            30 -> 0xFF42474E.toInt()
            90 -> 0xFFDEE3EC.toInt()
            95 -> 0xFFECF1FA.toInt()
            else -> 0xFF72777F.toInt()
        }
        fun shadeA1(t: Int): Int = when (t) {
            40 -> 0xFF2B5EA7.toInt()
            80 -> 0xFFA8C7FA.toInt()
            else -> 0xFF4577C1.toInt()
        }
        fun luma(argb: Long): Int {
            val r = ((argb shr 16) and 0xFF).toInt()
            val g = ((argb shr 8) and 0xFF).toInt()
            val b = (argb and 0xFF).toInt()
            return (299 * r + 587 * g + 114 * b) / 1000
        }

        val light = Themes.buildDynamic(night = false, ::shadeN1, ::shadeN2, ::shadeA1)
        assertEquals(false, light.dark)
        assertEquals(0xFFL, light.bg ushr 24)
        assertEquals(0xFFL, light.text ushr 24)
        assertEquals(0xFFL, light.accent ushr 24)
        assertTrue("light bg should be bright", luma(light.bg) > 220)
        assertTrue("light text should be dark", luma(light.text) < 50)
        assertTrue("light bar should contrast slightly from bg", light.bg != light.bar)

        val dark = Themes.buildDynamic(night = true, ::shadeN1, ::shadeN2, ::shadeA1)
        assertEquals(true, dark.dark)
        assertEquals(0xFFL, dark.bg ushr 24)
        assertEquals(0xFFL, dark.text ushr 24)
        assertEquals(0xFFL, dark.accent ushr 24)
        assertTrue("dark bg should be dark", luma(dark.bg) < 40)
        assertTrue("dark text should be bright", luma(dark.text) > 200)
        assertTrue("dark surface should elevate above bg", luma(dark.surface) > luma(dark.bg))
    }

    @Test fun layoutsCycleThroughAllKindsAndWrap() {
        assertEquals(LayoutKind.Grid, LayoutKind.next(LayoutKind.MasterStack))
        assertEquals(LayoutKind.Dwindle, LayoutKind.next(LayoutKind.Floating))
        assertEquals(LayoutKind.Dwindle, LayoutKind.next(LayoutKind.MasterStack, back = true))
        assertEquals(LayoutKind.Monocle, LayoutKind.of(2))
        assertEquals(LayoutKind.Dwindle, LayoutKind.of(99))
        assertEquals(LayoutKind.MasterStack, LayoutKind.of(-5))
    }
}
