package dev.omadesk.we

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class WeMediaTest {
    @Test
    fun extensionOfHandlesCaseDotsAndSeparators() {
        assertEquals("mp4", WeMedia.extensionOf("a.MP4"))
        assertEquals("gz", WeMedia.extensionOf("a.tar.gz"))
        assertEquals("gif", WeMedia.extensionOf("dir\\x.gif"))
        assertEquals("mp4", WeMedia.extensionOf("dir/y.Mp4"))
        assertEquals("", WeMedia.extensionOf(".hidden"))
        assertEquals("", WeMedia.extensionOf("noext"))
        assertEquals("", WeMedia.extensionOf("ends."))
        assertEquals("", WeMedia.extensionOf(""))
    }

    @Test
    fun kindForNameMapsVideosAndGifs() {
        for (ext in listOf("mp4", "m4v", "webm", "mkv", "mov", "avi")) {
            assertEquals("extension $ext", WeType.VIDEO, WeMedia.kindForName("clip.$ext"))
        }
        assertEquals(WeType.GIF, WeMedia.kindForName("anim.GIF"))
        assertNull(WeMedia.kindForName("photo.jpg"))
        assertNull(WeMedia.kindForName("doc.txt"))
        assertNull(WeMedia.kindForName("noext"))
    }

    @Test
    fun kindForMimeMapsVideoAndGifOnly() {
        assertEquals(WeType.VIDEO, WeMedia.kindForMime("video/mp4"))
        assertEquals(WeType.VIDEO, WeMedia.kindForMime("Video/WebM; charset=x"))
        assertEquals(WeType.GIF, WeMedia.kindForMime("image/gif"))
        assertNull(WeMedia.kindForMime("image/png"))
        assertNull(WeMedia.kindForMime("application/zip"))
        assertNull(WeMedia.kindForMime(null))
    }

    @Test
    fun resolveKindPrefersExtensionThenMime() {
        assertEquals(WeType.GIF, WeMedia.resolveKind("a.gif", "video/mp4"))
        assertEquals(WeType.VIDEO, WeMedia.resolveKind("a.mp4", "image/gif"))
        assertEquals(WeType.VIDEO, WeMedia.resolveKind("noext", "video/mp4"))
        assertEquals(WeType.GIF, WeMedia.resolveKind("noext", "image/gif"))
        assertNull(WeMedia.resolveKind("a.jpg", "image/jpeg"))
        assertNull(WeMedia.resolveKind("noext", null))
    }

    @Test
    fun extensionForCanonicalizesSupportedFiles() {
        assertEquals("mp4", WeMedia.extensionFor("a.MP4", null))
        assertEquals("gif", WeMedia.extensionFor("a.GIF", "video/mp4"))
        assertEquals("webm", WeMedia.extensionFor("noext", "video/webm"))
        assertEquals("mkv", WeMedia.extensionFor("noext", "video/x-matroska"))
        assertEquals("mov", WeMedia.extensionFor("noext", "video/quicktime"))
        assertEquals("avi", WeMedia.extensionFor("noext", "video/x-msvideo"))
        assertEquals("m4v", WeMedia.extensionFor("noext", "video/mp4v-es"))
        assertEquals("gif", WeMedia.extensionFor("noext", "image/gif"))
        assertEquals("mp4", WeMedia.extensionFor("noext", "video/mp4"))
        assertNull(WeMedia.extensionFor("a.jpg", "image/jpeg"))
        assertNull(WeMedia.extensionFor("noext", null))
    }

    @Test
    fun titleFromFileNameStripsExtensionAndTrims() {
        assertEquals("My Clip", WeMedia.titleFromFileName("My Clip.mp4"))
        assertEquals("archive.tar", WeMedia.titleFromFileName("archive.tar.gz"))
        assertEquals("anim", WeMedia.titleFromFileName("dir/anim.gif"))
        assertEquals("Untitled", WeMedia.titleFromFileName("   .mp4"))
        assertEquals("Untitled", WeMedia.titleFromFileName(""))
        assertEquals(".hidden", WeMedia.titleFromFileName(".hidden"))
    }

    @Test
    fun extensionAndMimeClassificationAreLocaleIndependent() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("gif", WeMedia.extensionOf("ANIM.GIF"))
            assertEquals(WeType.GIF, WeMedia.kindForName("ANIM.GIF"))
            assertEquals(WeType.VIDEO, WeMedia.kindForMime("VIDEO/MP4"))
            assertEquals("gif", WeMedia.extensionFor("a.GIF", null))
        } finally {
            Locale.setDefault(old)
        }
    }
}
