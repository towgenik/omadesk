package dev.omadesk.steam

import okio.Path.Companion.toPath
import okio.buffer
import okio.use
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class ContainedFileSystemTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun assertEscapes(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IOException) {
            threw = true
        }
        assertTrue("expected an IOException for escaping path", threw)
    }

    @Test
    fun writesAndMovesInsideRootWork() {
        val root = tmp.newFolder("root")
        val fs = ContainedFileSystem(root)
        val dir = File(root, "nested/dir").absolutePath.toPath()
        fs.createDirectories(dir)
        val target = File(root, "nested/dir/a.txt").absolutePath.toPath()
        fs.sink(target).buffer().use { it.writeUtf8("hello") }
        assertEquals("hello", File(root, "nested/dir/a.txt").readText())

        val moved = File(root, "nested/dir/b.txt").absolutePath.toPath()
        fs.atomicMove(target, moved)
        assertFalse(File(root, "nested/dir/a.txt").exists())
        assertEquals("hello", File(root, "nested/dir/b.txt").readText())
        assertEquals(File(root, "nested/dir/b.txt").canonicalFile, fs.toResolvedFile(moved))
    }

    @Test
    fun rejectsAbsoluteOutsideParentTraversalAndSymlinkEscape() {
        val root = tmp.newFolder("root")
        val outside = tmp.newFolder("outside")
        val fs = ContainedFileSystem(root)

        assertEscapes {
            fs.sink(File(outside, "escape.txt").absolutePath.toPath()).buffer().use { it.writeUtf8("x") }
        }
        assertFalse(File(outside, "escape.txt").exists())

        assertEscapes {
            fs.sink((root.absolutePath + "/../outside/dotdot.txt").toPath()).buffer().use { it.writeUtf8("x") }
        }
        assertFalse(File(outside, "dotdot.txt").exists())

        assertEscapes {
            fs.createDirectories(File(outside, "dir").absolutePath.toPath())
        }
        assertEscapes {
            fs.toResolvedFile(File(outside, "x").absolutePath.toPath())
        }
        assertEscapes {
            fs.delete(File(outside, "whatever").absolutePath.toPath())
        }

        val link = File(root, "link")
        try {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
        } catch (_: Throwable) {
            return // symlinks unavailable on this filesystem; other containment checks ran above
        }
        assertEscapes {
            fs.sink(File(link, "via-link.txt").absolutePath.toPath()).buffer().use { it.writeUtf8("x") }
        }
        assertFalse(File(outside, "via-link.txt").exists())
        assertEscapes {
            fs.toResolvedFile(File(link, "via-link.txt").absolutePath.toPath())
        }
    }
}
