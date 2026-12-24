package dev.omadesk.we

import java.util.Locale

/**
 * Pure media-file classification shared by the direct video/GIF import path and the project
 * parser. No Android APIs here, so every rule is covered by plain JVM tests; the Android layer
 * only adds thumbnails and duration/dimension probes.
 */
object WeMedia {
    val VIDEO_EXTENSIONS: Set<String> = setOf("mp4", "m4v", "webm", "mkv", "mov", "avi")
    val GIF_EXTENSIONS: Set<String> = setOf("gif")

    /** Lowercase extension without the dot, or "" when there is none (".hidden" has none). */
    fun extensionOf(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        val dot = base.lastIndexOf('.')
        return if (dot in 1 until base.length - 1) base.substring(dot + 1).lowercase(Locale.ROOT) else ""
    }

    /** Media type implied by the file name, or null when the extension is not importable. */
    fun kindForName(name: String): WeType? = when (extensionOf(name)) {
        in VIDEO_EXTENSIONS -> WeType.VIDEO
        in GIF_EXTENSIONS -> WeType.GIF
        else -> null
    }

    /** Media type implied by a MIME string, or null when it is not a supported video/GIF. */
    fun kindForMime(mime: String?): WeType? {
        val value = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when {
            value == "image/gif" -> WeType.GIF
            value.startsWith("video/") -> WeType.VIDEO
            else -> null
        }
    }

    /** Extension first (the provider's display name is authoritative), MIME fallback. */
    fun resolveKind(name: String, mime: String?): WeType? = kindForName(name) ?: kindForMime(mime)

    /** Canonical lowercase extension for a supported file, or null when it is unsupported. */
    fun extensionFor(name: String, mime: String?): String? {
        if (kindForName(name) != null) return extensionOf(name)
        return when (kindForMime(mime)) {
            WeType.GIF -> "gif"
            WeType.VIDEO -> when (mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)) {
                "video/webm" -> "webm"
                "video/x-matroska" -> "mkv"
                "video/quicktime" -> "mov"
                "video/x-msvideo" -> "avi"
                "video/mp4v-es", "video/x-m4v" -> "m4v"
                else -> "mp4"
            }
            else -> null
        }
    }

    /** Human title for a picked file: extension stripped, trimmed, never blank. */
    fun titleFromFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        val dot = base.lastIndexOf('.')
        val stem = if (dot > 0) base.substring(0, dot) else base
        return stem.trim().ifEmpty { "Untitled" }
    }
}
