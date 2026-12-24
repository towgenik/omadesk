package dev.omadesk.steam

import `in`.dragonbra.javasteam.depotdownloader.DepotDownloader
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.enums.EWorkshopFileType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamDownloadSupportTest {

    @Test
    fun workshopEnumCodesMatchWallpaperEngineExpectations() {
        // Wallpaper Engine submissions are community items (code 0) and collections are code 2.
        assertEquals(0, EWorkshopFileType.First.code())
        assertEquals(0, EWorkshopFileType.Community.code())
        assertEquals(2, EWorkshopFileType.Collection.code())
        // JavaSteam's from(0) returns First, which is why DepotDownloader skipped hovered items.
        assertEquals(EWorkshopFileType.First, EWorkshopFileType.from(0))
    }

    @Test
    fun ensureWorkshopTypePatchAddsFirstIdempotently() {
        val field = DepotDownloader::class.java.getDeclaredField("SupportedWorkshopFileTypes")
        field.isAccessible = true

        assertTrue(SteamDownloadSupport.ensureWorkshopTypePatch())

        @Suppress("UNCHECKED_CAST")
        val types = field.get(null) as Set<EWorkshopFileType>
        assertTrue("First must be accepted after the patch", types.contains(EWorkshopFileType.First))
        assertTrue(types.contains(EWorkshopFileType.Community))

        // Second call is a cached no-op and still reports success.
        assertTrue(SteamDownloadSupport.ensureWorkshopTypePatch())
        @Suppress("UNCHECKED_CAST")
        val again = field.get(null) as Set<EWorkshopFileType>
        assertTrue(again.contains(EWorkshopFileType.First))
        assertEquals(types, again)
    }

    @Test
    fun wallpaperAndCollectionFileTypes() {
        assertTrue(SteamDownloadSupport.isWorkshopWallpaper(0))
        assertFalse(SteamDownloadSupport.isWorkshopWallpaper(2))
        assertFalse(SteamDownloadSupport.isWorkshopWallpaper(3))
        assertFalse(SteamDownloadSupport.isWorkshopWallpaper(-1))

        assertTrue(SteamDownloadSupport.isCollection(2))
        assertFalse(SteamDownloadSupport.isCollection(0))
        assertFalse(SteamDownloadSupport.isCollection(3))
    }

    @Test
    fun sanitizeTitleFallsBackAndCleansControls() {
        assertEquals("Workshop item 42", SteamDownloadSupport.sanitizeTitle(null, 42))
        assertEquals("Workshop item 42", SteamDownloadSupport.sanitizeTitle("   \n\t ", 42))
        assertEquals(
            "Neon city rain",
            SteamDownloadSupport.sanitizeTitle("  Neon\n city\t rain  ", 7),
        )
        // Bidi/format characters cannot spoof or scramble the displayed title.
        assertEquals("safe title", SteamDownloadSupport.sanitizeTitle("safe\u202E title", 7))
        // NUL and other control characters become spaces.
        assertEquals("a b", SteamDownloadSupport.sanitizeTitle("a\u0000b", 7))
    }

    @Test
    fun sanitizeTitleCapsLengthWithoutSplittingSurrogates() {
        val long = "x".repeat(300)
        val capped = SteamDownloadSupport.sanitizeTitle(long, 1)
        assertEquals(120, capped.length)

        // 119 ASCII chars followed by an emoji: the boundary falls on its high surrogate.
        val beforeEmoji = "a".repeat(119)
        val withEmoji = beforeEmoji + "\uD83C\uDF0C" + "tail"
        val safe = SteamDownloadSupport.sanitizeTitle(withEmoji, 1)
        assertTrue(safe.length <= 120)
        assertFalse("must not cut a surrogate pair", Character.isHighSurrogate(safe.last()))
        assertEquals(beforeEmoji, safe)

        // When the surrogate pair fits whole it is preserved.
        val fits = "a".repeat(118) + "\uD83C\uDF0C" + "tail"
        val kept = SteamDownloadSupport.sanitizeTitle(fits, 1)
        assertEquals("a".repeat(118) + "\uD83C\uDF0C", kept)
    }

    @Test
    fun toWorkshopItemMapsSteamDetails() {
        val wallpaper = SteamDownloadSupport.toWorkshopItem(
            id = 1234567890123456789L,
            title = "  Rainy Window  ",
            sizeBytes = 123_456_789L,
            fileType = 0,
            updatedAt = 1_700_000_000L,
        )
        assertEquals(1234567890123456789L, wallpaper.id)
        assertEquals("Rainy Window", wallpaper.title)
        assertEquals(123_456_789L, wallpaper.sizeBytes)
        assertEquals(0, wallpaper.fileType)
        assertEquals(1_700_000_000L, wallpaper.updatedAt)
        assertFalse(wallpaper.isCollection)

        val blank = SteamDownloadSupport.toWorkshopItem(55L, "", -10L, 0, -5L)
        assertEquals("Workshop item 55", blank.title)
        assertEquals(0L, blank.sizeBytes)
        assertEquals(0L, blank.updatedAt)
        assertFalse(blank.isCollection)

        val collection = SteamDownloadSupport.toWorkshopItem(77L, "My collection", 10L, 2, 12L)
        assertTrue(collection.isCollection)
        assertEquals(2, collection.fileType)
    }

    @Test
    fun normalizeProgressHandlesFractionsPercentagesAndBadValues() {
        assertEquals(0, SteamDownloadSupport.normalizeProgress(0f))
        assertEquals(0, SteamDownloadSupport.normalizeProgress(-0.25f))
        assertEquals(50, SteamDownloadSupport.normalizeProgress(0.5f))
        assertEquals(100, SteamDownloadSupport.normalizeProgress(1.0f))
        assertEquals(42, SteamDownloadSupport.normalizeProgress(42f))
        assertEquals(100, SteamDownloadSupport.normalizeProgress(100f))
        assertEquals(100, SteamDownloadSupport.normalizeProgress(250f))
        assertEquals(0, SteamDownloadSupport.normalizeProgress(Float.NaN))
        assertEquals(0, SteamDownloadSupport.normalizeProgress(Float.POSITIVE_INFINITY))
    }

    @Test
    fun freeSpaceGateKeepsAMargin() {
        val mib = 1024L * 1024L
        val smallRequired = SteamDownloadSupport.requiredSpaceForDownload(1024L)
        assertEquals(64L * mib, smallRequired)

        val bigSize = 500L * mib
        val bigRequired = SteamDownloadSupport.requiredSpaceForDownload(bigSize)
        assertEquals(bigSize + 48L * mib, bigRequired)
        assertTrue(SteamDownloadSupport.hasEnoughSpace(bigRequired, bigSize))
        assertFalse(SteamDownloadSupport.hasEnoughSpace(bigRequired - 1L, bigSize))
        assertFalse(SteamDownloadSupport.hasEnoughSpace(0L, bigSize))
        assertFalse(SteamDownloadSupport.hasEnoughSpace(100L * mib, 500L * mib))

        // Unknown/negative sizes are clamped to a sane minimum.
        assertEquals(smallRequired, SteamDownloadSupport.requiredSpaceForDownload(-1L))
        assertTrue(SteamDownloadSupport.hasEnoughSpace(64L * mib, -1L))
        assertFalse(SteamDownloadSupport.hasEnoughSpace(63L * mib, 0L))
    }

    @Test
    fun logonErrorMessagesAreReadable() {
        assertEquals(
            "Steam sign-in expired. Sign in again.",
            SteamDownloadSupport.logonErrorMessage(EResult.Expired),
        )
        assertEquals(
            "Steam sign-in expired. Sign in again.",
            SteamDownloadSupport.logonErrorMessage(EResult.ExpiredLoginAuthCode),
        )
        assertEquals(
            "Steam rejected the sign-in. Sign in again.",
            SteamDownloadSupport.logonErrorMessage(EResult.InvalidPassword),
        )
        assertTrue(SteamDownloadSupport.logonErrorMessage(EResult.TwoFactorCodeMismatch).contains("Steam Guard"))
        assertTrue(SteamDownloadSupport.logonErrorMessage(EResult.RateLimitExceeded).contains("rate-limited"))
        assertTrue(SteamDownloadSupport.logonErrorMessage(EResult.Timeout).contains("reach Steam"))
        assertTrue(SteamDownloadSupport.logonErrorMessage(EResult.AccessDenied).contains("AccessDenied"))
        assertTrue(SteamDownloadSupport.logonErrorMessage(EResult.Fail).contains("Fail"))
    }

    @Test
    fun transientLogonResultsKeepTheSavedToken() {
        for (r in listOf(
            EResult.Timeout,
            EResult.ServiceUnavailable,
            EResult.TryAnotherCM,
            EResult.Busy,
            EResult.NoConnection,
            EResult.RemoteDisconnect,
            EResult.ConnectFailed,
            EResult.HandshakeFailed,
            EResult.IOFailure,
            EResult.RateLimitExceeded,
            EResult.AccountLoginDeniedThrottle,
        )) {
            assertTrue("$r should be transient", SteamDownloadSupport.isTransientLogonResult(r))
        }
        for (r in listOf(
            EResult.OK,
            EResult.Expired,
            EResult.InvalidPassword,
            EResult.IllegalPassword,
            EResult.AccessDenied,
            EResult.TwoFactorCodeMismatch,
            EResult.Revoked,
            EResult.Fail,
        )) {
            assertFalse("$r should not be transient", SteamDownloadSupport.isTransientLogonResult(r))
        }
    }

    @Test
    fun downloadStatusMappingOnlyRewritesKnownMessages() {
        val fetching = SteamDownloadSupport.downloadStatusFor("Downloading manifest for depot 431960", "Rain")
        assertNotNull(fetching)
        assertTrue(fetching!!.startsWith("Fetching the download manifest"))
        assertTrue(fetching.contains("Rain"))

        assertTrue(
            SteamDownloadSupport.downloadStatusFor("Allocating file: scene.pkg", "Rain")!!
                .startsWith("Preparing files")
        )
        assertTrue(
            SteamDownloadSupport.downloadStatusFor("Validating: wallpapers/x.mp4", "Rain")!!
                .startsWith("Finalizing files")
        )
        assertEquals(null, SteamDownloadSupport.downloadStatusFor("some internal chatter", "Rain"))
        assertEquals(null, SteamDownloadSupport.downloadStatusFor("   ", "Rain"))
        assertEquals(null, SteamDownloadSupport.downloadStatusFor(null, "Rain"))
    }
}
