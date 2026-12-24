package dev.omadesk.ui

import dev.omadesk.wm.*

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.omadesk.config.Prefs
import dev.omadesk.wm.Desk
import kotlinx.coroutines.withTimeoutOrNull

object C {
    /** The active theme. Snapshot state, so Compose redraws when it changes. */
    var theme by mutableStateOf(Themes.all.first { it.id == Themes.FALLBACK })
        private set

    val dark: Boolean get() = theme.dark
    val accent: Color get() = Color(theme.accent)
    /** Text colour that reads on top of [accent]. */
    val onAccent: Color get() = if (accent.red * 0.299f + accent.green * 0.587f + accent.blue * 0.114f > 0.6f) Color.Black else Color.White

    /** App background. */
    val bg get() = Color(theme.bg)
    val bar get() = Color(theme.bar)
    val surface get() = Color(theme.surface)
    val card get() = Color(theme.card)
    /** Code blocks, pairing boxes and other sunken panels. */
    val code get() = Color(theme.code)
    val field get() = Color(theme.field)
    val hover get() = Color(theme.hover)
    val active get() = Color(theme.active)
    val stroke get() = Color(theme.stroke)
    /** Tooltips and other floating hints. */
    val tip get() = Color(theme.tip)
    /** Background behind window thumbnails and screenshots. */
    val preview get() = Color(theme.preview)
    val text get() = Color(theme.text)
    val dim get() = Color(theme.dim)
    val danger get() = Color(theme.danger)
    val ok get() = Color(theme.ok)

    /** Read the chosen theme (Settings → Look, or Super+Ctrl+T). */
    fun apply(ctx: Context) { theme = Themes.byId(Prefs.themeName, ctx) }

    fun applyTo(id: String, ctx: Context) {
        Prefs.themeName = id
        theme = Themes.byId(id, ctx)
    }
}

@Composable
fun DeskTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    // "Dynamic" follows the OS palette, so re-apply when the system's night mode changes.
    remember(systemDark) { C.apply(ctx) }
    content()
}

/** Panels fade and rise into place from [origin] when they are shown. */
@Composable
fun Appear(origin: TransformOrigin = TransformOrigin(0.5f, 1f), content: @Composable () -> Unit) {
    val k = remember { Animatable(0f) }
    LaunchedEffect(Unit) { k.animateTo(1f, tween(170)) }
    Box(
        Modifier.graphicsLayer {
            alpha = k.value
            scaleX = 0.96f + 0.04f * k.value
            scaleY = 0.96f + 0.04f * k.value
            translationY = (1f - k.value) * 14.dp.toPx()
            transformOrigin = origin
        },
    ) { content() }
}

enum class Icon { Wifi, Bluetooth, Phone, Camera, Record, Volume, Gear, Prev, Play, Next, Search, Globe, Equals, Layout, Dock, Moon, Terminal, Heart, Shuffle, Close }

