package dev.omadesk.steam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteamLoginSupportTest {
    @Test
    fun guardCodeNormalizationStripsWhitespaceAndUppercases() {
        assertEquals("AB12C", SteamDownloadSupport.normalizeGuardCode("  ab12c \n"))
        assertEquals("AB12C", SteamDownloadSupport.normalizeGuardCode("a b 1 2 c"))
        assertEquals("", SteamDownloadSupport.normalizeGuardCode(null))
        assertEquals("", SteamDownloadSupport.normalizeGuardCode("   "))
        assertEquals("", SteamDownloadSupport.normalizeGuardCode("abc\u0000"))
        assertTrue(SteamDownloadSupport.normalizeGuardCode("x".repeat(65)).isEmpty())
    }

    @Test
    fun steamStateHasNoPasswordOrGuardCodeFields() {
        val stateFields = SteamUiState::class.java.declaredFields.map { it.name.lowercase() }
        val tokenFields = SteamToken::class.java.declaredFields.map { it.name.lowercase() }
        for (fields in listOf(stateFields, tokenFields)) {
            assertTrue(fields.none { it.contains("password") || it.contains("guardcode") || it.contains("accesstoken") })
        }
        assertFalse(SteamUiState::class.java.declaredFields.any { it.name == "guardCode" })
        val guardFields = SteamUiState.SteamGuard::class.java.declaredFields.map { it.name }
        assertFalse(guardFields.any { it.equals("code", ignoreCase = true) })
        assertTrue(SteamUiState.SteamGuard.Type.values().contains(SteamUiState.SteamGuard.Type.DEVICE_CODE))
        assertTrue(SteamUiState.SteamGuard.Type.values().contains(SteamUiState.SteamGuard.Type.EMAIL_CODE))
        assertTrue(SteamUiState.SteamGuard.Type.values().contains(SteamUiState.SteamGuard.Type.DEVICE_CONFIRMATION))
        assertNull(SteamUiState().guard)
    }

    @Test
    fun credentialErrorMessagesDoNotMentionQr() {
        val messages = listOf(
            dev.omadesk.steam.SteamDownloadSupport.logonErrorMessage(
                `in`.dragonbra.javasteam.enums.EResult.InvalidPassword
            ),
            SteamDownloadSupport.logonErrorMessage(`in`.dragonbra.javasteam.enums.EResult.Expired),
            SteamDownloadSupport.logonErrorMessage(`in`.dragonbra.javasteam.enums.EResult.TwoFactorCodeMismatch),
        )
        for (m in messages) {
            assertTrue(m.isNotBlank())
            assertFalse("credential error should not demand QR: $m", m.contains("QR", ignoreCase = true))
        }
    }
}
