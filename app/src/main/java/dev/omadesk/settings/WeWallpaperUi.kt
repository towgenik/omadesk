package dev.omadesk.settings

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.omadesk.ui.C
import dev.omadesk.ui.Glyph
import dev.omadesk.ui.Icon
import dev.omadesk.ui.Label
import dev.omadesk.ui.Pill
import dev.omadesk.wallpaper.WePreviewBitmap
import dev.omadesk.we.WeLibrary
import dev.omadesk.we.WeLibraryFilter
import dev.omadesk.we.WeLibrarySort
import dev.omadesk.we.WeStore
import dev.omadesk.we.WeType
import dev.omadesk.we.WeWallpaper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

private const val MAX_VISIBLE_CARDS = 24
private const val NEW_BADGE_MS = 7L * 24L * 60L * 60L * 1000L

/**
 * Video-only Wallpaper Engine library inside the Look card: searchable, filterable, sortable,
 * thumbnail cards with favourites and Shuffle, plus optional Steam Workshop sync below.
 * Local import works offline without Steam; videos and GIFs are the only supported kinds.
 */
@Composable
fun WeWallpaperSection(
    ctx: Context,
    items: List<WeWallpaper>,
    selectedId: String,
    legacyCount: Int,
    status: String,
    busy: Boolean,
    liveWallpaper: Boolean,
    onSelect: (WeWallpaper) -> Unit,
    onRemove: (String) -> Unit,
    onFavorite: (WeWallpaper) -> Unit,
    onImportFile: () -> Unit,
    onImportFolder: () -> Unit,
    onCleanupLegacy: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filterName by rememberSaveable { mutableStateOf(WeLibraryFilter.ALL.name) }
    var sortName by rememberSaveable { mutableStateOf(WeLibrarySort.RECENT.name) }
    var visibleLimit by rememberSaveable { mutableStateOf(MAX_VISIBLE_CARDS) }
    var confirmRemoveId by remember { mutableStateOf<String?>(null) }
    var confirmLegacy by remember { mutableStateOf(false) }
    var shuffleNote by remember { mutableStateOf("") }

    val filter = WeLibraryFilter.entries.firstOrNull { it.name == filterName } ?: WeLibraryFilter.ALL
    val sort = WeLibrarySort.entries.firstOrNull { it.name == sortName } ?: WeLibrarySort.RECENT
    val filtered = remember(items, query, filter, sort) { WeLibrary.apply(items, query, filter, sort) }
    val counts = remember(items, query) { WeLibrary.counts(items, query) }
    val favoriteCount = remember(items) { items.count { it.favorite } }
    val totalBytes = remember(items) { items.sumOf { it.bytes.coerceAtLeast(0L) } }
    val selectedFromLibrary = items.firstOrNull { it.id == selectedId }
    // Only suggest the first card when browsing the unfiltered library; during a search/filter
    // keep the user's selected wallpaper (or show no hero) instead of swapping previews per key.
    val hero = selectedFromLibrary
        ?: if (query.isBlank() && filter == WeLibraryFilter.ALL) filtered.firstOrNull() else null
    val heroIsInUse = selectedFromLibrary != null
    val heroHiddenByFilter = heroIsInUse && filtered.none { it.id == selectedFromLibrary?.id }
    val visible = filtered.take(visibleLimit)
    val shufflePool = filtered

    LaunchedEffect(confirmRemoveId) {
        val id = confirmRemoveId ?: return@LaunchedEffect
        delay(8000)
        if (confirmRemoveId == id) confirmRemoveId = null
    }
    LaunchedEffect(confirmLegacy) {
        if (!confirmLegacy) return@LaunchedEffect
        delay(8000)
        confirmLegacy = false
    }

    SubSection("Wallpapers")
    val summary = buildString {
        append(items.size).append(if (items.size == 1) " wallpaper" else " wallpapers")
        append(" · ").append(WeLibrary.formatBytes(totalBytes))
        append(" · ").append(favoriteCount).append(if (favoriteCount == 1) " favourite" else " favourites")
    }
    Label(summary, 12.sp, C.dim, mono = true, maxLines = 2)
    val shownStatus = when {
        status.isNotBlank() -> status
        busy -> "Working…"
        else -> ""
    }
    if (shownStatus.isNotBlank()) {
        Label(shownStatus, 13.sp, C.accent, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 4)
    }
    if (legacyCount > 0) {
        val legacyNoun = if (legacyCount == 1) "wallpaper" else "wallpapers"
        Row(
            Modifier.fillMaxWidth().background(C.code).border(1.dp, C.stroke).padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Label(
                if (confirmLegacy) {
                    "$legacyCount older scene/web $legacyNoun will be permanently removed from this device."
                } else {
                    "$legacyCount older scene/web $legacyNoun hidden — only video and GIF wallpapers are supported now."
                },
                12.sp, C.dim,
                modifier = Modifier.weight(1f).semantics { if (confirmLegacy) liveRegion = LiveRegionMode.Polite },
                maxLines = 3,
            )
            WeSmallButton(
                if (confirmLegacy) "Confirm" else "Remove",
                enabled = !busy,
                danger = true,
                description = if (confirmLegacy) {
                    "Tap again to remove $legacyCount older scene/web $legacyNoun"
                } else {
                    "Remove $legacyCount older scene/web $legacyNoun from library"
                },
                onClick = {
                    if (confirmLegacy) {
                        confirmLegacy = false
                        onCleanupLegacy()
                    } else {
                        confirmRemoveId = null
                        confirmLegacy = true
                    }
                },
            )
        }
    }

    if (items.isEmpty()) {
        Column(
            Modifier.fillMaxWidth().background(C.field).border(1.dp, C.stroke).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(40.dp).background(C.code).border(1.dp, C.stroke),
                contentAlignment = Alignment.Center,
            ) { Glyph(Icon.Play, C.accent, 20.dp) }
            Label("No wallpapers yet", 15.sp, C.text, FontWeight.Medium, mono = true, maxLines = 1)
            Label(
                "Import a video or GIF, or a Wallpaper Engine video project (.zip, .mpkg or folder). " +
                    "Videos play muted and loop; GIFs animate.",
                13.sp, C.dim, align = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 4,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WeButton("Import file…", enabled = !busy, accent = true, modifier = Modifier.weight(1f), onClick = onImportFile)
                WeButton("Import folder…", enabled = !busy, modifier = Modifier.weight(1f), onClick = onImportFolder)
            }
            Label("A video or GIF file, a video ZIP/.mpkg, or one Wallpaper Engine folder. Nothing is uploaded.", 11.sp, C.dim, align = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 3)
        }
    } else {
        if (hero != null) {
            WeHeroSpotlight(
                ctx = ctx,
                item = hero,
                inUse = heroIsInUse,
                suggested = !heroIsInUse,
                hiddenByFilter = heroHiddenByFilter,
                liveWallpaper = liveWallpaper,
                busy = busy,
                confirmRemove = confirmRemoveId == hero.id,
                shuffleNote = shuffleNote,
                canShuffle = !busy && shufflePool.size >= 2,
                onUse = { confirmRemoveId = null; confirmLegacy = false; if (!heroIsInUse) onSelect(hero) },
                onFavorite = { confirmRemoveId = null; confirmLegacy = false; onFavorite(hero) },
                onShuffle = {
                    confirmRemoveId = null
                    confirmLegacy = false
                    if (!busy && shufflePool.size >= 2) {
                        val pick = WeLibrary.randomPick(shufflePool, hero.id)
                        if (pick != null) {
                            shuffleNote = "Shuffled to ${pick.title}"
                            onSelect(pick)
                        }
                    }
                },
                onRemove = {
                    if (confirmRemoveId == hero.id) {
                        confirmRemoveId = null
                        onRemove(hero.id)
                    } else {
                        confirmRemoveId = hero.id
                        confirmLegacy = false
                        shuffleNote = ""
                    }
                },
            )
        }

        WeSearchField(
            query,
            onQueryChange = {
                query = it
                visibleLimit = MAX_VISIBLE_CARDS
                confirmRemoveId = null
                confirmLegacy = false
                shuffleNote = ""
            },
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (rowFilters in WeLibraryFilter.entries.chunked(3)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (f in rowFilters) {
                        val selected = f == filter
                        WeFilterChip(f.label, counts[f] ?: 0, selected, Modifier.weight(1f)) {
                            filterName = f.name
                            visibleLimit = MAX_VISIBLE_CARDS
                            confirmRemoveId = null
                            confirmLegacy = false
                            shuffleNote = ""
                        }
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val countText = if (query.isNotBlank() || filter != WeLibraryFilter.ALL) {
                "${filtered.size} of ${items.size}"
            } else {
                "${items.size} total"
            }
            Label(countText, 12.sp, C.dim, mono = true, modifier = Modifier.weight(1f), maxLines = 1)
            Row(Modifier.background(C.field).border(1.dp, C.stroke)) {
                for (s in WeLibrarySort.entries) {
                    val selected = s == sort
                    val label = when (s) {
                        WeLibrarySort.RECENT -> "Recent"
                        WeLibrarySort.TITLE -> "A–Z"
                        WeLibrarySort.SIZE -> "Size"
                    }
                    Box(
                        Modifier.heightIn(min = 40.dp)
                            .background(if (selected) C.active else Color.Transparent)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.RadioButton,
                            ) {
                                sortName = s.name
                                visibleLimit = MAX_VISIBLE_CARDS
                                confirmRemoveId = null
                                confirmLegacy = false
                                shuffleNote = ""
                            }
                            .semantics {
                                contentDescription = "Sort by $label"
                                role = Role.RadioButton
                                this.selected = selected
                            }
                            .padding(horizontal = 9.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) { Label(label, 11.sp, if (selected) C.text else C.text.copy(alpha = 0.72f), FontWeight.Medium, mono = true, maxLines = 1) }
                }
            }
        }

        if (filtered.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().background(C.field).border(1.dp, C.stroke).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Label(
                    if (query.isNotBlank()) "No wallpapers match “$query”" else "Nothing in ${filter.label}",
                    14.sp, C.text, FontWeight.Medium, mono = true, maxLines = 2,
                )
                Label(
                    when {
                        query.isNotBlank() -> "Try a shorter search or clear the filters."
                        filter == WeLibraryFilter.FAVOURITES -> "Tap a heart on any wallpaper to add it to favourites."
                        else -> "Choose another filter or import a new video/GIF."
                    },
                    12.sp, C.dim, align = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2,
                )
                if (query.isNotBlank() || filter != WeLibraryFilter.ALL) {
                    WeButton(
                        "Clear search & filters",
                        modifier = Modifier.padding(top = 4.dp),
                        onClick = {
                            query = ""
                            filterName = WeLibraryFilter.ALL.name
                            visibleLimit = MAX_VISIBLE_CARDS
                            confirmRemoveId = null
                            confirmLegacy = false
                            shuffleNote = ""
                        },
                    )
                }
            }
        } else {
            val now = remember(items) { System.currentTimeMillis() }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                visible.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { item ->
                            key(item.id) {
                                WeLibraryCard(
                                    ctx = ctx,
                                    item = item,
                                    inUse = item.id == selectedId,
                                    isNew = item.importedAt > 0L && now - item.importedAt in 0..NEW_BADGE_MS,
                                    busy = busy,
                                    removeArmed = confirmRemoveId == item.id,
                                    modifier = Modifier.weight(1f),
                                    onSelect = {
                                        if (!busy) {
                                            confirmRemoveId = null
                                            confirmLegacy = false
                                            shuffleNote = ""
                                            onSelect(item)
                                        }
                                    },
                                    onFavorite = {
                                        if (!busy) {
                                            confirmRemoveId = null
                                            confirmLegacy = false
                                            shuffleNote = ""
                                            onFavorite(item)
                                        }
                                    },
                                    onRemoveClick = {
                                        if (!busy) {
                                            confirmLegacy = false
                                            shuffleNote = ""
                                            confirmRemoveId = if (confirmRemoveId == item.id) null else item.id
                                        }
                                    },
                                    onConfirmRemove = {
                                        if (!busy) {
                                            confirmRemoveId = null
                                            onRemove(item.id)
                                        }
                                    },
                                    onCancelRemove = { confirmRemoveId = null },
                                )
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            if (filtered.size > visibleLimit) {
                val remaining = filtered.size - visibleLimit
                WeButton(
                    if (remaining <= MAX_VISIBLE_CARDS) "Show remaining $remaining (${filtered.size} total)"
                    else "Show ${MAX_VISIBLE_CARDS} more (${filtered.size - visibleLimit} left)",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { visibleLimit += MAX_VISIBLE_CARDS },
                )
            }
        }
    }

    if (items.isNotEmpty()) {
        SubSection("Add wallpapers")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WeButton("Import file…", enabled = !busy, modifier = Modifier.weight(1f), onClick = onImportFile)
            WeButton("Import folder…", enabled = !busy, modifier = Modifier.weight(1f), onClick = onImportFolder)
        }
        Label(
            "A video or GIF file, a video ZIP/.mpkg, or one Wallpaper Engine folder. Nothing is uploaded.",
            12.sp, C.dim, maxLines = 2,
        )
    }

    SteamSyncSection()
}

@Composable
private fun WeHeroSpotlight(
    ctx: Context,
    item: WeWallpaper,
    inUse: Boolean,
    suggested: Boolean,
    hiddenByFilter: Boolean,
    liveWallpaper: Boolean,
    busy: Boolean,
    confirmRemove: Boolean,
    shuffleNote: String,
    canShuffle: Boolean,
    onUse: () -> Unit,
    onFavorite: () -> Unit,
    onShuffle: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().background(C.card).border(1.dp, C.stroke)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2.4f).background(C.preview)) {
            WePreviewImage(ctx, item, 960, 400)
            Box(
                Modifier.align(Alignment.TopStart).padding(8.dp).background(C.bg.copy(alpha = 0.88f))
                    .border(1.dp, C.stroke).padding(horizontal = 6.dp, vertical = 2.dp),
            ) { Label(item.type.label.uppercase(), 10.sp, C.text, FontWeight.Bold, mono = true) }
            Box(
                Modifier.align(Alignment.TopEnd).padding(8.dp).background(C.bg.copy(alpha = 0.88f))
                    .border(1.dp, C.stroke).padding(horizontal = 6.dp, vertical = 2.dp),
            ) { Label(sourceShort(item), 10.sp, C.dim, FontWeight.Bold, mono = true) }
            val stateText = when {
                hiddenByFilter -> "HIDDEN BY FILTER"
                inUse -> "IN USE"
                suggested -> "SUGGESTED"
                else -> ""
            }
            if (stateText.isNotEmpty()) {
                Box(
                    Modifier.align(Alignment.BottomStart).padding(8.dp)
                        .background(if (inUse || hiddenByFilter) C.accent else C.bg.copy(alpha = 0.88f))
                        .border(1.dp, if (inUse || hiddenByFilter) C.accent else C.stroke)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Label(
                        stateText, 9.sp,
                        if (inUse || hiddenByFilter) C.onAccent else C.text,
                        FontWeight.Bold, mono = true,
                    )
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Label(item.title, 16.sp, C.text, FontWeight.Medium, mono = true, maxLines = 2)
            Label(heroMeta(item), 11.sp, C.dim, mono = true, maxLines = 2)
            val detail = item.description.trim().ifEmpty { item.tags.take(3).joinToString(" · ") }
            if (detail.isNotEmpty()) Label(detail, 12.sp, C.dim, maxLines = 3)
            if (item.tags.isNotEmpty() && item.description.isNotBlank()) {
                Label(item.tags.take(6).joinToString(" · "), 11.sp, C.accent, mono = true, maxLines = 2)
            }
            if (!liveWallpaper) {
                Label(
                    "Motion is off — showing a still preview. Turn on Live wallpaper above to animate.",
                    12.sp, C.accent, maxLines = 2,
                )
            }
            if (shuffleNote.isNotBlank()) {
                Label(shuffleNote, 12.sp, C.accent, mono = true, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 2)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (inUse || hiddenByFilter) {
                    Box(
                        Modifier.weight(1f).heightIn(min = 40.dp).background(C.field).border(1.dp, C.stroke)
                            .semantics { disabled() }.padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) { Label(if (hiddenByFilter) "In use · hidden by filter" else "✓ In use", 12.sp, C.dim, FontWeight.Medium, mono = true, maxLines = 1) }
                } else {
                    WeButton("Use wallpaper", enabled = !busy, accent = true, modifier = Modifier.weight(1f), onClick = onUse)
                }
                Box(
                    Modifier.size(40.dp).background(C.field)
                        .border(1.dp, if (item.favorite) C.accent else C.stroke)
                        .clickable(
                            enabled = !busy,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onFavorite,
                        )
                        .semantics {
                            contentDescription = if (item.favorite) "Remove ${item.title} from favourites" else "Add ${item.title} to favourites"
                            if (busy) disabled()
                        },
                    contentAlignment = Alignment.Center,
                ) { Glyph(Icon.Heart, if (busy) C.dim else if (item.favorite) C.accent else C.text, 18.dp, filled = item.favorite) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.weight(1f).heightIn(min = 40.dp)
                        .border(1.dp, if (canShuffle) C.stroke else C.stroke.copy(alpha = 0.5f))
                        .clickable(
                            enabled = canShuffle,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onShuffle,
                        )
                        .semantics {
                            contentDescription = "Shuffle within current filter"
                            if (!canShuffle) disabled()
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Glyph(Icon.Shuffle, if (canShuffle) C.text else C.dim, 18.dp)
                        Label("Shuffle", 12.sp, if (canShuffle) C.text else C.dim, FontWeight.Medium, mono = true, maxLines = 1)
                    }
                }
                Box(
                    Modifier.heightIn(min = 40.dp)
                        .background(if (confirmRemove) C.danger.copy(alpha = 0.12f) else Color.Transparent)
                        .border(1.dp, C.danger)
                        .clickable(
                            enabled = !busy,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onRemove,
                        )
                        .semantics {
                            contentDescription = if (confirmRemove) "Tap again to remove ${item.title}" else "Remove ${item.title} from library"
                            if (confirmRemove) liveRegion = LiveRegionMode.Polite
                            if (busy) disabled()
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Label(
                        if (confirmRemove) "Tap again" else "Remove",
                        12.sp, if (busy) C.dim else C.danger, FontWeight.Medium, mono = true, maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun WeSearchField(value: String, onQueryChange: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    Box(
        Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .background(C.code)
            .border(1.dp, if (focused) C.accent else C.stroke)
            .padding(horizontal = 10.dp, vertical = 2.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Glyph(Icon.Search, if (focused) C.accent else C.dim, 18.dp)
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Label("Search wallpapers, tags, source…", 13.sp, C.dim, mono = true, modifier = Modifier.clearAndSetSemantics {}, maxLines = 1)
                }
                BasicTextField(
                    value = value,
                    onValueChange = onQueryChange,
                    modifier = Modifier.fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused }
                        .onPreviewKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.Escape && value.isNotEmpty()) {
                                onQueryChange("")
                                true
                            } else false
                        }
                        .semantics { contentDescription = "Search wallpapers" },
                    singleLine = true,
                    textStyle = TextStyle(color = C.text, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(C.accent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                )
            }
            if (value.isNotEmpty()) {
                Box(
                    Modifier.size(40.dp).clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { onQueryChange(""); focusManager.clearFocus() },
                    ).semantics { contentDescription = "Clear search" },
                    contentAlignment = Alignment.Center,
                ) { Glyph(Icon.Close, C.dim, 15.dp) }
            }
        }
    }
}

@Composable
private fun WeFilterChip(
    label: String,
    count: Int,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier.heightIn(min = 40.dp)
            .background(if (selected) C.accent else C.field)
            .border(1.dp, if (selected) C.accent else C.stroke)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics {
                contentDescription = "$label filter, $count"
                role = Role.RadioButton
                this.selected = selected
            }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Label(label.uppercase(), 12.sp, if (selected) C.onAccent else C.text, FontWeight.Medium, mono = true, maxLines = 1)
        Spacer(Modifier.size(5.dp))
        Label(count.toString(), 12.sp, (if (selected) C.onAccent else C.dim).copy(alpha = if (selected) 0.78f else 1f), mono = true, maxLines = 1)
    }
}

@Composable
private fun WeLibraryCard(
    ctx: Context,
    item: WeWallpaper,
    inUse: Boolean,
    isNew: Boolean,
    busy: Boolean,
    removeArmed: Boolean,
    onSelect: () -> Unit,
    onFavorite: () -> Unit,
    onRemoveClick: () -> Unit,
    onConfirmRemove: () -> Unit,
    onCancelRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.background(C.field)
            .border(if (inUse) 2.dp else 1.dp, if (inUse) C.accent else C.stroke)
            .semantics(mergeDescendants = false) {
                contentDescription = "${item.title}, ${item.type.label} wallpaper, ${sourceShort(item)}${if (inUse) ", in use" else ""}${if (item.favorite) ", favourite" else ""}"
                role = Role.RadioButton
                selected = inUse
            }
            .clickable(
                enabled = !busy && !removeArmed,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.RadioButton,
                onClick = onSelect,
            ),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f).background(C.preview)) {
            WePreviewImage(ctx, item, 560, 350)
            Box(
                Modifier.align(Alignment.TopStart).padding(6.dp).background(C.bg.copy(alpha = 0.86f))
                    .border(1.dp, C.stroke).padding(horizontal = 5.dp, vertical = 2.dp)
                    .clearAndSetSemantics {},
            ) { Label(item.type.label.uppercase(), 10.sp, C.text, FontWeight.Bold, mono = true) }
            Row(
                Modifier.align(Alignment.TopEnd).padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(36.dp)
                        .background(Color.Black.copy(alpha = 0.58f))
                        .border(1.dp, Color.White.copy(alpha = 0.26f))
                        .clickable(
                            enabled = !busy && !removeArmed,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onRemoveClick,
                        )
                        .semantics {
                            contentDescription = "Remove ${item.title} from library"
                            if (busy || removeArmed) disabled()
                        },
                    contentAlignment = Alignment.Center,
                ) { Glyph(Icon.Close, if (busy) Color.White.copy(alpha = 0.45f) else C.danger, 15.dp) }
                Box(
                    Modifier.size(36.dp)
                        .background(Color.Black.copy(alpha = 0.58f))
                        .border(1.dp, if (item.favorite) C.accent else Color.White.copy(alpha = 0.26f))
                        .clickable(
                            enabled = !busy && !removeArmed,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onFavorite,
                        )
                        .semantics {
                            contentDescription = if (item.favorite) "Remove ${item.title} from favourites" else "Add ${item.title} to favourites"
                            if (busy || removeArmed) disabled()
                        },
                    contentAlignment = Alignment.Center,
                ) { Glyph(Icon.Heart, if (busy) Color.White.copy(alpha = 0.45f) else if (item.favorite) C.accent else Color.White, 16.dp, filled = item.favorite) }
            }
            if (inUse) {
                Box(
                    Modifier.align(Alignment.BottomStart).padding(6.dp).background(C.accent)
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                        .clearAndSetSemantics {},
                ) { Label("IN USE", 9.sp, C.onAccent, FontWeight.Bold, mono = true) }
            }
            if (isNew) {
                val newFg = if (C.ok.luminance() > 0.45f) Color.Black else Color.White
                Box(
                    Modifier.align(Alignment.BottomEnd).padding(6.dp).background(C.ok)
                        .padding(horizontal = 5.dp, vertical = 2.dp)
                        .clearAndSetSemantics {},
                ) { Label("NEW", 9.sp, newFg, FontWeight.Bold, mono = true) }
            }
            if (removeArmed) {
                Box(
                    Modifier.fillMaxSize().background(C.bg.copy(alpha = 0.94f)).padding(8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Label("Remove ${item.title}?", 11.sp, C.text, FontWeight.Medium, maxLines = 2, align = androidx.compose.ui.text.style.TextAlign.Center)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            WeSmallButton("Cancel", enabled = !busy, onClick = onCancelRemove)
                            WeSmallButton("Remove", enabled = !busy, danger = true, onClick = onConfirmRemove)
                        }
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Label(
                item.title, 12.sp, C.text, if (inUse) FontWeight.Medium else FontWeight.Normal,
                mono = true, maxLines = 1, modifier = Modifier.clearAndSetSemantics {},
            )
            Label(cardMeta(item), 11.sp, C.dim, mono = true, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

@Composable
private fun WePreviewImage(ctx: Context, item: WeWallpaper, targetW: Int, targetH: Int) {
    val preview by produceState<ImageBitmap?>(null, ctx, item.id, item.preview, targetW, targetH) {
        value = withContext(Dispatchers.IO) {
            val rel = item.preview ?: return@withContext null
            try {
                val base = WeStore.dirOf(ctx, item.id) ?: return@withContext null
                val canonicalBase = base.canonicalFile
                val file = File(canonicalBase, rel).canonicalFile
                if (!file.path.startsWith(canonicalBase.path + File.separator)) return@withContext null
                WePreviewBitmap.load(file, targetW, targetH)?.asImageBitmap()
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
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Glyph(Icon.Play, C.dim, 18.dp)
                Label("No preview", 10.sp, C.dim, FontWeight.Medium, mono = true, maxLines = 1)
            }
        }
    }
}

@Composable
private fun WeButton(
    text: String,
    enabled: Boolean = true,
    accent: Boolean = false,
    danger: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val border = when {
        danger -> C.danger
        accent -> C.accent
        else -> C.stroke
    }
    val bg = when {
        accent && enabled -> C.accent
        danger -> Color.Transparent
        else -> C.field
    }
    val fg = when {
        !enabled -> C.dim
        accent -> C.onAccent
        danger -> C.danger
        else -> C.text
    }
    Box(
        modifier.heightIn(min = 40.dp).background(bg).border(1.dp, if (enabled) border else C.stroke)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { if (!enabled) disabled() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) { Label(text, 12.sp, fg, FontWeight.Medium, mono = true, maxLines = 1) }
}

@Composable
private fun WeSmallButton(
    text: String,
    enabled: Boolean = true,
    danger: Boolean = false,
    description: String? = null,
    onClick: () -> Unit,
) {
    Box(
        Modifier.heightIn(min = 40.dp)
            .background(if (danger) C.danger.copy(alpha = 0.10f) else C.field)
            .border(1.dp, if (danger) C.danger else C.stroke)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                if (description != null) contentDescription = description
                if (!enabled) disabled()
            }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) { Label(text, 11.sp, if (!enabled) C.dim else if (danger) C.danger else C.text, FontWeight.Medium, mono = true, maxLines = 1) }
}

private fun sourceShort(item: WeWallpaper): String = when {
    WeLibrary.isSteam(item) -> "STEAM"
    item.origin == "zip" || item.origin == "mpkg" || item.origin == "folder" -> "WE FILE"
    else -> "LOCAL"
}

private fun heroMeta(item: WeWallpaper): String = buildString {
    append(item.type.label.uppercase())
    append(" · ").append(sourceShort(item))
    if (item.bytes > 0L) append(" · ").append(WeLibrary.formatBytes(item.bytes))
    if (item.type == WeType.VIDEO && item.durationMs > 0L) {
        val d = WeLibrary.formatDuration(item.durationMs)
        if (d.isNotEmpty()) append(" · ").append(d)
    }
    if (item.width > 0 && item.height > 0) append(" · ").append("${item.width}×${item.height}")
    if (item.importedAt > 0L) {
        val date = try { SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(item.importedAt)) } catch (_: Throwable) { "" }
        if (date.isNotEmpty()) append(" · added ").append(date)
    }
}

private fun cardMeta(item: WeWallpaper): String = buildString {
    append(sourceShort(item))
    if (item.bytes > 0L) append(" · ").append(WeLibrary.formatBytes(item.bytes))
    if (item.type == WeType.VIDEO && item.durationMs > 0L) {
        val d = WeLibrary.formatDuration(item.durationMs)
        if (d.isNotEmpty()) append(" · ").append(d)
    }
}