/** Small line icons drawn in code, so they stay crisp at any density and need no assets. */
@Composable
fun Glyph(icon: Icon, color: Color, size: Dp = 18.dp, filled: Boolean = false) = Canvas(Modifier.size(size)) {
    val w = this.size.width
    val h = this.size.height
    val st = Stroke(w * 0.09f, cap = StrokeCap.Round)
    fun line(x0: Float, y0: Float, x1: Float, y1: Float) = drawLine(color, Offset(w * x0, h * y0), Offset(w * x1, h * y1), st.width, StrokeCap.Round)
    when (icon) {
        Icon.Wifi -> {
            for ((i, r) in listOf(0.78f, 0.52f, 0.26f).withIndex()) {
                drawArc(color, 225f, 90f, false, Offset(w * (0.5f - r / 1.2f), h * (0.86f - r / 1.2f)), Size(w * r / 0.6f, h * r / 0.6f), style = st, alpha = 1f - i * 0f)
            }
            drawCircle(color, w * 0.06f, Offset(w * 0.5f, h * 0.84f))
        }
        Icon.Bluetooth -> {
            line(0.5f, 0.08f, 0.5f, 0.92f); line(0.5f, 0.08f, 0.74f, 0.3f); line(0.74f, 0.3f, 0.26f, 0.7f)
            line(0.5f, 0.92f, 0.74f, 0.7f); line(0.74f, 0.7f, 0.26f, 0.3f)
        }
        Icon.Phone -> {
            drawRoundRect(color, Offset(w * 0.27f, h * 0.06f), Size(w * 0.46f, h * 0.88f), CornerRadius(w * 0.1f), style = st)
            line(0.44f, 0.82f, 0.56f, 0.82f)
        }
        Icon.Camera -> {
            drawRoundRect(color, Offset(w * 0.08f, h * 0.26f), Size(w * 0.84f, h * 0.58f), CornerRadius(w * 0.1f), style = st)
            drawCircle(color, w * 0.15f, Offset(w * 0.5f, h * 0.55f), style = st)
            line(0.36f, 0.26f, 0.42f, 0.14f); line(0.42f, 0.14f, 0.58f, 0.14f); line(0.58f, 0.14f, 0.64f, 0.26f)
        }
        Icon.Record -> {
            drawCircle(color, w * 0.32f, Offset(w / 2, h / 2))
            drawCircle(color.copy(alpha = 0.4f), w * 0.44f, Offset(w / 2, h / 2), style = st)
        }
        Icon.Volume -> {
            val p = Path().apply { moveTo(w * 0.1f, h * 0.38f); lineTo(w * 0.28f, h * 0.38f); lineTo(w * 0.5f, h * 0.18f); lineTo(w * 0.5f, h * 0.82f); lineTo(w * 0.28f, h * 0.62f); lineTo(w * 0.1f, h * 0.62f); close() }
            drawPath(p, color)
            drawArc(color, -45f, 90f, false, Offset(w * 0.38f, h * 0.3f), Size(w * 0.4f, h * 0.4f), style = st)
            drawArc(color, -45f, 90f, false, Offset(w * 0.3f, h * 0.14f), Size(w * 0.64f, h * 0.72f), style = st)
        }
        Icon.Gear -> {
            drawCircle(color, w * 0.14f, Offset(w / 2, h / 2), style = st)
            for (i in 0 until 8) rotate(i * 45f) { drawLine(color, Offset(w / 2, h * 0.08f), Offset(w / 2, h * 0.22f), st.width, StrokeCap.Round) }
            drawCircle(color, w * 0.3f, Offset(w / 2, h / 2), style = st)
        }
        Icon.Prev -> { drawRect(color, Offset(w * 0.12f, h * 0.2f), Size(w * 0.1f, h * 0.6f)); drawPath(Path().apply { moveTo(w * 0.9f, h * 0.2f); lineTo(w * 0.3f, h * 0.5f); lineTo(w * 0.9f, h * 0.8f); close() }, color) }
        Icon.Next -> { drawRect(color, Offset(w * 0.78f, h * 0.2f), Size(w * 0.1f, h * 0.6f)); drawPath(Path().apply { moveTo(w * 0.1f, h * 0.2f); lineTo(w * 0.7f, h * 0.5f); lineTo(w * 0.1f, h * 0.8f); close() }, color) }
        Icon.Play -> {
            drawPath(Path().apply { moveTo(w * 0.08f, h * 0.18f); lineTo(w * 0.5f, h * 0.5f); lineTo(w * 0.08f, h * 0.82f); close() }, color)
            drawRect(color, Offset(w * 0.6f, h * 0.2f), Size(w * 0.11f, h * 0.6f)); drawRect(color, Offset(w * 0.81f, h * 0.2f), Size(w * 0.11f, h * 0.6f))
        }
        Icon.Globe -> {
            drawCircle(color, w * 0.4f, Offset(w / 2, h / 2), style = st)
            drawOval(color, Offset(w * 0.32f, h * 0.1f), Size(w * 0.36f, h * 0.8f), style = st)
            line(0.1f, 0.5f, 0.9f, 0.5f)
        }
        Icon.Equals -> { line(0.2f, 0.38f, 0.8f, 0.38f); line(0.2f, 0.62f, 0.8f, 0.62f) }
        Icon.Layout -> {
            // Four tiles with a gap, the arrangement every tiling layout descends from.
            val r = w * 0.32f
            val gap = w * 0.14f
            for ((x, y) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)) {
                drawRoundRect(
                    color, Offset(w * 0.1f + x * (r + gap), h * 0.1f + y * (r + gap)), Size(r, r),
                    CornerRadius(w * 0.05f), style = st,
                )
            }
        }
        Icon.Dock -> {
            drawRoundRect(color, Offset(w * 0.08f, h * 0.12f), Size(w * 0.84f, h * 0.76f), CornerRadius(w * 0.14f), style = st)
            drawRoundRect(color, Offset(w * 0.2f, h * 0.64f), Size(w * 0.6f, h * 0.12f), CornerRadius(w * 0.06f))
        }
        Icon.Moon -> {
            // A crescent: the outer disc with a smaller disc bitten out of its top right.
            drawPath(
                Path().apply {
                    fillType = PathFillType.EvenOdd
                    addOval(Rect(Offset(w * 0.08f, h * 0.08f), Size(w * 0.84f, h * 0.84f)))
                    addOval(Rect(Offset(w * 0.44f, h * 0.16f), Size(w * 0.4f, h * 0.4f)))
                },
                color,
            )
        }
        Icon.Search -> { drawCircle(color, w * 0.28f, Offset(w * 0.43f, h * 0.43f), style = st); line(0.64f, 0.64f, 0.88f, 0.88f) }
        Icon.Terminal -> {
            // `>_`: the shell prompt, drawn as a chevron plus a short underscore.
            line(0.18f, 0.26f, 0.44f, 0.5f); line(0.44f, 0.5f, 0.18f, 0.74f)
            line(0.54f, 0.74f, 0.82f, 0.74f)
        }
        Icon.Heart -> {
            val path = Path().apply {
                moveTo(w * 0.5f, h * 0.84f)
                cubicTo(w * 0.16f, h * 0.60f, w * 0.04f, h * 0.42f, w * 0.16f, h * 0.24f)
                cubicTo(w * 0.28f, h * 0.08f, w * 0.44f, h * 0.14f, w * 0.5f, h * 0.28f)
                cubicTo(w * 0.56f, h * 0.14f, w * 0.72f, h * 0.08f, w * 0.84f, h * 0.24f)
                cubicTo(w * 0.96f, h * 0.42f, w * 0.84f, h * 0.60f, w * 0.5f, h * 0.84f)
                close()
            }
            if (filled) drawPath(path, color) else drawPath(path, color, style = st)
        }
        Icon.Shuffle -> {
            line(0.10f, 0.28f, 0.34f, 0.28f); line(0.34f, 0.28f, 0.66f, 0.72f); line(0.66f, 0.72f, 0.90f, 0.72f)
            line(0.10f, 0.72f, 0.34f, 0.72f); line(0.34f, 0.72f, 0.66f, 0.28f); line(0.66f, 0.28f, 0.90f, 0.28f)
            line(0.78f, 0.13f, 0.92f, 0.28f); line(0.92f, 0.28f, 0.78f, 0.43f)
            line(0.78f, 0.57f, 0.92f, 0.72f); line(0.92f, 0.72f, 0.78f, 0.87f)
        }
        Icon.Close -> { line(0.20f, 0.20f, 0.80f, 0.80f); line(0.80f, 0.20f, 0.20f, 0.80f) }
    }
}

