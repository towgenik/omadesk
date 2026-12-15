package dev.omadesk.ui

import dev.omadesk.wm.*

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.omadesk.Notif
import dev.omadesk.Notifs
import dev.omadesk.config.Apps
import dev.omadesk.wm.Desk

@Composable
fun ToastContent(text: String) {
    Box(Modifier.background(C.bg.copy(alpha = 0.96f)).border(2.dp, C.accent).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Label(text, 12.sp, C.text, FontWeight.Medium, mono = true)
    }
}

/**
 * One OSD line: the state change in words plus a single indicator - a badge (workspace number), an
 * icon, a level bar, or an accent dot for changes that have no picture of their own. [action] adds a
 * button (and makes the OSD's window take clicks) for hints that can be settled on the spot.
 */
data class Osd(
    val text: String,
    val icon: Icon? = null,
    val badge: String? = null,
    val level: Float? = null,
    val tint: Color = C.accent,
    val action: String? = null,
)

@Composable
fun OsdContent(osd: Osd?, onAction: () -> Unit = {}) {
    if (osd == null) return
    Row(
        Modifier.background(C.bg.copy(alpha = 0.96f)).border(2.dp, C.accent).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val badge = osd.badge
        val icon = osd.icon
        val level = osd.level
        when {
            badge != null -> Box(
                Modifier.size(24.dp).background(osd.tint),
                contentAlignment = Alignment.Center,
            ) { Label(badge, 13.sp, C.onAccent, FontWeight.Bold, mono = true) }
            icon != null -> Glyph(icon, osd.tint, 18.dp)
            level != null -> LevelBar(level)
            else -> Box(Modifier.size(8.dp).background(osd.tint))
        }
        Spacer(Modifier.width(10.dp))
        Label(osd.text, 12.sp, C.text, FontWeight.Medium, mono = true)
        osd.action?.let {
            Spacer(Modifier.width(12.dp))
            Box(
                Modifier.background(C.accent).mouseClick { onAction() }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) { Label(it, 11.sp, C.onAccent, FontWeight.Bold, mono = true) }
        }
    }
}

/** A small bar for values that move in steps: interface size now, media volume if the desk ever gets it. */
@Composable
private fun LevelBar(level: Float) {
    Box(Modifier.width(40.dp).height(5.dp).clip(RoundedCornerShape(3.dp)).background(C.stroke)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(level.coerceIn(0f, 1f)).background(C.accent))
    }
}

@Composable
fun TipContent(text: String, preview: ImageBitmap? = null) {
    Appear {
        Column(Modifier.background(C.tip).border(1.dp, C.accent).padding(if (preview != null) 6.dp else 0.dp)) {
            if (preview != null) {
                Image(
                    preview, null, Modifier.size(240.dp, 140.dp).background(Color.Black),
                    contentScale = ContentScale.Fit,
                )
                Spacer(Modifier.height(6.dp))
                Label(text, 11.sp, C.text, FontWeight.Medium, Modifier.padding(horizontal = 4.dp, vertical = 2.dp), mono = true)
            } else {
                Label(text, 11.sp, C.text, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), mono = true)
            }
        }
    }
}

@Composable
fun NotifToastContent(desk: Desk) {
    val n = desk.toastNotif ?: return
    key(n.key, n.time) {
        Appear(TransformOrigin(1f, 0f)) {
            Box(Modifier.fillMaxWidth().background(C.bg.copy(alpha = 0.96f)).border(2.dp, C.accent)) {
                NotifRow(desk, n, Modifier.padding(4.dp), big = true)
            }
        }
    }
}

@Composable
internal fun NotifRow(desk: Desk, n: Notif, modifier: Modifier = Modifier, big: Boolean = false) {
    val app = Apps.get(desk.ctx, n.pkg)
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (hovered) C.hover else Color.Transparent)
            .hoverable(src).mouseClick(onSecondary = { Notifs.dismiss(n); desk.dismissNotifToast() }) { desk.openNotification(n) }
            .padding(horizontal = 12.dp, vertical = if (big) 12.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (app != null) Image(app.icon, null, Modifier.size(if (big) 34.dp else 26.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(n.title.ifEmpty { app?.label ?: n.pkg }, 13.sp, C.text, FontWeight.Medium, Modifier.weight(1f))
                if (big) Label(app?.label ?: "", 11.sp, C.dim)
            }
            if (n.text.isNotEmpty()) Label(n.text, 12.sp, C.dim, maxLines = if (big) 3 else 1)
        }
    }
}

/** Incoming-call banner at the top of the monitor, with the notification's own answer/decline buttons. */
@Composable
fun CallBannerContent(desk: Desk) {
    val n = desk.callNotif ?: return
    val app = Apps.get(desk.ctx, n.pkg)
    val shape = RoundedCornerShape(0.dp)
    key(n.key) {
        Appear(TransformOrigin(0.5f, 0f)) {
            Row(
                Modifier.width(440.dp).clip(shape).background(C.bg.copy(alpha = 0.96f)).border(2.dp, C.accent, shape)
                    .then(if (n.actions.isEmpty()) Modifier.mouseClick { desk.openCall(n) } else Modifier)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (app != null) Image(app.icon, null, Modifier.size(36.dp)) else Glyph(Icon.Phone, C.accent, 22.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Label(n.title.ifEmpty { app?.label ?: n.pkg }, 14.sp, C.text, FontWeight.Medium)
                    if (n.text.isNotEmpty()) Label(n.text, 12.sp, C.dim, maxLines = 2)
                }
                if (n.actions.isNotEmpty()) {
                    Spacer(Modifier.width(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        n.actions.forEach { a -> CallAction(a) { desk.callAction(a) } }
                    }
                }
            }
        }
    }
}

/** One of the call notification's actions: answer reads as the accent, decline and hang up as danger. */
@Composable
private fun CallAction(action: Notif.Action, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val hovered by src.collectIsHoveredAsState()
    val t = action.title.lowercase()
    val fg = when {
        t.contains("answer") || t.contains("accept") -> C.accent
        t.contains("decline") || t.contains("reject") || t.contains("end") || t.contains("hang") -> C.danger
        else -> C.text
    }
    Box(
        Modifier.clip(RoundedCornerShape(10.dp)).background(if (hovered) C.active else C.field)
            .hoverable(src).mouseClick(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
    ) { Label(action.title, 12.sp, fg, FontWeight.Medium) }
}
