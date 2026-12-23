package dev.omadesk.ui

import dev.omadesk.wm.*

import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.omadesk.Notifs
import dev.omadesk.config.Keymap
import dev.omadesk.shell.ShellClient
import dev.omadesk.wm.Desk
import dev.omadesk.wm.QuakeKind
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The night-light tint: warm amber at 12%, enough to take the blue out without washing the desktop out. */
private val NightTint = Color(0xFFFFB300).copy(alpha = 0.12f)

/**
 * The monitor's night light. It is drawn by a non-touchable full-screen overlay on the desk's own
 * display, so it shades the monitor and nothing else.
 */
@Composable
fun NightLightTint() {
    Box(Modifier.fillMaxSize().background(NightTint))
}

@Composable
fun QuickPanelContent(desk: Desk) {
    val ctx = LocalContext.current
    val audio = remember { ctx.getSystemService(AudioManager::class.java) }
    val max = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var volume by remember { mutableStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()) }
    var wifi by remember { mutableStateOf<Boolean?>(null) }
    var bt by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) {
        desk.refreshRecording()
        ShellClient.request("sh", "settings get global wifi_on; settings get global bluetooth_on") { r ->
            val lines = r?.lines().orEmpty()
            wifi = lines.getOrNull(0)?.trim()?.let { it != "0" && it != "null" }
            bt = lines.getOrNull(1)?.trim()?.let { it != "0" && it != "null" }
        }
    }
    fun media(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            val t = System.currentTimeMillis()
            value = t
            delay(60_000L - (t % 60_000L) + 50L)
        }
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateFmt = remember { SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()) }
    val minute = now / 60_000L
    val time = remember(minute) { timeFmt.format(Date(now)) }
    val date = remember(minute) { dateFmt.format(Date(now)) }
    val battery = remember {
        ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    }
    val shape = RoundedCornerShape(0.dp)
    Appear(TransformOrigin(1f, 1f)) {
        Column(
            Modifier.fillMaxWidth().clip(shape).background(C.bg.copy(alpha = 0.96f)).border(2.dp, C.accent, shape).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Label(time, 34.sp, C.text, FontWeight.Light)
                    Label(date, 13.sp, C.dim)
                }
                if (battery >= 0) BatteryBadge(battery)
            }

            if (desk.helper) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile(Modifier.weight(1f), Icon.Wifi, "Wi-Fi", wifi == true) {
                        val on = wifi != true
                        wifi = on
                        ShellClient.request("sh", "svc wifi ${if (on) "enable" else "disable"}")
                    }
                    Tile(Modifier.weight(1f), Icon.Bluetooth, "Bluetooth", bt == true) {
                        val on = bt != true
                        bt = on
                        ShellClient.request("sh", "svc bluetooth ${if (on) "enable" else "disable"}")
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile(Modifier.weight(1f), Icon.Phone, "Phone screen", !desk.panelOff) { desk.setPanel(desk.panelOff) }
                    Tile(Modifier.weight(1f), Icon.Camera, "Screenshot", false) { desk.screenshot() }
                }
            }
            // Outside the helper block: pressing it while the helper is offline says so instead of doing nothing.
            Tile(Modifier.fillMaxWidth(), Icon.Record, if (desk.recordingPath != null) "Stop recording" else "Record the monitor", false, dot = desk.recordingPath != null) { desk.toggleRecording() }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(Modifier.weight(1f), Icon.Moon, "Night light", desk.nightLight) { desk.toggleNightLight() }
            }

            Row(
                Modifier.fillMaxWidth().background(C.surface).border(1.dp, C.stroke).padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(Icon.Volume, C.text, 18.dp)
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f)) {
                    Slider(volume) { v ->
                        volume = v
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (v * max + 0.5f).toInt(), 0)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Label("${(volume * 100).toInt()}", 12.sp, C.dim, modifier = Modifier.width(24.dp), align = TextAlign.End)
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MediaButton(Modifier.weight(1f), Icon.Prev) { media(KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
                MediaButton(Modifier.weight(1f), Icon.Play) { media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
                MediaButton(Modifier.weight(1f), Icon.Next) { media(KeyEvent.KEYCODE_MEDIA_NEXT) }
            }

            val notifs = Notifs.list
            if (notifs.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().background(C.surface).border(1.dp, C.stroke).padding(6.dp)) {
                    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Label("Notifications", 12.sp, C.dim, FontWeight.Medium, Modifier.weight(1f))
                        HoverBox(Modifier.height(26.dp), radius = 8.dp, onClick = { Notifs.clear() }) {
                            Label("Clear all", 12.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp))
                        }
                    }
                    notifs.take(4).forEach { n -> key(n.key) { NotifRow(desk, n) } }
                    if (notifs.size > 4) Label("+${notifs.size - 4} more on the phone", 11.sp, C.dim, modifier = Modifier.padding(start = 12.dp, bottom = 6.dp, top = 2.dp))
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                HoverBox(Modifier.height(36.dp), onClick = { desk.hideQuick(); desk.launch(desk.ctx.packageName) }) {
                    Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph(Icon.Gear, C.dim, 16.dp)
                        Spacer(Modifier.width(8.dp))
                        Label("Omadesk settings", 13.sp, C.text)
                    }
                }
                Spacer(Modifier.weight(1f))
                if (!desk.helper) Label("Helper offline", 12.sp, C.accent)
            }
        }
    }
}