@Composable
fun Label(
    text: String, size: TextUnit = 13.sp, color: Color = C.text, weight: FontWeight = FontWeight.Normal,
    modifier: Modifier = Modifier, maxLines: Int = 1, align: TextAlign = TextAlign.Start, mono: Boolean = false,
) = BasicText(
    text, modifier,
    TextStyle(color = color, fontSize = size, fontWeight = weight, textAlign = align, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default),
    maxLines = maxLines, overflow = TextOverflow.Ellipsis,
)

/** Primary click, right-click (or long-press) as the secondary action, and middle-click as a third. */
fun Modifier.mouseClick(onSecondary: (() -> Unit)? = null, onTertiary: (() -> Unit)? = null, onClick: () -> Unit): Modifier =
    pointerInput(onClick, onSecondary, onTertiary) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            val secondary = currentEvent.buttons.isSecondaryPressed
            val tertiary = currentEvent.buttons.isTertiaryPressed
            var timedOut = false
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                ?: run { timedOut = true; null }
            when {
                tertiary && onTertiary != null -> onTertiary()
                (secondary || timedOut) && onSecondary != null -> onSecondary()
                up != null -> onClick()
            }
        }
    }

@Composable
fun HoverBox(
    modifier: Modifier = Modifier, selected: Boolean = false, radius: Dp = 0.dp,
    onSecondary: (() -> Unit)? = null, onTertiary: (() -> Unit)? = null, onHover: ((Boolean) -> Unit)? = null,
    onClick: () -> Unit, content: @Composable () -> Unit,
) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    if (onHover != null) LaunchedEffect(hovered) { onHover(hovered) }
    Box(
        modifier
            .clip(RoundedCornerShape(radius))
            .background(if (selected) C.active else if (hovered) C.hover else Color.Transparent)
            .hoverable(src)
            .mouseClick(onSecondary, onTertiary, onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
fun Pill(text: String, accent: Boolean = false, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    val bg = if (accent) C.accent else if (hovered) C.active else C.field
    Box(
        Modifier.background(bg).border(1.dp, if (accent) C.accent else C.stroke).hoverable(src).mouseClick(onClick = onClick)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick(label = text) { onClick(); true }
            }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) { Label(text, 12.sp, if (accent) C.onAccent else C.text, FontWeight.Medium, mono = true) }
}

/** The theme chooser as a desktop overlay, opened by Super+Ctrl+T or the menu. */
@Composable
fun ThemePickerContent(desk: Desk) {
    Column(Modifier.fillMaxSize().background(C.bg.copy(alpha = 0.96f)).border(2.dp, C.accent).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Theme", 15.sp, C.accent, FontWeight.SemiBold, Modifier.weight(1f), mono = true)
            Label("${Themes.all.size} Omarchy themes + Dynamic", 11.sp, C.dim, mono = true)
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            ThemePicker(C.theme.id) { id ->
                desk.applyTheme(id)
                desk.hideThemePicker()
            }
        }
    }
}

/** The theme chooser: every Omarchy theme plus Dynamic, as colour swatches. */
@Composable
fun ThemePicker(current: String, onPick: (String) -> Unit) {
    val ctx = LocalContext.current
    val sysDark = isSystemInDarkTheme()
    val themes = remember(sysDark) { Themes.pickerList(ctx) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        themes.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { th ->
                    val sel = th.id == current
                    Column(
                        Modifier.weight(1f).background(Color(th.bg))
                            .border(if (sel) 2.dp else 1.dp, if (sel) C.accent else C.stroke)
                            .mouseClick { onPick(th.id) }.padding(8.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.size(10.dp).background(Color(th.accent)))
                            Box(Modifier.size(10.dp).background(Color(th.text)))
                            Box(Modifier.size(10.dp).background(Color(th.surface)))
                        }
                        Spacer(Modifier.height(6.dp))
                        Label(th.name, 10.sp, Color(th.text), maxLines = 1, mono = true)
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
