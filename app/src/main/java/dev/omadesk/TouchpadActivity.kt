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
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import dev.omadesk.config.Prefs
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.ShellServer.Pointer
import dev.omadesk.touchpad.BTN_LEFT
import dev.omadesk.touchpad.BTN_MIDDLE
import dev.omadesk.touchpad.BTN_RIGHT
import dev.omadesk.touchpad.DeckMode
import dev.omadesk.touchpad.GamepadLayout
import dev.omadesk.touchpad.GamepadView
import dev.omadesk.touchpad.HapticKind
import dev.omadesk.touchpad.LandscapeKeyboard
import dev.omadesk.touchpad.PadHost
import dev.omadesk.touchpad.PadView
import dev.omadesk.touchpad.TouchpadDecks
import dev.omadesk.touchpad.TouchpadMath
import dev.omadesk.touchpad.TouchpadTuningOverlay
import dev.omadesk.touchpad.dp
import dev.omadesk.touchpad.pillBg
import dev.omadesk.ui.C
import dev.omadesk.ui.Theme
import dev.omadesk.wm.Desk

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
            if (a != null && a.resumed) a.setKeyboard(true) else open(ctx, keyboard = true)
        }

        fun hideKeyboard() { instance?.setKeyboard(false) }

        fun open(ctx: Context, keyboard: Boolean = false) {
            val i = Intent(ctx, TouchpadActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("keyboard", keyboard)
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
    private lateinit var gamepadView: GamepadView
    private var preBlackoutDeck: DeckMode? = null
    private lateinit var tuningOverlay: TouchpadTuningOverlay
    private lateinit var decks: TouchpadDecks
    private lateinit var typer: EditText
    private var inputManager: InputManager? = null
    private var gamepadStarted = false
    private var allowPlayer2 = false
    private var autoRotatedForGame = false
    private var insetLeft = 0
    private var insetTop = 0
    private var insetRight = 0
    private var insetBottom = 0
    private var backCallbackRegistered = false

    private val backInvokedCallback: Any? = if (Build.VERSION.SDK_INT >= 33) {
        android.window.OnBackInvokedCallback {
            if (tuningOverlay.isVisible) tuningOverlay.toggle(false)
            else if (deckMode == DeckMode.GAME) exitGameMode()
        }
    } else null

    private val inputDeviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = syncGamepadSession()
        override fun onInputDeviceRemoved(deviceId: Int) {
            if (findHardwareGamepadName() == null) allowPlayer2 = false
            syncGamepadSession()
        }
        override fun onInputDeviceChanged(deviceId: Int) = syncGamepadSession()
    }

    private var statusView: TextView? = null
    private var hudView: TextView? = null
    private var dimBtn: TextView? = null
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
    private var lastLitStage = 0
    private var resumed = false
    private var wantKeyboard = false

    private val hideHud = Runnable {
        hudView?.animate()?.alpha(0f)?.setDuration(240)?.start()
    }
    private val idleBlackoutRunnable = Runnable {
        if (resumed && oledStage != 2 && deckMode != DeckMode.GAME && Prefs.touchpadIdleBlackout > 0 && !tuningOverlay.isVisible) {
            setOledStage(2)
        }
    }

    override fun resetIdleTimer() {
        ui.removeCallbacks(idleBlackoutRunnable)
        val secs = Prefs.touchpadIdleBlackout
        if (resumed && oledStage != 2 && secs > 0) {
            ui.postDelayed(idleBlackoutRunnable, secs * 1000L)
        }
    }

    private fun applyKeepAwake() {
        if (Prefs.touchpadKeepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("keyboard", false)) {
            wantKeyboard = true
            if (resumed) setKeyboard(true)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("oledStage", oledStage)
        outState.putInt("lastLitStage", lastLitStage)
        outState.putString("deckMode", deckMode.name)
        outState.putBoolean("autoRotatedForGame", autoRotatedForGame)
        outState.putBoolean("allowPlayer2", allowPlayer2)
    }

    override fun onPause() {
        resumed = false
        ui.removeCallbacks(idleBlackoutRunnable)
        padView.cancelTransientState()
        gamepadView.releaseAllInputs()
        stopGamepadIfRunning()
        try { inputManager?.unregisterInputDeviceListener(inputDeviceListener) } catch (_: Exception) {}
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (tuningOverlay.isVisible) {
            tuningOverlay.toggle(false)
            return
        }
        if (deckMode == DeckMode.GAME) {
            exitGameMode()
            return
        }
        super.onBackPressed()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        stopGamepadIfRunning()
        syncBackCallback(forceRemove = true)
        try { inputManager?.unregisterInputDeviceListener(inputDeviceListener) } catch (_: Exception) {}
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun syncBackCallback(forceRemove: Boolean = false) {
        if (Build.VERSION.SDK_INT < 33) return
        val cb = backInvokedCallback as? android.window.OnBackInvokedCallback ?: return
        val want = !forceRemove && (deckMode == DeckMode.GAME || tuningOverlay.isVisible)
        if (want && !backCallbackRegistered) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
            backCallbackRegistered = true
        } else if (!want && backCallbackRegistered) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb)
            backCallbackRegistered = false
        }
    }

    fun setKeyboard(show: Boolean) {
        val imm = getSystemService(InputMethodManager::class.java)
        if (show) {
            if (oledStage == 2) setOledStage(lastLitStage)
            typer.requestFocus()
            // The window may have only just gained focus; the keyboard request is ignored before that.
            typer.postDelayed({ imm.showSoftInput(typer, 0) }, 120)
        } else {
            imm.hideSoftInputFromWindow(typer.windowToken, 0)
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

    private fun syncSystemBars(black: Boolean) {
        val bg = if (black) Color.BLACK else C.bg.toArgb()
        window.statusBarColor = bg
        window.navigationBarColor = bg
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        val flags = if (!black && !C.dark) mask else 0
        window.insetsController?.setSystemBarsAppearance(flags, mask)
    }

    private fun toggleOrientation() {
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
        wantKeyboard = intent.getBooleanExtra("keyboard", false)
        isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        applyKeepAwake()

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
            if (isLandscape) setPadding(dp(6), dp(6), dp(6), dp(6))
            else setPadding(dp(10), dp(8), dp(10), dp(10))
        }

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
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.background = activeBg
                        (v as TextView).setTextColor(C.onAccent.toArgb())
                        haptic(HapticKind.CLICK)
                        ShellClient.pointer(Pointer.BUTTON, btnCode, 1)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.background = idleBg
                        (v as TextView).setTextColor(C.text.toArgb())
                        ShellClient.pointer(Pointer.BUTTON, btnCode, 0)
                    }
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
            setOnClickListener { haptic(HapticKind.TICK); onClick() }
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
            addMouseChip("Left", 60, 44, BTN_LEFT)
            addMouseChip("Right", 60, 44, BTN_RIGHT)
            addMouseChip("Mid", 42, 44, BTN_MIDDLE)

            // Deck mode tabs (Pad | KB | Keys | Media | 123)
            val modesRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), 0, dp(4), 0)
            }
            hideOnBlackout += modesRow
            for (m in DeckMode.entries) {
                val tab = TextView(this).apply {
                    text = m.label
                    gravity = Gravity.CENTER
                    textSize = 11f
                    typeface = monoBold
                    setPadding(dp(7), dp(4), dp(7), dp(4))
                    setOnClickListener {
                        haptic(HapticKind.TICK)
                        switchDeck(m)
                    }
                }
                modeButtons[m] = tab
                modesRow.addView(tab, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)).apply {
                    leftMargin = dp(2)
                })
            }
            topBar.addView(modesRow)

            wsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            hideOnBlackout += wsRow
            topBar.addView(wsRow, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val rotateBtn = clickToolButton("↻", 13f) { toggleOrientation() }
            val gearBtn = clickToolButton("⚙", 12f) { tuningOverlay.toggle(); syncBackCallback() }
            hideOnBlackout += rotateBtn
            hideOnBlackout += gearBtn
            topBar.addView(rotateBtn, LinearLayout.LayoutParams(dp(34), dp(38)).apply { leftMargin = dp(3) })
            topBar.addView(gearBtn, LinearLayout.LayoutParams(dp(34), dp(38)).apply { leftMargin = dp(3) })

            dimBtn = clickToolButton("Dim", 11.5f) { setOledStage(if (oledStage == 0) 1 else 0) }.apply {
                setOnLongClickListener {
                    haptic(HapticKind.SNAP)
                    setOledStage(2)
                    true
                }
            }
            topBar.addView(dimBtn, LinearLayout.LayoutParams(dp(46), dp(38)).apply { leftMargin = dp(3) })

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
            // Portrait: Touch Bar -> Deck -> Bottom click bar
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
                addView(wsRow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            }
            topBar.addView(wsScroll, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val modesRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (m in DeckMode.entries.filter { it != DeckMode.KB }) {
                val tab = TextView(this).apply {
                    text = m.label
                    gravity = Gravity.CENTER
                    textSize = 11.5f
                    typeface = monoBold
                    setPadding(dp(7), dp(6), dp(7), dp(6))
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
            val rotateBtn = TextView(this).apply {
                text = "↻"
                gravity = Gravity.CENTER
                textSize = 14f
                typeface = monoRegular
                setTextColor(C.text.toArgb())
                background = pillBg(C.field.toArgb(), radiusDp = 0)
                setOnClickListener {
                    haptic(HapticKind.TICK)
                    toggleOrientation()
                }
            }
            modesRow.addView(rotateBtn, LinearLayout.LayoutParams(dp(34), dp(34)).apply { leftMargin = dp(3) })
            topBar.addView(modesRow)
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

            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            bottomBar = bar
            fun addBottom(v: View, weight: Float, hideInBlack: Boolean = true) {
                if (hideInBlack) hideOnBlackout += v
                bar.addView(v, LinearLayout.LayoutParams(0, dp(54), weight).apply { setMargins(dp(3), 0, dp(3), 0) })
            }
            addBottom(holdMouseButton("Left", BTN_LEFT), 1.8f)
            addBottom(holdMouseButton("Mid", BTN_MIDDLE), 0.9f)
            addBottom(holdMouseButton("Right", BTN_RIGHT), 1.5f)
            addBottom(clickToolButton("Kb", 13f, ::toggleKeyboard), 1.0f)
            addBottom(clickToolButton("⚙", 13f) { tuningOverlay.toggle(); syncBackCallback() }, 0.95f)
            dimBtn = clickToolButton("Dim", 13f) { setOledStage(if (oledStage == 0) 1 else 0) }.apply {
                setOnLongClickListener {
                    haptic(HapticKind.SNAP)
                    setOledStage(2)
                    true
                }
            }
            addBottom(dimBtn!!, 1.15f, hideInBlack = false)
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
            setOnEditorActionListener { _, _, _ -> desk()?.sendKey(KeyEvent.KEYCODE_ENTER); true }
        }
        outerFrame.addView(typer, FrameLayout.LayoutParams(1, 1))
        outerFrame.addView(rootLayout, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        gamepadView = GamepadView(
            ctx = this,
            hapticsEnabled = { Prefs.touchpadHaptics },
            onExit = ::exitGameMode,
            onAllowPlayer2 = {
                allowPlayer2 = true
                syncGamepadSession()
            },
        ).apply { visibility = View.GONE }
        outerFrame.addView(gamepadView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Live Tuning Overlay
        tuningOverlay = TouchpadTuningOverlay(
            ctx = this,
            oledStage = { oledStage },
            applyKeepAwake = ::applyKeepAwake,
            resetIdleTimer = ::resetIdleTimer,
            setOledStage = ::setOledStage,
            currentSystemLinearBrightness = ::currentSystemLinearBrightness,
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
        )
        tuningOverlay.view.visibility = View.GONE
        outerFrame.addView(tuningOverlay.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        setContentView(outerFrame)
        outerFrame.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            insetLeft = bars.left
            insetTop = bars.top
            insetRight = bars.right
            insetBottom = maxOf(bars.bottom, ime.bottom)
            applyRootPadding(oledStage == 2)
            tuningOverlay.view.setPadding(insetLeft, insetTop, insetRight, insetBottom)
            gamepadView.setSafeInsets(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        inputManager = getSystemService(InputManager::class.java)
        autoRotatedForGame = savedInstanceState?.getBoolean("autoRotatedForGame", false) ?: false
        allowPlayer2 = savedInstanceState?.getBoolean("allowPlayer2", false) ?: false
        val savedDeck = savedInstanceState?.getString("deckMode")?.let { runCatching { DeckMode.valueOf(it) }.getOrNull() }

        rebuildWorkspaces()
        switchDeck(savedDeck ?: if (isLandscape) DeckMode.KB else DeckMode.PAD)
        val initialOled = savedInstanceState?.getInt("oledStage") ?: Prefs.touchpadDefaultOled
        lastLitStage = savedInstanceState?.getInt("lastLitStage") ?: if (initialOled != 2) initialOled else 0
        setOledStage(initialOled)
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

    private fun findHardwareGamepadName(): String? {
        val im = inputManager ?: return null
        for (id in im.inputDeviceIds) {
            val dev = im.getInputDevice(id) ?: continue
            if (GamepadLayout.isHardwareGamepad(dev.isVirtual, dev.isExternal, dev.controllerNumber, dev.name, dev.sources)) {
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

    private fun syncGamepadSession() {
        val active = resumed && deckMode == DeckMode.GAME && isLandscape && oledStage != 2
        if (!active) {
            gamepadView.releaseAllInputs()
            gamepadView.setHardwareControllerBlocked(null)
            stopGamepadIfRunning()
            return
        }
        val hw = if (allowPlayer2) null else findHardwareGamepadName()
        if (hw != null) {
            gamepadView.setHardwareControllerBlocked(hw)
            stopGamepadIfRunning()
        } else {
            gamepadView.setHardwareControllerBlocked(null)
            if (!gamepadStarted && ShellClient.connected) {
                gamepadStarted = true
                ShellClient.startGamepad { r -> if (r == null) gamepadStarted = false }
            }
        }
    }

    private fun exitGameMode() {
        val wasAutoRotated = autoRotatedForGame
        autoRotatedForGame = false
        allowPlayer2 = false
        switchDeck(if (isLandscape && !wasAutoRotated) DeckMode.KB else DeckMode.PAD)
        if (wasAutoRotated) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun switchDeck(mode: DeckMode) {
        if (mode == DeckMode.GAME && !isLandscape) {
            deckMode = DeckMode.GAME
            autoRotatedForGame = true
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            return
        }
        deckMode = mode
        if (mode == DeckMode.GAME && oledStage == 2) {
            setOledStage(lastLitStage)
        }
        val gameFull = mode == DeckMode.GAME && isLandscape && oledStage != 2
        rootLayout.visibility = if (gameFull) View.GONE else View.VISIBLE
        gamepadView.visibility = if (gameFull) View.VISIBLE else View.GONE
        if (isLandscape) {
            leftDeck?.visibility = if (mode == DeckMode.PAD || mode == DeckMode.GAME) View.GONE else View.VISIBLE
            landscapeKeyboard?.visibility = if (mode == DeckMode.KB) View.VISIBLE else View.GONE
            (padContainer.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                val margin = if (mode == DeckMode.PAD) 0 else dp(8)
                if (lp.leftMargin != margin) {
                    lp.leftMargin = margin
                    padContainer.layoutParams = lp
                }
            }
        } else {
            padContainer.visibility = if (mode == DeckMode.PAD) View.VISIBLE else View.GONE
        }
        keysDeck?.visibility = if (mode == DeckMode.KEYS) View.VISIBLE else View.GONE
        mediaDeck?.visibility = if (mode == DeckMode.MEDIA) View.VISIBLE else View.GONE
        numpadDeck?.visibility = if (mode == DeckMode.NUMPAD) View.VISIBLE else View.GONE
        if (mode == DeckMode.MEDIA) decks.syncVolumeSlider()
        for ((m, tab) in modeButtons) {
            val on = m == mode
            tab.setTextColor(if (on) C.onAccent.toArgb() else C.text.toArgb())
            tab.background = pillBg(
                if (on) C.accent.toArgb() else C.field.toArgb(),
                radiusDp = 0,
                strokeColor = if (on) C.accent.toArgb() else C.stroke.toArgb(),
            )
        }
        syncGamepadSession()
        syncBackCallback()
    }

    private fun applyRootPadding(black: Boolean) {
        if (black) {
            rootLayout.setPadding(0, 0, 0, 0)
        } else {
            val h = dp(if (isLandscape) 6 else 10)
            val t = dp(if (isLandscape) 6 else 8)
            val b = dp(if (isLandscape) 6 else 10)
            rootLayout.setPadding(insetLeft + h, insetTop + t, insetRight + h, insetBottom + b)
        }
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
        oledStage = stage.coerceIn(0, 2)
        if (oledStage != 2) lastLitStage = oledStage
        if (oledStage == 2 && deckMode != DeckMode.PAD) {
            if (isLandscape) preBlackoutDeck = deckMode
            switchDeck(DeckMode.PAD)
        } else if (oledStage != 2 && isLandscape) {
            preBlackoutDeck?.let {
                preBlackoutDeck = null
                switchDeck(it)
            }
        }
        val lp = window.attributes
        lp.screenBrightness = when (oledStage) {
            0 -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            1 -> TouchpadMath.dimBrightness(Prefs.touchpadDimBrightness, currentSystemLinearBrightness())
            else -> 0.001f
        }
        window.attributes = lp
        val black = oledStage == 2
        outerFrame.setBackgroundColor(if (black) Color.BLACK else C.bg.toArgb())
        rootLayout.setBackgroundColor(if (black) Color.BLACK else C.bg.toArgb())
        if (black) {
            padView.clearDither()
            applyRootPadding(true)
            topBar.visibility = View.GONE
            bottomBar?.visibility = View.GONE
        } else {
            applyRootPadding(false)
            topBar.visibility = View.VISIBLE
            bottomBar?.visibility = View.VISIBLE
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
        syncSystemBars(black)
        padView.invalidate()
        resetIdleTimer()
        if (oledStage == 0) flashHud("Normal brightness")
        else if (oledStage == 1) flashHud("Dim (${Prefs.touchpadDimBrightness}%)")
    }

    override fun onResume() {
        super.onResume()
        C.apply(this)
        if (appliedTheme != null && appliedTheme != C.theme) {
            recreate()
            return
        }
        resumed = true
        try { inputManager?.registerInputDeviceListener(inputDeviceListener, ui) } catch (_: Exception) {}
        applyKeepAwake()
        rebuildWorkspaces()
        tuningOverlay.sync()
        decks.syncVolumeSlider()
        resetIdleTimer()
        if (wantKeyboard) {
            wantKeyboard = false
            setKeyboard(true)
        }
        val d = desk()
        when {
            d == null -> statusView?.text = "Connect a monitor to use the phone as a touchpad."
            !ShellClient.connected -> statusView?.text = "The window helper is not running. Start it in Omadesk settings."
            else -> {
                statusView?.text =
                    "Precision OLED Trackpad\n\nTap: click · Double-tap & drag (260ms re-catch)\n" +
                    "2 fingers: inertial scroll, tap right-click, pinch zoom\n" +
                    "3 fingers: workspaces / Overview / Apps (or drag)\n" +
                    "4 fingers: move window / Max / Full · Edge swipe: Back / Quick"
                ShellClient.request("pointer_start", d.id) { r ->
                    if (r == null) statusView?.text = "Could not create the virtual mouse."
                }
            }
        }
        syncGamepadSession()
        syncBackCallback()
    }
}
