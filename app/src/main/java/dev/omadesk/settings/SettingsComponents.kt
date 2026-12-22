package dev.omadesk.settings

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.omadesk.ui.C
import dev.omadesk.ui.Label
import dev.omadesk.ui.Pill
import dev.omadesk.ui.mouseClick
import kotlin.math.roundToInt

@Composable
fun Card(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Label(title.uppercase(), 11.sp, C.accent, FontWeight.Bold, mono = true)
            Box(Modifier.weight(1f).height(1.dp).background(C.stroke))
        }
        content()
    }
}

@Composable
fun Field(value: String, hint: String, modifier: Modifier, onChange: (String) -> Unit) {
    Box(modifier.background(C.code).border(1.dp, C.stroke).padding(horizontal = 10.dp, vertical = 9.dp)) {
        if (value.isEmpty()) Label(hint, 13.sp, C.dim, mono = true)
        BasicTextField(
            value, onChange, Modifier.fillMaxWidth(), singleLine = true,
            textStyle = TextStyle(color = C.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
            cursorBrush = SolidColor(C.accent), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
}

@Composable
fun StatusRow(title: String, value: String, ok: Boolean, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(if (ok) C.ok else C.dim))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Label(title, 14.sp, C.text, mono = true)
            Label(value, 12.sp, C.dim, mono = true)
        }
        action?.invoke()
    }
}

@Composable
fun SubSection(title: String) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Label(title.uppercase(), 11.sp, C.dim, FontWeight.Bold, mono = true)
        Box(Modifier.weight(1f).height(1.dp).background(C.stroke))
    }
}

@Composable
fun SliderRow(
    title: String,
    value: Int,
    range: IntRange,
    default: Int,
    unit: String = "%",
    step: Int = 5,
    onChange: (Int) -> Unit,
) {
    val latestOnChange by rememberUpdatedState(onChange)
    val fraction = ((value - range.first).toFloat() / (range.last - range.first).coerceAtLeast(1)).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Label(title, 14.sp, C.text, mono = true, modifier = Modifier.weight(1f))
            Label("$value$unit", 13.sp, C.accent, FontWeight.Bold, mono = true)
            Pill("−") { onChange((value - step).coerceIn(range)) }
            Pill("+") { onChange((value + step).coerceIn(range)) }
            if (value != default) Pill("Reset") { onChange(default) }
        }
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .height(30.dp)
                .pointerInput(range) {
                    val widthPx = size.width.toFloat().coerceAtLeast(1f)
                    detectTapGestures { offset ->
                        val f = (offset.x / widthPx).coerceIn(0f, 1f)
                        latestOnChange((range.first + f * (range.last - range.first)).roundToInt().coerceIn(range))
                    }
                }
                .pointerInput(range) {
                    val widthPx = size.width.toFloat().coerceAtLeast(1f)
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            val f = (offset.x / widthPx).coerceIn(0f, 1f)
                            latestOnChange((range.first + f * (range.last - range.first)).roundToInt().coerceIn(range))
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val f = (change.position.x / widthPx).coerceIn(0f, 1f)
                            latestOnChange((range.first + f * (range.last - range.first)).roundToInt().coerceIn(range))
                        },
                    )
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.fillMaxWidth().height(6.dp).background(C.field))
            Box(Modifier.fillMaxWidth(fraction).height(6.dp).background(C.accent))
            val thumbX = (maxWidth - 10.dp) * fraction
            Box(Modifier.offset(x = thumbX).size(10.dp, 18.dp).background(C.bg).border(2.dp, C.accent))
        }
    }
}

@Composable
fun Toggle(title: String, detail: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().mouseClick { onChange(!value) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Label(title, 14.sp, C.text, FontWeight.Medium, mono = true)
            Label(detail, 12.sp, C.dim, maxLines = 3)
        }
        Spacer(Modifier.width(12.dp))
        val knob by animateDpAsState(if (value) 21.dp else 3.dp, label = "knob")
        Box(
            Modifier.size(40.dp, 22.dp)
                .background(if (value) C.accent else C.code)
                .border(1.dp, if (value) C.accent else C.stroke),
        ) {
            Box(Modifier.offset(x = knob, y = 3.dp).size(16.dp).background(if (value) C.onAccent else C.text))
        }
    }
}

@Composable
fun Code(text: String) {
    SelectionContainer {
        BasicText(
            text,
            Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(10.dp),
            TextStyle(color = C.text, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
        )
    }
}

@Composable
fun Shortcut(keys: String, what: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.widthIn(min = 152.dp)) {
            Box(Modifier.background(C.code).border(1.dp, C.stroke).padding(horizontal = 7.dp, vertical = 3.dp)) {
                Label(keys, 12.sp, C.text, FontWeight.Medium, mono = true)
            }
        }
        Spacer(Modifier.width(10.dp))
        Label(what, 13.sp, C.dim, maxLines = 2)
    }
}

@Composable
fun NumberedStep(num: String, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(20.dp).background(C.field).border(1.dp, C.stroke),
            contentAlignment = Alignment.Center,
        ) {
            Label(num, 11.sp, C.accent, FontWeight.Bold, mono = true)
        }
        Spacer(Modifier.width(10.dp))
        Label(text, 13.sp, C.text, maxLines = 5)
    }
}

@Composable
fun GuideTitle(title: String, body: String) {
    Label(title, 22.sp, C.text, FontWeight.Bold, mono = true, maxLines = 2)
    Label(body, 14.sp, C.dim, maxLines = 8)
}

@Composable
fun GuideCard(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@Composable
fun GuideStatus(ok: Boolean, yes: String, no: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(20.dp).background(if (ok) C.ok else C.field).border(1.dp, if (ok) C.ok else C.stroke),
            contentAlignment = Alignment.Center,
        ) {
            if (ok) Canvas(Modifier.size(11.dp)) {
                val w = size.width
                val h = size.height
                val st = 2.dp.toPx()
                drawLine(Color.Black, Offset(0f, h * 0.55f), Offset(w * 0.38f, h * 0.9f), st, StrokeCap.Round)
                drawLine(Color.Black, Offset(w * 0.38f, h * 0.9f), Offset(w, h * 0.1f), st, StrokeCap.Round)
            }
        }
        Spacer(Modifier.width(10.dp))
        Label(if (ok) yes else no, 14.sp, if (ok) C.text else C.dim, if (ok) FontWeight.Medium else FontWeight.Normal, mono = true, maxLines = 2)
    }
}

@Composable
fun Bullet(text: String) {
    Row {
        Box(Modifier.padding(top = 7.dp).size(5.dp).background(C.dim))
        Spacer(Modifier.width(10.dp))
        Label(text, 13.sp, C.text, maxLines = 6)
    }
}
