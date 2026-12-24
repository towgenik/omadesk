package dev.omadesk.settings

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.omadesk.config.Chord
import dev.omadesk.config.KeyBinding
import dev.omadesk.config.Keymap
import dev.omadesk.ui.C
import dev.omadesk.ui.HoverBox
import dev.omadesk.ui.Label
import dev.omadesk.ui.Pill
import dev.omadesk.ui.mouseClick

@Composable
fun KeymapScreen(onClose: () -> Unit) {
    var overrides by remember { mutableStateOf(Keymap.overrides()) }
    var recording by remember { mutableStateOf<KeyBinding?>(null) }
    val defaults = remember { Keymap.bindings.associateBy { it.id } }
    val groups = remember(overrides) { Keymap.grouped(Keymap.effective()) }
    BackHandler {
        if (recording != null) recording = null else onClose()
    }
    Box(Modifier.fillMaxSize().background(C.bg).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label("Keyboard shortcuts", 22.sp, C.text, FontWeight.Bold, mono = true)
                    Label("Tap a shortcut to record a new one. Super+K shows the list on the monitor.", 12.sp, C.dim, maxLines = 2)
                }
                if (overrides.isNotEmpty()) {
                    Pill("Reset all") { Keymap.resetOverrides(); overrides = Keymap.overrides() }
                    Spacer(Modifier.width(8.dp))
                }
                Pill("Done", accent = true) { onClose() }
            }
            Card("Actions") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    groups.forEach { g ->
                        val multi = g.bindings.size + g.extraLabels.size > 1
                        @Composable
                        fun ChordChips() {
                            Row(
                                if (multi) Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()) else Modifier,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                g.bindings.forEach { b ->
                                    val changed = b.id in overrides
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            Modifier.background(if (changed) C.accent else C.code)
                                                .border(1.dp, if (changed) C.accent else C.stroke)
                                                .mouseClick { recording = b }
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        ) {
                                            Label(Keymap.label(b), 12.sp, if (changed) C.onAccent else C.text, FontWeight.Medium, mono = true)
                                        }
                                        if (changed) {
                                            Spacer(Modifier.width(3.dp))
                                            HoverBox(Modifier.size(24.dp), onClick = {
                                                Keymap.resetOverride(b.id)
                                                overrides = Keymap.overrides()
                                            }) { Label("×", 14.sp, C.dim) }
                                        }
                                    }
                                }
                                g.extraLabels.forEach { extra ->
                                    Box(
                                        Modifier.background(C.bg)
                                            .border(1.dp, C.stroke)
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Label(extra, 12.sp, C.dim, FontWeight.Medium, mono = true)
                                    }
                                }
                            }
                        }

                        if (!multi && g.bindings.size == 1) {
                            val b = g.bindings.first()
                            val changed = b.id in overrides
                            Row(
                                Modifier.fillMaxWidth().mouseClick { recording = b }.padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Label(g.title, 14.sp, C.text, mono = true, maxLines = 2)
                                    if (changed) Label("Default: ${defaults[b.id]?.let { Keymap.label(it) } ?: ""}", 11.sp, C.dim, mono = true)
                                }
                                Spacer(Modifier.width(10.dp))
                                ChordChips()
                            }
                        } else {
                            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Label(g.title, 14.sp, C.text, mono = true, maxLines = 2)
                                val changedList = g.bindings.filter { it.id in overrides }
                                if (changedList.isNotEmpty()) {
                                    val defText = changedList.joinToString(" / ") { defaults[it.id]?.let { d -> Keymap.label(d) } ?: "" }
                                    Label("Default: $defText", 11.sp, C.dim, mono = true)
                                }
                                ChordChips()
                            }
                        }
                    }
                }
            }
        }
        recording?.let { b ->
            KeyRecorder(b, onCancel = { recording = null }) { c ->
                Keymap.setOverride(b.id, c)
                overrides = Keymap.overrides()
                recording = null
            }
        }
    }
}

/** The "press keys" dialog: records one chord and refuses what the phone or another action owns. */
@Composable
private fun KeyRecorder(b: KeyBinding, onCancel: () -> Unit, onSave: (Chord) -> Unit) {
    var held by remember { mutableStateOf<Chord?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Exception) {} }
    // The desk also sees every key through its accessibility service: keep it out of the way.
    DisposableEffect(Unit) {
        Keymap.capturing = true
        onDispose { Keymap.capturing = false }
    }
    // The scrim swallows taps so a stray click cannot reach the list behind the dialog.
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).mouseClick {}, contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().padding(16.dp)
                .background(C.bg).border(2.dp, C.accent)
                .padding(18.dp)
                .onPreviewKeyEvent { e ->
                    val code = e.nativeKeyEvent.keyCode
                    if (e.type != KeyEventType.KeyDown) {
                        // A released modifier leaves the preview right away.
                        if (code in Keymap.MODIFIERS) {
                            val mods = Chord(0, e.isMetaPressed, e.isShiftPressed, e.isCtrlPressed, e.isAltPressed)
                            held = mods.takeIf { it.meta || it.shift || it.ctrl || it.alt }
                        }
                        return@onPreviewKeyEvent true
                    }
                    val c = Chord(code, e.isMetaPressed, e.isShiftPressed, e.isCtrlPressed, e.isAltPressed)
                    held = c
                    when {
                        code in Keymap.MODIFIERS -> { message = null; true }
                        code == KeyEvent.KEYCODE_BACK ||
                            (code == KeyEvent.KEYCODE_ESCAPE && !c.meta && !c.ctrl && !c.alt && !c.shift) -> { onCancel(); true }
                        else -> {
                            val why = Keymap.rejected(c, b.id)
                            if (why != null) message = why else onSave(c)
                            true
                        }
                    }
                }
                .focusRequester(focus).focusable(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Label(b.title, 17.sp, C.text, FontWeight.Bold, mono = true, maxLines = 2)
            Label("Press the new shortcut.", 12.sp, C.dim, mono = true)
            Box(
                Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(vertical = 16.dp),
                contentAlignment = Alignment.Center,
            ) { Label(held?.let { Keymap.label(it) } ?: "…", 16.sp, C.text, FontWeight.Medium, mono = true) }
            Label(
                message ?: "Esc cancels. Back, Home, Recents, volume and media keys stay with the phone.",
                12.sp, if (message != null) C.accent else C.dim, maxLines = 3,
            )
            Pill("Cancel") { onCancel() }
        }
    }
}
