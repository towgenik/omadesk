package dev.omadesk.we

/** Raised for every malformed or unsafe Wallpaper Engine import artifact. */
class WeImportException(message: String) : Exception(message)

enum class WeType(val label: String) {
    VIDEO("Video"),
    WEB("Web"),
    SCENE("Scene"),
    APPLICATION("Application"),
    UNKNOWN("Unknown"),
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
    val preview: String?,
    val description: String,
    val tags: List<String>,
    val workshopId: String?,
    val origin: String,
    val importedAt: Long,
    val bytes: Long,
)

object WeLimits {
    const val MAX_ENTRIES = 20_000
    const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024
    const val MAX_FILE_BYTES = 1L * 1024 * 1024 * 1024
    const val MAX_PROJECT_JSON_BYTES = 1024 * 1024
    const val MAX_PATH_BYTES = 1024
}
