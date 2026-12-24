package dev.omadesk.we

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class WeProjectParserTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun parsesFullVideoProject() {
        val json = """
            {
              "title": "  My Scene  ",
              "type": "video",
              "file": "media\\video.mp4",
              "preview": "preview\\thumb.jpg",
              "description": "Hello\nworld",
              "tags": [" Animated ", "4K", 12, null, "Animated", "  ", true],
              "workshopid": "123456789",
              "general": {"ignored": true}
            }
        """.trimIndent()
        val p = WeProjectParser.parse(json)
        assertEquals("My Scene", p.title)
        assertEquals(WeType.VIDEO, p.type)
        assertEquals("media/video.mp4", p.file)
        assertEquals("preview/thumb.jpg", p.preview)
        assertEquals("Hello\nworld", p.description)
        assertEquals(listOf("Animated", "4K"), p.tags)
        assertEquals("123456789", p.workshopId)
    }

    @Test
    fun typeIsCaseInsensitiveAndExplicitWins() {
        for ((token, expected) in listOf(
            "video" to WeType.VIDEO,
            "ViDeO" to WeType.VIDEO,
            "gif" to WeType.GIF,
            "GIF" to WeType.GIF,
        )) {
            val p = WeProjectParser.parse("""{"type":"$token","file":"entry.bin"}""")
            assertEquals("token $token", expected, p.type)
        }
    }

    @Test
    fun legacySceneWebApplicationTypesAreRejectedWithClearMessages() {
        for (json in listOf(
            """{"type":"scene","file":"scene.pkg"}""",
            """{"type":"SCENE","file":"video.mp4"}""",
            """{"file":"scene.json"}""",
            """{"file":"scene.pkg"}""",
            """{"type":"web","file":"index.html"}""",
            """{"type":"Web","file":"a.mp4"}""",
            """{"file":"index.html"}""",
            """{"file":"index.htm"}""",
        )) {
            val e = expectWeImport("expected reject: $json") { WeProjectParser.parse(json) }
            assertTrue("message for $json: ${e.message}", e.message!!.contains("no longer supported"))
        }
        for (json in listOf(
            """{"type":"application","file":"run.exe"}""",
            """{"type":"ApPlIcAtIoN","file":"a.mp4"}""",
            """{"file":"run.exe"}""",
            """{"file":"run.bat"}""",
            """{"file":"run.cmd"}""",
        )) {
            val e = expectWeImport("expected application reject: $json") { WeProjectParser.parse(json) }
            assertTrue("message for $json: ${e.message}", e.message!!.contains("not supported"))
        }
    }

    @Test
    fun typeIsInferredFromFileExtensionWhenMissing() {
        for (ext in listOf("mp4", "m4v", "webm", "mkv", "mov", "avi")) {
            assertEquals("extension $ext", WeType.VIDEO, WeProjectParser.parse("""{"file":"dir/file.$ext"}""").type)
        }
        assertEquals(WeType.GIF, WeProjectParser.parse("""{"file":"dir/file.gif"}""").type)
        for (ext in listOf("txt", "ps1", "bin", "unknown")) {
            assertEquals("extension $ext", WeType.UNSUPPORTED, WeProjectParser.parse("""{"file":"dir/file.$ext"}""").type)
        }
    }

    @Test
    fun unknownBlankOrNullTypeFallsBackToInference() {
        for (typeJson in listOf(""" "type": "", """, """ "type": "  ", """, """ "type": "audio", """, """ "type": "unknown", """, """ "type": null, """)) {
            val p = WeProjectParser.parse("""{$typeJson "file": "clip.MP4"}""")
            assertEquals("for $typeJson", WeType.VIDEO, p.type)
        }
        val gif = WeProjectParser.parse("""{"type":"unknown","file":"anim.GIF"}""")
        assertEquals(WeType.GIF, gif.type)
    }

    @Test
    fun titleFallbackStripsDirectoryAndExtension() {
        assertEquals("clip", WeProjectParser.parse("""{"file":"folder/sub/clip.webm"}""").title)
        assertEquals("video", WeProjectParser.parse("""{"file":"video.mp4","title":"   "}""").title)
        assertEquals("video", WeProjectParser.parse("""{"file":"video.mp4","title":null}""").title)
        assertEquals("archive.tar", WeProjectParser.parse("""{"file":"archive.tar.gz"}""").title)
        assertEquals("Untitled", WeProjectParser.parse("""{"file":".mp4"}""").title)
    }

    @Test
    fun workshopIdAcceptsStringOrNumber() {
        assertEquals("42", WeProjectParser.parse("""{"file":"a.mp4","workshopid":" 42 "}""").workshopId)
        assertEquals("9876543210", WeProjectParser.parse("""{"file":"a.mp4","workshopid":9876543210}""").workshopId)
        assertEquals("12", WeProjectParser.parse("""{"file":"a.mp4","workshopid":12.0}""").workshopId)
        assertEquals("7", WeProjectParser.parse("""{"file":"a.mp4","workshopId":7}""").workshopId)
        assertNull(WeProjectParser.parse("""{"file":"a.mp4","workshopid":"   "}""").workshopId)
        assertNull(WeProjectParser.parse("""{"file":"a.mp4","workshopid":true}""").workshopId)
        assertNull(WeProjectParser.parse("""{"file":"a.mp4","workshopid":{"id":1}}""").workshopId)
        assertNull(WeProjectParser.parse("""{"file":"a.mp4"}""").workshopId)
    }

    @Test
    fun previewIsNormalizedOrIgnoredWhenUnsafe() {
        assertEquals("imgs/p.jpg", WeProjectParser.parse("""{"file":"a.mp4","preview":"imgs\\p.jpg"}""").preview)
        assertNull(WeProjectParser.parse("""{"file":"a.mp4","preview":"../p.jpg"}""").preview)
        assertNull(WeProjectParser.parse("""{"file":"a.mp4","preview":"/abs.jpg"}""").preview)
        assertNull(WeProjectParser.parse("""{"file":"a.mp4","preview":""}""").preview)
        assertNull(WeProjectParser.parse("""{"file":"a.mp4"}""").preview)
        expectWeImport { WeProjectParser.parse("""{"file":"a.mp4","preview":12}""") }
    }

    @Test
    fun missingOrNullOptionalFieldsUseDefaults() {
        val p = WeProjectParser.parse("""{"file":"a.mp4","description":null,"tags":null}""")
        assertEquals("", p.description)
        assertTrue(p.tags.isEmpty())
        assertNull(p.preview)
        assertNull(p.workshopId)
        assertEquals(WeType.VIDEO, p.type)
    }

    @Test
    fun tagsIgnoreNonStringsAndDeduplicate() {
        val p = WeProjectParser.parse(
            """{"file":"a.mp4","tags":["a"," b ",5,false,null,{"x":1},["z"],"a","","   ","b"]}"""
        )
        assertEquals(listOf("a", "b"), p.tags)
        val none = WeProjectParser.parse("""{"file":"a.mp4","tags":[]}""")
        assertTrue(none.tags.isEmpty())
        val allBad = WeProjectParser.parse("""{"file":"a.mp4","tags":[1,2,null]}""")
        assertTrue(allBad.tags.isEmpty())
    }

    @Test
    fun malformedJsonIsRejected() {
        val bad = listOf(
            "", "   ", "{", "{\"file\":\"a.mp4\"", "{\"file\":\"a.mp4\"} trailing",
            "{'file':'a.mp4'}", "{\"file\":\"a.mp4\",}", "{\"file\":}", "{\"file\":1e}",
            "{\"file\":NaN}", "{\"file\":\"a.mp4\",\"title\":\"unterminated}",
            "[1,2,3]", "\"just a string\"", "42", "null", "{\"file\":\"a.mp4\"}{\"file\":\"b.mp4\"}",
            "{\"file\":\"a.mp4\",\"tags\":[1,]}",
        )
        for (json in bad) {
            expectWeImport("expected reject for: $json") { WeProjectParser.parse(json) }
        }
    }

    @Test
    fun missingOrUnsafeFileIsRejected() {
        val bad = listOf(
            """{"title":"x"}""",
            """{"file":null}""",
            """{"file":123}""",
            """{"file":""}""",
            """{"file":"   "}""",
            """{"file":"../evil.mp4"}""",
            """{"file":"/abs.mp4"}""",
            """{"file":"C:\\x.mp4"}""",
            """{"file":"a//b.mp4"}""",
            """{"file":"a\u0001b.mp4"}""",
        )
        for (json in bad) {
            expectWeImport("expected file reject: $json") { WeProjectParser.parse(json) }
        }
    }

    @Test
    fun wrongFieldTypesAreRejected() {
        val bad = listOf(
            """{"file":"a.mp4","title":5}""",
            """{"file":"a.mp4","title":[]}""",
            """{"file":"a.mp4","type":5}""",
            """{"file":"a.mp4","type":true}""",
            """{"file":"a.mp4","type":[]}""",
            """{"file":"a.mp4","description":5}""",
            """{"file":"a.mp4","description":{}}""",
            """{"file":"a.mp4","tags":"a,b"}""",
            """{"file":"a.mp4","tags":{"a":1}}""",
            """{"file":"a.mp4","preview":[]}""",
        )
        for (json in bad) {
            expectWeImport("expected type reject: $json") { WeProjectParser.parse(json) }
        }
    }

    @Test
    fun parseAcceptsBomAndSurroundingWhitespace() {
        val p = WeProjectParser.parse("\uFEFF \n\t {\"file\":\"a.mp4\",\"type\":\"video\"} \r\n")
        assertEquals("a.mp4", p.file)
        assertEquals(WeType.VIDEO, p.type)
        assertEquals("a", p.title)
    }

    @Test
    fun parseRejectsOverMaxProjectJsonBytes() {
        val prefix = "{\"file\":\"a.mp4\",\"description\":\""
        val suffix = "\"}"
        val maxDesc = WeLimits.MAX_PROJECT_JSON_BYTES - prefix.length - suffix.length
        val exact = prefix + "a".repeat(maxDesc) + suffix
        assertEquals(WeLimits.MAX_PROJECT_JSON_BYTES, exact.toByteArray(Charsets.UTF_8).size)
        val parsed = WeProjectParser.parse(exact)
        assertEquals(maxDesc, parsed.description.length)
        val over = prefix + "a".repeat(maxDesc + 1) + suffix
        assertEquals(WeLimits.MAX_PROJECT_JSON_BYTES + 1, over.toByteArray(Charsets.UTF_8).size)
        expectWeImport { WeProjectParser.parse(over) }
    }

    @Test
    fun parseFileReadsBomAndUtf8Title() {
        val f = tmp.newFile("project.json")
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        f.writeBytes(bom + """{"title":"雪景","file":"video.mp4","type":"video"}""".toByteArray(Charsets.UTF_8))
        val p = WeProjectParser.parseFile(f)
        assertEquals("雪景", p.title)
        assertEquals(WeType.VIDEO, p.type)
    }

    @Test
    fun parseFileRejectsMissingDirectoryInvalidUtf8AndOversized() {
        expectWeImport { WeProjectParser.parseFile(File(tmp.root, "nope.json")) }
        val dir = tmp.newFolder("dir.json")
        expectWeImport { WeProjectParser.parseFile(dir) }

        val badUtf8 = tmp.newFile("bad-utf8.json")
        badUtf8.writeBytes(byteArrayOf(0x7B, 0xC3.toByte(), 0x28, 0x7D))
        expectWeImport { WeProjectParser.parseFile(badUtf8) }

        val big = tmp.newFile("big.json")
        big.writeBytes(ByteArray(WeLimits.MAX_PROJECT_JSON_BYTES + 1) { ' '.code.toByte() })
        expectWeImport { WeProjectParser.parseFile(big) }

        val malformed = tmp.newFile("malformed.json")
        malformed.writeText("{\"file\":")
        expectWeImport { WeProjectParser.parseFile(malformed) }
    }

    @Test
    fun parseFileAcceptsExactMaxSize() {
        val prefix = "{\"file\":\"a.mp4\",\"description\":\""
        val suffix = "\"}"
        val maxDesc = WeLimits.MAX_PROJECT_JSON_BYTES - prefix.length - suffix.length
        val f = tmp.newFile("exact.json")
        f.writeText(prefix + "b".repeat(maxDesc) + suffix)
        assertEquals(WeLimits.MAX_PROJECT_JSON_BYTES.toLong(), f.length())
        val p = WeProjectParser.parseFile(f)
        assertNotNull(p)
        assertEquals(maxDesc, p.description.length)
    }

    @Test
    fun duplicateKeysLastWinsForVideo() {
        val p = WeProjectParser.parse("""{"file":"a.mp4","preview":"p.jpg","file":"b.webm","type":"video"}""")
        assertEquals("b.webm", p.file)
        assertEquals(WeType.VIDEO, p.type)
        assertEquals("p.jpg", p.preview)
    }

    @Test
    fun typeDetectionIsLocaleIndependent() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(WeType.GIF, WeProjectParser.parse("""{"file":"anim.GIF"}""").type)
            assertEquals(WeType.GIF, WeProjectParser.parse("""{"type":"GIF","file":"anim.GIF"}""").type)
            val app = expectWeImport { WeProjectParser.parse("""{"type":"APPLICATION","file":"run.exe"}""") }
            assertTrue(app.message!!.contains("not supported"))
            val scene = expectWeImport { WeProjectParser.parse("""{"type":"SCENE","file":"scene.pkg"}""") }
            assertTrue(scene.message!!.contains("no longer supported"))
        } finally {
            Locale.setDefault(old)
        }
    }
}
