package dev.omadesk.wallpaper

import dev.omadesk.ui.Theme

/**
 * The built-in animated wallpaper looks. [id] is what settings persist (`liveStyle`); [label] is the
 * user-facing name. Pure Kotlin so settings, config import and the renderer share the same parsing.
 */
enum class LiveStyle(val id: String, val label: String) {
    DRIFT("drift", "Drift"),
    SHEEN("sheen", "Sheen"),
    GRID("grid", "Grid"),
    ;

    companion object {
        /** Unknown, missing or blank ids fall back to [DRIFT]. */
        fun parse(id: String?): LiveStyle = entries.firstOrNull { it.id == id } ?: DRIFT
    }
}

/**
 * The colours the wallpaper needs, taken from a [Theme]. ARGB ints; [dark] selects the photo scrim
 * and lets hosts pick contrasting chrome without consulting the theme again.
 */
data class WallpaperPalette(
    val bg: Int,
    val code: Int,
    val accent: Int,
    val ok: Int,
    val stroke: Int,
    val dark: Boolean,
) {
    companion object {
        fun of(theme: Theme): WallpaperPalette = WallpaperPalette(
            bg = theme.bg.toInt(),
            code = theme.code.toInt(),
            accent = theme.accent.toInt(),
            ok = theme.ok.toInt(),
            stroke = theme.stroke.toInt(),
            dark = theme.dark,
        )
    }

    /** True when the background is light enough for dark foregrounds (launcher labels/status icons). */
    fun supportsDarkText(): Boolean {
        val r = (bg ushr 16) and 0xFF
        val g = (bg ushr 8) and 0xFF
        val b = bg and 0xFF
        val luminance = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
        return luminance >= 0.5
    }
}

/**
 * Everything the renderer needs to draw the current wallpaper, independent of Android state.
 *
 * [photo] is true only when the active source is the user's own picture; [photoPath] and
 * [photoRevision] identify the file so the renderer can cache its decoded bitmap and reload it only
 * when the file changes. [live] is the user's live-wallpaper switch; [reduceMotion] forces the still
 * frame even when live is on.
 */
data class WallpaperSpec(
    val palette: WallpaperPalette,
    val photo: Boolean,
    val photoPath: String?,
    val photoRevision: Long,
    val live: Boolean,
    val style: LiveStyle,
    val reduceMotion: Boolean,
)

/** Wallpaper-space rectangle in pixels; floats so coverage checks tolerate sub-pixel seams. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)
