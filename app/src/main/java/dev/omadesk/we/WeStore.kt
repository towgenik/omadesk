package dev.omadesk.we

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import dev.omadesk.config.Prefs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.UUID

/** The resolved on-disk state of the currently selected imported wallpaper. */
data class WeActive(
    val item: WeWallpaper,
    val dir: File,
    /** For SCENE: scene.pkg if present, else the declared entry; for VIDEO/WEB: declared entry; null otherwise. */
    val entryFile: File?,
    /** Declared preview if present and safe, else the first preview.* candidate at the project root. */
    val previewFile: File?,
    /** dir/scene.pkg when present. */
    val scenePkgFile: File?,
    /** Shared imported assets directory when it exists and has at least one file. */
    val assetsDir: File?,
)

/**
 * On-device storage and SAF importer for user-owned Wallpaper Engine projects.
 *
 * Everything lives under app-private storage (`files/we`): `library.json` is the manifest, each
 * project is extracted into `projects/<id>/`, and the optional shared `assets` tree lives in
 * `assets/`. Imports are validated through the pure [dev.omadesk.we] core, run synchronously
 * (callers dispatch to a background thread), and are committed atomically with the manifest
 * written last. No network access and no storage permissions outside the picked SAF URIs.
 */
object WeStore {
    private const val LIBRARY_NAME = "library.json"
    private const val MAX_LIBRARY_BYTES = 32L * 1024 * 1024

    private const val MAX_ASSET_FILES = 60_000
    private const val MAX_ASSET_DIRS = 20_000
    private const val MAX_ASSET_ENTRIES = MAX_ASSET_FILES + MAX_ASSET_DIRS
    private const val MAX_ASSET_TOTAL_BYTES = 4L * 1024 * 1024 * 1024
    private const val MAX_ASSET_FILE_BYTES = 512L * 1024 * 1024
    private const val MAX_TREE_DEPTH = 64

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
     * Decoded library manifest; missing or corrupt manifests yield an empty list.
     *
     * Reads are lock-free: the manifest is only ever replaced atomically by renaming a completed
     * temp file, so main-thread callers never block behind a long import holding the write lock.
     */
    fun library(ctx: Context): List<WeWallpaper> {
        ensurePrefs(ctx)
        return loadLibrary(File(Prefs.files, "we")).toList()
    }

