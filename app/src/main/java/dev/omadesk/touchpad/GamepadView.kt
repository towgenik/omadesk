package dev.omadesk.touchpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.ui.graphics.toArgb
import dev.omadesk.config.Prefs
import dev.omadesk.shell.GamepadHid
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.ShellServer.Pointer
import dev.omadesk.ui.C
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Dedicated full-screen virtual Xbox 360 hardware surface backed by `/dev/uhid`.
 *
 * Designed for eyes-up play on the external monitor:
 * - Floating-origin analog sticks with scaled radial deadzone and power curve
 * - Optional analog-as-trackpad: a replaced left/right stick becomes a real rectangular
 *   Steam Deck-style trackpad surface (relative cursor, tap/drag/scroll/right-click, haptics)
 * - Continuous 8-way sliding D-pad with boundary hysteresis
 * - Continuous ABXY thumb-roll cluster supporting single-thumb adjacent chording and 2-finger claw grip
 * - Pre-baked static chassis bitmap + 0fps idle draw loop for minimal CPU/GPU/thermal load
 */
class GamepadView(
    ctx: Context,
    private val onBackToKeyboard: () -> Unit,
    private val onOpenSettings: () -> Unit,
    private val onIdleActivity: () -> Unit,
    private val onMiniPadEnabled: () -> Unit = {},
    private val onWakeFromBlackout: () -> Unit = {},
) : View(ctx) {

    private companion object {
        const val MAX_POINTERS = 10
        const val MAX_MINI_POINTERS = 2

        const val ROLE_NONE = 0
        const val ROLE_LS = 1
        const val ROLE_RS = 2
        const val ROLE_DPAD = 3
        const val ROLE_FACE = 4
        const val ROLE_L1 = 5
        const val ROLE_R1 = 6
        const val ROLE_L2 = 7
        const val ROLE_R2 = 8
        const val ROLE_L3 = 9
        const val ROLE_R3 = 10
        const val ROLE_SELECT = 11
        const val ROLE_START = 12
        const val ROLE_GUIDE = 13
        const val ROLE_MINI_PAD = 14
        const val ROLE_TOP_BACK = 16
        const val ROLE_TOP_SETTINGS = 17
        const val ROLE_LEFT_PAD = 20
        const val ROLE_RIGHT_PAD = 21
        val TRACKPAD_ROLES = intArrayOf(ROLE_MINI_PAD, ROLE_LEFT_PAD, ROLE_RIGHT_PAD)

        const val GUIDE_HOLD_MS = 250L
        const val BACK_HOLD_MS = 450L
        const val DOUBLE_TAP_MS = 220L
        const val RUMBLE_WATCHDOG_MS = 60_000L

        val FACE_CHORD_PAIRS = intArrayOf(0, 1, 1, 3, 3, 2, 2, 0)
    }

    private class PointerSlot {
        var id: Int = -1
        var role: Int = ROLE_NONE
        var downX: Float = 0f
        var downY: Float = 0f
        var lastX: Float = 0f
        var lastY: Float = 0f
        var major: Float = 0f
        var downTime: Long = 0L
        var originX: Float = 0f
        var originY: Float = 0f
        var moved: Boolean = false
        var doubleClickActive: Boolean = false
        var mask: Int = 0
        var value: Float = 0f
        var rimArmed: Boolean = true
        var deadzoneExited: Boolean = false
        var triggerDetent: Int = 0
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()

    private val slots = Array(MAX_POINTERS) { PointerSlot() }
    private var layout: GamepadLayout? = null
    private var layoutPreset: GamepadPreset = GamepadPreset.XBOX
    private var layoutEpoch: Int = 0
    private var layoutMiniPadEnabled: Boolean = true
    private var dpadGeom: DpadGeometry = dpadGeometry(Circle2(0f, 0f, 0f))
    private var mappingKey: Int = -1

    // Safe display-cutout insets passed from TouchpadActivity
    private var insetL = 0f
    private var insetT = 0f
    private var insetR = 0f
    private var insetB = 0f

    // Local physical-hole regions in stage/view coordinates (gamepad fills the stage). They are
    // punched out of the drawn surface and cannot start a control; the layout itself stays
    // full-edge with zero side gutters.
    private var maskHoles: List<DisplayMask.Hole> = emptyList()

    private var oledStage = 1
    private var hidReady = false
    private var locked = false
    private var l3Latched = false

    // Outgoing gamepad state
    private var curButtons = 0
    private var curDpadMask = 0
    private var curLx = 0f
    private var curLy = 0f
    private var curRx = 0f
    private var curRy = 0f
    private var curLt = 0f
    private var curRt = 0f

    // Additive motion contributions pushed by TouchpadActivity's MotionController: gyro aim
    // adds to the right stick X/Y, tilt steering adds to the left stick X. They are kept
    // separate from the physical stick state so touch events never overwrite motion and
    // emitState() always recomputes the blended output.
    private var motionGyroX = 0f
    private var motionGyroY = 0f
    private var motionTiltX = 0f

    // Stick visual cap state (snaps to resting center on release)
    private var lsOriginX = 0f
    private var lsOriginY = 0f
    private var lsKnobX = 0f
    private var lsKnobY = 0f
    private var lsActive = false
    private var lsClickLit = false
    private var lastLsTapUp = 0L

    private var rsOriginX = 0f
    private var rsOriginY = 0f
    private var rsKnobX = 0f
    private var rsKnobY = 0f
    private var rsActive = false
    private var rsClickLit = false
    private var lastRsTapUp = 0L

    // Mini-trackpad pointer buffer + right-stick output
    private val miniXs = FloatArray(MAX_POINTERS)
    private val miniYs = FloatArray(MAX_POINTERS)
    private val miniMajors = FloatArray(MAX_POINTERS)
    private var miniTargetIndex = -1
    private var miniStickX = 0f
    private var miniStickY = 0f

    private val miniSink = object : TrackpadSink {
        override fun move(dx: Int, dy: Int) {
            ShellClient.pointer(Pointer.MOVE, dx, dy)
        }

        override fun scroll(v: Int, h: Int) {
            ShellClient.pointer(Pointer.SCROLL, v, h)
        }

        override fun button(code: Int, down: Boolean) {
            ShellClient.pointer(Pointer.BUTTON, code, if (down) 1 else 0)
        }

        override fun stick(x: Float, y: Float) {
            // A right analog stick replaced by a trackpad stays centered; the center bay in
            // Right stick mode must not silently re-enable the replaced right stick axes.
            if (layout?.rightTrackpadRect != null) return
            miniStickX = x
            miniStickY = y
            if (!rsActive) {
                curRx = x
                curRy = y
                emitState()
                invalidate()
            }
        }

        override fun haptic(kind: Int) {
            handleTrackpadHaptic(kind)
        }
    }

    private val miniTrackpad = GamepadTrackpad(miniSink)

    // Analog-as-trackpad zones reuse GamepadTrackpad but always run in mouse mode, even when
    // the center bay is configured as a right stick. They only emit virtual pointer events.
    private val leftSink = object : TrackpadSink {
        override fun move(dx: Int, dy: Int) {
            ShellClient.pointer(Pointer.MOVE, dx, dy)
        }

        override fun scroll(v: Int, h: Int) {
            ShellClient.pointer(Pointer.SCROLL, v, h)
        }

        override fun button(code: Int, down: Boolean) {
            ShellClient.pointer(Pointer.BUTTON, code, if (down) 1 else 0)
        }

        override fun stick(x: Float, y: Float) {
            // Analog trackpads never drive a stick.
        }

        override fun haptic(kind: Int) {
            handleTrackpadHaptic(kind)
        }
    }

    private val rightSink = object : TrackpadSink {
        override fun move(dx: Int, dy: Int) {
            ShellClient.pointer(Pointer.MOVE, dx, dy)
        }

        override fun scroll(v: Int, h: Int) {
            ShellClient.pointer(Pointer.SCROLL, v, h)
        }

        override fun button(code: Int, down: Boolean) {
            ShellClient.pointer(Pointer.BUTTON, code, if (down) 1 else 0)
        }

        override fun stick(x: Float, y: Float) {
            // Analog trackpads never drive a stick.
        }

        override fun haptic(kind: Int) {
            handleTrackpadHaptic(kind)
        }
    }

    private val leftTrackpadModel = GamepadTrackpad(leftSink).apply {
        outputMode = GamepadTrackpad.MODE_MOUSE
    }

    private val rightTrackpadModel = GamepadTrackpad(rightSink).apply {
        outputMode = GamepadTrackpad.MODE_MOUSE
    }

    private fun handleTrackpadHaptic(kind: Int) {
        when (kind) {
            GamepadTrackpad.HAPTIC_TICK -> haptic(HapticEvent.TICK)
            GamepadTrackpad.HAPTIC_CLICK -> haptic(HapticEvent.BTN_DOWN)
            GamepadTrackpad.HAPTIC_SNAP -> {
                haptic(HapticEvent.SNAP)
                invalidate()
            }
        }
    }

    private val miniFrame = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            miniTrackpad.onFrame(now)
            leftTrackpadModel.onFrame(now)
            rightTrackpadModel.onFrame(now)
            if (miniTrackpad.needsFrames || leftTrackpadModel.needsFrames || rightTrackpadModel.needsFrames) {
                postOnAnimation(this)
            }
        }
    }

    // Timed holds (Guide 250ms, Back lock/unlock 450ms)
    private var guidePointerId = -1
    private var guideStartMs = 0L
    private var guideFired = false

    private var backPointerId = -1
    private var backStartMs = 0L
    private var backFired = false

    private var lastDetentHapticMs = 0L

    // Pre-allocated offscreen chassis bitmap cache (keyed on layout provenance, not live Prefs)
    private var chassisBmp: Bitmap? = null
    private var retiredChassisBmp: Bitmap? = null
    private var chassisW = -1
    private var chassisH = -1
    private var chassisInsetL = 0f
    private var chassisInsetT = 0f
    private var chassisInsetR = 0f
    private var chassisInsetB = 0f
    private var chassisPresetOrdinal = -1
    private var chassisEpoch = -1
    private var chassisOledStage = -1
    private var chassisThemeId: String? = null
    private var chassisBayPresent = false

    // Paints & reusable primitives (zero allocations in onDraw)
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = monoBold
    }
    private val fm = Paint.FontMetrics()
    private val rectF = RectF()
    private val path = Path()
    private val stickCapOut = FloatArray(2)

    // Haptics (Android 13+ linear primitives with clean HapticFeedbackConstants fallback)
    private val vibrator: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) {
            ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Vibrator::class.java)
        }
    } catch (_: Throwable) { null }

    private val supportsPrimitives: Boolean = try {
        val v = vibrator
        Build.VERSION.SDK_INT >= 31 && v != null && v.hasVibrator() &&
            v.areAllPrimitivesSupported(
                VibrationEffect.Composition.PRIMITIVE_CLICK,
                VibrationEffect.Composition.PRIMITIVE_TICK,
                VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                VibrationEffect.Composition.PRIMITIVE_THUD,
            )
    } catch (_: Throwable) { false }

    private val supportsAmplitude: Boolean = try {
        val v = vibrator
        v != null && v.hasVibrator() && v.hasAmplitudeControl()
    } catch (_: Throwable) { false }

    private var rumbleActive = false
    private var rumbleAmplitude = 0

    private val rumbleWatchdog = Runnable {
        if (rumbleActive) stopRumble()
    }

    private fun systemVibratesInputDevices(): Boolean = try {
        Settings.System.getInt(context.contentResolver, "vibrate_input_devices", 0) == 1
    } catch (_: Throwable) { false }

    /**
     * Apply game-driven force feedback from the virtual gamepad (strong/weak 0..100, mixed to a single
     * phone motor). The physical phone vibrates continuously until a zero report, lifecycle stop, or watchdog.
     */
    fun setRumble(strong: Int, weak: Int) {
        val s = strong.coerceIn(0, 100)
        val w = weak.coerceIn(0, 100)
        val level = maxOf(s, w)
        val v = vibrator
        val hasVibrator = try {
            v != null && v.hasVibrator()
        } catch (_: Throwable) { false }
        if (!HapticsPolicy.rumbleEnabled(Prefs.gamepadRumble, level, hasVibrator, systemVibratesInputDevices()) || v == null) {
            stopRumble()
            return
        }
        val amp = ((level * 255 + 50) / 100).coerceIn(1, 255)
        if (rumbleActive && amp == rumbleAmplitude) {
            removeCallbacks(rumbleWatchdog)
            postDelayed(rumbleWatchdog, RUMBLE_WATCHDOG_MS)
            return
        }
        val effect = try {
            if (supportsAmplitude) {
                VibrationEffect.createWaveform(longArrayOf(1000L, 1000L), intArrayOf(amp, amp), 0)
            } else {
                VibrationEffect.createOneShot(RUMBLE_WATCHDOG_MS, VibrationEffect.DEFAULT_AMPLITUDE)
            }
        } catch (_: Throwable) { null } ?: return
        try {
            val attrs = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA)
            v.vibrate(effect, attrs)
            rumbleActive = true
            rumbleAmplitude = amp
            removeCallbacks(rumbleWatchdog)
            postDelayed(rumbleWatchdog, RUMBLE_WATCHDOG_MS)
        } catch (_: Throwable) {
            stopRumble()
        }
    }

    fun stopRumble() {
        removeCallbacks(rumbleWatchdog)
        val wasActive = rumbleActive
        rumbleActive = false
        rumbleAmplitude = 0
        if (wasActive) {
            try { vibrator?.cancel() } catch (_: Throwable) {}
        }
    }

    private val holdRefreshTask = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            var needMore = false
            if (guidePointerId != -1 && !guideFired) {
                if (now - guideStartMs >= GUIDE_HOLD_MS) {
                    guideFired = true
                    haptic(HapticEvent.CONFIRM)
                    emitState()
                } else {
                    needMore = true
                }
                invalidate()
            }
            if (backPointerId != -1 && !backFired) {
                if (now - backStartMs >= BACK_HOLD_MS) {
                    backFired = true
                    locked = !locked
                    haptic(if (locked) HapticEvent.SNAP else HapticEvent.CONFIRM)
                    invalidate()
                } else {
                    needMore = true
                    invalidate()
                }
            }
            if (needMore) postDelayed(this, 32L)
        }
    }

    private fun rescheduleHoldRefresh() {
        removeCallbacks(holdRefreshTask)
        val guidePending = guidePointerId != -1 && !guideFired
        val backPending = backPointerId != -1 && !backFired
        if (guidePending || backPending) postDelayed(holdRefreshTask, 32L)
    }

    private enum class HapticEvent {
        BTN_DOWN, BTN_UP, BUMPER_DOWN, TICK, LOW_TICK, RIM_THUD, CLICK_HEAVY, CONFIRM, SNAP
    }

    private fun haptic(ev: HapticEvent) {
        if (!HapticsPolicy.localEnabled(Prefs.touchpadHaptics, rumbleActive)) return
        if (supportsPrimitives) {
            val v = vibrator
            if (v != null) {
                val comp = VibrationEffect.startComposition()
                when (ev) {
                    HapticEvent.BTN_DOWN -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.62f)
                    HapticEvent.BTN_UP -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.25f)
                    HapticEvent.BUMPER_DOWN -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.78f)
                    HapticEvent.TICK -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.42f)
                    HapticEvent.LOW_TICK -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.22f)
                    HapticEvent.RIM_THUD -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.35f)
                    HapticEvent.CLICK_HEAVY -> {
                        comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.85f)
                        comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.55f, 12)
                    }
                    HapticEvent.CONFIRM -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.7f)
                    HapticEvent.SNAP -> comp.addPrimitive(VibrationEffect.Composition.PRIMITIVE_THUD, 0.6f)
                }
                try {
                    v.vibrate(comp.compose())
                    return
                } catch (_: Throwable) {
                    // Fall through to HapticFeedbackConstants (e.g. VIBRATE permission missing)
                }
            }
        }
        val flag = when (ev) {
            HapticEvent.BTN_DOWN -> HapticFeedbackConstants.KEYBOARD_TAP
            HapticEvent.BTN_UP, HapticEvent.LOW_TICK -> return
            HapticEvent.BUMPER_DOWN -> HapticFeedbackConstants.CONTEXT_CLICK
            HapticEvent.TICK -> HapticFeedbackConstants.CLOCK_TICK
            HapticEvent.RIM_THUD, HapticEvent.SNAP -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.CONTEXT_CLICK
            HapticEvent.CLICK_HEAVY -> HapticFeedbackConstants.LONG_PRESS
            HapticEvent.CONFIRM -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP
        }
        performHapticFeedback(flag)
    }

    // ---- External state & configuration sync ----

    fun setSafeInsets(left: Int, top: Int, right: Int, bottom: Int) {
        val l = left.toFloat()
        val t = top.toFloat()
        val r = right.toFloat()
        val b = bottom.toFloat()
        if (insetL != l || insetT != t || insetR != r || insetB != b) {
            insetL = l; insetT = t; insetR = r; insetB = b
            recomputeLayout()
            syncTrackpadConfig()
            syncTrackpadBounds()
            invalidate()
        }
    }

    /**
     * Set the physical hole regions (stage coordinates == view-local coordinates because the
     * gamepad fills the stage). Stored as a defensive copy; a change only invalidates because
     * holes are punched at draw time over the chassis bitmap rather than changing the layout.
     */
    fun setMaskHoles(holes: List<DisplayMask.Hole>) {
        val copy = holes.toList()
        if (copy != maskHoles) {
            maskHoles = copy
            invalidate()
        }
    }

    /** True when (x, y) is inside (or within [pad] of) any physical hole. Finite-safe. */
    private fun inMaskHole(x: Float, y: Float, pad: Float): Boolean {
        if (!x.isFinite() || !y.isFinite()) return false
        val extra = if (pad.isFinite()) pad.coerceAtLeast(0f) else 0f
        for (hole in maskHoles) {
            val circle = hole.circle
            if (circle != null) {
                if (circle.cx.isFinite() && circle.cy.isFinite() && circle.r.isFinite() && circle.r >= 0f &&
                    circle.contains(x, y, extra)
                ) {
                    return true
                }
            } else {
                val r = hole.rect
                if (r.l.isFinite() && r.t.isFinite() && r.r.isFinite() && r.b.isFinite() &&
                    r.contains(x, y, extra)
                ) {
                    return true
                }
            }
        }
        return false
    }

    fun setOledStage(stage: Int) {
        if (oledStage != stage) {
            oledStage = stage
            invalidate()
        }
    }

    fun setHidReady(ready: Boolean) {
        if (hidReady != ready) {
            hidReady = ready
            invalidate()
        }
    }

    fun isHidReady(): Boolean = hidReady

    private fun finiteUnit(v: Float): Float = if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f

    /**
     * Feed additive motion controls: gyro aim (right stick X/Y) and tilt steering (left stick X).
     * Sensor samples arrive at about 50 Hz, so each real change emits one HID state immediately;
     * unchanged values (including still sensors) are ignored. Zeroing through this method stops
     * motion without touching the physical sticks, and works even when an analog region has been
     * replaced by a trackpad (its physical axes are centered, motion still drives the target).
     */
    fun setMotionInputs(gyroX: Float, gyroY: Float, tiltX: Float) {
        val gx = finiteUnit(gyroX)
        val gy = finiteUnit(gyroY)
        val tx = finiteUnit(tiltX)
        if (abs(gx - motionGyroX) < 1e-4f &&
            abs(gy - motionGyroY) < 1e-4f &&
            abs(tx - motionTiltX) < 1e-4f
        ) return
        motionGyroX = gx
        motionGyroY = gy
        motionTiltX = tx
        emitState()
    }

    fun refreshConfig() {
        if (!Prefs.gamepadRumble) stopRumble()
        val unlatched = !Prefs.gamepadL3Latch && l3Latched
        if (unlatched) l3Latched = false
        val prevMapping = mappingKey
        val oldLayout = layout
        syncTrackpadConfig()
        recomputeLayout()
        syncTrackpadBounds()
        releaseAllTrackpadSlots()
        val newMapping = currentMappingKey()
        val mappingChanged = prevMapping != -1 && prevMapping != newMapping
        if (mappingChanged) cancelAll()
        // Disabled motion channels are cleared defensively so a stale sample can never linger.
        var motionCleared = false
        if (!Prefs.gamepadGyroAim && (motionGyroX != 0f || motionGyroY != 0f)) {
            motionGyroX = 0f; motionGyroY = 0f; motionCleared = true
        }
        if (!Prefs.gamepadTiltSteer && motionTiltX != 0f) {
            motionTiltX = 0f; motionCleared = true
        }
        mappingKey = newMapping
        if (unlatched || mappingChanged || layout != oldLayout || motionCleared) emitState()
        invalidate()
    }

    private fun activePreset(): GamepadPreset =
        GamepadPreset.entries.getOrElse(Prefs.gamepadPreset) { GamepadPreset.XBOX }

    private fun activeCurve(): StickCurve =
        StickCurve.entries.getOrElse(Prefs.gamepadCurve) { StickCurve.BALANCED }

    private fun activeTriggerMode(): TriggerMode =
        TriggerMode.entries.getOrElse(Prefs.gamepadTriggerMode) { TriggerMode.QUICK_FULL }

    private fun activeDpadBias(): DpadBias =
        DpadBias.entries.getOrElse(Prefs.gamepadDpadBias) { DpadBias.EIGHT_WAY }

    private fun currentMappingKey(): Int {
        var k = activePreset().ordinal
        k = k * 2 + (if (Prefs.gamepadSwapShoulders) 1 else 0)
        k = k * 2 + (if (Prefs.gamepadMiniPad) 1 else 0)
        k = k * 2 + Prefs.gamepadMiniPadMode.coerceIn(0, 1)
        k = k * 4 + Prefs.gamepadAnalogTrackpad.coerceIn(0, 3)
        return k
    }

    private fun recomputeLayout(cancelOnChange: Boolean = true) {
        if (width <= 0 || height <= 0) return
        val preset = activePreset()
        val l = GamepadLayout.compute(
            width = width.toFloat(),
            height = height.toFloat(),
            insetL = insetL,
            insetT = insetT,
            insetR = insetR,
            insetB = insetB,
            preset = preset,
            swapShoulders = Prefs.gamepadSwapShoulders,
            trackpadEnabled = Prefs.gamepadMiniPad,
            padButton = false,
            analogTrackpad = Prefs.gamepadAnalogTrackpad,
        )
        val old = layout
        val oldPreset = layoutPreset
        val oldMiniPad = layoutMiniPadEnabled
        layout = l
        layoutPreset = preset
        layoutMiniPadEnabled = Prefs.gamepadMiniPad
        if (old == null || old != l || oldPreset != preset || oldMiniPad != layoutMiniPadEnabled) {
            layoutEpoch++
        }
        dpadGeom = dpadGeometry(l.dpad)
        if (old != null && old != l && cancelOnChange) {
            // Layout geometry changed: release active pointers and re-anchor cleanly.
            cancelAll()
        }
        if (!lsActive) {
            lsOriginX = l.leftStick.cx; lsOriginY = l.leftStick.cy
            lsKnobX = l.leftStick.cx; lsKnobY = l.leftStick.cy
        }
        if (!rsActive) {
            rsOriginX = l.rightStick.cx; rsOriginY = l.rightStick.cy
            rsKnobX = l.rightStick.cx; rsKnobY = l.rightStick.cy
        }
    }

    private fun applyPointerConfig(t: GamepadTrackpad) {
        t.density = resources.displayMetrics.density
        t.sensitivityPct = Prefs.touchpadSensitivity
        t.acceleration = Prefs.touchpadAccel
        t.naturalScroll = Prefs.touchpadNaturalScroll
        t.scrollSpeedPct = Prefs.touchpadScrollSpeed
        t.inertia = Prefs.touchpadInertia
        t.tapClick = Prefs.touchpadTapClick
        t.applyConfig()
    }

    private fun syncTrackpadConfig() {
        val densityNow = resources.displayMetrics.density
        miniTrackpad.density = densityNow
        miniTrackpad.sensitivityPct = Prefs.touchpadSensitivity
        miniTrackpad.acceleration = Prefs.touchpadAccel
        miniTrackpad.naturalScroll = Prefs.touchpadNaturalScroll
        miniTrackpad.scrollSpeedPct = Prefs.touchpadScrollSpeed
        miniTrackpad.inertia = Prefs.touchpadInertia
        miniTrackpad.tapClick = Prefs.touchpadTapClick
        miniTrackpad.deadzone = Prefs.gamepadDeadzone / 100f
        miniTrackpad.gamma = activeCurve().gamma
        val mode = Prefs.gamepadMiniPadMode.coerceIn(0, 1)
        val modeChanged = miniTrackpad.outputMode != mode
        miniTrackpad.applyConfig()
        if (modeChanged) {
            miniTrackpad.setMode(mode)
            miniStickX = 0f
            miniStickY = 0f
            if (!rsActive) {
                curRx = 0f
                curRy = 0f
            }
            emitState()
        }
        applyPointerConfig(leftTrackpadModel)
        if (leftTrackpadModel.outputMode != GamepadTrackpad.MODE_MOUSE) {
            leftTrackpadModel.setMode(GamepadTrackpad.MODE_MOUSE)
        }
        applyPointerConfig(rightTrackpadModel)
        if (rightTrackpadModel.outputMode != GamepadTrackpad.MODE_MOUSE) {
            rightTrackpadModel.setMode(GamepadTrackpad.MODE_MOUSE)
        }
    }

    private fun syncTrackpadBounds() {
        val l = layout
        val bay = l?.centerBay
        if (bay != null) {
            miniTrackpad.setBounds(bay.l, bay.t, bay.r, bay.b)
        } else {
            releaseZoneSlots(ROLE_MINI_PAD)
        }
        val leftRect = l?.leftTrackpadRect
        if (leftRect != null) {
            leftTrackpadModel.setBounds(leftRect.l, leftRect.t, leftRect.r, leftRect.b)
        } else {
            releaseZoneSlots(ROLE_LEFT_PAD)
        }
        val rightRect = l?.rightTrackpadRect
        if (rightRect != null) {
            rightTrackpadModel.setBounds(rightRect.l, rightRect.t, rightRect.r, rightRect.b)
        } else {
            releaseZoneSlots(ROLE_RIGHT_PAD)
        }
        if (bay == null && leftRect == null && rightRect == null) removeCallbacks(miniFrame)
    }

    private fun scheduleTrackpadFramesIfNeeded() {
        if (!miniTrackpad.needsFrames && !leftTrackpadModel.needsFrames && !rightTrackpadModel.needsFrames) return
        removeCallbacks(miniFrame)
        postOnAnimation(miniFrame)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeLayout()
        syncTrackpadConfig()
        syncTrackpadBounds()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            cancelAll()
            stopRumble()
            removeCallbacks(miniFrame)
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            cancelAll()
            stopRumble()
            removeCallbacks(miniFrame)
        }
    }

    override fun onDetachedFromWindow() {
        cancelAll()
        stopRumble()
        removeCallbacks(miniFrame)
        chassisBmp?.let { if (!it.isRecycled) it.recycle() }
        chassisBmp = null
        retiredChassisBmp?.let { if (!it.isRecycled) it.recycle() }
        retiredChassisBmp = null
        chassisW = -1
        chassisH = -1
        chassisEpoch = -1
        chassisPresetOrdinal = -1
        chassisOledStage = -1
        chassisThemeId = null
        chassisBayPresent = false
        super.onDetachedFromWindow()
    }

    fun isInteracting(): Boolean {
        for (s in slots) if (s.id != -1) return true
        return false
    }

    fun isLocked(): Boolean = locked

    fun setLocked(value: Boolean) {
        if (locked != value) {
            locked = value
            invalidate()
        }
    }

    fun cancelAll() {
        removeCallbacks(holdRefreshTask)
        removeCallbacks(miniFrame)
        for (slot in slots) {
            slot.id = -1
            slot.role = ROLE_NONE
            slot.mask = 0
            slot.value = 0f
            slot.doubleClickActive = false
            slot.major = 0f
            slot.moved = false
        }
        guidePointerId = -1; guideFired = false
        backPointerId = -1; backFired = false
        l3Latched = false
        lsActive = false; rsActive = false
        lsClickLit = false; rsClickLit = false
        miniTrackpad.reset()
        leftTrackpadModel.reset()
        rightTrackpadModel.reset()
        miniStickX = 0f; miniStickY = 0f
        curButtons = 0; curDpadMask = 0
        curLx = 0f; curLy = 0f
        curRx = 0f; curRy = 0f
        curLt = 0f; curRt = 0f
        motionGyroX = 0f; motionGyroY = 0f; motionTiltX = 0f
        layout?.let { l ->
            lsOriginX = l.leftStick.cx; lsOriginY = l.leftStick.cy
            lsKnobX = l.leftStick.cx; lsKnobY = l.leftStick.cy
            rsOriginX = l.rightStick.cx; rsOriginY = l.rightStick.cy
            rsKnobX = l.rightStick.cx; rsKnobY = l.rightStick.cy
        }
        ShellClient.gamepadReset()
        invalidate()
    }

    // ---- Touch Hit-Testing & Multi-Touch Engine (Zero Heap Allocations) ----

    private fun allocSlot(pid: Int): PointerSlot? {
        for (s in slots) if (s.id == pid) return s
        for (s in slots) if (s.id == -1) return s
        return null
    }

    private fun findSlot(pid: Int): PointerSlot? {
        for (s in slots) if (s.id == pid) return s
        return null
    }

    private fun isRoleHeld(role: Int): Boolean {
        for (s in slots) if (s.id != -1 && s.role == role) return true
        return false
    }

    private fun hasOtherActivePointer(pid: Int): Boolean {
        for (s in slots) if (s.id != -1 && s.id != pid) return true
        return false
    }

    private fun hasHeldControlExcept(pid: Int): Boolean =
        lsActive || rsActive || hasOtherActivePointer(pid)

    private fun roleSlotCount(role: Int): Int {
        var c = 0
        for (s in slots) if (s.id != -1 && s.role == role) c++
        return c
    }

    /** Gather all active pointers for [role] into the shared trackpad buffers; returns count. */
    private fun gatherZoneSlots(role: Int, target: PointerSlot?): Int {
        var n = 0
        var targetIdx = -1
        for (s in slots) {
            if (s.id != -1 && s.role == role) {
                if (s === target) targetIdx = n
                miniXs[n] = s.lastX
                miniYs[n] = s.lastY
                miniMajors[n] = s.major
                n++
            }
        }
        miniTargetIndex = targetIdx
        return n
    }

    private fun clearSlot(s: PointerSlot) {
        s.id = -1
        s.role = ROLE_NONE
        s.mask = 0
        s.value = 0f
        s.doubleClickActive = false
        s.major = 0f
        s.moved = false
    }

    /** Release one trackpad zone's pointer slots and reset its gesture model. */
    private fun releaseZoneSlots(role: Int) {
        for (s in slots) {
            if (s.id != -1 && s.role == role) clearSlot(s)
        }
        when (role) {
            ROLE_MINI_PAD -> miniTrackpad.reset()
            ROLE_LEFT_PAD -> leftTrackpadModel.reset()
            ROLE_RIGHT_PAD -> rightTrackpadModel.reset()
        }
    }

    private fun releaseAllTrackpadSlots() {
        releaseZoneSlots(ROLE_MINI_PAD)
        releaseZoneSlots(ROLE_LEFT_PAD)
        releaseZoneSlots(ROLE_RIGHT_PAD)
        removeCallbacks(miniFrame)
    }

    private fun hitTestRole(x: Float, y: Float, l: GamepadLayout): Int {
        // Never start a new control on or immediately around the physical punch-hole. Existing
        // held gestures keep tracking (hitTestRole is only used for new pointer downs / re-hits).
        if (inMaskHole(x, y, dp(4f))) return ROLE_NONE
        // 1. Top control row: Back/KB (tap exit, hold 450ms lock) + Settings/SET
        // (exact bounds; ignore a second finger on an already-held button)
        if (l.backBtn.contains(x, y, dp(3f))) return if (isRoleHeld(ROLE_TOP_BACK)) ROLE_NONE else ROLE_TOP_BACK
        if (l.settingsBtn.contains(x, y, dp(3f))) return if (isRoleHeld(ROLE_TOP_SETTINGS)) ROLE_NONE else ROLE_TOP_SETTINGS

        // 2. Shoulders & Triggers (generous top bevel hit)
        val shPad = dp(6f)
        if (l.l2Rect.contains(x, y, shPad) && !isRoleHeld(ROLE_L2)) return ROLE_L2
        if (l.l1Rect.contains(x, y, shPad) && !isRoleHeld(ROLE_L1)) return ROLE_L1
        if (l.r1Rect.contains(x, y, shPad) && !isRoleHeld(ROLE_R1)) return ROLE_R1
        if (l.r2Rect.contains(x, y, shPad) && !isRoleHeld(ROLE_R2)) return ROLE_R2

        // 3. Control row stick clicks & meta buttons: L3, R3, Select, Guide, Start
        val btnPad = dp(5f)
        if (l.l3Rect.contains(x, y, btnPad) && !isRoleHeld(ROLE_L3)) return ROLE_L3
        if (l.r3Rect.contains(x, y, btnPad) && !isRoleHeld(ROLE_R3)) return ROLE_R3
        if (l.selectRect.contains(x, y, btnPad) && !isRoleHeld(ROLE_SELECT)) return ROLE_SELECT
        if (l.guideRect.contains(x, y, btnPad) && !isRoleHeld(ROLE_GUIDE)) return ROLE_GUIDE
        if (l.startRect.contains(x, y, btnPad) && !isRoleHeld(ROLE_START)) return ROLE_START

        // Top-center middle trackpad bay + optional analog-as-trackpad zones (2 pointers each)
        if (Prefs.gamepadMiniPad) {
            val bay = l.centerBay
            if (bay != null && bay.contains(x, y) && roleSlotCount(ROLE_MINI_PAD) < MAX_MINI_POINTERS) return ROLE_MINI_PAD
        }
        val leftTp = l.leftTrackpadRect
        if (leftTp != null && leftTp.contains(x, y)) {
            return if (roleSlotCount(ROLE_LEFT_PAD) < MAX_MINI_POINTERS) ROLE_LEFT_PAD else ROLE_NONE
        }
        val rightTp = l.rightTrackpadRect
        if (rightTp != null && rightTp.contains(x, y)) {
            return if (roleSlotCount(ROLE_RIGHT_PAD) < MAX_MINI_POINTERS) ROLE_RIGHT_PAD else ROLE_NONE
        }

        // 5. Primary & Secondary wing controls (Voronoi tie-break between adjacent wings)
        val pad = l.capturePad
        val lsDistSq = l.leftStick.distSq(x, y)
        val dpDistSq = l.dpad.distSq(x, y)
        val rsDistSq = l.rightStick.distSq(x, y)
        val fcDistSq = l.faceCluster.distSq(x, y)

        val leftPadOn = l.leftTrackpadRect != null
        val rightPadOn = l.rightTrackpadRect != null
        val inLs = !leftPadOn && !isRoleHeld(ROLE_LS) && l.leftStick.contains(x, y, pad)
        val dpadCapturePad = minOf(l.capturePad, l.dpad.r * 0.12f)
        val inDp = !isRoleHeld(ROLE_DPAD) && dpadGeom.hitTest(x, y, dpadCapturePad)
        if (inLs && inDp) return if (lsDistSq <= dpDistSq) ROLE_LS else ROLE_DPAD
        if (inLs) return ROLE_LS
        if (inDp) return ROLE_DPAD

        // A replaced analog stick never participates in stick/face/dpad routing.
        val inRs = !rightPadOn && !isRoleHeld(ROLE_RS) && l.rightStick.contains(x, y, pad)
        // Face cluster allows up to 2 simultaneous pointers for claw grip.
        var faceCount = 0
        for (s in slots) if (s.id != -1 && s.role == ROLE_FACE) faceCount++
        val inFc = faceCount < 2 && l.faceCluster.contains(x, y, pad)
        if (inRs && inFc) return if (rsDistSq <= fcDistSq) ROLE_RS else ROLE_FACE
        if (inFc) return ROLE_FACE
        if (inRs) return ROLE_RS

        return ROLE_NONE
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (oledStage == 2) {
            onWakeFromBlackout()
            return true
        }
        val l = layout ?: return true
        val now = SystemClock.uptimeMillis()
        onIdleActivity()

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = e.actionIndex
                val pid = e.getPointerId(idx)
                val x = e.getX(idx)
                val y = e.getY(idx)

                // Reject palm rest on bottom outer corners (never affects already-active pointers)
                if (GamepadMath.isPalmCorner(x, y, l)) return true
                val bottomPalmBand = y > l.y0 + l.h - l.palmCornerH * 1.5f
                if (bottomPalmBand && e.getTouchMajor(idx) > dp(28f) && (x < l.x0 + dp(28f) || x > l.x0 + l.w - dp(28f))) return true

                val role = hitTestRole(x, y, l)
                if (role == ROLE_NONE) return true
                val slot = allocSlot(pid) ?: return true

                slot.id = pid
                slot.role = role
                slot.downX = x
                slot.downY = y
                slot.lastX = x
                slot.lastY = y
                slot.major = e.getTouchMajor(idx)
                slot.downTime = now
                slot.moved = false
                slot.doubleClickActive = false
                slot.mask = 0
                slot.value = 0f
                slot.rimArmed = true
                slot.deadzoneExited = false
                slot.triggerDetent = 0

                when (role) {
                    ROLE_LS -> {
                        if (now - lastLsTapUp < DOUBLE_TAP_MS) {
                            slot.doubleClickActive = true
                            haptic(HapticEvent.CLICK_HEAVY)
                        } else {
                            haptic(HapticEvent.LOW_TICK)
                        }
                        if (Prefs.gamepadFloatingStick) {
                            val ox = x.coerceIn(l.leftStick.cx - l.stickLeash, l.leftStick.cx + l.stickLeash)
                            val oy = y.coerceIn(l.leftStick.cy - l.stickLeash, l.leftStick.cy + l.stickLeash)
                            slot.originX = ox; slot.originY = oy
                        } else {
                            slot.originX = l.leftStick.cx; slot.originY = l.leftStick.cy
                        }
                        updateStickSlot(slot, x, y, l.stickTravelLeft, isLeft = true)
                    }
                    ROLE_RS -> {
                        if (now - lastRsTapUp < DOUBLE_TAP_MS) {
                            slot.doubleClickActive = true
                            haptic(HapticEvent.CLICK_HEAVY)
                        } else {
                            haptic(HapticEvent.LOW_TICK)
                        }
                        if (Prefs.gamepadFloatingStick) {
                            val ox = x.coerceIn(l.rightStick.cx - l.stickLeash, l.rightStick.cx + l.stickLeash)
                            val oy = y.coerceIn(l.rightStick.cy - l.stickLeash, l.rightStick.cy + l.stickLeash)
                            slot.originX = ox; slot.originY = oy
                        } else {
                            slot.originX = l.rightStick.cx; slot.originY = l.rightStick.cy
                        }
                        updateStickSlot(slot, x, y, l.stickTravelRight, isLeft = false)
                    }
                    ROLE_DPAD -> {
                        val m = GamepadMath.evalDpad(x - l.dpad.cx, y - l.dpad.cy, l.dpad.r, 0, activeDpadBias())
                        slot.mask = m
                        if (m != 0) haptic(HapticEvent.TICK)
                    }
                    ROLE_FACE -> {
                        val m = GamepadMath.evalFaceCluster(x, y, l.faceButtons, l.faceBtnRadius)
                        slot.mask = m
                        if (m != 0) haptic(HapticEvent.BTN_DOWN)
                    }
                    ROLE_L1, ROLE_R1 -> haptic(HapticEvent.BUMPER_DOWN)
                    ROLE_L2, ROLE_R2 -> {
                        val rect = if (role == ROLE_L2) l.l2Rect else l.r2Rect
                        val v = GamepadMath.evalTrigger(y, rect, activeTriggerMode(), l.s)
                        slot.value = v
                        haptic(if (v >= 0.98f) HapticEvent.RIM_THUD else HapticEvent.TICK)
                    }
                    ROLE_L3 -> {
                        if (Prefs.gamepadL3Latch) {
                            l3Latched = !l3Latched
                        }
                        haptic(HapticEvent.CLICK_HEAVY)
                    }
                    ROLE_R3 -> haptic(HapticEvent.CLICK_HEAVY)
                    ROLE_SELECT, ROLE_START -> haptic(HapticEvent.CONFIRM)
                    ROLE_GUIDE -> {
                        guidePointerId = pid
                        guideStartMs = now
                        guideFired = false
                        haptic(HapticEvent.LOW_TICK)
                        rescheduleHoldRefresh()
                    }
                    ROLE_TOP_BACK -> {
                        backPointerId = pid
                        backStartMs = now
                        backFired = false
                        haptic(HapticEvent.LOW_TICK)
                        rescheduleHoldRefresh()
                    }
                    ROLE_TOP_SETTINGS -> {
                        haptic(HapticEvent.TICK)
                    }
                    ROLE_MINI_PAD, ROLE_LEFT_PAD, ROLE_RIGHT_PAD -> {
                        val model = when (role) {
                            ROLE_LEFT_PAD -> leftTrackpadModel
                            ROLE_RIGHT_PAD -> rightTrackpadModel
                            else -> miniTrackpad
                        }
                        val n = gatherZoneSlots(role, slot)
                        val action = if (n <= 1) GamepadTrackpad.DOWN else GamepadTrackpad.POINTER_DOWN
                        model.onTouch(action, n, miniTargetIndex, miniXs, miniYs, miniMajors, now)
                        scheduleTrackpadFramesIfNeeded()
                    }
                }
                emitState()
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                var stateDirty = false
                var visualDirty = false
                for (i in 0 until e.pointerCount) {
                    val pid = e.getPointerId(i)
                    val slot = findSlot(pid) ?: continue
                    val x = e.getX(i)
                    val y = e.getY(i)
                    val moveDist = hypot(x - slot.downX, y - slot.downY)
                    if (!slot.moved && moveDist > slop) slot.moved = true

                    when (slot.role) {
                        ROLE_LS -> {
                            updateStickSlot(slot, x, y, l.stickTravelLeft, isLeft = true)
                            stateDirty = true
                        }
                        ROLE_RS -> {
                            updateStickSlot(slot, x, y, l.stickTravelRight, isLeft = false)
                            stateDirty = true
                        }
                        ROLE_DPAD -> {
                            val next = GamepadMath.evalDpad(
                                x - l.dpad.cx,
                                y - l.dpad.cy,
                                l.dpad.r,
                                slot.mask,
                                activeDpadBias(),
                            )
                            if (next != slot.mask) {
                                slot.mask = next
                                if (next != 0) haptic(HapticEvent.TICK)
                                stateDirty = true
                            }
                        }
                        ROLE_FACE -> {
                            val next = if (l.faceCluster.contains(x, y, l.capturePad * 1.35f)) {
                                GamepadMath.evalFaceCluster(x, y, l.faceButtons, l.faceBtnRadius)
                            } else 0
                            if (next != slot.mask) {
                                val added = next and slot.mask.inv()
                                val removed = slot.mask and next.inv()
                                slot.mask = next
                                if (added != 0) haptic(HapticEvent.BTN_DOWN)
                                else if (removed != 0) haptic(HapticEvent.BTN_UP)
                                stateDirty = true
                            }
                        }
                        ROLE_GUIDE -> {
                            if (pid == guidePointerId && !l.guideRect.contains(x, y, dp(12f))) {
                                guidePointerId = -1
                                guideFired = false
                                rescheduleHoldRefresh()
                                slot.id = -1
                                slot.role = ROLE_NONE
                                slot.mask = 0
                                slot.value = 0f
                                slot.doubleClickActive = false
                                stateDirty = true
                            }
                        }
                        ROLE_TOP_BACK -> {
                            if (pid == backPointerId && !l.backBtn.contains(x, y, dp(12f))) {
                                backPointerId = -1
                                backFired = false
                                rescheduleHoldRefresh()
                                slot.id = -1
                                slot.role = ROLE_NONE
                                slot.mask = 0
                                slot.value = 0f
                                slot.doubleClickActive = false
                                stateDirty = true
                            }
                        }
                        ROLE_L2, ROLE_R2 -> {
                            if (activeTriggerMode() == TriggerMode.SLIDE_ANALOG) {
                                val rect = if (slot.role == ROLE_L2) l.l2Rect else l.r2Rect
                                val v = GamepadMath.evalTrigger(y, rect, TriggerMode.SLIDE_ANALOG, l.s)
                                if (v != slot.value) {
                                    slot.value = v
                                    val zone = when {
                                        v >= 0.98f -> 3
                                        v >= 0.75f -> 2
                                        v >= 0.25f -> 1
                                        else -> 0
                                    }
                                    if (zone != slot.triggerDetent && now - lastDetentHapticMs >= 25L) {
                                        slot.triggerDetent = zone
                                        lastDetentHapticMs = now
                                        haptic(if (zone == 3) HapticEvent.RIM_THUD else HapticEvent.TICK)
                                    }
                                    stateDirty = true
                                }
                            }
                        }
                        ROLE_MINI_PAD, ROLE_LEFT_PAD, ROLE_RIGHT_PAD -> {
                            slot.lastX = x
                            slot.lastY = y
                            slot.major = e.getTouchMajor(i)
                            visualDirty = true
                        }
                    }
                }
                var padMoved = false
                for (role in TRACKPAD_ROLES) {
                    if (roleSlotCount(role) > 0) {
                        val model = when (role) {
                            ROLE_LEFT_PAD -> leftTrackpadModel
                            ROLE_RIGHT_PAD -> rightTrackpadModel
                            else -> miniTrackpad
                        }
                        val n = gatherZoneSlots(role, null)
                        model.onTouch(GamepadTrackpad.MOVE, n, -1, miniXs, miniYs, miniMajors, now)
                        padMoved = true
                    }
                }
                if (padMoved) {
                    visualDirty = true
                    scheduleTrackpadFramesIfNeeded()
                }
                if (stateDirty) emitState()
                if (stateDirty || visualDirty) invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = e.actionIndex
                val pid = e.getPointerId(idx)
                val slot = findSlot(pid) ?: return true
                val role = slot.role
                val x = e.getX(idx)
                val y = e.getY(idx)
                val elapsed = now - slot.downTime
                val hadMove = slot.moved

                when (role) {
                    ROLE_LS -> {
                        if (!hadMove && elapsed < DOUBLE_TAP_MS && !slot.doubleClickActive) lastLsTapUp = now
                        lsActive = false
                        lsOriginX = l.leftStick.cx; lsOriginY = l.leftStick.cy
                        lsKnobX = l.leftStick.cx; lsKnobY = l.leftStick.cy
                    }
                    ROLE_RS -> {
                        if (!hadMove && elapsed < DOUBLE_TAP_MS && !slot.doubleClickActive) lastRsTapUp = now
                        rsActive = false
                        rsOriginX = l.rightStick.cx; rsOriginY = l.rightStick.cy
                        rsKnobX = l.rightStick.cx; rsKnobY = l.rightStick.cy
                    }
                    ROLE_FACE -> if (slot.mask != 0) haptic(HapticEvent.BTN_UP)
                    ROLE_GUIDE -> {
                        guidePointerId = -1
                        guideFired = false
                        rescheduleHoldRefresh()
                    }
                    ROLE_TOP_BACK -> {
                        if (pid == backPointerId) {
                            val fired = backFired
                            val wasLocked = locked
                            backPointerId = -1
                            backFired = false
                            rescheduleHoldRefresh()
                            if (!fired && !wasLocked && l.backBtn.contains(x, y, dp(8f))) {
                                slot.id = -1
                                slot.role = ROLE_NONE
                                cancelAll()
                                onBackToKeyboard()
                                return true
                            }
                        }
                    }
                    ROLE_TOP_SETTINGS -> {
                        if (l.settingsBtn.contains(x, y, dp(8f))) {
                            if (hasHeldControlExcept(pid)) cancelAll()
                            onOpenSettings()
                        }
                    }
                    ROLE_MINI_PAD, ROLE_LEFT_PAD, ROLE_RIGHT_PAD -> {
                        slot.lastX = x
                        slot.lastY = y
                        slot.major = e.getTouchMajor(idx)
                        val model = when (role) {
                            ROLE_LEFT_PAD -> leftTrackpadModel
                            ROLE_RIGHT_PAD -> rightTrackpadModel
                            else -> miniTrackpad
                        }
                        val n = gatherZoneSlots(role, slot)
                        val action = if (n <= 1) GamepadTrackpad.UP else GamepadTrackpad.POINTER_UP
                        model.onTouch(action, n, miniTargetIndex, miniXs, miniYs, miniMajors, now)
                        scheduleTrackpadFramesIfNeeded()
                    }
                }

                slot.id = -1
                slot.role = ROLE_NONE
                slot.mask = 0
                slot.value = 0f
                slot.doubleClickActive = false
                slot.major = 0f
                slot.moved = false
                emitState()
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                miniTrackpad.reset()
                leftTrackpadModel.reset()
                rightTrackpadModel.reset()
                cancelAll()
                return true
            }
        }
        return true
    }

    private fun updateStickSlot(slot: PointerSlot, x: Float, y: Float, travelR: Float, isLeft: Boolean) {
        val l = layout ?: return
        val center = if (isLeft) l.leftStick else l.rightStick

        // Soft-follow leash if thumb pulls past 1.35 * travelR in floating mode
        if (Prefs.gamepadFloatingStick) {
            val dx0 = x - slot.originX
            val dy0 = y - slot.originY
            val dist0 = hypot(dx0, dy0)
            val pullStart = travelR * 1.35f
            if (dist0 > pullStart && dist0 > 0.001f) {
                val excess = dist0 - pullStart
                val nx = slot.originX + (dx0 / dist0) * excess
                val ny = slot.originY + (dy0 / dist0) * excess
                slot.originX = nx.coerceIn(center.cx - l.stickLeash, center.cx + l.stickLeash)
                slot.originY = ny.coerceIn(center.cy - l.stickLeash, center.cy + l.stickLeash)
            }
        }

        val dx = x - slot.originX
        val dy = y - slot.originY
        val sample = GamepadMath.evalStick(
            dx = dx,
            dy = dy,
            travelR = travelR,
            deadzone = Prefs.gamepadDeadzone / 100f,
            gamma = activeCurve().gamma,
        )

        if (sample.active && !slot.deadzoneExited) {
            slot.deadzoneExited = true
            haptic(HapticEvent.LOW_TICK)
        } else if (!sample.active) {
            slot.deadzoneExited = false
        }

        if (sample.rawMag >= 0.99f && slot.rimArmed) {
            slot.rimArmed = false
            haptic(HapticEvent.RIM_THUD)
        } else if (sample.rawMag < 0.85f) {
            slot.rimArmed = true
        }

        val dist = hypot(dx, dy)
        val clampedDist = minOf(dist, travelR)
        val kx = if (dist > 0.001f) slot.originX + (dx / dist) * clampedDist else slot.originX
        val ky = if (dist > 0.001f) slot.originY + (dy / dist) * clampedDist else slot.originY

        slot.value = sample.rawMag
        if (isLeft) {
            lsActive = true
            lsOriginX = slot.originX; lsOriginY = slot.originY
            lsKnobX = kx; lsKnobY = ky
            curLx = sample.x; curLy = sample.y
        } else {
            rsActive = true
            rsOriginX = slot.originX; rsOriginY = slot.originY
            rsKnobX = kx; rsKnobY = ky
            curRx = sample.x; curRy = sample.y
        }
    }

    private fun emitState() {
        var btns = if (l3Latched) GamepadHid.BTN_THUMBL else 0
        var dpad = 0
        var lt = 0f
        var rt = 0f
        var lsFound = false
        var rsFound = false
        var lsClick = l3Latched
        var rsClick = false

        for (s in slots) {
            if (s.id == -1) continue
            when (s.role) {
                ROLE_LS -> {
                    lsFound = true
                    if (s.doubleClickActive) {
                        btns = btns or GamepadHid.BTN_THUMBL
                        lsClick = true
                    }
                }
                ROLE_RS -> {
                    rsFound = true
                    if (s.doubleClickActive) {
                        btns = btns or GamepadHid.BTN_THUMBR
                        rsClick = true
                    }
                }
                ROLE_DPAD -> dpad = dpad or s.mask
                ROLE_FACE -> btns = btns or s.mask
                ROLE_L1 -> btns = btns or GamepadHid.BTN_L1
                ROLE_R1 -> btns = btns or GamepadHid.BTN_R1
                ROLE_L2 -> if (s.value > lt) lt = s.value
                ROLE_R2 -> if (s.value > rt) rt = s.value
                ROLE_L3 -> {
                    if (!Prefs.gamepadL3Latch) {
                        btns = btns or GamepadHid.BTN_THUMBL
                        lsClick = true
                    }
                }
                ROLE_R3 -> {
                    btns = btns or GamepadHid.BTN_THUMBR
                    rsClick = true
                }
                ROLE_SELECT -> btns = btns or GamepadHid.BTN_SELECT
                ROLE_START -> btns = btns or GamepadHid.BTN_START
                ROLE_GUIDE -> if (guideFired) btns = btns or GamepadHid.BTN_MODE
            }
        }

        if (!lsFound) { curLx = 0f; curLy = 0f }
        if (!rsFound) {
            if (layout?.rightTrackpadRect != null) {
                curRx = 0f; curRy = 0f
            } else {
                curRx = miniStickX; curRy = miniStickY
            }
        }
        lsClickLit = lsClick
        rsClickLit = rsClick
        curButtons = btns and GamepadHid.VALID_BUTTON_MASK
        curDpadMask = dpad
        curLt = lt
        curRt = rt

        // Additive motion: tilt steering joins the left stick X, gyro aiming joins the right
        // stick X/Y. Both are computed here from the physical base so a touch update, trackpad
        // replacement, or center-trackpad right-stick input can never clobber the motion part.
        val outLx = MotionControls.combineStick(curLx, motionTiltX)
        val outRx = MotionControls.combineStick(curRx, motionGyroX)
        val outRy = MotionControls.combineStick(curRy, motionGyroY)
        // stickVecToU16 normalizes and clamps the final 2D vector into the unit circle.
        val packedL = GamepadHid.stickVecToU16(outLx, curLy)
        val packedR = GamepadHid.stickVecToU16(outRx, outRy)
        ShellClient.gamepad(
            buttons = curButtons,
            hat = GamepadHid.hatFromMask(curDpadMask),
            lx = packedL and 0xFFFF,
            ly = (packedL ushr 16) and 0xFFFF,
            rx = packedR and 0xFFFF,
            ry = (packedR ushr 16) and 0xFFFF,
            lt = GamepadHid.triggerFloatToU15(curLt),
            rt = GamepadHid.triggerFloatToU15(curRt),
        )
    }

    // ---- Pre-baked Static Chassis Bitmap & Event-Driven Canvas Renderer ----

    private fun ensureChassisBitmap(l: GamepadLayout): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val themeId = C.theme.id
        val stealthKey = if (oledStage == 2) 2 else 0
        val bayPresent = l.centerBay != null
        val existing = chassisBmp
        if (existing != null && !existing.isRecycled &&
            width == chassisW && height == chassisH &&
            insetL == chassisInsetL && insetT == chassisInsetT &&
            insetR == chassisInsetR && insetB == chassisInsetB &&
            layoutEpoch == chassisEpoch &&
            layoutPreset.ordinal == chassisPresetOrdinal &&
            stealthKey == chassisOledStage &&
            themeId == chassisThemeId &&
            bayPresent == chassisBayPresent
        ) return existing

        val bmp = try {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return existing?.takeIf { !it.isRecycled }
        }
        bmp.setHasAlpha(false)
        val c = Canvas(bmp)
        val stealth = oledStage == 2

        val bg = if (stealth) Color.BLACK else C.bg.toArgb()
        val well = if (stealth) Color.BLACK else C.code.toArgb()
        val stroke = if (stealth) withAlpha(C.stroke.toArgb(), 48) else C.stroke.toArgb()
        val dim = if (stealth) withAlpha(C.dim.toArgb(), 56) else withAlpha(C.dim.toArgb(), 145)

        c.drawColor(bg)

        // Subtle palm-guard corner hatch marks
        strokePaint.color = withAlpha(dim, if (stealth) 35 else 80)
        strokePaint.strokeWidth = dp(1f)
        for (i in 1..3) {
            val f = i / 4f
            c.drawLine(l.x0 + 2f, l.y0 + l.h - l.palmCornerH * f, l.x0 + l.palmCornerW * f, l.y0 + l.h - 2f, strokePaint)
            c.drawLine(l.x0 + l.w - 2f, l.y0 + l.h - l.palmCornerH * f, l.x0 + l.w - l.palmCornerW * f, l.y0 + l.h - 2f, strokePaint)
        }

        // Stick wells (cardinal ticks; deadzone ring is drawn dynamically in onDraw)
        fun drawStickWell(circle: Circle2) {
            fillPaint.color = well
            c.drawCircle(circle.cx, circle.cy, circle.r, fillPaint)
            strokePaint.color = stroke
            strokePaint.strokeWidth = dp(1f)
            c.drawCircle(circle.cx, circle.cy, circle.r, strokePaint)

            // Cardinal tick marks
            val tick = dp(5f)
            strokePaint.color = dim
            c.drawLine(circle.cx, circle.cy - circle.r, circle.cx, circle.cy - circle.r + tick, strokePaint)
            c.drawLine(circle.cx, circle.cy + circle.r - tick, circle.cx, circle.cy + circle.r, strokePaint)
            c.drawLine(circle.cx - circle.r, circle.cy, circle.cx - circle.r + tick, circle.cy, strokePaint)
            c.drawLine(circle.cx + circle.r - tick, circle.cy, circle.cx + circle.r, circle.cy, strokePaint)
        }

        // Replaced analog stick: rounded-rectangle trackpad surface (well fill, 1dp border,
        // subtle dot-grid, no text) instead of a circular stick well.
        fun drawTrackpadWell(rect: Rect2) {
            val rad = minOf(rect.w, rect.h) * 0.10f
            rectF.set(rect.l, rect.t, rect.r, rect.b)
            fillPaint.color = well
            c.drawRoundRect(rectF, rad, rad, fillPaint)
            strokePaint.color = stroke
            strokePaint.strokeWidth = dp(1f)
            c.drawRoundRect(rectF, rad, rad, strokePaint)
            if (!stealth) {
                path.reset()
                path.addRoundRect(rectF, rad, rad, Path.Direction.CW)
                c.save()
                c.clipPath(path)
                fillPaint.color = withAlpha(dim, 45)
                val step = dp(12f)
                var py = rect.t + step * 0.75f
                while (py < rect.b - dp(3f)) {
                    var px = rect.l + step * 0.75f
                    while (px < rect.r - dp(3f)) {
                        c.drawRect(px, py, px + dp(1.2f), py + dp(1.2f), fillPaint)
                        px += step
                    }
                    py += step
                }
                c.restore()
            }
        }
        val leftTp = l.leftTrackpadRect
        if (leftTp != null) drawTrackpadWell(leftTp) else drawStickWell(l.leftStick)
        val rightTp = l.rightTrackpadRect
        if (rightTp != null) drawTrackpadWell(rightTp) else drawStickWell(l.rightStick)

        // D-pad circular recess
        fillPaint.color = well
        c.drawCircle(l.dpad.cx, l.dpad.cy, l.dpad.r, fillPaint)
        strokePaint.color = stroke
        strokePaint.strokeWidth = dp(1f)
        c.drawCircle(l.dpad.cx, l.dpad.cy, l.dpad.r, strokePaint)

        // ABXY orbital schematic ring connecting button centers
        fillPaint.color = well
        c.drawCircle(l.faceCluster.cx, l.faceCluster.cy, l.faceCluster.r, fillPaint)
        strokePaint.color = stroke
        strokePaint.strokeWidth = dp(1f)
        c.drawCircle(l.faceCluster.cx, l.faceCluster.cy, l.faceCluster.r, strokePaint)
        val orbitR = hypot(l.faceButtons[0].cx - l.faceCluster.cx, l.faceButtons[0].cy - l.faceCluster.cy)
        strokePaint.color = withAlpha(dim, if (stealth) 28 else 75)
        c.drawCircle(l.faceCluster.cx, l.faceCluster.cy, orbitR, strokePaint)

        // Top-center middle trackpad bay frame/recess + subtle dot-grid (baked once, 0 runtime cost)
        l.centerBay?.let { bay ->
            rectF.set(bay.l, bay.t, bay.r, bay.b)
            fillPaint.color = well
            c.drawRect(rectF, fillPaint)
            strokePaint.color = stroke
            strokePaint.strokeWidth = dp(1f)
            c.drawRect(rectF, strokePaint)

            if (!stealth && layoutMiniPadEnabled) {
                fillPaint.color = withAlpha(dim, 45)
                val step = dp(12f)
                var py = bay.t + step
                while (py < bay.b - dp(6f)) {
                    var px = bay.l + step
                    while (px < bay.r - dp(6f)) {
                        c.drawRect(px, py, px + dp(1.2f), py + dp(1.2f), fillPaint)
                        px += step
                    }
                    py += step
                }
            }
        }

        // Retire the previous bitmap safely: keep it alive until the next bake, never recycle in-flight.
        retiredChassisBmp?.let { if (!it.isRecycled) it.recycle() }
        retiredChassisBmp = existing
        chassisBmp = bmp
        chassisW = width
        chassisH = height
        chassisInsetL = insetL
        chassisInsetT = insetT
        chassisInsetR = insetR
        chassisInsetB = insetB
        chassisPresetOrdinal = layoutPreset.ordinal
        chassisEpoch = layoutEpoch
        chassisOledStage = stealthKey
        chassisThemeId = themeId
        chassisBayPresent = bayPresent
        return bmp
    }

    override fun onDraw(canvas: Canvas) {
        val l = layout ?: return
        val stealth = oledStage == 2
        val bmp = ensureChassisBitmap(l)
        if (bmp != null) {
            canvas.drawBitmap(bmp, 0f, 0f, null)
        } else {
            canvas.drawColor(if (stealth) Color.BLACK else C.bg.toArgb())
        }

        val accent = if (stealth) withAlpha(C.accent.toArgb(), 180) else C.accent.toArgb()
        val onAccent = if (stealth) withAlpha(C.text.toArgb(), 245) else C.onAccent.toArgb()
        val surface = if (stealth) Color.BLACK else C.surface.toArgb()
        val field = if (stealth) Color.BLACK else C.field.toArgb()
        val stroke = if (stealth) withAlpha(C.stroke.toArgb(), 55) else C.stroke.toArgb()
        val text = if (stealth) withAlpha(C.text.toArgb(), 110) else C.text.toArgb()
        val dim = if (stealth) withAlpha(C.dim.toArgb(), 75) else C.dim.toArgb()
        val ok = if (stealth) withAlpha(C.ok.toArgb(), 140) else C.ok.toArgb()
        val danger = if (stealth) withAlpha(C.danger.toArgb(), 140) else C.danger.toArgb()

        val now = SystemClock.uptimeMillis()

        // 1. Control row directly under the top-center bay: L3, Back/KB, Settings/SET,
        // Select, Guide/Home, Start, R3 (left to right)
        val backProg = if (backPointerId != -1 && !backFired) ((now - backStartMs).toFloat() / BACK_HOLD_MS).coerceIn(0f, 1f) else 0f
        drawPill(canvas, l.l3Rect, if (l3Latched) "L3*" else "L3", lsClickLit, surface, accent, stroke, text, onAccent, dp(9.5f))
        drawPill(canvas, l.backBtn, if (locked) "LOCKED" else "← KB", locked, field, accent, stroke, text, onAccent, dp(10f), backProg)
        drawPill(canvas, l.settingsBtn, "SET", false, surface, accent, stroke, text, onAccent, dp(9f))

        // Tiny HID connection status pip tucked into the Back button's top-left corner
        fillPaint.color = if (hidReady) ok else danger
        canvas.drawRect(l.backBtn.l + dp(3f), l.backBtn.t + dp(3f), l.backBtn.l + dp(6.5f), l.backBtn.t + dp(6.5f), fillPaint)
        drawPill(canvas, l.selectRect, "⧉", (curButtons and GamepadHid.BTN_SELECT) != 0, surface, accent, stroke, text, onAccent, dp(12f))
        val guideProg = if (guidePointerId != -1 && !guideFired) ((now - guideStartMs).toFloat() / GUIDE_HOLD_MS).coerceIn(0f, 1f) else 0f
        drawPill(canvas, l.guideRect, "◈", (curButtons and GamepadHid.BTN_MODE) != 0, surface, accent, stroke, text, onAccent, dp(12f), guideProg)
        drawPill(canvas, l.startRect, "≡", (curButtons and GamepadHid.BTN_START) != 0, surface, accent, stroke, text, onAccent, dp(12f))
        drawPill(canvas, l.r3Rect, "R3", rsClickLit, surface, accent, stroke, text, onAccent, dp(9.5f))

        // 2. Shoulders & Analog Triggers
        val swap = Prefs.gamepadSwapShoulders
        drawTrigger(canvas, l.l2Rect, "L2", curLt, chamferLeft = !swap, chamferRight = false, surface, accent, stroke, text, onAccent, dim)
        drawTrigger(canvas, l.r2Rect, "R2", curRt, chamferLeft = false, chamferRight = !swap, surface, accent, stroke, text, onAccent, dim)
        drawPill(canvas, l.l1Rect, "L1", (curButtons and GamepadHid.BTN_L1) != 0, surface, accent, stroke, text, onAccent, dp(12f))
        drawPill(canvas, l.r1Rect, "R1", (curButtons and GamepadHid.BTN_R1) != 0, surface, accent, stroke, text, onAccent, dp(12f))

        // 4. D-Pad cross
        drawDpad(canvas, dpadGeom, curDpadMask, surface, accent, stroke, text, onAccent)

        // 5. ABXY Face Buttons + chord bridge line
        drawFaceCluster(canvas, l, curButtons, surface, accent, stroke, text, onAccent)

        // 6. Analog Sticks (a stick replaced by an analog trackpad is skipped) + trackpad zones
        if (l.leftTrackpadRect == null) {
            drawStick(
                canvas, l.leftStick, l.stickTravelLeft,
                lsOriginX, lsOriginY, lsKnobX, lsKnobY, curLx, curLy,
                lsActive, lsClickLit, "L", "L3",
                surface, accent, stroke, text, onAccent, dim,
            )
        }
        if (l.rightTrackpadRect == null) {
            drawStick(
                canvas, l.rightStick, l.stickTravelRight,
                rsOriginX, rsOriginY, rsKnobX, rsKnobY, curRx, curRy,
                rsActive, rsClickLit, "R", "R3",
                surface, accent, stroke, text, onAccent, dim,
            )
        }
        l.leftTrackpadRect?.let { rect ->
            drawAnalogTrackpadOverlay(canvas, rect, ROLE_LEFT_PAD, accent, danger, hidReady)
        }
        l.rightTrackpadRect?.let { rect ->
            drawAnalogTrackpadOverlay(canvas, rect, ROLE_RIGHT_PAD, accent, danger, hidReady)
        }

        // 7. Top-center middle trackpad bay: clean dot-grid surface (no button/pill, NO text anywhere)
        l.centerBay?.let { bay ->
            if (Prefs.gamepadMiniPad && isRoleHeld(ROLE_MINI_PAD)) {
                rectF.set(bay.l, bay.t, bay.r, bay.b)
                strokePaint.color = accent
                strokePaint.strokeWidth = dp(2f)
                canvas.drawRect(rectF, strokePaint)
                canvas.save()
                canvas.clipRect(bay.l, bay.t, bay.r, bay.b)
                fillPaint.color = withAlpha(accent, 220)
                for (s in slots) {
                    if (s.id != -1 && s.role == ROLE_MINI_PAD) {
                        canvas.drawCircle(s.lastX, s.lastY, dp(5f), fillPaint)
                    }
                }
                canvas.restore()
            }
            if (!hidReady) {
                rectF.set(bay.l, bay.t, bay.r, bay.b)
                strokePaint.color = danger
                strokePaint.strokeWidth = dp(2f)
                canvas.drawRect(rectF, strokePaint)
            }
        }

        // 8. Local physical-hole punch: draw the background color over the final frame so the
        // actual punch-hole visually notches the trackpad/stick well/border/dots/overlays beneath
        // it (e.g. left trackpad with the hole on the left edge). No clipping, no side gutters.
        if (maskHoles.isNotEmpty()) {
            fillPaint.color = if (stealth) Color.BLACK else C.bg.toArgb()
            for (hole in maskHoles) {
                val circle = hole.circle
                if (circle != null) {
                    if (circle.cx.isFinite() && circle.cy.isFinite() && circle.r.isFinite() && circle.r > 0f) {
                        canvas.drawCircle(circle.cx, circle.cy, circle.r, fillPaint)
                    }
                } else {
                    val r = hole.rect
                    if (r.l.isFinite() && r.t.isFinite() && r.r.isFinite() && r.b.isFinite() &&
                        r.w > 0f && r.h > 0f
                    ) {
                        rectF.set(r.l, r.t, r.r, r.b)
                        canvas.drawRect(rectF, fillPaint)
                    }
                }
            }
        }
    }

    /**
     * Live analog-as-trackpad overlay: accent rounded border while touched plus touch dots,
     * clipped to the rounded trackpad surface; red border when the virtual pointer helper is
     * not ready. The static chassis already bakes the well fill, border and dot-grid.
     */
    private fun drawAnalogTrackpadOverlay(
        c: Canvas,
        rect: Rect2,
        role: Int,
        accent: Int,
        danger: Int,
        ready: Boolean,
    ) {
        val rad = minOf(rect.w, rect.h) * 0.10f
        if (isRoleHeld(role)) {
            rectF.set(rect.l, rect.t, rect.r, rect.b)
            strokePaint.color = accent
            strokePaint.strokeWidth = dp(2f)
            c.drawRoundRect(rectF, rad, rad, strokePaint)
            path.reset()
            path.addRoundRect(rectF, rad, rad, Path.Direction.CW)
            c.save()
            c.clipPath(path)
            fillPaint.color = withAlpha(accent, 220)
            for (s in slots) {
                if (s.id != -1 && s.role == role) {
                    c.drawCircle(s.lastX, s.lastY, dp(5f), fillPaint)
                }
            }
            c.restore()
        }
        if (!ready) {
            rectF.set(rect.l, rect.t, rect.r, rect.b)
            strokePaint.color = danger
            strokePaint.strokeWidth = dp(2f)
            c.drawRoundRect(rectF, rad, rad, strokePaint)
        }
    }

    private fun drawPill(
        c: Canvas,
        r: Rect2,
        label: String,
        active: Boolean,
        idleFill: Int,
        accent: Int,
        stroke: Int,
        idleText: Int,
        onAccent: Int,
        textSizePx: Float,
        holdProgress: Float = 0f,
    ) {
        rectF.set(r.l, r.t, r.r, r.b)
        fillPaint.color = if (active) accent else idleFill
        c.drawRect(rectF, fillPaint)

        if (holdProgress > 0f) {
            fillPaint.color = if (active) withAlpha(onAccent, 70) else accent
            rectF.set(r.l, r.t, r.l + r.w * holdProgress, r.b)
            c.drawRect(rectF, fillPaint)
            rectF.set(r.l, r.t, r.r, r.b)
        }

        strokePaint.color = if (active || holdProgress > 0f) accent else stroke
        strokePaint.strokeWidth = dp(if (active) 2f else 1f)
        c.drawRect(rectF, strokePaint)

        textPaint.color = if (active || holdProgress > 0.5f) onAccent else idleText
        textPaint.textSize = textSizePx
        textPaint.getFontMetrics(fm)
        val ty = r.cy - (fm.ascent + fm.descent) * 0.5f
        c.drawText(label, r.cx, ty, textPaint)
    }

    private fun drawTrigger(
        c: Canvas,
        r: Rect2,
        label: String,
        value: Float,
        chamferLeft: Boolean,
        chamferRight: Boolean,
        idleFill: Int,
        accent: Int,
        stroke: Int,
        idleText: Int,
        onAccent: Int,
        dim: Int,
    ) {
        val ch = dp(10f).coerceAtMost(r.h * 0.45f)
        path.reset()
        if (chamferLeft) {
            path.moveTo(r.l + ch, r.t)
            path.lineTo(r.r, r.t)
            path.lineTo(r.r, r.b)
            path.lineTo(r.l, r.b)
            path.lineTo(r.l, r.t + ch)
        } else if (chamferRight) {
            path.moveTo(r.l, r.t)
            path.lineTo(r.r - ch, r.t)
            path.lineTo(r.r, r.t + ch)
            path.lineTo(r.r, r.b)
            path.lineTo(r.l, r.b)
        } else {
            path.addRect(r.l, r.t, r.r, r.b, Path.Direction.CW)
        }
        path.close()

        val active = value > 0.01f
        fillPaint.color = if (value >= 0.98f) accent else idleFill
        c.drawPath(path, fillPaint)

        // Analog fill meter pouring top -> bottom (matches sliding downward)
        if (active && value < 0.98f) {
            val fillBottom = triggerFillBottom(r, value)
            c.save()
            c.clipPath(path)
            fillPaint.color = accent
            c.drawRect(r.l, r.t, r.r, fillBottom, fillPaint)
            c.restore()
        }

        // Edge gauge ticks (lit only where the top-down fill actually reaches)
        val gx = if (chamferRight) r.r - dp(6f) else r.l + dp(4f)
        fillPaint.color = if (triggerTick25Lit(value)) onAccent else dim
        c.drawRect(gx, r.t + r.h * 0.25f, gx + dp(2f), r.t + r.h * 0.25f + dp(1.5f), fillPaint)
        fillPaint.color = if (triggerTick75Lit(value)) onAccent else dim
        c.drawRect(gx, r.t + r.h * 0.75f, gx + dp(2f), r.t + r.h * 0.75f + dp(1.5f), fillPaint)

        strokePaint.color = if (active) accent else stroke
        strokePaint.strokeWidth = dp(if (active) 2f else 1f)
        c.drawPath(path, strokePaint)

        textPaint.textSize = dp(12.5f)
        textPaint.getFontMetrics(fm)
        val labelY = r.cy - (fm.ascent + fm.descent) * 0.5f
        if (value.isNaN() || value <= 0.01f) {
            // Idle: whole label on the unfilled surface.
            textPaint.color = idleText
            c.drawText(label, r.cx, labelY, textPaint)
        } else if (value >= 0.98f) {
            // Full: whole label on accent.
            textPaint.color = onAccent
            c.drawText(label, r.cx, labelY, textPaint)
        } else {
            // Partial fill: draw the label in two clipped passes so it stays legible across the fill edge.
            val fillBottom = triggerFillBottom(r, value)
            c.save()
            c.clipPath(path)
            c.save()
            c.clipRect(r.l, r.t, r.r, fillBottom)
            textPaint.color = onAccent
            c.drawText(label, r.cx, labelY, textPaint)
            c.restore()
            c.save()
            c.clipRect(r.l, fillBottom, r.r, r.b)
            textPaint.color = idleText
            c.drawText(label, r.cx, labelY, textPaint)
            c.restore()
            c.restore()
        }
    }

    private fun drawDpad(
        c: Canvas,
        g: DpadGeometry,
        mask: Int,
        surface: Int,
        accent: Int,
        stroke: Int,
        text: Int,
        onAccent: Int,
    ) {
        val up = (mask and GamepadHid.DPAD_UP) != 0
        val dn = (mask and GamepadHid.DPAD_DOWN) != 0
        val lf = (mask and GamepadHid.DPAD_LEFT) != 0
        val rt = (mask and GamepadHid.DPAD_RIGHT) != 0
        val any = up || dn || lf || rt

        // ONE closed symmetric 12-point plus contour
        val pts = g.plusPoints
        path.rewind()
        path.moveTo(pts[0], pts[1])
        var i = 2
        while (i + 1 < pts.size) {
            path.lineTo(pts[i], pts[i + 1])
            i += 2
        }
        path.close()
        fillPaint.color = surface
        c.drawPath(path, fillPaint)

        fun fillArm(arm: Rect2) {
            rectF.set(arm.l, arm.t, arm.r, arm.b)
            fillPaint.color = accent
            c.drawRect(rectF, fillPaint)
        }
        if (up) fillArm(g.up)
        if (dn) fillArm(g.down)
        if (lf) fillArm(g.left)
        if (rt) fillArm(g.right)

        // ONE outline stroke around the whole plus
        strokePaint.color = if (any) accent else stroke
        strokePaint.strokeWidth = dp(if (any) 2f else 1f)
        c.drawPath(path, strokePaint)

        // Center hub ring
        strokePaint.color = if (any) withAlpha(accent, 110) else withAlpha(stroke, 170)
        strokePaint.strokeWidth = dp(1f)
        c.drawCircle(g.cx, g.cy, g.hubR, strokePaint)

        // Vector triangle arrows (no text glyphs)
        fun drawArrow(a: DpadArrow, active: Boolean) {
            path.rewind()
            path.moveTo(a.tipX, a.tipY)
            path.lineTo(a.baseAX, a.baseAY)
            path.lineTo(a.baseBX, a.baseBY)
            path.close()
            fillPaint.color = if (active) onAccent else text
            c.drawPath(path, fillPaint)
        }
        drawArrow(g.upArrow, up)
        drawArrow(g.downArrow, dn)
        drawArrow(g.leftArrow, lf)
        drawArrow(g.rightArrow, rt)

        // Diagonal pips when two adjacent arms are active
        val half = g.r * 0.045f
        if (half > 0f) {
            fillPaint.color = accent
            val pips = g.diagPipCenters
            fun pip(idx: Int) {
                val p = pips[idx]
                c.drawRect(p.first - half, p.second - half, p.first + half, p.second + half, fillPaint)
            }
            if (up && rt) pip(0)
            if (dn && rt) pip(1)
            if (dn && lf) pip(2)
            if (up && lf) pip(3)
        }
    }

    private fun drawFaceCluster(
        c: Canvas,
        l: GamepadLayout,
        buttons: Int,
        surface: Int,
        accent: Int,
        stroke: Int,
        text: Int,
        onAccent: Int,
    ) {
        // Draw crisp 2dp chord bridge between adjacent simultaneously-pressed buttons
        strokePaint.color = accent
        strokePaint.strokeWidth = dp(2.5f)
        var pairIdx = 0
        while (pairIdx < FACE_CHORD_PAIRS.size) {
            val a = l.faceButtons[FACE_CHORD_PAIRS[pairIdx]]
            val b = l.faceButtons[FACE_CHORD_PAIRS[pairIdx + 1]]
            if ((buttons and a.bit) != 0 && (buttons and b.bit) != 0) {
                c.drawLine(a.cx, a.cy, b.cx, b.cy, strokePaint)
            }
            pairIdx += 2
        }

        textPaint.textSize = (l.faceBtnRadius * 0.85f).coerceIn(dp(12f), dp(18f))
        textPaint.getFontMetrics(fm)
        val textOffset = -(fm.ascent + fm.descent) * 0.5f

        for (btn in l.faceButtons) {
            val on = (buttons and btn.bit) != 0
            fillPaint.color = if (on) accent else surface
            c.drawCircle(btn.cx, btn.cy, l.faceBtnRadius, fillPaint)
            strokePaint.color = if (on) accent else stroke
            strokePaint.strokeWidth = dp(if (on) 2f else 1f)
            c.drawCircle(btn.cx, btn.cy, l.faceBtnRadius, strokePaint)

            textPaint.color = if (on) onAccent else text
            c.drawText(btn.label, btn.cx, btn.cy + textOffset, textPaint)
        }
    }

    private fun drawStick(
        c: Canvas,
        well: Circle2,
        travelRadius: Float,
        ox: Float,
        oy: Float,
        kx: Float,
        ky: Float,
        vx: Float,
        vy: Float,
        active: Boolean,
        clicked: Boolean,
        idleLabel: String,
        clickLabel: String,
        surface: Int,
        accent: Int,
        stroke: Int,
        text: Int,
        onAccent: Int,
        dim: Int,
    ) {
        val travel = if (travelRadius.isFinite()) travelRadius.coerceAtLeast(0f) else 0f
        val capR = (well.r - travel).coerceIn(well.r * 0.25f, well.r * 0.45f)
        stickCapCenter(well, ox, oy, kx, ky, capR, stickCapOut)
        val capX = stickCapOut[0]
        val capY = stickCapOut[1]
        val drawOx = if (ox.isFinite()) ox else well.cx
        val drawOy = if (oy.isFinite()) oy else well.cy
        val capDist = hypot(capX - drawOx, capY - drawOy)
        val defl = if (travel > 0.001f) (capDist / travel).coerceIn(0f, 1f) else 0f
        val mag = if (vx.isFinite() && vy.isFinite()) hypot(vx, vy).coerceIn(0f, 1f) else 0f

        // Origin crosshair for a floating origin
        val originOffset = hypot(drawOx - well.cx, drawOy - well.cy)
        if (active && originOffset > dp(2f)) {
            strokePaint.color = withAlpha(dim, 120)
            strokePaint.strokeWidth = dp(1f)
            c.drawLine(drawOx - dp(4f), drawOy, drawOx + dp(4f), drawOy, strokePaint)
            c.drawLine(drawOx, drawOy - dp(4f), drawOx, drawOy + dp(4f), strokePaint)
        }

        // Vector tether origin -> cap
        if (active && capDist > 0.01f) {
            strokePaint.color = accent
            strokePaint.strokeWidth = dp(2f)
            c.drawLine(drawOx, drawOy, capX, capY, strokePaint)
        }

        // Machined thumb cap
        val fillAccent = clicked || defl >= 0.98f || mag >= 0.98f
        fillPaint.color = if (fillAccent) accent else surface
        c.drawCircle(capX, capY, capR, fillPaint)

        strokePaint.color = if (active || clicked) accent else stroke
        strokePaint.strokeWidth = dp(if (active || clicked) 2f else 1f)
        c.drawCircle(capX, capY, capR, strokePaint)

        // Concentric inner dish ring
        strokePaint.color = if (fillAccent) withAlpha(onAccent, 120) else withAlpha(stroke, 150)
        strokePaint.strokeWidth = dp(1f)
        c.drawCircle(capX, capY, capR * 0.66f, strokePaint)

        // Label at cap center
        textPaint.color = if (fillAccent) onAccent else text
        textPaint.textSize = dp(11f)
        textPaint.getFontMetrics(fm)
        c.drawText(if (clicked) clickLabel else idleLabel, capX, capY - (fm.ascent + fm.descent) * 0.5f, textPaint)

        // Rim direction arc drawn AFTER cap using atan2(cap - wellCenter)
        if (active && defl > 0.02f) {
            val deg = (atan2(capY - well.cy, capX - well.cx) * 180.0 / PI).toFloat()
            val rimR = (well.r - dp(1.5f)).coerceAtLeast(well.r * 0.7f)
            rectF.set(well.cx - rimR, well.cy - rimR, well.cx + rimR, well.cy + rimR)
            strokePaint.color = withAlpha(accent, (120 + (defl * 135).toInt()).coerceIn(0, 255))
            strokePaint.strokeWidth = dp(2.5f)
            c.drawArc(rectF, deg - 24f, 48f, false, strokePaint)
        }

        // Deadzone reference ring centered on active origin, drawn last so it stays visible
        val dz = Prefs.gamepadDeadzone / 100f
        val dzR = capR + travel * dz
        strokePaint.color = withAlpha(dim, 110)
        strokePaint.strokeWidth = dp(1.25f)
        c.drawCircle(drawOx, drawOy, dzR, strokePaint)
    }

    private fun withAlpha(argb: Int, alpha: Int): Int =
        (argb and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)
}
