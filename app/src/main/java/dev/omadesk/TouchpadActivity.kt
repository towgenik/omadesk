package dev.omadesk

import dev.omadesk.wm.*

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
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
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListPopupWindow
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import dev.omadesk.config.Prefs
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.ShellServer.Pointer
import dev.omadesk.touchpad.BTN_LEFT
import dev.omadesk.touchpad.BTN_MIDDLE
import dev.omadesk.touchpad.BTN_RIGHT
import dev.omadesk.touchpad.DeckMode
import dev.omadesk.touchpad.GamepadMath
import dev.omadesk.touchpad.GamepadView
import dev.omadesk.touchpad.HapticKind
import dev.omadesk.touchpad.LandscapeKeyboard
import dev.omadesk.touchpad.PadHost
import dev.omadesk.touchpad.PadView
import dev.omadesk.touchpad.TouchpadDecks
import dev.omadesk.touchpad.TouchpadDefaults
import dev.omadesk.touchpad.TouchpadMath
import dev.omadesk.touchpad.TouchpadTuningOverlay
import dev.omadesk.touchpad.dp
import dev.omadesk.touchpad.pillBg
import dev.omadesk.ui.C
import dev.omadesk.ui.Theme
import dev.omadesk.wm.Desk
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/**
 * Turns the phone's OLED screen into a Precision Trackpad, Touch Bar, Media Deck, Shortcut Deck,
 * and Numpad for the desktop monitor.
 */
