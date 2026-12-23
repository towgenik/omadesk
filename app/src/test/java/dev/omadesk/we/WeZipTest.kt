package dev.omadesk.we

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32

class WeZipTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val projectJson = """{"title":"Clip","type":"video","file":"video.mp4"}""".toByteArray(Charsets.UTF_8)
    private val videoBytes = ByteArray(500) { (it % 251).toByte() }

    @Test
    fun extractsRootProjectWithNestedFiles() {
        val zip = File(tmp.root, "root.zip")
        writeZip(
            zip,
            listOf(
                "project.json" to projectJson,
                "video.mp4" to videoBytes,
                "materials/preview.jpg" to "jpegdata".toByteArray(),
            ),
        )
        val dest = File(tmp.root, "out")
        WeZip.extractProject(zip, dest)
        assertArrayEquals(projectJson, File(dest, "project.json").readBytes())
        assertArrayEquals(videoBytes, File(dest, "video.mp4").readBytes())
        assertEquals("jpegdata", File(dest, "materials/preview.jpg").readText())
        val parsed = WeProjectParser.parseFile(File(dest, "project.json"))
        assertEquals(WeType.VIDEO, parsed.type)
        assertEquals("Clip", parsed.title)
    }

    @Test
    fun extractsNestedSingleFolderProjectAndStripsPrefix() {
        val zip = File(tmp.root, "nested.zip")
        writeZip(
            zip,
            listOf(
                "MyWall/" to ByteArray(0),
                "MyWall/project.json" to projectJson,
                "MyWall/video.mp4" to videoBytes,
                "MyWall/sub/preview.jpg" to "jpg".toByteArray(),
                "MyWallProjectile/evil.txt" to "should-not-extract".toByteArray(),
                "readme.txt" to "outside".toByteArray(),
            ),
        )
        val dest = File(tmp.root, "nested-out")
        WeZip.extractProject(zip, dest)
        assertArrayEquals(projectJson, File(dest, "project.json").readBytes())
        assertArrayEquals(videoBytes, File(dest, "video.mp4").readBytes())
        assertEquals("jpg", File(dest, "sub/preview.jpg").readText())
        assertFalse(File(dest, "MyWall").exists())
        assertFalse(File(dest, "MyWallProjectile").exists())
        assertFalse(File(dest, "readme.txt").exists())
        assertFalse(File(dest, "evil.txt").exists())
    }

    @Test
    fun nestedProjectOnlyExtractsFilesUnderItsFolderPrefix() {
        val zip = File(tmp.root, "nested2.zip")
        writeZip(
            zip,
            listOf(
                "Wrapper/project.json" to projectJson,
                "Wrapper/video.mp4" to videoBytes,
                "other.txt" to "x".toByteArray(),
                "Wrapper2/other.txt" to "y".toByteArray(),
            ),
        )
        val dest = File(tmp.root, "out2")
        WeZip.extractProject(zip, dest)
        assertEquals(setOf("project.json", "video.mp4"), dest.list()!!.toSet())
    }

    @Test
    fun rejectsMultipleOrDeepProjectJsonEntries() {
        val cases = listOf(
            listOf("project.json" to projectJson, "sub/project.json" to projectJson),
            listOf("a/project.json" to projectJson, "b/project.json" to projectJson),
            listOf("a/b/project.json" to projectJson, "a/b/video.mp4" to videoBytes),
        )
        for ((idx, entries) in cases.withIndex()) {
            val zip = File(tmp.root, "multi-$idx.zip")
            writeZip(zip, entries)
            val dest = File(tmp.root, "multi-out-$idx")
            val e = expectWeImport { WeZip.extractProject(zip, dest) }
            assertTrue(e.message!!.contains("project.json"))
            assertFalse(dest.exists())
        }
    }

    @Test
    fun rejectsZipWithoutProjectJsonOrEmptyOrInvalidArchive() {
        val noProject = File(tmp.root, "no-project.zip")
        writeZip(noProject, listOf("video.mp4" to videoBytes))
        val dest = File(tmp.root, "no-out")
        assertTrue(expectWeImport { WeZip.extractProject(noProject, dest) }.message!!.contains("project.json"))
        assertFalse(dest.exists())

        val empty = File(tmp.root, "empty.zip")
        writeZip(empty, emptyList())
        expectWeImport { WeZip.extractProject(empty, dest) }

        val corrupt = File(tmp.root, "corrupt.zip")
        corrupt.writeText("this is not a zip archive")
        expectWeImport { WeZip.extractProject(corrupt, dest) }

        expectWeImport { WeZip.extractProject(File(tmp.root, "missing.zip"), dest) }
        assertFalse(dest.exists())
    }

    @Test
    fun rejectsTraversalAbsoluteAndMalformedEntryNames() {
        val badNames = listOf(
            "../evil.txt",
            "sub/../../evil.txt",
            "/abs.txt",
            "C:/evil.txt",
            "..\\evil.txt",
            "a//b.txt",
            "a/./b.txt",
            "a\u0000b.txt",
        )
        for ((idx, bad) in badNames.withIndex()) {
            val zip = File(tmp.root, "bad-$idx.zip")
            writeRawZip(
                zip,
                listOf(
                    RawZipEntry("project.json", projectJson),
                    RawZipEntry(bad, "evil".toByteArray()),
                ),
            )
            val dest = File(tmp.root, "bad-out-$idx")
            expectWeImport("bad zip name [$bad]") { WeZip.extractProject(zip, dest) }
            assertFalse("dest should not be created for [$bad]", dest.exists())
            assertFalse(File(tmp.root, "evil.txt").exists())
            assertFalse(File(tmp.root.parentFile, "evil.txt").exists())
        }

        val dirTraversal = File(tmp.root, "bad-dir.zip")
        writeRawZip(
            dirTraversal,
            listOf(
                RawZipEntry("project.json", projectJson),
                RawZipEntry("../escape/", ByteArray(0)),
            ),
        )
        expectWeImport { WeZip.extractProject(dirTraversal, File(tmp.root, "bad-dir-out")) }
    }

    @Test
    fun rejectsDuplicateEntryNames() {
        val zip = File(tmp.root, "dup.zip")
        writeRawZip(
            zip,
            listOf(
                RawZipEntry("project.json", projectJson),
                RawZipEntry("video.mp4", "one".toByteArray()),
                RawZipEntry("video.mp4", "two".toByteArray()),
            ),
        )
        val dest = File(tmp.root, "dup-out")
        expectWeImport { WeZip.extractProject(zip, dest) }
        assertFalse(dest.exists())

        val normalizedDup = File(tmp.root, "dup-norm.zip")
        writeRawZip(
            normalizedDup,
            listOf(
                RawZipEntry("project.json", projectJson),
                RawZipEntry("sub\\a.txt", "one".toByteArray()),
                RawZipEntry("sub/a.txt", "two".toByteArray()),
            ),
        )
        expectWeImport { WeZip.extractProject(normalizedDup, dest) }
    }

    @Test
    fun rejectsFileDirectoryPathConflicts() {
        val cases = listOf(
            listOf(
                RawZipEntry("project.json", projectJson),
                RawZipEntry("a", "x".toByteArray()),
                RawZipEntry("a/b.txt", "y".toByteArray()),
            ),
            listOf(
                RawZipEntry("project.json", projectJson),
                RawZipEntry("a/b/c.txt", "y".toByteArray()),
                RawZipEntry("a/b", "x".toByteArray()),
            ),
        )
        for ((idx, entries) in cases.withIndex()) {
            val zip = File(tmp.root, "conflict-$idx.zip")
            writeRawZip(zip, entries)
            val dest = File(tmp.root, "conflict-out-$idx")
            expectWeImport { WeZip.extractProject(zip, dest) }
            assertFalse(dest.exists())
        }
    }

    @Test
    fun enforcesEntryCountLimitIncludingDirectories() {
        val zip = File(tmp.root, "entries.zip")
        writeZip(
            zip,
            listOf(
                "project.json" to projectJson,
                "video.mp4" to videoBytes,
                "dir/" to ByteArray(0),
            ),
        )
        val dest = File(tmp.root, "entries-out")
        assertTrue(expectWeImport { WeZip.extractProject(zip, dest, maxEntries = 2) }.message!!.contains("too many entries"))
        assertFalse(dest.exists())
        // Exactly the limit is accepted (directory entry skipped, files extracted).
        WeZip.extractProject(zip, dest, maxEntries = 3)
        assertTrue(File(dest, "project.json").exists())
        assertTrue(File(dest, "video.mp4").exists())
    }

    @Test
    fun enforcesPerFileAndTotalLimits() {
        val zip = File(tmp.root, "limits.zip")
        writeZip(
            zip,
            listOf(
                "project.json" to projectJson,
                "video.mp4" to videoBytes,
                "other.bin" to ByteArray(150) { 7 },
            ),
        )
        val destFile = File(tmp.root, "limit-file-out")
        assertTrue(expectWeImport { WeZip.extractProject(zip, destFile, maxFile = 100) }.message!!.contains("per-file"))
        assertFalse(destFile.exists())

        val destTotal = File(tmp.root, "limit-total-out")
        val totalLimit = projectJson.size + 100L // video=500, other=150 => exceeds
        val e = expectWeImport { WeZip.extractProject(zip, destTotal, maxTotal = totalLimit) }
        assertTrue(e.message!!.contains("total"))
        assertFalse(destTotal.exists())

        // Generous limits succeed.
        val destOk = File(tmp.root, "limit-ok-out")
        WeZip.extractProject(zip, destOk, maxEntries = 100, maxTotal = 10_000, maxFile = 1000)
        assertArrayEquals(videoBytes, File(destOk, "video.mp4").readBytes())
    }

    @Test
    fun rejectsLyingHeaderDeflateBombByStreamedCountingAndCleansUp() {
        val big = ByteArray(5000) { 0 }
        val compressed = rawDeflate(big)
        val zip = File(tmp.root, "bomb.zip")
        writeRawZip(
            zip,
            listOf(
                RawZipEntry("project.json", projectJson),
                RawZipEntry(
                    name = "bomb.bin",
                    data = big,
                    method = 8,
                    compressedData = compressed,
                    declaredUncompressed = 1L,
                    declaredCompressed = compressed.size.toLong(),
                    crc = CRC32().also { it.update(big) }.value,
                ),
            ),
        )
        val dest = File(tmp.root, "bomb-out")
        val e = expectWeImport { WeZip.extractProject(zip, dest, maxFile = 1000, maxTotal = 1_000_000) }
        assertTrue(e.message!!.contains("limit"))
        // Cleanup removed already-extracted project.json and the partial bomb file.
        assertEquals(0, dest.listFiles()?.size ?: 0)
    }

    @Test
    fun rejectsSymlinkAndSpecialEntriesViaUnixExternalAttributes() {
        val symlinkZip = File(tmp.root, "symlink.zip")
        writeRawZip(
            symlinkZip,
            listOf(
                RawZipEntry("project.json", projectJson, versionMadeBy = 0x0314, externalAttrs = 0x81A40000L),
                RawZipEntry("link", "target".toByteArray(), versionMadeBy = 0x0314, externalAttrs = 0xA1FF0000L),
            ),
        )
        val dest = File(tmp.root, "symlink-out")
        val e = expectWeImport { WeZip.extractProject(symlinkZip, dest) }
        assertTrue(e.message!!.contains("symbolic link"))
        assertFalse(dest.exists())

        val fifoZip = File(tmp.root, "fifo.zip")
        writeRawZip(
            fifoZip,
            listOf(
                RawZipEntry("project.json", projectJson, versionMadeBy = 0x0314, externalAttrs = 0x81A40000L),
                RawZipEntry("pipe", ByteArray(0), versionMadeBy = 0x0314, externalAttrs = 0x11A40000L),
            ),
        )
        assertTrue(expectWeImport { WeZip.extractProject(fifoZip, dest) }.message!!.contains("special"))
    }

    @Test
    fun acceptsUnixRegularAndDirectoryAttributes() {
        val zip = File(tmp.root, "unix-ok.zip")
        writeRawZip(
            zip,
            listOf(
                RawZipEntry("project.json", projectJson, versionMadeBy = 0x0314, externalAttrs = 0x81A40000L),
                RawZipEntry("dir/", ByteArray(0), versionMadeBy = 0x0314, externalAttrs = 0x41ED0000L),
                RawZipEntry("dir/video.mp4", videoBytes, versionMadeBy = 0x0314, externalAttrs = 0x81A40000L),
            ),
        )
        val dest = File(tmp.root, "unix-ok-out")
        WeZip.extractProject(zip, dest)
        assertArrayEquals(projectJson, File(dest, "project.json").readBytes())
        assertArrayEquals(videoBytes, File(dest, "dir/video.mp4").readBytes())
    }

    @Test
    fun extractsUnicodeNamesAndNestedDirectoriesInNewDest() {
        val zip = File(tmp.root, "unicode.zip")
        val name = "视频/预览 图片.jpg"
        writeZip(
            zip,
            listOf(
                "project.json" to projectJson,
                name to "图片数据".toByteArray(Charsets.UTF_8),
            ),
        )
        val dest = File(tmp.root, "deep/nested/out")
        WeZip.extractProject(zip, dest)
        assertEquals("图片数据", File(dest, "视频/预览 图片.jpg").readText(Charsets.UTF_8))
        assertTrue(dest.isDirectory)
    }

    @Test
    fun rejectsDestinationFileAndSymlinkEscapeInDest() {
        val zip = File(tmp.root, "escape.zip")
        writeZip(
            zip,
            listOf(
                "project.json" to projectJson,
                "sub/evil.txt" to "evil".toByteArray(),
            ),
        )
        val destAsFile = File(tmp.root, "dest-file").apply { writeText("x") }
        expectWeImport { WeZip.extractProject(zip, destAsFile) }

        val dest = File(tmp.root, "dest-link")
        dest.mkdirs()
        val outside = tmp.newFolder("outside-dest")
        createSymlinkOrSkip(File(dest, "sub"), outside)
        val e = expectWeImport { WeZip.extractProject(zip, dest) }
        assertTrue(e.message!!.contains("unsafe"))
        assertFalse(File(outside, "evil.txt").exists())
        // Previously written project.json was rolled back.
        assertFalse(File(dest, "project.json").exists())
    }
}
