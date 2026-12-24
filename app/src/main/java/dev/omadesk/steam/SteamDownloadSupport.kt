package dev.omadesk.steam

import `in`.dragonbra.javasteam.depotdownloader.DepotDownloader
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.enums.EWorkshopFileType
import kotlin.math.roundToInt

/**
 * Pure helpers and constants for the optional Wallpaper Engine Workshop sync.
 *
 * Nothing here touches Android state, the network, or Steam credentials, so everything is
 * covered by plain JVM unit tests. The JavaSteam reflection patch is the only side effect and
 * is idempotent; it rewrites a private static `Set` inside the pinned (MIT) JavaSteam jar.
 */
object SteamDownloadSupport {
    /** Wallpaper Engine's Steam application id (the store package is 89783). */
    const val WALLPAPER_ENGINE_APP_ID = 431960

    const val WORKSHOP_PAGE_SIZE = 50
    const val MAX_SUBSCRIPTION_PAGES = 6
    const val MAX_SUBSCRIPTIONS = WORKSHOP_PAGE_SIZE * MAX_SUBSCRIPTION_PAGES

    /** Hard cap for one Workshop item download (20 minutes). */
    const val DOWNLOAD_TIMEOUT_MS = 20L * 60L * 1000L

    const val UNSUPPORTED_ITEM_MESSAGE =
        "Collections and non-wallpaper Workshop items aren't supported yet."

    private const val MAX_TITLE_CHARS = 120
    private const val MIN_ITEM_SPACE_BYTES = 16L * 1024L * 1024L
    private const val SPACE_MARGIN_BYTES = 48L * 1024L * 1024L

    /** JavaSteam 1.8.0.1-26 only knows `Community`; `from(0)` returns `First`, so downloads hang. */
    private const val SUPPORTED_TYPES_FIELD = "SupportedWorkshopFileTypes"

    @Volatile
    private var patchVerified = false
    private val patchLock = Any()

    /**
     * Makes JavaSteam's DepotDownloader accept Wallpaper Engine's `file_type = 0` Workshop
     * items. Freshly constructed `DepotDownloader` instances read the patched set, and the
     * patch is cached once verified. Returns false if the pinned jar layout is unexpected.
     */
    fun ensureWorkshopTypePatch(): Boolean {
        if (patchVerified) return true
        synchronized(patchLock) {
            if (patchVerified) return true
            return try {
                val field = DepotDownloader::class.java.getDeclaredField(SUPPORTED_TYPES_FIELD)
                field.isAccessible = true
                val value = field.get(null)
                if (value !is MutableSet<*>) return false
                @Suppress("UNCHECKED_CAST")
                val types = value as MutableSet<EWorkshopFileType>
                types.add(EWorkshopFileType.First)
                val ok = types.contains(EWorkshopFileType.First) &&
                    types.contains(EWorkshopFileType.Community)
                if (ok) patchVerified = true
                ok
            } catch (_: Throwable) {
                false
            }
        }
    }

    /** Workshop wallpapers are `community` items (code 0; JavaSteam maps 0 to `First`). */
    fun isWorkshopWallpaper(fileType: Int): Boolean =
        fileType == EWorkshopFileType.Community.code()

    fun isCollection(fileType: Int): Boolean =
        fileType == EWorkshopFileType.Collection.code()

    /**
     * Cleans a Steam Workshop title for display: control/format characters become spaces,
     * whitespace is collapsed, and the result is capped without splitting a surrogate pair.
     * Blank titles fall back to `Workshop item <id>`.
     */
    fun sanitizeTitle(raw: String?, id: Long): String {
        if (raw.isNullOrEmpty()) return "Workshop item $id"
        val out = StringBuilder(minOf(raw.length, MAX_TITLE_CHARS + 16))
        var pendingSpace = false
        for (ch in raw) {
            val clean = when {
                ch.isWhitespace() || ch.isISOControl() -> ' '
                Character.getType(ch) == Character.FORMAT.toInt() -> ' '
                else -> ch
            }
            if (clean == ' ') {
                if (out.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    out.append(' ')
                    pendingSpace = false
                }
                out.append(clean)
            }
        }
        var text = out.toString().trim()
        if (text.length > MAX_TITLE_CHARS) {
            var end = MAX_TITLE_CHARS
            if (Character.isHighSurrogate(text[end - 1])) end -= 1
            text = text.substring(0, end).trimEnd()
        }
        return text.ifEmpty { "Workshop item $id" }
    }

    /**
     * Maps a Steam `PublishedFileDetails` entry to the UI model. [updatedAt] is the raw Steam
     * `time_updated` value (seconds since the Unix epoch). File sizes are clamped to >= 0.
     */
    fun toWorkshopItem(
        id: Long,
        title: String?,
        sizeBytes: Long,
        fileType: Int,
        updatedAt: Long,
    ): SteamWorkshopItem = SteamWorkshopItem(
        id = id,
        title = sanitizeTitle(title, id),
        sizeBytes = sizeBytes.coerceAtLeast(0L),
        fileType = fileType,
        updatedAt = updatedAt.coerceAtLeast(0L),
        isCollection = isCollection(fileType),
    )

