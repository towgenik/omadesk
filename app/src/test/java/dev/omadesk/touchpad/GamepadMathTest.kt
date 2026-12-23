package dev.omadesk.touchpad

import dev.omadesk.shell.GamepadHid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

class GamepadMathTest {
    private val viewports = listOf(
        560f to 340f,
        640f to 360f,
        800f to 360f,
        840f to 390f,
        869f to 400f, // exact physical device af3c5db2 landscape dp
        960f to 460f,
    )

    @Test
    fun allViewportsPresetsAndCutoutsHaveZeroOverlapAndStayInBounds() {
        val insets = listOf(
            floatArrayOf(0f, 0f, 0f, 0f),
            floatArrayOf(38f, 0f, 0f, 0f), // left punch-hole cutout
            floatArrayOf(0f, 0f, 38f, 0f), // right punch-hole cutout
        )

        for ((w, h) in viewports) {
            for (ins in insets) {
                for (preset in GamepadPreset.entries) {
                    for (swap in listOf(false, true)) {
                        val l = GamepadLayout.compute(
                            width = w,
                            height = h,
                            insetL = ins[0],
                            insetT = ins[1],
                            insetR = ins[2],
                            insetB = ins[3],
                            preset = preset,
                            swapShoulders = swap,
                        )
                        val label = "${w}x$h ins=${ins.toList()} $preset swap=$swap"

                        val rects = listOf(
                            "l2" to l.l2Rect,
                            "l1" to l.l1Rect,
                            "r1" to l.r1Rect,
                            "r2" to l.r2Rect,
                            "l3" to l.l3Rect,
                            "r3" to l.r3Rect,
                            "select" to l.selectRect,
                            "guide" to l.guideRect,
                            "start" to l.startRect,
                            "back" to l.backBtn,
                            "settings" to l.settingsBtn,
                        ) + listOfNotNull(l.centerBay?.let { "bay" to it })

                        val circles = listOf(
                            "ls" to l.leftStick,
                            "rs" to l.rightStick,
                            "dpad" to l.dpad,
                            "face" to l.faceCluster,
                        )

                        // Bounds check
                        for ((name, r) in rects) {
                            assertTrue("$label $name out of bounds: $r",
                                r.l >= l.x0 && r.t >= l.y0 && r.r <= l.x0 + l.w + 0.01f && r.b <= l.y0 + l.h + 0.01f)
                        }
                        for ((name, c) in circles) {
                            assertTrue("$label $name out of bounds: $c",
                                c.cx - c.r >= l.x0 && c.cy - c.r >= l.y0 &&
                                    c.cx + c.r <= l.x0 + l.w + 0.01f && c.cy + c.r <= l.y0 + l.h + 0.01f)
                        }

                        // Pairwise rect-rect overlap check
                        for (i in rects.indices) {
                            for (j in i + 1 until rects.size) {
                                assertFalse("$label rect overlap ${rects[i].first} vs ${rects[j].first}",
                                    rects[i].second.overlaps(rects[j].second))
                            }
                        }
                        // Pairwise circle-circle overlap check
                        for (i in circles.indices) {
                            for (j in i + 1 until circles.size) {
                                assertFalse("$label circle overlap ${circles[i].first} vs ${circles[j].first}",
                                    circles[i].second.overlaps(circles[j].second))
                            }
                        }
                        // Pairwise circle-rect overlap check
                        for ((cn, c) in circles) {
                            for ((rn, r) in rects) {
                                assertFalse("$label circle-rect overlap $cn vs $rn", c.overlaps(r))
                            }
                        }
                        // Bay toggle sits inside the bay in its top-right corner.
                        val bay = l.centerBay
                        val toggle = l.bayToggleRect
                        assertNotNull("$label expected center bay", bay)
                        assertNotNull("$label expected bay toggle", toggle)
                        bay!!
                        toggle!!
                        assertTrue("$label toggle out of bay: $toggle in $bay",
                            toggle.l >= bay.l && toggle.t >= bay.t && toggle.r <= bay.r && toggle.b <= bay.b)
                    }
                }
            }
        }
    }

    @Test
    fun gamepadPresetOrderAndOrdinalsArePinned() {
        assertEquals(
            listOf(GamepadPreset.XBOX, GamepadPreset.RETRO, GamepadPreset.DUAL_STICK),
            GamepadPreset.entries,
        )
        assertEquals(listOf(0, 1, 2), GamepadPreset.entries.map { it.ordinal })
        assertEquals(listOf("XBX", "PS", "FPS"), GamepadPreset.entries.map { it.shortLabel })
        assertEquals(
            listOf("Modern (Xbox)", "Retro (D-Pad Top)", "Dual-Stick"),
            GamepadPreset.entries.map { it.displayName },
        )
    }

