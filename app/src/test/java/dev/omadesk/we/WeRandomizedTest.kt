package dev.omadesk.we

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

class WeRandomizedTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun randomizedNormalizeInvariants() {
        val rnd = Random(1234)
        val atoms = listOf(
            "a", "b", "video.mp4", "雪", "😀", "...", ".hidden", " ", "-", "_",
            "x".repeat(50), "foo:bar", "..", ".", "", "\u0000", "\n", "\\", "/",
        )
        val root = tmp.newFolder("rand-root")
        var accepted = 0
        repeat(500) {
            val parts = List(rnd.nextInt(5)) { atoms[rnd.nextInt(atoms.size)] }
            val raw = parts.joinToString(if (rnd.nextBoolean()) "/" else "\\")
            val norm = WePaths.normalize(raw)
            if (norm != null) {
                accepted++
                assertFalse(norm.startsWith("/"))
                assertFalse(norm.contains('\\'))
                assertFalse(norm.endsWith("/"))
                assertTrue(norm.isNotEmpty())
                assertEquals(norm, WePaths.normalize(norm))
                assertTrue(norm.toByteArray(Charsets.UTF_8).size <= WeLimits.MAX_PATH_BYTES)
                val segs = norm.split('/')
                assertTrue(segs.none { it.isEmpty() || it == "." || it == ".." })
                assertTrue(norm.none { Character.isISOControl(it) || it == ':' })
                val resolved = WePaths.resolveWithin(root, norm)
                assertNotNull("resolved for [$norm]", resolved)
                assertTrue(WePaths.isInside(root, resolved!!))
            }
        }
        assertTrue("expected a healthy share of accepted paths, got $accepted", accepted > 40)
    }

    @Test
    fun randomizedZipExtractRoundTrip() {
        val rnd = Random(5678)
        val segments = listOf("a", "b", "c", "媒体", "file name", "sub.dir", "x-y")
        repeat(25) { round ->
            val entryMap = LinkedHashMap<String, ByteArray>()
            entryMap["project.json"] = """{"file":"video.mp4"}""".toByteArray(Charsets.UTF_8)
            val used = HashSet<String>(entryMap.keys)
            val extraCount = 1 + rnd.nextInt(8)
            repeat(extraCount) {
                var path: String
                do {
                    val depth = 1 + rnd.nextInt(3)
                    path = List(depth) { segments[rnd.nextInt(segments.size)] }
                        .joinToString("/") + "-" + rnd.nextInt(1000) + ".bin"
                } while (!used.add(path))
                entryMap[path] = ByteArray(rnd.nextInt(2000)) { rnd.nextInt(256).toByte() }
            }
            val zip = File(tmp.root, "rand-$round.zip")
            writeZip(zip, entryMap.map { it.key to it.value }, deflated = rnd.nextBoolean())
            val dest = File(tmp.root, "rand-out-$round")
            WeZip.extractProject(zip, dest)
            for ((p, data) in entryMap) {
                val f = File(dest, p)
                assertTrue("missing extracted $p", f.isFile)
                assertArrayEquals("content mismatch for $p", data, f.readBytes())
            }
        }
    }

    @Test
    fun randomizedMpkgExtractRoundTrip() {
        val rnd = Random(9012)
        val segments = listOf("a", "b", "c", "目录", "name")
        repeat(40) { round ->
            val entries = ArrayList<Pair<String, ByteArray>>()
            val used = HashSet<String>()
            val count = 1 + rnd.nextInt(6)
            while (entries.size < count) {
                val depth = 1 + rnd.nextInt(3)
                val path = List(depth) { segments[rnd.nextInt(segments.size)] }
                    .joinToString("/") + "-" + rnd.nextInt(100) + ".dat"
                if (!used.add(path)) continue
                entries.add(path to ByteArray(rnd.nextInt(500)) { rnd.nextInt(256).toByte() })
            }
            val f = File(tmp.root, "rand-$round.mpkg").apply { writeBytes(buildMpkg(entries)) }
            val listed = WeMpkg.list(f)
            assertEquals(entries.map { it.first }, listed.map { it.name })
            val dest = File(tmp.root, "rand-mpkg-$round")
            WeMpkg.extract(f, dest)
            for ((p, data) in entries) {
                assertArrayEquals("content mismatch for $p", data, File(dest, p).readBytes())
            }
        }
    }
}
