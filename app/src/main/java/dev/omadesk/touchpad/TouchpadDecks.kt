package dev.omadesk.touchpad

import dev.omadesk.wm.*

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.media.AudioManager
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import dev.omadesk.DeskService
import dev.omadesk.ui.C
import dev.omadesk.wm.Desk

internal const val BTN_LEFT = 272
internal const val BTN_RIGHT = 273
internal const val BTN_MIDDLE = 274

internal enum class DeckMode(val label: String) {
    PAD("Pad"),
    KB("KB"),
    KEYS("Keys"),
    MEDIA("Media"),
    NUMPAD("123"),
    GAME("Game"),
}

enum class HapticKind { CLICK, TICK, SNAP }

internal fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

internal fun Context.pillBg(
    color: Int,
    radiusDp: Int = 0,
    strokeColor: Int? = C.stroke.toArgb(),
    strokeDp: Int = 1,
): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radiusDp).toFloat()
    if (strokeColor != null && strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
}

/**
 * Builders and state controllers for the Touchpad's secondary decks (Keys, Media, and Numpad).
 */
internal class TouchpadDecks(
    private val ctx: Context,
    private val isLandscape: Boolean,
    private val desk: () -> Desk?,
    private val haptic: (HapticKind) -> Unit,
) {
    private val monoRegular = Typeface.MONOSPACE
    private val monoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val modifierChips = HashMap<Int, TextView>()
    private var activeModifiers = 0
    private var volumeSeek: SeekBar? = null
    private var volumeLabel: TextView? = null
    private val repeatStops = ArrayList<() -> Unit>()

    /** Stop any held repeatable key from injecting after pause/deck/modal changes. */
    fun cancelRepeats() {
        for (stop in repeatStops.toList()) stop()
    }

    /** Drop latched deck modifiers so switching decks/pausing never leaks Ctrl/Alt/Shift into the next key. */
    fun resetModifiers() {
        if (activeModifiers == 0) return
        activeModifiers = 0
        refreshModifierChips()
    }

    private fun TextView.applyKeyStyle(accent: Boolean, modStyle: Boolean) {
        val idleBg = when {
            accent -> C.accent.toArgb()
            modStyle -> C.code.toArgb()
            else -> C.surface.toArgb()
        }
        val idleStroke = if (accent) C.accent.toArgb() else C.stroke.toArgb()
        val idleText = if (accent) C.onAccent.toArgb() else C.text.toArgb()
        val pressedBg = if (accent) C.surface.toArgb() else C.accent.toArgb()
        val pressedStroke = C.accent.toArgb()
        val pressedStrokeDp = if (accent) 2 else 1
        val pressedText = if (accent) C.accent.toArgb() else C.onAccent.toArgb()

        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), ctx.pillBg(pressedBg, radiusDp = 0, strokeColor = pressedStroke, strokeDp = pressedStrokeDp))
            addState(intArrayOf(), ctx.pillBg(idleBg, radiusDp = 0, strokeColor = idleStroke, strokeDp = 1))
        }
        setTextColor(
            ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf()),
                intArrayOf(pressedText, idleText),
            ),
        )
    }

    fun makeActionKey(
        label: String,
        weight: Float = 1f,
        accent: Boolean = false,
        modStyle: Boolean = false,
        repeatable: Boolean = false,
        onClick: () -> Unit,
    ): TextView = TextView(ctx).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = if (isLandscape) 12f else 13f
        typeface = monoBold
        applyKeyStyle(accent = accent, modStyle = modStyle)
        if (repeatable) {
            var repeating = false
            var repeatTask: Runnable? = null
            val stop: () -> Unit = {
                repeating = false
                isPressed = false
                repeatTask?.let { removeCallbacks(it) }
                Unit
            }
            val task = object : Runnable {
                override fun run() {
                    if (!repeating || !isAttachedToWindow) return
                    haptic(HapticKind.TICK)
                    onClick()
                    postDelayed(this, 60L)
                }
            }
            repeatTask = task
            repeatStops.add(stop)
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        haptic(HapticKind.CLICK)
                        onClick()
                        repeating = true
                        removeCallbacks(task)
                        postDelayed(task, 380L)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stop()
                }
                true
            }
        } else {
            setOnClickListener {
                haptic(HapticKind.CLICK)
                onClick()
            }
        }
        val m = ctx.dp(if (isLandscape) 2 else 3)
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply {
            setMargins(m, m, m, m)
        }
    }

    fun makeRow(vararg views: View, rowWeight: Float = 1f): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            for (v in views) addView(v)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, rowWeight)
        }

    fun sendShortcutKey(code: Int, fixedMeta: Int = 0) {
        val d = desk() ?: return
        val meta = fixedMeta or activeModifiers
        d.dispatchVirtualKey(code, meta)
        if (activeModifiers != 0) {
            activeModifiers = 0
            refreshModifierChips()
        }
    }

    fun refreshModifierChips() {
        for ((bit, v) in modifierChips) {
            val on = (activeModifiers and bit) != 0
            v.applyKeyStyle(accent = on, modStyle = !on)
        }
    }

    fun buildKeysDeck(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, ctx.dp(2), 0, ctx.dp(2))

        val mods = listOf(
            KeyEvent.META_CTRL_ON to "Ctrl",
            KeyEvent.META_ALT_ON to "Alt",
            KeyEvent.META_META_ON to "Super",
            KeyEvent.META_SHIFT_ON to "Shift",
        )
        val modRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.9f)
        }
        for ((bit, name) in mods) {
            val chip = makeActionKey(name, modStyle = true) {
                activeModifiers = activeModifiers xor bit
                refreshModifierChips()
            }
            modifierChips[bit] = chip
            modRow.addView(chip)
        }
        addView(modRow)

        addView(makeRow(
            makeActionKey("Undo") { sendShortcutKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON) },
            makeActionKey("Redo") { sendShortcutKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON) },
            makeActionKey("Cut") { sendShortcutKey(KeyEvent.KEYCODE_X, KeyEvent.META_CTRL_ON) },
            makeActionKey("Copy") { sendShortcutKey(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON) },
            makeActionKey("Paste") { sendShortcutKey(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON) },
            makeActionKey("All") { sendShortcutKey(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON) },
        ))

        addView(makeRow(
            makeActionKey("Esc", modStyle = true) { sendShortcutKey(KeyEvent.KEYCODE_ESCAPE) },
            makeActionKey("Tab", modStyle = true) { sendShortcutKey(KeyEvent.KEYCODE_TAB) },
            makeActionKey("Alt+Tab", weight = 1.25f, modStyle = true) {
                resetModifiers()
                desk()?.switchNextAutoCommit(false)
            },
            makeActionKey("⌫", modStyle = true, repeatable = true) { sendShortcutKey(KeyEvent.KEYCODE_DEL) },
            makeActionKey("Del", modStyle = true, repeatable = true) { sendShortcutKey(KeyEvent.KEYCODE_FORWARD_DEL) },
            makeActionKey("⏎", weight = 1.2f, accent = true) { sendShortcutKey(KeyEvent.KEYCODE_ENTER) },
        ))

        addView(makeRow(
            makeActionKey("Menu") { desk()?.toggleMenu() },
            makeActionKey("Apps") { desk()?.toggleApps() },
            makeActionKey("Overvw") { desk()?.toggleOverview() },
            makeActionKey("Quake") { desk()?.toggleQuake() },
            makeActionKey("Float") { desk()?.toggleFloating() },
            makeActionKey("Full") { desk()?.focusedTask()?.let { desk()?.toggleFullscreen(it) } },
            makeActionKey("Close", modStyle = true) { desk()?.focusedTask()?.let { desk()?.close(it) } },
        ))

        // True 2-row Inverted-T thumb navigation cluster at the bottom
        addView(makeRow(
            makeActionKey("Home", modStyle = true) { sendShortcutKey(KeyEvent.KEYCODE_MOVE_HOME) },
            makeActionKey("PgUp", modStyle = true, repeatable = true) { sendShortcutKey(KeyEvent.KEYCODE_PAGE_UP) },
            makeActionKey("↑", weight = 1.2f, modStyle = true, repeatable = true) { sendShortcutKey(KeyEvent.KEYCODE_DPAD_UP) },
            makeActionKey("PgDn", modStyle = true, repeatable = true) { sendShortcutKey(KeyEvent.KEYCODE_PAGE_DOWN) },
            makeActionKey("End", modStyle = true) { sendShortcutKey(KeyEvent.KEYCODE_MOVE_END) },
        ))

        addView(makeRow(
            makeActionKey("Back", modStyle = true) { sendShortcutKey(KeyEvent.KEYCODE_BACK) },
            makeActionKey("←", weight = 1.2f, modStyle = true, repeatable = true) { sendShortcutKey(KeyEvent.KEYCODE_DPAD_LEFT) },
            makeActionKey("↓", weight = 1.2f, modStyle = true, repeatable = true) { sendShortcutKey(KeyEvent.KEYCODE_DPAD_DOWN) },
            makeActionKey("→", weight = 1.2f, modStyle = true, repeatable = true) { sendShortcutKey(KeyEvent.KEYCODE_DPAD_RIGHT) },
            makeActionKey("Space") { sendShortcutKey(KeyEvent.KEYCODE_SPACE) },
        ))
    }

    fun dispatchMediaKey(code: Int) {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    fun syncVolumeSlider() {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        volumeSeek?.max = max
        volumeSeek?.progress = cur
        volumeLabel?.text = "Volume ${((cur * 100f) / max).toInt()}%"
    }

    fun buildMediaDeck(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(2), ctx.dp(4), ctx.dp(2), ctx.dp(4))

        addView(makeRow(
            makeActionKey("Night Light") { desk()?.toggleNightLight() },
            makeActionKey("Screenshot") { desk()?.screenshot() },
            makeActionKey("Region Shot") { desk()?.regionScreenshot() },
        ))

        addView(makeRow(
            makeActionKey("Record") { desk()?.toggleRecording() },
            makeActionKey("Quick Panel") { desk()?.toggleQuick() },
            makeActionKey("Lock Screen", modStyle = true) {
                DeskService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            },
        ))

        val volBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(12), ctx.dp(8))
            background = ctx.pillBg(C.code.toArgb(), radiusDp = 0)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.0f).apply {
                setMargins(ctx.dp(3), ctx.dp(4), ctx.dp(3), ctx.dp(4))
            }
        }
        val volTop = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val lbl = TextView(context).apply {
            setTextColor(C.text.toArgb())
            textSize = 13f
            typeface = monoBold
        }
        volumeLabel = lbl
        volTop.addView(lbl, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val muteBtn = TextView(context).apply {
            text = "Mute"
            textSize = 12f
            typeface = monoRegular
            setPadding(ctx.dp(10), ctx.dp(4), ctx.dp(10), ctx.dp(4))
            applyKeyStyle(accent = false, modStyle = false)
            setOnClickListener {
                haptic(HapticKind.CLICK)
                ctx.getSystemService(AudioManager::class.java)?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0)
                syncVolumeSlider()
            }
        }
        volTop.addView(muteBtn)
        volBox.addView(volTop)

        val sb = SeekBar(context).apply {
            val tint = ColorStateList.valueOf(C.accent.toArgb())
            progressTintList = tint
            thumbTintList = tint
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val am = ctx.getSystemService(AudioManager::class.java) ?: return
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0)
                    val m = this@apply.max.coerceAtLeast(1)
                    lbl.text = "Volume ${((p * 100f) / m).toInt()}%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { haptic(HapticKind.TICK) }
            })
        }
        volumeSeek = sb
        volBox.addView(sb, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = ctx.dp(4)
        })
        addView(volBox)
        syncVolumeSlider()

        // Tall thumb-zone transport controls at the bottom
        addView(makeRow(
            makeActionKey("Prev", weight = 1f) { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS) },
            makeActionKey("Play / Pause", weight = 1.8f, accent = true) { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) },
            makeActionKey("Next", weight = 1f) { dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT) },
            rowWeight = 1.25f,
        ))
    }

    fun buildNumpadDeck(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(2), ctx.dp(4), ctx.dp(2), ctx.dp(4))

        addView(makeRow(
            makeActionKey("(", modStyle = true) { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_9, KeyEvent.META_SHIFT_ON) },
            makeActionKey(")", modStyle = true) { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_0, KeyEvent.META_SHIFT_ON) },
            makeActionKey("Tab", modStyle = true) { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_TAB) },
            makeActionKey("⌫", modStyle = true, repeatable = true) { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_DEL) },
            rowWeight = 0.78f,
        ))
        addView(makeRow(
            makeActionKey("7") { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_7) },
            makeActionKey("8") { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_8) },
            makeActionKey("9") { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_9) },
            makeActionKey("/", modStyle = true) { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_SLASH) },
        ))
        addView(makeRow(
            makeActionKey("4") { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_4) },
            makeActionKey("5") { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_5) },
            makeActionKey("6") { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_6) },
            makeActionKey("*", modStyle = true) { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_NUMPAD_MULTIPLY) },
        ))
        addView(makeRow(
            makeActionKey("1") { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_1) },
            makeActionKey("2") { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_2) },
            makeActionKey("3") { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_3) },
            makeActionKey("-", modStyle = true) { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_MINUS) },
        ))
        addView(makeRow(
            makeActionKey("0", weight = 1.5f) { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_0) },
            makeActionKey(".") { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_PERIOD) },
            makeActionKey("+", modStyle = true) { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_EQUALS, KeyEvent.META_SHIFT_ON) },
            makeActionKey("⏎", weight = 1.5f, accent = true) { desk()?.dispatchVirtualKey(KeyEvent.KEYCODE_ENTER) },
        ))
    }
}