    @Test
    fun controlRowHasSevenOrderedButtonsExactWidthsGapsAndCentering() {
        val spec = listOf(
            "l3" to 0.09f,
            "back" to 0.14f,
            "settings" to 0.115f,
            "select" to 0.09f,
            "guide" to 0.09f,
            "start" to 0.09f,
            "r3" to 0.09f,
        )
        val insets = listOf(
            floatArrayOf(0f, 0f, 0f, 0f),
            floatArrayOf(38f, 0f, 0f, 0f),
            floatArrayOf(0f, 0f, 38f, 0f),
        )
        for ((w, h) in viewports) {
            for (ins in insets) {
                for (preset in GamepadPreset.entries) {
                    for (swap in listOf(false, true)) {
                        val l = GamepadLayout.compute(
                            width = w, height = h,
                            insetL = ins[0], insetR = ins[2],
                            preset = preset, swapShoulders = swap,
                        )
                        val label = "${w}x$h ins=${ins.toList()} $preset swap=$swap"
                        val s = l.s
                        val rowTop = l.y0 + 0.40f * s
                        val rowBottom = rowTop + 0.10f * s
                        val gap = 0.028f * s
                        val rowLeft = l.x0 + (l.w - 0.873f * s) * 0.5f
                        val rowRight = rowLeft + 0.873f * s

                        val rects = listOf(
                            l.l3Rect, l.backBtn, l.settingsBtn, l.selectRect,
                            l.guideRect, l.startRect, l.r3Rect,
                        )
                        var x = rowLeft
                        for (i in spec.indices) {
                            val (name, frac) = spec[i]
                            val r = rects[i]
                            assertEquals("$label $name left", x, r.l, 1e-2f)
                            assertEquals("$label $name width", frac * s, r.w, 1e-2f)
                            assertEquals("$label $name top", rowTop, r.t, 1e-3f)
                            assertEquals("$label $name bottom", rowBottom, r.b, 1e-3f)
                            x += frac * s
                            if (i < spec.size - 1) {
                                assertEquals("$label gap after $name", gap, rects[i + 1].l - r.r, 1e-2f)
                                x += gap
                            }
                        }
                        assertEquals("$label row width", 0.873f * s, x - rowLeft, 1e-2f)
                        assertEquals("$label centered left margin", rowLeft - l.x0, l.x0 + l.w - rowRight, 1e-2f)
                        assertEquals("$label row center", l.x0 + l.w * 0.5f, (rects.first().l + rects.last().r) * 0.5f, 1e-2f)

                        // Row sits directly under the top-center bay with the .025s gap.
                        val bay = l.centerBay
                        assertNotNull("$label expected bay", bay)
                        bay!!
                        assertEquals("$label bay->row gap", 0.025f * s, rowTop - bay.b, 1e-3f)
                        assertTrue("$label row below bay", rowTop > bay.b)

                        // Row clears the secondary wing circles vertically (>= .035s at h_s = 1).
                        val secXs = listOf(l.x0 + 0.72f * s, l.x0 + l.w - 0.72f * s)
                        val circles = listOf(l.leftStick, l.rightStick, l.dpad, l.faceCluster)
                        for (cx in secXs) {
                            val sec = circles.firstOrNull { kotlin.math.abs(it.cx - cx) <= 1e-3f }
                            assertNotNull("$label missing secondary circle at x=$cx", sec)
                            sec!!
                            val gapY = (sec.cy - sec.r) - rowBottom
                            assertTrue("$label row overlaps secondary circle vertically: gap=$gapY", gapY >= 0.035f * s - 1e-3f)
                        }

                        // Row clears both primary wing circles horizontally (>= .0735s at 1.95 aspect).
                        val priXs = listOf(l.x0 + 0.25f * s, l.x0 + l.w - 0.25f * s)
                        for (cx in priXs) {
                            val pri = circles.firstOrNull { kotlin.math.abs(it.cx - cx) <= 1e-3f }
                            assertNotNull("$label missing primary circle at x=$cx", pri)
                            pri!!
                            val r = pri.r
                            if (cx < l.x0 + l.w * 0.5f) {
                                assertTrue("$label row overlaps left primary", pri.cx + r <= l.l3Rect.l + 1e-3f)
                                assertTrue("$label primary/row gap", l.l3Rect.l - (pri.cx + r) >= 0.0735f * s - 1e-2f)
                            } else {
                                assertTrue("$label row overlaps right primary", pri.cx - r >= l.r3Rect.r - 1e-3f)
                                assertTrue("$label primary/row gap", (pri.cx - r) - l.r3Rect.r >= 0.0735f * s - 1e-2f)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun controlRowHitPadsStayClearOfShouldersBayAndWings() {
        val topPad = 3f
        val rowPad = 5f
        val shoulderPad = 6f
        val insets = listOf(
            floatArrayOf(0f, 0f, 0f, 0f),
            floatArrayOf(38f, 0f, 0f, 0f),
            floatArrayOf(0f, 0f, 38f, 0f),
        )
        fun Rect2.expanded(p: Float) = Rect2(l - p, t - p, r + p, b + p)
        fun circleClearOfRect(c: Circle2, extraR: Float, r: Rect2): Boolean {
            val nx = c.cx.coerceIn(r.l, r.r)
            val ny = c.cy.coerceIn(r.t, r.b)
            return hypot(c.cx - nx, c.cy - ny) >= c.r + extraR - 1e-2f
        }

        for ((w, h) in viewports) {
            for (ins in insets) {
                for (preset in GamepadPreset.entries) {
                    for (swap in listOf(false, true)) {
                        val l = GamepadLayout.compute(
                            width = w, height = h,
                            insetL = ins[0], insetR = ins[2],
                            preset = preset, swapShoulders = swap,
                        )
                        val label = "${w}x$h ins=${ins.toList()} $preset swap=$swap"
                        val rowButtons = listOf(
                            "l3" to l.l3Rect,
                            "back" to l.backBtn,
                            "settings" to l.settingsBtn,
                            "select" to l.selectRect,
                            "guide" to l.guideRect,
                            "start" to l.startRect,
                            "r3" to l.r3Rect,
                        )
                        val hits = rowButtons.map { (name, r) ->
                            name to r.expanded(if (name == "back" || name == "settings") topPad else rowPad)
                        }
                        val shoulders = listOf(
                            "l1" to l.l1Rect.expanded(shoulderPad),
                            "l2" to l.l2Rect.expanded(shoulderPad),
                            "r1" to l.r1Rect.expanded(shoulderPad),
                            "r2" to l.r2Rect.expanded(shoulderPad),
                        )
                        val bay = l.centerBay
                        assertNotNull("$label expected bay", bay)
                        bay!!

                        for ((name, hit) in hits) {
                            for ((sn, sh) in shoulders) {
                                assertFalse("$label $name hit overlaps $sn hit", hit.overlaps(sh))
                            }
                            assertFalse("$label $name hit overlaps bay", hit.overlaps(bay))
                            assertTrue("$label $name hit not below bay", hit.t >= bay.b - 1e-3f)
                        }
                        // Bay itself stays clear of shoulder hit pads and wing hit circles.
                        for ((sn, sh) in shoulders) {
                            assertFalse("$label bay overlaps $sn hit", bay.overlaps(sh))
                        }
                        for ((cn, c) in listOf(
                            "ls" to l.leftStick,
                            "rs" to l.rightStick,
                            "dpad" to l.dpad,
                            "face" to l.faceCluster,
                        )) {
                            assertTrue("$label bay overlaps $cn hit", circleClearOfRect(c, l.capturePad, bay))
                        }
                        // Primary wing circles sit horizontally clear of the row hit pads.
                        val circles = listOf(l.leftStick, l.rightStick, l.dpad, l.faceCluster)
                        for (cx in listOf(l.x0 + 0.25f * l.s, l.x0 + l.w - 0.25f * l.s)) {
                            val pri = circles.firstOrNull { kotlin.math.abs(it.cx - cx) <= 1e-3f } ?: continue
                            if (cx < l.x0 + l.w * 0.5f) {
                                assertTrue("$label l3 hit overlaps left primary wing", circleClearOfRect(pri, l.capturePad, hits.first().second))
                            } else {
                                assertTrue("$label r3 hit overlaps right primary wing", circleClearOfRect(pri, l.capturePad, hits.last().second))
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun analogTrackpadSelectionHelpersMapModes() {
        assertFalse(analogTrackpadReplacesLeft(0))
        assertTrue(analogTrackpadReplacesLeft(1))
        assertFalse(analogTrackpadReplacesLeft(2))
        assertTrue(analogTrackpadReplacesLeft(3))

        assertFalse(analogTrackpadReplacesRight(0))
        assertFalse(analogTrackpadReplacesRight(1))
        assertTrue(analogTrackpadReplacesRight(2))
        assertTrue(analogTrackpadReplacesRight(3))

        for ((mode, left, right) in listOf(
            Triple(0, false, false),
            Triple(1, true, false),
            Triple(2, false, true),
            Triple(3, true, true),
        )) {
            val l = GamepadLayout.compute(869f, 400f, analogTrackpad = mode)
            assertEquals("mode=$mode layout mode", mode, l.analogTrackpad)
            assertEquals("mode=$mode left presence", left, l.leftTrackpadRect != null)
            assertEquals("mode=$mode right presence", right, l.rightTrackpadRect != null)
        }
    }

    @Test
    fun analogTrackpadMatrixIsCenteredSizedAndInBounds() {
        val insets = listOf(
            floatArrayOf(0f, 0f, 0f, 0f),
            floatArrayOf(38f, 0f, 0f, 0f),
            floatArrayOf(0f, 0f, 38f, 0f),
        )
        for ((w, h) in viewports) {
            for (ins in insets) {
                for (preset in GamepadPreset.entries) {
                    for (swap in listOf(false, true)) {
                        for (mode in 0..3) {
                            val l = GamepadLayout.compute(
                                width = w, height = h,
                                insetL = ins[0], insetT = ins[1], insetR = ins[2], insetB = ins[3],
                                preset = preset, swapShoulders = swap, analogTrackpad = mode,
                            )
                            val label = "${w}x$h ins=${ins.toList()} $preset swap=$swap mode=$mode"
                            val left = l.leftTrackpadRect
                            val right = l.rightTrackpadRect
                            assertEquals("$label left null iff off", analogTrackpadReplacesLeft(mode), left != null)
                            assertEquals("$label right null iff off", analogTrackpadReplacesRight(mode), right != null)

                            fun checkTrackpad(name: String, rect: Rect2, stick: Circle2) {
                                assertEquals("$label $name center x", stick.cx, rect.cx, 1e-4f)
                                assertEquals("$label $name center y", stick.cy, rect.cy, 1e-4f)
                                assertEquals("$label $name width", ANALOG_TRACKPAD_W_FRAC * l.s, rect.w, 1e-4f)
                                assertEquals("$label $name height", ANALOG_TRACKPAD_H_FRAC * l.s, rect.h, 1e-4f)
                                assertEquals("$label $name aspect", ANALOG_TRACKPAD_W_FRAC / ANALOG_TRACKPAD_H_FRAC, rect.w / rect.h, 1e-4f)
                                assertTrue("$label $name positive size", rect.w > 0f && rect.h > 0f)
                                assertTrue(
                                    "$label $name out of bounds: $rect in ${l.x0},${l.y0},${l.x0 + l.w},${l.y0 + l.h}",
                                    rect.l >= l.x0 - 1e-3f && rect.t >= l.y0 - 1e-3f &&
                                        rect.r <= l.x0 + l.w + 1e-3f && rect.b <= l.y0 + l.h + 1e-3f,
                                )
                            }
                            if (left != null) checkTrackpad("left", left, l.leftStick)
                            if (right != null) checkTrackpad("right", right, l.rightStick)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun analogTrackpadsNeverOverlapOtherControlsOrEachOther() {
        val insets = listOf(
            floatArrayOf(0f, 0f, 0f, 0f),
            floatArrayOf(38f, 0f, 0f, 0f),
            floatArrayOf(0f, 0f, 38f, 0f),
        )
        for ((w, h) in viewports) {
            for (ins in insets) {
                for (preset in GamepadPreset.entries) {
                    for (swap in listOf(false, true)) {
                        for (mode in 0..3) {
                            val l = GamepadLayout.compute(
                                width = w, height = h,
                                insetL = ins[0], insetT = ins[1], insetR = ins[2], insetB = ins[3],
                                preset = preset, swapShoulders = swap, analogTrackpad = mode,
                            )
                            val label = "${w}x$h ins=${ins.toList()} $preset swap=$swap mode=$mode"
                            val rects = listOf(
                                "l2" to l.l2Rect,
                                "l1" to l.l1Rect,
                                "r1" to l.r1Rect,
                                "r2" to l.r2Rect,
                                "l3" to l.l3Rect,
                                "r3" to l.r3Rect,
                                "select" to l.selectRect,
                                "guide" to l.guideRect,
                                "start" to l.startRect,
                                "back" to l.backBtn,
                                "settings" to l.settingsBtn,
                            ) + listOfNotNull(l.centerBay?.let { "bay" to it })
                            val circles = listOf(
                                "ls" to l.leftStick,
                                "rs" to l.rightStick,
                                "dpad" to l.dpad,
                                "face" to l.faceCluster,
                            )
                            l.leftTrackpadRect?.let { tp ->
                                for ((name, r) in rects) {
                                    assertFalse("$label left trackpad overlaps $name", tp.overlaps(r))
                                }
                                for ((name, c) in circles) {
                                    if (name == "ls") continue // replaced stick circle is not drawn
                                    assertFalse("$label left trackpad overlaps $name", c.overlaps(tp))
                                }
                            }
                            l.rightTrackpadRect?.let { tp ->
                                for ((name, r) in rects) {
                                    assertFalse("$label right trackpad overlaps $name", tp.overlaps(r))
                                }
                                for ((name, c) in circles) {
                                    if (name == "rs") continue // replaced stick circle is not drawn
                                    assertFalse("$label right trackpad overlaps $name", c.overlaps(tp))
                                }
                            }
                            if (l.leftTrackpadRect != null && l.rightTrackpadRect != null) {
                                assertFalse("$label left/right trackpads overlap", l.leftTrackpadRect!!.overlaps(l.rightTrackpadRect!!))
                            }
                            // Other controls keep their existing pairwise separation.
                            for (i in circles.indices) {
                                for (j in i + 1 until circles.size) {
                                    if (circles[i].first == "ls" && l.leftTrackpadRect != null) continue
                                    if (circles[i].first == "rs" && l.rightTrackpadRect != null) continue
                                    if (circles[j].first == "ls" && l.leftTrackpadRect != null) continue
                                    if (circles[j].first == "rs" && l.rightTrackpadRect != null) continue
                                    assertFalse("$label circle overlap ${circles[i].first}/${circles[j].first}",
                                        circles[i].second.overlaps(circles[j].second))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun bayAndToggleVisibilityMatrix() {
        val sampleViewports = listOf(560f to 340f, 869f to 400f, 960f to 460f)
        for ((w, h) in sampleViewports) {
            for (trackpad in listOf(false, true)) {
                for (padButton in listOf(false, true)) {
                    val l = GamepadLayout.compute(
                        w, h,
                        trackpadEnabled = trackpad,
                        padButton = padButton,
                    )
                    val label = "${w}x$h trackpad=$trackpad padButton=$padButton"
                    if (!trackpad && !padButton) {
                        assertNull("$label bay must be absent", l.centerBay)
                        assertNull("$label toggle must be absent", l.bayToggleRect)
                    } else {
                        val bay = l.centerBay
                        assertNotNull("$label bay expected", bay)
                        bay!!
                        val s = l.s
                        assertEquals("$label bay top-center left", l.x0 + 0.585f * s, bay.l, 1e-3f)
                        assertEquals("$label bay top-center right", l.x0 + l.w - 0.585f * s, bay.r, 1e-3f)
                        assertEquals("$label bay top-center top", l.y0 + 0.04f * s, bay.t, 1e-3f)
                        assertEquals("$label bay top-center bottom", l.y0 + 0.375f * s, bay.b, 1e-3f)
                        assertEquals("$label bay centered x", l.x0 + l.w * 0.5f, bay.cx, 1e-3f)
                        assertTrue("$label bay above control row", bay.b < l.l3Rect.t)
                        if (padButton) {
                            val tog = l.bayToggleRect
                            assertNotNull("$label toggle expected", tog)
                            tog!!
                            assertTrue("$label toggle inside bay",
                                tog.l >= bay.l && tog.t >= bay.t && tog.r <= bay.r && tog.b <= bay.b)
                            assertEquals("$label toggle top-right x", bay.r - 0.015f * l.s, tog.r, 1e-3f)
                            assertEquals("$label toggle top-right y", bay.t + 0.015f * l.s, tog.t, 1e-3f)
                            assertTrue("$label toggle positive size", tog.w > 0f && tog.h > 0f)
                        } else {
                            assertNull("$label toggle off", l.bayToggleRect)
                        }
                    }
                    if (trackpad && padButton) {
                        val def = GamepadLayout.compute(w, h)
                        assertEquals("$label default bay", l.centerBay, def.centerBay)
                        assertEquals("$label default toggle", l.bayToggleRect, def.bayToggleRect)
                    }
                }
            }
        }
        // Bay is never present when both controls are disabled, even in the smallest viewport.
        val none = GamepadLayout.compute(560f, 340f, trackpadEnabled = false, padButton = false)
        assertNull(none.centerBay)
        assertNull(none.bayToggleRect)
    }

    @Test
    fun newLayoutAtDeviceViewportEnlargesTrackpadsDpadAndMovesBayTopCenter() {
        assertEquals(0.48f, ANALOG_TRACKPAD_W_FRAC, 0f)
        assertEquals(0.39f, ANALOG_TRACKPAD_H_FRAC, 0f)
        for (preset in GamepadPreset.entries) {
            val l = GamepadLayout.compute(869f, 400f, preset = preset, analogTrackpad = 3)
            val label = "$preset"
            val s = l.s
            assertEquals("$label s", 400f, s, 1e-2f)

            // Larger equal-radius primary/secondary circles.
            val circles = listOf(
                "ls" to l.leftStick, "rs" to l.rightStick,
                "dpad" to l.dpad, "face" to l.faceCluster,
            )
            for ((name, c) in circles) {
                assertEquals("$label $name radius", 0.215f * s, c.r, 1e-3f)
            }
            assertEquals("$label dpad diameter", 0.43f * s, l.dpad.r * 2f, 1e-3f)
            val xs = circles.map { it.second.cx }.sorted()
            val expectedXs = listOf(l.x0 + 0.25f * s, l.x0 + 0.72f * s, l.x0 + l.w - 0.72f * s, l.x0 + l.w - 0.25f * s)
            for (i in expectedXs.indices) assertEquals("$label circle cx[$i]", expectedXs[i], xs[i], 1e-2f)
            val ySec = l.y0 + l.h - 0.035f * s - 0.215f * s
            val yPri = maxOf(l.y0 + 0.50f * s, ySec - 0.30f * s)
            assertEquals("$label ySec", l.y0 + 0.75f * s, ySec, 1e-3f)
            assertEquals("$label yPri", l.y0 + 0.50f * s, yPri, 1e-3f)
            val ys = circles.map { it.second.cy }.sorted()
            assertEquals("$label pri cy low", yPri, ys[0], 1e-3f)
            assertEquals("$label pri cy high", yPri, ys[1], 1e-3f)
            assertEquals("$label sec cy low", ySec, ys[2], 1e-3f)
            assertEquals("$label sec cy high", ySec, ys[3], 1e-3f)

            // Both analog trackpads are equal and strictly larger than the old minimums.
            val left = l.leftTrackpadRect
            val right = l.rightTrackpadRect
            assertNotNull("$label left trackpad", left)
            assertNotNull("$label right trackpad", right)
            left!!
            right!!
            assertTrue("$label left trackpad >= .47s x .38s", left.w >= 0.47f * s && left.h >= 0.38f * s)
            assertTrue("$label right trackpad >= .47s x .38s", right.w >= 0.47f * s && right.h >= 0.38f * s)
            assertEquals("$label trackpad width", 0.48f * s, left.w, 1e-3f)
            assertEquals("$label trackpad height", 0.39f * s, left.h, 1e-3f)
            assertEquals("$label trackpads equal width", left.w, right.w, 1e-3f)
            assertEquals("$label trackpads equal height", left.h, right.h, 1e-3f)
            assertEquals("$label left trackpad centered x", l.leftStick.cx, left.cx, 1e-3f)
            assertEquals("$label left trackpad centered y", l.leftStick.cy, left.cy, 1e-3f)
            assertEquals("$label right trackpad centered x", l.rightStick.cx, right.cx, 1e-3f)
            assertEquals("$label right trackpad centered y", l.rightStick.cy, right.cy, 1e-3f)

            // Top-center bay sits above the play row and is horizontally centered.
            val bay = l.centerBay
            assertNotNull("$label bay", bay)
            bay!!
            assertEquals("$label bay top", l.y0 + 0.04f * s, bay.t, 1e-3f)
            assertEquals("$label bay bottom", l.y0 + 0.375f * s, bay.b, 1e-3f)
            assertEquals("$label bay centered", l.x0 + l.w * 0.5f, bay.cx, 1e-3f)
            assertEquals("$label bay width", l.w - 1.17f * s, bay.w, 1e-3f)
            assertTrue("$label bay above row", bay.b < l.backBtn.t)

            // All seven control-row buttons are present in the single compact row.
            val row = listOf(
                l.l3Rect, l.backBtn, l.settingsBtn, l.selectRect,
                l.guideRect, l.startRect, l.r3Rect,
            )
            for (r in row) {
                assertEquals("$label row top", l.y0 + 0.40f * s, r.t, 1e-3f)
                assertEquals("$label row bottom", l.y0 + 0.50f * s, r.b, 1e-3f)
            }
            assertEquals("$label row width", 0.873f * s, row.last().r - row.first().l, 1e-2f)
            for (i in 0 until row.size - 1) {
                assertTrue("$label row ordered $i", row[i].r < row[i + 1].l)
                assertEquals("$label row gap $i", 0.028f * s, row[i + 1].l - row[i].r, 1e-2f)
            }
            // Physical 2400x1080 pixel expectations at s = 1080.
            val px = GamepadLayout.compute(2400f, 1080f, preset = preset, analogTrackpad = 3)
            assertEquals("$label px s", 1080f, px.s, 1e-2f)
            assertEquals("$label px trackpad width", 518.4f, px.leftTrackpadRect!!.w, 0.2f)
            assertEquals("$label px trackpad height", 421.2f, px.leftTrackpadRect!!.h, 0.2f)
            assertEquals("$label px right trackpad equal", px.leftTrackpadRect!!.w, px.rightTrackpadRect!!.w, 0.01f)
            assertEquals("$label px dpad diameter", 464.4f, px.dpad.r * 2f, 0.2f)
            assertEquals("$label px row width", 942.84f, px.r3Rect.r - px.l3Rect.l, 0.5f)
            assertEquals("$label px row height", 108f, px.l3Rect.h, 0.1f)
            assertEquals("$label px bay width", 1136.4f, px.centerBay!!.w, 0.5f)
            assertEquals("$label px bay height", 361.8f, px.centerBay!!.h, 0.5f)
        }
        // Center trackpad off hides only the bay: every other control keeps its exact geometry.
        val bayOn = GamepadLayout.compute(869f, 400f, trackpadEnabled = true, padButton = false, analogTrackpad = 3)
        val bayOff = GamepadLayout.compute(869f, 400f, trackpadEnabled = false, padButton = false, analogTrackpad = 3)
        assertNotNull("bay on", bayOn.centerBay)
        assertNull("bay off", bayOff.centerBay)
        assertEquals("no-reflow left trackpad", bayOn.leftTrackpadRect, bayOff.leftTrackpadRect)
        assertEquals("no-reflow right trackpad", bayOn.rightTrackpadRect, bayOff.rightTrackpadRect)
        assertEquals("no-reflow left stick", bayOn.leftStick, bayOff.leftStick)
        assertEquals("no-reflow right stick", bayOn.rightStick, bayOff.rightStick)
        assertEquals("no-reflow dpad", bayOn.dpad, bayOff.dpad)
        assertEquals("no-reflow face cluster", bayOn.faceCluster, bayOff.faceCluster)
        // Bay off reflows only the meta/click row: the five meta buttons reclaim the top-center
        // band and L3/R3 tuck above the primary wings.
        assertNotEquals("bay-off back button moves", bayOn.backBtn, bayOff.backBtn)
        assertNotEquals("bay-off l3 moves", bayOn.l3Rect, bayOff.l3Rect)
        assertNotEquals("bay-off r3 moves", bayOn.r3Rect, bayOff.r3Rect)
        assertEquals("bay-off meta row center x", bayOff.x0 + bayOff.w * 0.5f,
            (bayOff.backBtn.l + bayOff.startRect.r) * 0.5f, 1e-2f)
        assertEquals("bay-off meta row center y", bayOff.y0 + 0.215f * bayOff.s, bayOff.backBtn.cy, 1e-3f)
        assertEquals("bay-off l3 center x", bayOff.x0 + 0.29f * bayOff.w, bayOff.l3Rect.cx, 1e-3f)
        assertEquals("bay-off r3 center x", bayOff.x0 + 0.71f * bayOff.w, bayOff.r3Rect.cx, 1e-3f)
        assertEquals("bay-off l3 center y", bayOff.y0 + 0.30f * bayOff.s, bayOff.l3Rect.cy, 1e-3f)
        val shouldersOn = listOf(bayOn.l2Rect, bayOn.l1Rect, bayOn.r1Rect, bayOn.r2Rect)
        val shouldersOff = listOf(bayOff.l2Rect, bayOff.l1Rect, bayOff.r1Rect, bayOff.r2Rect)
        assertEquals("no-reflow shoulders", shouldersOn, shouldersOff)
    }

    // ---- Bay-off control reflow & multi-pointer hit mapping ----------------------------------

    private fun hit(
        l: GamepadLayout,
        x: Float,
        y: Float,
        miniPadEnabled: Boolean = true,
        held: IntArray = IntArray(GamepadRole.COUNT),
        topPad: Float = 3f,
        shoulderPad: Float = 6f,
        buttonPad: Float = 5f,
    ): Int = hitTestGamepadRole(
        l = l,
        dpad = dpadGeometry(l.dpad),
        x = x,
        y = y,
        miniPadEnabled = miniPadEnabled,
        held = held,
        topPad = topPad,
        shoulderPad = shoulderPad,
        buttonPad = buttonPad,
    )

    private fun heldRoles(vararg roles: Int): IntArray =
        IntArray(GamepadRole.COUNT).also { a -> for (r in roles) a[r]++ }

    @Test
    fun bayOffLayoutReclaimsTopCenterAndSeparatesEveryControl() {
        val insets = listOf(
            floatArrayOf(0f, 0f, 0f, 0f),
            floatArrayOf(38f, 0f, 0f, 0f),
            floatArrayOf(0f, 0f, 38f, 0f),
        )
        fun rectCircleGap(r: Rect2, c: Circle2): Float {
            val nx = c.cx.coerceIn(r.l, r.r)
            val ny = c.cy.coerceIn(r.t, r.b)
            return hypot(c.cx - nx, c.cy - ny) - c.r
        }
        for ((w, h) in viewports) {
            for (ins in insets) {
                for (preset in GamepadPreset.entries) {
                    for (swap in listOf(false, true)) {
                        for (analog in 0..3) {
                            val l = GamepadLayout.compute(
                                width = w, height = h,
                                insetL = ins[0], insetT = ins[1], insetR = ins[2], insetB = ins[3],
                                preset = preset, swapShoulders = swap,
                                trackpadEnabled = false, padButton = false,
                                analogTrackpad = analog,
                            )
                            val label = "${w}x$h ins=${ins.toList()} $preset swap=$swap analog=$analog"
                            assertNull("$label bay hidden", l.centerBay)
                            assertNull("$label toggle hidden", l.bayToggleRect)
                            val s = l.s

                            // Five meta buttons: centered top band, exact widths and gaps.
                            val metaSpec = listOf(
                                l.backBtn to 0.14f,
                                l.settingsBtn to 0.115f,
                                l.selectRect to 0.09f,
                                l.guideRect to 0.09f,
                                l.startRect to 0.09f,
                            )
                            val gap = 0.028f * s
                            val metaTop = l.y0 + 0.165f * s
                            val metaBottom = l.y0 + 0.265f * s
                            val metaWidth = 0.637f * s
                            assertEquals("$label meta row left", l.x0 + (l.w - metaWidth) * 0.5f, l.backBtn.l, 1e-2f)
                            var mx = l.backBtn.l
                            for ((i, entry) in metaSpec.withIndex()) {
                                val (r, frac) = entry
                                assertEquals("$label meta[$i] left", mx, r.l, 1e-2f)
                                assertEquals("$label meta[$i] width", frac * s, r.w, 1e-2f)
                                assertEquals("$label meta[$i] top", metaTop, r.t, 1e-3f)
                                assertEquals("$label meta[$i] bottom", metaBottom, r.b, 1e-3f)
                                mx += frac * s + gap
                            }
                            assertEquals("$label meta row centered", l.x0 + l.w * 0.5f,
                                (l.backBtn.l + l.startRect.r) * 0.5f, 1e-2f)
                            assertTrue("$label meta row inside legacy bay x", l.backBtn.l >= l.x0 + 0.585f * s - 1e-2f)
                            assertTrue("$label meta row inside legacy bay x right", l.startRect.r <= l.x0 + l.w - 0.585f * s + 1e-2f)
                            assertTrue("$label meta row clears left shoulder band",
                                l.backBtn.l - maxOf(l.l1Rect.r, l.l2Rect.r) >= 0.09f * s - 1e-2f)
                            assertTrue("$label meta row clears right shoulder band",
                                minOf(l.r1Rect.l, l.r2Rect.l) - l.startRect.r >= 0.09f * s - 1e-2f)

                            // L3/R3 sit in the open field at 29% / 71% width, y center 0.30s,
                            // clear of shoulders, the meta row and the primary wing circles.
                            for ((name, r, cx) in listOf(
                                Triple("l3", l.l3Rect, l.x0 + 0.29f * l.w),
                                Triple("r3", l.r3Rect, l.x0 + 0.71f * l.w),
                            )) {
                                assertEquals("$label $name center x", cx, r.cx, 1e-3f)
                                assertEquals("$label $name center y", l.y0 + 0.30f * s, r.cy, 1e-3f)
                                assertEquals("$label $name width", 0.10f * s, r.w, 1e-3f)
                                assertEquals("$label $name height", 0.10f * s, r.h, 1e-3f)
                                assertEquals("$label $name top", l.y0 + 0.25f * s, r.t, 1e-3f)
                                assertEquals("$label $name bottom", l.y0 + 0.35f * s, r.b, 1e-3f)
                                for ((pn, primary) in listOf(
                                    "ls" to l.leftStick, "dpad" to l.dpad,
                                    "rs" to l.rightStick, "face" to l.faceCluster,
                                )) {
                                    val gap = rectCircleGap(r, primary)
                                    assertTrue("$label $name/$pn wing gap $gap", gap >= 0.035f * s - 1e-2f)
                                }
                                for ((sn, sh) in listOf(
                                    "l2" to l.l2Rect, "l1" to l.l1Rect,
                                    "r1" to l.r1Rect, "r2" to l.r2Rect,
                                )) {
                                    assertTrue("$label $name/$sn shoulder gap", r.t - sh.b >= 0.04f * s - 1e-2f)
                                }
                                assertTrue("$label $name clears meta row",
                                    r.r <= l.backBtn.l + 1e-3f || r.l >= l.startRect.r - 1e-3f)
                            }

                            // Every rect and circle stays in bounds and pairwise separated.
                            val rects = listOf(
                                "l2" to l.l2Rect, "l1" to l.l1Rect, "r1" to l.r1Rect, "r2" to l.r2Rect,
                                "l3" to l.l3Rect, "r3" to l.r3Rect,
                                "back" to l.backBtn, "settings" to l.settingsBtn,
                                "select" to l.selectRect, "guide" to l.guideRect, "start" to l.startRect,
                            ) + listOfNotNull(
                                l.leftTrackpadRect?.let { "leftTrackpad" to it },
                                l.rightTrackpadRect?.let { "rightTrackpad" to it },
                            )
                            val circles = listOf(
                                "ls" to l.leftStick, "rs" to l.rightStick,
                                "dpad" to l.dpad, "face" to l.faceCluster,
                            )
                            for ((name, r) in rects) {
                                assertTrue("$label $name bounds $r",
                                    r.l >= l.x0 - 1e-2f && r.t >= l.y0 - 1e-2f &&
                                        r.r <= l.x0 + l.w + 1e-2f && r.b <= l.y0 + l.h + 1e-2f)
                            }
                            for ((name, c) in circles) {
                                assertTrue("$label $name bounds $c",
                                    c.cx - c.r >= l.x0 - 1e-2f && c.cy - c.r >= l.y0 - 1e-2f &&
                                        c.cx + c.r <= l.x0 + l.w + 1e-2f && c.cy + c.r <= l.y0 + l.h + 1e-2f)
                            }
                            for (i in rects.indices) {
                                for (j in i + 1 until rects.size) {
                                    assertFalse("$label rect overlap ${rects[i].first}/${rects[j].first}",
                                        rects[i].second.overlaps(rects[j].second))
                                }
                            }
                            for (i in circles.indices) {
                                for (j in i + 1 until circles.size) {
                                    if (circles[i].first == "ls" && l.leftTrackpadRect != null) continue
                                    if (circles[i].first == "rs" && l.rightTrackpadRect != null) continue
                                    if (circles[j].first == "ls" && l.leftTrackpadRect != null) continue
                                    if (circles[j].first == "rs" && l.rightTrackpadRect != null) continue
                                    assertFalse("$label circle overlap ${circles[i].first}/${circles[j].first}",
                                        circles[i].second.overlaps(circles[j].second))
                                }
                            }
                            for ((cn, c) in circles) {
                                if (cn == "ls" && l.leftTrackpadRect != null) continue
                                if (cn == "rs" && l.rightTrackpadRect != null) continue
                                for ((rn, r) in rects) {
                                    assertFalse("$label circle-rect overlap $cn/$rn", c.overlaps(r))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun hitMapRoutesSimultaneousPointersForBayOnBayOffAndAnalogTrackpads() {
        val l = GamepadLayout.compute(2608f, 1200f, trackpadEnabled = true, padButton = false)
        val bay = l.centerBay!!
        // Every visible control maps to its own role.
        assertEquals(GamepadRole.MINI_PAD, hit(l, bay.cx, bay.cy))
        assertEquals(GamepadRole.TOP_BACK, hit(l, l.backBtn.cx, l.backBtn.cy))
        assertEquals(GamepadRole.TOP_SETTINGS, hit(l, l.settingsBtn.cx, l.settingsBtn.cy))
        assertEquals(GamepadRole.L2, hit(l, l.l2Rect.cx, l.l2Rect.cy))
        assertEquals(GamepadRole.L1, hit(l, l.l1Rect.cx, l.l1Rect.cy))
        assertEquals(GamepadRole.R1, hit(l, l.r1Rect.cx, l.r1Rect.cy))
        assertEquals(GamepadRole.R2, hit(l, l.r2Rect.cx, l.r2Rect.cy))
        assertEquals(GamepadRole.L3, hit(l, l.l3Rect.cx, l.l3Rect.cy))
        assertEquals(GamepadRole.R3, hit(l, l.r3Rect.cx, l.r3Rect.cy))
        assertEquals(GamepadRole.SELECT, hit(l, l.selectRect.cx, l.selectRect.cy))
        assertEquals(GamepadRole.GUIDE, hit(l, l.guideRect.cx, l.guideRect.cy))
        assertEquals(GamepadRole.START, hit(l, l.startRect.cx, l.startRect.cy))
        assertEquals(GamepadRole.LS, hit(l, l.leftStick.cx, l.leftStick.cy))
        assertEquals(GamepadRole.RS, hit(l, l.rightStick.cx, l.rightStick.cy))
        assertEquals(GamepadRole.DPAD, hit(l, l.dpad.cx, l.dpad.cy))
        assertEquals(GamepadRole.FACE, hit(l, l.faceButtons[0].cx, l.faceButtons[0].cy))

        // A second pointer is routed independently while the trackpad pointer is held.
        val bayHeld = heldRoles(GamepadRole.MINI_PAD)
        assertEquals(GamepadRole.FACE, hit(l, l.faceButtons[0].cx, l.faceButtons[0].cy, held = bayHeld))
        assertEquals(GamepadRole.LS, hit(l, l.leftStick.cx, l.leftStick.cy, held = bayHeld))
        assertEquals(GamepadRole.DPAD, hit(l, l.dpad.cx, l.dpad.cy, held = bayHeld))
        assertEquals(GamepadRole.L1, hit(l, l.l1Rect.cx, l.l1Rect.cy, held = bayHeld))
        assertEquals(GamepadRole.R2, hit(l, l.r2Rect.cx, l.r2Rect.cy, held = bayHeld))

        // The bay accepts two pointers (two-finger scroll) and refuses a third.
        assertEquals(GamepadRole.MINI_PAD, hit(l, bay.cx, bay.cy, held = heldRoles(GamepadRole.MINI_PAD)))
        assertEquals(
            GamepadRole.NONE,
            hit(l, bay.cx, bay.cy, held = IntArray(GamepadRole.COUNT).also { it[GamepadRole.MINI_PAD] = 2 }),
        )

        // Saturated controls are skipped while neighboring controls stay available.
        val lsAndBay = heldRoles(GamepadRole.MINI_PAD, GamepadRole.LS)
        assertEquals(GamepadRole.NONE, hit(l, l.leftStick.cx, l.leftStick.cy, held = lsAndBay))
        assertEquals(GamepadRole.FACE, hit(l, l.faceButtons[0].cx, l.faceButtons[0].cy, held = lsAndBay))

        // Face cluster saturates at two pointers for claw grip.
        val faceTwo = IntArray(GamepadRole.COUNT).also { it[GamepadRole.FACE] = 2 }
        assertEquals(GamepadRole.NONE, hit(l, l.faceButtons[0].cx, l.faceButtons[0].cy, held = faceTwo))

        // Bay off: meta buttons live in the top-center band, L3/R3 above the wings, and the
        // vacated center is empty.
        val off = GamepadLayout.compute(2608f, 1200f, trackpadEnabled = false, padButton = false)
        assertEquals(GamepadRole.TOP_BACK, hit(off, off.backBtn.cx, off.backBtn.cy))
        assertEquals(GamepadRole.TOP_SETTINGS, hit(off, off.settingsBtn.cx, off.settingsBtn.cy))
        assertEquals(GamepadRole.SELECT, hit(off, off.selectRect.cx, off.selectRect.cy))
        assertEquals(GamepadRole.GUIDE, hit(off, off.guideRect.cx, off.guideRect.cy))
        assertEquals(GamepadRole.START, hit(off, off.startRect.cx, off.startRect.cy))
        assertEquals(GamepadRole.L3, hit(off, off.l3Rect.cx, off.l3Rect.cy))
        assertEquals(GamepadRole.R3, hit(off, off.r3Rect.cx, off.r3Rect.cy))
        assertEquals(GamepadRole.NONE, hit(off, off.x0 + off.w * 0.5f, off.y0 + 0.30f * off.s))

        // Bay toggle present but trackpad disabled: bay surface is inert, row stays under it.
        val bayOnly = GamepadLayout.compute(2608f, 1200f, trackpadEnabled = false, padButton = true)
        assertNotNull(bayOnly.centerBay)
        assertEquals(
            GamepadRole.NONE,
            hit(bayOnly, bayOnly.centerBay!!.cx, bayOnly.centerBay!!.cy, miniPadEnabled = false),
        )
        assertEquals(GamepadRole.L3, hit(bayOnly, bayOnly.l3Rect.cx, bayOnly.l3Rect.cy))
        assertTrue(bayOnly.l3Rect.t > bayOnly.centerBay!!.b)

        // Analog-as-trackpad: the replaced stick stops taking pointers, the two-finger zone
        // still coexists with every other control.
        val lp = GamepadLayout.compute(2608f, 1200f, analogTrackpad = 1)
        val tp = lp.leftTrackpadRect!!
        assertEquals(GamepadRole.LEFT_PAD, hit(lp, tp.cx, tp.cy))
        val padHeld = heldRoles(GamepadRole.LEFT_PAD)
        assertEquals(GamepadRole.DPAD, hit(lp, lp.dpad.cx, lp.dpad.cy, held = padHeld))
        assertEquals(GamepadRole.RS, hit(lp, lp.rightStick.cx, lp.rightStick.cy, held = padHeld))
        assertEquals(GamepadRole.FACE, hit(lp, lp.faceButtons[0].cx, lp.faceButtons[0].cy, held = padHeld))
        val padTwo = IntArray(GamepadRole.COUNT).also { it[GamepadRole.LEFT_PAD] = 2 }
        assertEquals(GamepadRole.NONE, hit(lp, tp.cx, tp.cy, held = padTwo))
    }

    @Test
    fun dpadGeometrySymmetricCenteredScaledAndInsideRecess() {
        assertTrue(DPAD_DEADZONE_EXIT_FRAC < DPAD_HUB_R_FRAC)
        assertEquals(DPAD_HUB_R_FRAC, DPAD_DEADZONE_ENTER_FRAC, 0f)
        assertTrue(DPAD_HUB_R_FRAC < DPAD_ARROW_BASE_FRAC)
        assertTrue(DPAD_ARROW_BASE_FRAC < DPAD_ARROW_TIP_FRAC)
        assertTrue(DPAD_ARROW_TIP_FRAC < DPAD_ARM_LEN_FRAC)
        assertTrue(DPAD_ARM_LEN_FRAC < 1f)

        fun mirrorY(r: Rect2, cy: Float) = Rect2(r.l, 2f * cy - r.b, r.r, 2f * cy - r.t)
        fun mirrorX(r: Rect2, cx: Float) = Rect2(2f * cx - r.r, r.t, 2f * cx - r.l, r.b)
        fun assertRectClose(msg: String, a: Rect2, b: Rect2, eps: Float = 1e-3f) {
            assertEquals("$msg l", b.l, a.l, eps)
            assertEquals("$msg t", b.t, a.t, eps)
            assertEquals("$msg r", b.r, a.r, eps)
            assertEquals("$msg b", b.b, a.b, eps)
        }
        fun assertInsideCircle(msg: String, x: Float, y: Float, c: Circle2) {
            assertTrue("$msg outside recess ($x,$y) vs $c", hypot(x - c.cx, y - c.cy) <= c.r + 1e-3f)
        }

        for ((w, h) in viewports) {
            for (preset in GamepadPreset.entries) {
                val l = GamepadLayout.compute(w, h, preset = preset)
                val dpad = l.dpad
                val g = dpadGeometry(dpad)
                val label = "${w}x$h $preset"

                assertEquals("$label cx", dpad.cx, g.cx, 1e-4f)
                assertEquals("$label cy", dpad.cy, g.cy, 1e-4f)
                assertEquals("$label r", dpad.r, g.r, 1e-4f)
                assertEquals("$label armHalf", 0.30f * dpad.r, g.armHalf, 1e-3f)
                assertEquals("$label armLen", 0.92f * dpad.r, g.armLen, 1e-3f)
                assertEquals("$label hubR", 0.22f * dpad.r, g.hubR, 1e-3f)
                assertEquals("$label arrowHalf", 0.16f * dpad.r, g.arrowHalf, 1e-3f)
                assertEquals("$label arrowBase", 0.48f * dpad.r, g.arrowBase, 1e-3f)
                assertEquals("$label arrowTip", 0.80f * dpad.r, g.arrowTip, 1e-3f)

                // Hub centered and meeting arm inner edges.
                assertEquals("$label hub cx", dpad.cx, g.hub.cx, 1e-4f)
                assertEquals("$label hub cy", dpad.cy, g.hub.cy, 1e-4f)
                assertEquals("$label hub half width", g.armHalf, g.hub.w * 0.5f, 1e-4f)
                assertEquals("$label hub half height", g.armHalf, g.hub.h * 0.5f, 1e-4f)

                // Equal arm dimensions: transverse width 2*armHalf, radial length e-a.
                assertEquals("$label up/down w", g.up.w, g.down.w, 1e-4f)
                assertEquals("$label up/left transverse", g.up.w, g.left.h, 1e-4f)
                assertEquals("$label up.h equals left.w", g.up.h, g.left.w, 1e-4f)
                assertEquals("$label left.h equals up.w", g.left.h, g.up.w, 1e-4f)
                assertEquals("$label right transverse", g.right.h, g.up.w, 1e-4f)
                assertEquals("$label down radial", g.down.h, g.left.w, 1e-4f)
                assertEquals("$label up center x", dpad.cx, g.upCenterX, 1e-4f)
                assertEquals("$label down center x", dpad.cx, g.downCenterX, 1e-4f)
                assertEquals("$label left center y", dpad.cy, g.leftCenterY, 1e-4f)
                assertEquals("$label right center y", dpad.cy, g.rightCenterY, 1e-4f)
                assertTrue("$label up above center", g.upCenterY < dpad.cy)
                assertTrue("$label down below center", g.downCenterY > dpad.cy)
                assertTrue("$label left of center", g.leftCenterX < dpad.cx)
                assertTrue("$label right of center", g.rightCenterX > dpad.cx)

                // Mirror symmetry around center.
                assertRectClose("$label up/down mirror", mirrorY(g.up, dpad.cy), g.down)
                assertRectClose("$label left/right mirror", mirrorX(g.left, dpad.cx), g.right)
                assertRectClose("$label down/up mirror", mirrorY(g.down, dpad.cy), g.up)
                assertRectClose("$label right/left mirror", mirrorX(g.right, dpad.cx), g.left)
                assertRectClose("$label hub self mirror", mirrorX(mirrorY(g.hub, dpad.cy), dpad.cx), g.hub)

                // Arm rects are non-overlapping and touch hub edges exactly.
                for (i in g.armRects.indices) {
                    for (j in i + 1 until g.armRects.size) {
                        assertFalse("$label arms overlap $i/$j", g.armRects[i].overlaps(g.armRects[j]))
                    }
                }
                assertEquals("$label up meets hub top", g.hub.t, g.up.b, 1e-4f)
                assertEquals("$label down meets hub bottom", g.hub.b, g.down.t, 1e-4f)
                assertEquals("$label left meets hub left", g.hub.l, g.left.r, 1e-4f)
                assertEquals("$label right meets hub right", g.hub.r, g.right.l, 1e-4f)

                // Normalized extents prove geometry scales only with radius across presets.
                assertEquals("$label norm up.l", -DPAD_ARM_HALF_FRAC, (g.up.l - dpad.cx) / dpad.r, 1e-3f)
                assertEquals("$label norm up.t", -DPAD_ARM_LEN_FRAC, (g.up.t - dpad.cy) / dpad.r, 1e-3f)
                assertEquals("$label norm down.b", DPAD_ARM_LEN_FRAC, (g.down.b - dpad.cy) / dpad.r, 1e-3f)
                assertEquals("$label norm left.l", -DPAD_ARM_LEN_FRAC, (g.left.l - dpad.cx) / dpad.r, 1e-3f)
                assertEquals("$label norm right.r", DPAD_ARM_LEN_FRAC, (g.right.r - dpad.cx) / dpad.r, 1e-3f)

                // All rect corners and arrow points stay inside the recess circle.
                for (r in listOf(g.up, g.down, g.left, g.right, g.hub)) {
                    assertInsideCircle("$label rect", r.l, r.t, dpad)
                    assertInsideCircle("$label rect", r.r, r.t, dpad)
                    assertInsideCircle("$label rect", r.l, r.b, dpad)
                    assertInsideCircle("$label rect", r.r, r.b, dpad)
                }
                for (arrow in listOf(g.upArrow, g.downArrow, g.leftArrow, g.rightArrow)) {
                    assertInsideCircle("$label arrow tip", arrow.tipX, arrow.tipY, dpad)
                    assertInsideCircle("$label arrow baseA", arrow.baseAX, arrow.baseAY, dpad)
                    assertInsideCircle("$label arrow baseB", arrow.baseBX, arrow.baseBY, dpad)
                }

                // 12-point plus contour mirrors and stays inside.
                assertEquals("$label plus points count", 24, g.plusPoints.size)
                for (i in g.plusPoints.indices step 2) {
                    val px = g.plusPoints[i]
                    val py = g.plusPoints[i + 1]
                    assertInsideCircle("$label plus vertex", px, py, dpad)
                    assertTrue("$label plus extent x", kotlin.math.abs(px - dpad.cx) <= g.armLen + 1e-3f)
                    assertTrue("$label plus extent y", kotlin.math.abs(py - dpad.cy) <= g.armLen + 1e-3f)
                }
                assertEquals("$label plus top-left", g.cx - g.armHalf, g.plusPoints[0], 1e-4f)
                assertEquals("$label plus top-left y", g.cy - g.armLen, g.plusPoints[1], 1e-4f)
            }
        }
    }

    @Test
    fun crossContainsCoversArmsHubAndRespectsPadAndDiagonal() {
        val cx = 200f
        val cy = 150f
        val r = 100f
        val g = dpadGeometry(Circle2(cx, cy, r))

        assertTrue(crossContains(cx, cy, r, cx, cy))
        for (p in listOf(
            cx to (cy - 0.6f * r),
            cx to (cy + 0.6f * r),
            (cx - 0.6f * r) to cy,
            (cx + 0.6f * r) to cy,
        )) {
            assertTrue("arm point $p", crossContains(cx, cy, r, p.first, p.second))
            assertTrue("hitTest arm point $p", g.hitTest(p.first, p.second))
        }
        // Ends exactly at armLen; past the tip is outside.
        assertTrue(crossContains(cx, cy, r, cx, cy - 0.92f * r))
        assertFalse(crossContains(cx, cy, r, cx, cy - 0.95f * r))
        // Diagonal pips are outside the cross strips.
        assertFalse(crossContains(cx, cy, r, cx + 0.7f * r, cy + 0.7f * r))
        assertFalse(crossContains(cx, cy, r, cx + 0.35f * r, cy + 0.35f * r))
        assertTrue(crossContains(cx, cy, r, cx + 0.2f * r, cy + 0.2f * r))
        // Pad grows the hit area into the diagonal notch.
        assertTrue(crossContains(cx, cy, r, cx + 0.35f * r, cy + 0.35f * r, pad = 0.06f * r))
        // Degenerate/non-finite geometry is never hit.
        assertFalse(crossContains(cx, cy, 0f, cx, cy))
        assertFalse(crossContains(cx, cy, -10f, cx, cy))
        assertFalse(crossContains(cx, cy, r, Float.NaN, cy))
        assertFalse(crossContains(Float.NaN, cy, r, cx, cy))
    }

    @Test
    fun stickEvalAppliesScaledDeadzoneClampAndMonotonicCurve() {
        val inside = GamepadMath.evalStick(5f, 0f, 100f, deadzone = 0.14f, gamma = 1.4f)
        assertFalse(inside.active)
        assertEquals(0f, inside.x, 0.0001f)
        assertEquals(0f, inside.y, 0.0001f)

        val slight = GamepadMath.evalStick(20f, 0f, 100f, deadzone = 0.14f, gamma = 1.4f)
        val mid = GamepadMath.evalStick(60f, 0f, 100f, deadzone = 0.14f, gamma = 1.4f)
        val over = GamepadMath.evalStick(200f, 200f, 100f, deadzone = 0.14f, gamma = 1.4f)
        assertTrue(slight.active)
        assertTrue(slight.x in 0.001f..mid.x)
        assertTrue(mid.x < 1f)
        assertEquals(1f, hypot(over.x, over.y), 0.001f)
    }

    @Test
    fun evalStickRejectsNonFiniteInputsAndSanitizesTuning() {
        val bad = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        for (v in bad) {
            val sx = GamepadMath.evalStick(v, 0f, 100f, deadzone = 0.14f, gamma = 1.4f)
            assertFalse(sx.active)
            assertEquals(0f, sx.x, 0f)
            assertEquals(0f, sx.y, 0f)
            assertEquals(0f, sx.rawMag, 0f)

            val sy = GamepadMath.evalStick(0f, v, 100f, deadzone = 0.14f, gamma = 1.4f)
            assertFalse(sy.active)
            assertEquals(0f, sy.x, 0f)
            assertEquals(0f, sy.y, 0f)
            assertEquals(0f, sy.rawMag, 0f)

            val st = GamepadMath.evalStick(50f, 50f, v, deadzone = 0.14f, gamma = 1.4f)
            assertFalse(st.active)
            assertEquals(0f, st.x, 0f)
            assertEquals(0f, st.y, 0f)
            assertEquals(0f, st.rawMag, 0f)

            val sd = GamepadMath.evalStick(50f, 0f, 100f, deadzone = v, gamma = 1.4f)
            assertTrue(sd.x.isFinite() && sd.y.isFinite() && sd.rawMag.isFinite())
            val sg = GamepadMath.evalStick(50f, 0f, 100f, deadzone = 0.14f, gamma = v)
            assertTrue(sg.x.isFinite() && sg.y.isFinite() && sg.rawMag.isFinite())
        }
    }

    @Test
    fun dpadMasksNeverContainOppositeDirections() {
        val r = 100f
        val upDown = GamepadHid.DPAD_UP or GamepadHid.DPAD_DOWN
        val leftRight = GamepadHid.DPAD_LEFT or GamepadHid.DPAD_RIGHT
        val prevMasks = listOf(
            0,
            GamepadHid.DPAD_UP,
            GamepadHid.DPAD_DOWN,
            GamepadHid.DPAD_LEFT,
            GamepadHid.DPAD_RIGHT,
            GamepadHid.DPAD_UP or GamepadHid.DPAD_RIGHT,
            GamepadHid.DPAD_DOWN or GamepadHid.DPAD_LEFT,
        )
        for (bias in DpadBias.entries) {
            for (deg in 0 until 360 step 5) {
                val rad = deg * PI / 180.0
                for (radDist in listOf(0f, 17f, 23f, 60f, 90f)) {
                    val dx = (cos(rad) * radDist).toFloat()
                    val dy = (sin(rad) * radDist).toFloat()
                    for (prev in prevMasks) {
                        val m = GamepadMath.evalDpad(dx, dy, r, prev, bias)
                        assertFalse("$bias $deg deg prev=$prev produced UP+DOWN mask=$m",
                            (m and upDown) == upDown)
                        assertFalse("$bias $deg deg prev=$prev produced LEFT+RIGHT mask=$m",
                            (m and leftRight) == leftRight)
                    }
                }
            }
        }
    }

    @Test
    fun degenerateLayoutComputeNeverCrashesOrProducesNonFinite() {
        val cases = listOf(
            floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f),
            floatArrayOf(1f, 1f, 0f, 0f, 0f, 0f),
            floatArrayOf(100f, 80f, 500f, 500f, 500f, 500f),
            floatArrayOf(0f, 0f, 600f, 0f, 0f, 0f),
            floatArrayOf(-50f, -40f, 0f, 0f, 0f, 0f),
            floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN),
        )
        for (c in cases) {
            for (preset in GamepadPreset.entries) {
                for (mode in 0..3) {
                    val l = GamepadLayout.compute(
                        width = c[0], height = c[1],
                        insetL = c[2], insetT = c[3], insetR = c[4], insetB = c[5],
                        preset = preset,
                        analogTrackpad = mode,
                    )
                    val label = "case=${c.toList()} $preset mode=$mode"
                    val scalars = listOf(
                        l.x0, l.y0, l.w, l.h, l.s,
                        l.faceBtnRadius, l.stickTravelLeft, l.stickTravelRight, l.stickLeash,
                        l.capturePad, l.palmCornerW, l.palmCornerH,
                    )
                    assertTrue("$label scalar NaN/inf: $scalars", scalars.all { it.isFinite() })
                    val rects = listOf(
                        l.l2Rect, l.l1Rect, l.r1Rect, l.r2Rect, l.l3Rect, l.r3Rect,
                        l.selectRect, l.guideRect, l.startRect, l.backBtn, l.settingsBtn,
                    ) + listOfNotNull(l.centerBay, l.bayToggleRect, l.leftTrackpadRect, l.rightTrackpadRect)
                    for (r in rects) {
                        assertTrue("$label rect non-finite $r",
                            r.l.isFinite() && r.t.isFinite() && r.r.isFinite() && r.b.isFinite())
                    }
                    val circles = listOf(l.leftStick, l.rightStick, l.dpad, l.faceCluster)
                    for (circle in circles) {
                        assertTrue("$label circle non-finite $circle",
                            circle.cx.isFinite() && circle.cy.isFinite() && circle.r.isFinite())
                    }
                    for (btn in l.faceButtons) {
                        assertTrue("$label face button non-finite $btn",
                            btn.cx.isFinite() && btn.cy.isFinite())
                    }
                }
            }
        }
    }

    @Test
    fun dpadCoversEightDirectionsWithHysteresis() {
        val r = 100f
        assertEquals(0, GamepadMath.evalDpad(5f, 5f, r, 0))
        val up = GamepadMath.evalDpad(0f, -80f, r, 0)
        assertEquals(GamepadHid.DPAD_UP, up)
        // Slight drift past 22.5 deg (24 deg) stays UP due to +/-4 deg hysteresis
        val nearEdge = GamepadMath.evalDpad(39f, -90f, r, up) // ~23.4 deg
        assertEquals(GamepadHid.DPAD_UP, nearEdge)
        // Clear diagonal (45 deg) transitions cleanly to UP+RIGHT
        val ne = GamepadMath.evalDpad(70f, -70f, r, up)
        assertEquals(GamepadHid.DPAD_UP or GamepadHid.DPAD_RIGHT, ne)
    }

    private fun mirrorDpadX(mask: Int): Int {
        var m = 0
        if ((mask and GamepadHid.DPAD_UP) != 0) m = m or GamepadHid.DPAD_UP
        if ((mask and GamepadHid.DPAD_DOWN) != 0) m = m or GamepadHid.DPAD_DOWN
        if ((mask and GamepadHid.DPAD_LEFT) != 0) m = m or GamepadHid.DPAD_RIGHT
        if ((mask and GamepadHid.DPAD_RIGHT) != 0) m = m or GamepadHid.DPAD_LEFT
        return m
    }

    private fun mirrorDpadY(mask: Int): Int {
        var m = 0
        if ((mask and GamepadHid.DPAD_UP) != 0) m = m or GamepadHid.DPAD_DOWN
        if ((mask and GamepadHid.DPAD_DOWN) != 0) m = m or GamepadHid.DPAD_UP
        if ((mask and GamepadHid.DPAD_LEFT) != 0) m = m or GamepadHid.DPAD_LEFT
        if ((mask and GamepadHid.DPAD_RIGHT) != 0) m = m or GamepadHid.DPAD_RIGHT
        return m
    }

    @Test
    fun dpadDirectionsMirrorAroundAxesAndCenterDeadzone() {
        val r = 100f
        assertEquals(0, GamepadMath.evalDpad(0f, 0f, r, 0))
        assertEquals(0, GamepadMath.evalDpad(10f, 10f, r, 0))
        assertEquals(0, GamepadMath.evalDpad(-15f, 0f, r, 0))
        assertEquals(0, GamepadMath.evalDpad(0f, 15f, r, 0))

        val samples = listOf(
            Triple(80f, 0f, GamepadHid.DPAD_RIGHT),
            Triple(55f, 55f, GamepadHid.DPAD_RIGHT or GamepadHid.DPAD_DOWN),
            Triple(0f, 80f, GamepadHid.DPAD_DOWN),
            Triple(-55f, 55f, GamepadHid.DPAD_DOWN or GamepadHid.DPAD_LEFT),
            Triple(-80f, 0f, GamepadHid.DPAD_LEFT),
            Triple(-55f, -55f, GamepadHid.DPAD_LEFT or GamepadHid.DPAD_UP),
            Triple(0f, -80f, GamepadHid.DPAD_UP),
            Triple(55f, -55f, GamepadHid.DPAD_UP or GamepadHid.DPAD_RIGHT),
        )
        for ((dx, dy, expected) in samples) {
            val m = GamepadMath.evalDpad(dx, dy, r, 0)
            assertEquals("direction ($dx,$dy)", expected, m)
            assertEquals("mirror X ($dx,$dy)", mirrorDpadX(m), GamepadMath.evalDpad(-dx, dy, r, 0))
            assertEquals("mirror Y ($dx,$dy)", mirrorDpadY(m), GamepadMath.evalDpad(dx, -dy, r, 0))
            assertEquals(
                "mirror XY ($dx,$dy)",
                mirrorDpadX(mirrorDpadY(m)),
                GamepadMath.evalDpad(-dx, -dy, r, 0),
            )
        }

        // Bias modes change the cardinal/diagonal split but stay symmetric.
        for (bias in DpadBias.entries) {
            val m = GamepadMath.evalDpad(0f, -80f, r, 0, bias)
            assertEquals(GamepadHid.DPAD_UP, m)
            assertEquals(mirrorDpadX(m), GamepadMath.evalDpad(0f, -80f, r, 0, bias))
        }
    }

    @Test
    fun dpadHubHysteresisUsesSharedFractions() {
        val r = 100f
        val enterR = DPAD_DEADZONE_ENTER_FRAC * r
        val exitR = DPAD_DEADZONE_EXIT_FRAC * r

        // Fresh touch outside enter deadzone engages; just inside does not.
        assertEquals(0, GamepadMath.evalDpad(0f, -(enterR - 0.5f), r, 0))
        assertEquals(GamepadHid.DPAD_UP, GamepadMath.evalDpad(0f, -(enterR + 0.5f), r, 0))
        // Held direction stays engaged between exit and enter radii (hysteresis band).
        assertEquals(GamepadHid.DPAD_UP, GamepadMath.evalDpad(0f, -(exitR + 0.5f), r, GamepadHid.DPAD_UP))
        assertEquals(GamepadHid.DPAD_UP, GamepadMath.evalDpad(0f, -(enterR - 0.5f), r, GamepadHid.DPAD_UP))
        // Dropping inside the exit radius releases to center.
        assertEquals(0, GamepadMath.evalDpad(0f, -(exitR - 0.5f), r, GamepadHid.DPAD_UP))
        assertEquals(0, GamepadMath.evalDpad(0f, 0f, r, GamepadHid.DPAD_UP))
    }

    @Test
    fun triggerFillRectIsTopDownMonotonicClampedAndHasTickHelpers() {
        val rect = Rect2(100f, 20f, 140f, 120f) // h = 100
        assertNull(triggerFillRect(rect, 0f))
        assertNull(triggerFillRect(rect, 0.005f))
        assertNull(triggerFillRect(rect, 0.01f))
        assertNull(triggerFillRect(rect, -0.5f))
        assertNull(triggerFillRect(rect, Float.NaN))

        val expected = listOf(
            0.02f to 22f,
            0.25f to 45f,
            0.5f to 70f,
            0.75f to 95f,
            1f to 120f,
            1.5f to 120f,
        )
        for ((v, bottom) in expected) {
            val fill = triggerFillRect(rect, v)
            assertNotNull("fill expected at $v", fill)
            fill!!
            assertEquals("l at $v", rect.l, fill.l, 1e-4f)
            assertEquals("t at $v", rect.t, fill.t, 1e-4f)
            assertEquals("r at $v", rect.r, fill.r, 1e-4f)
            assertEquals("b at $v", bottom, fill.b, 1e-4f)
            assertEquals("fillBottom at $v", bottom, triggerFillBottom(rect, v), 1e-4f)
            assertTrue("fill bounded at $v", fill.h >= 0f && fill.h <= rect.h + 1e-4f)
            // Top-down fill, not bottom-up: for 0.25 the rect occupies the top quarter.
            assertEquals("top quarter starts at rect.t", rect.t, fill.t, 1e-4f)
        }
        val infFill = triggerFillRect(rect, Float.POSITIVE_INFINITY)
        assertNotNull(infFill)
        assertEquals(rect.b, infFill!!.b, 1e-4f)
        assertEquals(rect.b, triggerFillBottom(rect, Float.POSITIVE_INFINITY), 1e-4f)
        assertEquals(rect.t, triggerFillBottom(rect, Float.NaN), 1e-4f)

        val samples = listOf(0f, 0.01f, 0.02f, 0.1f, 0.25f, 0.49f, 0.5f, 0.75f, 0.99f, 1f, 2f)
        var prevBottom = rect.t - 1f
        for (v in samples) {
            val bottom = triggerFillBottom(rect, v)
            assertTrue("monotonic at $v", bottom >= prevBottom - 1e-4f)
            assertTrue("bounded at $v", bottom in rect.t..rect.b)
            prevBottom = bottom
        }

        assertFalse(triggerTick25Lit(0.249f))
        assertTrue(triggerTick25Lit(0.25f))
        assertFalse(triggerTick75Lit(0.749f))
        assertTrue(triggerTick75Lit(0.75f))
        assertFalse(triggerLabelOnAccent(0.499f))
        assertTrue(triggerLabelOnAccent(0.5f))
    }

    @Test
    fun evalTriggerSlideIsMonotonicDownwardClampedAndQuickIsFull() {
        val rect = Rect2(100f, 20f, 140f, 120f)
        val s = 400f
        assertEquals(1f, GamepadMath.evalTrigger(rect.t - 50f, rect, TriggerMode.QUICK_FULL, s), 0f)
        assertEquals(1f, GamepadMath.evalTrigger(rect.b + 50f, rect, TriggerMode.QUICK_FULL, s), 0f)
        assertEquals(1f, GamepadMath.evalTrigger(rect.cy, rect, TriggerMode.QUICK_FULL, s), 0f)

        val ys = listOf(
            rect.t - 100f,
            rect.t,
            rect.t + 1f,
            rect.t + 25f,
            rect.t + 50f,
            rect.t + 75f,
            rect.t + 100f,
            rect.b,
            rect.b + 100f,
        )
        var prev = -1f
        for (y in ys) {
            val v = GamepadMath.evalTrigger(y, rect, TriggerMode.SLIDE_ANALOG, s)
            assertTrue("finite $y", v.isFinite())
            assertTrue("clamped $y: $v", v in 0.08f..1f)
            assertTrue("monotonic at $y: $v < $prev", v >= prev - 1e-5f)
            prev = v
        }
        assertEquals(0.08f, GamepadMath.evalTrigger(rect.t - 100f, rect, TriggerMode.SLIDE_ANALOG, s), 1e-4f)
        assertEquals(1f, GamepadMath.evalTrigger(rect.b + 100f, rect, TriggerMode.SLIDE_ANALOG, s), 1e-4f)
        val pullSpan = rect.h + 0.08f * s
        val half = GamepadMath.evalTrigger(rect.t + pullSpan * 0.5f, rect, TriggerMode.SLIDE_ANALOG, s)
        assertEquals(0.5f, half, 1e-3f)
    }

    @Test
    fun stickKnobRestAndFullDeflectionStayInsideWell() {
        val well = Circle2(100f, 200f, 60f)
        val capR = well.r * STICK_CAP_RADIUS_FRAC
        val travel = well.r - capR
        assertEquals(0.39f * 60f, capR, 1e-4f)

        val rest = stickKnob(well, well.cx, well.cy, 0f, 0f)
        assertEquals(well.cx, rest.originX, 1e-4f)
        assertEquals(well.cy, rest.originY, 1e-4f)
        assertEquals(well.cx, rest.knobX, 1e-4f)
        assertEquals(well.cy, rest.knobY, 1e-4f)
        assertEquals(capR, rest.capRadius, 1e-4f)
        assertEquals(travel, rest.travelRadius, 1e-4f)

        for (i in 0 until 24) {
            val ang = i * 2.0 * PI / 24.0
            val vx = cos(ang).toFloat()
            val vy = sin(ang).toFloat()
            val k = stickKnob(well, well.cx, well.cy, vx, vy)
            assertTrue(
                "finite fields",
                k.originX.isFinite() && k.originY.isFinite() && k.knobX.isFinite() &&
                    k.knobY.isFinite() && k.capRadius.isFinite() && k.travelRadius.isFinite(),
            )
            val dx = k.knobX - well.cx
            val dy = k.knobY - well.cy
            val dist = hypot(dx, dy)
            assertTrue("knob within travelRadius", dist <= k.travelRadius + 1e-3f)
            assertTrue("cap inside well", dist + k.capRadius <= well.r + 1e-3f)
            assertEquals("full deflection", k.travelRadius, dist, 5e-3f)
            val tdx = k.knobX - k.originX
            val tdy = k.knobY - k.originY
            assertTrue("dot direction", vx * tdx + vy * tdy > 0f)
            assertEquals("cross direction", 0f, vx * tdy - vy * tdx, 1e-3f)
        }

        val half = stickKnob(well, well.cx, well.cy, 0.5f, 0f)
        assertEquals(travel * 0.5f, half.knobX - well.cx, 5e-3f)
        assertEquals(well.cy, half.knobY, 1e-3f)

        // Over-unit vectors clamp to unit magnitude.
        val unit = stickKnob(well, well.cx, well.cy, 1f, 0f)
        val over = stickKnob(well, well.cx, well.cy, 2f, -1.5f)
        assertEquals(unit.travelRadius, hypot(over.knobX - well.cx, over.knobY - well.cy), 5e-3f)
    }

    @Test
    fun stickKnobFloatingOriginStaysLeashedPreservesRayAndInsideWell() {
        val well = Circle2(140f, 220f, 55f)
        val capR = well.r * STICK_CAP_RADIUS_FRAC
        val travel = well.r - capR

        val origins = mutableListOf<Pair<Float, Float>>()
        origins += well.cx to well.cy
        for (ring in listOf(0.5f, 0.9f, 1.0f)) {
            for (i in 0 until 8) {
                val a = i * 2.0 * PI / 8.0
                origins += (well.cx + cos(a).toFloat() * travel * ring) to
                    (well.cy + sin(a).toFloat() * travel * ring)
            }
        }
        // Deliberately far-outside origin must be leashed defensively.
        origins += (well.cx + 5f * well.r) to (well.cy - 3f * well.r)

        for ((reqOx, reqOy) in origins) {
            for (i in 0 until 24) {
                val ang = i * 2.0 * PI / 24.0
                val ux = cos(ang).toFloat()
                val uy = sin(ang).toFloat()
                val k = stickKnob(well, reqOx, reqOy, ux, uy)
                assertTrue(
                    "finite floating stick",
                    k.originX.isFinite() && k.originY.isFinite() && k.knobX.isFinite() && k.knobY.isFinite(),
                )
                assertTrue("origin leashed", hypot(k.originX - well.cx, k.originY - well.cy) <= k.travelRadius + 1e-3f)
                assertTrue(
                    "cap inside well for floating origin",
                    hypot(k.knobX - well.cx, k.knobY - well.cy) + k.capRadius <= well.r + 2e-3f,
                )
                assertTrue("knob within travel of origin", hypot(k.knobX - k.originX, k.knobY - k.originY) <= k.travelRadius + 1e-3f)

                val tdx = k.knobX - k.originX
                val tdy = k.knobY - k.originY
                val tlen = hypot(tdx, tdy)
                if (tlen > 1e-3f) {
                    assertEquals("ray cross floating origin", 0f, ux * tdy - uy * tdx, 1e-3f * tlen + 1e-4f)
                    assertTrue("ray dot floating origin", ux * tdx + uy * tdy >= -1e-4f)
                }
            }
        }

        // Rest on an off-center (but leashed) origin returns that origin.
        val offsetX = well.cx + travel * 0.4f
        val offsetY = well.cy - travel * 0.3f
        val rest = stickKnob(well, offsetX, offsetY, 0f, 0f)
        assertEquals(offsetX, rest.originX, 1e-3f)
        assertEquals(offsetY, rest.originY, 1e-3f)
        assertEquals(rest.originX, rest.knobX, 1e-4f)
        assertEquals(rest.originY, rest.knobY, 1e-4f)

        // Outside origin clamps onto the leash circle.
        val far = stickKnob(well, well.cx + 10f * well.r, well.cy, 0f, 0f)
        assertEquals(well.cx + travel, far.originX, 1e-2f)
        assertEquals(well.cy, far.originY, 1e-2f)
        assertEquals(far.originX, far.knobX, 1e-4f)
        assertEquals(far.originY, far.knobY, 1e-4f)
    }

    @Test
    fun stickCapCenterRayCircleClampPreservesTetherAngle() {
        val well = Circle2(0f, 0f, 100f)
        val capR = 39f
        val travel = 61f
        val originX = 58f
        val originY = 0f
        val out = FloatArray(2)

        // Finger straight up from an off-center right origin. The old center clamp rotated the
        // tether; ray-circle clamp must keep the knob directly above the origin.
        stickCapCenter(well, originX, originY, originX, 500f, capR, out)
        assertEquals(originX, out[0], 1e-2f)
        val expectedY = sqrt(travel * travel - originX * originX)
        assertEquals(expectedY, out[1], 1e-2f)
        assertEquals(travel, hypot(out[0], out[1]), 1e-2f)
        assertTrue(hypot(out[0], out[1]) + capR <= well.r + 1e-2f)

        // Pair-returning overload agrees with the out-array variant.
        val pair = stickCapCenter(well, originX, originY, originX, 500f, capR)
        assertEquals(originX, pair.first, 1e-2f)
        assertEquals(expectedY, pair.second, 1e-2f)

        // At rest (finger == origin) the knob stays on the origin, no NaN.
        stickCapCenter(well, originX, originY, originX, originY, capR, out)
        assertEquals(originX, out[0], 1e-4f)
        assertEquals(originY, out[1], 1e-4f)

        // Cap radius reaches the well edge tangentially for full deflection from center.
        val c = FloatArray(2)
        stickCapCenter(well, 0f, 0f, 1000f, 0f, capR, c)
        assertEquals(travel, c[0], 1e-3f)
        assertEquals(0f, c[1], 1e-3f)
        assertEquals(well.r, hypot(c[0], c[1]) + capR, 1e-3f)
    }

    @Test
    fun stickGeometryHasNoNanOnDegenerateOrNonFiniteInputs() {
        val values = listOf(
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            0f,
            -1f,
            1e20f,
        )
        val well = Circle2(100f, 100f, 40f)
        val capR = well.r * STICK_CAP_RADIUS_FRAC
        val out = FloatArray(2)

        for (ox in values) {
            for (oy in values) {
                for (fx in listOf(ox, 50f, Float.NaN, Float.POSITIVE_INFINITY)) {
                    for (fy in listOf(oy, -80f, Float.NaN, Float.NEGATIVE_INFINITY)) {
                        stickCapCenter(well, ox, oy, fx, fy, capR, out)
                        assertTrue("finite cap center", out[0].isFinite() && out[1].isFinite())
                        assertTrue(
                            "cap inside well for degenerate input",
                            hypot(out[0] - well.cx, out[1] - well.cy) + capR <= well.r + 1e-2f,
                        )
                    }
                }
                val k = stickKnob(well, ox, oy, ox, oy)
                assertTrue(
                    "finite stickKnob output",
                    k.originX.isFinite() && k.originY.isFinite() && k.knobX.isFinite() &&
                        k.knobY.isFinite() && k.capRadius.isFinite() && k.travelRadius.isFinite(),
                )
                assertTrue(
                    "cap inside well for degenerate stickKnob",
                    hypot(k.knobX - well.cx, k.knobY - well.cy) + k.capRadius <= well.r + 1e-2f,
                )
            }
        }

        // Zero-radius well collapses to its center with zero travel.
        val zero = Circle2(10f, 20f, 0f)
        val k = stickKnob(zero, 999f, -999f, 1f, 1f)
        assertTrue(k.knobX.isFinite() && k.knobY.isFinite())
        assertEquals(0f, k.capRadius, 0f)
        assertEquals(0f, k.travelRadius, 0f)
        assertEquals(zero.cx, k.knobX, 1e-4f)
        assertEquals(zero.cy, k.knobY, 1e-4f)

        // NaN center falls back to finite 0,0 geometry.
        val nanWell = Circle2(Float.NaN, Float.NaN, 50f)
        val nk = stickKnob(nanWell, Float.NaN, Float.NaN, 1f, 0f)
        assertTrue(
            "finite NaN-well output",
            nk.originX.isFinite() && nk.originY.isFinite() && nk.knobX.isFinite() && nk.knobY.isFinite(),
        )

        // Bad out array is rejected explicitly.
        try {
            stickCapCenter(well, 0f, 0f, 0f, 0f, capR, FloatArray(1))
            throw AssertionError("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        // Dpad geometry also degrades without NaN.
        val dg = dpadGeometry(Circle2(Float.NaN, Float.NaN, Float.NaN))
        assertTrue(
            "finite dpad geometry",
            dg.cx.isFinite() && dg.cy.isFinite() && dg.r.isFinite() &&
                dg.up.l.isFinite() && dg.hub.cx.isFinite() && dg.plusPoints.all { it.isFinite() },
        )
    }

    @Test
    fun faceClusterSupportsSingleHitAndAdjacentThumbRollWithoutOpposites() {
        val l = GamepadLayout.compute(869f, 400f)
        val a = l.faceButtons[0]
        val b = l.faceButtons[1]
        val x = l.faceButtons[2]
        val y = l.faceButtons[3]

        assertEquals(GamepadHid.BTN_A, GamepadMath.evalFaceCluster(a.cx, a.cy, l.faceButtons, l.faceBtnRadius))
        assertEquals(GamepadHid.BTN_B, GamepadMath.evalFaceCluster(b.cx, b.cy, l.faceButtons, l.faceBtnRadius))

        val midABx = (a.cx + b.cx) * 0.5f
        val midABy = (a.cy + b.cy) * 0.5f
        val chord = GamepadMath.evalFaceCluster(midABx, midABy, l.faceButtons, l.faceBtnRadius)
        assertEquals(GamepadHid.BTN_A or GamepadHid.BTN_B, chord)

        // Opposite buttons (A + Y) must never chord from a single touch at center
        val centerMask = GamepadMath.evalFaceCluster(l.faceCluster.cx, l.faceCluster.cy, l.faceButtons, l.faceBtnRadius)
        assertFalse((centerMask and GamepadHid.BTN_A) != 0 && (centerMask and GamepadHid.BTN_Y) != 0)
        assertFalse((centerMask and GamepadHid.BTN_X) != 0 && (centerMask and GamepadHid.BTN_B) != 0)
    }

    @Test
    fun palmCornerRejectsOuterBottomCornersOnly() {
        val l = GamepadLayout.compute(869f, 400f)
        assertTrue(GamepadMath.isPalmCorner(l.x0 + 5f, l.y0 + l.h - 5f, l))
        assertTrue(GamepadMath.isPalmCorner(l.x0 + l.w - 5f, l.y0 + l.h - 5f, l))
        assertFalse(GamepadMath.isPalmCorner(l.leftStick.cx, l.leftStick.cy, l))
        assertFalse(GamepadMath.isPalmCorner(l.dpad.cx, l.dpad.cy, l))
    }

    @Test
    fun hardwareGamepadPredicateIgnoresOmadeskVirtualAndUhidDevices() {
        val gamepadSrc = 0x00000401
        val joySrc = 0x01000010
        val kbdSrc = 0x00000101
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = true, isExternal = true, controllerNumber = 1, name = "Xbox Wireless Controller", sources = gamepadSrc))
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = false, controllerNumber = 0, name = "uinput-xiaomi", sources = gamepadSrc))
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = "uinput-xiaomi", sources = gamepadSrc))
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = "Omadesk Gamepad", sources = gamepadSrc or joySrc))
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 0, name = "Omadesk Touchpad", sources = kbdSrc))
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 0, name = "Keychron K2", sources = kbdSrc))
        // Our UHID virtual pad presents as a non-virtual external USB gamepad with an Omadesk-branded name.
        assertFalse(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = GamepadHid.NAME, sources = gamepadSrc or joySrc))
        // A real wired Xbox 360 controller must still count as hardware (no name collision with our virtual pad).
        assertTrue(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = "Microsoft X-Box 360 Pad", sources = gamepadSrc or joySrc))
        assertTrue(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 1, name = "Xbox Wireless Controller", sources = gamepadSrc or joySrc))
        assertTrue(GamepadMath.isHardwareGamepad(isVirtual = false, isExternal = true, controllerNumber = 2, name = "DualSense Wireless Controller", sources = joySrc))
    }

    @Test
    fun zeroInsetFullScreenGamepadClearsRoundedCornersWithOriginalPositions() {
        val sw = 2608f
        val sh = 1200f
        val cornerR = DisplayMask.REF_CORNER

        fun pointCornerClearance(x: Float, y: Float): Float = when {
            x < cornerR && y < cornerR -> cornerR - hypot(x - cornerR, y - cornerR)
            x > sw - cornerR && y < cornerR -> cornerR - hypot(x - (sw - cornerR), y - cornerR)
            x < cornerR && y > sh - cornerR -> cornerR - hypot(x - cornerR, y - (sh - cornerR))
            x > sw - cornerR && y > sh - cornerR -> cornerR - hypot(x - (sw - cornerR), y - (sh - cornerR))
            else -> minOf(x, y, sw - x, sh - y)
        }
        fun rectCornerClearance(r: Rect2): Float = minOf(
            pointCornerClearance(r.l, r.t),
            pointCornerClearance(r.r, r.t),
            pointCornerClearance(r.l, r.b),
            pointCornerClearance(r.r, r.b),
        )
        fun circleCornerClearance(c: Circle2): Float = minOf(
            pointCornerClearance(c.cx - c.r, c.cy - c.r),
            pointCornerClearance(c.cx + c.r, c.cy - c.r),
            pointCornerClearance(c.cx - c.r, c.cy + c.r),
            pointCornerClearance(c.cx + c.r, c.cy + c.r),
        )
        fun assertCircleClose(msg: String, expected: Circle2, actual: Circle2) {
            assertEquals("$msg cx", expected.cx, actual.cx, 0.01f)
            assertEquals("$msg cy", expected.cy, actual.cy, 0.01f)
            assertEquals("$msg r", expected.r, actual.r, 0.01f)
        }
        fun assertRectClose(msg: String, expected: Rect2, actual: Rect2) {
            assertEquals("$msg l", expected.l, actual.l, 0.01f)
            assertEquals("$msg t", expected.t, actual.t, 0.01f)
            assertEquals("$msg r", expected.r, actual.r, 0.01f)
            assertEquals("$msg b", expected.b, actual.b, 0.01f)
        }

        // Hand positions at 2608x1200 with zero insets: s = 1200; primary x .25s (300),
        // yPri = 600 (raised from 738); secondary x .72s (864), ySec = 900; radius .215s = 258.
        val rWing = 0.215f * 1200f
        val ySec = sh - 0.035f * 1200f - rWing
        val yPri = maxOf(0.50f * 1200f, ySec - 0.30f * 1200f)
        val leftPri = Circle2(0.25f * 1200f, yPri, rWing)
        val rightPri = Circle2(sw - 0.25f * 1200f, yPri, rWing)
        val leftSec = Circle2(0.72f * 1200f, ySec, rWing)
        val rightSec = Circle2(sw - 0.72f * 1200f, ySec, rWing)
        assertEquals(300f, leftPri.cx, 0.01f)
        assertEquals(600f, leftPri.cy, 0.01f)
        assertEquals(864f, leftSec.cx, 0.01f)
        assertEquals(900f, leftSec.cy, 0.01f)
        assertEquals(258f, rWing, 0.01f)

        // Corner-safe full-edge shoulder geometry: outer (.055s,.04s)-(.315s,.205s) -> 66,48..378,246;
        // inner (.34s,.04s)-(.555s,.195s) -> 408,48..666,234; right mirrored. At (66,48) the R=138
        // corner arc clearance is 138 - hypot(72, 90) = 22.74 px (>= 15 px).
        val outerL = Rect2(0.055f * 1200f, 0.04f * 1200f, 0.315f * 1200f, 0.205f * 1200f)
        val innerL = Rect2(0.34f * 1200f, 0.04f * 1200f, 0.555f * 1200f, 0.195f * 1200f)
        val outerR = Rect2(sw - 0.315f * 1200f, 0.04f * 1200f, sw - 0.055f * 1200f, 0.205f * 1200f)
        val innerR = Rect2(sw - 0.555f * 1200f, 0.04f * 1200f, sw - 0.34f * 1200f, 0.195f * 1200f)
        assertEquals(66f, outerL.l, 0.01f)
        assertEquals(48f, outerL.t, 0.01f)
        assertEquals(378f, outerL.r, 0.01f)
        assertEquals(246f, outerL.b, 0.01f)
        assertEquals(408f, innerL.l, 0.01f)
        assertEquals(666f, innerL.r, 0.01f)
        assertEquals(234f, innerL.b, 0.01f)
        assertEquals(2230f, outerR.l, 0.01f)
        assertEquals(2542f, outerR.r, 0.01f)
        assertEquals(1942f, innerR.l, 0.01f)
        assertEquals(2200f, innerR.r, 0.01f)

        val mask = DisplayMask.reference(1200f, 2608f, 1)
        val hole = mask.holes[0].circle!!
        assertEquals(55f, hole.cx, 0.01f)
        assertEquals(600f, hole.cy, 0.01f)
        assertEquals(28f, hole.r, 0.01f)

        for (preset in GamepadPreset.entries) {
            for (swap in listOf(false, true)) {
                for (analog in 0..3) {
                    val l = GamepadLayout.compute(
                        width = sw,
                        height = sh,
                        insetL = 0f,
                        insetT = 0f,
                        insetR = 0f,
                        insetB = 0f,
                        preset = preset,
                        swapShoulders = swap,
                        trackpadEnabled = true,
                        padButton = false,
                        analogTrackpad = analog,
                    )
                    val label = "$preset swap=$swap analog=$analog"
                    assertEquals("$label full scale s", 1200f, l.s, 0.01f)
                    assertEquals("$label x0", 0f, l.x0, 0.01f)
                    assertEquals("$label y0", 0f, l.y0, 0.01f)
                    assertEquals("$label width", sw, l.w, 0.01f)
                    assertEquals("$label height", sh, l.h, 0.01f)

                    // Original hand positions restored: wing centers follow the .25s/.72s formula.
                    when (preset) {
                        GamepadPreset.XBOX -> {
                            assertCircleClose("$label ls", leftPri, l.leftStick)
                            assertCircleClose("$label dpad", leftSec, l.dpad)
                            assertCircleClose("$label face", rightPri, l.faceCluster)
                            assertCircleClose("$label rs", rightSec, l.rightStick)
                        }
                        GamepadPreset.RETRO -> {
                            assertCircleClose("$label dpad", leftPri, l.dpad)
                            assertCircleClose("$label ls", leftSec, l.leftStick)
                            assertCircleClose("$label face", rightPri, l.faceCluster)
                            assertCircleClose("$label rs", rightSec, l.rightStick)
                        }
                        GamepadPreset.DUAL_STICK -> {
                            assertCircleClose("$label ls", leftPri, l.leftStick)
                            assertCircleClose("$label dpad", leftSec, l.dpad)
                            assertCircleClose("$label rs", rightPri, l.rightStick)
                            assertCircleClose("$label face", rightSec, l.faceCluster)
                        }
                    }

                    // Shoulder swap logic unchanged; every shoulder rect corner clears R=138 by >=15px.
                    if (swap) {
                        assertRectClose("$label swap l2", innerL, l.l2Rect)
                        assertRectClose("$label swap l1", outerL, l.l1Rect)
                        assertRectClose("$label swap r2", innerR, l.r2Rect)
                        assertRectClose("$label swap r1", outerR, l.r1Rect)
                    } else {
                        assertRectClose("$label l2", outerL, l.l2Rect)
                        assertRectClose("$label l1", innerL, l.l1Rect)
                        assertRectClose("$label r2", outerR, l.r2Rect)
                        assertRectClose("$label r1", innerR, l.r1Rect)
                    }
                    for ((name, r) in listOf(
                        "l2" to l.l2Rect,
                        "l1" to l.l1Rect,
                        "r1" to l.r1Rect,
                        "r2" to l.r2Rect,
                    )) {
                        assertTrue("$label $name corner clearance: ${rectCornerClearance(r)}",
                            rectCornerClearance(r) >= 15f)
                    }

                    // The physical left punch-hole lies over the original analog-trackpad/stick
                    // area: GamepadView punches and ignores it locally (no global layout gutters).
                    if (analogTrackpadReplacesLeft(analog)) {
                        val tp = l.leftTrackpadRect
                        assertNotNull("$label left trackpad", tp)
                        if (preset == GamepadPreset.XBOX || preset == GamepadPreset.DUAL_STICK) {
                            assertEquals(Rect2(12f, 366f, 588f, 834f), tp)
                        }
                        assertEquals("$label trackpad w", 0.48f * 1200f, tp!!.w, 0.01f)
                        assertEquals("$label trackpad h", 0.39f * 1200f, tp.h, 0.01f)
                        if (preset == GamepadPreset.XBOX || preset == GamepadPreset.DUAL_STICK) {
                            assertTrue("$label hole inside left trackpad", tp.contains(hole.cx, hole.cy))
                        }
                    } else {
                        // The primary left wing (stick or D-pad depending on preset) sits at the
                        // original leftPri position and overlaps the hole edge by ~5 px; the
                        // local punch visually notches it.
                        val leftWing = if (preset == GamepadPreset.RETRO) l.dpad else l.leftStick
                        assertCircleClose("$label primary left wing", leftPri, leftWing)
                        assertTrue("$label left wing well overlaps hole edge",
                            hypot(leftWing.cx - hole.cx, leftWing.cy - hole.cy) < leftWing.r + hole.r)
                    }
                    if (analogTrackpadReplacesRight(analog)) {
                        assertNotNull("$label right trackpad", l.rightTrackpadRect)
                        assertEquals(0.48f * 1200f, l.rightTrackpadRect!!.w, 0.01f)
                        assertEquals(0.39f * 1200f, l.rightTrackpadRect!!.h, 0.01f)
                    }

                    val rects = listOf(
                        "l2" to l.l2Rect,
                        "l1" to l.l1Rect,
                        "r1" to l.r1Rect,
                        "r2" to l.r2Rect,
                        "l3" to l.l3Rect,
                        "r3" to l.r3Rect,
                        "select" to l.selectRect,
                        "guide" to l.guideRect,
                        "start" to l.startRect,
                        "back" to l.backBtn,
                        "settings" to l.settingsBtn,
                    ) + listOfNotNull(
                        l.centerBay?.let { "bay" to it },
                        l.leftTrackpadRect?.let { "leftTrackpad" to it },
                        l.rightTrackpadRect?.let { "rightTrackpad" to it },
                    )
                    val circles = listOf(
                        "ls" to l.leftStick,
                        "rs" to l.rightStick,
                        "dpad" to l.dpad,
                        "face" to l.faceCluster,
                    )

                    for ((name, r) in rects) {
                        assertTrue("$label $name in bounds: $r",
                            r.l >= -0.01f && r.t >= -0.01f && r.r <= sw + 0.01f && r.b <= sh + 0.01f)
                        assertTrue("$label $name corner clear: ${rectCornerClearance(r)}",
                            rectCornerClearance(r) >= -0.01f)
                    }
                    for ((name, c) in circles) {
                        assertTrue("$label $name in bounds",
                            c.cx - c.r >= -0.01f && c.cy - c.r >= -0.01f &&
                                c.cx + c.r <= sw + 0.01f && c.cy + c.r <= sh + 0.01f)
                        assertTrue("$label $name corner clear: ${circleCornerClearance(c)}",
                            circleCornerClearance(c) >= -0.01f)
                    }
                    for (fb in l.faceButtons) {
                        val c = Circle2(fb.cx, fb.cy, l.faceBtnRadius)
                        assertTrue("$label face ${fb.label} in bounds",
                            c.cx - c.r >= -0.01f && c.cy - c.r >= -0.01f &&
                                c.cx + c.r <= sw + 0.01f && c.cy + c.r <= sh + 0.01f)
                    }

                    // No rect-rect overlaps.
                    for (i in rects.indices) {
                        for (j in i + 1 until rects.size) {
                            assertFalse("$label rect overlap ${rects[i].first} vs ${rects[j].first}",
                                rects[i].second.overlaps(rects[j].second))
                        }
                    }
                    // No circle-circle or circle-rect overlaps.
                    for (i in circles.indices) {
                        for (j in i + 1 until circles.size) {
                            assertFalse("$label circle overlap ${circles[i].first} vs ${circles[j].first}",
                                circles[i].second.overlaps(circles[j].second))
                        }
                    }
                    for ((cn, c) in circles) {
                        for ((rn, r) in rects) {
                            if (cn == "ls" && l.leftTrackpadRect != null) continue // replaced stick
                            if (cn == "rs" && l.rightTrackpadRect != null) continue
                            assertFalse("$label circle-rect overlap $cn vs $rn", c.overlaps(r))
                        }
                    }
                }
            }
        }
    }
}
