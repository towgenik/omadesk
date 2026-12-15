package dev.omadesk.wm

import org.junit.Assert.assertEquals
import org.junit.Test

class BarLayoutTest {
    @Test fun defaultsKeepEachWidgetInItsSection() {
        val d = BarLayout.defaults()
        assertEquals(listOf(BarWidget.MENU, BarWidget.WORKSPACES, BarWidget.APPS), d.getValue(BarSection.LEFT))
        assertEquals(listOf(BarWidget.CLOCK), d.getValue(BarSection.CENTER))
        assertEquals(listOf(BarWidget.MIRROR, BarWidget.HELPER, BarWidget.GEAR), d.getValue(BarSection.RIGHT))
    }

    @Test fun emptyIsTheDefaultOrder() {
        assertEquals("", BarLayout.encode(BarLayout.defaults()))
        assertEquals(BarLayout.defaults(), BarLayout.parse(""))
    }

    @Test fun aSavedOrderRoundTrips() {
        val moved = BarLayout.move(BarLayout.defaults(), BarSection.RIGHT, 2, 0)
        assertEquals(moved, BarLayout.parse(BarLayout.encode(moved)))
        assertEquals(listOf(BarWidget.GEAR, BarWidget.MIRROR, BarWidget.HELPER), moved.getValue(BarSection.RIGHT))
    }

    @Test fun parsingDropsUnknownIdsAndAppendsMissingWidgets() {
        val o = BarLayout.parse("gear,bogus,gear;clock,menu")
        assertEquals(listOf(BarWidget.GEAR, BarWidget.MIRROR, BarWidget.HELPER), o.getValue(BarSection.RIGHT))
        assertEquals(listOf(BarWidget.CLOCK), o.getValue(BarSection.CENTER))
        assertEquals(BarLayout.defaultOrder(BarSection.LEFT), o.getValue(BarSection.LEFT))
    }

    @Test fun moveIgnoresOutOfRangeIndices() {
        val d = BarLayout.defaults()
        assertEquals(d, BarLayout.move(d, BarSection.LEFT, 0, 9))
        assertEquals(d, BarLayout.move(d, BarSection.LEFT, 1, 1))
    }
}
