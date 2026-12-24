package dev.omadesk.wm

import org.junit.Assert.assertEquals
import org.junit.Test

class DeskInsetsTest {
    @Test fun zeroInsetsLeaveBoundsUntouched() {
        assertEquals(Box(0, 0, 1920, 1080), DeskInsets.ZERO.usable(Box(0, 0, 1920, 1080)))
        assertEquals(Box(50, 20, 1850, 1000), DeskInsets().usable(Box(50, 20, 1850, 1000)))
    }

    @Test fun navigationBarBottomShrinksUsableArea() {
        val insets = DeskInsets(bottom = 63)
        val usable = insets.usable(Box(0, 0, 1920, 1080))
        assertEquals(Box(0, 0, 1920, 1017), usable)
        assertEquals(1017, usable.height)
        assertEquals(0, insets.centerXShift())
        assertEquals(-31, insets.centerYShift())
        assertEquals(63, insets.offsetY(InsetAlign.END))
    }

    @Test fun statusAndSideBarsShrinkAllEdges() {
        // Landscape phone/desktop with status bar top and navigation bar on the right.
        val insets = DeskInsets(top = 63, right = 78)
        val usable = insets.usable(Box(0, 0, 2400, 1080))
        assertEquals(Box(0, 63, 2322, 1080), usable)
        assertEquals(-39, insets.centerXShift())
        assertEquals(31, insets.centerYShift())
        assertEquals(63, insets.offsetY(InsetAlign.START))
        assertEquals(78, insets.offsetX(InsetAlign.END))
    }

    @Test fun allEdgesRoundTrip() {
        val insets = DeskInsets(left = 10, top = 20, right = 30, bottom = 40)
        assertEquals(Box(10, 20, 290, 260), insets.usable(Box(0, 0, 320, 300)))
        assertEquals(-10, insets.centerXShift())
        assertEquals(-10, insets.centerYShift())
        assertEquals(10, insets.offsetX(InsetAlign.START))
        assertEquals(30, insets.offsetX(InsetAlign.END))
        assertEquals(20, insets.offsetY(InsetAlign.START))
        assertEquals(40, insets.offsetY(InsetAlign.END))
    }

    @Test fun negativeInsetsAreTreatedAsZero() {
        val insets = DeskInsets(left = -5, top = -1, right = -2, bottom = -9)
        assertEquals(Box(0, 0, 100, 50), insets.usable(Box(0, 0, 100, 50)))
        assertEquals(0, insets.centerXShift())
        assertEquals(0, insets.centerYShift())
        assertEquals(DeskInsets.ZERO, insets.sanitized())
    }

    @Test fun oversizedInsetsNeverInvertTheRectangle() {
        val usable = DeskInsets(left = 80, top = 80, right = 80, bottom = 80).usable(Box(0, 0, 100, 100))
        assertEquals(Box(80, 80, 80, 80), usable)
        assertEquals(0, usable.width)
        assertEquals(0, usable.height)
    }
}
