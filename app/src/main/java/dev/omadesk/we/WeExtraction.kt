package dev.omadesk.we

import java.io.File
import java.io.IOException

/** Tracks files/directories created during extraction so failures can be rolled back. */
internal class ExtractionTracker(val destRoot: File) {
    private val files = ArrayList<File>()
    private val dirs = ArrayList<File>()

    fun target(relative: String): File {
        return WePaths.resolveWithin(destRoot, relative)
            ?: throw WeImportException("unsafe extraction path: $relative")
    }

    fun trackFile(file: File) {
        files.add(file)
    }

    fun ensureParent(target: File) {
        val parent = target.parentFile ?: throw WeImportException("invalid extraction target")
        if (parent.isDirectory) return
        val missing = ArrayList<File>()
        var cur: File? = parent
        while (cur != null && !cur.exists()) {
            missing.add(cur)
            cur = cur.parentFile
        }
        if (cur != null && !cur.isDirectory) {
            throw WeImportException("extraction path conflict: ${parent.name}")
        }
        for (dir in missing.asReversed()) {
            if (!WePaths.isInside(destRoot, dir)) {
                throw WeImportException("unsafe extraction directory")
            }
            if (!dir.mkdir() && !dir.isDirectory) {
                throw WeImportException("cannot create extraction directory: ${dir.name}")
            }
            dirs.add(dir)
        }
        if (!parent.isDirectory) throw WeImportException("extraction path conflict: ${parent.name}")
    }

    fun cleanup() {
        for (f in files.asReversed()) {
            try {
                if (f.isFile) f.delete()
            } catch (_: Exception) {
            }
        }
        for (d in dirs.asReversed()) {
            try {
                if (d.isDirectory) d.delete()
            } catch (_: Exception) {
            }
        }
    }
}

internal fun prepareDestDir(destDir: File): File {
    val root = try {
        destDir.canonicalFile
    } catch (e: IOException) {
        throw WeImportException("invalid destination directory: ${e.message}")
    }
    if (root.exists()) {
        if (!root.isDirectory) throw WeImportException("destination is not a directory")
    } else {
        if (!root.mkdirs() && !root.isDirectory) {
            throw WeImportException("cannot create destination directory")
        }
    }
    return root
}