    /**
     * DepotDownloader reports `onChunkCompleted` progress as a 0..1 fraction while other
     * callbacks may use 0..100 percentages; normalize both to an integer 0..100.
     */
    fun normalizeProgress(percentOrFraction: Float): Int {
        if (!percentOrFraction.isFinite() || percentOrFraction <= 0f) return 0
        val percent = if (percentOrFraction <= 1f) percentOrFraction * 100f else percentOrFraction
        return percent.roundToInt().coerceIn(0, 100)
    }

    /** Free space we want available before starting a download of [sizeBytes]. */
    fun requiredSpaceForDownload(sizeBytes: Long): Long {
        val size = if (sizeBytes > 0L) sizeBytes else 0L
        return maxOf(size, MIN_ITEM_SPACE_BYTES) + SPACE_MARGIN_BYTES
    }

    /** Conservative free-space gate using the filesystem's reported usable bytes. */
    fun hasEnoughSpace(usableBytes: Long, sizeBytes: Long): Boolean =
        usableBytes >= requiredSpaceForDownload(sizeBytes)

    /**
     * User-readable text for a failed Steam logon. Network-ish results are marked transient
     * so a saved refresh token is kept; credential/token failures ask for a new QR sign-in.
     */
    fun logonErrorMessage(result: EResult): String = when (result) {
        EResult.InvalidPassword,
        EResult.IllegalPassword,
        -> "Steam rejected the sign-in. Sign in again."

        EResult.Expired,
        EResult.InvalidLoginAuthCode,
        EResult.ExpiredLoginAuthCode,
        -> "Steam sign-in expired. Sign in again."

        EResult.TwoFactorCodeMismatch,
        EResult.AccountLoginDeniedNeedTwoFactor,
        -> "Steam requires Steam Guard confirmation. Sign in again."

        EResult.AccessDenied,
        EResult.AccountLogonDenied,
        EResult.AccountLogonDeniedNoMail,
        EResult.AccountLogonDeniedVerifiedEmailRequired,
        EResult.AccountDisabled,
        EResult.AccountLockedDown,
        EResult.Suspended,
        EResult.Banned,
        -> "Steam denied sign-in for this account (${result.name})."

        EResult.RateLimitExceeded,
        EResult.AccountLoginDeniedThrottle,
        -> "Steam rate-limited sign-in. Wait a moment and try again."

        EResult.Timeout,
        EResult.ServiceUnavailable,
        EResult.TryAnotherCM,
        EResult.Busy,
        EResult.NoConnection,
        EResult.RemoteDisconnect,
        EResult.ConnectFailed,
        EResult.HandshakeFailed,
        EResult.IOFailure,
        EResult.RemoteCallFailed,
        -> "Couldn't reach Steam. Check your connection and try again."

        EResult.LoggedInElsewhere,
        EResult.AlreadyLoggedInElsewhere,
        EResult.LogonSessionReplaced,
        -> "Steam signed this account in somewhere else."

        else -> "Steam sign-in failed (${result.name})."
    }

    /** True for EResults that mean a temporary network/service problem rather than a bad token. */
    fun isTransientResult(result: EResult): Boolean = when (result) {
        EResult.Timeout,
        EResult.ServiceUnavailable,
        EResult.TryAnotherCM,
        EResult.Busy,
        EResult.NoConnection,
        EResult.RemoteDisconnect,
        EResult.ConnectFailed,
        EResult.HandshakeFailed,
        EResult.IOFailure,
        EResult.RemoteCallFailed,
        EResult.RateLimitExceeded,
        EResult.AccountLoginDeniedThrottle,
        -> true

        else -> false
    }

    /** Alias used when deciding whether a failed saved-token logon should keep the token. */
    fun isTransientLogonResult(result: EResult): Boolean = isTransientResult(result)

    private const val MAX_GUARD_CODE_CHARS = 64

    /** Normalizes a Steam Guard code: trims, removes whitespace, upper-cases, caps length. */
    fun normalizeGuardCode(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return ""
        val compact = text.filterNot { it.isWhitespace() }
        if (compact.isEmpty() || compact.length > MAX_GUARD_CODE_CHARS) return ""
        if (compact.any { it.isISOControl() }) return ""
        return compact.uppercase(java.util.Locale.ROOT)
    }

    /** Maps a raw DepotDownloader status line to a short user-facing status, or null. */
    fun downloadStatusFor(message: String?, title: String): String? {
        val raw = message?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val t = title.trim().ifEmpty { "Workshop item" }
        return when {
            raw.startsWith("Downloading manifest", ignoreCase = true) ->
                "Fetching the download manifest for $t…"

            raw.startsWith("Allocating file", ignoreCase = true) ->
                "Preparing files for $t…"

            raw.startsWith("Validating", ignoreCase = true) ->
                "Finalizing files for $t…"

            else -> null
        }
    }
}
