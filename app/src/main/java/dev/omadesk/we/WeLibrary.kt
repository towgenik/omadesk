package dev.omadesk.we

import java.util.Locale
import kotlin.random.Random

/** Library filter chips; [label] is the user-facing text. */
enum class WeLibraryFilter(val label: String) {
    ALL("All"),
    VIDEO("Video"),
    GIF("GIF"),
    STEAM("Steam"),
    LOCAL("Local"),
    FAVOURITES("Favourites"),
}

/** Library sort options; [label] is the user-facing text. */
enum class WeLibrarySort(val label: String) {
    RECENT("Recently added"),
    TITLE("A\u2013Z"),
    SIZE("Size"),
}

/**
 * Pure search/filter/sort/format helpers for the wallpaper library. Everything here is plain
 * Kotlin so the behavior is unit-tested on the JVM; the Compose layer stays dumb.
 */
object WeLibrary {
    fun supports(item: WeWallpaper): Boolean =
        item.type == WeType.VIDEO || item.type == WeType.GIF

    fun isSteam(item: WeWallpaper): Boolean = item.origin == "steam"

    /** Short provenance label used by badges and the text search. */
    fun sourceLabel(item: WeWallpaper): String = when {
        isSteam(item) -> "Steam"
        item.origin == "mpkg" -> ".mpkg"
        item.origin == "zip" -> "ZIP"
        else -> "Local"
    }

    /** Multi-token AND search across every user-visible field; a blank query matches all. */
    fun matchesText(item: WeWallpaper, query: String): Boolean {
        val tokens = query.trim().lowercase(Locale.ROOT)
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return true
        val haystack = buildString {
            append(item.title).append(' ')
            append(item.description).append(' ')
            append(item.tags.joinToString(" ")).append(' ')
            append(item.type.label).append(' ')
            append(item.origin).append(' ')
            append(sourceLabel(item)).append(' ')
            if (!isSteam(item)) append("local ")
            append(item.workshopId ?: "")
        }.lowercase(Locale.ROOT)
        return tokens.all { it in haystack }
    }

    fun matchesFilter(item: WeWallpaper, filter: WeLibraryFilter): Boolean {
        if (!supports(item)) return false
        return when (filter) {
            WeLibraryFilter.ALL -> true
            WeLibraryFilter.VIDEO -> item.type == WeType.VIDEO
            WeLibraryFilter.GIF -> item.type == WeType.GIF
            WeLibraryFilter.STEAM -> isSteam(item)
            WeLibraryFilter.LOCAL -> !isSteam(item)
            WeLibraryFilter.FAVOURITES -> item.favorite
        }
    }

    fun filter(
        items: List<WeWallpaper>,
        filter: WeLibraryFilter,
        query: String = "",
    ): List<WeWallpaper> = items.filter { matchesFilter(it, filter) && matchesText(it, query) }

    fun sort(items: List<WeWallpaper>, sort: WeLibrarySort): List<WeWallpaper> = when (sort) {
        WeLibrarySort.RECENT -> items.sortedByDescending { it.importedAt }
        WeLibrarySort.TITLE -> items.sortedBy { it.title.lowercase(Locale.ROOT) }
        WeLibrarySort.SIZE -> items.sortedByDescending { it.bytes }
    }

    fun apply(
        items: List<WeWallpaper>,
        query: String,
        filter: WeLibraryFilter,
        sort: WeLibrarySort,
    ): List<WeWallpaper> {
        val matched = items.filter { matchesFilter(it, filter) && matchesText(it, query) }
        return this.sort(matched, sort)
    }

    /** Number of items behind every filter chip for the current query. */
    fun counts(items: List<WeWallpaper>, query: String = ""): Map<WeLibraryFilter, Int> =
        WeLibraryFilter.entries.associateWith { filter ->
            items.count { matchesFilter(it, filter) && matchesText(it, query) }
        }

    /** Random pick for the shuffle action, avoiding [excludeId] unless it is the only item. */
    fun randomPick(
        items: List<WeWallpaper>,
        excludeId: String? = null,
        random: Random = Random.Default,
    ): WeWallpaper? {
        if (items.isEmpty()) return null
        val pool = items.filter { it.id != excludeId }.ifEmpty { items }
        return pool[random.nextInt(pool.size)]
    }

    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        if (b < 1024L) return "$b B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = b.toDouble()
        var index = -1
        while (value >= 1024.0 && index < units.lastIndex) {
            value /= 1024.0
            index++
        }
        val unit = units[index]
        return if (value < 10.0) {
            String.format(Locale.US, "%.1f %s", value, unit)
        } else {
            String.format(Locale.US, "%.0f %s", value, unit)
        }
    }

    /** "0:12" under an hour, "1:02:03" above; empty for unknown durations. */
    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return ""
        val totalSeconds = ms / 1000L
        val seconds = totalSeconds % 60L
        val minutes = (totalSeconds / 60L) % 60L
        val hours = totalSeconds / 3600L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    /** Compact meta line for cards: "Video · Steam · 0:12 · 1920×1080 · 184 MB". */
    fun meta(item: WeWallpaper): String {
        val parts = ArrayList<String>(5)
        if (item.type != WeType.UNSUPPORTED) parts.add(item.type.label)
        parts.add(sourceLabel(item))
        formatDuration(item.durationMs).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        if (item.width > 0 && item.height > 0) parts.add("${item.width}\u00d7${item.height}")
        parts.add(formatBytes(item.bytes))
        return parts.joinToString(" \u00b7 ")
    }
}
