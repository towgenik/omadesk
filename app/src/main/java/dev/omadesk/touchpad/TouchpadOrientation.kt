package dev.omadesk.touchpad

/**
 * Pure policy for the touchpad's logical orientation and rotated stage geometry.
 *
 * The Activity window is locked to display 0's current rotation (manifest
 * `screenOrientation="locked"`), so display 0 never rotates while the touchpad is open. Instead the
 * UI stage is rendered at logical portrait/landscape dimensions and rotated inside the stable
 * window. This object keeps the rotation math free of Android framework state so it is unit-tested
 * on the JVM.
 *
 * Conventions:
 * - "turns" are clockwise quarter-turns (0..3).
 * - `contentTurns` is the clockwise rotation of the logical content relative to the phone's
 *   natural portrait panel needed to stay upright for the user.
 * - `displayRotationTurns` is `Display.getRotation()` (Surface rotation constants 0..3). Surface
 *   rotation and View rotation use opposite conventions, hence subtracting it from contentTurns.
 * - `OrientationEventListener` degrees increase clockwise as the device is physically rotated.
 */
internal object TouchpadOrientation {
    enum class Policy { AUTO, LANDSCAPE, PORTRAIT }

    data class Insets(val left: Int, val top: Int, val right: Int, val bottom: Int)
    data class Size(val width: Int, val height: Int)

    fun normalize(turns: Int): Int = ((turns % 4) + 4) % 4

    fun policyForLaunch(pref: Int): Policy = when (TouchpadDefaults.launchOrientation(pref)) {
        TouchpadDefaults.LaunchOrientation.LANDSCAPE -> Policy.LANDSCAPE
        TouchpadDefaults.LaunchOrientation.PORTRAIT -> Policy.PORTRAIT
        TouchpadDefaults.LaunchOrientation.AUTO -> Policy.AUTO
    }

    fun isLandscape(contentTurns: Int): Boolean = normalize(contentTurns) % 2 == 1

    private fun angularDistance(angle: Int, center: Int): Int {
        val d = ((angle - center) % 360 + 360) % 360
        return if (d > 180) 360 - d else d
    }

    /**
     * Snap an OrientationEventListener angle to a physical device side (0=portrait upright,
     * 1=rotated 90° clockwise, 2=upside down, 3=rotated 90° counter-clockwise). Returns -1 when
     * unknown. Uses +/-15 degree hysteresis around the boundaries when [previousSide] is known.
     */
    fun sensorSide(angleDegrees: Int, previousSide: Int): Int {
        if (angleDegrees < 0) return previousSide
        val angle = ((angleDegrees % 360) + 360) % 360
        val rounded = ((angle + 45) / 90) % 4
        if (previousSide !in 0..3) return rounded
        if (rounded == previousSide) return rounded
        return if (angularDistance(angle, rounded * 90) <= 30) rounded else previousSide
    }

    /** Clockwise content turns that render upright when the phone is physically at [sensorSide]. */
    fun uprightContentTurns(sensorSide: Int): Int = normalize(4 - normalize(sensorSide))

    /** Initial logical content turns for a fresh launch in a window with [displayRotationTurns]. */
    fun defaultContentTurns(policy: Policy, displayRotationTurns: Int): Int {
        val base = normalize(displayRotationTurns)
        return when (policy) {
            Policy.PORTRAIT -> 0
            // Landscape: keep the window's side when it is already landscape, otherwise assume
            // the standard ROTATION_90 landscape side.
            Policy.LANDSCAPE -> if (base % 2 == 1) base else 1
            // AUTO starts aligned with the locked window (r=0); the sensor updates it when enabled.
            Policy.AUTO -> base
        }
    }

    /**
     * Resolve the logical content turns from the current orientation policy and sensor state.
     * Sensor data changes AUTO orientation only when system auto-rotate is enabled, and in LANDSCAPE
     * policy (including Game mode) it also flips the landscape side only when that system setting
     * is enabled. With Android's rotation lock on, the current side is kept.
     */
    fun resolveContentTurns(
        policy: Policy,
        sensorSide: Int,
        displayRotationTurns: Int,
        currentContentTurns: Int,
        autoRotateEnabled: Boolean,
    ): Int {
        val current = normalize(currentContentTurns)
        return when (policy) {
            Policy.PORTRAIT -> 0
            Policy.LANDSCAPE -> when {
                // Respect Android rotation lock: do not flip to the other landscape side.
                !autoRotateEnabled -> if (current % 2 == 1) current else defaultContentTurns(policy, displayRotationTurns)
                sensorSide == 1 || sensorSide == 3 -> uprightContentTurns(sensorSide)
                else -> if (current % 2 == 1) current else defaultContentTurns(policy, displayRotationTurns)
            }
            Policy.AUTO -> when {
                !autoRotateEnabled -> current
                sensorSide !in 0..3 -> current
                else -> uprightContentTurns(sensorSide)
            }
        }
    }

    /** Clockwise rotation of the logical stage relative to the locked Activity window. */
    fun stageTurns(contentTurns: Int, displayRotationTurns: Int): Int =
        normalize(normalize(contentTurns) - normalize(displayRotationTurns))

    fun stageRotationDegrees(stageTurns: Int): Float = normalize(stageTurns) * 90f

    /** Unrotated logical stage dimensions that exactly fill a base window after rotation. */
    fun stageSize(baseWidth: Int, baseHeight: Int, stageTurns: Int): Size =
        if (normalize(stageTurns) % 2 == 1) Size(baseHeight, baseWidth) else Size(baseWidth, baseHeight)

    /** Map physical window cutout/safe insets into logical stage coordinates. */
    fun mapInsets(left: Int, top: Int, right: Int, bottom: Int, stageTurns: Int): Insets =
        when (normalize(stageTurns)) {
            0 -> Insets(left, top, right, bottom)
            1 -> Insets(top, right, bottom, left)
            2 -> Insets(right, bottom, left, top)
            else -> Insets(bottom, left, top, right)
        }
}
