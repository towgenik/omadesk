package dev.omadesk.we

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import dev.omadesk.config.Prefs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.Locale
import java.util.UUID

/** The resolved on-disk state of the currently selected imported wallpaper. */
data class WeActive(
    val item: WeWallpaper,
    val dir: File,
    /** The playable media file (video or animated GIF); null when it is missing. */
    val entryFile: File?,
    /** Declared preview if present and safe, else the first preview.* candidate at the item root. */
    val previewFile: File?,
)

/**
 * On-device storage and SAF importer for user-owned Wallpaper Engine video projects and raw
 * video/GIF files.
 *
 * Everything lives under app-private storage (`files/we`): `library.json` is the manifest and
 * each wallpaper is extracted or copied into `projects/<id>/`. Imports are validated through the
 * pure [dev.omadesk.we] core, run synchronously (callers dispatch to a background thread), and are
 * committed atomically with the manifest written last. Legacy scene/web/application entries stay
 * in the manifest as [WeType.UNSUPPORTED] so they are hidden but still removable. No network
 * access and no storage permissions outside the picked SAF URIs.
 */
object WeStore {
    private const val LIBRARY_NAME = "library.json"
    private const val MAX_LIBRARY_BYTES = 32L * 1024 * 1024
    private const val MAX_TREE_DEPTH = 64

    private const val MEDIA_ONLY_MESSAGE =
        "Unsupported file \u2014 import a video (MP4/WebM/MKV/MOV/AVI/M4V) or an animated GIF"

    private val VIDEO_FTYP_BRANDS = setOf(
        "isom", "iso2", "iso3", "iso4", "iso5", "iso6", "mp41", "mp42", "avc1",
        "M4V ", "M4VH", "M4VP", "qt  ", "dash", "msnv", "MSNV", "f4v ", "F4V ",
        "mmp4", "mp71", "ndsc", "ndsh", "ndsm", "ndsp", "ndss", "ndxc", "ndxh", "ndxm", "ndxp", "ndxs",
        "3gp4", "3gp5", "3gp6", "3gp7", "3gp8", "3gp9", "3g2a", "3g2b", "3g2c",
    )

    private val ID_RE = Regex("^[A-Za-z0-9_-]+$")
    private val ORIGIN_RE = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")
    private val WORKSHOP_ID_RE = Regex("^[0-9]{1,20}$")
    private val lock = Any()

    private val PREVIEW_CANDIDATES = arrayOf(
        "preview.jpg",
        "preview.png",
        "preview.gif",
        "preview.jpeg",
        "preview.webp",
    )

    /** Root directory for all Wallpaper Engine storage. */
    fun root(ctx: Context): File {
        val app = ensurePrefs(ctx)
        return File(Prefs.files, "we")
    }

    /**
     * Decoded library manifest, including legacy unsupported entries; missing or corrupt
     * manifests yield an empty list.
     *
     * Reads are lock-free: the manifest is only ever replaced atomically by renaming a completed
     * temp file, so main-thread callers never block behind a long import holding the write lock.
     */
    fun library(ctx: Context): List<WeWallpaper> {
        ensurePrefs(ctx)
        return loadLibrary(File(Prefs.files, "we")).toList()
    }

    /** Items the picker may show: playable video/GIF entries only. */
    fun supportedLibrary(ctx: Context): List<WeWallpaper> {
        ensurePrefs(ctx)
        return loadLibrary(File(Prefs.files, "we")).filter { it.isSupported }
    }

    /** Number of hidden legacy entries (scene/web/application) still kept in the manifest. */
    fun legacyCount(ctx: Context): Int {
        ensurePrefs(ctx)
        return loadLibrary(File(Prefs.files, "we")).count { !it.isSupported }
    }

    /**
     * Active imported wallpaper, or null when nothing is selected or its files are missing.
     * Legacy unsupported entries are never returned; the theme wallpaper takes over.
     */
    fun active(ctx: Context): WeActive? {
        ensurePrefs(ctx)
        val id = try {
            Prefs.weWallpaper
        } catch (_: Exception) {
            return null
        }.trim()
        if (!isSafeId(id)) return null
        val item = library(ctx).firstOrNull { it.id == id } ?: return null
        if (!item.isSupported) return null
        val dir = dirOf(ctx, id) ?: return null
        val entryFile = safeFileInside(dir, item.entry)
        val previewFile = safeFileInside(dir, item.preview) ?: previewCandidate(dir)
        if (entryFile == null && previewFile == null) return null
        return WeActive(item = item, dir = dir, entryFile = entryFile, previewFile = previewFile)
    }

    /** Project directory for a library id, or null when the id is unsafe or the directory is missing. */
    fun dirOf(ctx: Context, id: String): File? {
        ensurePrefs(ctx)
        if (!isSafeId(id)) return null
        val base = File(Prefs.files, "we")
        val projects = File(base, "projects")
        val dir = File(projects, id)
        if (isSymlink(dir) || !dir.isDirectory) return null
        if (!WePaths.isInside(base, dir) || !WePaths.isInside(projects, dir)) return null
        return dir
    }

