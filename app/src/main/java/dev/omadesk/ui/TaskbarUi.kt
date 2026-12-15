package dev.omadesk.ui

import dev.omadesk.wm.*

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.omadesk.Notifs
import dev.omadesk.config.Apps
import dev.omadesk.wm.BarEntry
import dev.omadesk.wm.BarSection
import dev.omadesk.wm.BarWidget
import dev.omadesk.wm.Desk
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TaskbarContent(desk: Desk) {
    // Omarchy's bar is clear by default: the themed wallpaper shows through. It can also be
    // glassy or opaque, cycled from the menu.
    val bg = when (desk.barBackground) {
        2 -> C.bar
        1 -> C.bar.copy(alpha = 0.65f)
        else -> Color.Transparent
    }
    Row(Modifier.fillMaxSize().background(bg).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        // Left: the menu and the workspaces. Running apps live in the dock, or here when the dock is off.
        BarSectionRow(desk, BarSection.LEFT, Modifier.weight(1f), Arrangement.spacedBy(6.dp, Alignment.Start))
        // Centre: the clock, like Omarchy's.
        BarSectionRow(desk, BarSection.CENTER, arrangement = Arrangement.Center)
        // Right: the tray - helper state and the quick settings.
        BarSectionRow(desk, BarSection.RIGHT, Modifier.weight(1f), Arrangement.spacedBy(10.dp, Alignment.End))
    }
}

/** Drag state shared by the widgets of one bar section. */
private class BarDrag {
    var widget by mutableStateOf<BarWidget?>(null)
    var from by mutableStateOf(-1)
    var to by mutableStateOf(-1)
    var dx by mutableStateOf(0f)
    val active get() = widget != null
}

/**
 * One section of the bar: its widgets in the saved order, each draggable within the section.
 * While dragging, an accent line marks the side the widget will land on; the order is saved on release.
 */
@Composable
private fun BarSectionRow(
    desk: Desk, section: BarSection,
    modifier: Modifier = Modifier,
    arrangement: Arrangement.Horizontal = Arrangement.Start,
) {
    val order = desk.barWidgets(section)
    val drag = remember { BarDrag() }
    val centers = remember { HashMap<BarWidget, Float>() }
    Row(modifier, horizontalArrangement = arrangement, verticalAlignment = Alignment.CenterVertically) {
        order.forEachIndexed { i, w ->
            key(w) {
                Box(
                    Modifier
                        .onGloballyPositioned { centers[w] = it.boundsInParent().center.x }
                        .zIndex(if (drag.widget == w) 1f else 0f)
                        .graphicsLayer {
                            translationX = if (drag.widget == w) drag.dx else 0f
                            alpha = if (drag.widget == w) 0.82f else 1f
                        }
                        .pointerInput(w, order) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                // Right- and middle-click stay the widget's own actions; only the primary button drags.
                                if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                                var dx = 0f
                                awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                                    change.consume()
                                    dx = over
                                } ?: return@awaitEachGesture
                                drag.from = i
                                drag.widget = w
                                drag.dx = dx
                                drag.to = i
                                horizontalDrag(down.id) { change ->
                                    dx += change.positionChange().x
                                    drag.dx = dx
                                    val x = (centers[w] ?: 0f) + dx
                                    drag.to = order.indices.count { j -> j != i && (centers[order[j]] ?: 0f) < x }
                                        .coerceIn(0, maxOf(0, order.lastIndex))
                                    change.consume()
                                }
                                val from = drag.from
                                val to = drag.to
                                drag.widget = null
                                drag.from = -1
                                drag.to = -1
                                drag.dx = 0f
                                if (to != from) desk.moveBarWidget(section, from, to)
                            }
                        },
                ) {
                    BarWidgetContent(desk, w)
                    if (drag.active && drag.to == i && drag.from != i) {
                        Box(
                            Modifier.align(if (drag.to < drag.from) Alignment.CenterStart else Alignment.CenterEnd)
                                .width(2.dp).height(22.dp).background(C.accent),
                        )
                    }
                }
            }
        }
    }
}

/** One bar widget. Hidden states (mirror badge, app strip) draw nothing, leaving the slot empty. */
@Composable
private fun BarWidgetContent(desk: Desk, w: BarWidget) {
    when (w) {
        BarWidget.MENU -> HoverBox(Modifier.size(26.dp, 24.dp), selected = desk.menuOpen, onClick = { desk.toggleMenu() }) { OmarchyGlyph() }
        BarWidget.WORKSPACES -> WorkspacePills(desk)
        BarWidget.APPS -> if (!desk.dockEnabled) {
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                desk.entries.forEach { e -> key(e.pkg) { AppButton(desk, e) } }
            }
        }
        BarWidget.CLOCK -> HoverBox(Modifier.height(24.dp), selected = desk.quickOpen, onClick = { desk.toggleQuick() }) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (Notifs.list.isNotEmpty()) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(C.accent))
                    Spacer(Modifier.width(7.dp))
                }
                Clock()
            }
        }
        BarWidget.MIRROR -> if (desk.bridged) {
            // The monitor is mirroring the phone and the desk draws through the bridge (Android 17).
            Box(Modifier.background(C.field).padding(horizontal = 6.dp, vertical = 2.dp)) {
                Label("mirrored", 10.sp, C.dim, FontWeight.Medium, mono = true)
            }
        }
        BarWidget.HELPER -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (desk.recordingPath != null) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(C.danger))
            }
            if (desk.nightLight) {
                Glyph(Icon.Moon, C.accent, 11.dp)
            }
            if (!desk.helper) {
                Box(Modifier.background(C.accent.copy(alpha = 0.2f)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Label("offline", 10.sp, C.accent, FontWeight.Medium, mono = true)
                }
            } else {
                Box(Modifier.size(5.dp).clip(CircleShape).background(C.ok))
            }
        }
        BarWidget.GEAR -> HoverBox(Modifier.size(24.dp), selected = desk.quickOpen, onClick = { desk.toggleQuick() }) { Glyph(Icon.Gear, C.text, 13.dp) }
    }
}

