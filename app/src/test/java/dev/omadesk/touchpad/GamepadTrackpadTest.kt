package dev.omadesk.touchpad

import kotlin.math.hypot
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GamepadTrackpadTest {

    private data class Ev(
        val kind: String,
        val i1: Int = 0,
        val i2: Int = 0,
        val f1: Float = 0f,
        val f2: Float = 0f,
    )

    private class RecordingSink : TrackpadSink {
        val events = ArrayList<Ev>()
        override fun move(dx: Int, dy: Int) {
            events.add(Ev("move", i1 = dx, i2 = dy))
        }
        override fun scroll(v: Int, h: Int) {
            events.add(Ev("scroll", i1 = v, i2 = h))
        }
        override fun button(code: Int, down: Boolean) {
            events.add(Ev("button", i1 = code, i2 = if (down) 1 else 0))
        }
        override fun stick(x: Float, y: Float) {
            events.add(Ev("stick", f1 = x, f2 = y))
        }
        override fun haptic(kind: Int) {
            events.add(Ev("haptic", i1 = kind))
        }

        fun moves() = events.filter { it.kind == "move" }
        fun scrolls() = events.filter { it.kind == "scroll" }
        fun buttons() = events.filter { it.kind == "button" }
        fun sticks() = events.filter { it.kind == "stick" }
        fun haptics() = events.filter { it.kind == "haptic" }
    }

    private fun mousePad(sink: RecordingSink): GamepadTrackpad {
        val tp = GamepadTrackpad(sink)
        tp.setBounds(0f, 0f, 400f, 400f)
        tp.acceleration = false
        tp.inertia = false
        tp.applyConfig()
        return tp
    }

    private fun single(
        tp: GamepadTrackpad,
        action: Int,
        x: Float,
        y: Float,
        timeMs: Long,
        major: Float = 0f,
        pointerCount: Int = 1,
        actionIndex: Int = 0,
    ) {
        tp.onTouch(
            action,
            pointerCount,
            actionIndex,
            floatArrayOf(x),
            floatArrayOf(y),
            floatArrayOf(major),
            timeMs,
        )
    }

    private fun two(
        tp: GamepadTrackpad,
        action: Int,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        timeMs: Long,
        actionIndex: Int = 1,
        pointerCount: Int = 2,
    ) {
        tp.onTouch(
            action,
            pointerCount,
            actionIndex,
            floatArrayOf(x0, x1),
            floatArrayOf(y0, y1),
            floatArrayOf(0f, 0f),
            timeMs,
        )
    }

    @Test
    fun singleTapEmitsLeftClickAndClickHaptic() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 80L)

        assertEquals(
            listOf(
                Ev("button", i1 = 272, i2 = 1),
                Ev("button", i1 = 272, i2 = 0),
            ),
            sink.buttons(),
        )
        assertEquals(listOf(Ev("haptic", i1 = GamepadTrackpad.HAPTIC_CLICK)), sink.haptics())
        assertFalse(tp.isDragging)
        assertFalse(tp.needsFrames)
    }

    @Test
    fun dragEmitsMovesOnlyAfterSlopAndNeverTaps() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        single(tp, GamepadTrackpad.MOVE, 105f, 100f, 10L)
        assertTrue("no cursor movement inside slop", sink.moves().isEmpty())

        single(tp, GamepadTrackpad.MOVE, 110f, 100f, 20L)
        assertTrue(sink.moves().isNotEmpty())
        assertEquals(Ev("move", i1 = 16, i2 = 0), sink.moves().last())

        single(tp, GamepadTrackpad.UP, 110f, 100f, 30L)
        assertTrue("drag must not tap", sink.buttons().isEmpty())
        assertTrue(sink.haptics().isEmpty())
    }

    @Test
    fun twoFingerTapEmitsRightClickAndHaptic() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        two(tp, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 10L)
        two(tp, GamepadTrackpad.POINTER_UP, 100f, 100f, 200f, 100f, 80L)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 90L)

        assertEquals(
            listOf(
                Ev("button", i1 = 273, i2 = 1),
                Ev("button", i1 = 273, i2 = 0),
            ),
            sink.buttons(),
        )
        assertEquals(listOf(Ev("haptic", i1 = GamepadTrackpad.HAPTIC_CLICK)), sink.haptics())
        assertTrue(sink.moves().isEmpty())
    }

    @Test
    fun twoFingerScrollEmitsStepsAndLiftingFingerNeverMovesCursorOrClicks() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        two(tp, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 10L)

        two(tp, GamepadTrackpad.MOVE, 100f, 114f, 200f, 114f, 20L)
        two(tp, GamepadTrackpad.MOVE, 100f, 128f, 200f, 128f, 30L)
        two(tp, GamepadTrackpad.MOVE, 100f, 142f, 200f, 142f, 40L)

        assertEquals(
            listOf(
                Ev("scroll", i1 = 1, i2 = 0),
                Ev("scroll", i1 = 1, i2 = 0),
                Ev("scroll", i1 = 1, i2 = 0),
            ),
            sink.scrolls(),
        )
        assertTrue(tp.isScrolling)
        assertEquals(3, sink.haptics().count { it.i1 == GamepadTrackpad.HAPTIC_TICK })

        two(tp, GamepadTrackpad.POINTER_UP, 100f, 142f, 200f, 142f, 50L)
        single(tp, GamepadTrackpad.MOVE, 100f, 220f, 60L)
        single(tp, GamepadTrackpad.UP, 100f, 220f, 70L)

        assertTrue("remaining finger must not move cursor", sink.moves().isEmpty())
        assertEquals(3, sink.scrolls().size)
        assertTrue("no right click after scrolling", sink.buttons().isEmpty())
        assertFalse(tp.isScrolling)
        assertFalse(tp.needsFrames)
    }

    private fun scrollVector(natural: Boolean, dx: Float, dy: Float): List<Ev> {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        tp.naturalScroll = natural
        tp.applyConfig()
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        two(tp, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 10L)
        two(tp, GamepadTrackpad.MOVE, 100f + dx, 100f + dy, 200f + dx, 100f + dy, 30L)
        return sink.scrolls()
    }

    @Test
    fun scrollSignFlipsWithNaturalScrollPolarity() {
        assertEquals(listOf(Ev("scroll", i1 = 2, i2 = 0)), scrollVector(true, 0f, 28f))
        assertEquals(listOf(Ev("scroll", i1 = -2, i2 = 0)), scrollVector(false, 0f, 28f))
        assertEquals(listOf(Ev("scroll", i1 = 0, i2 = -2)), scrollVector(true, 28f, 0f))
        assertEquals(listOf(Ev("scroll", i1 = 0, i2 = 2)), scrollVector(false, 28f, 0f))
    }

    @Test
    fun doubleTapDragHoldsButtonUntilDragLockReleasesOnFrame() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 50L)

        single(tp, GamepadTrackpad.DOWN, 110f, 110f, 100L)
        assertTrue(tp.isDragging)
        assertEquals(Ev("button", i1 = 272, i2 = 1), sink.buttons().last())
        assertEquals(GamepadTrackpad.HAPTIC_SNAP, sink.haptics().last().i1)

        single(tp, GamepadTrackpad.MOVE, 140f, 110f, 120L)
        single(tp, GamepadTrackpad.UP, 140f, 110f, 140L)
        assertTrue(tp.isDragging)
        assertTrue(tp.needsFrames)
        assertEquals(1, sink.buttons().count { it.i2 == 0 && it.i1 == 272 })
        assertEquals(2, sink.buttons().count { it.i2 == 1 && it.i1 == 272 })

        tp.onFrame(399L)
        assertTrue(tp.isDragging)
        assertTrue(tp.needsFrames)
        assertEquals(1, sink.buttons().count { it.i2 == 0 && it.i1 == 272 })

        tp.onFrame(400L)
        assertFalse(tp.isDragging)
        assertFalse(tp.needsFrames)
        assertEquals(
            listOf(
                Ev("button", i1 = 272, i2 = 1),
                Ev("button", i1 = 272, i2 = 0),
                Ev("button", i1 = 272, i2 = 1),
                Ev("button", i1 = 272, i2 = 0),
            ),
            sink.buttons(),
        )
    }

    @Test
    fun shortQuickSecondTapReleasesImmediately() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 50L)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 100L)
        assertTrue(tp.isDragging)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 150L)
        assertFalse(tp.isDragging)
        assertFalse(tp.needsFrames)
        assertEquals(Ev("button", i1 = 272, i2 = 0), sink.buttons().last())
    }

    @Test
    fun retouchInsideDragLockReanchorsWithoutButtonChurnOrJump() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 50L)
        single(tp, GamepadTrackpad.DOWN, 110f, 110f, 100L)
        single(tp, GamepadTrackpad.MOVE, 140f, 110f, 120L)
        single(tp, GamepadTrackpad.UP, 140f, 110f, 140L)
        assertTrue(tp.needsFrames)
        val buttonCount = sink.buttons().size
        val moveCount = sink.moves().size

        single(tp, GamepadTrackpad.DOWN, 300f, 300f, 200L)
        assertTrue(tp.isDragging)
        assertFalse(tp.needsFrames)
        assertEquals("re-touch must not emit button events", buttonCount, sink.buttons().size)
        assertTrue(sink.buttons().last().let { it.i1 == 272 && it.i2 == 1 })

        single(tp, GamepadTrackpad.MOVE, 330f, 300f, 220L)
        assertEquals(Ev("move", i1 = 48, i2 = 0), sink.moves().last())
        assertEquals(moveCount + 1, sink.moves().size)

        single(tp, GamepadTrackpad.UP, 330f, 300f, 240L)
        assertEquals("no extra press/release while continuing", buttonCount, sink.buttons().size)
        assertTrue(tp.isDragging)
        assertTrue(tp.needsFrames)
        tp.onFrame(500L)
        assertFalse(tp.isDragging)
        assertEquals(GamepadTrackpad.BTN_LEFT, sink.buttons().last().i1)
        assertEquals(0, sink.buttons().last().i2)
    }

    @Test
    fun immediateLiftAfterRecatchRearmsDragLock() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 50L)
        single(tp, GamepadTrackpad.DOWN, 110f, 110f, 100L)
        single(tp, GamepadTrackpad.MOVE, 140f, 110f, 120L)
        single(tp, GamepadTrackpad.UP, 140f, 110f, 140L)
        assertTrue(tp.needsFrames)
        val buttonCount = sink.buttons().size

        single(tp, GamepadTrackpad.DOWN, 300f, 300f, 200L)
        single(tp, GamepadTrackpad.UP, 300f, 300f, 220L)
        assertTrue("immediate lift after re-catch must re-arm lock", tp.isDragging)
        assertTrue(tp.needsFrames)
        assertEquals("button must stay held", buttonCount, sink.buttons().size)
        tp.onFrame(480L)
        assertFalse(tp.isDragging)
        assertEquals(Ev("button", i1 = 272, i2 = 0), sink.buttons().last())
    }

    @Test
    fun cancelReleasesHeldButtonAndClearsLocks() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 50L)
        single(tp, GamepadTrackpad.DOWN, 110f, 110f, 100L)
        single(tp, GamepadTrackpad.MOVE, 140f, 110f, 120L)
        single(tp, GamepadTrackpad.UP, 140f, 110f, 140L)
        assertTrue(tp.isDragging)

        single(tp, GamepadTrackpad.CANCEL, 140f, 110f, 150L)
        assertFalse(tp.isDragging)
        assertFalse(tp.needsFrames)
        assertFalse(tp.isInertiaRunning)
        assertEquals(Ev("button", i1 = 272, i2 = 0), sink.buttons().last())
    }

    @Test
    fun fractionalRemaindersAccumulateWithoutDrift() {
        // Cursor: 0.8 px per 1 px move; dropping remainders would emit nothing after slop.
        val sink = RecordingSink()
        val tp = mousePad(sink)
        tp.sensitivityPct = 50
        tp.applyConfig()
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        for (i in 1..15) {
            single(tp, GamepadTrackpad.MOVE, 100f + i, 100f, i * 10L)
        }
        assertEquals(12, sink.moves().sumOf { it.i1 })
        single(tp, GamepadTrackpad.UP, 115f, 100f, 200L)

        // Wheel: 14 px steps with fractional remainder carried across moves.
        val scrollSink = RecordingSink()
        val scrollPad = mousePad(scrollSink)
        single(scrollPad, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        two(scrollPad, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 10L)
        two(scrollPad, GamepadTrackpad.MOVE, 100f, 120f, 200f, 120f, 20L)
        two(scrollPad, GamepadTrackpad.MOVE, 100f, 128f, 200f, 128f, 30L)
        two(scrollPad, GamepadTrackpad.MOVE, 100f, 140f, 200f, 140f, 40L)
        two(scrollPad, GamepadTrackpad.MOVE, 100f, 156f, 200f, 156f, 50L)
        assertEquals(
            listOf(
                Ev("scroll", i1 = 1, i2 = 0),
                Ev("scroll", i1 = 1, i2 = 0),
                Ev("scroll", i1 = 2, i2 = 0),
            ),
            scrollSink.scrolls(),
        )
        assertEquals(4, scrollSink.scrolls().sumOf { it.i1 })
    }

    @Test
    fun directionReversalFlushesWheelRemainderAndCancelClearsIt() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        two(tp, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 10L)
        // +10px leaves +10 remainder (no step yet).
        two(tp, GamepadTrackpad.MOVE, 100f, 110f, 200f, 110f, 20L)
        assertTrue(sink.scrolls().isEmpty())
        // Reverse direction: flush +10 remainder, then -4 and -10 => one -14px step.
        two(tp, GamepadTrackpad.MOVE, 100f, 106f, 200f, 106f, 30L)
        two(tp, GamepadTrackpad.MOVE, 100f, 96f, 200f, 96f, 40L)
        assertEquals(listOf(Ev("scroll", i1 = -1, i2 = 0)), sink.scrolls())

        // Leave a remainder then cancel it; a new gesture must not inherit it.
        val cancelSink = RecordingSink()
        val cancelPad = mousePad(cancelSink)
        single(cancelPad, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        two(cancelPad, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 10L)
        two(cancelPad, GamepadTrackpad.MOVE, 100f, 110f, 200f, 110f, 20L)
        single(cancelPad, GamepadTrackpad.CANCEL, 100f, 110f, 30L)
        single(cancelPad, GamepadTrackpad.DOWN, 100f, 100f, 100L)
        two(cancelPad, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 110L)
        // 8px alone is below a 14px step; stale +10 would have emitted a step.
        two(cancelPad, GamepadTrackpad.MOVE, 100f, 108f, 200f, 108f, 120L)
        assertTrue(cancelSink.scrolls().isEmpty())
        two(cancelPad, GamepadTrackpad.MOVE, 100f, 114f, 200f, 114f, 130L)
        assertEquals(listOf(Ev("scroll", i1 = 1, i2 = 0)), cancelSink.scrolls())
    }

    @Test
    fun bezelAndPalmContactsAreRejectedAndDensityScalesThresholds() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        tp.setBounds(0f, 0f, 200f, 200f)
        single(tp, GamepadTrackpad.DOWN, 2f, 100f, 0L)
        single(tp, GamepadTrackpad.MOVE, 50f, 100f, 10L)
        single(tp, GamepadTrackpad.UP, 50f, 100f, 20L)
        assertTrue("bezel touch rejected", sink.events.isEmpty())

        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 100L, major = 47f)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 110L, major = 47f)
        assertTrue("large palm contact rejected", sink.events.isEmpty())

        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 200L, major = 40f)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 210L, major = 40f)
        assertEquals(2, sink.buttons().size)

        // At density 2 thresholds double: edge 12 px, max contact 92 px, slop 12 px.
        val scaledSink = RecordingSink()
        val scaled = GamepadTrackpad(scaledSink)
        scaled.density = 2f
        scaled.acceleration = false
        scaled.inertia = false
        scaled.applyConfig()
        scaled.setBounds(0f, 0f, 400f, 400f)
        single(scaled, GamepadTrackpad.DOWN, 10f, 100f, 0L)
        single(scaled, GamepadTrackpad.UP, 10f, 100f, 20L)
        assertTrue("scaled bezel rejected", scaledSink.events.isEmpty())
        single(scaled, GamepadTrackpad.DOWN, 100f, 100f, 100L, major = 100f)
        single(scaled, GamepadTrackpad.UP, 100f, 100f, 110L, major = 100f)
        assertTrue("scaled palm rejected", scaledSink.events.isEmpty())
        single(scaled, GamepadTrackpad.DOWN, 100f, 100f, 200L, major = 90f)
        single(scaled, GamepadTrackpad.MOVE, 108f, 100f, 210L, major = 90f)
        assertTrue("movement within scaled slop ignored", scaledSink.moves().isEmpty())
        single(scaled, GamepadTrackpad.UP, 108f, 100f, 220L, major = 90f)
    }

    @Test
    fun rightStickModeShapesVectorAndZerosOnLift() {
        val sink = RecordingSink()
        val tp = GamepadTrackpad(sink)
        tp.setBounds(0f, 0f, 200f, 200f)
        tp.setMode(GamepadTrackpad.MODE_RIGHT_STICK)
        tp.applyConfig()

        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        single(tp, GamepadTrackpad.MOVE, 150f, 100f, 10L)
        val expected = ((0.5f - 0.14f) / (1f - 0.14f)).pow(1.4f)
        assertEquals(expected, sink.sticks().last().f1, 1e-3f)
        assertEquals(expected, tp.stickX, 1e-3f)
        assertEquals(0f, tp.stickY, 1e-4f)

        single(tp, GamepadTrackpad.MOVE, 105f, 100f, 20L)
        assertEquals(0f, tp.stickX, 1e-4f)
        assertEquals(0f, tp.stickY, 1e-4f)

        single(tp, GamepadTrackpad.MOVE, 500f, 500f, 30L)
        assertTrue(hypot(tp.stickX, tp.stickY) <= 1.0001f)
        assertEquals(0.70710678f, tp.stickX, 1e-3f)
        assertEquals(0.70710678f, tp.stickY, 1e-3f)

        single(tp, GamepadTrackpad.UP, 500f, 500f, 40L)
        assertEquals(0f, tp.stickX, 1e-4f)
        assertEquals(0f, tp.stickY, 1e-4f)
        assertEquals(Ev("stick"), sink.sticks().last())

        // Mouse clicks and scroll are suppressed in stick mode.
        sink.events.clear()
        assertFalse(tp.stickTapButtons)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 50L)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 70L)
        assertTrue("stick mode suppresses tap click by default", sink.buttons().isEmpty())
        assertTrue(sink.haptics().isEmpty())
        assertTrue(sink.scrolls().isEmpty())
        assertTrue(sink.moves().isEmpty())
        assertEquals(Ev("stick"), sink.sticks().last())

        // Two-finger scroll is also suppressed in stick mode.
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 80L)
        two(tp, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 90L)
        tp.onTouch(
            GamepadTrackpad.MOVE, 2, 0,
            floatArrayOf(100f, 200f), floatArrayOf(200f, 200f), floatArrayOf(0f, 0f), 100L,
        )
        two(tp, GamepadTrackpad.POINTER_UP, 100f, 200f, 200f, 200f, 110L)
        single(tp, GamepadTrackpad.UP, 100f, 200f, 120L)
        assertTrue(sink.scrolls().isEmpty())
        assertTrue(sink.buttons().isEmpty())
    }

    @Test
    fun inertiaStopsOnNewDownCancelResetAndModeSwitch() {
        fun startInertia(sink: RecordingSink): GamepadTrackpad {
            val tp = mousePad(sink)
            tp.inertia = true
            tp.applyConfig()
            single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
            two(tp, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 10L)
            two(tp, GamepadTrackpad.MOVE, 100f, 240f, 200f, 240f, 30L)
            two(tp, GamepadTrackpad.POINTER_UP, 100f, 240f, 200f, 240f, 30L)
            single(tp, GamepadTrackpad.UP, 100f, 240f, 30L)
            assertTrue(tp.isInertiaRunning)
            return tp
        }

        val newDownSink = RecordingSink()
        val p1 = startInertia(newDownSink)
        val count1 = newDownSink.events.size
        single(p1, GamepadTrackpad.DOWN, 150f, 150f, 40L)
        assertFalse(p1.isInertiaRunning)
        assertFalse(p1.needsFrames)
        p1.onFrame(100L)
        assertEquals(count1, newDownSink.events.size)

        val cancelSink = RecordingSink()
        val p2 = startInertia(cancelSink)
        val count2 = cancelSink.events.size
        single(p2, GamepadTrackpad.CANCEL, 150f, 150f, 40L)
        assertFalse(p2.isInertiaRunning)
        assertFalse(p2.needsFrames)
        p2.onFrame(100L)
        assertEquals(count2, cancelSink.events.size)

        val resetSink = RecordingSink()
        val p3 = startInertia(resetSink)
        val count3 = resetSink.events.size
        p3.reset()
        assertFalse(p3.isInertiaRunning)
        assertFalse(p3.needsFrames)
        p3.onFrame(100L)
        assertEquals(count3, resetSink.events.size)

        val modeSink = RecordingSink()
        val p4 = startInertia(modeSink)
        val scrollsBefore = modeSink.scrolls().size
        p4.setMode(GamepadTrackpad.MODE_STICK)
        assertFalse(p4.isInertiaRunning)
        assertFalse(p4.needsFrames)
        p4.onFrame(100L)
        assertEquals(scrollsBefore, modeSink.scrolls().size)
    }

    @Test
    fun velocityNormalizationClampsLargeFrameDropDt() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        tp.inertia = true
        tp.applyConfig()
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        two(tp, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 10L)
        // 500 ms elapsed but dt is clamped to 50 ms, so 14px still exceeds the inertia threshold.
        two(tp, GamepadTrackpad.MOVE, 100f, 114f, 200f, 114f, 510L)
        two(tp, GamepadTrackpad.POINTER_UP, 100f, 114f, 200f, 114f, 510L)
        single(tp, GamepadTrackpad.UP, 100f, 114f, 510L)
        assertTrue(tp.isInertiaRunning)
    }

    @Test
    fun modeSwitchAndResetReleaseHeldButtonsAndZeroStick() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 50L)
        single(tp, GamepadTrackpad.DOWN, 110f, 110f, 100L)
        single(tp, GamepadTrackpad.MOVE, 140f, 110f, 120L)
        single(tp, GamepadTrackpad.UP, 140f, 110f, 140L)
        assertTrue(tp.isDragging)

        tp.setMode(GamepadTrackpad.MODE_STICK)
        assertFalse(tp.isDragging)
        assertFalse(tp.needsFrames)
        assertEquals(Ev("button", i1 = 272, i2 = 0), sink.buttons().last())

        sink.events.clear()
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 200L)
        single(tp, GamepadTrackpad.MOVE, 160f, 100f, 210L)
        assertFalse(tp.stickX == 0f)
        tp.reset()
        assertEquals(0f, tp.stickX, 1e-4f)
        assertEquals(0f, tp.stickY, 1e-4f)
        assertEquals(Ev("stick"), sink.sticks().last())
    }

    @Test
    fun twoFingerFlickGlidesWithInertiaAndStopsOnFrames() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        tp.inertia = true
        tp.applyConfig()
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        two(tp, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 10L)
        two(tp, GamepadTrackpad.MOVE, 100f, 240f, 200f, 240f, 30L)
        assertEquals(10, sink.scrolls().sumOf { it.i1 })
        two(tp, GamepadTrackpad.POINTER_UP, 100f, 240f, 200f, 240f, 30L)
        single(tp, GamepadTrackpad.UP, 100f, 240f, 30L)
        assertTrue(tp.isInertiaRunning)
        assertTrue(tp.needsFrames)
        assertFalse(tp.isScrolling)

        val beforeFrames = sink.scrolls().size
        tp.onFrame(46L)
        assertTrue(sink.scrolls().size > beforeFrames)
        assertTrue(sink.scrolls().last().i1 > 0)

        var t = 46L
        var guard = 0
        while (tp.isInertiaRunning && guard < 200) {
            t += 16L
            tp.onFrame(t)
            guard++
        }
        assertFalse("inertia must decay to rest", tp.isInertiaRunning)
        assertFalse(tp.needsFrames)
        assertTrue(sink.scrolls().sumOf { it.i1 } > 10)
        assertTrue(sink.haptics().count { it.i1 == GamepadTrackpad.HAPTIC_TICK } >= sink.scrolls().size)
    }

    @Test
    fun stickModeKeepsAnchorAcrossSecondPointerAndResumesAfterLift() {
        val sink = RecordingSink()
        val tp = GamepadTrackpad(sink)
        tp.setBounds(0f, 0f, 400f, 400f)
        tp.setMode(GamepadTrackpad.MODE_STICK)
        tp.applyConfig()

        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        single(tp, GamepadTrackpad.MOVE, 140f, 100f, 10L)
        val first = sink.sticks().last()
        assertTrue("stick deflects", first.f1 > 0f)

        // A second finger on the same zone is ignored while both are down: it must neither
        // re-anchor nor zero the stick.
        two(tp, GamepadTrackpad.POINTER_DOWN, 140f, 100f, 240f, 100f, 20L)
        tp.onTouch(
            GamepadTrackpad.MOVE, 2, -1,
            floatArrayOf(180f, 260f), floatArrayOf(100f, 100f), floatArrayOf(0f, 0f), 30L,
        )
        assertEquals("two-finger move must not re-anchor the stick", first, sink.sticks().last())

        // The surviving finger continues from the original anchor once the other lifts.
        two(tp, GamepadTrackpad.POINTER_UP, 180f, 100f, 260f, 100f, 40L)
        single(tp, GamepadTrackpad.MOVE, 180f, 100f, 50L)
        assertTrue("stick resumes after second pointer lifts", sink.sticks().last().f1 > first.f1)
        single(tp, GamepadTrackpad.UP, 180f, 100f, 60L)
        assertEquals("stick zeroes on final lift", Ev("stick"), sink.sticks().last())
    }

    @Test
    fun nextSingleFingerGestureAfterTwoFingerTapIsClean() {
        val sink = RecordingSink()
        val tp = mousePad(sink)
        single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
        two(tp, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 10L)
        two(tp, GamepadTrackpad.POINTER_UP, 100f, 100f, 200f, 100f, 60L)
        single(tp, GamepadTrackpad.UP, 100f, 100f, 70L)
        assertEquals(
            "two-finger tap is a right click",
            listOf(Ev("button", i1 = 273, i2 = 1), Ev("button", i1 = 273, i2 = 0)),
            sink.buttons(),
        )

        sink.events.clear()
        single(tp, GamepadTrackpad.DOWN, 120f, 120f, 200L)
        single(tp, GamepadTrackpad.UP, 120f, 120f, 260L)
        assertEquals(
            "fresh single tap after a two-finger gesture is a left click",
            listOf(Ev("button", i1 = 272, i2 = 1), Ev("button", i1 = 272, i2 = 0)),
            sink.buttons(),
        )
    }

    @Test
    fun deterministicReplayProducesIdenticalEventStreams() {
        fun run(sink: RecordingSink): GamepadTrackpad {
            val tp = mousePad(sink)
            tp.inertia = true
            tp.applyConfig()
            // Tap.
            single(tp, GamepadTrackpad.DOWN, 100f, 100f, 0L)
            single(tp, GamepadTrackpad.UP, 100f, 100f, 40L)
            // Single-finger drag.
            single(tp, GamepadTrackpad.DOWN, 100f, 100f, 500L)
            single(tp, GamepadTrackpad.MOVE, 130f, 115f, 520L)
            single(tp, GamepadTrackpad.UP, 130f, 115f, 540L)
            // Double-tap drag with lift and re-touch.
            single(tp, GamepadTrackpad.DOWN, 120f, 120f, 600L)
            single(tp, GamepadTrackpad.UP, 120f, 120f, 630L)
            single(tp, GamepadTrackpad.DOWN, 120f, 120f, 680L)
            single(tp, GamepadTrackpad.MOVE, 150f, 120f, 700L)
            single(tp, GamepadTrackpad.UP, 150f, 120f, 720L)
            single(tp, GamepadTrackpad.DOWN, 300f, 300f, 760L)
            single(tp, GamepadTrackpad.MOVE, 320f, 300f, 780L)
            single(tp, GamepadTrackpad.UP, 320f, 300f, 800L)
            tp.onFrame(1000L)
            // Two-finger scroll + inertia.
            single(tp, GamepadTrackpad.DOWN, 100f, 100f, 1500L)
            two(tp, GamepadTrackpad.POINTER_DOWN, 100f, 100f, 200f, 100f, 1500L)
            two(tp, GamepadTrackpad.MOVE, 100f, 200f, 200f, 200f, 1520L)
            two(tp, GamepadTrackpad.POINTER_UP, 100f, 200f, 200f, 200f, 1520L)
            single(tp, GamepadTrackpad.UP, 100f, 200f, 1520L)
            tp.onFrame(1536L)
            tp.onFrame(1552L)
            // Right-stick mode.
            tp.setMode(GamepadTrackpad.MODE_STICK)
            single(tp, GamepadTrackpad.DOWN, 100f, 100f, 2000L)
            single(tp, GamepadTrackpad.MOVE, 160f, 130f, 2010L)
            single(tp, GamepadTrackpad.UP, 160f, 130f, 2020L)
            tp.reset()
            return tp
        }

        val sinkA = RecordingSink()
        val sinkB = RecordingSink()
        run(sinkA)
        run(sinkB)
        assertTrue(sinkA.events.isNotEmpty())
        assertEquals(sinkA.events, sinkB.events)
    }
}