class TouchpadActivity : Activity(), PadHost {
    companion object {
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
    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private var bottomBar: LinearLayout? = null
    private lateinit var wsRow: LinearLayout
    private lateinit var padContainer: FrameLayout
    private lateinit var padView: PadView
    private var leftDeck: FrameLayout? = null
    private var keysDeck: LinearLayout? = null
    private var mediaDeck: LinearLayout? = null
    private var numpadDeck: LinearLayout? = null
    private var landscapeKeyboard: LandscapeKeyboard? = null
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
    private var pendingGame = false
    private var initializing = false
    private var orientationRedirect = false
    private var preGameOrientation: Int? = null
    private val heldMouseReleases = ArrayList<() -> Unit>()

    private var cachedDensity = 1f
    private var cutoutL = 0
    private var cutoutT = 0
    private var cutoutR = 0
    private var cutoutB = 0
    private var outerBottomPad = 0
    private var imeWasVisible = false
    private var lastActivityAt = 0L
    private var cachedSysBrightness: Float? = null

    private var statusView: TextView? = null
    private var hudView: TextView? = null
    private var dimBtn: TextView? = null
    private var deckMenuButton: TextView? = null
    private var deckMenuPopup: ListPopupWindow? = null
    private var mouseDock: LinearLayout? = null
    private val hideOnBlackout = ArrayList<View>()

    override var isLandscape = false
        private set
    private val monoRegular = Typeface.MONOSPACE
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private var appliedTheme: Theme? = null

    private val wsButtons = ArrayList<TextView>()
    private val modeButtons = HashMap<DeckMode, TextView>()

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
        }
    }
    private val onHelperDisconnected: () -> Unit = {
        gamepadStarted = false
        if (::gamepadView.isInitialized) {
            gamepadView.setRumble(0, 0)
            gamepadView.setHidReady(false)
        }
        refreshStatusText()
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
        if (orientationRedirect) { finish(); return }
        if (deckMenuPopup?.isShowing == true) { dismissDeckMenu(); return }
        when {
            isTuningVisible() -> toggleTuningOverlay(false)
            deckMode == DeckMode.GAME && isGamepadReady() && gamepadView.isLocked() -> { /* mode lock */ }
            deckMode == DeckMode.GAME -> exitGamepad()
            else -> finish()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (orientationRedirect) { finish(); return }
        if (deckMenuPopup?.isShowing == true) { dismissDeckMenu(); return }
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
        if (orientationRedirect) return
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
        if (orientationRedirect) {
            outState.putBoolean("wantGamepad", wantGamepad)
            outState.putBoolean("wantKeyboard", wantKeyboard)
            return
        }
        outState.putInt("oledStage", oledStage)
        outState.putInt("lastLitStage", lastLitStage)
        outState.putInt("deckMode", deckMode.ordinal)
        outState.putBoolean("wasLandscape", isLandscape)
        outState.putBoolean("autoRotatedForGame", autoRotatedForGame)
        outState.putBoolean("pendingGame", pendingGame)
        outState.putBoolean("wantGamepad", wantGamepad)
        outState.putBoolean("wantKeyboard", wantKeyboard)
        outState.putBoolean("allowPlayer2", allowPlayer2)
        outState.putInt("preBlackoutDeck", preBlackoutDeck?.ordinal ?: -1)
        outState.putInt("preGameOrientation", preGameOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        outState.putBoolean("gamepadLocked", if (::gamepadView.isInitialized) gamepadView.isLocked() else false)
    }

    private fun releaseHeldMouseButtons() {
        for (release in heldMouseReleases) release()
    }

    override fun onPause() {
        if (orientationRedirect) {
            super.onPause()
            return
        }
        resumed = false
        dismissDeckMenu()
        ui.removeCallbacks(idleBlackoutRunnable)
        showImeRunnable?.let { ui.removeCallbacks(it) }
        showImeRunnable = null
        if (::padView.isInitialized) padView.cancelTransientState()
        if (::gamepadView.isInitialized) {
            gamepadView.setRumble(0, 0)
            gamepadView.cancelAll()
            gamepadView.setHidReady(false)
        }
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
        ShellClient.onConnected.remove(onHelperConnected)
        ShellClient.onDisconnected.remove(onHelperDisconnected)
        ShellClient.onRumble.remove(onRumble)
        try { inputManager?.unregisterInputDeviceListener(inputDeviceListener) } catch (_: Exception) {}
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
            if (!::typer.isInitialized) return
            typer.isFocusable = true
            typer.isFocusableInTouchMode = true
            typer.requestFocus()
            // The window may have only just gained focus; the keyboard request is ignored before that.
            val task = Runnable {
                showImeRunnable = null
                if (deckMode != DeckMode.GAME) imm?.showSoftInput(typer, 0)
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

    private fun applyLayoutInsets() {
        if (!::rootLayout.isInitialized) return
        val bottomInset = if (outerBottomPad > 0) 0 else cutoutB
        if (oledStage == 2) {
            rootLayout.setPadding(0, 0, 0, 0)
        } else if (isLandscape) {
            val h = dp(6)
            val v = dp(4)
            rootLayout.setPadding(cutoutL + h, cutoutT + v, cutoutR + h, bottomInset + dp(2))
        } else {
            val h = dp(8)
            rootLayout.setPadding(cutoutL + h, cutoutT + dp(6), cutoutR + h, bottomInset + dp(2))
        }
        if (::gamepadView.isInitialized) {
            gamepadView.setSafeInsets(cutoutL, cutoutT, cutoutR, bottomInset)
        }
        if (::tuningOverlay.isInitialized) {
            tuningOverlay.view.setPadding(cutoutL, cutoutT, cutoutR, bottomInset)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            configureImmersiveWindow()
            hideSystemBars()
        }
    }

    private fun toggleOrientation() {
        autoRotatedForGame = false
        pendingGame = false
        preGameOrientation = null
        if (deckMode == DeckMode.GAME) {
            if (::gamepadView.isInitialized) gamepadView.cancelAll()
            allowPlayer2 = false
            hideGamepadPause()
            gamepadStarted = false
            ShellClient.stopGamepad()
        }
        requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        C.apply(this)
        appliedTheme = C.theme
        instance = this
        cachedDensity = resources.displayMetrics.density
        if (savedInstanceState == null) {
            wantKeyboard = intent.getBooleanExtra("keyboard", false)
            wantGamepad = intent.getBooleanExtra("gamepad", false)
            intent.removeExtra("keyboard")
            intent.removeExtra("gamepad")
            // Apply the configured launch orientation on a fresh launch only. Explicit gamepad=true
            // wins: Game handles its own landscape rotation and restores the configured lock on exit.
            val launchOri = TouchpadDefaults.launchOrientation(Prefs.touchpadStartOrientation)
            if (launchOri != TouchpadDefaults.LaunchOrientation.AUTO && !wantGamepad && !isInMultiWindowMode) {
                val wantLandscape = launchOri == TouchpadDefaults.LaunchOrientation.LANDSCAPE
                requestedOrientation = if (wantLandscape) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                if (wantLandscape != (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)) {
                    orientationRedirect = true
                    return
                }
            }
        } else {
            wantKeyboard = savedInstanceState.getBoolean("wantKeyboard", false)
            wantGamepad = savedInstanceState.getBoolean("wantGamepad", false)
            val pg = savedInstanceState.getInt("preGameOrientation", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
            if (pg != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) preGameOrientation = pg
        }
        autoRotatedForGame = savedInstanceState?.getBoolean("autoRotatedForGame", false) ?: false
        pendingGame = savedInstanceState?.getBoolean("pendingGame", false) ?: false
        allowPlayer2 = savedInstanceState?.getBoolean("allowPlayer2", false) ?: false
        isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        configureImmersiveWindow()
        applyKeepAwake()
        inputManager = getSystemService(InputManager::class.java)

        decks = TouchpadDecks(
            ctx = this,
            isLandscape = isLandscape,
            desk = ::desk,
            haptic = ::haptic,
        )

        outerFrame = FrameLayout(this).apply {
            setBackgroundColor(C.bg.toArgb())
            clipChildren = false
            clipToPadding = false
        }
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.bg.toArgb())
            clipChildren = false
            clipToPadding = false
        }
        applyLayoutInsets()

        // Shared pad container (full-height right panel in landscape, or center area in portrait)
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
            textSize = if (isLandscape) 11.5f else 13f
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

        if (isLandscape) {
            topBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(8))
            }

            // Top-left mouse cluster under the left thumb
            fun addMouseChip(label: String, widthDp: Int, heightDp: Int, code: Int) {
                val b = holdMouseButton(label, code)
                hideOnBlackout += b
                topBar.addView(b, LinearLayout.LayoutParams(dp(widthDp), dp(heightDp)).apply { rightMargin = dp(4) })
            }
            addMouseChip("Left", 52, 42, BTN_LEFT)
            addMouseChip("Right", 52, 42, BTN_RIGHT)
            addMouseChip("Mid", 38, 42, BTN_MIDDLE)

            // Deck mode tabs (Pad | KB | Keys | Media | 123 | Game)
            val modesRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), 0, dp(2), 0)
            }
            hideOnBlackout += modesRow
            for (m in DeckMode.entries) {
                val tab = TextView(this).apply {
                    text = m.label
                    gravity = Gravity.CENTER
                    textSize = 10.5f
                    typeface = monoBold
                    setPadding(dp(6), dp(4), dp(6), dp(4))
                    setOnClickListener {
                        haptic(HapticKind.TICK)
                        switchDeck(m)
                    }
                }
                modeButtons[m] = tab
                modesRow.addView(tab, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)).apply {
                    leftMargin = dp(2)
                })
            }
            topBar.addView(modesRow)

            wsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            hideOnBlackout += wsRow
            val wsScroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                setFillViewport(false)
                addView(wsRow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            }
            hideOnBlackout += wsScroll
            topBar.addView(wsScroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val navRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun addLandscapeNav(label: String, widthDp: Int, onClick: () -> Unit) {
                val b = clickToolButton(label, 10.5f, onClick)
                hideOnBlackout += b
                navRow.addView(b, LinearLayout.LayoutParams(dp(widthDp), dp(36)).apply { leftMargin = dp(2) })
            }
            addLandscapeNav("Back", 42) { desk()?.navigateBack() }
            addLandscapeNav("Home", 42) { desk()?.showDesktop() }
            addLandscapeNav("Overview", 64) { desk()?.toggleOverview() }
            topBar.addView(navRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(4)
            })

            val rotateBtn = clickToolButton("↻", 13f) { toggleOrientation() }
            val gearBtn = clickToolButton("⚙", 12f) { toggleTuningOverlay() }
            hideOnBlackout += rotateBtn
            hideOnBlackout += gearBtn
            topBar.addView(rotateBtn, LinearLayout.LayoutParams(dp(30), dp(36)).apply { leftMargin = dp(2) })
            topBar.addView(gearBtn, LinearLayout.LayoutParams(dp(30), dp(36)).apply { leftMargin = dp(2) })

            dimBtn = clickToolButton("Dim", 11f) { cycleDim() }.apply {
                setOnLongClickListener {
                    haptic(HapticKind.SNAP)
                    setOledStage(2)
                    true
                }
            }
            topBar.addView(dimBtn, LinearLayout.LayoutParams(dp(40), dp(36)).apply { leftMargin = dp(2) })

            rootLayout.addView(topBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            val bodyRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                clipChildren = false
                clipToPadding = false
            }

            val deck = FrameLayout(this).apply {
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
            bodyRow.addView(
                padContainer,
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
            topBar.addView(wsScroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            deckMenuButton = TextView(this).apply {
                text = "${deckMode.label} ▾"
                gravity = Gravity.CENTER
                textSize = 11.5f
                typeface = monoBold
                setTextColor(C.text.toArgb())
                setPadding(dp(8), 0, dp(8), 0)
                background = pillBg(C.field.toArgb(), radiusDp = 0)
                setOnClickListener {
                    haptic(HapticKind.TICK)
                    toggleDeckMenu()
                }
            }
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

            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            bottomBar = bar
            fun addBottom(v: View, weight: Float) {
                hideOnBlackout += v
                bar.addView(v, LinearLayout.LayoutParams(0, dp(54), weight).apply { setMargins(dp(3), 0, dp(3), 0) })
            }
            addBottom(clickToolButton("Back", 13f) { desk()?.navigateBack() }, 1.3f)
            addBottom(clickToolButton("Home", 13f) { desk()?.showDesktop() }, 1.2f)
            addBottom(clickToolButton("Overview", 12.5f) { desk()?.toggleOverview() }, 1.5f)
            addBottom(clickToolButton("Kb", 13f, ::toggleKeyboard), 1.0f)
            rootLayout.addView(bar)
        }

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
        outerFrame.addView(rootLayout, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        gamepadContainer = FrameLayout(this).apply {
            visibility = View.GONE
        }
        gamepadView = GamepadView(
            this,
            onBackToKeyboard = { exitGamepad() },
            onCycleDim = { cycleDim() },
            onLongPressBlackout = { setOledStage(if (oledStage == 2) lastLitStage else 2) },
            onOpenSettings = { toggleTuningOverlay() },
            onIdleActivity = { lastActivityAt = SystemClock.uptimeMillis() },
            onMiniPadEnabled = { if (resumed) ensureHelperBindings() },
        )
        gamepadContainer.addView(gamepadView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val pause = buildGamepadPauseOverlay()
        gamepadPauseOverlay = pause
        gamepadContainer.addView(pause, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        outerFrame.addView(gamepadContainer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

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
            refreshGamepadConfig = { if (::gamepadView.isInitialized) gamepadView.refreshConfig() },
            ensureHelperBindings = { if (resumed) ensureHelperBindings() },
        )
        tuningOverlay.onCloseRequest = { toggleTuningOverlay(false) }
        tuningOverlay.view.visibility = View.GONE
        outerFrame.addView(tuningOverlay.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        applyLayoutInsets()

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
            cutoutL = safe.left
            cutoutT = safe.top
            cutoutR = safe.right
            cutoutB = safe.bottom
            val bottomPad = if (multi) maxOf(safe.bottom, ime.bottom) else ime.bottom
            outerBottomPad = bottomPad
            // Never apply navigationBars() bottom inset to outerFrame: keeps background & pad flush to bottom edge.
            v.setPadding(0, 0, 0, bottomPad)
            applyLayoutInsets()
            val imeVisible = insets.isVisible(WindowInsets.Type.ime())
            if (imeWasVisible && !imeVisible && !multi && !isInMultiWindowMode) {
                v.post { if (hasWindowFocus() && !isInMultiWindowMode) hideSystemBars() }
                v.postDelayed({ if (hasWindowFocus() && !isInMultiWindowMode) hideSystemBars() }, 150L)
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
        val wasLandscape = savedInstanceState?.getBoolean("wasLandscape", isLandscape) ?: isLandscape
        if (savedInstanceState != null && wasLandscape != isLandscape) {
            if (!wasLandscape && isLandscape) {
                // Rotating from portrait to landscape opens the configured landscape default (KB)
                // instead of keeping the portrait touchpad deck.
                if (savedMode == DeckMode.PAD || savedMode == DeckMode.KB) savedMode = defaultMode
            } else if (savedMode == DeckMode.KB || savedMode == DeckMode.GAME) {
                savedMode = defaultMode
            }
        }
        preBlackoutDeck = DeckMode.entries.getOrNull(savedInstanceState?.getInt("preBlackoutDeck", -1) ?: -1)
        gamepadView.setLocked(savedInstanceState?.getBoolean("gamepadLocked", false) ?: false)
        if (wantGamepad) {
            wantGamepad = false
            pendingGame = true
            if (!isLandscape && !isInMultiWindowMode) {
                autoRotatedForGame = true
                preGameOrientation = currentOrConfiguredLaunchOrientation()
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
        val rawMode = when {
            pendingGame && isLandscape -> DeckMode.GAME
            else -> savedMode
        }
        val restoredMode = when {
            !isLandscape && rawMode == DeckMode.KB -> DeckMode.PAD
            !isLandscape && rawMode == DeckMode.GAME && !autoRotatedForGame -> DeckMode.PAD
            else -> rawMode
        }
        val initialOled = savedInstanceState?.getInt("oledStage") ?: Prefs.touchpadDefaultOled
        lastLit = savedInstanceState?.getInt("lastLitStage") ?: if (initialOled != 2) initialOled else 1
        if (savedOrd == DeckMode.GAME.ordinal && restoredMode != DeckMode.GAME && ShellClient.connected) {
            gamepadStarted = false
            ShellClient.stopGamepad()
        }
        initializing = true
        switchDeck(restoredMode)
        initializing = false
        setOledStage(initialOled)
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

    private fun syncGamepadSession(forceStart: Boolean = false) {
        if (!::gamepadView.isInitialized) return
        if (!gamepadActive()) {
            hideGamepadPause()
            gamepadView.setRumble(0, 0)
            gamepadView.cancelAll()
            gamepadView.setHidReady(false)
            stopGamepadIfRunning()
            return
        }
        val hw = if (allowPlayer2) null else findHardwareGamepadName()
        if (hw != null) {
            showGamepadPause(hw)
            gamepadView.setRumble(0, 0)
            gamepadView.cancelAll()
            gamepadView.setHidReady(false)
            stopGamepadIfRunning()
            return
        }
        hideGamepadPause()
        if (!ShellClient.connected) {
            gamepadStarted = false
            gamepadView.setRumble(0, 0)
            gamepadView.setHidReady(false)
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
            }
        }
    }

    private fun ensureHelperBindings() {
        if (!ShellClient.connected) {
            gamepadStarted = false
            if (::gamepadView.isInitialized) gamepadView.setHidReady(false)
            return
        }
        if (deckMode == DeckMode.GAME) syncGamepadSession(forceStart = true)
        val d = desk()
        if (d != null || (deckMode == DeckMode.GAME && Prefs.gamepadMiniPad)) {
            ShellClient.request("pointer_start", d?.id ?: 0) { r ->
                if (r == null && d != null) statusView?.text = "Could not create the virtual mouse."
            }
        }
    }

    private fun refreshStatusText() {
        val d = desk()
        when {
            d == null -> statusView?.text = "Connect a monitor to use the phone as a touchpad."
            !ShellClient.connected -> statusView?.text = "The window helper is not running. Start it in Omadesk settings."
            else -> statusView?.text =
                "Precision OLED Trackpad\n\nTap: click · Double-tap & drag (260ms re-catch)\n" +
                "2 fingers: inertial scroll, tap right-click, pinch zoom\n" +
                "3 fingers: workspaces / Overview / Apps (or drag)\n" +
                "4 fingers: move window / Max / Full · Edge swipe: Back / Quick"
        }
    }

    override fun onResume() {
        super.onResume()
        if (orientationRedirect) return
        C.apply(this)
        if (appliedTheme != null && appliedTheme != C.theme) {
            recreate()
            return
        }
        resumed = true
        configureImmersiveWindow()
        hideSystemBars()
        try { inputManager?.registerInputDeviceListener(inputDeviceListener, ui) } catch (_: Exception) {}
        applyKeepAwake()
        rebuildWorkspaces()
        syncTuningOverlay()
        decks.syncVolumeSlider()
        resetIdleTimer()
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
                val sizePx = dp(if (isLandscape) 28 else 30)
                val gapPx = dp(if (isLandscape) 2 else 4)
                wsRow.addView(pill, LinearLayout.LayoutParams(sizePx, sizePx).apply { rightMargin = gapPx })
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
        } else {
            tuningOverlay.hide()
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
        if (deckMenuPopup?.isShowing == true) dismissDeckMenu() else showDeckMenu()
    }

    private fun showDeckMenu() {
        val anchor = deckMenuButton ?: return
        dismissDeckMenu()
        val modes = portraitDeckChoices()
        val popup = ListPopupWindow(this)
        popup.anchorView = anchor
        popup.setWidth(dp(136))
        popup.isModal = true
        popup.setBackgroundDrawable(pillBg(C.bg.toArgb(), radiusDp = 0, strokeColor = C.accent.toArgb(), strokeDp = 2))
        popup.setVerticalOffset(dp(4))
        popup.setListSelector(ColorDrawable(Color.TRANSPARENT))
        popup.setAdapter(object : ArrayAdapter<DeckMode>(this, 0, modes) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val tv = convertView as? TextView ?: TextView(this@TouchpadActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    textSize = 13f
                    typeface = monoBold
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    layoutParams = android.widget.AbsListView.LayoutParams(
                        android.widget.AbsListView.LayoutParams.MATCH_PARENT,
                        dp(44),
                    )
                }
                val mode = modes[position]
                val on = mode == deckMode
                tv.text = mode.label
                tv.setTextColor(if (on) C.onAccent.toArgb() else C.text.toArgb())
                tv.background = pillBg(
                    if (on) C.accent.toArgb() else C.bg.toArgb(),
                    radiusDp = 0,
                    strokeColor = if (on) C.accent.toArgb() else C.stroke.toArgb(),
                )
                return tv
            }
        })
        popup.setOnItemClickListener { _, _, position, _ ->
            resetIdleTimer()
            haptic(HapticKind.TICK)
            dismissDeckMenu()
            switchDeck(modes[position])
        }
        popup.setOnDismissListener { if (deckMenuPopup === popup) deckMenuPopup = null }
        deckMenuPopup = popup
        try {
            popup.show()
        } catch (_: Exception) {
            deckMenuPopup = null
        }
    }

    private fun dismissDeckMenu() {
        deckMenuPopup?.let { try { it.dismiss() } catch (_: Exception) {} }
        deckMenuPopup = null
    }

    private fun updateModeTabs() {
        deckMenuButton?.text = "${deckMode.label} ▾"
        for ((m, tab) in modeButtons) {
            val on = m == deckMode
            tab.setTextColor(if (on) C.onAccent.toArgb() else C.text.toArgb())
            tab.background = pillBg(
                if (on) C.accent.toArgb() else C.field.toArgb(),
                radiusDp = 0,
                strokeColor = if (on) C.accent.toArgb() else C.stroke.toArgb(),
            )
        }
    }

    private fun exitGamepad() {
        if (oledStage == 2) setOledStage(lastLitStage)
        allowPlayer2 = false
        if (::gamepadView.isInitialized) gamepadView.setLocked(false)
        // Back to KB always returns to the landscape keyboard deck (including after entering Game from
        // portrait with auto-rotation) instead of restoring the portrait Pad deck.
        autoRotatedForGame = false
        pendingGame = false
        preGameOrientation = null
        switchDeck(DeckMode.KB)
    }

    private fun configuredStartOrientation(): Int? = when (TouchpadDefaults.launchOrientation(Prefs.touchpadStartOrientation)) {
        TouchpadDefaults.LaunchOrientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        TouchpadDefaults.LaunchOrientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        TouchpadDefaults.LaunchOrientation.AUTO -> null
    }

    private fun currentOrConfiguredLaunchOrientation(): Int? {
        val cur = requestedOrientation
        if (cur != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) return cur
        return configuredStartOrientation()
    }

    /** Restore the orientation that was active before Game temporarily rotated to landscape. */
    private fun restorePostGameOrientation() {
        if (!autoRotatedForGame) return
        autoRotatedForGame = false
        pendingGame = false
        val target = preGameOrientation ?: configuredStartOrientation() ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        preGameOrientation = null
        requestedOrientation = target
    }

    private fun switchDeck(mode: DeckMode) {
        if (orientationRedirect) return
        dismissDeckMenu()
        val target = if (!isLandscape && mode == DeckMode.KB) DeckMode.PAD else mode
        if (target == DeckMode.GAME && !isLandscape) {
            if (!isInMultiWindowMode) {
                pendingGame = true
                autoRotatedForGame = true
                preGameOrientation = currentOrConfiguredLaunchOrientation()
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                pendingGame = false
                if (ShellClient.connected) {
                    gamepadStarted = false
                    ShellClient.stopGamepad()
                }
            }
            updateModeTabs()
            return
        }
        if (target != DeckMode.GAME && !initializing && (pendingGame || autoRotatedForGame) && deckMode != DeckMode.GAME) {
            // Cancelling a pending Game rotation before choosing another deck.
            pendingGame = false
            if (autoRotatedForGame) restorePostGameOrientation()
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
        if (target == DeckMode.GAME) {
            pendingGame = false
            padView.cancelTransientState()
            rootLayout.visibility = View.GONE
            gamepadContainer.visibility = View.VISIBLE
            gamepadView.setOledStage(oledStage)
            gamepadView.refreshConfig()
            gamepadView.setHidReady(false)
            if (resumed) ensureHelperBindings()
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
                pendingGame = false
                preGameOrientation = null
            }
            if (isLandscape) {
                leftDeck?.visibility = if (target == DeckMode.PAD) View.GONE else View.VISIBLE
                landscapeKeyboard?.visibility = if (target == DeckMode.KB) View.VISIBLE else View.GONE
                (padContainer.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    val margin = if (target == DeckMode.PAD) 0 else dp(8)
                    if (lp.leftMargin != margin) {
                        lp.leftMargin = margin
                        padContainer.layoutParams = lp
                    }
                }
            } else {
                padContainer.visibility = if (target == DeckMode.PAD) View.VISIBLE else View.GONE
            }
            keysDeck?.visibility = if (target == DeckMode.KEYS) View.VISIBLE else View.GONE
            mediaDeck?.visibility = if (target == DeckMode.MEDIA) View.VISIBLE else View.GONE
            numpadDeck?.visibility = if (target == DeckMode.NUMPAD) View.VISIBLE else View.GONE
            if (target == DeckMode.MEDIA) decks.syncVolumeSlider()
        }
        updateModeTabs()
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
        val black = oledStage == 2
        outerFrame.setBackgroundColor(if (black) Color.BLACK else C.bg.toArgb())
        rootLayout.setBackgroundColor(if (black) Color.BLACK else C.bg.toArgb())
        applyLayoutInsets()
        if (black) {
            dismissDeckMenu()
            padView.cancelTransientState()
            landscapeKeyboard?.cancelActivePointers()
            releaseHeldMouseButtons()
            decks.cancelRepeats()
            topBar.visibility = View.GONE
            bottomBar?.visibility = View.GONE
            mouseDock?.visibility = View.GONE
        } else {
            topBar.visibility = View.VISIBLE
            bottomBar?.visibility = View.VISIBLE
            mouseDock?.visibility = View.VISIBLE
            for (v in hideOnBlackout) v.visibility = View.VISIBLE
        }
        statusView?.visibility = if (black) View.GONE else View.VISIBLE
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
        padView.invalidate()
        resetIdleTimer()
        if (oledStage == 0) flashHud("Normal brightness")
        else if (oledStage == 1) flashHud("Dim (${Prefs.touchpadDimBrightness}%)")
    }
}
