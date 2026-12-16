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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Dedicated full-screen virtual Xbox 360 hardware surface backed by `/dev/uhid`.
 *
 * Designed for eyes-up play on the external monitor:
 * - Floating-origin analog sticks with scaled radial deadzone and power curve
 * - Continuous 8-way sliding D-pad with boundary hysteresis
 * - Continuous ABXY thumb-roll cluster supporting single-thumb adjacent chording and 2-finger claw grip
 * - Pre-baked static chassis bitmap + 0fps idle draw loop for minimal CPU/GPU/thermal load
 */
class GamepadView(
    ctx: Context,
    private val onBackToKeyboard: () -> Unit,
    private val onCycleDim: () -> Unit,
    private val onLongPressBlackout: () -> Unit,
    private val onOpenSettings: () -> Unit,
    private val onIdleActivity: () -> Unit,
    private val onMiniPadEnabled: () -> Unit = {},
) : View(ctx) {

    private companion object {
        const val MAX_POINTERS = 10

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
        const val ROLE_BAY_TOGGLE = 15
        const val ROLE_TOP_BACK = 16
        const val ROLE_TOP_PRESET = 17
        const val ROLE_TOP_DIM = 18
        const val ROLE_TOP_SETTINGS = 19

        const val GUIDE_HOLD_MS = 250L
        const val BACK_HOLD_MS = 450L
        const val DOUBLE_TAP_MS = 220L
        const val LONG_DIM_MS = 500L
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

    // Safe display-cutout insets passed from TouchpadActivity
    private var insetL = 0f
    private var insetT = 0f
    private var insetR = 0f
    private var insetB = 0f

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

    // Mini-trackpad fractional accumulator inside lower-center bay
    private var miniRemX = 0f
    private var miniRemY = 0f

    // Timed holds (Guide 250ms, Back lock/unlock 450ms, Dim long-press 500ms)
    private var guidePointerId = -1
    private var dimStartMs = 0L
    private var guideStartMs = 0L
    private var guideFired = false

    private var backPointerId = -1
    private var backStartMs = 0L
    private var backFired = false

    private var dimPointerId = -1
    private var dimLongFired = false

    private var lastDetentHapticMs = 0L

    // Pre-allocated offscreen chassis bitmap cache (only fields baked into the bitmap)
    private var chassisBmp: Bitmap? = null
    private var chassisW = -1
    private var chassisH = -1
    private var chassisInsetL = 0f
    private var chassisInsetT = 0f
    private var chassisInsetR = 0f
    private var chassisInsetB = 0f
    private var chassisPreset = -1
    private var chassisOledStage = -1
    private var chassisThemeId: String? = null

    // Paints & reusable primitives (zero allocations in onDraw)
    private val monoRegular = Typeface.MONOSPACE
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = monoBold
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = monoRegular
    }
    private val fm = Paint.FontMetrics()
    private val rectF = RectF()
    private val path = Path()
    private val telemetrySb = StringBuilder(48)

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
        if (level <= 0 || !Prefs.touchpadHaptics || v == null || !v.hasVibrator() || systemVibratesInputDevices()) {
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
            if (dimPointerId != -1 && !dimLongFired) {
                needMore = true
                invalidate()
            }
            if (needMore) postDelayed(this, 32L)
        }
    }

    private val dimLongPressTask = Runnable {
        if (dimPointerId != -1 && !dimLongFired) {
            dimLongFired = true
            haptic(HapticEvent.SNAP)
            if (hasHeldControlExcept(dimPointerId)) cancelAll()
            onLongPressBlackout()
        }
    }

    private fun rescheduleHoldRefresh() {
        removeCallbacks(holdRefreshTask)
        val guidePending = guidePointerId != -1 && !guideFired
        val backPending = backPointerId != -1 && !backFired
        val dimPending = dimPointerId != -1 && !dimLongFired
        if (guidePending || backPending || dimPending) postDelayed(holdRefreshTask, 32L)
    }

    private enum class HapticEvent {
        BTN_DOWN, BTN_UP, BUMPER_DOWN, TICK, LOW_TICK, RIM_THUD, CLICK_HEAVY, CONFIRM, SNAP
    }

    private fun haptic(ev: HapticEvent) {
        if (!Prefs.touchpadHaptics || rumbleActive) return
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
            invalidate()
        }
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

    fun refreshConfig() {
        val unlatched = !Prefs.gamepadL3Latch && l3Latched
        if (unlatched) l3Latched = false
        recomputeLayout()
        if (unlatched) emitState()
        invalidate()
    }

    private fun activePreset(): GamepadPreset = GamepadPreset.entries[Prefs.gamepadPreset]
    private fun activeCurve(): StickCurve = StickCurve.entries[Prefs.gamepadCurve]
    private fun activeTriggerMode(): TriggerMode = TriggerMode.entries[Prefs.gamepadTriggerMode]
    private fun activeDpadBias(): DpadBias = DpadBias.entries[Prefs.gamepadDpadBias]

    private fun recomputeLayout() {
        if (width <= 0 || height <= 0) return
        val l = GamepadLayout.compute(
            width = width.toFloat(),
            height = height.toFloat(),
            insetL = insetL,
            insetT = insetT,
            insetR = insetR,
            insetB = insetB,
            preset = activePreset(),
            swapShoulders = Prefs.gamepadSwapShoulders,
        )
        layout = l
        if (lsActive || rsActive) {
            // Layout moved (insets/config/size change): release active pointers and re-anchor cleanly.
            cancelAll()
        }
        lsOriginX = l.leftStick.cx; lsOriginY = l.leftStick.cy
        lsKnobX = l.leftStick.cx; lsKnobY = l.leftStick.cy
        rsOriginX = l.rightStick.cx; rsOriginY = l.rightStick.cy
        rsKnobX = l.rightStick.cx; rsKnobY = l.rightStick.cy
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeLayout()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            cancelAll()
            stopRumble()
        }
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            cancelAll()
            stopRumble()
        }
    }

    override fun onDetachedFromWindow() {
        cancelAll()
        stopRumble()
        chassisBmp?.recycle()
        chassisBmp = null
        chassisW = -1
        chassisH = -1
        chassisThemeId = null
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
        removeCallbacks(dimLongPressTask)
        for (slot in slots) {
            slot.id = -1
            slot.role = ROLE_NONE
            slot.mask = 0
            slot.value = 0f
            slot.doubleClickActive = false
        }
        guidePointerId = -1; guideFired = false
        backPointerId = -1; backFired = false
        dimPointerId = -1; dimLongFired = false
        l3Latched = false
        lsActive = false; rsActive = false
        lsClickLit = false; rsClickLit = false
        curButtons = 0; curDpadMask = 0
        curLx = 0f; curLy = 0f
        curRx = 0f; curRy = 0f
        curLt = 0f; curRt = 0f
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

    private fun hitTestRole(x: Float, y: Float, l: GamepadLayout): Int {
        // 1. Top utility strip (exact bounds; ignore a second finger on an already-held button)
        if (l.backBtn.contains(x, y, dp(3f))) return if (isRoleHeld(ROLE_TOP_BACK)) ROLE_NONE else ROLE_TOP_BACK
        if (l.presetBtn.contains(x, y, dp(3f))) return if (isRoleHeld(ROLE_TOP_PRESET)) ROLE_NONE else ROLE_TOP_PRESET
        if (l.dimBtn.contains(x, y, dp(3f))) return if (isRoleHeld(ROLE_TOP_DIM)) ROLE_NONE else ROLE_TOP_DIM
        if (l.settingsBtn.contains(x, y, dp(3f))) return if (isRoleHeld(ROLE_TOP_SETTINGS)) ROLE_NONE else ROLE_TOP_SETTINGS

        // 2. Shoulders & Triggers (generous top bevel hit)
        val shPad = dp(6f)
        if (l.l2Rect.contains(x, y, shPad) && !isRoleHeld(ROLE_L2)) return ROLE_L2
        if (l.l1Rect.contains(x, y, shPad) && !isRoleHeld(ROLE_L1)) return ROLE_L1
        if (l.r1Rect.contains(x, y, shPad) && !isRoleHeld(ROLE_R1)) return ROLE_R1
        if (l.r2Rect.contains(x, y, shPad) && !isRoleHeld(ROLE_R2)) return ROLE_R2

        // 3. Stick clicks & Meta triad
        val btnPad = dp(5f)
        if (l.l3Rect.contains(x, y, btnPad) && !isRoleHeld(ROLE_L3)) return ROLE_L3
        if (l.r3Rect.contains(x, y, btnPad) && !isRoleHeld(ROLE_R3)) return ROLE_R3
        if (l.selectRect.contains(x, y, btnPad) && !isRoleHeld(ROLE_SELECT)) return ROLE_SELECT
        if (l.guideRect.contains(x, y, btnPad) && !isRoleHeld(ROLE_GUIDE)) return ROLE_GUIDE
        if (l.startRect.contains(x, y, btnPad) && !isRoleHeld(ROLE_START)) return ROLE_START

        // 4. Lower-center bay toggle + mini-trackpad
        if (Prefs.gamepadMiniPad) {
            if (l.bayToggleRect?.contains(x, y, dp(6f)) == true) return if (isRoleHeld(ROLE_BAY_TOGGLE)) ROLE_NONE else ROLE_BAY_TOGGLE
            if (l.centerBay?.contains(x, y) == true && !isRoleHeld(ROLE_MINI_PAD)) return ROLE_MINI_PAD
        } else {
            if (l.bayToggleRect?.contains(x, y, dp(8f)) == true) return if (isRoleHeld(ROLE_BAY_TOGGLE)) ROLE_NONE else ROLE_BAY_TOGGLE
        }

        // 5. Primary & Secondary wing controls (Voronoi tie-break between adjacent wings)
        val pad = l.capturePad
        val lsDistSq = l.leftStick.distSq(x, y)
        val dpDistSq = l.dpad.distSq(x, y)
        val rsDistSq = l.rightStick.distSq(x, y)
        val fcDistSq = l.faceCluster.distSq(x, y)

        val inLs = !isRoleHeld(ROLE_LS) && l.leftStick.contains(x, y, pad)
        val inDp = !isRoleHeld(ROLE_DPAD) && l.dpad.contains(x, y, pad)
        if (inLs && inDp) return if (lsDistSq <= dpDistSq) ROLE_LS else ROLE_DPAD
        if (inLs) return ROLE_LS
        if (inDp) return ROLE_DPAD

        val inRs = !isRoleHeld(ROLE_RS) && l.rightStick.contains(x, y, pad)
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
                            haptic(HapticEvent.CLICK_HEAVY)
                        } else {
                            haptic(HapticEvent.CLICK_HEAVY)
                        }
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
                    ROLE_TOP_DIM -> {
                        dimPointerId = pid
                        dimStartMs = now
                        dimLongFired = false
                        removeCallbacks(dimLongPressTask)
                        postDelayed(dimLongPressTask, LONG_DIM_MS)
                        rescheduleHoldRefresh()
                        haptic(HapticEvent.LOW_TICK)
                    }
                    ROLE_TOP_PRESET, ROLE_TOP_SETTINGS, ROLE_BAY_TOGGLE -> {
                        haptic(HapticEvent.TICK)
                    }
                    ROLE_MINI_PAD -> {
                        miniRemX = 0f; miniRemY = 0f
                    }
                }
                emitState()
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                var dirty = false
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
                            dirty = true
                        }
                        ROLE_RS -> {
                            updateStickSlot(slot, x, y, l.stickTravelRight, isLeft = false)
                            dirty = true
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
                                dirty = true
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
                                dirty = true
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
                                dirty = true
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
                                dirty = true
                            }
                        }
                        ROLE_TOP_DIM -> {
                            if (pid == dimPointerId && !l.dimBtn.contains(x, y, dp(12f))) {
                                removeCallbacks(dimLongPressTask)
                                rescheduleHoldRefresh()
                                dimPointerId = -1
                                dimLongFired = false
                                slot.id = -1
                                slot.role = ROLE_NONE
                                slot.mask = 0
                                slot.value = 0f
                                slot.doubleClickActive = false
                                dirty = true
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
                                    dirty = true
                                }
                            }
                        }
                        ROLE_MINI_PAD -> {
                            val dx = x - slot.lastX
                            val dy = y - slot.lastY
                            slot.lastX = x
                            slot.lastY = y
                            if (slot.moved) {
                                val speedDp = hypot(dx, dy) / density
                                val gain = TouchpadMath.pointerGain(speedDp, Prefs.touchpadSensitivity, Prefs.touchpadAccel)
                                miniRemX += dx * gain
                                miniRemY += dy * gain
                                val ix = miniRemX.toInt()
                                val iy = miniRemY.toInt()
                                if (ix != 0 || iy != 0) {
                                    ShellClient.pointer(Pointer.MOVE, ix, iy)
                                    miniRemX -= ix
                                    miniRemY -= iy
                                }
                            }
                        }
                    }
                }
                if (dirty) {
                    emitState()
                    invalidate()
                }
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
                    ROLE_TOP_PRESET -> {
                        if (l.presetBtn.contains(x, y, dp(8f))) {
                            if (hasHeldControlExcept(pid)) cancelAll()
                            Prefs.gamepadPreset = (Prefs.gamepadPreset + 1) % GamepadPreset.entries.size
                            recomputeLayout()
                        }
                    }
                    ROLE_TOP_DIM -> {
                        if (pid == dimPointerId) {
                            removeCallbacks(dimLongPressTask)
                            rescheduleHoldRefresh()
                            dimPointerId = -1
                            if (!dimLongFired && l.dimBtn.contains(x, y, dp(8f))) {
                                if (hasHeldControlExcept(pid)) cancelAll()
                                onCycleDim()
                            }
                            dimLongFired = false
                        }
                    }
                    ROLE_TOP_SETTINGS -> {
                        if (l.settingsBtn.contains(x, y, dp(8f))) {
                            if (hasHeldControlExcept(pid)) cancelAll()
                            onOpenSettings()
                        }
                    }
                    ROLE_BAY_TOGGLE -> {
                        if (l.bayToggleRect?.contains(x, y, dp(8f)) == true) {
                            val enabling = !Prefs.gamepadMiniPad
                            Prefs.gamepadMiniPad = enabling
                            if (enabling) onMiniPadEnabled()
                            haptic(HapticEvent.SNAP)
                        }
                    }
                    ROLE_MINI_PAD -> {
                        if (!hadMove && elapsed < 260L) {
                            ShellClient.pointer(Pointer.BUTTON, 272, 1)
                            ShellClient.pointer(Pointer.BUTTON, 272, 0)
                            haptic(HapticEvent.BTN_DOWN)
                        }
                    }
                }

                slot.id = -1
                slot.role = ROLE_NONE
                slot.mask = 0
                slot.value = 0f
                slot.doubleClickActive = false
                emitState()
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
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
        if (!rsFound) { curRx = 0f; curRy = 0f }
        lsClickLit = lsClick
        rsClickLit = rsClick
        curButtons = btns and GamepadHid.VALID_BUTTON_MASK
        curDpadMask = dpad
        curLt = lt
        curRt = rt

        val packedL = GamepadHid.stickVecToU16(curLx, curLy)
        val packedR = GamepadHid.stickVecToU16(curRx, curRy)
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
        val preset = Prefs.gamepadPreset
        val themeId = C.theme.id
        val stealthKey = if (oledStage == 2) 2 else 0
        val existing = chassisBmp
        if (existing != null && !existing.isRecycled &&
            width == chassisW && height == chassisH &&
            insetL == chassisInsetL && insetT == chassisInsetT &&
            insetR == chassisInsetR && insetB == chassisInsetB &&
            preset == chassisPreset && stealthKey == chassisOledStage &&
            themeId == chassisThemeId
        ) return existing

        existing?.recycle()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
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
        drawStickWell(l.leftStick)
        drawStickWell(l.rightStick)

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

        // Lower-center telemetry / mini-trackpad bay
        l.centerBay?.let { bay ->
            rectF.set(bay.l, bay.t, bay.r, bay.b)
            fillPaint.color = well
            c.drawRect(rectF, fillPaint)
            strokePaint.color = stroke
            strokePaint.strokeWidth = dp(1f)
            c.drawRect(rectF, strokePaint)

            // Crisp micro dot-grid inside bay (baked once, 0 runtime cost)
            if (!stealth) {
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

        chassisBmp = bmp
        chassisW = width
        chassisH = height
        chassisInsetL = insetL
        chassisInsetT = insetT
        chassisInsetR = insetR
        chassisInsetB = insetB
        chassisPreset = preset
        chassisOledStage = if (oledStage == 2) 2 else 0
        chassisThemeId = themeId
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

        // Deadzone reference rings are dynamic so live deadzone slider previews never rebuild the chassis bitmap
        val chassisDim = if (stealth) withAlpha(C.dim.toArgb(), 56) else withAlpha(C.dim.toArgb(), 145)
        strokePaint.color = withAlpha(chassisDim, if (stealth) 30 else 65)
        strokePaint.strokeWidth = dp(1f)
        canvas.drawCircle(l.leftStick.cx, l.leftStick.cy, l.stickTravelLeft * (Prefs.gamepadDeadzone / 100f), strokePaint)
        canvas.drawCircle(l.rightStick.cx, l.rightStick.cy, l.stickTravelRight * (Prefs.gamepadDeadzone / 100f), strokePaint)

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

        // 1. Top utility strip
        val backProg = if (backPointerId != -1 && !backFired) ((now - backStartMs).toFloat() / BACK_HOLD_MS).coerceIn(0f, 1f) else 0f
        val dimProg = if (dimPointerId != -1 && !dimLongFired) ((now - dimStartMs).toFloat() / LONG_DIM_MS).coerceIn(0f, 1f) else 0f
        drawPill(canvas, l.backBtn, if (locked) "LOCKED" else "← KB", locked, field, accent, stroke, text, onAccent, dp(10.5f), backProg)
        drawPill(canvas, l.presetBtn, activePreset().shortLabel, false, surface, accent, stroke, text, onAccent, dp(10.5f))
        drawPill(canvas, l.dimBtn, when { stealth -> "OLED"; oledStage == 1 -> "Dim"; else -> "Lit" }, oledStage == 1 || oledStage == 2, surface, accent, stroke, text, onAccent, dp(10.5f), dimProg)
        drawPill(canvas, l.settingsBtn, "SET", false, surface, accent, stroke, text, onAccent, dp(9.5f))

        // Tiny HID connection status pip right of Back label
        fillPaint.color = if (hidReady) ok else danger
        canvas.drawRect(l.backBtn.l + dp(4f), l.backBtn.t + dp(4f), l.backBtn.l + dp(8f), l.backBtn.t + dp(8f), fillPaint)

        // 2. Shoulders & Analog Triggers
        drawTrigger(canvas, l.l2Rect, "L2", curLt, chamferLeft = !Prefs.gamepadSwapShoulders, chamferRight = false, surface, accent, stroke, text, onAccent, dim)
        drawTrigger(canvas, l.r2Rect, "R2", curRt, chamferLeft = false, chamferRight = !Prefs.gamepadSwapShoulders, surface, accent, stroke, text, onAccent, dim)
        drawPill(canvas, l.l1Rect, "L1", (curButtons and GamepadHid.BTN_L1) != 0, surface, accent, stroke, text, onAccent, dp(12f))
        drawPill(canvas, l.r1Rect, "R1", (curButtons and GamepadHid.BTN_R1) != 0, surface, accent, stroke, text, onAccent, dp(12f))

        // 3. Stick clicks & Meta triad
        drawPill(canvas, l.l3Rect, if (l3Latched) "L3*" else "L3", lsClickLit, surface, accent, stroke, text, onAccent, dp(10.5f))
        drawPill(canvas, l.r3Rect, "R3", rsClickLit, surface, accent, stroke, text, onAccent, dp(10.5f))
        drawPill(canvas, l.selectRect, "⧉", (curButtons and GamepadHid.BTN_SELECT) != 0, surface, accent, stroke, text, onAccent, dp(12f))
        val guideProg = if (guidePointerId != -1 && !guideFired) ((now - guideStartMs).toFloat() / GUIDE_HOLD_MS).coerceIn(0f, 1f) else 0f
        drawPill(canvas, l.guideRect, "◈", (curButtons and GamepadHid.BTN_MODE) != 0, surface, accent, stroke, text, onAccent, dp(13f), guideProg)
        drawPill(canvas, l.startRect, "≡", (curButtons and GamepadHid.BTN_START) != 0, surface, accent, stroke, text, onAccent, dp(13f))

        // 4. D-Pad cross
        drawDpad(canvas, l.dpad, curDpadMask, surface, accent, stroke, text, onAccent)

        // 5. ABXY Face Buttons + chord bridge line
        drawFaceCluster(canvas, l, curButtons, surface, accent, stroke, text, onAccent)

        // 6. Analog Sticks
        drawStick(canvas, l.leftStick, lsOriginX, lsOriginY, lsKnobX, lsKnobY, curLx, curLy, lsActive, lsClickLit, "L", "L3", surface, accent, stroke, text, onAccent, dim)
        drawStick(canvas, l.rightStick, rsOriginX, rsOriginY, rsKnobX, rsKnobY, curRx, curRy, rsActive, rsClickLit, "R", "R3", surface, accent, stroke, text, onAccent, dim)

        // 7. Lower-center bay telemetry or Mini-Trackpad
        l.centerBay?.let { bay ->
            if (!hidReady) {
                rectF.set(bay.l, bay.t, bay.r, bay.b)
                strokePaint.color = danger
                strokePaint.strokeWidth = dp(2f)
                canvas.drawRect(rectF, strokePaint)
            }
            canvas.save()
            canvas.clipRect(bay.l + dp(2f), bay.t + dp(2f), bay.r - dp(2f), bay.b - dp(2f))
            l.bayToggleRect?.let { tog ->
                drawPill(canvas, tog, if (Prefs.gamepadMiniPad) "PAD" else "SYS", Prefs.gamepadMiniPad, surface, accent, stroke, text, onAccent, dp(9.5f))
            }
            if (Prefs.gamepadMiniPad) {
                if (isRoleHeld(ROLE_MINI_PAD)) {
                    rectF.set(bay.l, bay.t, bay.r, bay.b)
                    strokePaint.color = accent
                    strokePaint.strokeWidth = dp(2f)
                    canvas.drawRect(rectF, strokePaint)
                }
                subTextPaint.color = dim
                subTextPaint.textSize = dp(9.5f)
                subTextPaint.getFontMetrics(fm)
                val cy = bay.cy + dp(6f) - (fm.ascent + fm.descent) * 0.5f
                canvas.drawText("MINI TRACKPAD", bay.cx, cy, subTextPaint)
            } else {
                val tx = bay.l + dp(7f)
                subTextPaint.textAlign = Paint.Align.LEFT
                subTextPaint.color = if (hidReady) dim else danger
                subTextPaint.textSize = dp(8.5f)
                canvas.drawText(if (hidReady) "X360" else "OFFLINE", tx, bay.t + dp(35f), subTextPaint)

                subTextPaint.color = text
                subTextPaint.textSize = dp(9f)
                telemetrySb.setLength(0)
                telemetrySb.append("L ")
                appendAxis(telemetrySb, curLx)
                telemetrySb.append(' ')
                appendAxis(telemetrySb, curLy)
                canvas.drawText(telemetrySb, 0, telemetrySb.length, tx, bay.t + dp(50f), subTextPaint)

                telemetrySb.setLength(0)
                telemetrySb.append("R ")
                appendAxis(telemetrySb, curRx)
                telemetrySb.append(' ')
                appendAxis(telemetrySb, curRy)
                canvas.drawText(telemetrySb, 0, telemetrySb.length, tx, bay.t + dp(64f), subTextPaint)

                subTextPaint.color = dim
                telemetrySb.setLength(0)
                telemetrySb.append("T ").append((curLt * 100).toInt()).append("/").append((curRt * 100).toInt())
                canvas.drawText(telemetrySb, 0, telemetrySb.length, tx, bay.t + dp(78f), subTextPaint)
                subTextPaint.textAlign = Paint.Align.CENTER
            }
            canvas.restore()
        }
    }

    private fun appendAxis(sb: StringBuilder, v: Float) {
        val pct = (v * 99f).toInt().coerceIn(-99, 99)
        when {
            pct > 0 -> sb.append('+').append(pct)
            pct < 0 -> sb.append(pct)
            else -> sb.append('0')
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

        // Analog fill meter rising from bottom
        if (active && value < 0.98f) {
            val fillTop = r.b - r.h * value
            c.save()
            c.clipPath(path)
            fillPaint.color = withAlpha(accent, 190)
            c.drawRect(r.l, fillTop, r.r, r.b, fillPaint)
            c.restore()
        }

        // Edge gauge ticks (lit only where the fill actually reaches)
        val gx = if (chamferRight) r.r - dp(6f) else r.l + dp(4f)
        fillPaint.color = if (value >= 0.25f) onAccent else dim
        c.drawRect(gx, r.t + r.h * 0.25f, gx + dp(2f), r.t + r.h * 0.25f + dp(1.5f), fillPaint)
        fillPaint.color = if (value >= 0.75f) onAccent else dim
        c.drawRect(gx, r.t + r.h * 0.75f, gx + dp(2f), r.t + r.h * 0.75f + dp(1.5f), fillPaint)

        strokePaint.color = if (active) accent else stroke
        strokePaint.strokeWidth = dp(if (active) 2f else 1f)
        c.drawPath(path, strokePaint)

        textPaint.color = if (value >= 0.55f) onAccent else idleText
        textPaint.textSize = dp(12.5f)
        textPaint.getFontMetrics(fm)
        c.drawText(label, r.cx, r.cy - (fm.ascent + fm.descent) * 0.5f, textPaint)
    }

    private fun drawDpad(
        c: Canvas,
        dpad: Circle2,
        mask: Int,
        surface: Int,
        accent: Int,
        stroke: Int,
        text: Int,
        onAccent: Int,
    ) {
        val armLen = dpad.r * 0.84f
        val armHalf = dpad.r * 0.27f
        val inner = armHalf

        fun drawArm(l: Float, t: Float, r: Float, b: Float, glyph: String, active: Boolean) {
            rectF.set(l, t, r, b)
            fillPaint.color = if (active) accent else surface
            c.drawRect(rectF, fillPaint)
            strokePaint.color = if (active) accent else stroke
            strokePaint.strokeWidth = dp(if (active) 2f else 1f)
            c.drawRect(rectF, strokePaint)
            textPaint.color = if (active) onAccent else text
            textPaint.textSize = dp(12f)
            textPaint.getFontMetrics(fm)
            c.drawText(glyph, rectF.centerX(), rectF.centerY() - (fm.ascent + fm.descent) * 0.5f, textPaint)
        }

        val up = (mask and GamepadHid.DPAD_UP) != 0
        val dn = (mask and GamepadHid.DPAD_DOWN) != 0
        val lf = (mask and GamepadHid.DPAD_LEFT) != 0
        val rt = (mask and GamepadHid.DPAD_RIGHT) != 0

        drawArm(dpad.cx - armHalf, dpad.cy - armLen, dpad.cx + armHalf, dpad.cy - inner, "▲", up)
        drawArm(dpad.cx - armHalf, dpad.cy + inner, dpad.cx + armHalf, dpad.cy + armLen, "▼", dn)
        drawArm(dpad.cx - armLen, dpad.cy - armHalf, dpad.cx - inner, dpad.cy + armHalf, "◀", lf)
        drawArm(dpad.cx + inner, dpad.cy - armHalf, dpad.cx + armLen, dpad.cy + armHalf, "▶", rt)

        // Center hub
        rectF.set(dpad.cx - inner, dpad.cy - inner, dpad.cx + inner, dpad.cy + inner)
        fillPaint.color = surface
        c.drawRect(rectF, fillPaint)
        strokePaint.color = stroke
        strokePaint.strokeWidth = dp(1f)
        c.drawRect(rectF, strokePaint)

        // Diagonal corner pips when two adjacent arms are active
        val pip = dp(4.5f)
        val diagOff = inner + dp(6f)
        fillPaint.color = accent
        if (up && rt) c.drawRect(dpad.cx + diagOff, dpad.cy - diagOff - pip, dpad.cx + diagOff + pip, dpad.cy - diagOff, fillPaint)
        if (dn && rt) c.drawRect(dpad.cx + diagOff, dpad.cy + diagOff, dpad.cx + diagOff + pip, dpad.cy + diagOff + pip, fillPaint)
        if (dn && lf) c.drawRect(dpad.cx - diagOff - pip, dpad.cy + diagOff, dpad.cx - diagOff, dpad.cy + diagOff + pip, fillPaint)
        if (up && lf) c.drawRect(dpad.cx - diagOff - pip, dpad.cy - diagOff - pip, dpad.cx - diagOff, dpad.cy - diagOff, fillPaint)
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
        val mag = hypot(vx, vy).coerceIn(0f, 1f)
        val capR = well.r * 0.39f
        val maxCapOffset = (well.r - capR).coerceAtLeast(0f)
        var dkx = kx - well.cx
        var dky = ky - well.cy
        val dk = hypot(dkx, dky)
        if (dk > maxCapOffset && dk > 0f) {
            val s = maxCapOffset / dk
            dkx *= s; dky *= s
        }
        val drawKx = well.cx + dkx
        val drawKy = well.cy + dky
        // Floating origin indicator if shifted from center
        if (active && hypot(ox - well.cx, oy - well.cy) > dp(2f)) {
            strokePaint.color = withAlpha(dim, 100)
            strokePaint.strokeWidth = dp(1f)
            c.drawLine(ox - dp(4f), oy, ox + dp(4f), oy, strokePaint)
            c.drawLine(ox, oy - dp(4f), ox, oy + dp(4f), strokePaint)
        }

        // Vector tether + directional rim arc on deflection
        if (active && mag > 0.02f) {
            strokePaint.color = accent
            strokePaint.strokeWidth = dp(2f)
            c.drawLine(ox, oy, drawKx, drawKy, strokePaint)

            val deg = (atan2(drawKy - oy, drawKx - ox) * 180.0 / PI).toFloat()
            rectF.set(well.cx - well.r, well.cy - well.r, well.cx + well.r, well.cy + well.r)
            strokePaint.color = withAlpha(accent, (120 + (mag * 135).toInt()).coerceIn(0, 255))
            strokePaint.strokeWidth = dp(2.5f)
            c.drawArc(rectF, deg - 24f, 48f, false, strokePaint)
        }

        // Machined thumb cap
        val fillAccent = clicked || mag >= 0.98f
        fillPaint.color = if (fillAccent) accent else surface
        c.drawCircle(drawKx, drawKy, capR, fillPaint)

        strokePaint.color = if (active || clicked) accent else stroke
        strokePaint.strokeWidth = dp(if (active || clicked) 2f else 1f)
        c.drawCircle(drawKx, drawKy, capR, strokePaint)

        // Concentric inner dish ring
        strokePaint.color = if (fillAccent) withAlpha(onAccent, 120) else withAlpha(stroke, 150)
        strokePaint.strokeWidth = dp(1f)
        c.drawCircle(drawKx, drawKy, capR * 0.66f, strokePaint)

        textPaint.color = if (fillAccent) onAccent else text
        textPaint.textSize = dp(11f)
        textPaint.getFontMetrics(fm)
        c.drawText(if (clicked) clickLabel else idleLabel, drawKx, drawKy - (fm.ascent + fm.descent) * 0.5f, textPaint)
    }

    private fun withAlpha(argb: Int, alpha: Int): Int =
        (argb and 0x00FFFFFF) or ((alpha.coerceIn(0, 255)) shl 24)
}
