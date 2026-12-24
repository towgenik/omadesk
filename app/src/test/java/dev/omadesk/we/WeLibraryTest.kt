package dev.omadesk.we

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class WeLibraryTest {
    private fun item(
        id: String,
        title: String = "Wall $id",
        type: WeType = WeType.VIDEO,
        origin: String = "folder",
        importedAt: Long = 100L,
        bytes: Long = 1_000L,
        favorite: Boolean = false,
        durationMs: Long = 0L,
        width: Int = 0,
        height: Int = 0,
        tags: List<String> = emptyList(),
        description: String = "",
        workshopId: String? = null,
    ) = WeWallpaper(
        id = id,
        title = title,
        type = type,
        entry = "media/$id.mp4",
        preview = null,
        description = description,
        tags = tags,
        workshopId = workshopId,
        origin = origin,
        importedAt = importedAt,
        bytes = bytes,
        favorite = favorite,
        durationMs = durationMs,
        width = width,
        height = height,
    )

    @Test
    fun supportsOnlyPlayableMedia() {
        assertTrue(WeLibrary.supports(item("v", type = WeType.VIDEO)))
        assertTrue(WeLibrary.supports(item("g", type = WeType.GIF)))
        assertFalse(WeLibrary.supports(item("l", type = WeType.UNSUPPORTED)))
    }

    @Test
    fun sourceLabelsFollowOrigin() {
        assertTrue(WeLibrary.isSteam(item("s", origin = "steam")))
        assertFalse(WeLibrary.isSteam(item("f", origin = "folder")))
        assertEquals("Steam", WeLibrary.sourceLabel(item("s", origin = "steam")))
        assertEquals(".mpkg", WeLibrary.sourceLabel(item("m", origin = "mpkg")))
        assertEquals("ZIP", WeLibrary.sourceLabel(item("z", origin = "zip")))
        assertEquals("Local", WeLibrary.sourceLabel(item("l", origin = "folder")))
        assertEquals("Local", WeLibrary.sourceLabel(item("d", origin = "file")))
    }

    @Test
    fun matchesTextSearchesEveryFieldWithAndSemantics() {
        val w = item(
            "x",
            title = "Neon City Loop",
            description = "rainy street at night",
            tags = listOf("anime", "dark"),
            origin = "steam",
            workshopId = "12345",
        )
        assertTrue(WeLibrary.matchesText(w, ""))
        assertTrue(WeLibrary.matchesText(w, "   "))
        assertTrue(WeLibrary.matchesText(w, "neon"))
        assertTrue(WeLibrary.matchesText(w, "NEON rain"))
        assertTrue(WeLibrary.matchesText(w, "neon dark"))
        assertTrue(WeLibrary.matchesText(w, "night anime"))
        assertTrue(WeLibrary.matchesText(w, "video"))
        assertTrue(WeLibrary.matchesText(w, "steam"))
        assertTrue(WeLibrary.matchesText(w, "12345"))
        assertFalse(WeLibrary.matchesText(w, "missing"))
        assertFalse(WeLibrary.matchesText(w, "neon missing"))
    }

    @Test
    fun filtersSplitByKindAndProvenance() {
        val steamVideo = item("sv", type = WeType.VIDEO, origin = "steam")
        val localVideo = item("lv", type = WeType.VIDEO, origin = "folder")
        val localGif = item("lg", type = WeType.GIF, origin = "file", favorite = true)
        val items = listOf(steamVideo, localVideo, localGif)

        assertEquals(items, WeLibrary.filter(items, WeLibraryFilter.ALL))
        assertEquals(listOf(steamVideo, localVideo), WeLibrary.filter(items, WeLibraryFilter.VIDEO))
        assertEquals(listOf(localGif), WeLibrary.filter(items, WeLibraryFilter.GIF))
        assertEquals(listOf(steamVideo), WeLibrary.filter(items, WeLibraryFilter.STEAM))
        assertEquals(listOf(localVideo, localGif), WeLibrary.filter(items, WeLibraryFilter.LOCAL))
        assertEquals(listOf(localGif), WeLibrary.filter(items, WeLibraryFilter.FAVOURITES))
        assertEquals(
            listOf(steamVideo),
            WeLibrary.filter(items, WeLibraryFilter.ALL, "steam"),
        )
    }

    @Test
    fun sortsByRecentTitleOrSize() {
        val a = item("a", title = "beta", importedAt = 10L, bytes = 300L)
        val b = item("b", title = "Alpha", importedAt = 30L, bytes = 100L)
        val c = item("c", title = "gamma", importedAt = 20L, bytes = 200L)
        val items = listOf(a, b, c)

        assertEquals(listOf(b, c, a), WeLibrary.sort(items, WeLibrarySort.RECENT))
        assertEquals(listOf(b, a, c), WeLibrary.sort(items, WeLibrarySort.TITLE))
        assertEquals(listOf(a, c, b), WeLibrary.sort(items, WeLibrarySort.SIZE))
    }

    @Test
    fun applyCombinesQueryFilterAndSort() {
        val items = listOf(
            item("1", title = "Cat Loop", type = WeType.VIDEO, importedAt = 1L),
            item("2", title = "Cat Nap", type = WeType.GIF, importedAt = 3L),
            item("3", title = "Dog Loop", type = WeType.VIDEO, importedAt = 2L),
            item("4", title = "Cat Static", type = WeType.UNSUPPORTED, importedAt = 4L),
        )
        assertEquals(
            listOf("2", "1"),
            WeLibrary.apply(items, "cat", WeLibraryFilter.ALL, WeLibrarySort.RECENT).map { it.id },
        )
        assertEquals(
            listOf("3", "1"),
            WeLibrary.apply(items, "loop", WeLibraryFilter.VIDEO, WeLibrarySort.RECENT).map { it.id },
        )
        assertEquals(
            listOf("1", "2", "3"),
            WeLibrary.apply(items, "", WeLibraryFilter.ALL, WeLibrarySort.TITLE).map { it.id },
        )
    }

    @Test
    fun countsPerFilterRespectTheQuery() {
        val items = listOf(
            item("1", title = "Cat", type = WeType.VIDEO, origin = "steam", favorite = true),
            item("2", title = "Cat", type = WeType.GIF, origin = "file"),
            item("3", title = "Dog", type = WeType.VIDEO, origin = "folder"),
        )
        val all = WeLibrary.counts(items)
        assertEquals(3, all[WeLibraryFilter.ALL])
        assertEquals(2, all[WeLibraryFilter.VIDEO])
        assertEquals(1, all[WeLibraryFilter.GIF])
        assertEquals(1, all[WeLibraryFilter.STEAM])
        assertEquals(2, all[WeLibraryFilter.LOCAL])
        assertEquals(1, all[WeLibraryFilter.FAVOURITES])

        val cat = WeLibrary.counts(items, "cat")
        assertEquals(2, cat[WeLibraryFilter.ALL])
        assertEquals(1, cat[WeLibraryFilter.VIDEO])
        assertEquals(1, cat[WeLibraryFilter.GIF])
        assertEquals(1, cat[WeLibraryFilter.STEAM])
        assertEquals(1, cat[WeLibraryFilter.LOCAL])
        assertEquals(1, cat[WeLibraryFilter.FAVOURITES])
    }

    @Test
    fun randomPickAvoidsTheExcludedItemWhenPossible() {
        val items = listOf(item("a"), item("b"), item("c"))
        assertNull(WeLibrary.randomPick(emptyList()))
        for (seed in 0 until 20) {
            val picked = WeLibrary.randomPick(items, excludeId = "a", random = Random(seed))
            assertTrue(picked != null && picked.id != "a")
        }
        val only = listOf(item("solo"))
        assertEquals("solo", WeLibrary.randomPick(only, excludeId = "solo", random = Random(1))?.id)
        // Same seed -> same pick (deterministic for tests).
        assertEquals(
            WeLibrary.randomPick(items, random = Random(7))?.id,
            WeLibrary.randomPick(items, random = Random(7))?.id,
        )
    }

    @Test
    fun formatBytesUsesBinaryUnitsWithOneDecimalBelowTen() {
        assertEquals("0 B", WeLibrary.formatBytes(0))
        assertEquals("0 B", WeLibrary.formatBytes(-5))
        assertEquals("1023 B", WeLibrary.formatBytes(1023))
        assertEquals("1.0 KB", WeLibrary.formatBytes(1024))
        assertEquals("1.5 KB", WeLibrary.formatBytes(1536))
        assertEquals("10 KB", WeLibrary.formatBytes(10L * 1024))
        assertEquals("1.0 MB", WeLibrary.formatBytes(1024L * 1024))
        assertEquals("118 MB", WeLibrary.formatBytes(123_456_789))
        assertEquals("1.0 GB", WeLibrary.formatBytes(1024L * 1024 * 1024))
    }

    @Test
    fun formatDurationUsesMinutesUntilAnHourThenHours() {
        assertEquals("", WeLibrary.formatDuration(-1))
        assertEquals("", WeLibrary.formatDuration(0))
        assertEquals("0:00", WeLibrary.formatDuration(999))
        assertEquals("0:12", WeLibrary.formatDuration(12_000))
        assertEquals("1:00", WeLibrary.formatDuration(60_000))
        assertEquals("1:01", WeLibrary.formatDuration(61_000))
        assertEquals("1:02:03", WeLibrary.formatDuration(3_723_000))
    }

    @Test
    fun metaJoinsTypeSourceDurationResolutionAndSize() {
        val w = item(
            "m",
            type = WeType.VIDEO,
            origin = "steam",
            durationMs = 12_000,
            width = 1920,
            height = 1080,
            bytes = 1024,
        )
        assertEquals("Video \u00b7 Steam \u00b7 0:12 \u00b7 1920\u00d71080 \u00b7 1.0 KB", WeLibrary.meta(w))
        assertEquals(
            "Local \u00b7 0 B",
            WeLibrary.meta(item("u", type = WeType.UNSUPPORTED, bytes = 0)),
        )
    }

    @Test
    fun searchingLocalMatchesZipAndMpkgProjects() {
        val zip = item("z", title = "Rainy Window", origin = "zip")
        val mpkg = item("m", title = "Night City", origin = "mpkg")
        val steam = item("s", title = "Steam Thing", origin = "steam")
        val items = listOf(zip, mpkg, steam)
        assertEquals(listOf(zip, mpkg), WeLibrary.filter(items, WeLibraryFilter.ALL, "local"))
        assertEquals(listOf(mpkg), WeLibrary.filter(items, WeLibraryFilter.ALL, "mpkg"))
    }
}