@Composable
private fun BatteryBadge(level: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(26.dp, 13.dp)) {
            val st = 1.4.dp.toPx()
            drawRoundRect(C.dim, Offset(0f, 0f), Size(size.width - 3.dp.toPx(), size.height), CornerRadius(3.5.dp.toPx()), style = Stroke(st))
            drawRoundRect(C.dim, Offset(size.width - 2.dp.toPx(), size.height * 0.3f), Size(2.dp.toPx(), size.height * 0.4f), CornerRadius(1.dp.toPx()))
            val inner = (size.width - 3.dp.toPx() - st * 3) * level / 100f
            drawRoundRect(if (level <= 15) C.danger else C.text, Offset(st * 1.5f, st * 1.5f), Size(inner, size.height - st * 3), CornerRadius(2.dp.toPx()))
        }
        Spacer(Modifier.width(8.dp))
        Label("$level%", 13.sp, C.dim)
    }
}

/** A quick-settings tile: icon and label, filled with the accent colour when on, with a red dot while [dot]. */
@Composable
private fun Tile(modifier: Modifier, icon: Icon, text: String, on: Boolean, dot: Boolean = false, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    val bg by animateColorAsState(if (on) C.accent else if (hovered) C.active else C.field, tween(160), label = "tile")
    val fg by animateColorAsState(if (on) C.onAccent else C.text, tween(160), label = "tileFg")
    val press by animateFloatAsState(if (hovered) 1f else 0f, tween(120), label = "tilePress")
    Row(
        modifier.graphicsLayer { scaleX = 1f + 0.015f * press; scaleY = 1f + 0.015f * press }
            .background(bg).border(1.dp, if (on) C.accent else C.stroke).hoverable(src).mouseClick(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, fg, 18.dp)
        Spacer(Modifier.width(10.dp))
        Label(text, 13.sp, fg, FontWeight.Medium)
        if (dot) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.align(Alignment.CenterVertically).size(8.dp).background(C.danger, CircleShape))
        }
    }
}

@Composable
private fun Slider(value: Float, onChange: (Float) -> Unit) {
    var width by remember { mutableStateOf(1) }
    fun at(x: Float) = onChange((x / width).coerceIn(0f, 1f))
    val shown by animateFloatAsState(value.coerceIn(0f, 1f), tween(90), label = "slider")
    Box(
        Modifier.fillMaxWidth().height(24.dp).onSizeChanged { width = it.width.coerceAtLeast(1) }
            .pointerInput(Unit) { detectTapGestures { at(it.x) } }
            .pointerInput(Unit) { detectDragGestures { change, _ -> at(change.position.x) } },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(C.active))
        Box(Modifier.fillMaxWidth(shown).height(6.dp).clip(RoundedCornerShape(3.dp)).background(C.accent))
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Color.White, 7.dp.toPx(), Offset((size.width * shown).coerceIn(7.dp.toPx(), size.width - 7.dp.toPx()), size.height / 2))
        }
    }
}

