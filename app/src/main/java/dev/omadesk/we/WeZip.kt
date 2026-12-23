package dev.omadesk.we

import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

object WeZip {
    private class PlannedEntry(val relative: String, val entry: ZipEntry)

    fun extractProject(
        zipFile: File,
        destDir: File,
        maxEntries: Int = WeLimits.MAX_ENTRIES,
        maxTotal: Long = WeLimits.MAX_TOTAL_BYTES,
        maxFile: Long = WeLimits.MAX_FILE_BYTES,
    ) {
        if (!zipFile.exists() || !zipFile.isFile) {
            throw WeImportException("zip file not found: ${zipFile.name}")
        }
        rejectSpecialEntries(zipFile)
        try {
            ZipFile(zipFile).use { zf ->
                val planned = plan(zf, maxEntries, maxTotal, maxFile)
                extractPlanned(zf, destDir, planned, maxTotal, maxFile)
            }
        } catch (e: WeImportException) {
            throw e
        } catch (e: ZipException) {
            throw WeImportException("invalid zip archive: ${e.message}")
        } catch (e: IOException) {
            throw WeImportException("cannot read zip archive: ${e.message}")
        }
    }

    private fun plan(
        zf: ZipFile,
        maxEntries: Int,
        maxTotal: Long,
        maxFile: Long,
    ): List<PlannedEntry> {
        val all = zf.entries()
        var count = 0
        val seen = HashSet<String>()
        val files = ArrayList<Pair<String, ZipEntry>>()

        while (all.hasMoreElements()) {
            val entry = all.nextElement()
            count++
            if (count > maxEntries) {
                throw WeImportException("zip contains too many entries (limit $maxEntries)")
            }
            val rawName = entry.name ?: throw WeImportException("zip entry has no name")
            val slashName = rawName.replace('\\', '/')
            if (slashName.isEmpty()) throw WeImportException("zip entry has an empty name")
            val norm = WePaths.normalize(rawName)
                ?: throw WeImportException("unsafe zip entry path: ${previewName(rawName)}")
            if (!seen.add(norm)) {
                throw WeImportException("duplicate zip entry: $norm")
            }
            if (entry.isDirectory || slashName.endsWith("/")) continue
            files.add(norm to entry)
        }

        val projectEntries = files.filter { (name, _) ->
            name == "project.json" || name.endsWith("/project.json")
        }
        if (projectEntries.isEmpty()) {
            throw WeImportException("zip does not contain project.json")
        }
        if (projectEntries.size > 1) {
            throw WeImportException("zip contains multiple project.json entries")
        }
        val projectName = projectEntries[0].first
        val prefix: String
        if (projectName == "project.json") {
            prefix = ""
        } else {
            val dirPart = projectName.removeSuffix("project.json") // ends with '/'
            val folder = dirPart.removeSuffix("/")
            if (folder.isEmpty() || folder.contains('/')) {
                throw WeImportException("project.json must be at zip root or inside a single top-level folder")
            }
            prefix = dirPart
        }

        val planned = ArrayList<PlannedEntry>()
        val plannedPaths = ArrayList<String>()
        var declaredTotal = 0L
        for ((name, entry) in files) {
            if (prefix.isNotEmpty() && !name.startsWith(prefix)) continue
            val relative = if (prefix.isEmpty()) name else name.substring(prefix.length)
            if (relative.isEmpty()) throw WeImportException("invalid zip entry under project root")
            val relNorm = WePaths.normalize(relative)
                ?: throw WeImportException("unsafe zip entry path: ${previewName(relative)}")
            val declared = entry.size
            if (declared > maxFile) {
                throw WeImportException("zip entry exceeds per-file size limit: $relNorm")
            }
            if (declared > 0L) {
                if (declared > maxTotal - declaredTotal) {
                    throw WeImportException("zip exceeds total size limit")
                }
                declaredTotal += declared
            }
            planned.add(PlannedEntry(relNorm, entry))
            plannedPaths.add(relNorm)
        }
        validateNoFileDirConflicts(plannedPaths)
        return planned
    }