    /** Active imported wallpaper, or null when nothing is selected or its files are missing. */
    fun active(ctx: Context): WeActive? {
        ensurePrefs(ctx)
        val id = try {
            Prefs.weWallpaper
        } catch (_: Exception) {
            return null
        }.trim()
        if (!isSafeId(id)) return null
        val item = library(ctx).firstOrNull { it.id == id } ?: return null
        val dir = dirOf(ctx, id) ?: return null
        val scenePkgFile = safeFileInside(dir, "scene.pkg")
        val entryFile = when (item.type) {
            WeType.SCENE -> scenePkgFile ?: safeFileInside(dir, item.entry)
            WeType.VIDEO, WeType.WEB -> safeFileInside(dir, item.entry)
            else -> null
        }
        val previewFile = safeFileInside(dir, item.preview) ?: previewCandidate(dir)
        val assets = assetsDir(ctx).let { if (hasFiles(it)) it else null }
        return WeActive(
            item = item,
            dir = dir,
            entryFile = entryFile,
            previewFile = previewFile,
            scenePkgFile = scenePkgFile,
            assetsDir = assets,
        )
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
     * Imports a Wallpaper Engine ZIP, .mpkg or single project.json document picked via SAF.
     * Blocking: call from a background thread. Rejects a bare project.json with a clear message.
     */
    fun importDocument(ctx: Context, uri: Uri): WeWallpaper {
        val app = ensurePrefs(ctx)
        return synchronized(lock) {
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
                val spec = when (detectContainer(temp)) {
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
                        "project payload is missing — import the whole folder or a ZIP/.mpkg"
                    )
                    Container.UNKNOWN -> throw WeImportException(
                        "Unsupported file — choose a Wallpaper Engine project folder, ZIP, or .mpkg"
                    )
                }
                finishImport(base, spec)
            } catch (e: WeImportException) {
                throw e
            } catch (e: SecurityException) {
                throw WeImportException("Could not read the selected file — choose it again")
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

    /**
     * Copies a SAF folder tree into staging and imports its single Wallpaper Engine project.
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
                throw WeImportException("Could not read the selected folder — choose it again")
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
     * same project.json validation, platform/type rejection, symlink scan, atomic move and
     * library manifest update as SAF imports. The source folder must be a real directory
     * inside `Prefs.files` but outside the library, staging, temp and assets trees.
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
        val app = ensurePrefs(ctx)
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
                val protectedDirs = listOf("projects", "staging", "tmp", "assets")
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
                val spec = if (rawSpec.workshopId == null && fallback != null) {
                    Spec(
                        root = rawSpec.root,
                        title = rawSpec.title,
                        type = rawSpec.type,
                        entry = rawSpec.entry,
                        preview = rawSpec.preview,
                        description = rawSpec.description,
                        tags = rawSpec.tags,
                        workshopId = fallback,
                        origin = rawSpec.origin,
                    )
                } else {
                    rawSpec
                }
                finishImport(base, spec)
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
        val value = raw?.trim()?.lowercase() ?: ""
        return if (ORIGIN_RE.matches(value)) value else "steam"
    }

    /** Removes a project from the library and deletes its private directory. */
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

    /** Shared Wallpaper Engine `assets` directory inside private storage (may not exist yet). */
    fun assetsDir(ctx: Context): File {
        ensurePrefs(ctx)
        return File(Prefs.files, "we/assets")
    }

    /** True when the shared assets directory exists and contains at least one regular file. */
    fun hasAssets(ctx: Context): Boolean {
        ensurePrefs(ctx)
        return hasFiles(File(Prefs.files, "we/assets"))
    }

    /**
     * Copies Wallpaper Engine's shared `assets` folder tree into private storage, replacing any
     * previously imported assets atomically. Returns the number of files copied. Blocking.
     */
    fun importAssetsTree(ctx: Context, uri: Uri): Int {
        val app = ensurePrefs(ctx)
        return synchronized(lock) {
            val base = File(Prefs.files, "we")
            val (stagingRoot, _) = prepareWorkDirs(base)
            val staging = File(stagingRoot, UUID.randomUUID().toString())
            try {
                if (!staging.mkdirs() && !staging.isDirectory) {
                    throw WeImportException("Could not prepare asset storage")
                }
                val treeId = treeDocumentId(uri, "Choose the Wallpaper Engine assets folder")
                val stats = CopyStats()
                copyTree(
                    resolver = app.contentResolver,
                    treeUri = uri,
                    parentDocId = treeId,
                    destDir = staging,
                    limits = CopyLimits.forAssets(),
                    stats = stats,
                    depth = 0,
                )
                if (stats.files <= 0) {
                    throw WeImportException("No files found in the selected assets folder")
                }
                if (!base.isDirectory && !base.mkdirs() && !base.isDirectory) {
                    throw WeImportException("Could not prepare storage")
                }
                val assets = File(base, "assets")
                val backup = File(base, "assets.old-${UUID.randomUUID()}")
                val hadAssets = assets.exists() || isSymlink(assets)
                if (hadAssets) {
                    if (!assets.renameTo(backup)) {
                        throw WeImportException("Could not replace the existing assets folder")
                    }
                }
                if (!staging.renameTo(assets)) {
                    if (hadAssets) {
                        try {
                            backup.renameTo(assets)
                        } catch (_: Exception) {
                        }
                    }
                    throw WeImportException("Could not save the assets folder")
                }
                deleteTree(backup)
                cleanAssetBackups(base)
                Prefs.weRevision = Prefs.weRevision + 1
                stats.files
            } catch (e: WeImportException) {
                throw e
            } catch (e: SecurityException) {
                throw WeImportException("Could not read the selected folder — choose it again")
            } catch (e: IOException) {
                throw WeImportException("Could not import assets: ${e.message ?: "I/O error"}")
            } catch (e: Exception) {
                throw WeImportException("Could not import assets: ${e.message ?: "unexpected error"}")
            } finally {
                deleteTree(staging)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Import staging and validation

    private class Spec(
        val root: File,
        val title: String,
        val type: WeType,
        val entry: String,
        val preview: String?,
        val description: String,
        val tags: List<String>,
        val workshopId: String?,
        val origin: String,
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
        WeMpkg.extract(
            file = mpkg,
            destDir = staging,
            maxEntries = WeLimits.MAX_ENTRIES,
            maxTotal = WeLimits.MAX_TOTAL_BYTES,
            maxFile = WeLimits.MAX_FILE_BYTES,
        )
        val mp4 = safeFileInside(staging, "wallpaper.mp4")
        if (mp4 != null) {
            val parsed = try {
                val json = safeFileInside(staging, "project.json")
                if (json != null) WeProjectParser.parseFile(json) else null
            } catch (_: Exception) {
                null
            }
            val preview = pickPreviewRel(staging, parsed?.preview)
            return Spec(
                root = staging,
                title = parsed?.title?.trim()?.takeIf { it.isNotEmpty() } ?: "Wallpaper Engine export",
                type = WeType.VIDEO,
                entry = "wallpaper.mp4",
                preview = preview,
                description = parsed?.description ?: "",
                tags = parsed?.tags ?: emptyList(),
                workshopId = parsed?.workshopId,
                origin = "mpkg",
            )
        }
        val project = parseProjectJson(staging, "The .mpkg package")
        val entryExists = safeFileInside(staging, project.file) != null
        val previewExists = resolvePreviewFile(staging, project.preview) != null
        val scenePkgExists = safeFileInside(staging, "scene.pkg") != null
        if (!entryExists && !previewExists && !scenePkgExists) {
            throw WeImportException("The .mpkg package has no usable entry file or preview")
        }
        return specFromProject(staging, project, "mpkg")
    }

    private fun finishImport(base: File, spec: Spec): WeWallpaper {
        when (spec.type) {
            WeType.APPLICATION -> throw WeImportException("Application wallpapers are not supported")
            WeType.UNKNOWN -> throw WeImportException(
                "Unsupported wallpaper type — only video, web, and scene wallpapers can be imported"
            )
            WeType.VIDEO, WeType.WEB, WeType.SCENE -> Unit
        }
        val scan = scanProject(spec.root)
        val entry = WePaths.normalize(spec.entry)
            ?: throw WeImportException("The project has an invalid entry file path")
        val entryFile = safeFileInside(spec.root, entry)
        val previewFile = resolvePreviewFile(spec.root, spec.preview)
        val scenePkg = safeFileInside(spec.root, "scene.pkg")
        when (spec.type) {
            WeType.VIDEO, WeType.WEB -> {
                if (entryFile == null) {
                    throw WeImportException("The project's entry file is missing: $entry")
                }
            }
            WeType.SCENE -> {
                if (scenePkg == null && entryFile == null && previewFile == null) {
                    throw WeImportException("The scene project has no scene.pkg, entry file, or preview image")
                }
            }
            else -> Unit
        }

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
            preview = spec.preview?.let { WePaths.normalize(it) },
            description = spec.description,
            tags = spec.tags,
            workshopId = spec.workshopId,
            origin = spec.origin,
            importedAt = System.currentTimeMillis(),
            bytes = scan.bytes,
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
            0 -> throw WeImportException("No project.json found — select a Wallpaper Engine project folder")
            else -> throw WeImportException("Multiple projects found — select one wallpaper project folder")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Container detection (ZIP / PKGM / JSON)

    private enum class Container { ZIP, MPKG, JSON, UNKNOWN }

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
        recoverAssetBackup(base)
        if (File(base, "assets").isDirectory) cleanAssetBackups(base)
        return staging to tmp
    }

    private fun recoverAssetBackup(base: File) {
        try {
            val assets = File(base, "assets")
            if (assets.exists() || isSymlink(assets)) return
            val backups = base.listFiles()
                ?.filter { it.name.startsWith("assets.old-") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            if (backups.isNotEmpty()) {
                backups[0].renameTo(assets)
            }
        } catch (_: Exception) {
        }
    }

    private fun cleanAssetBackups(base: File) {
        try {
            base.listFiles()?.forEach { entry ->
                if (entry.name.startsWith("assets.old-")) {
                    deleteTree(entry)
                }
            }
        } catch (_: Exception) {
        }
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

            fun forAssets(): CopyLimits = CopyLimits(
                maxEntries = MAX_ASSET_ENTRIES,
                maxFiles = MAX_ASSET_FILES,
                maxDirs = MAX_ASSET_DIRS,
                maxTotalBytes = MAX_ASSET_TOTAL_BYTES,
                maxFileBytes = MAX_ASSET_FILE_BYTES,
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
            throw WeImportException("Could not read the selected folder — choose it again")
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
            throw WeImportException("Could not read the selected folder — choose it again")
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
            throw WeImportException("Could not read the selected file — choose it again")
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

    private fun resolvePreviewFile(dir: File, declared: String?): File? =
        safeFileInside(dir, declared) ?: previewCandidate(dir)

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

    private fun hasFiles(dir: File): Boolean {
        if (isSymlink(dir) || !dir.isDirectory) return false
        val stack = ArrayDeque<File>()
        stack.addLast(dir)
        var visited = 0
        while (stack.isNotEmpty()) {
            val cur = stack.removeLast()
            if (++visited > 200_000) return false
            val children = try {
                cur.listFiles()
            } catch (_: Exception) {
                null
            } ?: continue
            for (child in children) {
                if (isSymlink(child)) continue
                if (child.isFile) return true
                if (child.isDirectory) stack.addLast(child)
            }
        }
        return false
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
