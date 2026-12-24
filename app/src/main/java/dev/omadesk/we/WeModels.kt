package dev.omadesk.we

/** Raised for every malformed or unsafe Wallpaper Engine import artifact. */
class WeImportException(message: String) : Exception(message)

/**
 * Media kind of a library item. SCENE/WEB/APPLICATION were removed when the library was narrowed
 * to video wallpapers and raw video/GIF files; legacy manifest entries decode as [UNSUPPORTED] so
 * they stay visible to storage cleanup but hidden from the picker.
 */
enum class WeType(val label: String) {
    VIDEO("Video"),
    GIF("GIF"),
    UNSUPPORTED("Unsupported");

    val isPlayable: Boolean get() = this == VIDEO || this == GIF
}

data class WeProject(
    val title: String,
    val type: WeType,
    val file: String,
    val preview: String?,
    val description: String,
    val tags: List<String>,
    val workshopId: String?,
)

data class WeWallpaper(
    val id: String,
    val title: String,
    val type: WeType,
    val entry: String,
    /** Thumbnail/preview image relative to the item directory (may be null). */
    val preview: String?,
    val description: String,
    val tags: List<String>,
    val workshopId: String?,
    /** folder | zip | mpkg | steam | file */
    val origin: String,
    val importedAt: Long,
    val bytes: Long,
    val favorite: Boolean = false,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
) {
    val isSupported: Boolean get() = type.isPlayable
}

object WeLimits {
    const val MAX_ENTRIES = 20_000
    const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
    const val MAX_FILE_BYTES = 1L * 1024 * 1024 * 1024
    const val MAX_PROJECT_JSON_BYTES = 1024 * 1024
    const val MAX_PATH_BYTES = 1024
    /** Generated thumbnails are tiny local JPEGs; anything larger is treated as a failure. */
    const val MAX_THUMB_BYTES = 8L * 1024 * 1024
}
