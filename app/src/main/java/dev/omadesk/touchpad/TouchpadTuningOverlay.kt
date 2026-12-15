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
 * Inline live-tuning sheet for pointer sensitivity, scrolling, gestures, and OLED display options.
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
) {
    private val monoRegular = Typeface.MONOSPACE
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private var ptrSeek: SeekBar? = null
    private var ptrVal: TextView? = null
    private var scrSeek: SeekBar? = null
    private var scrVal: TextView? = null
    private var dimSeek: SeekBar? = null
    private var dimVal: TextView? = null
    private val tuningSyncs = ArrayList<() -> Unit>()

    val view: FrameLayout = build()
    val isVisible: Boolean get() = view.visibility == View.VISIBLE

    private fun build(): FrameLayout {
        val scrim = FrameLayout(ctx).apply {
            setBackgroundColor(Color.argb(180, 0, 0, 0))
            setOnClickListener { toggle(false) }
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
            get: () -> Int,
            set: (Int) -> Unit,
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
                text = "${get()}%"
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
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        val v = min + p
                        set(v)
                        valTv.text = "$v%"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) { haptic(HapticKind.TICK) }
                })
            }
            minus.setOnClickListener {
                val next = (get() - step).coerceIn(min, max)
                set(next)
                sb.progress = next - min
                valTv.text = "$next%"
                haptic(HapticKind.TICK)
            }
            plus.setOnClickListener {
                val next = (get() + step).coerceIn(min, max)
                set(next)
                sb.progress = next - min
                valTv.text = "$next%"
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
        ) { s, t -> ptrSeek = s; ptrVal = t }

        addLiveSlider(
            "Scroll speed",
            TouchpadMath.MIN_SCROLL_SPEED,
            TouchpadMath.MAX_SCROLL_SPEED,
            step = 5,
            get = { Prefs.touchpadScrollSpeed },
            set = { Prefs.touchpadScrollSpeed = it },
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
            Triple("Haptics", { Prefs.touchpadHaptics }, { v: Boolean -> Prefs.touchpadHaptics = v }),
        ))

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
            setOnClickListener { toggle(false) }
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
        tuningSyncs.forEach { it() }
    }

    fun toggle(force: Boolean? = null) {
        val show = force ?: (view.visibility != View.VISIBLE)
        if (show) {
            sync()
            view.visibility = View.VISIBLE
        } else {
            view.visibility = View.GONE
            resetIdleTimer()
        }
    }
}
