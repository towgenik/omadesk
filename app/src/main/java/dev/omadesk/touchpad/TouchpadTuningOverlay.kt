package dev.omadesk.touchpad

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import dev.omadesk.config.Prefs
import dev.omadesk.ui.C

/**
 * Inline live-tuning sheet for pointer sensitivity, scrolling, gestures, gamepad, and OLED options.
 */
internal class TouchpadTuningOverlay(
    private val ctx: Context,
    private val oledStage: () -> Int,
    private val applyKeepAwake: () -> Unit,
    private val resetIdleTimer: () -> Unit,
    private val setOledStage: (Int) -> Unit,
    private val currentSystemLinearBrightness: () -> Float?,
    private val applyDimBrightness: (Float) -> Unit,
    private val onPixelDitherChanged: (Boolean) -> Unit,
    private val haptic: (HapticKind) -> Unit,
    private val refreshGamepadConfig: () -> Unit = {},
    private val ensureHelperBindings: () -> Unit = {},
    private val recenterMotion: () -> Unit = {},
) {
    private val monoRegular = Typeface.MONOSPACE
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private var ptrSeek: SeekBar? = null
    private var ptrVal: TextView? = null
    private var scrSeek: SeekBar? = null
    private var scrVal: TextView? = null
    private var dimSeek: SeekBar? = null
    private var dimVal: TextView? = null
    private var dzSeek: SeekBar? = null
    private var dzVal: TextView? = null
    private var gyroSeek: SeekBar? = null
    private var gyroVal: TextView? = null
    private var tiltSeek: SeekBar? = null
    private var tiltVal: TextView? = null
    private var tiltDzSeek: SeekBar? = null
    private var tiltDzVal: TextView? = null
    private val tuningSyncs = ArrayList<() -> Unit>()

    val view: FrameLayout = build()
    val isVisible: Boolean get() = view.visibility == View.VISIBLE

    /** Set by the Activity so scrim/Done clicks run through its wake/cancel/reset wrapper. */
    var onCloseRequest: (() -> Unit)? = null

    private fun closeRequested() {
        val cb = onCloseRequest
        if (cb != null) cb() else hide()
    }

    private fun build(): FrameLayout {
        val scrim = FrameLayout(ctx).apply {
            setBackgroundColor(Color.argb(180, 0, 0, 0))
            setOnClickListener { closeRequested() }
        }
        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(18), ctx.dp(16), ctx.dp(18), ctx.dp(16))
            background = ctx.pillBg(C.bg.toArgb(), radiusDp = 0, strokeColor = C.accent.toArgb(), strokeDp = 2)
            isClickable = true
        }
        card.addView(TextView(ctx).apply {
            text = "Touchpad Settings"
            setTextColor(C.text.toArgb())
            textSize = 17f
            typeface = monoBold
        })

        fun addSection(title: String) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = ctx.dp(14)
                }
            }
            val lbl = TextView(ctx).apply {
                text = title.uppercase()
                setTextColor(C.accent.toArgb())
                textSize = 11f
                typeface = monoBold
            }
            val sep = View(ctx).apply {
                setBackgroundColor(C.stroke.toArgb())
                layoutParams = LinearLayout.LayoutParams(0, ctx.dp(1), 1f).apply {
                    leftMargin = ctx.dp(10)
                }
            }
            row.addView(lbl)
            row.addView(sep)
            card.addView(row)
        }

        fun addLiveSlider(
            label: String,
            min: Int,
            max: Int,
            step: Int = 5,
            unit: String = "%",
            get: () -> Int,
            set: (Int) -> Unit,
            preview: ((Int) -> Unit)? = null,
            onRefs: (SeekBar, TextView) -> Unit,
        ) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, ctx.dp(10), 0, ctx.dp(4))
            }
            val titleTv = TextView(ctx).apply {
                text = label
                setTextColor(C.text.toArgb())
                textSize = 14f
                typeface = monoRegular
            }
            val valTv = TextView(ctx).apply {
                text = "${get()}$unit"
                setTextColor(C.accent.toArgb())
                textSize = 14f
                typeface = monoBold
                gravity = Gravity.END
            }
            val minus = TextView(ctx).apply {
                text = "−"
                gravity = Gravity.CENTER
                typeface = monoRegular
                setTextColor(C.text.toArgb())
                setPadding(ctx.dp(10), ctx.dp(4), ctx.dp(10), ctx.dp(4))
                background = ctx.pillBg(C.field.toArgb(), radiusDp = 0)
            }
            val plus = TextView(ctx).apply {
                text = "+"
                gravity = Gravity.CENTER
                typeface = monoRegular
                setTextColor(C.text.toArgb())
                setPadding(ctx.dp(10), ctx.dp(4), ctx.dp(10), ctx.dp(4))
                background = ctx.pillBg(C.field.toArgb(), radiusDp = 0)
            }
            row.addView(titleTv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(valTv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = ctx.dp(8) })
            row.addView(minus, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = ctx.dp(4) })
            row.addView(plus)
            card.addView(row)

            val sb = SeekBar(ctx).apply {
                val tint = ColorStateList.valueOf(C.accent.toArgb())
                progressTintList = tint
                thumbTintList = tint
                this.max = max - min
                progress = (get() - min).coerceIn(0, this.max)
                var tracking = false
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        val v = min + p
                        if (fromUser) {
                            if (tracking && preview != null) preview(v) else set(v)
                        }
                        valTv.text = "$v$unit"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) { tracking = true }
                    override fun onStopTrackingTouch(s: SeekBar?) {
                        tracking = false
                        set(min + (s?.progress ?: 0))
                        haptic(HapticKind.TICK)
                    }
                })
            }
            minus.setOnClickListener {
                val next = (get() - step).coerceIn(min, max)
                set(next)
                sb.progress = next - min
                valTv.text = "$next$unit"
                haptic(HapticKind.TICK)
            }
            plus.setOnClickListener {
                val next = (get() + step).coerceIn(min, max)
                set(next)
                sb.progress = next - min
                valTv.text = "$next$unit"
                haptic(HapticKind.TICK)
            }
            onRefs(sb, valTv)
            card.addView(sb, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        fun addChipGrid(items: List<Triple<String, () -> Boolean, (Boolean) -> Unit>>) {
            for (pair in items.chunked(2)) {
                val r = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, ctx.dp(8), 0, 0)
                }
                for ((idx, item) in pair.withIndex()) {
                    val (name, get, set) = item
                    val chip = TextView(ctx).apply {
                        gravity = Gravity.CENTER
                        textSize = 13f
                        typeface = monoBold
                        setPadding(ctx.dp(8), ctx.dp(10), ctx.dp(8), ctx.dp(10))
                    }
                    fun syncChip() {
                        val on = get()
                        chip.text = if (on) "$name ✓" else name
                        chip.setTextColor(if (on) C.onAccent.toArgb() else C.text.toArgb())
                        chip.background = ctx.pillBg(
                            if (on) C.accent.toArgb() else C.field.toArgb(),
                            radiusDp = 0,
                            strokeColor = if (on) C.accent.toArgb() else C.stroke.toArgb(),
                        )
                    }
                    syncChip()
                    tuningSyncs.add(::syncChip)
                    chip.setOnClickListener {
                        set(!get())
                        syncChip()
                        haptic(HapticKind.CLICK)
                    }
                    r.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx == 0 && pair.size > 1) rightMargin = ctx.dp(6)
                    })
                }
                card.addView(r)
            }
        }

        fun addChoiceRow(title: String, choices: List<Pair<Int, String>>, get: () -> Int, set: (Int) -> Unit) {
            card.addView(TextView(ctx).apply {
                text = title
                setTextColor(C.text.toArgb())
                textSize = 13f
                typeface = monoRegular
                setPadding(0, ctx.dp(10), 0, ctx.dp(6))
            })
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val pills = ArrayList<Pair<Int, TextView>>()
            fun syncChoice() {
                val cur = get()
                for ((v, tv) in pills) {
                    val on = v == cur
                    tv.setTextColor(if (on) C.onAccent.toArgb() else C.text.toArgb())
                    tv.background = ctx.pillBg(
                        if (on) C.accent.toArgb() else C.field.toArgb(),
                        radiusDp = 0,
                        strokeColor = if (on) C.accent.toArgb() else C.stroke.toArgb(),
                    )
                }
            }
            for ((idx, pair) in choices.withIndex()) {
                val (v, label) = pair
                val tv = TextView(ctx).apply {
                    text = label
                    gravity = Gravity.CENTER
                    textSize = 12f
                    typeface = monoBold
                    setPadding(ctx.dp(6), ctx.dp(8), ctx.dp(6), ctx.dp(8))
                    setOnClickListener {
                        set(v)
                        syncChoice()
                        haptic(HapticKind.TICK)
                    }
                }
                pills.add(v to tv)
                row.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < choices.lastIndex) rightMargin = ctx.dp(6)
                })
            }
            syncChoice()
            tuningSyncs.add(::syncChoice)
            card.addView(row)
        }

        addSection("Pointer & scrolling")
        addLiveSlider(
            "Pointer sensitivity",
            TouchpadMath.MIN_SENSITIVITY,
            TouchpadMath.MAX_SENSITIVITY,
            step = 5,
            get = { Prefs.touchpadSensitivity },
            set = { Prefs.touchpadSensitivity = it },
            preview = { Prefs.previewTouchpadSensitivity(it) },
        ) { s, t -> ptrSeek = s; ptrVal = t }

        addLiveSlider(
            "Scroll speed",
            TouchpadMath.MIN_SCROLL_SPEED,
            TouchpadMath.MAX_SCROLL_SPEED,
            step = 5,
            get = { Prefs.touchpadScrollSpeed },
            set = { Prefs.touchpadScrollSpeed = it },
            preview = { Prefs.previewTouchpadScrollSpeed(it) },
        ) { s, t -> scrSeek = s; scrVal = t }

        addChipGrid(listOf(
            Triple("Accel", { Prefs.touchpadAccel }, { v: Boolean -> Prefs.touchpadAccel = v }),
            Triple("Natural", { Prefs.touchpadNaturalScroll }, { v: Boolean -> Prefs.touchpadNaturalScroll = v }),
            Triple("Inertia", { Prefs.touchpadInertia }, { v: Boolean -> Prefs.touchpadInertia = v }),
        ))

        addSection("Gestures & feedback")
        addChipGrid(listOf(
            Triple("Tap Click", { Prefs.touchpadTapClick }, { v: Boolean -> Prefs.touchpadTapClick = v }),
            Triple("3-Finger Drag", { Prefs.touchpadThreeFingerDrag }, { v: Boolean -> Prefs.touchpadThreeFingerDrag = v }),
            Triple("Pinch Zoom", { Prefs.touchpadPinchZoom }, { v: Boolean -> Prefs.touchpadPinchZoom = v }),
            Triple("Edge Swipes", { Prefs.touchpadEdgeSwipes }, { v: Boolean -> Prefs.touchpadEdgeSwipes = v }),
            Triple("Button Haptics", { Prefs.touchpadHaptics }, { v: Boolean -> Prefs.touchpadHaptics = v }),
        ))

        addSection("Launch & orientation")
        addChoiceRow("Open in orientation", listOf(0 to "Auto", 1 to "Landscape", 2 to "Portrait"), { Prefs.touchpadStartOrientation }) {
            Prefs.touchpadStartOrientation = it
        }
        addChoiceRow(
            "Landscape default",
            DeckMode.entries.map { it.ordinal to it.label },
            { Prefs.touchpadLandscapeDeck },
        ) { Prefs.touchpadLandscapeDeck = it }
        addChoiceRow(
            "Portrait default",
            listOf(DeckMode.PAD, DeckMode.KEYS, DeckMode.MEDIA, DeckMode.NUMPAD).map { it.ordinal to it.label },
            { Prefs.touchpadPortraitDeck },
        ) { Prefs.touchpadPortraitDeck = it }
        addSection("Gamepad")
        addChoiceRow(
            "Layout preset",
            listOf(0 to "Modern (Xbox)", 1 to "Retro", 2 to "Dual-Stick"),
            { Prefs.gamepadPreset },
        ) {
            Prefs.gamepadPreset = it
            refreshGamepadConfig()
        }
        addChoiceRow("Trackpad mode", listOf(0 to "Mouse", 1 to "Right stick"), { Prefs.gamepadMiniPadMode }) {
            Prefs.gamepadMiniPadMode = it
            refreshGamepadConfig()
        }
        addChoiceRow("Analog as trackpad", listOf(0 to "Off", 1 to "Left", 2 to "Right", 3 to "Both"), { Prefs.gamepadAnalogTrackpad }) {
            Prefs.gamepadAnalogTrackpad = it
            refreshGamepadConfig()
            if (it != 0) ensureHelperBindings()
        }
        addLiveSlider(
            "Stick deadzone",
            GamepadMath.MIN_DEADZONE_PCT,
            GamepadMath.MAX_DEADZONE_PCT,
            step = 2,
            get = { Prefs.gamepadDeadzone },
            set = {
                Prefs.gamepadDeadzone = it
                refreshGamepadConfig()
            },
            preview = {
                Prefs.previewGamepadDeadzone(it)
                refreshGamepadConfig()
            },
        ) { s, t -> dzSeek = s; dzVal = t }
        addChoiceRow("Stick curve", listOf(0 to "Linear", 1 to "Balanced", 2 to "Fine Aim"), { Prefs.gamepadCurve }) {
            Prefs.gamepadCurve = it
            refreshGamepadConfig()
        }
        addChoiceRow("Trigger mode", listOf(0 to "Quick Full", 1 to "Slide Analog"), { Prefs.gamepadTriggerMode }) {
            Prefs.gamepadTriggerMode = it
            refreshGamepadConfig()
        }
        addChoiceRow("D-pad bias", listOf(0 to "8-Way", 1 to "4-Bias"), { Prefs.gamepadDpadBias }) {
            Prefs.gamepadDpadBias = it
            refreshGamepadConfig()
        }
        addChipGrid(listOf(
            Triple("Floating Stick", { Prefs.gamepadFloatingStick }, { v: Boolean ->
                Prefs.gamepadFloatingStick = v
                refreshGamepadConfig()
            }),
            Triple("Swap L1/L2", { Prefs.gamepadSwapShoulders }, { v: Boolean ->
                Prefs.gamepadSwapShoulders = v
                refreshGamepadConfig()
            }),
            Triple("L3 Sprint Latch", { Prefs.gamepadL3Latch }, { v: Boolean ->
                Prefs.gamepadL3Latch = v
                refreshGamepadConfig()
            }),
            Triple("Center Trackpad", { Prefs.gamepadMiniPad }, { v: Boolean ->
                Prefs.gamepadMiniPad = v
                refreshGamepadConfig()
                if (v) ensureHelperBindings()
            }),
            Triple("Game Rumble", { Prefs.gamepadRumble }, { v: Boolean ->
                Prefs.gamepadRumble = v
                refreshGamepadConfig()
            }),
        ))

        addSection("Motion controls")
        addChipGrid(listOf(
            Triple("Gyro Aim", { Prefs.gamepadGyroAim }, { v: Boolean ->
                Prefs.gamepadGyroAim = v
                refreshGamepadConfig()
            }),
            Triple("Invert Gyro Y", { Prefs.gamepadGyroInvertY }, { v: Boolean ->
                Prefs.gamepadGyroInvertY = v
                refreshGamepadConfig()
            }),
            Triple("Tilt Steer", { Prefs.gamepadTiltSteer }, { v: Boolean ->
                Prefs.gamepadTiltSteer = v
                refreshGamepadConfig()
            }),
            Triple("Recenter Tilt", { false }, { v: Boolean ->
                if (v) recenterMotion()
            }),
        ))
        addLiveSlider(
            "Gyro Sensitivity",
            MotionControls.MIN_SENSITIVITY_PCT,
            MotionControls.MAX_SENSITIVITY_PCT,
            step = 5,
            get = { Prefs.gamepadGyroSensitivity },
            set = {
                Prefs.gamepadGyroSensitivity = it
                refreshGamepadConfig()
            },
        ) { s, t -> gyroSeek = s; gyroVal = t }
        addLiveSlider(
            "Tilt Sensitivity",
            MotionControls.MIN_SENSITIVITY_PCT,
            MotionControls.MAX_SENSITIVITY_PCT,
            step = 5,
            get = { Prefs.gamepadTiltSensitivity },
            set = {
                Prefs.gamepadTiltSensitivity = it
                refreshGamepadConfig()
            },
        ) { s, t -> tiltSeek = s; tiltVal = t }
        addLiveSlider(
            "Tilt Deadzone",
            MotionControls.MIN_TILT_DEADZONE_DEG,
            MotionControls.MAX_TILT_DEADZONE_DEG,
            step = 1,
            unit = "°",
            get = { Prefs.gamepadTiltDeadzone },
            set = {
                Prefs.gamepadTiltDeadzone = it
                refreshGamepadConfig()
            },
        ) { s, t -> tiltDzSeek = s; tiltDzVal = t }

        addSection("OLED display & battery")
        addChoiceRow("Default mode on open", listOf(0 to "Normal", 1 to "Dim", 2 to "Blackout"), { Prefs.touchpadDefaultOled }) {
            Prefs.touchpadDefaultOled = it
        }
        addLiveSlider(
            "Dim brightness",
            1,
            50,
            step = 1,
            get = { Prefs.touchpadDimBrightness },
            set = { v ->
                Prefs.touchpadDimBrightness = v
                if (oledStage() == 1) {
                    applyDimBrightness(TouchpadMath.dimBrightness(v, currentSystemLinearBrightness()))
                }
            },
            preview = { v ->
                Prefs.previewTouchpadDimBrightness(v)
            },
        ) { s, t -> dimSeek = s; dimVal = t }
        addChoiceRow("Idle OLED blackout", listOf(0 to "Off", 15 to "15s", 30 to "30s", 60 to "60s"), { Prefs.touchpadIdleBlackout }) {
            Prefs.touchpadIdleBlackout = it
            resetIdleTimer()
        }
        addChipGrid(listOf(
            Triple("Pixel Dither", { Prefs.touchpadTouchGlow }, { v: Boolean ->
                Prefs.touchpadTouchGlow = v
                onPixelDitherChanged(v)
            }),
            Triple("Keep Awake", { Prefs.touchpadKeepAwake }, { v: Boolean ->
                Prefs.touchpadKeepAwake = v
                applyKeepAwake()
            }),
        ))

        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ctx.dp(16), 0, 0)
        }
        val resetBtn = TextView(ctx).apply {
            text = "Reset defaults"
            gravity = Gravity.CENTER
            setTextColor(C.text.toArgb())
            textSize = 13f
            typeface = monoRegular
            setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(10))
            background = ctx.pillBg(C.field.toArgb(), radiusDp = 0)
            setOnClickListener {
                Prefs.touchpadSensitivity = 100
                Prefs.touchpadScrollSpeed = 100
                Prefs.touchpadAccel = true
                Prefs.touchpadNaturalScroll = true
                Prefs.touchpadInertia = true
                Prefs.touchpadTapClick = true
                Prefs.touchpadThreeFingerDrag = false
                Prefs.touchpadPinchZoom = true
                Prefs.touchpadEdgeSwipes = true
                Prefs.touchpadHaptics = true
                Prefs.touchpadDefaultOled = 0
                Prefs.touchpadDimBrightness = 3
                Prefs.touchpadIdleBlackout = 0
                Prefs.touchpadTouchGlow = true
                Prefs.touchpadKeepAwake = true
                Prefs.gamepadPreset = 0
                Prefs.gamepadDeadzone = 14
                Prefs.gamepadCurve = 1
                Prefs.gamepadFloatingStick = true
                Prefs.gamepadTriggerMode = 0
                Prefs.gamepadSwapShoulders = false
                Prefs.gamepadDpadBias = 0
                Prefs.gamepadL3Latch = false
                Prefs.gamepadMiniPad = true
                Prefs.gamepadMiniPadMode = 0
                Prefs.gamepadAnalogTrackpad = 0
                Prefs.gamepadRumble = true
                Prefs.gamepadGyroAim = false
                Prefs.gamepadGyroSensitivity = 100
                Prefs.gamepadGyroInvertY = false
                Prefs.gamepadTiltSteer = false
                Prefs.gamepadTiltSensitivity = 100
                Prefs.gamepadTiltDeadzone = 5
                Prefs.touchpadStartOrientation = Prefs.ORIENT_AUTO
                Prefs.touchpadLandscapeDeck = DeckMode.KB.ordinal
                Prefs.touchpadPortraitDeck = DeckMode.PAD.ordinal
                refreshGamepadConfig()
                ensureHelperBindings()
                applyKeepAwake()
                resetIdleTimer()
                if (oledStage() == 1) setOledStage(1)
                sync()
                haptic(HapticKind.SNAP)
            }
        }
        val doneBtn = TextView(ctx).apply {
            text = "Done"
            gravity = Gravity.CENTER
            setTextColor(C.onAccent.toArgb())
            textSize = 13f
            typeface = monoBold
            setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(10))
            background = ctx.pillBg(C.accent.toArgb(), radiusDp = 0, strokeColor = C.accent.toArgb())
            setOnClickListener { closeRequested() }
        }
        actions.addView(resetBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = ctx.dp(8) })
        actions.addView(doneBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(actions)

        scroll.addView(card, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        scrim.addView(
            scroll,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
                leftMargin = ctx.dp(18)
                rightMargin = ctx.dp(18)
                topMargin = ctx.dp(24)
                bottomMargin = ctx.dp(24)
            },
        )
        return scrim
    }

    fun sync() {
        ptrSeek?.progress = (Prefs.touchpadSensitivity - TouchpadMath.MIN_SENSITIVITY).coerceAtLeast(0)
        ptrVal?.text = "${Prefs.touchpadSensitivity}%"
        scrSeek?.progress = (Prefs.touchpadScrollSpeed - TouchpadMath.MIN_SCROLL_SPEED).coerceAtLeast(0)
        scrVal?.text = "${Prefs.touchpadScrollSpeed}%"
        dimSeek?.progress = (Prefs.touchpadDimBrightness - 1).coerceAtLeast(0)
        dimVal?.text = "${Prefs.touchpadDimBrightness}%"
        dzSeek?.progress = (Prefs.gamepadDeadzone - GamepadMath.MIN_DEADZONE_PCT).coerceAtLeast(0)
        dzVal?.text = "${Prefs.gamepadDeadzone}%"
        gyroSeek?.progress = (Prefs.gamepadGyroSensitivity - MotionControls.MIN_SENSITIVITY_PCT).coerceAtLeast(0)
        gyroVal?.text = "${Prefs.gamepadGyroSensitivity}%"
        tiltSeek?.progress = (Prefs.gamepadTiltSensitivity - MotionControls.MIN_SENSITIVITY_PCT).coerceAtLeast(0)
        tiltVal?.text = "${Prefs.gamepadTiltSensitivity}%"
        tiltDzSeek?.progress = (Prefs.gamepadTiltDeadzone - MotionControls.MIN_TILT_DEADZONE_DEG).coerceAtLeast(0)
        tiltDzVal?.text = "${Prefs.gamepadTiltDeadzone}°"
        tuningSyncs.forEach { it() }
    }

    fun show() {
        sync()
        view.visibility = View.VISIBLE
    }

    fun hide() {
        view.visibility = View.GONE
        resetIdleTimer()
    }

    fun toggle(force: Boolean? = null) {
        val show = force ?: !isVisible
        if (show) show() else hide()
    }
}
