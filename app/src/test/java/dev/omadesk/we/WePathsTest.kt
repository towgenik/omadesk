package dev.omadesk.we

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WePathsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun normalizePlainAndTrimSpaces() {
        assertEquals("video.mp4", WePaths.normalize("video.mp4"))
        assertEquals("video.mp4", WePaths.normalize("  video.mp4  "))
        assertEquals("folder/sub/file.mp4", WePaths.normalize("folder/sub/file.mp4"))
        assertEquals("a b/c d.txt", WePaths.normalize(" a b/c d.txt "))
    }

    @Test
    fun normalizeBackslashesAndTrailingSlashes() {
        assertEquals("folder/sub/file.mp4", WePaths.normalize("folder\\sub\\file.mp4"))
        assertEquals("folder/sub", WePaths.normalize("folder/sub/"))
        assertEquals("folder", WePaths.normalize("folder///"))
        assertEquals("folder/sub", WePaths.normalize("folder\\sub\\"))
        assertEquals("folder", WePaths.normalize("folder/ /"))
        assertEquals("folder", WePaths.normalize("folder\\ "))
    }

    @Test
    fun normalizeRejectsEmptyAbsoluteDriveAndDotSegments() {
        val bad = listOf(
            "", "   ", "/", "///", "/etc/passwd", "/ a", "\\\\server\\share",
            "C:\\Windows\\x", "c:foo", "foo:bar", ".", "..", "./", "../", "a/../b",
            "a/./b", "a/..", "../evil", "a//b", "a/b//c", "a/.../b/..",
        )
        for (p in bad) {
            assertNull("expected unsafe: [$p]", WePaths.normalize(p))
        }
    }

    @Test
    fun normalizeAllowsTripleDotsAndHiddenNames() {
        assertEquals("a/.../b", WePaths.normalize("a/.../b"))
        assertEquals(".hidden", WePaths.normalize(".hidden"))
        assertEquals("a/.config/x", WePaths.normalize("a/.config/x"))
    }

    @Test
    fun normalizeRejectsControlAndColonCharacters() {
        val bad = listOf(
            "a\u0000b", "a\nb", "a\tb", "a\rb", "a\u007fb", "a\u0085b",
            "\tvideo.mp4", "video.mp4\n", "file:stream", "a/b:c",
        )
        for (p in bad) {
            assertNull("expected control/colon reject: ${p.toByteArray().joinToString()}", WePaths.normalize(p))
        }
    }

    @Test
    fun normalizeAllowsUnicodeAndEmoji() {
        assertEquals("我的壁纸/视频 1.mp4", WePaths.normalize("我的壁纸/视频 1.mp4"))
        assertEquals("emoji/😀.mp4", WePaths.normalize("emoji/😀.mp4"))
        assertEquals("雪/预览图.jpg", WePaths.normalize("雪\\预览图.jpg"))
    }

    @Test
    fun normalizeRejectsUnpairedSurrogates() {
        assertNull(WePaths.normalize("a\uD83Db"))
        assertNull(WePaths.normalize("a\uDE00b"))
        assertNotNull(WePaths.normalize("a\uD83D\uDE00b"))
    }

    @Test
    fun normalizeEnforcesPathByteLimit() {
        assertEquals(1024, WePaths.normalize("a".repeat(1024))!!.length)
        assertNull(WePaths.normalize("a".repeat(1025)))
        assertEquals("é".repeat(512), WePaths.normalize("é".repeat(512)))
        assertNull(WePaths.normalize("é".repeat(513)))
    }

    @Test
    fun resolveWithinReturnsContainedFile() {
        val root = tmp.newFolder("root")
        val target = File(root, "sub/file.txt")
        val resolved = WePaths.resolveWithin(root, "sub\\file.txt")
        assertNotNull(resolved)
        assertEquals(target.canonicalFile, resolved)
        assertTrue(WePaths.isInside(root, resolved!!))
    }

    @Test
    fun resolveWithinDoesNotRequireExistence() {
        val root = tmp.newFolder("root-missing")
        val resolved = WePaths.resolveWithin(root, "not/created/yet.bin")
        assertNotNull(resolved)
        assertEquals(File(root, "not/created/yet.bin").canonicalFile, resolved)
        assertFalse(resolved!!.exists())
    }

    @Test
    fun resolveWithinRejectsUnsafeRelativePaths() {
        val root = tmp.newFolder("root-unsafe")
        assertNull(WePaths.resolveWithin(root, "../outside.txt"))
        assertNull(WePaths.resolveWithin(root, "/etc/passwd"))
        assertNull(WePaths.resolveWithin(root, "C:\\x.txt"))
        assertNull(WePaths.resolveWithin(root, ""))
        assertNull(WePaths.resolveWithin(root, "a/../../b"))
    }

    @Test
    fun resolveWithinRejectsSymlinkEscape() {
        val root = tmp.newFolder("root-link")
        val outside = tmp.newFolder("outside")
        val secret = File(outside, "secret.txt").apply { writeText("secret") }
        createSymlinkOrSkip(File(root, "link"), outside)
        assertNull(WePaths.resolveWithin(root, "link/secret.txt"))
        assertFalse(WePaths.isInside(root, secret))
        // A symlink to a file inside the root remains contained.
        val insideTarget = File(root, "inside.txt").apply { writeText("ok") }
        createSymlinkOrSkip(File(root, "alias.txt"), insideTarget)
        val resolved = WePaths.resolveWithin(root, "alias.txt")
        assertNotNull(resolved)
        assertEquals(insideTarget.canonicalFile, resolved)
    }

    @Test
    fun isInsideUsesComponentBoundariesAndCanonicalPaths() {
        val base = tmp.newFolder("base")
        val root = File(base, "root").apply { mkdirs() }
        val sibling = File(base, "root2").apply { mkdirs() }
        assertFalse(WePaths.isInside(root, root))
        assertTrue(WePaths.isInside(root, File(root, "file.txt")))
        assertTrue(WePaths.isInside(root, File(root, "a/b/c.txt")))
        assertFalse(WePaths.isInside(root, File(sibling, "file.txt")))
        assertFalse(WePaths.isInside(root, base))
        assertFalse(WePaths.isInside(root, sibling))
    }
}