    private fun extractPlanned(
        zf: ZipFile,
        destDir: File,
        planned: List<PlannedEntry>,
        maxTotal: Long,
        maxFile: Long,
    ) {
        val destRoot = prepareDestDir(destDir)
        val tracker = ExtractionTracker(destRoot)
        var total = 0L
        try {
            for (p in planned) {
                val target = tracker.target(p.relative)
                if (target.isDirectory) {
                    throw WeImportException("extraction path conflict: ${p.relative}")
                }
                tracker.ensureParent(target)
                val input = zf.getInputStream(p.entry)
                tracker.trackFile(target)
                var fileBytes = 0L
                FileOutputStream(target).use { fos ->
                    BufferedInputStream(input).use { ins ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            fileBytes += n
                            if (fileBytes > maxFile) {
                                throw WeImportException("zip entry exceeds per-file size limit: ${p.relative}")
                            }
                            total += n
                            if (total > maxTotal) {
                                throw WeImportException("zip exceeds total size limit")
                            }
                            fos.write(buf, 0, n)
                        }
                    }
                }
            }
        } catch (e: WeImportException) {
            tracker.cleanup()
            throw e
        } catch (e: ZipException) {
            tracker.cleanup()
            throw WeImportException("invalid zip entry data: ${e.message}")
        } catch (e: IOException) {
            tracker.cleanup()
            throw WeImportException("cannot extract zip entry: ${e.message}")
        }
    }

    /**
     * Best-effort central-directory scan for Unix symlink/special-file metadata. Java's ZipEntry
     * does not expose external attributes, so we read them from the central directory directly.
     * Extraction always writes regular files and never creates symlinks; a malformed/unusual
     * central directory (e.g. unsupported zip layout) falls through to ZipFile validation.
     */
    private fun rejectSpecialEntries(zipFile: File) {
        try {
            RandomAccessFile(zipFile, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen < 22L) return
                val scanLen = minOf(fileLen, 22L + 65535L).toInt()
                val tail = ByteArray(scanLen)
                raf.seek(fileLen - scanLen)
                raf.readFully(tail)
                var eocd = -1
                for (i in tail.size - 22 downTo 0) {
                    if (le32u(tail, i) == 0x06054b50L) {
                        val commentLen = le16(tail, i + 20)
                        if (i + 22 + commentLen == tail.size) {
                            eocd = i
                            break
                        }
                    }
                }
                if (eocd < 0) return
                var cdSize = le32u(tail, eocd + 12)
                var cdOffset = le32u(tail, eocd + 16)
                var count = le16(tail, eocd + 10).toLong()
                if (cdOffset == 0xFFFFFFFFL || cdSize == 0xFFFFFFFFL || count == 0xFFFFL) {
                    val loc = eocd - 20
                    if (loc >= 0 && le32u(tail, loc) == 0x07064b50L) {
                        val z64Off = le64(tail, loc + 8)
                        if (z64Off >= 0 && z64Off + 56L <= fileLen) {
                            raf.seek(z64Off)
                            val z = ByteArray(56)
                            raf.readFully(z)
                            if (le32u(z, 0) == 0x06064b50L) {
                                count = le64(z, 32)
                                cdSize = le64(z, 40)
                                cdOffset = le64(z, 48)
                            }
                        }
                    }
                }
                if (cdOffset < 0 || cdSize < 0 || count < 0) return
                if (cdOffset + cdSize > fileLen || cdOffset >= fileLen) return
                val cdEnd = cdOffset + cdSize
                var pos = cdOffset
                var processed = 0L
                val header = ByteArray(46)
                while (pos + 46L <= cdEnd && processed < count) {
                    raf.seek(pos)
                    raf.readFully(header)
                    if (le32u(header, 0) != 0x02014b50L) return
                    val versionMadeBy = le16(header, 4)
                    val nameLen = le16(header, 28)
                    val extraLen = le16(header, 30)
                    val commentLen = le16(header, 32)
                    val externalAttrs = le32u(header, 38)
                    val host = (versionMadeBy ushr 8) and 0xFF
                    if (host == 3 || host == 19) { // Unix / macOS
                        val mode = ((externalAttrs ushr 16) and 0xFFFF).toInt()
                        val type = mode and 0xF000
                        if (type == 0xA000) {
                            throw WeImportException("zip contains a symbolic link entry")
                        }
                        if (type != 0 && type != 0x8000 && type != 0x4000) {
                            throw WeImportException("zip contains an unsupported special file entry")
                        }
                    }
                    pos += 46L + nameLen + extraLen + commentLen
                    processed++
                }
            }
        } catch (e: WeImportException) {
            throw e
        } catch (_: Exception) {
            // Best effort only: ZipFile still validates the archive structure and names.
        }
    }

    private fun le16(b: ByteArray, off: Int): Int {
        return (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
    }

    private fun le32u(b: ByteArray, off: Int): Long {
        return (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)
    }

    private fun le64(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) {
            v = v or ((b[off + i].toLong() and 0xFF) shl (8 * i))
        }
        return v
    }

    private fun previewName(name: String): String {
        val cleaned = name.map { if (it.code < 0x20 || it.code == 0x7F) '?' else it }.joinToString("")
        return if (cleaned.length > 80) cleaned.substring(0, 80) + "..." else cleaned
    }
}
