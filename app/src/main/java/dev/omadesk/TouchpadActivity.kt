package dev.omadesk

import dev.omadesk.wm.*

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.RoundedCorner
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import dev.omadesk.config.Prefs
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.ShellServer.Pointer
import dev.omadesk.touchpad.BTN_LEFT
import dev.omadesk.touchpad.BTN_MIDDLE
import dev.omadesk.touchpad.BTN_RIGHT
import dev.omadesk.touchpad.CornerClipFrameLayout
import dev.omadesk.touchpad.CornerClipLinearLayout
import dev.omadesk.touchpad.DeckMode
import dev.omadesk.touchpad.DisplayMask
import dev.omadesk.touchpad.GamepadMath
import dev.omadesk.touchpad.GamepadView
import dev.omadesk.touchpad.HapticKind
import dev.omadesk.touchpad.InsetsF
import dev.omadesk.touchpad.KeyPopupOverlay
import dev.omadesk.touchpad.LandscapeKeyboard
import dev.omadesk.touchpad.MotionConfig
import dev.omadesk.touchpad.MotionController
import dev.omadesk.touchpad.NavIcon
import dev.omadesk.touchpad.PadHost
import dev.omadesk.touchpad.PadView
import dev.omadesk.touchpad.Rect2
import dev.omadesk.touchpad.TouchpadDecks
import dev.omadesk.touchpad.TouchpadDefaults
import dev.omadesk.touchpad.TouchpadMath
import dev.omadesk.touchpad.TouchpadOrientation
import dev.omadesk.touchpad.TouchpadTuningOverlay
import dev.omadesk.touchpad.dp
import dev.omadesk.touchpad.navIconSelector
import dev.omadesk.touchpad.pillBg
import dev.omadesk.ui.C
import dev.omadesk.ui.Theme
import dev.omadesk.wm.Desk
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import kotlin.math.roundToInt

/**
 * Turns the phone's OLED screen into a Precision Trackpad, Touch Bar, Media Deck, Shortcut Deck,
 * and Numpad for the desktop monitor.
 */
class TouchpadActivity : Activity(), PadHost {
    companion object {
        private const val MOTION_STALE_MS = 300L
        private const val MOTION_WATCHDOG_MS = 150L

        @Volatile private var instance: TouchpadActivity? = null

        /** Bring the touchpad to the front on the phone with its keyboard up. */
        fun showKeyboard(ctx: Context) {
            val a = instance
            if (a != null && a.resumed) {
                if (a.deckMode != DeckMode.GAME) a.setKeyboard(true)
            } else open(ctx, keyboard = true)
        }

        fun hideKeyboard() { instance?.setKeyboard(false) }

        /** Called by the desktop service when displays appear/disappear so the virtual devices follow. */
        fun refreshDisplayTargets() {
            instance?.let { a -> a.ui.post {
                if (a.resumed) {
                    a.ensureHelperBindings()
                    a.refreshStatusText()
                }
            } }
        }

        fun open(ctx: Context, keyboard: Boolean = false, gamepad: Boolean = false) {
            val i = Intent(ctx, TouchpadActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("keyboard", keyboard)
                .putExtra("gamepad", gamepad)
            val o = ActivityOptions.makeBasic()
            o.launchDisplayId = 0
            try { ctx.startActivity(i, o.toBundle()) } catch (_: Exception) {}
        }

        fun close() { instance?.finish() }
    }

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var outerFrame: FrameLayout
    private lateinit var contentHost: FrameLayout
    private lateinit var stage: FrameLayout
    private lateinit var padLayer: FrameLayout
    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private var bottomBar: LinearLayout? = null
    private lateinit var wsRow: LinearLayout
    private lateinit var padContainer: FrameLayout
    private lateinit var padView: PadView
    private var padSlot: FrameLayout? = null
    private var leftDeck: FrameLayout? = null
    private var sidePadView: CornerClipFrameLayout? = null
    private var keysDeck: LinearLayout? = null
    private var mediaDeck: LinearLayout? = null
    private var numpadDeck: LinearLayout? = null
    private var landscapeKeyboard: LandscapeKeyboard? = null
    private var keyPopupOverlay: KeyPopupOverlay? = null
    private lateinit var gamepadContainer: FrameLayout
    private lateinit var gamepadView: GamepadView
    private var gamepadPauseOverlay: FrameLayout? = null
    private var gamepadPauseMsg: TextView? = null
    private var preBlackoutDeck: DeckMode? = null
    private lateinit var tuningOverlay: TouchpadTuningOverlay
    private lateinit var decks: TouchpadDecks
    private lateinit var typer: EditText
    private var inputManager: InputManager? = null
    private var gamepadStarted = false
    private var allowPlayer2 = false
    private var autoRotatedForGame = false
    private val heldMouseReleases = ArrayList<() -> Unit>()

    // Gamepad motion controls (gyro aiming + tilt steering). Sensors are registered only while
    // Game is live with HID ready, paused/tuning/blackout/left-game all unregister and zero motion.
    private var sensorManager: SensorManager? = null
    private var gyroSensor: Sensor? = null
    private var accelSensor: Sensor? = null
    private val motionController = MotionController()
    private var motionGyroRegistered = false
    private var motionAccelRegistered = false
    private var motionFeedActive = false
    private var lastMotionSampleMs = 0L

    // Logical orientation is app-owned; the Activity window stays locked to display 0's rotation.
    private var orientationPolicy = TouchpadOrientation.Policy.AUTO
    private var targetContentTurns = 0
    private var stageTurns = 0
    private var baseRotationTurns = 0
    private var sensorSide = -1
    private var autoRotateEnabled = false
    private var orientationListener: OrientationEventListener? = null
    private val autoRotateObserver = object : ContentObserver(ui) {
        override fun onChange(selfChange: Boolean) {
            if (!resumed) return
            val enabled = readAutoRotateEnabled()
            if (enabled == autoRotateEnabled) return
            autoRotateEnabled = enabled
            if (enabled) refreshOrientationFromSensor()
        }
    }

    private var cachedDensity = 1f
    private var baseSafeL = 0
    private var baseSafeT = 0
    private var baseSafeR = 0
    private var baseSafeB = 0
    private var baseInsetMulti = false
    private var baseImeBottom = 0
    private var baseImeVisible = false
    // Physical-window mask inputs captured from WindowInsets; DisplayMask maps them into the stage.
    private var rawMaskWindowW = 0f
    private var rawMaskWindowH = 0f
    private val rawCutoutRects = ArrayList<Rect2>()
    private var rawCornerRadius = 0f
    private var screenMask: DisplayMask? = null
    private var rootMaskInsets = InsetsF(0f, 0f, 0f, 0f)
    // DEBUG-only QA hook (intent extra "qaMask"): forces the reference SVG mask on emulators.
    private var qaReferenceMask = false
    private var topBarWsScroll: HorizontalScrollView? = null
    private var topBarHoleSpacer: View? = null
    private var imeWasVisible = false
    private var lastActivityAt = 0L
    private var cachedSysBrightness: Float? = null

    private var statusView: TextView? = null
    private var hudView: TextView? = null
    private var dimBtn: TextView? = null
    private var deckMenuButton: TextView? = null
    private var deckMenuOverlay: View? = null
    private var mouseDock: LinearLayout? = null
    private val hideOnBlackout = ArrayList<View>()

    override var isLandscape = false
        private set
    private val monoRegular = Typeface.MONOSPACE
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private var appliedTheme: Theme? = null

    private val wsButtons = ArrayList<TextView>()

    private var deckMode = DeckMode.PAD
    /** 0 = normal, 1 = dim (custom %), 2 = pure black OLED blackout (1% brightness, zero chrome). */
    override var oledStage = 0
        private set
    private var lastLit = 0
    override val lastLitStage: Int get() = lastLit
    private var resumed = false
    private var wantKeyboard = false
    private var wantGamepad = false
    private var showImeRunnable: Runnable? = null

    private val onHelperConnected: () -> Unit = {
        if (resumed) {
            ensureHelperBindings()
            refreshStatusText()
            syncMotionSensors()
        }
    }
    private val onHelperDisconnected: () -> Unit = {
        gamepadStarted = false
        if (::gamepadView.isInitialized) {
            gamepadView.setRumble(0, 0)
            gamepadView.setHidReady(false)
        }
        refreshStatusText()
        syncMotionSensors()
    }

    private val onRumble: (Int, Int) -> Unit = { strong, weak ->
        if (::gamepadView.isInitialized) {
            val active = gamepadActive() && !isTuningVisible() && (allowPlayer2 || findHardwareGamepadName() == null)
            gamepadView.setRumble(if (active) strong else 0, if (active) weak else 0)
        }
    }

    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = syncGamepadSession()
        override fun onInputDeviceRemoved(deviceId: Int) {
            if (findHardwareGamepadName() == null) allowPlayer2 = false
            syncGamepadSession()
        }
        override fun onInputDeviceChanged(deviceId: Int) = syncGamepadSession()
    }

