package dev.omadesk.we

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class WeMpkgTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val projectJson = """{"title":"Pack","type":"video","file":"video.mp4"}""".toByteArray(Charsets.UTF_8)
    private val videoBytes = ByteArray(300) { (it * 7 % 256).toByte() }

    private fun sampleEntries(): List<Pair<String, ByteArray>> = listOf(
        "project.json" to projectJson,
        "video.mp4" to videoBytes,
        "sub/preview.jpg" to "preview".toByteArray(),
    )

    private fun writeMpkgFile(name: String, bytes: ByteArray): File {
        val f = File(tmp.root, name)
        f.writeBytes(bytes)
        return f
    }

    @Test
    fun listReadsEntriesWithOffsetsRelativeToData() {
        val bytes = buildMpkg(sampleEntries())
        val f = writeMpkgFile("ok.mpkg", bytes)
        val entries = WeMpkg.list(f)
        assertEquals(listOf("project.json", "video.mp4", "sub/preview.jpg"), entries.map { it.name })
        assertEquals(listOf(projectJson.size.toLong(), videoBytes.size.toLong(), "preview".length.toLong()), entries.map { it.size })
        val dataStart = 4L + 8L + 4L + (4L + "project.json".length + 8L) +
            (4L + "video.mp4".length + 8L) + (4L + "sub/preview.jpg".length + 8L)
        // The file table stores offsets relative to dataStart; list() exposes absolute offsets.
        assertEquals(dataStart, entries[0].offset)
        assertEquals(dataStart + projectJson.size, entries[1].offset)
        assertEquals(dataStart + projectJson.size + videoBytes.size, entries[2].offset)
        assertEquals(bytes.size.toLong(), entries[2].offset + entries[2].size)
        // Verify the raw table really contains 0 for the first entry (relative offset).
        val firstOffsetAt = 4L + 8L + 4L + 4L + "project.json".length
        val rawFirst = (bytes[firstOffsetAt.toInt()].toLong() and 0xFF) or
            ((bytes[firstOffsetAt.toInt() + 1].toLong() and 0xFF) shl 8) or
            ((bytes[firstOffsetAt.toInt() + 2].toLong() and 0xFF) shl 16) or
            ((bytes[firstOffsetAt.toInt() + 3].toLong() and 0xFF) shl 24)
        assertEquals(0L, rawFirst)
    }

    @Test
    fun extractWritesExactFilesIntoNestedDestination() {
        val f = writeMpkgFile("extract.mpkg", buildMpkg(sampleEntries()))
        val dest = File(tmp.root, "out/nested")
        WeMpkg.extract(f, dest)
        assertArrayEquals(projectJson, File(dest, "project.json").readBytes())
        assertArrayEquals(videoBytes, File(dest, "video.mp4").readBytes())
        assertEquals("preview", File(dest, "sub/preview.jpg").readText())
        assertEquals(WeType.VIDEO, WeProjectParser.parseFile(File(dest, "project.json")).type)
    }

    @Test
    fun extractIntoExistingEmptyDirectoryAndZeroSizeEntry() {
        val f = writeMpkgFile(
            "zero.mpkg",
            buildMpkg(listOf("empty.txt" to ByteArray(0), "a.bin" to byteArrayOf(1, 2, 3))),
        )
        val entries = WeMpkg.list(f)
        assertEquals(0L, entries[0].size)
        assertEquals(0L, entries[0].offset - 4L - 8L - 4L - (4L + "empty.txt".length + 8L) - (4L + "a.bin".length + 8L))
        val dest = tmp.newFolder("existing-dest")
        WeMpkg.extract(f, dest)
        assertEquals(0L, File(dest, "empty.txt").length())
        assertArrayEquals(byteArrayOf(1, 2, 3), File(dest, "a.bin").readBytes())
    }

    @Test
    fun acceptsPkgmPrefixAndNormalizesBackslashNames() {
        val f1 = writeMpkgFile(
            "v13.mpkg",
            buildMpkg(listOf("folder\\file.txt" to "hi".toByteArray()), magic = "PKGM0013".toByteArray(Charsets.US_ASCII)),
        )
        val entries = WeMpkg.list(f1)
        assertEquals("folder/file.txt", entries.single().name)
        val dest = File(tmp.root, "v13-out")
        WeMpkg.extract(f1, dest)
        assertEquals("hi", File(dest, "folder/file.txt").readText())

        val f2 = writeMpkgFile(
            "custom.mpkg",
            buildMpkg(listOf("a.txt" to "a".toByteArray()), magic = "PKGMtest".toByteArray(Charsets.US_ASCII)),
        )
        assertEquals("a.txt", WeMpkg.list(f2).single().name)
    }

    @Test
    fun rejectsInvalidMagicLengthAndPrefix() {
        val cases = listOf(
            buildMpkg(listOf("a" to byteArrayOf(1)), magic = "PKGV0014".toByteArray(Charsets.US_ASCII)),
            buildMpkg(listOf("a" to byteArrayOf(1)), magic = "PKGM0014".toByteArray(Charsets.US_ASCII), magicLen = 7),
            buildMpkg(listOf("a" to byteArrayOf(1)), magic = "PKGM00145".toByteArray(Charsets.US_ASCII), magicLen = 9),
            buildMpkg(listOf("a" to byteArrayOf(1)), magic = "XXXX0014".toByteArray(Charsets.US_ASCII)),
        )
        for ((idx, bytes) in cases.withIndex()) {
            val f = writeMpkgFile("badmagic-$idx.mpkg", bytes)
            expectWeImport { WeMpkg.list(f) }
            expectWeImport { WeMpkg.extract(f, File(tmp.root, "badmagic-out-$idx")) }
        }
    }

    @Test
    fun rejectsTruncatedHeaderAndTable() {
        val full = buildMpkg(sampleEntries())
        val truncations = listOf(0, 3, 4, 11, 15, 16, 20, 30, full.size - 1)
        for ((idx, size) in truncations.withIndex()) {
            if (size >= full.size) continue
            val f = writeMpkgFile("trunc-$idx.mpkg", full.copyOf(size))
            expectWeImport("truncated size $size") { WeMpkg.list(f) }
        }
        val missing = File(tmp.root, "missing.mpkg")
        expectWeImport { WeMpkg.list(missing) }
        expectWeImport { WeMpkg.extract(missing, File(tmp.root, "missing-out")) }
    }

    @Test
    fun rejectsBadNameLengthsAndTruncatedNames() {
        fun customHeaderWithRawTable(table: ByteArray, count: Long = 1): ByteArray {
            val out = ByteArrayOutputStream()
            writeU32(out, 8)
            out.write("PKGM0014".toByteArray(Charsets.US_ASCII))
            writeU32(out, count)
            out.write(table)
            return out.toByteArray()
        }

        // nameLen = 0xFFFFFFFF -> rejected before allocation.
        val nameLenHuge = ByteArrayOutputStream().apply {
            writeU32(this, 0xFFFFFFFFL)
            writeU32(this, 0)
            writeU32(this, 0)
        }.toByteArray()
        expectWeImport { WeMpkg.list(writeMpkgFile("namelen-huge.mpkg", customHeaderWithRawTable(nameLenHuge))) }

        // nameLen = 1025 > MAX_PATH_BYTES.
        val nameLenOver = ByteArrayOutputStream().apply {
            writeU32(this, 1025)
            write(ByteArray(1025) { 'a'.code.toByte() })
            writeU32(this, 0)
            writeU32(this, 0)
        }.toByteArray()
        expectWeImport { WeMpkg.list(writeMpkgFile("namelen-over.mpkg", customHeaderWithRawTable(nameLenOver))) }

        // nameLen = 0.
        val nameLenZero = ByteArrayOutputStream().apply {
            writeU32(this, 0)
            writeU32(this, 0)
            writeU32(this, 0)
        }.toByteArray()
        expectWeImport { WeMpkg.list(writeMpkgFile("namelen-zero.mpkg", customHeaderWithRawTable(nameLenZero))) }

        // nameLen = 10 but only 2 bytes follow.
        val nameTruncated = ByteArrayOutputStream().apply {
            writeU32(this, 10)
            write(byteArrayOf('a'.code.toByte(), 'b'.code.toByte()))
        }.toByteArray()
        expectWeImport { WeMpkg.list(writeMpkgFile("name-truncated.mpkg", customHeaderWithRawTable(nameTruncated))) }

        // count huge: rejected by entry limit / table size check.
        expectWeImport { WeMpkg.list(writeMpkgFile("count-huge.mpkg", customHeaderWithRawTable(ByteArray(0), count = 0xFFFFFFFFL))) }
        expectWeImport { WeMpkg.list(writeMpkgFile("count-trunc.mpkg", customHeaderWithRawTable(ByteArray(0), count = 5))) }
    }

    @Test
    fun rejectsInvalidUtf8Name() {
        val table = ByteArrayOutputStream().apply {
            writeU32(this, 2)
            write(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
            writeU32(this, 16)
            writeU32(this, 0)
        }.toByteArray()
        val out = ByteArrayOutputStream()
        writeU32(out, 8)
        out.write("PKGM0014".toByteArray(Charsets.US_ASCII))
        writeU32(out, 1)
        out.write(table)
        val f = writeMpkgFile("bad-utf8.mpkg", out.toByteArray())
        assertTrue(expectWeImport { WeMpkg.list(f) }.message!!.contains("UTF-8"))
    }

    @Test
    fun rejectsUnsafeAndDuplicateNames() {
        val unsafe = listOf("../evil.txt", "/abs.txt", "C:\\x.txt", "a/./b", "a//b", "a\u0000b")
        for ((idx, name) in unsafe.withIndex()) {
            val f = writeMpkgFile("unsafe-$idx.mpkg", buildMpkg(listOf(name to byteArrayOf(1))))
            expectWeImport("unsafe name [$name]") { WeMpkg.list(f) }
        }
        val dup1 = writeMpkgFile(
            "dup1.mpkg",
            buildMpkg(listOf("a.txt" to "1".toByteArray(), "a.txt" to "2".toByteArray())),
        )
        expectWeImport { WeMpkg.list(dup1) }
        val dupNorm = writeMpkgFile(
            "dupnorm.mpkg",
            buildMpkg(listOf("sub\\a.txt" to "1".toByteArray(), "sub/a.txt" to "2".toByteArray())),
        )
        expectWeImport { WeMpkg.list(dupNorm) }
    }

    @Test
    fun rejectsInvalidOffsetsAndSizes() {
        fun raw(offset: Long, size: Long, data: ByteArray = ByteArray(8)): ByteArray {
            val out = ByteArrayOutputStream()
            writeU32(out, 8)
            out.write("PKGM0014".toByteArray(Charsets.US_ASCII))
            writeU32(out, 1)
            val name = "a.bin".toByteArray(Charsets.UTF_8)
            writeU32(out, name.size.toLong())
            out.write(name)
            writeU32(out, offset)
            writeU32(out, size)
            out.write(data)
            return out.toByteArray()
        }
        // Header + table is 4+8+4 + 4+5+8 = 33 bytes; stored offsets are relative to data start (33).
        val dataStart = 33L
        val good = tmp.newFile("good-offset.mpkg").apply { writeBytes(raw(offset = 0, size = 4)) }
        val goodEntry = WeMpkg.list(good).single()
        assertEquals(dataStart, goodEntry.offset)
        assertEquals(4L, goodEntry.size)

        val cases = mapOf(
            "past-eof-offset" to raw(offset = 9, size = 0),
            "past-eof-end" to raw(offset = 0, size = 9),
            "huge-offset" to raw(offset = 0xFFFFFFF0L, size = 1),
            "huge-size" to raw(offset = 0, size = 0xFFFFFFFFL),
            "span-overflow" to raw(offset = 0xFFFFFFF0L, size = 0x20),
        )
        for ((name, bytes) in cases) {
            val f = writeMpkgFile("offset-$name.mpkg", bytes)
            expectWeImport("offset case $name") { WeMpkg.list(f) }
        }
        // Zero-size entry at EOF is valid (relative offset == data length).
        val atEof = tmp.newFile("zero-eof.mpkg").apply { writeBytes(raw(0, 0, ByteArray(0))) }
        val e = WeMpkg.list(atEof).single()
        assertEquals(0L, e.size)
        assertEquals(dataStart, e.offset)
    }

    @Test
    fun enforcesLimitsWithOptionalParameters() {
        val f = writeMpkgFile("limits.mpkg", buildMpkg(sampleEntries()))
        expectWeImport { WeMpkg.list(f, maxEntries = 2) }
        expectWeImport { WeMpkg.list(f, maxFile = 100) }
        expectWeImport { WeMpkg.list(f, maxTotal = 200) }
        expectWeImport { WeMpkg.extract(f, File(tmp.root, "lim-out"), maxEntries = 2) }
        expectWeImport { WeMpkg.extract(f, File(tmp.root, "lim-out"), maxFile = 100) }
        expectWeImport { WeMpkg.extract(f, File(tmp.root, "lim-out"), maxTotal = 200) }
        // Exactly at limits passes.
        val entries = WeMpkg.list(f, maxEntries = 3, maxFile = 300, maxTotal = 400)
        assertEquals(3, entries.size)
    }

    @Test
    fun rejectsFileDirectoryConflictAndCleansUpOnSymlinkEscape() {
        val conflict = writeMpkgFile(
            "conflict.mpkg",
            buildMpkg(listOf("a" to "x".toByteArray(), "a/b.txt" to "y".toByteArray())),
        )
        expectWeImport { WeMpkg.list(conflict) }

        val f = writeMpkgFile("escape.mpkg", buildMpkg(sampleEntries()))
        val dest = File(tmp.root, "mpkg-dest-link")
        dest.mkdirs()
        val outside = tmp.newFolder("mpkg-outside")
        createSymlinkOrSkip(File(dest, "sub"), outside)
        val e = expectWeImport { WeMpkg.extract(f, dest) }
        assertTrue(e.message!!.contains("unsafe"))
        assertFalse(File(outside, "preview.jpg").exists())
        // Previously extracted files were rolled back.
        assertFalse(File(dest, "project.json").exists())
        assertFalse(File(dest, "video.mp4").exists())
    }

    @Test
    fun rejectsDestinationFile() {
        val f = writeMpkgFile("destfile.mpkg", buildMpkg(listOf("a.txt" to "a".toByteArray())))
        val destFile = File(tmp.root, "dest-file").apply { writeText("x") }
        expectWeImport { WeMpkg.extract(f, destFile) }
    }
}