    /**
     * Imports a picked document. Video/GIF files (by display name or MIME) become raw media
     * wallpapers; anything else must be a Wallpaper Engine video ZIP/.mpkg or project.json.
     * Blocking: call from a background thread.
     */
    fun importDocument(ctx: Context, uri: Uri): WeWallpaper {
        val app = ensurePrefs(ctx)
        return synchronized(lock) {
            val resolver = app.contentResolver
            val name = displayName(resolver, uri)
            val mime = try {
                resolver.getType(uri)
            } catch (_: Exception) {
                null
            }
            if (WeMedia.resolveKind(name, mime) != null) {
                importMediaLocked(app, uri, name, mime)
            } else {
                val base = File(Prefs.files, "we")
                val (stagingRoot, tmpRoot) = prepareWorkDirs(base)
                val nonce = UUID.randomUUID().toString()
                val staging = File(stagingRoot, nonce)
                val temp = File(tmpRoot, "$nonce.part")
                try {
                    if (!staging.mkdirs() && !staging.isDirectory) {
                        throw WeImportException("Could not prepare import storage")
                    }
                    copyUriToFile(app.contentResolver, uri, temp, WeLimits.MAX_TOTAL_BYTES, "The selected file")
                    val container = detectContainer(temp)
                    val spec = when (container) {
                        Container.ZIP -> {
                            WeZip.extractProject(
                                temp,
                                staging,
                                WeLimits.MAX_ENTRIES,
                                WeLimits.MAX_TOTAL_BYTES,
                                WeLimits.MAX_FILE_BYTES,
                            )
                            val project = parseProjectJson(staging, "The ZIP archive")
                            specFromProject(staging, project, "zip")
                        }
                        Container.MPKG -> prepareMpkg(temp, staging)
                        Container.JSON -> throw WeImportException(
                            "A bare project.json is not enough \u2014 import the whole folder, a ZIP/.mpkg, or pick a video/GIF file directly"
                        )
                        Container.VIDEO, Container.GIF -> {
                            val type = if (container == Container.GIF) WeType.GIF else WeType.VIDEO
                            val ext = WeMedia.extensionFor(name, mime)
                                ?: if (type == WeType.GIF) "gif" else "mp4"
                            val entryName = "wallpaper.$ext"
                            val title = if (WeMedia.kindForName(name) != null) {
                                WeMedia.titleFromFileName(name)
                            } else {
                                if (type == WeType.GIF) "Imported GIF" else "Imported video"
                            }
                            FileInputStream(temp).use {
                                copyStreamToFile(it, File(staging, entryName), WeLimits.MAX_FILE_BYTES, "The selected file")
                            }
                            return finishMediaImport(base, staging, entryName, type, title)
                        }
                        Container.UNKNOWN -> throw WeImportException(
                            "Unsupported file \u2014 choose a Wallpaper Engine video project (folder, ZIP or .mpkg) or a video/GIF file"
                        )
                    }
                    finishImport(base, spec)
                } catch (e: WeImportException) {
                    throw e
                } catch (e: SecurityException) {
                    throw WeImportException("Could not read the selected file \u2014 choose it again")
                } catch (e: IOException) {
                    throw WeImportException("Could not import wallpaper: ${e.message ?: "I/O error"}")
                } catch (e: Exception) {
                    throw WeImportException("Could not import wallpaper: ${e.message ?: "unexpected error"}")
                } finally {
                    deleteTree(staging)
                    try {
                        if (temp.exists()) temp.delete()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    /**
     * Copies a SAF folder tree into staging and imports its single Wallpaper Engine video project.
     * Blocking: call from a background thread.
     */
    fun importTree(ctx: Context, uri: Uri): WeWallpaper {
        val app = ensurePrefs(ctx)
        return synchronized(lock) {
            val base = File(Prefs.files, "we")
            val (stagingRoot, _) = prepareWorkDirs(base)
            val staging = File(stagingRoot, UUID.randomUUID().toString())
            try {
                if (!staging.mkdirs() && !staging.isDirectory) {
                    throw WeImportException("Could not prepare import storage")
                }
                val treeId = treeDocumentId(uri, "Choose a Wallpaper Engine project folder")
                val stats = CopyStats()
                copyTree(
                    resolver = app.contentResolver,
                    treeUri = uri,
                    parentDocId = treeId,
                    destDir = staging,
                    limits = CopyLimits.forProject(),
                    stats = stats,
                    depth = 0,
                )
                val projectRoot = locateTreeProjectRoot(staging)
                val project = parseProjectJson(projectRoot, "The selected folder")
                finishImport(base, specFromProject(projectRoot, project, "folder"))
            } catch (e: WeImportException) {
                throw e
            } catch (e: SecurityException) {
                throw WeImportException("Could not read the selected folder \u2014 choose it again")
            } catch (e: IOException) {
                throw WeImportException("Could not import wallpaper: ${e.message ?: "I/O error"}")
            } catch (e: Exception) {
                throw WeImportException("Could not import wallpaper: ${e.message ?: "unexpected error"}")
            } finally {
                deleteTree(staging)
            }
        }
    }

    /**
     * Imports one raw video or animated GIF picked through SAF (or any content Uri).
     * Blocking: call from a background thread.
     */
    fun importMedia(ctx: Context, uri: Uri): WeWallpaper {
        val app = ensurePrefs(ctx)
        return synchronized(lock) {
            val resolver = app.contentResolver
            val name = displayName(resolver, uri)
            val mime = try {
                resolver.getType(uri)
            } catch (_: Exception) {
                null
            }
            importMediaLocked(app, uri, name, mime)
        }
    }

    /** Imports a raw video/GIF from a readable file. The source file is copied, never moved. */
    fun importMediaFile(ctx: Context, file: File): WeWallpaper {
        ensurePrefs(ctx)
        return synchronized(lock) {
            if (isSymlink(file) || !file.isFile) {
                throw WeImportException("The selected file is not readable")
            }
            if (WePaths.isInside(File(Prefs.files, "we"), file)) {
                throw WeImportException("The file is already inside the wallpaper library")
            }
            val type = WeMedia.kindForName(file.name) ?: throw WeImportException(MEDIA_ONLY_MESSAGE)
            val ext = WeMedia.extensionFor(file.name, null) ?: throw WeImportException(MEDIA_ONLY_MESSAGE)
            if (file.length() > WeLimits.MAX_FILE_BYTES) {
                throw WeImportException("The selected file exceeds the size limit")
            }
            val base = File(Prefs.files, "we")
            val (stagingRoot, _) = prepareWorkDirs(base)
            val staging = File(stagingRoot, UUID.randomUUID().toString())
            try {
                if (!staging.mkdirs() && !staging.isDirectory) {
                    throw WeImportException("Could not prepare import storage")
                }
                val entryName = "wallpaper.$ext"
                FileInputStream(file).use {
                    copyStreamToFile(it, File(staging, entryName), WeLimits.MAX_FILE_BYTES, "The selected file")
                }
                finishMediaImport(base, staging, entryName, type, WeMedia.titleFromFileName(file.name))
            } catch (e: WeImportException) {
                throw e
            } catch (e: IOException) {
                throw WeImportException("Could not import wallpaper: ${e.message ?: "I/O error"}")
            } catch (e: Exception) {
                throw WeImportException("Could not import wallpaper: ${e.message ?: "unexpected error"}")
            } finally {
                deleteTree(staging)
            }
        }
    }

    /**
     * Imports a Wallpaper Engine project folder that already lives in app-private storage,
     * such as a Steam Workshop item downloaded into `files/steam-downloads/<id>`. Reuses the
     * same project.json validation, video-only policy, symlink scan, atomic move and library
     * manifest update as SAF imports. The source folder must be a real directory inside
     * `Prefs.files` but outside the library and staging trees.
     *
     * On validation failure the source folder is left untouched; on success it is moved into
     * `we/projects/<id>`. [origin] is sanitized (default `steam`), and [workshopIdFallback]
     * fills the Workshop id when project.json does not declare one. Blocking: call off main.
     */
    fun importDirectory(
        ctx: Context,
        sourceDir: File,
        origin: String = "steam",
        workshopIdFallback: String? = null,
    ): WeWallpaper {
        ensurePrefs(ctx)
        return synchronized(lock) {
            val base = File(Prefs.files, "we")
            try {
                if (isSymlink(sourceDir) || !sourceDir.exists() || !sourceDir.isDirectory) {
                    throw WeImportException("The downloaded project folder is missing")
                }
                val source = sourceDir.canonicalFile
                val filesRoot = Prefs.files.canonicalFile
                if (source == filesRoot || !WePaths.isInside(filesRoot, source)) {
                    throw WeImportException("The project folder is outside app storage")
                }
                val baseCanonical = base.canonicalFile
                val protectedDirs = listOf("projects", "staging", "tmp")
                    .map { File(base, it).canonicalFile }
                if (source == baseCanonical ||
                    protectedDirs.any { source == it || WePaths.isInside(it, source) }
                ) {
                    throw WeImportException("The project folder is not a download staging folder")
                }
                val fallback = workshopIdFallback?.trim()?.takeIf { it.isNotEmpty() }
                if (fallback != null &&
                    (!WORKSHOP_ID_RE.matches(fallback) || fallback.toULongOrNull() == null)
                ) {
                    throw WeImportException("Invalid Workshop item id")
                }
                if (safeFileInside(source, "project.json") == null) {
                    throw WeImportException("Downloaded Workshop item has no project.json.")
                }
                val project = parseProjectJson(source, "Downloaded Workshop item")
                val rawSpec = specFromProject(source, project, sanitizeOrigin(origin))
                finishImport(
                    base,
                    if (rawSpec.workshopId == null && fallback != null) rawSpec.copy(workshopId = fallback) else rawSpec,
                )
            } catch (e: WeImportException) {
                throw e
            } catch (e: SecurityException) {
                throw WeImportException("Could not read the downloaded project folder")
            } catch (e: IOException) {
                throw WeImportException("Could not import wallpaper: ${e.message ?: "I/O error"}")
            } catch (e: Exception) {
                throw WeImportException("Could not import wallpaper: ${e.message ?: "unexpected error"}")
            }
        }
    }

    private fun sanitizeOrigin(raw: String?): String {
        val value = raw?.trim()?.lowercase(Locale.ROOT) ?: ""
        return if (ORIGIN_RE.matches(value)) value else "steam"
    }

    /** Removes a wallpaper from the library and deletes its private directory. */
    fun remove(ctx: Context, id: String) {
        ensurePrefs(ctx)
        synchronized(lock) {
            if (!isSafeId(id)) return
            val base = File(Prefs.files, "we")
            val projects = File(base, "projects")
            val items = loadLibrary(base)
            val existed = items.removeAll { it.id == id }
            val dir = File(projects, id)
            val parentOk = try {
                dir.parentFile?.canonicalFile == projects.canonicalFile
            } catch (_: IOException) {
                false
            }
            val dirExists = parentOk && (dir.exists() || isSymlink(dir))
            val wasActive = try {
                Prefs.weWallpaper.trim() == id
            } catch (_: Exception) {
                false
            }
            if (!existed && !dirExists && !wasActive) return
            if (existed) saveLibrary(base, items)
            if (dirExists) deleteTree(dir)
            if (wasActive) Prefs.weWallpaper = ""
            Prefs.weRevision = Prefs.weRevision + 1
        }
    }

    /**
     * Sets the favorite flag of one library item in the manifest. Returns true when the item was
     * found and the manifest saved (or already had that value), false for an unknown id or a save
     * failure. Deliberately does not bump [Prefs.weRevision]: favoriting changes no wallpaper files.
     */
    fun setFavorite(ctx: Context, id: String, favorite: Boolean): Boolean {
        ensurePrefs(ctx)
        synchronized(lock) {
            if (!isSafeId(id)) return false
            val base = File(Prefs.files, "we")
            val items = loadLibrary(base)
            val index = items.indexOfFirst { it.id == id }
            if (index < 0) return false
            if (items[index].favorite == favorite) return true
            items[index] = items[index].copy(favorite = favorite)
            return try {
                saveLibrary(base, items)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * Flips the favorite flag of one library item under the store lock, reading the current manifest
     * so rapid taps/races cannot clobber each other. Returns the new flag, or null on unknown id or
     * save failure.
     */
    fun toggleFavorite(ctx: Context, id: String): Boolean? {
        ensurePrefs(ctx)
        synchronized(lock) {
            if (!isSafeId(id)) return null
            val base = File(Prefs.files, "we")
            val items = loadLibrary(base)
            val index = items.indexOfFirst { it.id == id }
            if (index < 0) return null
            val next = !items[index].favorite
            items[index] = items[index].copy(favorite = next)
            return try {
                saveLibrary(base, items)
                next
            } catch (_: Exception) {
                null
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Import staging and validation

    private data class Spec(
        val root: File,
        val title: String,
        val type: WeType,
        val entry: String,
        val preview: String?,
        val description: String,
        val tags: List<String>,
        val workshopId: String?,
        val origin: String,
        val durationMs: Long = 0L,
        val width: Int = 0,
        val height: Int = 0,
    )

    private fun specFromProject(root: File, project: WeProject, origin: String): Spec =
        Spec(
            root = root,
            title = project.title,
            type = project.type,
            entry = project.file,
            preview = project.preview,
            description = project.description,
            tags = project.tags,
            workshopId = project.workshopId,
            origin = origin,
        )

    private fun prepareMpkg(mpkg: File, staging: File): Spec {
        // Inspect the container table first so a scene-only package is rejected before extraction.
        val entries = WeMpkg.list(
            file = mpkg,
            maxEntries = WeLimits.MAX_ENTRIES,
            maxTotal = WeLimits.MAX_TOTAL_BYTES,
            maxFile = WeLimits.MAX_FILE_BYTES,
        )
        val hasPlayableName =
            entries.any { it.name == "wallpaper.mp4" || WeMedia.kindForName(it.name) != null }
        val hasProjectJson = entries.any { it.name == "project.json" }
        if (!hasPlayableName && !hasProjectJson) {
            throw WeImportException(
                if (entries.any { it.name == "scene.pkg" }) {
                    "This .mpkg contains a scene wallpaper, which is no longer supported \u2014 import a video wallpaper or a GIF instead."
                } else {
                    "The .mpkg package has no video or GIF wallpaper \u2014 only video and GIF wallpapers are supported."
                }
            )
        }
        WeMpkg.extract(
            file = mpkg,
            destDir = staging,
            maxEntries = WeLimits.MAX_ENTRIES,
            maxTotal = WeLimits.MAX_TOTAL_BYTES,
            maxFile = WeLimits.MAX_FILE_BYTES,
        )
        val projectJson = safeFileInside(staging, "project.json")
        val mp4 = safeFileInside(staging, "wallpaper.mp4")
        if (mp4 != null) {
            val parsed = try {
                projectJson?.let { WeProjectParser.parseFile(it) }
            } catch (_: Exception) {
                null
            }
            return Spec(
                root = staging,
                title = parsed?.title?.trim()?.takeIf { it.isNotEmpty() } ?: "Wallpaper Engine export",
                type = WeType.VIDEO,
                entry = "wallpaper.mp4",
                preview = pickPreviewRel(staging, parsed?.preview),
                description = parsed?.description ?: "",
                tags = parsed?.tags ?: emptyList(),
                workshopId = parsed?.workshopId,
                origin = "mpkg",
            )
        }
        if (projectJson == null) {
            val fallback = entries.firstOrNull { WeMedia.kindForName(it.name) != null }
                ?: throw WeImportException(
                    "The .mpkg package has no video or GIF wallpaper \u2014 only video and GIF wallpapers are supported."
                )
            val fallbackEntry = WePaths.normalize(fallback.name)
                ?.takeIf { safeFileInside(staging, it) != null }
                ?: throw WeImportException("The .mpkg package has an invalid media file path")
            val fallbackType = WeMedia.kindForName(fallbackEntry)
                ?: throw WeImportException(
                    "The .mpkg package has no video or GIF wallpaper \u2014 only video and GIF wallpapers are supported."
                )
            return Spec(
                root = staging,
                title = WeMedia.titleFromFileName(fallbackEntry),
                type = fallbackType,
                entry = fallbackEntry,
                preview = pickPreviewRel(staging, null),
                description = "",
                tags = emptyList(),
                workshopId = null,
                origin = "mpkg",
            )
        }
        val project = WeProjectParser.parseFile(projectJson)
        if (project.type != WeType.VIDEO && project.type != WeType.GIF) {
            throw WeImportException(
                "The .mpkg package has no video or GIF wallpaper \u2014 only video and GIF wallpapers are supported."
            )
        }
        val entry = WePaths.normalize(project.file)
            ?.takeIf { safeFileInside(staging, it) != null }
            ?: entries.firstOrNull { WeMedia.kindForName(it.name) == project.type }
                ?.name
                ?.takeIf { safeFileInside(staging, it) != null }
            ?: throw WeImportException(
                "The .mpkg package's wallpaper file is missing \u2014 only video and GIF wallpapers are supported."
            )
        return Spec(
            root = staging,
            title = project.title,
            type = project.type,
            entry = entry,
            preview = pickPreviewRel(staging, project.preview),
            description = project.description,
            tags = project.tags,
            workshopId = project.workshopId,
            origin = "mpkg",
        )
    }

    private fun finishImport(base: File, spec: Spec): WeWallpaper {
        if (spec.type != WeType.VIDEO && spec.type != WeType.GIF) {
            throw WeImportException(
                "Unsupported wallpaper type \u2014 import a video wallpaper or a video or GIF file instead."
            )
        }
        val entry = WePaths.normalize(spec.entry)
            ?: throw WeImportException("The wallpaper has an invalid media file path")
        val entryFile = safeFileInside(spec.root, entry)
            ?: throw WeImportException("The wallpaper's media file is missing: $entry")
        val extensionKind = WeMedia.kindForName(entry)
        if (extensionKind != null && extensionKind != spec.type) {
            throw WeImportException(
                "The wallpaper's declared type does not match its media file \u2014 import a video or animated GIF instead."
            )
        }

        var previewRel = spec.preview
            ?.let { WePaths.normalize(it) }
            ?.takeIf { safeFileInside(spec.root, it) != null }
            ?: previewCandidate(spec.root)?.let { WePaths.normalize(it.name) }
        var durationMs = spec.durationMs
        var width = spec.width
        var height = spec.height

        val meta: WeThumbMeta? = if (previewRel == null || spec.type == WeType.GIF) {
            val generated = WeThumbnails.generate(entryFile, spec.type, File(spec.root, "thumb.jpg"))
            if (generated != null && safeFileInside(spec.root, generated.previewRel) != null) {
                previewRel = generated.previewRel
            }
            generated
        } else {
            // A preview already exists: probe duration/dimensions without replacing it.
            val probe = File(spec.root, ".probe-thumb.jpg")
            try {
                WeThumbnails.generate(entryFile, spec.type, probe)
            } finally {
                try {
                    if (probe.exists()) probe.delete()
                } catch (_: Exception) {
                }
            }
        }
        if (meta != null) {
            if (meta.durationMs > 0L) durationMs = meta.durationMs
            if (meta.width > 0) width = meta.width
            if (meta.height > 0) height = meta.height
        }

        val scan = scanProject(spec.root)
        val projects = File(base, "projects")
        if (!projects.isDirectory && !projects.mkdirs() && !projects.isDirectory) {
            throw WeImportException("Could not prepare wallpaper storage")
        }
        val existing = loadLibrary(base)
        var id: String
        var dest: File
        do {
            id = "we-" + UUID.randomUUID().toString()
            dest = File(projects, id)
        } while (dest.exists() || isSymlink(dest) || existing.any { it.id == id })

        if (!spec.root.renameTo(dest)) {
            throw WeImportException("Could not save the imported wallpaper")
        }
        val item = WeWallpaper(
            id = id,
            title = spec.title.trim().ifEmpty { "Untitled" },
            type = spec.type,
            entry = entry,
            preview = previewRel,
            description = spec.description,
            tags = spec.tags,
            workshopId = spec.workshopId,
            origin = spec.origin,
            importedAt = System.currentTimeMillis(),
            bytes = scan.bytes,
            favorite = false,
            durationMs = durationMs,
            width = width,
            height = height,
        )
        try {
            existing.add(item)
            saveLibrary(base, existing)
        } catch (e: Exception) {
            deleteTree(dest)
            if (e is WeImportException) throw e
            throw WeImportException("Could not save the wallpaper library")
        }
        Prefs.weRevision = Prefs.weRevision + 1
        return item
    }

    /** Copies one validated raw media file into the library and commits it atomically. */
    private fun finishMediaImport(
        base: File,
        staging: File,
        entryName: String,
        type: WeType,
        title: String,
    ): WeWallpaper {
        val entry = File(staging, entryName)
        if (!entry.isFile || entry.length() <= 0L) throw WeImportException("The selected file is empty")
        return finishImport(
            base,
            Spec(
                root = staging,
                title = title,
                type = type,
                entry = entryName,
                preview = null,
                description = if (type == WeType.GIF) "Imported GIF" else "Imported video",
                tags = emptyList(),
                workshopId = null,
                origin = "file",
            ),
        )
    }

    private fun importMediaLocked(app: Context, uri: Uri, name: String, mime: String?): WeWallpaper {
        val resolver = app.contentResolver
        val type = WeMedia.resolveKind(name, mime) ?: throw WeImportException(MEDIA_ONLY_MESSAGE)
        val ext = WeMedia.extensionFor(name, mime) ?: throw WeImportException(MEDIA_ONLY_MESSAGE)
        declaredSize(resolver, uri)?.let {
            if (it > WeLimits.MAX_FILE_BYTES) throw WeImportException("The selected file exceeds the size limit")
        }
        val base = File(Prefs.files, "we")
        val (stagingRoot, _) = prepareWorkDirs(base)
        val staging = File(stagingRoot, UUID.randomUUID().toString())
        try {
            if (!staging.mkdirs() && !staging.isDirectory) {
                throw WeImportException("Could not prepare import storage")
            }
            val entryName = "wallpaper.$ext"
            val input = try {
                resolver.openInputStream(uri)
            } catch (e: SecurityException) {
                throw WeImportException("Could not read the selected file \u2014 choose it again")
            } catch (_: Exception) {
                throw WeImportException("Could not open the selected file")
            } ?: throw WeImportException("Could not open the selected file")
            val copied = File(staging, entryName)
            input.use {
                copyStreamToFile(it, copied, WeLimits.MAX_FILE_BYTES, "The selected file")
            }
            var finalType = type
            var finalEntryName = entryName
            val sniffed = when (detectContainer(copied)) {
                Container.GIF -> WeType.GIF
                Container.VIDEO -> WeType.VIDEO
                else -> null
            }
            if (sniffed != null && sniffed != finalType) {
                // The provider's name/MIME lied (for example a GIF saved as .mp4); trust the bytes.
                finalType = sniffed
                finalEntryName = "wallpaper." + if (sniffed == WeType.GIF) "gif" else "mp4"
                val renamed = File(staging, finalEntryName)
                if (!copied.renameTo(renamed)) {
                    copied.copyTo(renamed, overwrite = true)
                    copied.delete()
                }
            }
            return finishMediaImport(base, staging, finalEntryName, finalType, WeMedia.titleFromFileName(name))
        } catch (e: WeImportException) {
            throw e
        } catch (e: SecurityException) {
            throw WeImportException("Could not read the selected file")
        } catch (e: IOException) {
            throw WeImportException("Could not import wallpaper: ${e.message ?: "I/O error"}")
        } catch (e: Exception) {
            throw WeImportException("Could not import wallpaper: ${e.message ?: "unexpected error"}")
        } finally {
            deleteTree(staging)
        }
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String {
        val queried = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        } catch (_: Exception) {
            null
        }
        return queried?.trim()?.takeIf { it.isNotEmpty() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
            ?: "media"
    }

    private fun declaredSize(resolver: ContentResolver, uri: Uri): Long? = try {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null }
            ?.takeIf { it >= 0L }
    } catch (_: Exception) {
        null
    }

    private fun scanProject(root: File): ProjectScan {
        if (isSymlink(root) || !root.isDirectory) {
            throw WeImportException("The imported project is missing project files")
        }
        var files = 0
        var entries = 0
        var bytes = 0L
        val stack = ArrayDeque<Pair<File, String>>()
        stack.addLast(root to "")
        while (stack.isNotEmpty()) {
            val (dir, prefix) = stack.removeLast()
            val children = try {
                dir.listFiles()
            } catch (_: SecurityException) {
                null
            } ?: throw WeImportException("Could not read the imported project files")
            children.sortBy { it.name }
            for (child in children) {
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                val norm = WePaths.normalize(rel)
                if (norm == null || norm != rel) {
                    throw WeImportException("The imported project contains an unsafe file name")
                }
                entries++
                if (entries > WeLimits.MAX_ENTRIES) {
                    throw WeImportException("The imported project contains too many files")
                }
                if (isSymlink(child)) {
                    throw WeImportException("The imported project contains a symbolic link")
                }
                if (!WePaths.isInside(root, child)) {
                    throw WeImportException("The imported project contains an unsafe file path")
                }
                if (child.isDirectory) {
                    stack.addLast(child to rel)
                } else if (child.isFile) {
                    files++
                    val len = child.length()
                    if (len < 0L || len > WeLimits.MAX_FILE_BYTES) {
                        throw WeImportException("Project file is too large: ${child.name}")
                    }
                    if (len > WeLimits.MAX_TOTAL_BYTES - bytes) {
                        throw WeImportException("The imported project is too large")
                    }
                    bytes += len
                } else {
                    throw WeImportException("The imported project contains an unsupported file: ${child.name}")
                }
            }
        }
        return ProjectScan(files, bytes)
    }

    private data class ProjectScan(val files: Int, val bytes: Long)

    private fun parseProjectJson(root: File, source: String): WeProject {
        val file = safeFileInside(root, "project.json")
            ?: throw WeImportException("$source does not contain project.json")
        return try {
            WeProjectParser.parseFile(file)
        } catch (e: WeImportException) {
            throw e
        } catch (e: IOException) {
            throw WeImportException("Could not read project.json: ${e.message ?: "I/O error"}")
        }
    }

    private fun locateTreeProjectRoot(staging: File): File {
        val rootJson = File(staging, "project.json")
        if (rootJson.isFile && !isSymlink(rootJson)) return staging
        val dirs = try {
            staging.listFiles()
        } catch (_: SecurityException) {
            null
        } ?: emptyArray()
        val candidates = dirs.filter { dir ->
            if (isSymlink(dir) || !dir.isDirectory) return@filter false
            val json = File(dir, "project.json")
            json.isFile && !isSymlink(json) && WePaths.isInside(staging, json)
        }
        return when (candidates.size) {
            1 -> candidates[0]
            0 -> throw WeImportException("No project.json found \u2014 select a Wallpaper Engine project folder")
            else -> throw WeImportException("Multiple projects found \u2014 select one wallpaper project folder")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Container detection (ZIP / PKGM / JSON)

    private enum class Container { ZIP, MPKG, JSON, VIDEO, GIF, UNKNOWN }

    private fun detectContainer(file: File): Container {
        val head = ByteArray(16)
        val n = try {
            FileInputStream(file).use { ins -> readUpTo(ins, head, 0, head.size) }
        } catch (e: IOException) {
            throw WeImportException("Could not read the selected file: ${e.message ?: "I/O error"}")
        }
        if (n >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
            ((head[2] == 0x03.toByte() && head[3] == 0x04.toByte()) ||
                (head[2] == 0x05.toByte() && head[3] == 0x06.toByte()) ||
                (head[2] == 0x07.toByte() && head[3] == 0x08.toByte()))
        ) {
            return Container.ZIP
        }
        if (n >= 8 &&
            head[0] == 8.toByte() && head[1] == 0.toByte() && head[2] == 0.toByte() && head[3] == 0.toByte() &&
            head[4] == 'P'.code.toByte() && head[5] == 'K'.code.toByte() &&
            head[6] == 'G'.code.toByte() && head[7] == 'M'.code.toByte()
        ) {
            return Container.MPKG
        }
        if (n >= 6 && head[0] == 'G'.code.toByte() && head[1] == 'I'.code.toByte() && head[2] == 'F'.code.toByte() &&
            head[3] == '8'.code.toByte() && (head[4] == '7'.code.toByte() || head[4] == '9'.code.toByte()) &&
            head[5] == 'a'.code.toByte()
        ) {
            return Container.GIF
        }
        // Video containers, even when the provider gave no usable name or MIME type. Only accept
        // ISO-BMFF major brands that are video containers: HEIC/AVIF still images also start with
        // an "ftyp" box and must not be imported as videos.
        if (n >= 12 && head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() &&
            head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte()
        ) {
            val brand = String(head, 8, 4, Charsets.ISO_8859_1)
            if (brand in VIDEO_FTYP_BRANDS) return Container.VIDEO
        }
        if (n >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
            head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()
        ) {
            return Container.VIDEO
        }
        if (n >= 12 && head[0] == 'R'.code.toByte() && head[1] == 'I'.code.toByte() &&
            head[2] == 'F'.code.toByte() && head[3] == 'F'.code.toByte() &&
            head[8] == 'A'.code.toByte() && head[9] == 'V'.code.toByte() &&
            head[10] == 'I'.code.toByte() && head[11] == ' '.code.toByte()
        ) {
            return Container.VIDEO
        }
        if (looksLikeJsonObject(file)) return Container.JSON
        return Container.UNKNOWN
    }

    private fun readUpTo(input: InputStream, buf: ByteArray, off: Int, len: Int): Int {
        var total = 0
        while (total < len) {
            val r = input.read(buf, off + total, len - total)
            if (r < 0) break
            if (r == 0) continue
            total += r
        }
        return total
    }

    private fun looksLikeJsonObject(file: File): Boolean {
        return try {
            var result = false
            FileInputStream(file).use { ins ->
                val pre = ByteArray(3)
                var len = readUpTo(ins, pre, 0, 3)
                var pos = 0
                if (len == 3 && pre[0] == 0xEF.toByte() && pre[1] == 0xBB.toByte() && pre[2] == 0xBF.toByte()) {
                    pos = 3
                }
                scan@ while (true) {
                    while (pos < len) {
                        val b = pre[pos++].toInt() and 0xFF
                        if (b == 0x20 || b == 0x09 || b == 0x0A || b == 0x0D) continue
                        result = b == '{'.code
                        break@scan
                    }
                    len = ins.read(pre)
                    if (len <= 0) break
                    pos = 0
                }
            }
            result
        } catch (_: IOException) {
            false
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Library manifest

    private fun loadLibrary(base: File): MutableList<WeWallpaper> {
        val file = File(base, LIBRARY_NAME)
        if (isSymlink(file) || !file.isFile) return ArrayList()
        val text = try {
            val len = file.length()
            if (len < 0L || len > MAX_LIBRARY_BYTES) return ArrayList()
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            return ArrayList()
        }
        return try {
            WeLibraryCodec.decode(text)
                .filter { isSafeId(it.id) }
                .distinctBy { it.id }
                .toMutableList()
        } catch (_: Exception) {
            ArrayList()
        }
    }

    private fun saveLibrary(base: File, items: List<WeWallpaper>) {
        if (!base.isDirectory && !base.mkdirs() && !base.isDirectory) {
            throw WeImportException("Could not prepare wallpaper storage")
        }
        val target = File(base, LIBRARY_NAME)
        val tmp = File(base, "$LIBRARY_NAME.tmp-${UUID.randomUUID()}")
        try {
            val text = WeLibraryCodec.encode(items)
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                try {
                    out.fd.sync()
                } catch (_: Exception) {
                }
            }
            if (!tmp.renameTo(target)) {
                if (target.exists() && !target.delete()) {
                    throw WeImportException("Could not update the wallpaper library")
                }
                if (!tmp.renameTo(target)) {
                    throw WeImportException("Could not update the wallpaper library")
                }
            }
        } catch (e: WeImportException) {
            throw e
        } catch (e: IOException) {
            throw WeImportException("Could not save the wallpaper library: ${e.message ?: "I/O error"}")
        } catch (e: SecurityException) {
            throw WeImportException("Could not save the wallpaper library")
        } finally {
            try {
                if (tmp.exists()) tmp.delete()
            } catch (_: Exception) {
            }
        }
    }

    private fun prepareWorkDirs(base: File): Pair<File, File> {
        if (!base.isDirectory && !base.mkdirs() && !base.isDirectory) {
            throw WeImportException("Could not prepare wallpaper storage")
        }
        val staging = File(base, "staging")
        val tmp = File(base, "tmp")
        ensureDir(staging)
        ensureDir(tmp)
        cleanChildren(staging)
        cleanChildren(tmp)
        return staging to tmp
    }

    private fun ensureDir(dir: File) {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw WeImportException("Could not prepare wallpaper storage")
        }
    }

    private fun cleanChildren(dir: File) {
        val children = try {
            dir.listFiles()
        } catch (_: Exception) {
            null
        } ?: return
        for (child in children) deleteTree(child)
    }

    // ---------------------------------------------------------------------------------------------
    // SAF tree copying

    private class CopyLimits(
        val maxEntries: Int,
        val maxFiles: Int,
        val maxDirs: Int,
        val maxTotalBytes: Long,
        val maxFileBytes: Long,
    ) {
        companion object {
            fun forProject(): CopyLimits = CopyLimits(
                maxEntries = WeLimits.MAX_ENTRIES,
                maxFiles = WeLimits.MAX_ENTRIES,
                maxDirs = WeLimits.MAX_ENTRIES,
                maxTotalBytes = WeLimits.MAX_TOTAL_BYTES,
                maxFileBytes = WeLimits.MAX_FILE_BYTES,
            )
        }
    }

    private class CopyStats {
        var entries = 0
        var files = 0
        var dirs = 0
        var bytes = 0L
    }

    private fun treeDocumentId(uri: Uri, errorMessage: String): String {
        return try {
            DocumentsContract.getTreeDocumentId(uri)
        } catch (_: Exception) {
            throw WeImportException(errorMessage)
        }
    }

    private fun copyTree(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocId: String,
        destDir: File,
        limits: CopyLimits,
        stats: CopyStats,
        depth: Int,
    ) {
        if (depth > MAX_TREE_DEPTH) {
            throw WeImportException("The selected folder is nested too deeply")
        }
        val childrenUri = try {
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        } catch (_: Exception) {
            throw WeImportException("Could not read the selected folder")
        }
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val cursor = try {
            resolver.query(childrenUri, projection, null, null, null)
        } catch (e: SecurityException) {
            throw WeImportException("Could not read the selected folder \u2014 choose it again")
        } catch (_: Exception) {
            throw WeImportException("Could not read the selected folder")
        } ?: throw WeImportException("The selected folder is unavailable")

        try {
            cursor.use { c ->
                val idCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                if (idCol < 0 || nameCol < 0 || mimeCol < 0) {
                    throw WeImportException("Could not read the selected folder")
                }
                while (c.moveToNext()) {
                    val docId = c.getString(idCol)
                        ?: throw WeImportException("A file in the selected folder has no identifier")
                    val rawName = c.getString(nameCol)
                        ?: throw WeImportException("A file in the selected folder has no name")
                    val mime = if (c.isNull(mimeCol)) null else c.getString(mimeCol)
                    val name = WePaths.normalize(rawName)
                    if (name == null || name != rawName || name.indexOf('/') >= 0) {
                        throw WeImportException("The selected folder contains an unsafe file name")
                    }
                    val target = File(destDir, name)
                    if (target.exists() || isSymlink(target)) {
                        throw WeImportException("The selected folder contains duplicate entries: $name")
                    }
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        stats.entries++
                        stats.dirs++
                        if (stats.entries > limits.maxEntries || stats.dirs > limits.maxDirs) {
                            throw WeImportException("The selected folder contains too many folders")
                        }
                        if (!target.mkdir() && !target.isDirectory) {
                            throw WeImportException("Could not create folder: $name")
                        }
                        copyTree(resolver, treeUri, docId, target, limits, stats, depth + 1)
                    } else {
                        stats.entries++
                        stats.files++
                        if (stats.entries > limits.maxEntries || stats.files > limits.maxFiles) {
                            throw WeImportException("The selected folder contains too many files")
                        }
                        val remaining = limits.maxTotalBytes - stats.bytes
                        if (remaining <= 0L) {
                            throw WeImportException("The selected folder is too large")
                        }
                        val cap = minOf(limits.maxFileBytes, remaining)
                        val docUri = try {
                            DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        } catch (_: Exception) {
                            throw WeImportException("Could not read: $name")
                        }
                        val input = try {
                            resolver.openInputStream(docUri)
                        } catch (e: SecurityException) {
                            throw WeImportException("Could not read: $name")
                        } catch (_: Exception) {
                            throw WeImportException("Could not read: $name")
                        } ?: throw WeImportException("Could not read: $name")
                        val copied = input.use { copyStreamToFile(it, target, cap, name) }
                        stats.bytes += copied
                    }
                }
            }
        } catch (e: WeImportException) {
            throw e
        } catch (e: SecurityException) {
            throw WeImportException("Could not read the selected folder \u2014 choose it again")
        } catch (e: IOException) {
            throw WeImportException("Could not read the selected folder: ${e.message ?: "I/O error"}")
        } catch (_: Exception) {
            throw WeImportException("Could not read the selected folder")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Streams, paths and filesystem helpers

    private fun copyUriToFile(
        resolver: ContentResolver,
        uri: Uri,
        dest: File,
        maxBytes: Long,
        label: String,
    ): Long {
        val input = try {
            resolver.openInputStream(uri)
        } catch (e: SecurityException) {
            throw WeImportException("Could not read the selected file \u2014 choose it again")
        } catch (_: Exception) {
            throw WeImportException("Could not open the selected file")
        } ?: throw WeImportException("Could not open the selected file")
        return input.use { copyStreamToFile(it, dest, maxBytes, label) }
    }

    private fun copyStreamToFile(input: InputStream, dest: File, maxBytes: Long, label: String): Long {
        if (maxBytes <= 0L) throw WeImportException("$label is too large")
        var total = 0L
        try {
            FileOutputStream(dest).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    total += n
                    if (total > maxBytes) {
                        throw WeImportException("$label exceeds the size limit")
                    }
                    out.write(buf, 0, n)
                }
                out.flush()
            }
        } catch (e: WeImportException) {
            try {
                if (dest.exists()) dest.delete()
            } catch (_: Exception) {
            }
            throw e
        } catch (e: IOException) {
            try {
                if (dest.exists()) dest.delete()
            } catch (_: Exception) {
            }
            throw WeImportException("Could not copy $label: ${e.message ?: "I/O error"}")
        } catch (e: SecurityException) {
            try {
                if (dest.exists()) dest.delete()
            } catch (_: Exception) {
            }
            throw WeImportException("Could not read $label")
        }
        return total
    }

    private fun safeFileInside(root: File, relative: String?): File? {
        if (relative == null) return null
        val norm = WePaths.normalize(relative) ?: return null
        val direct = File(root, norm.replace('/', File.separatorChar))
        if (isSymlink(direct)) return null
        if (!WePaths.isInside(root, direct)) return null
        return try {
            if (direct.isFile) direct else null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun previewCandidate(dir: File): File? {
        val files = try {
            dir.listFiles()
        } catch (_: SecurityException) {
            null
        } ?: return null
        for (want in PREVIEW_CANDIDATES) {
            val match = files.asSequence()
                .filter { f ->
                    f.name.equals(want, ignoreCase = true) &&
                        f.isFile && !isSymlink(f) &&
                        WePaths.normalize(f.name) == f.name &&
                        WePaths.isInside(dir, f)
                }
                .sortedBy { it.name }
                .firstOrNull()
            if (match != null) return match
        }
        return null
    }

    private fun pickPreviewRel(root: File, declared: String?): String? {
        val norm = declared?.let { WePaths.normalize(it) }
        if (norm != null && safeFileInside(root, norm) != null) return norm
        val candidate = previewCandidate(root) ?: return null
        return WePaths.normalize(candidate.name)
    }

    private fun deleteTree(file: File): Boolean {
        if (isSymlink(file)) {
            return try {
                file.delete()
            } catch (_: Exception) {
                false
            }
        }
        if (!file.exists()) return true
        if (file.isDirectory) {
            val children = try {
                file.listFiles()
            } catch (_: Exception) {
                null
            }
            var ok = children != null
            if (children != null) {
                for (child in children) {
                    if (!deleteTree(child)) ok = false
                }
            }
            return ok && try {
                file.delete()
            } catch (_: Exception) {
                false
            }
        }
        return try {
            file.delete()
        } catch (_: Exception) {
            false
        }
    }

    private fun isSymlink(file: File): Boolean {
        return try {
            Files.isSymbolicLink(file.toPath())
        } catch (_: Exception) {
            false
        }
    }

    private fun isSafeId(id: String): Boolean =
        id.isNotEmpty() && id.length <= 200 && ID_RE.matches(id)

    private fun ensurePrefs(ctx: Context): Context {
        val app = ctx.applicationContext ?: ctx
        Prefs.init(app)
        return app
    }
}