    private val motionSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!motionFeedActive) return
            val v = event.values
            if (v == null || v.size < 3) return
            when (event.sensor?.type) {
                Sensor.TYPE_GYROSCOPE -> motionController.onGyro(v[0], v[1], v[2], event.timestamp)
                Sensor.TYPE_ACCELEROMETER -> motionController.onAccel(v[0], v[1], v[2], event.timestamp)
                else -> return
            }
            lastMotionSampleMs = SystemClock.uptimeMillis()
            pushMotionState()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /**
     * Safety net for a stalled sensor stream: if no gyro/accel event arrives for
     * [MOTION_STALE_MS] while motion is active, reset the filters and zero the motion
     * contribution so a stick can never stay stuck deflected.
     */
    private val motionWatchdog = object : Runnable {
        override fun run() {
            if (!motionFeedActive) return
            val now = SystemClock.uptimeMillis()
            if (lastMotionSampleMs != 0L && now - lastMotionSampleMs > MOTION_STALE_MS) {
                motionController.reset()
                lastMotionSampleMs = now
                if (::gamepadView.isInitialized) gamepadView.setMotionInputs(0f, 0f, 0f)
            }
            ui.postDelayed(this, MOTION_WATCHDOG_MS)
        }
    }

    private val hideHud = Runnable {
        hudView?.animate()?.alpha(0f)?.setDuration(240)?.start()
    }
    private fun isPadReady() = ::padView.isInitialized
    private fun isGamepadReady() = ::gamepadView.isInitialized
    private fun isTuningVisible() = ::tuningOverlay.isInitialized && tuningOverlay.isVisible

    private val idleBlackoutRunnable = object : Runnable {
        override fun run() {
            if (resumed && oledStage != 2 && Prefs.touchpadIdleBlackout > 0 && !isTuningVisible()) {
                val padHeld = isPadReady() && padView.isInteracting()
                val gpInUse = isGamepadReady() && gamepadView.isInteracting()
                val idleMs = Prefs.touchpadIdleBlackout * 1000L
                val idleFor = SystemClock.uptimeMillis() - lastActivityAt
                if (idleFor < idleMs) ui.postDelayed(this, idleMs - idleFor)
                else if (padHeld || gpInUse) ui.postDelayed(this, 500L)
                else setOledStage(2)
            }
        }
    }

    override fun resetIdleTimer() {
        ui.removeCallbacks(idleBlackoutRunnable)
        lastActivityAt = SystemClock.uptimeMillis()
        val secs = Prefs.touchpadIdleBlackout
        if (oledStage == 2 || secs <= 0) return
        if (resumed) {
            ui.postDelayed(idleBlackoutRunnable, secs * 1000L)
        }
    }

    private fun applyKeepAwake() {
        if (Prefs.touchpadKeepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private val backInvokedCallback: Any? = if (Build.VERSION.SDK_INT >= 33) {
        OnBackInvokedCallback { handleBack() }
    } else null

    private fun handleBack() {
        if (deckMenuOverlay != null) { dismissDeckMenu(); return }
        when {
            isTuningVisible() -> toggleTuningOverlay(false)
            deckMode == DeckMode.GAME && isGamepadReady() && gamepadView.isLocked() -> { /* mode lock */ }
            deckMode == DeckMode.GAME -> exitGamepad()
            else -> finish()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (deckMenuOverlay != null) { dismissDeckMenu(); return }
        if (isTuningVisible()) {
            toggleTuningOverlay(false)
            return
        }
        if (deckMode == DeckMode.GAME) {
            if (isGamepadReady() && gamepadView.isLocked()) return
            exitGamepad()
            return
        }
        super.onBackPressed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // TouchpadActivity is singleTask: allow the DEBUG qaMask extras to toggle on an existing
        // instance without force-stopping (release builds ignore the extra entirely).
        if (BuildConfig.DEBUG && intent.hasExtra("qaMask")) {
            val want = intent.getBooleanExtra("qaMask", false)
            // Update the base intent too so a recreate/process restart keeps the latest value.
            setIntent(intent)
            if (want != qaReferenceMask) {
                qaReferenceMask = want
                applyMappedInsets()
            }
        }
        val wantKb = intent.getBooleanExtra("keyboard", false)
        val wantGp = intent.getBooleanExtra("gamepad", false)
        intent.removeExtra("keyboard")
        intent.removeExtra("gamepad")
        if (wantKb) {
            wantKeyboard = true
            if (resumed) {
                wantKeyboard = false
                setKeyboard(true)
            }
        }
        if (wantGp) {
            wantGamepad = true
            if (resumed) {
                wantGamepad = false
                switchDeck(DeckMode.GAME)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("oledStage", oledStage)
        outState.putInt("lastLitStage", lastLitStage)
        outState.putInt("deckMode", deckMode.ordinal)
        outState.putBoolean("isLandscape", isLandscape)
        outState.putInt("orientationPolicy", orientationPolicy.ordinal)
        outState.putInt("targetContentTurns", targetContentTurns)
        outState.putBoolean("autoRotatedForGame", autoRotatedForGame)
        outState.putBoolean("wantGamepad", wantGamepad)
        outState.putBoolean("wantKeyboard", wantKeyboard)
        outState.putBoolean("allowPlayer2", allowPlayer2)
        outState.putInt("preBlackoutDeck", preBlackoutDeck?.ordinal ?: -1)
        outState.putBoolean("gamepadLocked", if (::gamepadView.isInitialized) gamepadView.isLocked() else false)
        outState.putBoolean("qaMask", qaReferenceMask)
    }

    private fun releaseHeldMouseButtons() {
        for (release in heldMouseReleases) release()
    }

    override fun onPause() {
        resumed = false
        dismissDeckMenu()
        try { orientationListener?.disable() } catch (_: Exception) {}
        try { contentResolver.unregisterContentObserver(autoRotateObserver) } catch (_: Exception) {}
        ui.removeCallbacks(idleBlackoutRunnable)
        showImeRunnable?.let { ui.removeCallbacks(it) }
        showImeRunnable = null
        if (::padView.isInitialized) padView.cancelTransientState()
        if (::gamepadView.isInitialized) {
            gamepadView.setRumble(0, 0)
            gamepadView.cancelAll()
            gamepadView.setHidReady(false)
        }
        syncMotionSensors()
        hideGamepadPause()
        stopGamepadIfRunning()
        landscapeKeyboard?.cancelActivePointers()
        landscapeKeyboard?.resetLatches()
        decks.cancelRepeats()
        decks.resetModifiers()
        releaseHeldMouseButtons()
        if (::typer.isInitialized) setKeyboard(false)
        try { inputManager?.unregisterInputDeviceListener(inputDeviceListener) } catch (_: Exception) {}
        super.onPause()
    }

    override fun onDestroy() {
        dismissDeckMenu()
        ui.removeCallbacksAndMessages(null)
        try { orientationListener?.disable() } catch (_: Exception) {}
        try { contentResolver.unregisterContentObserver(autoRotateObserver) } catch (_: Exception) {}
        ShellClient.onConnected.remove(onHelperConnected)
        ShellClient.onDisconnected.remove(onHelperDisconnected)
        ShellClient.onRumble.remove(onRumble)
        try { inputManager?.unregisterInputDeviceListener(inputDeviceListener) } catch (_: Exception) {}
        releaseMotionSensors()
        if (::gamepadView.isInitialized) {
            gamepadView.setRumble(0, 0)
            gamepadView.cancelAll()
            if (deckMode == DeckMode.GAME || gamepadStarted) {
                gamepadStarted = false
                ShellClient.stopGamepad()
            }
        }
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun setKeyboard(show: Boolean) {
        val imm = getSystemService(InputMethodManager::class.java)
        showImeRunnable?.let { ui.removeCallbacks(it) }
        showImeRunnable = null
        if (show) {
            if (deckMode == DeckMode.GAME) return
            if (oledStage == 2) setOledStage(lastLitStage)
            // The phone IME is a separate system window and cannot be rotated with the logical
            // stage; when rotated, route landscape requests to the in-app landscape keyboard.
            if (stageTurns != 0) {
                resetIdleTimer()
                if (isLandscape) {
                    if (isTuningVisible()) toggleTuningOverlay(false)
                    if (deckMode != DeckMode.KB) switchDeck(DeckMode.KB)
                }
                return
            }
            if (!::typer.isInitialized) return
            typer.isFocusable = true
            typer.isFocusableInTouchMode = true
            typer.requestFocus()
            // The window may have only just gained focus; the keyboard request is ignored before that.
            val task = Runnable {
                showImeRunnable = null
                if (deckMode != DeckMode.GAME && stageTurns == 0) imm?.showSoftInput(typer, 0)
            }
            showImeRunnable = task
            ui.postDelayed(task, 120)
        } else {
            if (!::typer.isInitialized) return
            imm?.hideSoftInputFromWindow(typer.windowToken, 0)
            typer.clearFocus()
            typer.isFocusable = false
            typer.isFocusableInTouchMode = false
        }
    }

    private fun toggleKeyboard() =
        setKeyboard(window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != true)

    override fun desk(): Desk? = DeskService.instance?.desk

    override fun haptic(kind: HapticKind) {
        if (!Prefs.touchpadHaptics || !::padView.isInitialized) return
        val flag = when (kind) {
            HapticKind.CLICK -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP
            HapticKind.TICK -> HapticFeedbackConstants.CLOCK_TICK
            HapticKind.SNAP -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.GESTURE_END else HapticFeedbackConstants.CONTEXT_CLICK
        }
        padView.performHapticFeedback(flag)
    }

    override fun flashHud(text: String) {
        val h = hudView ?: return
        if (oledStage == 2) return
        h.text = text
        h.animate().cancel()
        h.alpha = 1f
        ui.removeCallbacks(hideHud)
        ui.postDelayed(hideHud, 1300)
    }

    private fun configureImmersiveWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        val lp = window.attributes
        var changed = false
        if (lp.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            changed = true
        }
        if (changed) window.attributes = lp
    }

    private fun hideSystemBars(black: Boolean = oledStage == 2) {
        window.insetsController?.let { c ->
            c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsets.Type.systemBars())
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            val flags = if (!black && !C.dark) mask else 0
            c.setSystemBarsAppearance(flags, mask)
        }
    }

    private fun syncSystemBars(black: Boolean) {
        hideSystemBars(black)
    }

    private fun dpf(v: Float): Float = v * resources.displayMetrics.density

    private fun applyLayoutInsets() {
        if (!::rootLayout.isInitialized) return
        val mask = screenMask ?: DisplayMask(0f, 0f, 0f, emptyList())
        // Root chrome stays inside the rounded corners only; narrow top-center holes are handled
        // by the portrait top bar gap and side-center punch-holes are handled locally by the
        // gamepad punch / keyboard per-row shift (contentEdgeInsets skips both, no side gutters).
        // Wide notches, corner punch-holes and upside-down bottom holes still inset the root. In
        // multi-window, system bar insets stay as a per-side floor.
        val maskRoot = mask.contentEdgeInsets(dpf(3f), dpf(8f))
        val floor = if (baseInsetMulti) {
            val m = TouchpadOrientation.mapInsets(baseSafeL, baseSafeT, baseSafeR, baseSafeB, stageTurns)
            InsetsF(m.left.toFloat(), m.top.toFloat(), m.right.toFloat(), m.bottom.toFloat())
        } else {
            InsetsF(0f, 0f, 0f, 0f)
        }
        val root = InsetsF(
            left = maxOf(maskRoot.left, floor.left),
            top = maxOf(maskRoot.top, floor.top),
            right = maxOf(maskRoot.right, floor.right),
            // System-bar/IME bottom clearance is applied once on outerFrame (outerBottomPad),
            // never again here or on the gamepad, so multi-window/IME do not double-pad.
            bottom = maskRoot.bottom,
        )
        rootMaskInsets = root
        // Maximize the usable display: root fills the whole screen (no global side/top/bottom
        // gutter). Only the top bar keeps rectangular controls corner-safe; decks reach the
        // screen edges and their bottom corners are clipped to rounded display corners.
        val floorRoot = if (baseInsetMulti) floor else InsetsF(0f, 0f, 0f, 0f)
        if (oledStage == 2) {
            rootLayout.setPadding(0, 0, 0, 0)
        } else {
            rootLayout.setPadding(
                floorRoot.left.roundToInt(),
                floorRoot.top.roundToInt(),
                floorRoot.right.roundToInt(),
                0,
            )
        }
        if (::topBar.isInitialized) {
            topBar.setPadding(
                maxOf(root.left, floorRoot.left).roundToInt(),
                maxOf(root.top, floorRoot.top).roundToInt(),
                maxOf(root.right, floorRoot.right).roundToInt(),
                dp(8),
            )
        }
        val chamferRadius = screenMask?.cornerRadius ?: 0f
        (leftDeck as? CornerClipFrameLayout)?.setBottomRoundedClip(chamferRadius, bottomLeft = true, bottomRight = false)
        sidePadView?.setBottomRoundedClip(chamferRadius, bottomLeft = false, bottomRight = true)
        (bottomBar as? CornerClipLinearLayout)?.setBottomRoundedClip(chamferRadius, bottomLeft = true, bottomRight = true)
        updatePortraitTopBarMask()
        if (::gamepadView.isInitialized) {
            // Gamepad keeps full-edge original hand positions: no global hole-side strip. In
            // fullscreen safe insets are zero; multi-window keeps mapped system bars on L/T/R
            // (bottom is handled by outerFrame padding), and the physical hole is punched out
            // and touch-excluded locally in GamepadView.
            val gFloor = if (baseInsetMulti) floor else InsetsF(0f, 0f, 0f, 0f)
            gamepadView.setSafeInsets(
                gFloor.left.roundToInt(),
                gFloor.top.roundToInt(),
                gFloor.right.roundToInt(),
                0,
            )
            gamepadView.setMaskHoles(screenMask?.holes.orEmpty())
        }
        if (::tuningOverlay.isInitialized) {
            // The tuning sheet uses full edge insets (safe for wide notches/corner punch-holes);
            // its own card margins clear narrow top-center/side punch-holes. Scrim stays full-screen.
            val tuningMask = mask.edgeInsets(dpf(3f), dpf(8f))
            tuningOverlay.view.setPadding(
                tuningMask.left.roundToInt(),
                tuningMask.top.roundToInt(),
                tuningMask.right.roundToInt(),
                tuningMask.bottom.roundToInt(),
            )
        }
        applyRootBackground()
    }

    /**
     * Portrait top bar hole routing: workspace pills get a fixed width ending just left of the
     * narrow top-center hole's gap span, a flexible invisible spacer carries the row across the
     * hole, and the right tool cluster stays anchored to the right edge. No vertical status band.
     */
    private fun updatePortraitTopBarMask() {
        val scroll = topBarWsScroll ?: return
        val spacer = topBarHoleSpacer ?: return
        val mask = screenMask
        val gap = if (mask != null && !isLandscape) mask.topCenterGap(dpf(8f)) else null
        val lp = scroll.layoutParams as? LinearLayout.LayoutParams
        if (gap != null && mask != null) {
            val minWs = dpf(96f)
            val desired = gap.l - rootMaskInsets.left
            val wsWidth = maxOf(minWs, desired).roundToInt()
            if (lp != null) {
                lp.width = wsWidth
                lp.height = LinearLayout.LayoutParams.WRAP_CONTENT
                lp.weight = 0f
                scroll.layoutParams = lp
            }
            spacer.visibility = View.VISIBLE
            val slp = spacer.layoutParams as? LinearLayout.LayoutParams
            if (slp != null) {
                slp.width = 0
                slp.height = 1
                slp.weight = 1f
                spacer.layoutParams = slp
            } else {
                spacer.layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            }
        } else {
            if (lp != null) {
                lp.width = 0
                lp.height = LinearLayout.LayoutParams.WRAP_CONTENT
                lp.weight = 1f
                scroll.layoutParams = lp
            }
            spacer.visibility = View.GONE
        }
    }

    /** Full-bleed PAD leaves rootLayout transparent so the stage-level padLayer shows through. */
    private fun hostPadForDeck() {
        if (!::padView.isInitialized || !::padContainer.isInitialized || !::padLayer.isInitialized) return
        val fullBleed = deckMode == DeckMode.PAD
        val target: ViewGroup = if (fullBleed) padLayer else padContainer
        val parent = padView.parent as? ViewGroup
        if (parent !== target) {
            padView.cancelTransientState()
            parent?.removeView(padView)
            val index = if (target === padContainer) 0 else target.childCount
            target.addView(
                padView,
                index,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        } else if (padView.layoutParams?.width != FrameLayout.LayoutParams.MATCH_PARENT ||
            padView.layoutParams?.height != FrameLayout.LayoutParams.MATCH_PARENT ||
            padView.layoutParams !is FrameLayout.LayoutParams
        ) {
            padView.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        padView.elevation = 0f
        applyRootBackground()
    }

    private fun applyRootBackground() {
        if (!::rootLayout.isInitialized) return
        val fullBleed = deckMode == DeckMode.PAD && ::padLayer.isInitialized &&
            ::padView.isInitialized && padView.parent === padLayer
        val color = when {
            fullBleed -> Color.TRANSPARENT
            oledStage == 2 -> Color.BLACK
            else -> C.bg.toArgb()
        }
        rootLayout.setBackgroundColor(color)
    }

    private fun applyMappedInsets() {
        val mapped = TouchpadOrientation.mapInsets(baseSafeL, baseSafeT, baseSafeR, baseSafeB, stageTurns)
        val ww = if (rawMaskWindowW > 0f) rawMaskWindowW else resources.displayMetrics.widthPixels.toFloat()
        val wh = if (rawMaskWindowH > 0f) rawMaskWindowH else resources.displayMetrics.heightPixels.toFloat()
        screenMask = if (qaReferenceMask) {
            DisplayMask.reference(ww, wh, stageTurns)
        } else {
            DisplayMask.fromWindow(ww, wh, stageTurns, rawCornerRadius, rawCutoutRects)
        }
        val imeVisiblePad = if (baseImeVisible) baseImeBottom else 0
        val outerPad = when {
            // A rotated stage suppresses the sideways phone IME; safe insets are mapped logically.
            stageTurns != 0 -> 0
            baseInsetMulti -> maxOf(mapped.bottom, imeVisiblePad)
            else -> imeVisiblePad
        }
        if (::outerFrame.isInitialized && outerFrame.paddingBottom != outerPad) {
            outerFrame.setPadding(0, 0, 0, outerPad)
        }
        applyLayoutInsets()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            configureImmersiveWindow()
            hideSystemBars()
        }
    }

    private fun updateStageGeometry() {
        if (!::contentHost.isInitialized || !::stage.isInitialized) return
        val cw = contentHost.width
        val ch = contentHost.height
        if (cw <= 0 || ch <= 0) return
        val sz = TouchpadOrientation.stageSize(cw, ch, stageTurns)
        val lp = stage.layoutParams as? FrameLayout.LayoutParams
        if (lp == null || lp.width != sz.width || lp.height != sz.height || lp.gravity != Gravity.CENTER) {
            val nlp = lp ?: FrameLayout.LayoutParams(sz.width, sz.height)
            nlp.width = sz.width
            nlp.height = sz.height
            nlp.gravity = Gravity.CENTER
            stage.layoutParams = nlp
        }
        stage.pivotX = sz.width / 2f
        stage.pivotY = sz.height / 2f
        stage.rotation = TouchpadOrientation.stageRotationDegrees(stageTurns)
        applyMappedInsets()
    }

    private fun readAutoRotateEnabled(): Boolean = try {
        Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
    } catch (_: Exception) {
        false
    }

    private fun effectiveOrientationPolicy(): TouchpadOrientation.Policy {
        // Game always stays in logical landscape; when entered from an already-landscape AUTO
        // session, the sensor may only flip between the two landscape sides while playing.
        if (deckMode == DeckMode.GAME && orientationPolicy == TouchpadOrientation.Policy.AUTO) {
            return TouchpadOrientation.Policy.LANDSCAPE
        }
        return orientationPolicy
    }

    private fun refreshOrientationFromSensor() {
        if (!::stage.isInitialized) return
        val next = TouchpadOrientation.resolveContentTurns(
            policy = effectiveOrientationPolicy(),
            sensorSide = sensorSide,
            displayRotationTurns = baseRotationTurns,
            currentContentTurns = targetContentTurns,
            autoRotateEnabled = autoRotateEnabled,
        )
        applyOrientation(orientationPolicy, next)
    }

    private fun applyOrientationPolicy(
        policy: TouchpadOrientation.Policy,
        preferSensorLandscapeSide: Boolean,
    ) {
        val next = if (preferSensorLandscapeSide) {
            TouchpadOrientation.resolveContentTurns(
                policy = policy,
                sensorSide = sensorSide,
                displayRotationTurns = baseRotationTurns,
                currentContentTurns = targetContentTurns,
                autoRotateEnabled = autoRotateEnabled,
            )
        } else {
            TouchpadOrientation.defaultContentTurns(policy, baseRotationTurns)
        }
        applyOrientation(policy, next)
    }

    private fun cancelTransientInput(clearMouseReleases: Boolean) {
        dismissDeckMenu()
        if (::padView.isInitialized) padView.cancelTransientState()
        landscapeKeyboard?.let {
            it.cancelActivePointers()
            it.resetLatches()
        }
        if (::decks.isInitialized) {
            decks.cancelRepeats()
            decks.resetModifiers()
        }
        releaseHeldMouseButtons()
        if (clearMouseReleases) heldMouseReleases.clear()
        if (::gamepadView.isInitialized) gamepadView.cancelAll()
    }

    private fun applyOrientation(policy: TouchpadOrientation.Policy, contentTurns: Int) {
        if (!::stage.isInitialized) return
        val newTarget = TouchpadOrientation.normalize(contentTurns)
        val newStageTurns = TouchpadOrientation.stageTurns(newTarget, baseRotationTurns)
        if (policy == orientationPolicy && newTarget == targetContentTurns && newStageTurns == stageTurns) return
        val oldLandscape = isLandscape
        val newLandscape = TouchpadOrientation.isLandscape(newTarget)
        val oldStageTurns = stageTurns
        orientationPolicy = policy
        targetContentTurns = newTarget
        if (oldLandscape != newLandscape) {
            val keyboardRequested = oledStage != 2 && (
                baseImeVisible || showImeRunnable != null ||
                    window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
                )
            cancelTransientInput(clearMouseReleases = true)
            if (::typer.isInitialized) setKeyboard(false)
            stageTurns = newStageTurns
            isLandscape = newLandscape
            val targetDeck = if (oledStage == 2) {
                // OLED blackout always keeps the inert Dali pad deck; waking restores preBlackoutDeck.
                DeckMode.PAD
            } else {
                TouchpadDefaults.deckAfterOrientationChange(
                    wasLandscape = oldLandscape,
                    isLandscape = newLandscape,
                    current = deckMode,
                    landscapeIndex = Prefs.touchpadLandscapeDeck,
                    portraitIndex = Prefs.touchpadPortraitDeck,
                )
            }
            val finalDeck = if (keyboardRequested && newLandscape && targetDeck != DeckMode.GAME) {
                // The phone IME cannot follow the rotated stage; keep the keyboard intent by
                // opening the in-app landscape keyboard instead of dropping it.
                DeckMode.KB
            } else {
                targetDeck
            }
            if (keyboardRequested && finalDeck == DeckMode.KB && isTuningVisible()) {
                toggleTuningOverlay(false)
            }
            rebuildTouchpadUi(newLandscape)
            // Recompute mapped cutout/IME insets for the new stageTurns before any deck/layout pass
            // uses rootLayout, gamepad safe insets, or tuning overlay padding.
            applyMappedInsets()
            switchDeck(finalDeck)
            applyOledChrome()
            if (::tuningOverlay.isInitialized) syncTuningOverlay()
            refreshStatusText()
            syncMotionSensors()
        } else if (oldStageTurns != newStageTurns) {
            if (oldStageTurns == 0 || newStageTurns == 0) {
                if (::typer.isInitialized) setKeyboard(false)
            }
            cancelTransientInput(clearMouseReleases = false)
            stageTurns = newStageTurns
            updateStageGeometry()
            applyMappedInsets()
            syncMotionSensors()
        }
    }

    private fun rebuildTouchpadUi(landscape: Boolean) {
        releaseHeldMouseButtons()
        heldMouseReleases.clear()
        if (::rootLayout.isInitialized) stage.removeView(rootLayout)
        if (::padLayer.isInitialized) padLayer.removeAllViews()
        dismissDeckMenu()
        landscapeKeyboard = null
        leftDeck = null
        sidePadView = null
        padSlot = null
        bottomBar = null
        mouseDock = null
        topBarWsScroll = null
        topBarHoleSpacer = null
        statusView = null
        hudView = null
        dimBtn = null
        deckMenuButton = null
        keysDeck = null
        mediaDeck = null
        numpadDeck = null
        wsButtons.clear()
        hideOnBlackout.clear()
        decks = TouchpadDecks(
            ctx = this,
            isLandscape = landscape,
            desk = ::desk,
            haptic = ::haptic,
        )
        buildTouchpadRoot()
        hostPadForDeck()
        val rootIndex = if (::padLayer.isInitialized) stage.indexOfChild(padLayer) + 1 else 0
        stage.addView(
            rootLayout,
            rootIndex.coerceIn(0, stage.childCount),
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        rebuildWorkspaces()
        updateStageGeometry()
        applyMappedInsets()
    }

    private fun toggleOrientation() {
        autoRotatedForGame = false
        if (deckMode == DeckMode.GAME) {
            if (::gamepadView.isInitialized) gamepadView.cancelAll()
            allowPlayer2 = false
            hideGamepadPause()
            gamepadStarted = false
            ShellClient.stopGamepad()
        }
        if (isLandscape) {
            applyOrientationPolicy(TouchpadOrientation.Policy.PORTRAIT, preferSensorLandscapeSide = false)
        } else {
            applyOrientationPolicy(TouchpadOrientation.Policy.LANDSCAPE, preferSensorLandscapeSide = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        C.apply(this)
        appliedTheme = C.theme
        instance = this
        cachedDensity = resources.displayMetrics.density
        baseRotationTurns = TouchpadOrientation.normalize(display?.rotation ?: Surface.ROTATION_0)
        qaReferenceMask = BuildConfig.DEBUG && (
            savedInstanceState?.getBoolean("qaMask", false) == true ||
                intent.getBooleanExtra("qaMask", false)
            )
        autoRotateEnabled = readAutoRotateEnabled()
        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (!resumed || orientation == ORIENTATION_UNKNOWN) return
                val next = TouchpadOrientation.sensorSide(orientation, sensorSide)
                if (next == sensorSide) return
                sensorSide = next
                refreshOrientationFromSensor()
            }
        }

        var initialGame = false
        if (savedInstanceState == null) {
            wantKeyboard = intent.getBooleanExtra("keyboard", false)
            wantGamepad = intent.getBooleanExtra("gamepad", false)
            intent.removeExtra("keyboard")
            intent.removeExtra("gamepad")
            orientationPolicy = TouchpadOrientation.policyForLaunch(Prefs.touchpadStartOrientation)
            if (wantGamepad) {
                // Explicit gamepad=true wins over the configured launch orientation.
                wantGamepad = false
                initialGame = true
                orientationPolicy = TouchpadOrientation.Policy.LANDSCAPE
            }
            targetContentTurns = TouchpadOrientation.defaultContentTurns(orientationPolicy, baseRotationTurns)
            autoRotatedForGame = false
        } else {
            wantKeyboard = savedInstanceState.getBoolean("wantKeyboard", false)
            wantGamepad = savedInstanceState.getBoolean("wantGamepad", false)
            val savedPolicy = savedInstanceState.getInt("orientationPolicy", -1)
            orientationPolicy = TouchpadOrientation.Policy.entries.getOrNull(savedPolicy)
                ?: TouchpadOrientation.policyForLaunch(Prefs.touchpadStartOrientation)
            val savedTarget = savedInstanceState.getInt("targetContentTurns", -1)
            targetContentTurns = if (savedTarget in 0..3) {
                savedTarget
            } else if (savedInstanceState.containsKey("isLandscape")) {
                if (savedInstanceState.getBoolean("isLandscape")) 1 else 0
            } else {
                TouchpadOrientation.defaultContentTurns(orientationPolicy, baseRotationTurns)
            }
            autoRotatedForGame = savedInstanceState.getBoolean("autoRotatedForGame", false)
            allowPlayer2 = savedInstanceState.getBoolean("allowPlayer2", false)
        }
        stageTurns = TouchpadOrientation.stageTurns(targetContentTurns, baseRotationTurns)
        isLandscape = TouchpadOrientation.isLandscape(targetContentTurns)
        configureImmersiveWindow()
        applyKeepAwake()
        inputManager = getSystemService(InputManager::class.java)

        outerFrame = FrameLayout(this).apply {
            setBackgroundColor(C.bg.toArgb())
            clipChildren = false
            clipToPadding = false
        }
        contentHost = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                if (r - l != or - ol || b - t != ob - ot) updateStageGeometry()
            }
        }
        stage = FrameLayout(this).apply {
            clipChildren = true
            clipToPadding = true
        }
        contentHost.addView(stage, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        padLayer = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            isClickable = false
            isFocusable = false
            setBackgroundColor(Color.TRANSPARENT)
        }
        stage.addView(padLayer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        outerFrame.addView(contentHost, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Hidden single-space EditText to bridge the phone's IME onto the monitor
        typer = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setText(" ")
            setSelection(1)
            addTextChangedListener(object : TextWatcher {
                private var busy = false
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable) {
                    if (busy) return
                    resetIdleTimer()
                    val d = desk()
                    if (s.isEmpty()) d?.sendKey(KeyEvent.KEYCODE_DEL)
                    else if (s.length > 1) {
                        for (part in s.substring(1).split('\n').withIndex()) {
                            if (part.index > 0) d?.sendKey(KeyEvent.KEYCODE_ENTER)
                            if (part.value.isNotEmpty()) d?.typeText(part.value)
                        }
                    }
                    busy = true
                    s.replace(0, s.length, " ")
                    typer.setSelection(1)
                    busy = false
                }
            })
            setOnEditorActionListener { _, _, _ -> resetIdleTimer(); desk()?.sendKey(KeyEvent.KEYCODE_ENTER); true }
            isFocusable = false
            isFocusableInTouchMode = false
        }
        outerFrame.addView(typer, FrameLayout.LayoutParams(1, 1))

        gamepadContainer = FrameLayout(this).apply {
            visibility = View.GONE
        }
        gamepadView = GamepadView(
            this,
            onBackToKeyboard = { exitGamepad() },
            onOpenSettings = { toggleTuningOverlay() },
            onIdleActivity = { lastActivityAt = SystemClock.uptimeMillis() },
            onMiniPadEnabled = { if (resumed) ensureHelperBindings() },
            onWakeFromBlackout = { if (oledStage == 2) setOledStage(lastLitStage) },
        )
        gamepadContainer.addView(gamepadView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val pause = buildGamepadPauseOverlay()
        gamepadPauseOverlay = pause
        gamepadContainer.addView(pause, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        stage.addView(gamepadContainer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Key preview popups draw above the top bar but stay below the tuning overlay.
        keyPopupOverlay = KeyPopupOverlay(
            ctx = this,
            keyboard = { landscapeKeyboard },
            safeTop = { rootMaskInsets.top.roundToInt() },
            safeLeft = { rootMaskInsets.left.roundToInt() },
            safeRight = {
                val stageW = if (::stage.isInitialized && stage.width > 0) {
                    stage.width
                } else {
                    screenMask?.width?.roundToInt() ?: resources.displayMetrics.widthPixels
                }
                stageW - rootMaskInsets.right.roundToInt()
            },
        ).also {
            stage.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }

        // Live Tuning Overlay
        tuningOverlay = TouchpadTuningOverlay(
            ctx = this,
            oledStage = { oledStage },
            applyKeepAwake = ::applyKeepAwake,
            resetIdleTimer = ::resetIdleTimer,
            setOledStage = ::setOledStage,
            currentSystemLinearBrightness = { cachedSysBrightness ?: currentSystemLinearBrightness() },
            applyDimBrightness = { b ->
                val lp = window.attributes
                lp.screenBrightness = b
                window.attributes = lp
            },
            onPixelDitherChanged = { enabled ->
                if (!enabled) padView.clearDither()
                padView.invalidate()
            },
            haptic = ::haptic,
            refreshGamepadConfig = {
                if (::gamepadView.isInitialized) gamepadView.refreshConfig()
                syncMotionSensors()
            },
            ensureHelperBindings = { if (resumed) ensureHelperBindings() },
            recenterMotion = {
                motionController.resetTiltCalibration()
                syncMotionSensors()
            },
        )
        tuningOverlay.onCloseRequest = { toggleTuningOverlay(false) }
        tuningOverlay.view.visibility = View.GONE
        stage.addView(tuningOverlay.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        rebuildTouchpadUi(isLandscape)

        setContentView(outerFrame)
        outerFrame.setOnApplyWindowInsetsListener { v, insets ->
            val multi = isInMultiWindowMode
            val cutout = insets.getInsets(WindowInsets.Type.displayCutout())
            val safe = if (multi) {
                insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            } else {
                cutout
            }
            val ime = insets.getInsets(WindowInsets.Type.ime())
            baseSafeL = safe.left
            baseSafeT = safe.top
            baseSafeR = safe.right
            baseSafeB = safe.bottom
            baseInsetMulti = multi
            // Raw physical-window mask params: cutout bounding rects in window coordinates and
            // rounded corner radii. DisplayMask maps them into the logical stage per stageTurns.
            val ww = if (v.width > 0) v.width.toFloat() else resources.displayMetrics.widthPixels.toFloat()
            val wh = if (v.height > 0) v.height.toFloat() else resources.displayMetrics.heightPixels.toFloat()
            rawMaskWindowW = ww
            rawMaskWindowH = wh
            val dc = insets.displayCutout
            val rects = ArrayList<Rect2>()
            if (dc != null) {
                val bounds = dc.boundingRects
                if (bounds != null) {
                    for (r in bounds) {
                        if (r != null && r.width() > 0 && r.height() > 0) {
                            rects.add(Rect2(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat()))
                        }
                    }
                }
                if (rects.isEmpty()) {
                    // Some platforms expose only the cutout path; use its bounds before falling
                    // back to the coarse safe-edge bands below.
                    try {
                        val p = dc.cutoutPath
                        if (p != null && !p.isEmpty) {
                            val rf = android.graphics.RectF()
                            p.computeBounds(rf, true)
                            if (rf.width() > 0f && rf.height() > 0f) {
                                rects.add(Rect2(rf.left, rf.top, rf.right, rf.bottom))
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
            if (rects.isEmpty() && (cutout.left > 0 || cutout.top > 0 || cutout.right > 0 || cutout.bottom > 0)) {
                // Fallback when the platform reports cutout edges without boundingRects.
                if (cutout.top > 0) rects.add(Rect2(0f, 0f, ww, cutout.top.toFloat()))
                if (cutout.bottom > 0) rects.add(Rect2(0f, wh - cutout.bottom, ww, wh))
                if (cutout.left > 0) rects.add(Rect2(0f, 0f, cutout.left.toFloat(), wh))
                if (cutout.right > 0) rects.add(Rect2(ww - cutout.right, 0f, ww, wh))
            }
            rawCutoutRects.clear()
            rawCutoutRects.addAll(rects)
            var maxRadius = 0f
            try {
                val positions = intArrayOf(
                    RoundedCorner.POSITION_TOP_LEFT,
                    RoundedCorner.POSITION_TOP_RIGHT,
                    RoundedCorner.POSITION_BOTTOM_RIGHT,
                    RoundedCorner.POSITION_BOTTOM_LEFT,
                )
                for (pos in positions) {
                    val rc = insets.getRoundedCorner(pos)
                    if (rc != null && rc.radius > 0 && rc.radius > maxRadius) {
                        maxRadius = rc.radius.toFloat()
                    }
                }
            } catch (_: Exception) {}
            rawCornerRadius = maxRadius
            val imeVisible = insets.isVisible(WindowInsets.Type.ime())
            baseImeVisible = imeVisible
            baseImeBottom = if (imeVisible) ime.bottom else 0
            applyMappedInsets()
            if (imeWasVisible && !imeVisible) {
                // Closing the phone IME via Back does not reliably clear EditText focus; clear it
                // here so a later orientation flip doesn't mistake stale focus for keyboard intent.
                showImeRunnable?.let { ui.removeCallbacks(it) }
                showImeRunnable = null
                if (::typer.isInitialized) {
                    typer.clearFocus()
                    typer.isFocusable = false
                    typer.isFocusableInTouchMode = false
                }
                if (!multi && !isInMultiWindowMode) {
                    v.post { if (hasWindowFocus() && !isInMultiWindowMode) hideSystemBars() }
                    v.postDelayed({ if (hasWindowFocus() && !isInMultiWindowMode) hideSystemBars() }, 150L)
                }
            }
            imeWasVisible = imeVisible
            WindowInsets.CONSUMED
        }
        hideSystemBars()
        if (Build.VERSION.SDK_INT >= 33) {
            (backInvokedCallback as? OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
            }
        }
        ShellClient.onConnected.add(onHelperConnected)
        ShellClient.onDisconnected.add(onHelperDisconnected)
        ShellClient.onRumble.add(onRumble)

        rebuildWorkspaces()
        val defaultMode = TouchpadDefaults.defaultMode(
            isLandscape = isLandscape,
            landscapeIndex = Prefs.touchpadLandscapeDeck,
            portraitIndex = Prefs.touchpadPortraitDeck,
        )
        val savedOrd = savedInstanceState?.getInt("deckMode", -1) ?: -1
        var savedMode = DeckMode.entries.getOrNull(savedOrd) ?: defaultMode
        val wasLandscape = savedInstanceState?.getBoolean("isLandscape", isLandscape) ?: isLandscape
        if (savedInstanceState != null && wasLandscape != isLandscape) {
            savedMode = TouchpadDefaults.deckAfterOrientationChange(
                wasLandscape = wasLandscape,
                isLandscape = isLandscape,
                current = savedMode,
                landscapeIndex = Prefs.touchpadLandscapeDeck,
                portraitIndex = Prefs.touchpadPortraitDeck,
            )
        }
        preBlackoutDeck = DeckMode.entries.getOrNull(savedInstanceState?.getInt("preBlackoutDeck", -1) ?: -1)
        gamepadView.setLocked(savedInstanceState?.getBoolean("gamepadLocked", false) ?: false)
        val restoredMode = when {
            !isLandscape && savedMode == DeckMode.KB -> DeckMode.PAD
            !isLandscape && savedMode == DeckMode.GAME -> TouchpadDefaults.defaultMode(
                false, Prefs.touchpadLandscapeDeck, Prefs.touchpadPortraitDeck,
            )
            else -> savedMode
        }
        val initialOled = savedInstanceState?.getInt("oledStage") ?: Prefs.touchpadDefaultOled
        lastLit = savedInstanceState?.getInt("lastLitStage") ?: if (initialOled != 2) initialOled else 1
        if (savedOrd == DeckMode.GAME.ordinal && restoredMode != DeckMode.GAME && ShellClient.connected) {
            gamepadStarted = false
            ShellClient.stopGamepad()
        }
        val openGame = initialGame || wantGamepad
        wantGamepad = false
        if (openGame) switchDeck(DeckMode.GAME) else switchDeck(restoredMode)
        setOledStage(initialOled)
    }

    private fun buildTouchpadRoot() {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.bg.toArgb())
            clipChildren = false
            clipToPadding = false
        }

        padContainer = FrameLayout(this)
        padView = PadView(this, this)
        padContainer.addView(padView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        statusView = TextView(this).apply {
            setTextColor(C.dim.toArgb())
            textSize = if (isLandscape) 11.5f else 13f
            typeface = monoRegular
            gravity = Gravity.CENTER
            isClickable = false
            alpha = 0.78f
        }
        padContainer.addView(
            statusView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                val m = dp(if (isLandscape) 14 else 28)
                leftMargin = m
                rightMargin = m
            },
        )

        hudView = TextView(this).apply {
            setTextColor(C.text.toArgb())
            textSize = 13f
            typeface = monoBold
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = pillBg(C.bg.toArgb(), radiusDp = 0, strokeColor = C.accent.toArgb(), strokeDp = 2)
            alpha = 0f
            isClickable = false
        }
        padContainer.addView(
            hudView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(12)
            },
        )

        fun holdMouseButton(text: String, btnCode: Int): TextView = TextView(this).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextColor(C.text.toArgb())
            textSize = if (isLandscape) 12.5f else 13f
            typeface = monoBold
            val idleBg = pillBg(C.surface.toArgb(), radiusDp = 0)
            val activeBg = pillBg(C.accent.toArgb(), radiusDp = 0, strokeColor = C.accent.toArgb())
            background = idleBg
            var held = false
            val release = {
                if (held) {
                    held = false
                    background = idleBg
                    setTextColor(C.text.toArgb())
                    ShellClient.pointer(Pointer.BUTTON, btnCode, 0)
                }
            }
            heldMouseReleases.add(release)
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        held = true
                        resetIdleTimer()
                        v.background = activeBg
                        (v as TextView).setTextColor(C.onAccent.toArgb())
                        haptic(HapticKind.CLICK)
                        ShellClient.pointer(Pointer.BUTTON, btnCode, 1)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release()
                }
                true
            }
        }

        fun clickToolButton(text: String, textSizeSp: Float = 13f, onClick: () -> Unit): TextView = TextView(this).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextColor(C.text.toArgb())
            textSize = textSizeSp
            typeface = monoRegular
            background = pillBg(C.surface.toArgb(), radiusDp = 0)
            setOnClickListener { resetIdleTimer(); haptic(HapticKind.TICK); onClick() }
        }

        fun clickNavButton(icon: NavIcon, description: String, onClick: () -> Unit): ImageButton = ImageButton(this).apply {
            contentDescription = description
            tooltipText = description
            scaleType = ImageView.ScaleType.CENTER
            setPadding(0, 0, 0, 0)
            background = pillBg(C.surface.toArgb(), radiusDp = 0)
            setImageDrawable(navIconSelector(this@TouchpadActivity, icon))
            setOnClickListener {
                resetIdleTimer()
                haptic(HapticKind.TICK)
                onClick()
            }
        }

        if (isLandscape) {
            topBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(8))
            }

            // Top-left mouse cluster under the left thumb
            fun addMouseChip(label: String, desc: String, widthDp: Int, heightDp: Int, code: Int) {
                val b = holdMouseButton(label, code)
                b.contentDescription = desc
                b.tooltipText = desc
                hideOnBlackout += b
                topBar.addView(b, LinearLayout.LayoutParams(dp(widthDp), dp(heightDp)).apply { rightMargin = dp(4) })
            }
            addMouseChip("Left", "Left mouse button", 64, 48, BTN_LEFT)
            addMouseChip("Right", "Right mouse button", 64, 48, BTN_RIGHT)
            addMouseChip("Mid", "Middle mouse button", 48, 48, BTN_MIDDLE)

            // Single deck dropdown (Pad | KB | Keys | Media | 123 | Game)
            val deckBtn = buildDeckMenuButton()
            deckMenuButton = deckBtn
            hideOnBlackout += deckBtn
            topBar.addView(deckBtn, LinearLayout.LayoutParams(dp(88), dp(48)).apply { leftMargin = dp(2) })

            wsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            hideOnBlackout += wsRow
            val wsScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                setFillViewport(false)
                addView(wsRow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            }
            hideOnBlackout += wsScroll
            topBar.addView(wsScroll, LinearLayout.LayoutParams(0, dp(48), 1f))

            val navRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun addLandscapeNav(icon: NavIcon, desc: String, onClick: () -> Unit) {
                val b = clickNavButton(icon, desc, onClick)
                hideOnBlackout += b
                navRow.addView(b, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
            }
            addLandscapeNav(NavIcon.BACK, "Back") { desk()?.navigateBack() }
            addLandscapeNav(NavIcon.HOME, "Home") { desk()?.showDesktop() }
            addLandscapeNav(NavIcon.OVERVIEW, "Overview") { desk()?.toggleOverview() }
            topBar.addView(navRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(4)
            })

            val rotateBtn = clickToolButton("↻", 13f) { toggleOrientation() }
            val gearBtn = clickToolButton("⚙", 12f) { toggleTuningOverlay() }
            hideOnBlackout += rotateBtn
            hideOnBlackout += gearBtn
            topBar.addView(rotateBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
            topBar.addView(gearBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })

            dimBtn = clickToolButton("Dim", 11f) { cycleDim() }.apply {
                setOnLongClickListener {
                    haptic(HapticKind.SNAP)
                    setOledStage(2)
                    true
                }
            }
            topBar.addView(dimBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })

            rootLayout.addView(topBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            val bodyRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
                clipToPadding = false
            }

            val deck = CornerClipFrameLayout(this).apply {
                clipChildren = false
                clipToPadding = false
            }
            leftDeck = deck
            val kb = LandscapeKeyboard(
                this,
                deskProvider = ::desk,
                hapticsEnabled = { Prefs.touchpadHaptics },
                onKeyFlash = ::flashHud,
                onActivity = ::resetIdleTimer,
            )
            landscapeKeyboard = kb
            keyPopupOverlay?.let { overlay -> kb.popupHostInvalidator = { overlay.invalidate() } }
            deck.addView(kb, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

            keysDeck = decks.buildKeysDeck().also {
                it.visibility = View.GONE
                deck.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            mediaDeck = decks.buildMediaDeck().also {
                it.visibility = View.GONE
                deck.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            numpadDeck = decks.buildNumpadDeck().also {
                it.visibility = View.GONE
                deck.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            bodyRow.addView(deck, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 2.35f))
            val sidePad = CornerClipFrameLayout(this).apply {
                clipChildren = false
                clipToPadding = false
            }
            sidePadView = sidePad
            padSlot = sidePad
            sidePad.addView(padContainer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            bodyRow.addView(
                sidePad,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.0f).apply { leftMargin = dp(8) },
            )
            rootLayout.addView(bodyRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        } else {
            // Portrait: workspace pills + deck dropdown + top-right tools -> Deck -> nav bar
            topBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(8))
            }
            hideOnBlackout += topBar
            wsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val wsScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                setFillViewport(false)
                addView(wsRow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            }
            topBarWsScroll = wsScroll
            topBar.addView(wsScroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            // Flexible spacer across a narrow top-center punch-hole (visible only when mask has
            // one and the stage is portrait; wsScroll then gets a fixed width left of the hole).
            val holeSpacer = View(this).apply { visibility = View.GONE }
            topBarHoleSpacer = holeSpacer
            topBar.addView(holeSpacer, LinearLayout.LayoutParams(0, 1, 1f))

            deckMenuButton = buildDeckMenuButton()
            topBar.addView(deckMenuButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply { leftMargin = dp(4) })

            val rotateBtn = clickToolButton("↻", 13f) { toggleOrientation() }
            hideOnBlackout += rotateBtn
            topBar.addView(rotateBtn, LinearLayout.LayoutParams(dp(34), dp(34)).apply { leftMargin = dp(2) })
            val gearBtn = clickToolButton("⚙", 12f) { toggleTuningOverlay() }
            hideOnBlackout += gearBtn
            topBar.addView(gearBtn, LinearLayout.LayoutParams(dp(34), dp(34)).apply { leftMargin = dp(2) })
            dimBtn = clickToolButton("Dim", 11f) { cycleDim() }.apply {
                setOnLongClickListener {
                    haptic(HapticKind.SNAP)
                    setOledStage(2)
                    true
                }
            }
            topBar.addView(dimBtn, LinearLayout.LayoutParams(dp(42), dp(34)).apply { leftMargin = dp(2) })
            rootLayout.addView(topBar)

            val deck = FrameLayout(this)
            deck.addView(padContainer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

            keysDeck = decks.buildKeysDeck().also {
                it.visibility = View.GONE
                deck.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            mediaDeck = decks.buildMediaDeck().also {
                it.visibility = View.GONE
                deck.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            numpadDeck = decks.buildNumpadDeck().also {
                it.visibility = View.GONE
                deck.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            rootLayout.addView(deck, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

            // Mouse buttons sit inside the lower touchpad panel (the circled area above the nav bar).
            val dock = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(6), 0, dp(6), dp(6))
            }
            mouseDock = dock
            fun addDockButton(label: String, code: Int, weight: Float) {
                val b = holdMouseButton(label, code)
                dock.addView(b, LinearLayout.LayoutParams(0, dp(42), weight).apply { setMargins(dp(3), 0, dp(3), 0) })
            }
            addDockButton("Left", BTN_LEFT, 1.8f)
            addDockButton("Mid", BTN_MIDDLE, 0.9f)
            addDockButton("Right", BTN_RIGHT, 1.5f)
            padContainer.addView(
                dock,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM),
            )

            val bar = CornerClipLinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            bottomBar = bar
            fun addBottom(v: View, weight: Float) {
                hideOnBlackout += v
                bar.addView(v, LinearLayout.LayoutParams(0, dp(54), weight).apply { setMargins(dp(3), 0, dp(3), 0) })
            }
            addBottom(clickNavButton(NavIcon.BACK, "Back") { desk()?.navigateBack() }, 1.0f)
            addBottom(clickNavButton(NavIcon.HOME, "Home") { desk()?.showDesktop() }, 1.0f)
            addBottom(clickNavButton(NavIcon.OVERVIEW, "Overview") { desk()?.toggleOverview() }, 1.0f)
            addBottom(clickToolButton("Kb", 13f, ::toggleKeyboard), 1.2f)
            rootLayout.addView(bar)
        }
    }

    private fun buildDeckMenuButton(): TextView = TextView(this).apply {
        text = "${deckMode.label} ▾"
        gravity = Gravity.CENTER
        textSize = 11.5f
        typeface = monoBold
        setTextColor(C.text.toArgb())
        setPadding(dp(6), 0, dp(6), 0)
        background = pillBg(C.field.toArgb(), radiusDp = 0)
        contentDescription = "Deck mode: ${deckMode.label}"
        setOnClickListener {
            haptic(HapticKind.TICK)
            toggleDeckMenu()
        }
    }

    private fun buildGamepadPauseOverlay(): FrameLayout {
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(190, 0, 0, 0))
            isClickable = true
            setOnTouchListener { _, _ -> true }
            visibility = View.GONE
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = pillBg(C.bg.toArgb(), radiusDp = 0, strokeColor = C.accent.toArgb(), strokeDp = 2)
            isClickable = true
        }
        card.addView(TextView(this).apply {
            text = "Controller detected"
            setTextColor(C.text.toArgb())
            textSize = 16f
            typeface = monoBold
            gravity = Gravity.CENTER
        })
        val msg = TextView(this).apply {
            setTextColor(C.dim.toArgb())
            textSize = 13f
            typeface = monoRegular
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(14))
        }
        gamepadPauseMsg = msg
        card.addView(msg, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        fun pauseBtn(label: String, accent: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = if (accent) monoBold else monoRegular
            setTextColor(if (accent) C.onAccent.toArgb() else C.text.toArgb())
            background = pillBg(
                if (accent) C.accent.toArgb() else C.field.toArgb(),
                radiusDp = 0,
                strokeColor = if (accent) C.accent.toArgb() else C.stroke.toArgb(),
            )
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener {
                haptic(HapticKind.TICK)
                onClick()
            }
        }
        val exitBtn = pauseBtn("Exit gamepad", accent = false) {
            allowPlayer2 = false
            exitGamepad()
        }
        val p2Btn = pauseBtn("Use as Player 2", accent = true) {
            allowPlayer2 = true
            syncGamepadSession()
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(exitBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        row.addView(p2Btn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        scrim.addView(
            card,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                leftMargin = dp(24)
                rightMargin = dp(24)
            },
        )
        return scrim
    }

    private fun showGamepadPause(hw: String) {
        val overlay = gamepadPauseOverlay ?: return
        gamepadPauseMsg?.text = "Hardware controller in use:\n$hw\n\nOn-screen gamepad paused to prevent input conflicts."
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
    }

    private fun hideGamepadPause() {
        if (gamepadPauseOverlay?.visibility == View.VISIBLE) gamepadPauseOverlay?.visibility = View.GONE
    }

    private fun findHardwareGamepadName(): String? {
        val im = inputManager ?: return null
        for (id in im.inputDeviceIds) {
            val dev = im.getInputDevice(id) ?: continue
            if (GamepadMath.isHardwareGamepad(dev.isVirtual, dev.isExternal, dev.controllerNumber, dev.name, dev.sources)) {
                return dev.name
            }
        }
        return null
    }

    private fun stopGamepadIfRunning() {
        if (!gamepadStarted) return
        gamepadStarted = false
        ShellClient.stopGamepad()
    }

    private fun gamepadActive() = resumed && deckMode == DeckMode.GAME && isLandscape

    private fun currentMotionConfig(): MotionConfig = MotionConfig(
        gyroAim = Prefs.gamepadGyroAim,
        gyroSensitivity = Prefs.gamepadGyroSensitivity,
        gyroInvertY = Prefs.gamepadGyroInvertY,
        tiltSteer = Prefs.gamepadTiltSteer,
        tiltSensitivity = Prefs.gamepadTiltSensitivity,
        tiltDeadzone = Prefs.gamepadTiltDeadzone,
    )

    private fun pushMotionState() {
        if (!::gamepadView.isInitialized) return
        if (motionFeedActive) {
            gamepadView.setMotionInputs(motionController.gyroX, motionController.gyroY, motionController.tiltX)
        } else {
            gamepadView.setMotionInputs(0f, 0f, 0f)
        }
    }

    /** Motion samples are consumed only while the on-screen gamepad is actually driving HID. */
    private fun motionFeedAllowed(): Boolean {
        if (!resumed || oledStage == 2 || isTuningVisible()) return false
        if (deckMode != DeckMode.GAME || !isLandscape) return false
        if (!::gamepadView.isInitialized || !gamepadView.isHidReady()) return false
        if (!gamepadStarted) return false
        if (allowPlayer2) return true
        return findHardwareGamepadName() == null
    }

    /**
     * Reconcile sensor registration and motion config with the current lifecycle/deck state.
     * Called from onResume/onPause/onDestroy, switchDeck, applyOrientation, toggleTuningOverlay,
     * setOledStage, helper/session callbacks and tuning-overlay config changes. Registers
     * TYPE_GYROSCOPE / TYPE_ACCELEROMETER only for enabled features while Game is live with the
     * tuning overlay hidden, screen out of blackout, and helper/HID ready; unregisters and
     * zeroes motion otherwise. Missing sensors degrade gracefully to no registration.
     */
    private fun syncMotionSensors() {
        val cfg = currentMotionConfig()
        motionController.setContentTurns(targetContentTurns)
        motionController.setConfig(cfg)
        val sm = sensorManager ?: try {
            getSystemService(SensorManager::class.java)?.also { sensorManager = it }
        } catch (_: Exception) {
            null
        }
        if (sm != null) {
            if (gyroSensor == null) gyroSensor = try { sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) } catch (_: Exception) { null }
            if (accelSensor == null) accelSensor = try { sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) } catch (_: Exception) { null }
        }
        val allowed = motionFeedAllowed()
        val wantGyro = allowed && cfg.gyroAim && gyroSensor != null
        val wantAccel = allowed && cfg.tiltSteer && accelSensor != null
        if (wantGyro != motionGyroRegistered || wantAccel != motionAccelRegistered) {
            if (sm != null) {
                try { sm.unregisterListener(motionSensorListener) } catch (_: Exception) {}
            }
            motionGyroRegistered = false
            motionAccelRegistered = false
            if (sm != null) {
                if (wantGyro) {
                    try {
                        motionGyroRegistered = sm.registerListener(
                            motionSensorListener, gyroSensor, SensorManager.SENSOR_DELAY_GAME, ui,
                        )
                    } catch (_: Exception) { motionGyroRegistered = false }
                }
                if (wantAccel) {
                    try {
                        motionAccelRegistered = sm.registerListener(
                            motionSensorListener, accelSensor, SensorManager.SENSOR_DELAY_GAME, ui,
                        )
                    } catch (_: Exception) { motionAccelRegistered = false }
                }
            }
        }
        val nowActive = allowed && (motionGyroRegistered || motionAccelRegistered)
        if (!nowActive) {
            if (motionFeedActive) {
                motionFeedActive = false
                ui.removeCallbacks(motionWatchdog)
                lastMotionSampleMs = 0L
                motionController.reset()
            }
        } else if (!motionFeedActive) {
            // Entering Game, resuming, waking from blackout or closing the tuning overlay:
            // filter state starts clean and the next accelerometer sample captures the neutral
            // hold (the user can keep holding the phone comfortably).
            motionFeedActive = true
            motionController.resetTiltCalibration()
            lastMotionSampleMs = SystemClock.uptimeMillis()
            ui.removeCallbacks(motionWatchdog)
            ui.postDelayed(motionWatchdog, MOTION_WATCHDOG_MS)
        }
        pushMotionState()
    }

    private fun releaseMotionSensors() {
        ui.removeCallbacks(motionWatchdog)
        lastMotionSampleMs = 0L
        try { sensorManager?.unregisterListener(motionSensorListener) } catch (_: Exception) {}
        motionGyroRegistered = false
        motionAccelRegistered = false
        motionFeedActive = false
        motionController.reset()
        if (::gamepadView.isInitialized) gamepadView.setMotionInputs(0f, 0f, 0f)
    }

    private fun syncGamepadSession(forceStart: Boolean = false) {
        if (!::gamepadView.isInitialized) return
        if (!gamepadActive()) {
            hideGamepadPause()
            gamepadView.setRumble(0, 0)
            gamepadView.cancelAll()
            gamepadView.setHidReady(false)
            stopGamepadIfRunning()
            syncMotionSensors()
            return
        }
        val hw = if (allowPlayer2) null else findHardwareGamepadName()
        if (hw != null) {
            showGamepadPause(hw)
            gamepadView.setRumble(0, 0)
            gamepadView.cancelAll()
            gamepadView.setHidReady(false)
            stopGamepadIfRunning()
            syncMotionSensors()
            return
        }
        hideGamepadPause()
        if (!ShellClient.connected) {
            gamepadStarted = false
            gamepadView.setRumble(0, 0)
            gamepadView.setHidReady(false)
            syncMotionSensors()
            return
        }
        if (forceStart || !gamepadStarted) {
            val wasStarted = gamepadStarted
            gamepadStarted = true
            if (!wasStarted) gamepadView.setHidReady(false)
            ShellClient.startGamepad(desk()?.id ?: -1) { r ->
                val ok = r != null && r.startsWith("ok")
                if (!ok) gamepadStarted = false
                if (::gamepadView.isInitialized) {
                    val ready = ok && gamepadActive() && (allowPlayer2 || findHardwareGamepadName() == null)
                    gamepadView.setHidReady(ready)
                }
                syncMotionSensors()
            }
        }
        syncMotionSensors()
    }

    private fun ensureHelperBindings() {
        if (!ShellClient.connected) {
            gamepadStarted = false
            if (::gamepadView.isInitialized) gamepadView.setHidReady(false)
            return
        }
        if (deckMode == DeckMode.GAME) syncGamepadSession(forceStart = true)
        val d = desk()
        if (d != null || (deckMode == DeckMode.GAME && (Prefs.gamepadMiniPad || Prefs.gamepadAnalogTrackpad != 0))) {
            ShellClient.request("pointer_start", d?.id ?: 0) { r ->
                if (r == null && d != null) {
                    statusView?.text = "Could not create the virtual mouse."
                    statusView?.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun refreshStatusText() {
        val d = desk()
        when {
            d == null -> {
                statusView?.visibility = View.VISIBLE
                statusView?.text = "Connect a monitor to use the phone as a touchpad."
            }
            !ShellClient.connected -> {
                statusView?.visibility = View.VISIBLE
                statusView?.text = "The window helper is not running. Start it in Omadesk settings."
            }
            else -> {
                statusView?.text = ""
                statusView?.visibility = View.GONE
            }
        }
    }

    override fun onResume() {
        super.onResume()
        C.apply(this)
        if (appliedTheme != null && appliedTheme != C.theme) {
            recreate()
            return
        }
        resumed = true
        if (deckMode == DeckMode.GAME && ::gamepadView.isInitialized) gamepadView.refreshConfig()
        val currentBaseTurns = TouchpadOrientation.normalize(display?.rotation ?: Surface.ROTATION_0)
        if (currentBaseTurns != baseRotationTurns && ::stage.isInitialized) {
            baseRotationTurns = currentBaseTurns
            val newContentTurns = if (orientationPolicy == TouchpadOrientation.Policy.AUTO) {
                // AUTO follows the new window/sensor orientation instead of keeping an old logical
                // target that would render sideways inside the new locked window frame.
                if (autoRotateEnabled && sensorSide in 0..3) {
                    TouchpadOrientation.resolveContentTurns(
                        policy = TouchpadOrientation.Policy.AUTO,
                        sensorSide = sensorSide,
                        displayRotationTurns = currentBaseTurns,
                        currentContentTurns = targetContentTurns,
                        autoRotateEnabled = true,
                    )
                } else {
                    TouchpadOrientation.defaultContentTurns(
                        TouchpadOrientation.Policy.AUTO, currentBaseTurns,
                    )
                }
            } else {
                targetContentTurns
            }
            applyOrientation(orientationPolicy, newContentTurns)
            if (::outerFrame.isInitialized) outerFrame.requestApplyInsets()
        }
        configureImmersiveWindow()
        hideSystemBars()
        try { inputManager?.registerInputDeviceListener(inputDeviceListener, ui) } catch (_: Exception) {}
        autoRotateEnabled = readAutoRotateEnabled()
        try {
            contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, autoRotateObserver,
            )
        } catch (_: Exception) {}
        try { orientationListener?.enable() } catch (_: Exception) {}
        applyKeepAwake()
        rebuildWorkspaces()
        syncTuningOverlay()
        decks.syncVolumeSlider()
        resetIdleTimer()
        if (sensorSide in 0..3) refreshOrientationFromSensor()
        if (wantGamepad) {
            wantGamepad = false
            switchDeck(DeckMode.GAME)
        }
        if (wantKeyboard) {
            wantKeyboard = false
            if (deckMode != DeckMode.GAME) setKeyboard(true)
        }
        ensureHelperBindings()
        refreshStatusText()
        if (::rootLayout.isInitialized) applyMappedInsets()
        syncMotionSensors()
    }

    // ---- Navigation / Mode / OLED Management ------------------------------------------------------

    override fun rebuildWorkspaces() {
        val count = (desk()?.wsCount ?: Prefs.wsCount).coerceIn(1, 9)
        val active = desk()?.workspace ?: 1
        if (wsButtons.size != count) {
            wsRow.removeAllViews()
            wsButtons.clear()
            for (i in 1..count) {
                val pill = TextView(this).apply {
                    text = "$i"
                    gravity = Gravity.CENTER
                    textSize = 12f
                    typeface = monoBold
                    setOnClickListener {
                        haptic(HapticKind.TICK)
                        desk()?.switchWorkspace(i)
                        rebuildWorkspaces()
                        flashHud("Workspace $i")
                    }
                }
                wsButtons.add(pill)
                val wPx = dp(30)
                val hPx = dp(if (isLandscape) 48 else 30)
                val gapPx = dp(if (isLandscape) 2 else 4)
                wsRow.addView(pill, LinearLayout.LayoutParams(wPx, hPx).apply { rightMargin = gapPx })
            }
        }
        wsButtons.forEachIndexed { idx, btn ->
            val on = (idx + 1) == active
            btn.setTextColor(if (on) C.onAccent.toArgb() else C.text.toArgb())
            btn.background = pillBg(
                if (on) C.accent.toArgb() else C.field.toArgb(),
                radiusDp = 0,
                strokeColor = if (on) C.accent.toArgb() else C.stroke.toArgb(),
            )
        }
    }

    private fun syncTuningOverlay() {
        cachedSysBrightness = currentSystemLinearBrightness()
        tuningOverlay.sync()
    }

    private fun toggleTuningOverlay(force: Boolean? = null) {
        val show = force ?: !isTuningVisible()
        if (show) {
            dismissDeckMenu()
            if (oledStage == 2) setOledStage(lastLitStage)
            padView.cancelTransientState()
            if (::gamepadView.isInitialized) {
                gamepadView.setRumble(0, 0)
                gamepadView.cancelAll()
            }
            landscapeKeyboard?.cancelActivePointers()
            landscapeKeyboard?.resetLatches()
            releaseHeldMouseButtons()
            decks.cancelRepeats()
            syncTuningOverlay()
            tuningOverlay.show()
            syncMotionSensors()
        } else {
            tuningOverlay.hide()
            syncMotionSensors()
        }
    }

    private fun cycleDim() {
        setOledStage(when (oledStage) {
            0 -> 1
            1 -> 0
            else -> lastLitStage
        })
    }

    private fun portraitDeckChoices(): List<DeckMode> = DeckMode.entries.filter { it != DeckMode.KB }

    private fun toggleDeckMenu() {
        if (deckMenuOverlay != null) dismissDeckMenu() else showDeckMenu()
    }

    private fun offsetInStage(view: View): Pair<Int, Int> {
        var x = view.left
        var y = view.top
        var p = view.parent
        while (p is View && p !== stage) {
            x += p.left
            y += p.top
            p = p.parent
        }
        return x to y
    }

    private fun showDeckMenu() {
        val anchor = deckMenuButton ?: return
        dismissDeckMenu()
        val modes = if (isLandscape) DeckMode.entries else portraitDeckChoices()
        // In-stage dropdown so it rotates and anchors with the rotated logical stage (a separate
        // ListPopupWindow/PopupWindow would stay in the unrotated window coordinate space).
        val overlay = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            setOnClickListener { dismissDeckMenu() }
        }
        val menuW = dp(136)
        val rowH = dp(44)
        val rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
        }
        for (mode in modes) {
            val tv = TextView(this).apply {
                text = mode.label
                gravity = Gravity.CENTER_VERTICAL
                textSize = 13f
                typeface = monoBold
                setPadding(dp(14), dp(10), dp(14), dp(10))
                val on = mode == deckMode
                setTextColor(if (on) C.onAccent.toArgb() else C.text.toArgb())
                background = pillBg(
                    if (on) C.accent.toArgb() else C.bg.toArgb(),
                    radiusDp = 0,
                    strokeColor = if (on) C.accent.toArgb() else C.stroke.toArgb(),
                )
                setOnClickListener {
                    resetIdleTimer()
                    haptic(HapticKind.TICK)
                    dismissDeckMenu()
                    switchDeck(mode)
                }
            }
            rows.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowH))
        }
        val panel = FrameLayout(this).apply {
            isClickable = true
            background = pillBg(C.bg.toArgb(), radiusDp = 0, strokeColor = C.accent.toArgb(), strokeDp = 2)
        }
        val (ax, ay) = offsetInStage(anchor)
        val stageW = when {
            ::stage.isInitialized && stage.width > 0 -> stage.width
            ::rootLayout.isInitialized && rootLayout.width > 0 -> rootLayout.width
            else -> menuW
        }
        val stageH = when {
            ::stage.isInitialized && stage.height > 0 -> stage.height
            ::rootLayout.isInitialized && rootLayout.height > 0 -> rootLayout.height
            else -> 0
        }
        val left = ax.coerceIn(0, maxOf(0, stageW - menuW))
        val fullH = modes.size * rowH
        val margin = dp(6)
        var top = (ay + anchor.height + dp(4)).coerceAtLeast(0)
        if (stageH > 0 && top + dp(44) > stageH - margin) {
            top = (stageH - margin - dp(44)).coerceAtLeast(0)
        }
        val boundedH = if (stageH > 0) maxOf(dp(44), stageH - margin - top) else fullH
        val panelH = minOf(fullH, boundedH)
        if (panelH < fullH) {
            val scroll = ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                addView(rows, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            }
            panel.addView(scroll, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, panelH))
        } else {
            panel.addView(rows, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        overlay.addView(
            panel,
            FrameLayout.LayoutParams(menuW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
                leftMargin = left
                topMargin = top
            },
        )
        stage.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        deckMenuOverlay = overlay
    }

    private fun dismissDeckMenu() {
        val overlay = deckMenuOverlay ?: return
        (overlay.parent as? ViewGroup)?.removeView(overlay)
        deckMenuOverlay = null
    }

    private fun updateModeTabs() {
        deckMenuButton?.text = "${deckMode.label} ▾"
        deckMenuButton?.contentDescription = "Deck mode: ${deckMode.label}"
    }

    private fun exitGamepad() {
        if (oledStage == 2) setOledStage(lastLitStage)
        allowPlayer2 = false
        if (::gamepadView.isInitialized) gamepadView.setLocked(false)
        // Back to KB always returns to the landscape keyboard deck (including after entering Game from
        // portrait with auto-rotation) instead of restoring the portrait Pad deck.
        autoRotatedForGame = false
        switchDeck(DeckMode.KB)
    }

    private fun switchDeck(mode: DeckMode) {
        dismissDeckMenu()
        val target = if (!isLandscape && mode == DeckMode.KB) DeckMode.PAD else mode
        if (target == DeckMode.GAME && !isLandscape) {
            // Entering Game from portrait rotates the logical stage to landscape in place, with no
            // display-0 orientation request and no Activity recreation.
            autoRotatedForGame = true
            orientationPolicy = TouchpadOrientation.Policy.LANDSCAPE
            applyOrientationPolicy(TouchpadOrientation.Policy.LANDSCAPE, preferSensorLandscapeSide = true)
            if (!isLandscape) {
                if (ShellClient.connected) {
                    gamepadStarted = false
                    ShellClient.stopGamepad()
                }
                updateModeTabs()
                applyLayoutInsets()
                syncMotionSensors()
                return
            }
        }
        val prevMode = deckMode
        deckMode = target
        decks.cancelRepeats()
        decks.resetModifiers()
        releaseHeldMouseButtons()
        if (prevMode == DeckMode.KB && target != DeckMode.KB) {
            landscapeKeyboard?.cancelActivePointers()
            landscapeKeyboard?.resetLatches()
        }
        if (target != DeckMode.GAME && (prevMode == DeckMode.PAD || (isPadReady() && padView.isInteracting()))) padView.cancelTransientState()
        hostPadForDeck()
        if (target == DeckMode.GAME) {
            padView.cancelTransientState()
            rootLayout.visibility = View.GONE
            gamepadContainer.visibility = View.VISIBLE
            gamepadView.setOledStage(oledStage)
            gamepadView.refreshConfig()
            gamepadView.setHidReady(false)
            if (prevMode != DeckMode.GAME) motionController.resetTiltCalibration()
            if (resumed) ensureHelperBindings()
            syncMotionSensors()
        } else {
            if (prevMode == DeckMode.GAME || (::gamepadContainer.isInitialized && gamepadContainer.visibility == View.VISIBLE)) {
                gamepadView.setRumble(0, 0)
                gamepadView.cancelAll()
                gamepadContainer.visibility = View.GONE
                rootLayout.visibility = View.VISIBLE
                gamepadView.setHidReady(false)
                hideGamepadPause()
                allowPlayer2 = false
                gamepadStarted = false
                ShellClient.stopGamepad()
                autoRotatedForGame = false
            }
            if (isLandscape) {
                val fullBleed = target == DeckMode.PAD
                leftDeck?.visibility = if (fullBleed) View.GONE else View.VISIBLE
                padSlot?.visibility = View.VISIBLE
                landscapeKeyboard?.visibility = if (target == DeckMode.KB) View.VISIBLE else View.GONE
            } else {
                padContainer.visibility = if (target == DeckMode.PAD) View.VISIBLE else View.GONE
            }
            keysDeck?.visibility = if (target == DeckMode.KEYS) View.VISIBLE else View.GONE
            mediaDeck?.visibility = if (target == DeckMode.MEDIA) View.VISIBLE else View.GONE
            numpadDeck?.visibility = if (target == DeckMode.NUMPAD) View.VISIBLE else View.GONE
            if (target == DeckMode.MEDIA) decks.syncVolumeSlider()
        }
        updateModeTabs()
        syncMouseDockVisibility()
        applyLayoutInsets()
        syncMotionSensors()
    }

    private fun syncMouseDockVisibility() {
        mouseDock?.visibility = if (oledStage != 2 && !isLandscape && deckMode == DeckMode.PAD) View.VISIBLE else View.GONE
    }

    private fun currentSystemLinearBrightness(): Float? {
        val raw = try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
        } catch (_: Exception) {
            -1
        }
        if (raw <= 0) return null
        val norm = (if (raw > 255) raw / 4095f else raw / 255f).coerceIn(0.01f, 1f)
        return Math.pow(norm.toDouble(), 1.5).toFloat().coerceIn(0.002f, 1f)
    }

    override fun setOledStage(stage: Int) {
        val next = stage.coerceIn(0, 2)
        if (next == 2 && oledStage != 2 && ::typer.isInitialized) setKeyboard(false)
        oledStage = next
        if (oledStage != 2) lastLit = oledStage
        if (deckMode != DeckMode.GAME) {
            if (oledStage == 2 && deckMode != DeckMode.PAD) {
                preBlackoutDeck = deckMode
                switchDeck(DeckMode.PAD)
            } else if (oledStage != 2) {
                preBlackoutDeck?.let {
                    preBlackoutDeck = null
                    if (it != DeckMode.GAME) switchDeck(it)
                }
            }
        }
        val sysLinear = currentSystemLinearBrightness().also { cachedSysBrightness = it }
        val lp = window.attributes
        lp.screenBrightness = when (oledStage) {
            0 -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            1 -> TouchpadMath.dimBrightness(Prefs.touchpadDimBrightness, sysLinear)
            else -> 0.001f
        }
        window.attributes = lp
        applyOledChrome()
        syncMotionSensors()
        if (oledStage == 0) flashHud("Normal brightness")
        else if (oledStage == 1) flashHud("Dim (${Prefs.touchpadDimBrightness}%)")
    }

    private fun applyOledChrome() {
        val black = oledStage == 2
        outerFrame.setBackgroundColor(if (black) Color.BLACK else C.bg.toArgb())
        applyLayoutInsets()
        if (black) {
            dismissDeckMenu()
            if (::padView.isInitialized) padView.cancelTransientState()
            landscapeKeyboard?.cancelActivePointers()
            releaseHeldMouseButtons()
            if (::decks.isInitialized) decks.cancelRepeats()
            topBar.visibility = View.GONE
            bottomBar?.visibility = View.GONE
        } else {
            topBar.visibility = View.VISIBLE
            bottomBar?.visibility = View.VISIBLE
            for (v in hideOnBlackout) v.visibility = View.VISIBLE
        }
        syncMouseDockVisibility()
        statusView?.visibility = if (black || statusView?.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (black) hudView?.alpha = 0f
        val dimmed = oledStage == 1
        if (!black) {
            dimBtn?.apply {
                setTextColor(if (dimmed) C.onAccent.toArgb() else C.text.toArgb())
                background = pillBg(
                    if (dimmed) C.accent.toArgb() else C.surface.toArgb(),
                    radiusDp = 0,
                    strokeColor = if (dimmed) C.accent.toArgb() else C.stroke.toArgb(),
                )
            }
        }
        if (::gamepadView.isInitialized) gamepadView.setOledStage(oledStage)
        syncSystemBars(black)
        if (::padView.isInitialized) padView.invalidate()
        resetIdleTimer()
    }
}
