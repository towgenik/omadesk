package dev.omadesk.ui

import dev.omadesk.wm.*

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import dev.omadesk.wm.Desk
import dev.omadesk.wm.colourHex
import kotlin.math.roundToInt

/** Invisible strip along the top edge while a window is full screen. */
@Composable
fun FullscreenEdge(desk: Desk) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    LaunchedEffect(hovered) { if (hovered) desk.offerFullscreenExit() }
    Box(Modifier.fillMaxSize().hoverable(src).mouseClick { desk.offerFullscreenExit() })
}

@Composable
fun FullscreenPill(desk: Desk) {
    Appear(TransformOrigin(0.5f, 0f)) { Pill("Exit full screen", accent = true) { desk.exitFullscreen() } }
}

/**
 * Full-screen picker over a frozen capture of the monitor: drag out a rectangle, release to save it,
 * right-click or Esc (in DeskService) to cancel. The selection is drawn in overlay pixels and only
 * the size label is already in capture pixels.
 */
@Composable
fun RegionShotContent(desk: Desk) {
    val bmp = desk.regionImage ?: return
    val image = remember(bmp) { bmp.asImageBitmap() }
    var start by remember { mutableStateOf<Offset?>(null) }
    var end by remember { mutableStateOf<Offset?>(null) }
    var view by remember { mutableStateOf(IntSize.Zero) }
    val a = start
    val b = end
    val sel = if (a != null && b != null && view.width > 0 && view.height > 0) {
        Rect(
            minOf(a.x, b.x).coerceIn(0f, view.width.toFloat()),
            minOf(a.y, b.y).coerceIn(0f, view.height.toFloat()),
            maxOf(a.x, b.x).coerceIn(0f, view.width.toFloat()),
            maxOf(a.y, b.y).coerceIn(0f, view.height.toFloat()),
        )
    } else null
    Box(
        Modifier.fillMaxSize().onSizeChanged { view = it }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (currentEvent.buttons.isSecondaryPressed) {
                    desk.closeRegion()
                    return@awaitEachGesture
                }
                start = down.position
                end = down.position
                drag(down.id) { change ->
                    end = change.position
                    change.consume()
                }
                val from = start
                val to = end
                if (from != null && to != null) desk.finishRegion(from, to, view.width, view.height)
            }
        },
    ) {
        Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Canvas(Modifier.fillMaxSize()) {
            val dim = Color.Black.copy(alpha = 0.45f)
            if (sel == null) {
                drawRect(dim)
            } else {
                drawRect(dim, Offset.Zero, Size(size.width, sel.top))
                drawRect(dim, Offset(0f, sel.bottom), Size(size.width, size.height - sel.bottom))
                drawRect(dim, Offset(0f, sel.top), Size(sel.left, sel.height))
                drawRect(dim, Offset(sel.right, sel.top), Size(size.width - sel.right, sel.height))
                drawRect(C.accent, sel.topLeft, sel.size, style = Stroke(2.dp.toPx()))
            }
        }
        if (sel != null) {
            val w = (sel.width / view.width * bmp.width).roundToInt()
            val h = (sel.height / view.height * bmp.height).roundToInt()
            Label(
                "$w × $h", 12.sp, Color.White,
                modifier = Modifier
                    .offset {
                        IntOffset(
                            sel.left.roundToInt().coerceIn(0, (view.width - 110.dp.toPx()).toInt().coerceAtLeast(0)),
                            (sel.top - 24.dp.toPx()).roundToInt().coerceAtLeast(0),
                        )
                    }
                    .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

/**
 * Full-screen picker over a frozen capture: the pixel under the pointer is magnified and labelled with
 * its hex colour, a primary click copies it, right-click or Esc (in DeskService) cancels.
 */
@Composable
fun ColourPickerContent(desk: Desk) {
    val bmp = desk.pickerImage ?: return
    val image = remember(bmp) { bmp.asImageBitmap() }
    var at by remember { mutableStateOf<Offset?>(null) }
    var view by remember { mutableStateOf(IntSize.Zero) }
    val p = at
    val px = if (p != null && view.width > 0) (p.x / view.width * bmp.width).toInt().coerceIn(0, bmp.width - 1) else -1
    val py = if (p != null && view.height > 0) (p.y / view.height * bmp.height).toInt().coerceIn(0, bmp.height - 1) else -1
    val pixel = if (px >= 0 && py >= 0) try { bmp.getPixel(px, py) } catch (_: Exception) { null } else null
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { view = it }
            .pointerInput(bmp) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.firstOrNull() ?: continue
                        at = c.position
                        if (e.type != PointerEventType.Press) continue
                        when {
                            e.buttons.isSecondaryPressed -> { desk.closePicker(); return@awaitPointerEventScope }
                            e.buttons.isPrimaryPressed -> {
                                c.consume()
                                desk.pickColour(
                                    (c.position.x / size.width * bmp.width).roundToInt(),
                                    (c.position.y / size.height * bmp.height).roundToInt(),
                                )
                                return@awaitPointerEventScope
                            }
                        }
                    }
                }
            },
    ) {
        Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        if (p != null) {
            Canvas(Modifier.fillMaxSize()) {
                val x = p.x.coerceIn(0f, size.width)
                val y = p.y.coerceIn(0f, size.height)
                drawLine(C.accent, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                drawLine(C.accent, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            }
        }
        if (p != null && pixel != null) {
            val magnifier = 144.dp
            val pad = 8.dp
            val gap = 18.dp
            val height = magnifier + 24.dp + pad * 2
            Column(
                Modifier
                    .offset {
                        val x = if (p.x + gap.toPx() + magnifier.toPx() <= view.width) p.x + gap.toPx()
                            else (p.x - gap.toPx() - magnifier.toPx()).coerceAtLeast(0f)
                        val y = if (p.y + gap.toPx() + height.toPx() <= view.height) p.y + gap.toPx()
                            else (p.y - gap.toPx() - height.toPx()).coerceAtLeast(0f)
                        IntOffset(x.roundToInt(), y.roundToInt())
                    }
                    .clip(RoundedCornerShape(8.dp))
                    .background(C.surface)
                    .border(1.dp, C.stroke, RoundedCornerShape(8.dp))
                    .padding(pad),
            ) {
                Canvas(Modifier.size(magnifier)) {
                    // 16 capture pixels across, nearest-neighbour so each one stays a crisp square.
                    val span = 16
                    val sx = (px - span / 2).coerceIn(0, (bmp.width - span).coerceAtLeast(0))
                    val sy = (py - span / 2).coerceIn(0, (bmp.height - span).coerceAtLeast(0))
                    val sw = minOf(span, bmp.width - sx)
                    val sh = minOf(span, bmp.height - sy)
                    drawImage(
                        image,
                        srcOffset = IntOffset(sx, sy),
                        srcSize = IntSize(sw, sh),
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                        filterQuality = FilterQuality.None,
                    )
                    val cell = size.width / sw
                    drawRect(C.accent, Offset((px - sx) * cell, (py - sy) * cell), Size(cell, cell), style = Stroke(1.dp.toPx()))
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).background(Color(pixel)))
                    Spacer(Modifier.width(6.dp))
                    Label(colourHex(pixel), 12.sp, C.text, FontWeight.Medium)
                }
            }
        }
    }
}
