package dev.omadesk.ui

import dev.omadesk.wm.*

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.omadesk.config.Apps
import dev.omadesk.wm.BarEntry
import dev.omadesk.wm.Desk
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** A few pixels along the bottom edge that bring the auto-hidden dock back. */
@Composable
fun DockEdge(desk: Desk) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    LaunchedEffect(hovered) { if (hovered) desk.revealDock(true) }
    Box(Modifier.fillMaxSize().hoverable(src).mouseClick { desk.revealDock(true) })
}

/** Drag-to-reorder state shared by the dock's pinned icons. */
private class DockDrag {
    var from by mutableStateOf(-1)
    var to by mutableStateOf(-1)
    var dx by mutableStateOf(0f)
    val active get() = from >= 0
}

/** Omarchy's separate dock: the apps button plus pinned and running apps, at the bottom of the monitor. */
@Composable
fun DockContent(desk: Desk) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    var entered by remember { mutableStateOf(false) }
    val drag = remember { DockDrag() }
    // Pinned apps come first in the entries, so their index is also their place in Prefs.pinned.
    val pins = desk.entries.count { it.pinned }
    LaunchedEffect(hovered, drag.active) {
        if (hovered || drag.active) {
            entered = true
            // Keep it up while the pointer rests here or a drag is in progress, even if no new motion events arrive.
            while (true) { desk.keepDock(); delay(1000) }
        } else if (entered) {
            desk.revealDock(false)
        }
    }
    fun drop(from: Int, to: Int) {
        if (from == to || from !in 0 until pins || to !in 0 until pins) return
        val order = desk.entries.filter { it.pinned }.map { it.pkg }.toMutableList()
        order.add(to, order.removeAt(from))
        desk.reorderPinned(order)
    }
    val shape = RoundedCornerShape(0.dp)
    Box(Modifier.hoverable(src)) {
        Appear(TransformOrigin(0.5f, 1f)) {
            Row(
                Modifier.clip(shape).background(C.bg.copy(alpha = 0.94f)).border(1.dp, C.stroke, shape)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                HoverBox(Modifier.size(40.dp), selected = desk.appsOpen, onClick = { desk.toggleApps() }) { OmarchyGlyph() }
                Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(22.dp).background(C.stroke))
                desk.entries.forEachIndexed { i, e ->
                    key(e.pkg) { DockButton(desk, e, i, pins, drag, onDrop = ::drop) }
                }
            }
        }
    }
}

@Composable
private fun DockButton(desk: Desk, e: BarEntry, index: Int, pins: Int, drag: DockDrag, onDrop: (Int, Int) -> Unit) {
    val app = Apps.get(desk.ctx, e.pkg) ?: return
    val view = LocalView.current
    var x by remember { mutableStateOf(0) }
    var hovered by remember { mutableStateOf(false) }
    val itemW = with(LocalDensity.current) { 48.dp.toPx() }
    val mine = drag.active && drag.from == index
    // Other pinned icons slide out of the way of the dragged one.
    val shift = when {
        !drag.active || mine -> 0f
        drag.from < drag.to && index in drag.from + 1..drag.to -> -itemW
        drag.to < drag.from && index in drag.to until drag.from -> itemW
        else -> 0f
    }
    LaunchedEffect(hovered, drag.active) {
        if (hovered && !drag.active) {
            delay(450)
            desk.showTip(x, app.label, if (e.running) e.pkg else null, fromBottom = true)
        } else {
            desk.hideTip()
        }
    }
    val indicator by animateDpAsState(if (e.focused) 16.dp else if (e.running) 6.dp else 0.dp, label = "dockIndicator")
    HoverBox(
        Modifier.size(46.dp, 44.dp)
            .onGloballyPositioned {
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                x = loc[0] + it.positionInWindow().x.toInt()
            }
            .zIndex(if (mine) 1f else 0f)
            .graphicsLayer {
                translationX = if (mine) drag.dx else shift
                scaleX = if (mine) 1.1f else 1f
                scaleY = if (mine) 1.1f else 1f
            }
            .pointerInput(e.pkg, e.pinned, index, pins) {
                if (!e.pinned) return@pointerInput
                val step = 48.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // Right- and middle-click stay menu and close; only the primary button drags.
                    if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                    var dx = 0f
                    awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                        change.consume()
                        dx = over
                    } ?: return@awaitEachGesture
                    drag.from = index
                    drag.to = index
                    drag.dx = dx
                    desk.dismissPopup()
                    desk.hideTip()
                    horizontalDrag(down.id) { change ->
                        dx += change.positionChange().x
                        drag.dx = dx
                        drag.to = (index + (dx / step).roundToInt()).coerceIn(0, pins - 1)
                        change.consume()
                    }
                    val to = drag.to
                    drag.from = -1
                    drag.to = -1
                    drag.dx = 0f
                    if (to != index) onDrop(index, to)
                }
            },
        selected = e.focused,
        onSecondary = { desk.showPopup(x, desk.menuFor(e), fromBottom = true) },
        onTertiary = { desk.closeApp(e.pkg) },
        onHover = { h -> hovered = h },
        onClick = { desk.dismissPopup(); desk.hideTip(); desk.onBarClick(e.pkg) },
    ) {
        Box(Modifier.fillMaxSize()) {
            val lift by animateFloatAsState(if (hovered) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 500f), label = "dockLift")
            Image(
                app.icon, app.label,
                Modifier.align(Alignment.Center).size(30.dp)
                    .graphicsLayer { translationY = -3.dp.toPx() * lift; scaleX = 1f + 0.1f * lift; scaleY = 1f + 0.1f * lift },
            )
            Box(Modifier.align(Alignment.BottomCenter).size(indicator, 2.dp).background(if (e.focused) C.accent else C.dim))
            if (drag.active && drag.to == index && drag.from != index) {
                // Where the dragged icon will land.
                Box(
                    Modifier.align(if (drag.to < drag.from) Alignment.CenterStart else Alignment.CenterEnd)
                        .width(2.dp).height(28.dp).background(C.accent),
                )
            }
        }
    }
}
