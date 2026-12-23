package dev.omadesk.we

object WeLibraryCodec {
    private val ORIGINS = setOf("folder", "zip", "mpkg")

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
                )
            )
        }
        return out
    }

    private fun typeFromToken(token: String): WeType? {
        val t = token.trim()
        if (t.isEmpty()) return null
        return WeType.entries.firstOrNull { it.name.equals(t, ignoreCase = true) || it.label.equals(t, ignoreCase = true) }
    }

    private fun numericNonNegative(value: WeJsonValue?): Long {
        if (value !is WeJsonValue.Num) return 0L
        val n = WeJson.numAsLong(value.raw) ?: return 0L
        return if (n < 0L) 0L else n
    }
}
