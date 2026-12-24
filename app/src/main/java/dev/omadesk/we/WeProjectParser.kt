package dev.omadesk.we

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale

object WeProjectParser {
    fun parse(text: String): WeProject {
        if (text.toByteArray(Charsets.UTF_8).size > WeLimits.MAX_PROJECT_JSON_BYTES) {
            throw WeImportException("project.json exceeds ${WeLimits.MAX_PROJECT_JSON_BYTES} bytes")
        }
        val root = try {
            WeJson.parse(text)
        } catch (e: WeJsonException) {
            throw WeImportException("invalid project.json: ${e.message}")
        }
        if (root !is WeJsonValue.Obj) throw WeImportException("project.json root must be an object")
        val values = root.values

        val rawFile = when (val v = values["file"]) {
            is WeJsonValue.Str -> v.value
            null, WeJsonValue.Null -> throw WeImportException("project.json is missing \"file\"")
            else -> throw WeImportException("\"file\" must be a string")
        }
        val file = WePaths.normalize(rawFile) ?: throw WeImportException("invalid \"file\" path")

        val title = when (val v = values["title"]) {
            null, WeJsonValue.Null -> null
            is WeJsonValue.Str -> v.value.trim().takeIf { it.isNotEmpty() }
            else -> throw WeImportException("\"title\" must be a string")
        } ?: fallbackTitle(file)

        val type = parseType(values["type"], file)

        val preview = when (val v = values["preview"]) {
            null, WeJsonValue.Null -> null
            is WeJsonValue.Str -> WePaths.normalize(v.value)
            else -> throw WeImportException("\"preview\" must be a string")
        }

        val description = when (val v = values["description"]) {
            null, WeJsonValue.Null -> ""
            is WeJsonValue.Str -> v.value
            else -> throw WeImportException("\"description\" must be a string")
        }

        val tags = when (val v = values["tags"]) {
            null, WeJsonValue.Null -> emptyList()
            is WeJsonValue.Arr -> v.values
                .filterIsInstance<WeJsonValue.Str>()
                .map { it.value.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            else -> throw WeImportException("\"tags\" must be an array")
        }

        val workshopId = parseWorkshopId(values["workshopid"] ?: values["workshopId"])

        return WeProject(
            title = title,
            type = type,
            file = file,
            preview = preview,
            description = description,
            tags = tags,
            workshopId = workshopId,
        )
    }

    fun parseFile(file: File): WeProject {
        if (!file.exists() || !file.isFile) {
            throw WeImportException("project file not found: ${file.name}")
        }
        val bytes = try {
            FileInputStream(file).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > WeLimits.MAX_PROJECT_JSON_BYTES) {
                        throw WeImportException("project.json exceeds ${WeLimits.MAX_PROJECT_JSON_BYTES} bytes")
                    }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (e: WeImportException) {
            throw e
        } catch (e: IOException) {
            throw WeImportException("cannot read project file: ${e.message}")
        }
        val text = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            throw WeImportException("project.json is not valid UTF-8")
        }
        return parse(text)
    }

    private fun parseType(value: WeJsonValue?, file: String): WeType {
        val declared = when (value) {
            null, WeJsonValue.Null -> null
            is WeJsonValue.Str -> value.value.trim().lowercase(Locale.ROOT)
            else -> throw WeImportException("\"type\" must be a string")
        }
        if (!declared.isNullOrEmpty()) {
            when (declared) {
                "video" -> return WeType.VIDEO
                "gif" -> return WeType.GIF
                "scene" -> throw WeImportException(SCENE_REMOVED)
                "web" -> throw WeImportException(WEB_REMOVED)
                "application" -> throw WeImportException(APPLICATION_REMOVED)
            }
        }
        return inferType(file)
    }

    private fun inferType(file: String): WeType = when (WeMedia.extensionOf(file)) {
        in WeMedia.VIDEO_EXTENSIONS -> WeType.VIDEO
        in WeMedia.GIF_EXTENSIONS -> WeType.GIF
        "html", "htm" -> throw WeImportException(WEB_REMOVED)
        "json", "pkg" -> throw WeImportException(SCENE_REMOVED)
        "exe", "bat", "cmd" -> throw WeImportException(APPLICATION_REMOVED)
        else -> WeType.UNSUPPORTED
    }

    private const val SCENE_REMOVED =
        "Scene wallpapers are no longer supported \u2014 import a video wallpaper or a video or GIF file instead."
    private const val WEB_REMOVED =
        "Web wallpapers are no longer supported \u2014 import a video wallpaper or a video or GIF file instead."
    private const val APPLICATION_REMOVED =
        "Application wallpapers are not supported"

    private fun fallbackTitle(file: String): String {
        val base = file.substringAfterLast('/')
        val dot = base.lastIndexOf('.')
        val stem = if (dot >= 0 && dot < base.length - 1) base.substring(0, dot) else base
        val clean = stem.trim()
        return clean.ifEmpty { "Untitled" }
    }

    private fun parseWorkshopId(value: WeJsonValue?): String? = when (value) {
        is WeJsonValue.Str -> value.value.trim().takeIf { it.isNotEmpty() }
        is WeJsonValue.Num -> WeJson.numAsString(value.raw).trim().takeIf { it.isNotEmpty() }
        else -> null
    }
}
