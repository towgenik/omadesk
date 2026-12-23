package dev.omadesk.we

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

object WeMpkg {
    data class Entry(val name: String, val offset: Long, val size: Long)

    private class RawEntry(val name: String, val offset: Long, val size: Long)

    fun list(
        file: File,
        maxEntries: Int = WeLimits.MAX_ENTRIES,
        maxTotal: Long = WeLimits.MAX_TOTAL_BYTES,
        maxFile: Long = WeLimits.MAX_FILE_BYTES,
    ): List<Entry> {
        if (!file.exists() || !file.isFile) {
            throw WeImportException("mpkg file not found: ${file.name}")
        }
        return try {
            RandomAccessFile(file, "r").use { raf ->
                readEntries(raf, maxEntries, maxTotal, maxFile)
            }
        } catch (e: WeImportException) {
            throw e
        } catch (e: IOException) {
            throw WeImportException("cannot read mpkg: ${e.message}")
        }
    }

    fun extract(
        file: File,
        destDir: File,
        maxEntries: Int = WeLimits.MAX_ENTRIES,
        maxTotal: Long = WeLimits.MAX_TOTAL_BYTES,
        maxFile: Long = WeLimits.MAX_FILE_BYTES,
    ) {
        if (!file.exists() || !file.isFile) {
            throw WeImportException("mpkg file not found: ${file.name}")
        }
        try {
            RandomAccessFile(file, "r").use { raf ->
                val entries = readEntries(raf, maxEntries, maxTotal, maxFile)
                extractEntries(raf, entries, destDir, maxTotal, maxFile)
            }
        } catch (e: WeImportException) {
            throw e
        } catch (e: IOException) {
            throw WeImportException("mpkg extraction failed: ${e.message}")
        }
    }

    private fun readEntries(
        raf: RandomAccessFile,
        maxEntries: Int,
        maxTotal: Long,
        maxFile: Long,
    ): List<Entry> {
        val fileLen = raf.length()
        if (fileLen < 16L) throw WeImportException("mpkg file is truncated")
        raf.seek(0)
        val magicLen = readU32(raf)
        if (magicLen != 8L) throw WeImportException("unsupported mpkg magic length: $magicLen")
        val magic = readExact(raf, 8)
        if (magic[0] != 'P'.code.toByte() || magic[1] != 'K'.code.toByte() ||
            magic[2] != 'G'.code.toByte() || magic[3] != 'M'.code.toByte()
        ) {
            throw WeImportException("unsupported mpkg magic (expected PKGM)")
        }
        val count = readU32(raf)
        if (count > maxEntries.toLong()) {
            throw WeImportException("mpkg contains too many entries (limit $maxEntries)")
        }
        if (count > (fileLen - raf.filePointer) / 13L) {
            throw WeImportException("mpkg entry table is truncated")
        }

        val names = HashSet<String>()
        val raw = ArrayList<RawEntry>(count.toInt())
        var declaredTotal = 0L
        for (i in 0 until count.toInt()) {
            val nameLen = readU32(raf)
            if (nameLen <= 0L || nameLen > WeLimits.MAX_PATH_BYTES.toLong()) {
                throw WeImportException("invalid mpkg entry name length: $nameLen")
            }
            if (nameLen > fileLen - raf.filePointer) {
                throw WeImportException("mpkg entry table is truncated")
            }
            val nameBytes = readExact(raf, nameLen.toInt())
            val rawName = decodeUtf8(nameBytes)
            val norm = WePaths.normalize(rawName)
                ?: throw WeImportException("unsafe mpkg entry name")
            if (!names.add(norm)) {
                throw WeImportException("duplicate mpkg entry: $norm")
            }
            val offset = readU32(raf)
            val size = readU32(raf)
            if (size > maxFile) {
                throw WeImportException("mpkg entry exceeds per-file size limit: $norm")
            }
            if (size > 0L) {
                if (size > maxTotal - declaredTotal) {
                    throw WeImportException("mpkg exceeds total size limit")
                }
                declaredTotal += size
            }
            raw.add(RawEntry(norm, offset, size))
        }

        val dataStart = raf.filePointer
        if (dataStart > fileLen) throw WeImportException("mpkg entry table is truncated")
        val dataLength = fileLen - dataStart
        val out = ArrayList<Entry>(raw.size)
        val entryNames = ArrayList<String>(raw.size)
        for (e in raw) {
            // The package table stores each offset relative to the first data byte after the
            // header (matching PKGV/PKGM readers such as RePKG and AzPepoze's unpack.cpp).
            // Expose the absolute file offset in Entry while rejecting anything that would
            // read outside the data section (no offset can point into the header).
            if (e.offset > dataLength) {
                throw WeImportException("mpkg entry offset is outside file: ${e.name}")
            }
            if (e.size > dataLength - e.offset) {
                throw WeImportException("mpkg entry extends past end of file: ${e.name}")
            }
            out.add(Entry(e.name, dataStart + e.offset, e.size))
            entryNames.add(e.name)
        }
        validateNoFileDirConflicts(entryNames)
        return out
    }

    private fun extractEntries(
        raf: RandomAccessFile,
        entries: List<Entry>,
        destDir: File,
        maxTotal: Long,
        maxFile: Long,
    ) {
        val destRoot = prepareDestDir(destDir)
        val tracker = ExtractionTracker(destRoot)
        var total = 0L
        try {
            for (entry in entries) {
                val target = tracker.target(entry.name)
                if (target.isDirectory) {
                    throw WeImportException("extraction path conflict: ${entry.name}")
                }
                tracker.ensureParent(target)
                tracker.trackFile(target)
                raf.seek(entry.offset)
                var remaining = entry.size
                var fileBytes = 0L
                BufferedOutputStream(FileOutputStream(target)).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (remaining > 0L) {
                        val want = minOf(buf.size.toLong(), remaining).toInt()
                        val n = raf.read(buf, 0, want)
                        if (n < 0) {
                            throw WeImportException("mpkg entry is truncated: ${entry.name}")
                        }
                        if (n == 0) continue
                        fileBytes += n
                        if (fileBytes > maxFile) {
                            throw WeImportException("mpkg entry exceeds per-file size limit: ${entry.name}")
                        }
                        total += n
                        if (total > maxTotal) {
                            throw WeImportException("mpkg exceeds total size limit")
                        }
                        out.write(buf, 0, n)
                        remaining -= n
                    }
                }
            }
        } catch (e: WeImportException) {
            tracker.cleanup()
            throw e
        } catch (e: IOException) {
            tracker.cleanup()
            throw WeImportException("cannot extract mpkg entry: ${e.message}")
        }
    }

    private fun readU32(raf: RandomAccessFile): Long {
        val b = readExact(raf, 4)
        return (b[0].toLong() and 0xFF) or
            ((b[1].toLong() and 0xFF) shl 8) or
            ((b[2].toLong() and 0xFF) shl 16) or
            ((b[3].toLong() and 0xFF) shl 24)
    }

    private fun readExact(raf: RandomAccessFile, count: Int): ByteArray {
        if (count < 0 || count.toLong() > raf.length() - raf.filePointer) {
            throw WeImportException("mpkg file is truncated")
        }
        val b = ByteArray(count)
        try {
            raf.readFully(b)
        } catch (e: java.io.EOFException) {
            throw WeImportException("mpkg file is truncated")
        }
        return b
    }

    private fun decodeUtf8(bytes: ByteArray): String {
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            throw WeImportException("mpkg entry name is not valid UTF-8")
        }
    }
}