/** Omarchy Waybar-style workspace indicators: crisp monospace numbers with an accent underline on active. */
@Composable
private fun WorkspacePills(desk: Desk) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        for (i in 1..desk.wsCount) {
            val active = i == desk.workspace
            val occupied = desk.workspaceHasWindows(i)
            Box(
                Modifier.size(22.dp, 24.dp)
                    .background(if (active) C.active else Color.Transparent)
                    .mouseClick { desk.switchWorkspace(i) },
                contentAlignment = Alignment.Center,
            ) {
                Label(
                    "$i", 11.sp,
                    if (active) C.accent else if (occupied) C.text else C.dim,
                    if (active) FontWeight.Bold else FontWeight.Normal,
                    mono = true,
                )
                if (active) {
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp).background(C.accent))
                }
            }
        }
    }
}

@Composable
private fun AppButton(desk: Desk, e: BarEntry) {
    val app = Apps.get(desk.ctx, e.pkg) ?: return
    var x by remember { mutableStateOf(0) }
    var hovered by remember { mutableStateOf(false) }
    LaunchedEffect(hovered) {
        if (hovered) { delay(450); desk.showTip(x, app.label, if (e.running) e.pkg else null) } else desk.hideTip()
    }
    val indicator by animateDpAsState(if (e.focused) 14.dp else if (e.running) 5.dp else 0.dp, label = "indicator")
    HoverBox(
        Modifier.padding(horizontal = 1.dp).size(38.dp, 32.dp).onGloballyPositioned { x = it.positionInWindow().x.toInt() },
        selected = e.focused,
        onSecondary = { desk.showPopup(x, desk.menuFor(e)) },
        onTertiary = { desk.closeApp(e.pkg) },
        onHover = { h -> hovered = h },
        onClick = { desk.dismissPopup(); desk.hideTip(); desk.onBarClick(e.pkg) },
    ) {
        val lift by animateFloatAsState(if (hovered) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 500f), label = "lift")
        Image(app.icon, app.label, Modifier.size(24.dp).graphicsLayer { translationY = -2.dp.toPx() * lift; scaleX = 1f + 0.08f * lift; scaleY = 1f + 0.08f * lift })
        Box(Modifier.fillMaxSize().padding(bottom = 2.dp), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.size(indicator, 3.dp).clip(RoundedCornerShape(2.dp)).background(if (e.focused) C.accent else C.dim))
        }
    }
}

/** Minimal geometric Omarchy emblem (Arch-inspired delta + ring), replacing the old Windows 4-square logo. */
@Composable
internal fun OmarchyGlyph() = Canvas(Modifier.size(16.dp)) {
    val w = size.width
    val h = size.height
    val st = Stroke(w * 0.13f, cap = StrokeCap.Square)
    val p = Path().apply {
        moveTo(w * 0.5f, h * 0.1f)
        lineTo(w * 0.88f, h * 0.86f)
        lineTo(w * 0.64f, h * 0.86f)
        lineTo(w * 0.5f, h * 0.58f)
        lineTo(w * 0.36f, h * 0.86f)
        lineTo(w * 0.12f, h * 0.86f)
        close()
    }
    drawPath(p, C.accent)
    drawCircle(C.bg, w * 0.11f, Offset(w * 0.5f, h * 0.44f))
    drawCircle(C.text, w * 0.05f, Offset(w * 0.5f, h * 0.44f), style = st)
}

@Composable
private fun Clock() {
    val ctx = LocalContext.current
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            val t = System.currentTimeMillis()
            value = t
            delay(60_000L - (t % 60_000L) + 50L)
        }
    }
    var battery by remember {
        mutableStateOf(
            ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1,
        )
    }
    DisposableEffect(ctx) {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                if (lvl != battery) battery = lvl
            }
        }
        ctx.registerReceiver(rx, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        onDispose { try { ctx.unregisterReceiver(rx) } catch (_: Exception) {} }
    }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateFmt = remember { SimpleDateFormat("EEE d MMM", Locale.getDefault()) }
    val minute = now / 60_000L
    val time = remember(minute) { timeFmt.format(Date(now)) }
    val date = remember(minute) { dateFmt.format(Date(now)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label(date, 11.sp, C.dim, mono = true)
        Spacer(Modifier.width(8.dp))
        Label(time, 11.sp, C.text, FontWeight.SemiBold, mono = true)
        if (battery >= 0) {
            Spacer(Modifier.width(10.dp))
            Label("$battery%", 10.sp, C.dim, mono = true)
        }
    }
}