@Composable
private fun MediaButton(modifier: Modifier, icon: Icon, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    val bg by animateColorAsState(if (hovered) C.active else C.field, tween(140), label = "media")
    Box(
        modifier.background(bg).border(1.dp, C.stroke).hoverable(src).mouseClick(onClick = onClick).padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Glyph(icon, C.text, 16.dp) }
}

private fun clipPreview(text: String) =
    text.replace('\n', ' ').replace('\t', ' ').trim().ifEmpty { "(blank)" }

/**
 * Clipboard history. Android only shows the clipboard to the focused app, so this focusable panel
 * reads it when it opens and while it stays open; entries older than that are not seen.
 * Click or Enter pastes, right-click or the × removes one entry, Clear all empties the list.
 */
@Composable
fun ClipboardPanelContent(desk: Desk) {
    val entries = desk.clipHistory
    val list = rememberLazyListState()
    LaunchedEffect(desk.clipIndex, entries.size) {
        if (entries.isNotEmpty()) list.animateScrollToItem(desk.clipIndex.coerceIn(0, entries.lastIndex))
    }
    val shape = RoundedCornerShape(0.dp)
    Column(Modifier.fillMaxSize().clip(shape).background(C.bg.copy(alpha = 0.96f)).border(2.dp, C.accent, shape).padding(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Label("Clipboard history", 15.sp, C.text, FontWeight.SemiBold, Modifier.weight(1f))
            if (entries.isNotEmpty()) {
                HoverBox(Modifier.height(28.dp), radius = 8.dp, onClick = { desk.clipClear() }) {
                    Label("Clear all", 12.sp, C.dim, modifier = Modifier.padding(horizontal = 8.dp))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (entries.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Label("Nothing captured yet", 13.sp, C.text)
                    Spacer(Modifier.height(4.dp))
                    Label("Copy something, then open this panel again.", 11.sp, C.dim, align = TextAlign.Center)
                }
            }
        } else {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                itemsIndexed(entries) { i, text ->
                    Row(
                        Modifier.fillMaxWidth().padding(2.dp)
                            .background(if (i == desk.clipIndex) C.active else Color.Transparent),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.weight(1f)
                                .mouseClick(onSecondary = { desk.clipDelete(i) }, onClick = { desk.clipPaste(i) })
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Label(clipPreview(text), 12.sp, C.text, maxLines = 2)
                                Label(if (text.length == 1) "1 character" else "${text.length} characters", 10.sp, C.dim)
                            }
                        }
                        HoverBox(Modifier.size(26.dp), radius = 8.dp, onClick = { desk.clipDelete(i) }) {
                            Label("×", 14.sp, C.dim)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Label(
            "Android hides the clipboard from background apps: entries are read while this panel is open - " +
                "through the helper when it is connected, else from the clipboard Android shares with the " +
                "focused app. Text only, kept in memory.",
            10.sp, C.dim, maxLines = 3,
        )
        Spacer(Modifier.height(4.dp))
        Label("Click or Enter pastes · right-click or × removes · Esc closes", 10.sp, C.dim)
    }
}

private fun quakeColor(kind: QuakeKind) = when (kind) {
    QuakeKind.Input -> C.accent
    QuakeKind.Error -> C.danger
    QuakeKind.Output -> C.text
    QuakeKind.Meta -> C.dim
    QuakeKind.Success -> C.ok
}

/** Small bordered console pill; the shared [Pill] cannot show the danger/accent text+border pairs. */
@Composable
private fun ConsolePill(text: String, colour: Color, onClick: () -> Unit) {
    // These pills are the only way to stop a job or run a setup banner action, so they need to be
    // real buttons: TalkBack role/onClick semantics, keyboard focus, and a touch target of 44dp
    // (the flat border stays the whole visual). `indication = null` keeps the console look.
    Box(
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 44.dp).border(1.dp, colour)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) { Label(text, 10.sp, colour, FontWeight.Medium, mono = true) }
}

/** The Quake console: a shell over the desktop, scrollable output above one command line. */
@Composable
fun QuakeConsoleContent(desk: Desk) {
    val focus = remember { FocusRequester() }
    // Ask for focus when the console opens (and if it is reopened while this composition lives).
    LaunchedEffect(desk.quakeOpen) {
        if (!desk.quakeOpen) return@LaunchedEffect
        withFrameNanos {}
        try { focus.requestFocus() } catch (_: Exception) {}
    }
    // Termux state is not Compose state: while the console is open, re-read it so a permission or
    // allow-external-apps change made in Settings/Termux updates the chip and banner.
    LaunchedEffect(desk.quakeOpen) {
        while (desk.quakeOpen) {
            delay(3000)
            if (desk.quakeOpen) desk.refreshTermuxState()
        }
    }
    // The field keeps its own selection; Desk holds only the text, so history and submit can replace it.
    var field by remember { mutableStateOf(TextFieldValue(desk.quakeInput)) }
    LaunchedEffect(desk.quakeInput) {
        if (field.text != desk.quakeInput) field = TextFieldValue(desk.quakeInput, TextRange(desk.quakeInput.length))
    }
    val scroll = rememberScrollState()
    // Follow the tail: the first frame lays the new line out, the second sees the new scroll range.
    LaunchedEffect(desk.quakeLines, desk.quakeRunning) {
        withFrameNanos {}
        withFrameNanos {}
        scroll.scrollTo(scroll.maxValue)
    }
    // The running clock: one-second ticks while a job runs, so the header's m:ss stays honest.
    var now by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(desk.quakeRunning, desk.quakeStartedAt) {
        while (desk.quakeRunning) {
            now = SystemClock.elapsedRealtime()
            delay(1000)
        }
    }
    // One package-manager read per readiness revision, not per keystroke: the chip and banner share it.
    val readiness = remember(desk.quakeRevision) { desk.termuxReadiness() }
    val chip = desk.quakeChip(readiness)
    val termux = chip == "TERMUX"
    val banner = desk.quakeBanner(readiness)
    Column(
        Modifier.fillMaxSize().background(C.bg.copy(alpha = 0.95f)).border(1.dp, C.stroke)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    // Ctrl+C stops waiting for a Termux job, or explains the helper's 15 s cap.
                    e.key == Key.C && e.isCtrlPressed && desk.quakeRunning -> { desk.quakeStopOrHint(); true }
                    e.key == Key.L && e.isCtrlPressed -> { desk.quakeClear(); true }
                    e.key == Key.Escape -> { desk.hideQuake(); true }
                    else -> false
                }
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // At phone width the full "(helper · up to 15s) 1:32" label would push the Stop
            // pill out of the window: shorten the label and put the pill on its own line.
            val compact = maxWidth < 480.dp
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Label("Console", 11.sp, C.dim, FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                // Identity chip: which shell runs the next command. Status only, the banner explains it.
                Box(
                    Modifier.background(if (termux) C.code else Color.Transparent)
                        .border(1.dp, if (termux) C.accent else C.stroke)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) { Label(chip, 9.sp, if (termux) C.accent else C.dim, FontWeight.Medium, mono = true) }
                if (desk.quakeRunning) {
                    Spacer(Modifier.width(8.dp))
                    val elapsed = elapsedLabel(now - desk.quakeStartedAt)
                    val status = when (desk.quakeJob) {
                        QuakeJob.Helper -> if (compact) "running… helper" else "running… (helper · up to 15s)"
                        else -> "running…"
                    }
                    // The live region holds only the job state: the elapsed clock changes every
                    // second and would make TalkBack announce it over and over.
                    Row(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Label(
                            status, 11.sp, C.accent,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Spacer(Modifier.width(4.dp))
                        // The m:ss ticker updates every second: keep it out of the accessibility
                        // tree so the polite live region above is not re-announced constantly.
                        Label(elapsed, 11.sp, C.accent, modifier = Modifier.clearAndSetSemantics {})
                    }
                    if (!compact && desk.quakeStopWaiting != null) {
                        Spacer(Modifier.width(8.dp))
                        ConsolePill("Stop waiting", C.danger) { desk.quakeStopOrHint() }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                    Label("Esc to close", 11.sp, C.dim)
                }
            }
            if (compact && desk.quakeRunning && desk.quakeStopWaiting != null) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                    ConsolePill("Stop waiting", C.danger) { desk.quakeStopOrHint() }
                }
            }
        }
        if (banner != null) {
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Label(banner.text, 10.sp, C.dim, modifier = Modifier.weight(1f), mono = true)
                Spacer(Modifier.width(8.dp))
                ConsolePill(banner.action, C.accent) { banner.run() }
            }
        }
        Spacer(Modifier.height(6.dp))
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
            if (desk.quakeLines.isEmpty()) {
                // Empty-state hint: one-shot commands here, the terminal (and Auto-launch) elsewhere.
                Label(
                    "Termux runs one-shot commands. Auto-launch (fastfetch, opencode, …) is in Settings → Termux.",
                    11.sp, C.dim, mono = true,
                )
            }
            for ((index, line) in desk.quakeLines.withIndex()) {
                // The final status line of a finished command is announced once; live output while
                // a job runs is not, or TalkBack would read every streamed line.
                val announce = !desk.quakeRunning && index == desk.quakeLines.lastIndex &&
                    line.kind != QuakeKind.Input && line.kind != QuakeKind.Output
                BasicText(
                    line.text.ifEmpty { " " },
                    Modifier.fillMaxWidth().padding(vertical = 1.dp)
                        .then(if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
                    TextStyle(color = quakeColor(line.kind), fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().background(C.surface).border(1.dp, C.stroke)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                "$",
                style = TextStyle(color = C.accent, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
            )
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (field.text.isEmpty()) {
                    // Visual placeholder only: the field itself carries the accessible name.
                    Label("command…", 13.sp, C.dim, modifier = Modifier.clearAndSetSemantics {}, mono = true)
                }
                BasicTextField(
                    field, { v -> field = v; desk.updateQuakeInput(v.text) },
                    Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Console command" },
                    singleLine = true,
                    textStyle = TextStyle(color = C.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(C.accent),
                )
            }
        }
    }
}

/** The Super+K overlay: every desktop shortcut with the user's rebinds, straight from the keymap. */
@Composable
fun HelpContent(onClose: () -> Unit = {}) {
    var query by remember { mutableStateOf("") }
    val q = query.trim()
    val groups = Keymap.grouped().filter { g ->
        q.isEmpty() || g.title.contains(q, ignoreCase = true) ||
            Keymap.groupLabels(g).any { it.contains(q, ignoreCase = true) }
    }
    Column(
        Modifier.fillMaxSize().background(C.bg.copy(alpha = 0.96f)).border(2.dp, C.accent).padding(16.dp)
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { onClose(); true } else false
            },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Keyboard shortcuts", 15.sp, C.accent, FontWeight.SemiBold, Modifier.weight(1f), mono = true)
            Label("Esc closes", 11.sp, C.dim, mono = true)
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().background(C.surface).border(1.dp, C.stroke).padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(">", 13.sp, C.accent, FontWeight.Bold, mono = true)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) Label("Search shortcuts…", 12.sp, C.dim, mono = true)
                BasicTextField(
                    query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    textStyle = TextStyle(color = C.text, fontSize = 12.sp, fontFamily = FontFamily.Monospace), cursorBrush = SolidColor(C.accent),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            groups.forEach { g ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(260.dp).padding(end = 10.dp)) {
                        Label(Keymap.groupLabels(g).joinToString(" / "), 12.sp, C.accent, FontWeight.Medium, maxLines = 2, mono = true)
                    }
                    Label(g.title, 12.sp, C.text, mono = true)
                }
            }
        }
    }
}
