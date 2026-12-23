package dev.omadesk.settings

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.omadesk.ui.C
import dev.omadesk.ui.Label
import dev.omadesk.ui.Pill
import dev.omadesk.ui.mouseClick
import dev.omadesk.wallpaper.WePreviewBitmap
import dev.omadesk.we.WeStore
import dev.omadesk.we.WeType
import dev.omadesk.we.WeWallpaper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Wallpaper Engine library area inside the Look card: local-only import (file, folder, scene
 * assets), preview cards, selection and removal, plus the optional Steam Workshop sync section
 * in SteamUi.kt. Local import works offline without Steam.
 */
@Composable
fun WeWallpaperSection(
    ctx: Context,
    items: List<WeWallpaper>,
    selectedId: String,
    assetsPresent: Boolean,
    status: String,
    busy: Boolean,
    liveWallpaper: Boolean,
    onSelect: (WeWallpaper) -> Unit,
    onRemove: (String) -> Unit,
    onImportFile: () -> Unit,
    onImportFolder: () -> Unit,
    onImportAssets: () -> Unit,
) {
    SubSection("Wallpaper Engine")
    Label(
        "Import wallpapers you downloaded in Wallpaper Engine on PC (Workshop folder, ZIP or mobile .mpkg export) — " +
            "local import works offline without Steam. Or use the optional Steam Workshop sign-in below to fetch your " +
            "own subscriptions into this library. The desktop follows the Live wallpaper toggle. The phone plays video " +
            "and compatible scenes; web wallpapers and scenes the engine cannot render use their preview image.",
        13.sp, C.dim, maxLines = 8,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Import file…") { if (!busy) onImportFile() }
        Pill("Import folder…") { if (!busy) onImportFolder() }
    }
    Label("Import file… takes a ZIP, .mpkg or project folder archive; Import folder… takes one extracted wallpaper folder.", 12.sp, C.dim, maxLines = 3)

    val shownStatus = when {
        status.isNotBlank() -> status
        busy -> "Working…"
        else -> ""
    }
    if (shownStatus.isNotEmpty()) Label(shownStatus, 13.sp, C.accent, maxLines = 4)

    if (items.isEmpty()) {
        Label("No imported Wallpaper Engine wallpapers yet.", 12.sp, C.dim, mono = true, maxLines = 2)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { item ->
                        WeLibraryCard(
                            ctx = ctx,
                            item = item,
                            selected = item.id == selectedId,
                            busy = busy,
                            modifier = Modifier.weight(1f),
                            onSelect = { onSelect(item) },
                            onRemove = { onRemove(item.id) },
                        )
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }

    val active = items.firstOrNull { it.id == selectedId }
    if (selectedId.isNotBlank()) {
        if (active == null) {
            Label(
                "The selected Wallpaper Engine wallpaper is not in the library. Choose another wallpaper above.",
                12.sp, C.accent, maxLines = 3,
            )
        } else {
            Label(active.title, 14.sp, C.text, FontWeight.Medium, mono = true, maxLines = 2)
            Label(weSupportNote(active), 13.sp, C.dim, maxLines = 4)
            if (!liveWallpaper) {
                Label(
                    "Desktop motion is off: the preview image is shown. Turn on Live wallpaper to animate it.",
                    12.sp, C.dim, maxLines = 3,
                )
            }
        }
    }

    Label(
        if (assetsPresent) "Scene assets: imported" else "Scene assets: not imported",
        12.sp, C.dim, mono = true, maxLines = 1,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Import WE assets folder…") { if (!busy) onImportAssets() }
    }
    Label(
        "Many scene wallpapers need Wallpaper Engine's shared assets folder (shaders, materials, fonts). " +
            "Pick that folder from your PC's Wallpaper Engine install; copying can take a minute and uses extra storage.",
        12.sp, C.dim, maxLines = 4,
    )

    SteamSyncSection()
}

@Composable
private fun WeLibraryCard(
    ctx: Context,
    item: WeWallpaper,
    selected: Boolean,
    busy: Boolean,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val supported = item.type == WeType.VIDEO || item.type == WeType.WEB || item.type == WeType.SCENE
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(
            Modifier.fillMaxWidth().background(C.field)
                .border(if (selected) 2.dp else 1.dp, if (selected) C.accent else C.stroke)
                .semantics {
                    contentDescription = if (supported) {
                        "${item.title}, ${item.type.label} Wallpaper Engine wallpaper"
                    } else {
                        "${item.title}, ${item.type.label}, unsupported Wallpaper Engine wallpaper"
                    }
                    role = Role.RadioButton
                    this.selected = selected
                    if (supported) {
                        onClick(label = "Choose ${item.title}") { onSelect(); true }
                    }
                }
                .mouseClick { if (supported) onSelect() },
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(2.25f)) {
                WePreviewImage(ctx, item)
                Box(
                    Modifier.align(Alignment.TopStart).padding(6.dp)
                        .background(C.bg.copy(alpha = 0.82f))
                        .border(1.dp, C.stroke)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                ) {
                    Label(item.type.label.uppercase(), 10.sp, C.text, FontWeight.Bold, mono = true)
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Label(item.title, 13.sp, C.text, if (selected) FontWeight.Medium else FontWeight.Normal, mono = true, maxLines = 1)
                Label(
                    if (supported) "${item.type.label} · ${item.origin}" else "${item.type.label} · unsupported",
                    11.sp, C.dim, mono = true, maxLines = 1,
                )
            }
        }
        if (selected) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(if (busy) "Remove…" else "Remove") { if (!busy) onRemove() }
            }
        }
    }
}

@Composable
private fun WePreviewImage(ctx: Context, item: WeWallpaper) {
    val preview by produceState<ImageBitmap?>(null, ctx, item.id, item.preview) {
        value = withContext(Dispatchers.IO) {
            val rel = item.preview ?: return@withContext null
            try {
                val base = WeStore.dirOf(ctx, item.id) ?: return@withContext null
                val canonicalBase = base.canonicalFile
                val file = File(canonicalBase, rel).canonicalFile
                if (!file.path.startsWith(canonicalBase.path + File.separator)) return@withContext null
                WePreviewBitmap.load(file, 480, 200)?.asImageBitmap()
            } catch (_: Throwable) {
                null
            }
        }
    }
    val bitmap = preview
    if (bitmap != null) {
        Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    } else {
        Box(Modifier.fillMaxSize().background(C.code), contentAlignment = Alignment.Center) {
            Label(item.type.label.uppercase(), 12.sp, C.dim, FontWeight.Bold, mono = true)
        }
    }
}

private fun weSupportNote(item: WeWallpaper): String = when (item.type) {
    WeType.VIDEO -> "Video wallpaper: plays muted and loops. On the desktop it pauses when windows cover it, the monitor sleeps or Reduce motion is on."
    WeType.WEB -> "Web wallpaper: runs sandboxed from its local files on the desktop. The phone wallpaper shows its preview image."
    WeType.SCENE -> "Scene wallpaper: rendered on-device by the built-in scene engine (imported assets cover shared shaders/materials). If a scene is unsupported it shows its preview image."
    WeType.APPLICATION, WeType.UNKNOWN -> "Unsupported Wallpaper Engine type."
}
