package dev.omadesk.we

import java.util.Locale

object WeLibraryCodec {
    private val ORIGINS = setOf("folder", "zip", "mpkg", "steam", "file")

    fun encode(items: List<WeWallpaper>): String {
        val array = ArrayList<WeJsonValue>(items.size)
        for (w in items) {
            val o = LinkedHashMap<String, WeJsonValue>()
            o["id"] = WeJsonValue.Str(w.id)
            o["title"] = WeJsonValue.Str(w.title)
            o["type"] = WeJsonValue.Str(w.type.name)
            o["entry"] = WeJsonValue.Str(w.entry)
            o["preview"] = w.preview?.let { WeJsonValue.Str(it) } ?: WeJsonValue.Null
            o["description"] = WeJsonValue.Str(w.description)
            o["tags"] = WeJsonValue.Arr(w.tags.map { WeJsonValue.Str(it) })
            o["workshopId"] = w.workshopId?.let { WeJsonValue.Str(it) } ?: WeJsonValue.Null
            o["origin"] = WeJsonValue.Str(w.origin)
            o["importedAt"] = WeJsonValue.Num(w.importedAt.toString())
            o["bytes"] = WeJsonValue.Num(w.bytes.toString())
            o["favorite"] = WeJsonValue.Bool(w.favorite)
            o["durationMs"] = WeJsonValue.Num(w.durationMs.toString())
            o["width"] = WeJsonValue.Num(w.width.toString())
            o["height"] = WeJsonValue.Num(w.height.toString())
            array.add(WeJsonValue.Obj(o))
        }
        return WeJson.stringify(WeJsonValue.Arr(array))
    }

    /** Tolerant decode for persisted library data; corrupt JSON or a non-array root yields []. */
    fun decode(text: String): List<WeWallpaper> {
        val root = try {
            WeJson.parse(text)
        } catch (e: Exception) {
            return emptyList()
        }
        if (root !is WeJsonValue.Arr) return emptyList()
        val out = ArrayList<WeWallpaper>()
        for (item in root.values) {
            if (item !is WeJsonValue.Obj) continue
            val m = item.values

            val id = (m["id"] as? WeJsonValue.Str)?.value?.takeIf { it.isNotBlank() } ?: continue
            val title = (m["title"] as? WeJsonValue.Str)?.value?.takeIf { it.isNotBlank() } ?: continue
            val entry = (m["entry"] as? WeJsonValue.Str)?.value?.let { WePaths.normalize(it) } ?: continue
            val type = (m["type"] as? WeJsonValue.Str)?.value?.let { typeFromToken(it) } ?: continue

            val preview = (m["preview"] as? WeJsonValue.Str)?.value?.let { WePaths.normalize(it) }
            val description = (m["description"] as? WeJsonValue.Str)?.value ?: ""
            val tags = when (val t = m["tags"]) {
                is WeJsonValue.Arr -> t.values
                    .filterIsInstance<WeJsonValue.Str>()
                    .map { it.value.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                else -> emptyList()
            }
            val workshopId = when (val w = m["workshopId"]) {
                is WeJsonValue.Str -> w.value.trim().takeIf { it.isNotEmpty() }
                is WeJsonValue.Num -> WeJson.numAsString(w.raw).trim().takeIf { it.isNotEmpty() }
                else -> null
            }
            val origin = (m["origin"] as? WeJsonValue.Str)?.value?.takeIf { it in ORIGINS } ?: "folder"
            val importedAt = numericNonNegative(m["importedAt"])
            val bytes = numericNonNegative(m["bytes"])
            val favorite = boolField(m["favorite"])
            val durationMs = numericNonNegative(m["durationMs"])
            val width = numericNonNegative(m["width"]).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val height = numericNonNegative(m["height"]).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

            out.add(
                WeWallpaper(
                    id = id,
                    title = title,
                    type = type,
                    entry = entry,
                    preview = preview,
                    description = description,
                    tags = tags,
                    workshopId = workshopId,
                    origin = origin,
                    importedAt = importedAt,
                    bytes = bytes,
                    favorite = favorite,
                    durationMs = durationMs,
                    width = width,
                    height = height,
                )
            )
        }
        return out
    }

    /**
     * Legacy tokens (scene/web/application/unknown) deliberately collapse to [WeType.UNSUPPORTED]:
     * the entry is kept in the manifest so the UI can hide it and the user can still remove it.
     * Truly unknown tokens return null and the entry is skipped.
     */
    private fun typeFromToken(token: String): WeType? {
        val t = token.trim()
        if (t.isEmpty()) return null
        when (t.lowercase(Locale.ROOT)) {
            "video" -> return WeType.VIDEO
            "gif" -> return WeType.GIF
            "scene", "web", "application", "unknown", "unsupported" -> return WeType.UNSUPPORTED
        }
        return WeType.entries.firstOrNull {
            it.name.equals(t, ignoreCase = true) || it.label.equals(t, ignoreCase = true)
        }
    }

    private fun boolField(value: WeJsonValue?): Boolean = when (value) {
        is WeJsonValue.Bool -> value.value
        is WeJsonValue.Num -> value.raw == "1"
        is WeJsonValue.Str -> value.value.trim().let { it == "1" || it.equals("true", ignoreCase = true) }
        else -> false
    }

    private fun numericNonNegative(value: WeJsonValue?): Long {
        if (value !is WeJsonValue.Num) return 0L
        val n = WeJson.numAsLong(value.raw) ?: return 0L
        return if (n < 0L) 0L else n
    }
}
