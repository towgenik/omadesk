package dev.omadesk.we

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class WeLibraryCodecTest {
    private fun sampleItems(): List<WeWallpaper> = listOf(
        WeWallpaper(
            id = "id-1",
            title = "My \"quoted\" \\ title",
            type = WeType.VIDEO,
            entry = "media/video.mp4",
            preview = "preview.jpg",
            description = "line1\nline2\t\u0001",
            tags = listOf("tag1", "tag 2", "雪"),
            workshopId = "123456789",
            origin = "zip",
            importedAt = 1_700_000_000_000L,
            bytes = 123_456_789L,
            favorite = true,
            durationMs = 12_000L,
            width = 1920,
            height = 1080,
        ),
        WeWallpaper(
            id = "id-2",
            title = "GIF",
            type = WeType.GIF,
            entry = "wallpaper.gif",
            preview = null,
            description = "",
            tags = emptyList(),
            workshopId = null,
            origin = "file",
            importedAt = 0L,
            bytes = 0L,
            width = 320,
            height = 200,
        ),
        WeWallpaper(
            id = "id-3",
            title = "Legacy scene",
            type = WeType.UNSUPPORTED,
            entry = "scene.pkg",
            preview = "pics/p.png",
            description = "desc",
            tags = listOf("a", "b"),
            workshopId = null,
            origin = "mpkg",
            importedAt = 5L,
            bytes = 10L,
        ),
    )

    @Test
    fun roundTripPreservesAllFields() {
        val items = sampleItems()
        assertEquals(items, WeLibraryCodec.decode(WeLibraryCodec.encode(items)))
    }

    @Test
    fun encodeIsDeterministicWithStableKeyOrder() {
        val items = sampleItems()
        val a = WeLibraryCodec.encode(items)
        val b = WeLibraryCodec.encode(items)
        assertEquals(a, b)
        assertEquals("[]", WeLibraryCodec.encode(emptyList()))
        val expectedOrder = listOf(
            "\"id\"", "\"title\"", "\"type\"", "\"entry\"", "\"preview\"", "\"description\"",
            "\"tags\"", "\"workshopId\"", "\"origin\"", "\"importedAt\"", "\"bytes\"",
            "\"favorite\"", "\"durationMs\"", "\"width\"", "\"height\"",
        )
        var last = -1
        for (key in expectedOrder) {
            val idx = a.indexOf(key)
            assertTrue("missing $key", idx > last)
            last = idx
        }
        assertTrue(a.contains("\"description\":\"line1\\nline2\\t\\u0001\""))
        assertTrue(a.contains("\"preview\":null"))
        assertTrue(a.contains("\"workshopId\":null"))
        assertTrue(a.contains("\"favorite\":true"))
        assertTrue(a.contains("\"durationMs\":12000"))
        assertTrue(a.contains("\"width\":1920"))
    }

    @Test
    fun decodeReturnsEmptyListForCorruptOrNonArrayRoots() {
        val bad = listOf(
            "", "   ", "not json", "{", "[", "{}", "123", "null", "true", "\"str\"",
            "[1,2", "{\"items\":[]}", "[{\"id\":\"x\"}",
        )
        for (text in bad) {
            assertTrue("for text[$text]", WeLibraryCodec.decode(text).isEmpty())
        }
    }

    @Test
    fun decodeFiltersInvalidEntriesAndKeepsValidOnes() {
        val text = """
            [
              {"id":"ok1","title":"Good One","type":"video","entry":"media\\video.mp4","preview":"p.jpg",
               "description":"d","tags":["t"],"workshopId":"9","origin":"zip","importedAt":10,"bytes":20},
              1, "x", null, [],
              {"title":"Missing Id","type":"video","entry":"a.mp4"},
              {"id":"","title":"Blank Id","type":"video","entry":"a.mp4"},
              {"id":"no-title","type":"video","entry":"a.mp4"},
              {"id":"blank-title","title":"  ","type":"video","entry":"a.mp4"},
              {"id":"no-entry","title":"T","type":"video"},
              {"id":"bad-entry","title":"T","type":"video","entry":"../evil.mp4"},
              {"id":"abs-entry","title":"T","type":"video","entry":"/abs.mp4"},
              {"id":"bad-type","title":"T","type":"bogus","entry":"a.mp4"},
              {"id":"numeric-type","title":"T","type":5,"entry":"a.mp4"},
              {"id":"ok2","title":"Legacy Scene","type":"Scene","entry":"scene.pkg"},
              {"id":"ok3","title":"Legacy Web","type":"web","entry":"index.html","bytes":7},
              {"id":"ok4","title":"Legacy App","type":"APPLICATION","entry":"run.exe"},
              {"id":"ok5","title":"Legacy Unknown","type":"unknown","entry":"file.xyz"}
            ]
        """.trimIndent()
        val out = WeLibraryCodec.decode(text)
        assertEquals(listOf("ok1", "ok2", "ok3", "ok4", "ok5"), out.map { it.id })
        assertEquals("media/video.mp4", out[0].entry)
        assertEquals("p.jpg", out[0].preview)
        assertEquals(listOf("t"), out[0].tags)
        assertEquals("9", out[0].workshopId)
        assertEquals("zip", out[0].origin)
        assertEquals(10L, out[0].importedAt)
        assertEquals(20L, out[0].bytes)
        assertFalse(out[0].favorite)
        for (legacy in out.drop(1)) {
            assertEquals(WeType.UNSUPPORTED, legacy.type)
            assertFalse(legacy.favorite)
            assertEquals("folder", legacy.origin)
        }
        assertEquals("scene.pkg", out[1].entry)
        assertEquals(7L, out[2].bytes)
    }

    @Test
    fun decodeToleratesWrongOptionalFieldTypes() {
        val text = """
            [{"id":"t","title":"T","type":"WEB","entry":"index.html","preview":123,
              "description":["x"],"tags":[" a ",5,null,"a","","b"],"workshopId":true,
              "origin":"weird","importedAt":-5,"bytes":"12","favorite":"yes",
              "durationMs":-5,"width":"12","height":true}]
        """.trimIndent()
        val w = WeLibraryCodec.decode(text).single()
        assertEquals(WeType.UNSUPPORTED, w.type)
        assertNull(w.preview)
        assertEquals("", w.description)
        assertEquals(listOf("a", "b"), w.tags)
        assertNull(w.workshopId)
        assertEquals("folder", w.origin)
        assertEquals(0L, w.importedAt)
        assertEquals(0L, w.bytes)
        assertFalse(w.favorite)
        assertEquals(0L, w.durationMs)
        assertEquals(0, w.width)
        assertEquals(0, w.height)
    }

    @Test
    fun decodeAcceptsTypeNamesAndLabelsCaseInsensitively() {
        val json = """
            [
              {"id":"1","title":"a","type":"video","entry":"a.mp4"},
              {"id":"2","title":"b","type":"gif","entry":"b.gif"},
              {"id":"3","title":"c","type":"Web","entry":"c.html"},
              {"id":"4","title":"d","type":"SCENE","entry":"d.pkg"},
              {"id":"5","title":"e","type":"Application","entry":"e.exe"},
              {"id":"6","title":"f","type":"unknown","entry":"f.bin"},
              {"id":"7","title":"g","type":"Unsupported","entry":"g.bin"}
            ]
        """.trimIndent()
        assertEquals(
            listOf(
                WeType.VIDEO, WeType.GIF, WeType.UNSUPPORTED, WeType.UNSUPPORTED,
                WeType.UNSUPPORTED, WeType.UNSUPPORTED, WeType.UNSUPPORTED,
            ),
            WeLibraryCodec.decode(json).map { it.type },
        )
    }

    @Test
    fun decodeNormalizesPathsAndNumericFields() {
        val text = """
            [{"id":"n","title":" N ","type":"video","entry":"folder\\clip.mp4","preview":"pics\\p.jpg",
              "workshopId":42,"importedAt":1234.0,"bytes":1.0,"origin":"mpkg","durationMs":5000.0,
              "width":640.0,"height":400}]
        """.trimIndent()
        val out = WeLibraryCodec.decode(text)
        assertEquals("folder/clip.mp4", out[0].entry)
        assertEquals("pics/p.jpg", out[0].preview)
        assertEquals("42", out[0].workshopId)
        assertEquals(1234L, out[0].importedAt)
        assertEquals(1L, out[0].bytes)
        assertEquals("mpkg", out[0].origin)
        assertEquals(" N ", out[0].title)
        assertEquals(5000L, out[0].durationMs)
        assertEquals(640, out[0].width)
        assertEquals(400, out[0].height)

        val second = WeLibraryCodec.decode(
            """[{"id":"m","title":"M","type":"video","entry":"a.mp4","workshopId":1.5,"bytes":1.5,"importedAt":"x"},
                {"id":"k","title":"K","type":"video","entry":"b.mp4","workshopId":"  ","preview":"../bad.png"},
                {"id":"z","title":"Z","type":"video","entry":"c.mp4","workshopId":null,"importedAt":9999999999999999999999}]"""
        )
        assertEquals("1.5", second[0].workshopId)
        assertEquals(0L, second[0].bytes)
        assertEquals(0L, second[0].importedAt)
        assertNull(second[1].workshopId)
        assertNull(second[1].preview)
        assertNull(second[2].workshopId)
        assertEquals(0L, second[2].importedAt)
    }

    @Test
    fun favoriteDurationAndDimensionsRoundTrip() {
        val item = sampleItems()[0]
        assertEquals(item, WeLibraryCodec.decode(WeLibraryCodec.encode(listOf(item))).single())
        assertTrue(item.favorite)
        assertEquals(12_000L, item.durationMs)
        assertEquals(1920, item.width)
        assertEquals(1080, item.height)
    }

    @Test
    fun steamAndFileOriginsRoundTrip() {
        for (origin in listOf("steam", "file")) {
            val item = sampleItems()[0].copy(origin = origin)
            assertEquals(origin, WeLibraryCodec.decode(WeLibraryCodec.encode(listOf(item))).single().origin)
        }
    }

    @Test
    fun legacyEntriesKeepTheirMetadataAndDefaultFields() {
        val text = """
            [{"id":"legacy","title":"Old Scene","type":"scene","entry":"scene.pkg",
              "preview":"p.png","description":"d","tags":["t"],"workshopId":"77",
              "origin":"mpkg","importedAt":99,"bytes":1234}]
        """.trimIndent()
        val w = WeLibraryCodec.decode(text).single()
        assertEquals("legacy", w.id)
        assertEquals("Old Scene", w.title)
        assertEquals(WeType.UNSUPPORTED, w.type)
        assertEquals("scene.pkg", w.entry)
        assertEquals("p.png", w.preview)
        assertEquals("d", w.description)
        assertEquals(listOf("t"), w.tags)
        assertEquals("77", w.workshopId)
        assertEquals("mpkg", w.origin)
        assertEquals(99L, w.importedAt)
        assertEquals(1234L, w.bytes)
        assertFalse(w.favorite)
        assertEquals(0L, w.durationMs)
        assertEquals(0, w.width)
        assertEquals(0, w.height)
    }

    @Test
    fun roundTripRandomizedItems() {
        val rnd = java.util.Random(20261224L)
        val types = WeType.entries
        val origins = listOf("folder", "zip", "mpkg", "steam", "file")
        val alphabet = "abc XYZ\"\\\n\t雪😀_-"
        fun randomText(min: Int, max: Int, allowBlank: Boolean = false): String {
            val len = min + rnd.nextInt(max - min + 1)
            val sb = StringBuilder()
            repeat(len) { sb.append(alphabet[rnd.nextInt(alphabet.length)]) }
            return if (!allowBlank && sb.isBlank()) "x$sb" else sb.toString()
        }
        repeat(80) {
            val items = List(1 + rnd.nextInt(6)) {
                val tags = List(rnd.nextInt(4)) { "t" + rnd.nextInt(10) }.distinct()
                WeWallpaper(
                    id = "id-" + rnd.nextInt(100000),
                    title = "Title " + rnd.nextInt(1000) +
                        randomText(0, 5, allowBlank = true).replace("\n", " ").replace("\t", " ").trim(),
                    type = types[rnd.nextInt(types.size)],
                    entry = "f" + rnd.nextInt(100) + ".bin",
                    preview = if (rnd.nextBoolean()) "p" + rnd.nextInt(100) + ".jpg" else null,
                    description = randomText(0, 20, allowBlank = true),
                    tags = tags,
                    workshopId = if (rnd.nextBoolean()) rnd.nextLong().toString() else null,
                    origin = origins[rnd.nextInt(origins.size)],
                    importedAt = Math.abs(rnd.nextLong() % 2_000_000_000_000L),
                    bytes = Math.abs(rnd.nextLong() % 9_000_000_000L),
                    favorite = rnd.nextBoolean(),
                    durationMs = Math.abs(rnd.nextLong() % 86_400_000L),
                    width = rnd.nextInt(7680),
                    height = rnd.nextInt(4320),
                ).let { w ->
                    // Decode trims/normalizes tags; keep generated tags already in canonical form.
                    w.copy(tags = w.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct())
                }
            }
            val encoded = WeLibraryCodec.encode(items)
            assertEquals(encoded, WeLibraryCodec.encode(items))
            assertEquals(items, WeLibraryCodec.decode(encoded))
        }
    }

    @Test
    fun legacyApplicationTokenDecodesAsUnsupportedInTurkishLocale() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val decoded = WeLibraryCodec.decode(
                """[{"id":"we-old","title":"Old app","type":"APPLICATION","entry":"run.exe","origin":"folder"}]"""
            )
            assertEquals(1, decoded.size)
            assertEquals(WeType.UNSUPPORTED, decoded.single().type)
        } finally {
            Locale.setDefault(old)
        }
    }
}
