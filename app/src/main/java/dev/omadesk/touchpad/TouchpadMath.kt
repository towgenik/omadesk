package dev.omadesk.touchpad

import kotlin.math.abs
import kotlin.math.exp

/**
 * Pure physics and gesture helpers for the on-screen OLED trackpad, kept free of Android types so
 * every curve and threshold is unit-tested on the JVM.
 */
object TouchpadMath {
    const val MIN_SENSITIVITY = 20
    const val MAX_SENSITIVITY = 300
    const val MIN_SCROLL_SPEED = 25
    const val MAX_SCROLL_SPEED = 250

    /**
     * Pointer multiplier for a move delta whose per-event displacement is [speedDp] dp.
     * With [acceleration] enabled, slow micro-moves get sub-1.0x precision while fast flicks scale
     * smoothly across an external monitor; linear mode keeps a flat 1.6x base scaled by sensitivity.
     */
    fun pointerGain(speedDp: Float, sensitivityPct: Int, acceleration: Boolean): Float {
        val sens = sensitivityPct.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY) / 100f
        val base = if (!acceleration) {
            1.6f
        } else {
            val s = speedDp.coerceAtLeast(0f)
            if (s < 2.5f) {
                0.65f + (s / 2.5f) * 0.50f
            } else {
                (1.15f + (s - 2.5f) * 0.11f).coerceAtMost(4.8f)
            }
        }
        return base * sens
    }

    /** Signed two-finger scroll multiplier from user speed percentage and natural-scroll polarity. */
    fun scrollMultiplier(speedPct: Int, natural: Boolean): Float {
        val mag = speedPct.coerceIn(MIN_SCROLL_SPEED, MAX_SCROLL_SPEED) / 100f
        return if (natural) mag else -mag
    }

    /** Exponential friction decay for MacBook-style inertial scroll gliding; returns 0 below cutoff. */
    fun inertiaStep(velPxPerSec: Float, dtSec: Float, friction: Float = 6.5f): Float {
        if (dtSec <= 0f || abs(velPxPerSec) < 45f) return 0f
        val next = (velPxPerSec * exp(-friction * dtSec)).toFloat()
        return if (abs(next) < 45f) 0f else next
    }

    /** True when a primary touchdown looks like a palm rest or accidental thumb grip at the bezel. */
    fun isEdgePalm(
        x: Float,
        width: Float,
        edgePx: Float,
        touchMajor: Float,
        maxMajorPx: Float,
    ): Boolean {
        if (maxMajorPx > 0f && touchMajor > maxMajorPx) return true
        return width > edgePx * 2f && (x < edgePx || x > width - edgePx)
    }

    /**
     * Convert a user Dim percentage (1..50) into a linear WindowManager screenBrightness value.
     * When [systemLinear] (current phone linear brightness in 0..1) is known, Dim scales as a
     * fraction of it so Dim is guaranteed never to exceed normal screen brightness.
     */
    fun dimBrightness(pct: Int, systemLinear: Float? = null): Float {
        val p = pct.coerceIn(1, 50)
        val t = (p - 1) / 49f
        val fallback = 0.001f + t * t * 0.149f
        val sys = systemLinear?.takeIf { it > 0f } ?: return fallback
        return (sys * (p / 100f)).coerceIn(0.001f, sys)
    }
}
