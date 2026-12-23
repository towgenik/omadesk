package dev.omadesk.we

import java.io.File
import java.io.IOException

object WePaths {
    /**
     * Normalizes an archive/project relative path.
     *
     * Backslashes become '/', surrounding spaces are trimmed, trailing slashes are dropped,
     * and the result must stay a non-empty relative path with no empty, "." or ".." segments,
     * no drive/colon marker, no control characters, and at most [WeLimits.MAX_PATH_BYTES]
     * UTF-8 bytes. Returns null when the path is unsafe or malformed.
     */
    fun normalize(path: String): String? {
        var p = path
        while (true) {
            p = p.trim(' ')
            if (p.isEmpty()) return null
            p = p.replace('\\', '/')
            if (p.startsWith("/")) return null
            if (p.endsWith("/")) {
                p = p.substring(0, p.length - 1)
                continue
            }
            break
        }

        var i = 0
        while (i < p.length) {
            val c = p[i]
            if (c == ':' || Character.isISOControl(c)) return null
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= p.length || !Character.isLowSurrogate(p[i + 1])) return null
                i += 2
                continue
            }
            if (Character.isLowSurrogate(c)) return null
            i++
        }

        var segStart = 0
        while (segStart <= p.length) {
            val slash = p.indexOf('/', segStart)
            val end = if (slash < 0) p.length else slash
            val segment = p.substring(segStart, end)
            if (segment.isEmpty() || segment == "." || segment == "..") return null
            if (slash < 0) break
            segStart = slash + 1
        }

        if (p.toByteArray(Charsets.UTF_8).size > WeLimits.MAX_PATH_BYTES) return null
        return p
    }

    /**
     * Resolves a safe relative path under [root] and verifies canonical containment (including
     * symlinks). Does not require the final file to exist; missing/unsafe paths return null.
     */
    fun resolveWithin(root: File, relative: String): File? {
        val norm = normalize(relative) ?: return null
        return try {
            val rootCanon = root.canonicalFile
            val candidate = File(rootCanon, norm.replace('/', File.separatorChar)).canonicalFile
            if (isInside(rootCanon, candidate)) candidate else null
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        }
    }

    /** True when canonical [candidate] is strictly inside canonical [root]. */
    fun isInside(root: File, candidate: File): Boolean {
        return try {
            val r = root.canonicalFile.toPath()
            val c = candidate.canonicalFile.toPath()
            c != r && c.startsWith(r)
        } catch (e: IOException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }
}

/** Rejects extraction plans where one file path is also the directory prefix of another. */
internal fun validateNoFileDirConflicts(paths: List<String>) {
    if (paths.size < 2) return
    val set = paths.toHashSet()
    for (p in paths) {
        var idx = p.indexOf('/')
        while (idx >= 0) {
            if (p.substring(0, idx) in set) {
                throw WeImportException("archive entry conflicts with file path: $p")
            }
            idx = p.indexOf('/', idx + 1)
        }
    }
}
