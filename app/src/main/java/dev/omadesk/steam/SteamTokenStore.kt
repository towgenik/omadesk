package dev.omadesk.steam

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The only Steam credential material Omadesk ever persists: a revocable refresh token. */
internal data class SteamToken(
    val accountName: String,
    val refreshToken: String,
    val steamId: Long,
)

/**
 * Encrypts the Steam refresh token, account name and SteamID at rest with an
 * AndroidKeyStore-backed AES-256-GCM key. No password or Steam Guard data is ever stored,
 * nothing is logged, and decryption failures wipe the saved token instead of retrying with
 * partial data. All methods are safe to call from background threads.
 */
internal class SteamTokenStore(context: Context) {
    private val app: Context = context.applicationContext ?: context
    private val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    /** Cheap presence check that never touches the keystore or decrypts anything. */
    fun hasSaved(): Boolean = synchronized(lock) { hasSavedLocked() }

    fun save(token: SteamToken): Boolean = synchronized(lock) {
        if (token.refreshToken.isBlank() || token.accountName.isBlank() || token.steamId <= 0L) {
            return false
        }
        try {
            val key = getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(AAD_BYTES)
            val payload = JSONObject()
                .put("version", PAYLOAD_VERSION)
                .put("refreshToken", token.refreshToken)
                .put("accountName", token.accountName)
                .put("steamId", token.steamId)
                .toString()
                .toByteArray(Charsets.UTF_8)
            val ciphertext = cipher.doFinal(payload)
            val iv = cipher.iv
            val committed = prefs.edit()
                .clear()
                .putInt(KEY_VERSION, VERSION)
                .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString(KEY_CIPHERTEXT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .commit()
            if (!committed) {
                return false
            }
            true
        } catch (_: Throwable) {
            // Keep any previously saved valid token intact if replacing it failed.
            false
        }
    }

    /**
     * Decrypts the saved token. Missing, malformed, tampered or undecryptable data (including a
     * lost/invalidated keystore key) wipes the stored token and returns null.
     */
    fun load(): SteamToken? = synchronized(lock) {
        if (!hasSavedLocked()) {
            if (hasAnyTokenKeyLocked()) removePrefs()
            return null
        }
        try {
            val iv = Base64.decode(prefs.getString(KEY_IV, "") ?: "", Base64.NO_WRAP)
            val ciphertext = Base64.decode(prefs.getString(KEY_CIPHERTEXT, "") ?: "", Base64.NO_WRAP)
            if (iv.size != GCM_IV_BYTES || ciphertext.isEmpty()) {
                throw IllegalArgumentException("malformed token")
            }
            val key = existingKey() ?: throw IllegalStateException("missing key")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(AAD_BYTES)
            val plain = cipher.doFinal(ciphertext)
            val json = JSONObject(String(plain, Charsets.UTF_8))
            val version = json.optInt("version", -1)
            val refreshToken = json.optString("refreshToken", "")
            val accountName = json.optString("accountName", "")
            val steamId = json.optLong("steamId", 0L)
            if (version != PAYLOAD_VERSION || refreshToken.isBlank() || accountName.isBlank() || steamId <= 0L) {
                throw IllegalArgumentException("inconsistent token")
            }
            SteamToken(accountName = accountName, refreshToken = refreshToken, steamId = steamId)
        } catch (_: Throwable) {
            // Never log the exception; it could carry fragments of key material.
            wipeLocked(deleteKey = true)
            null
        }
    }

    /** Removes the encrypted preferences and deletes the keystore entry (best effort). */
    fun clear() {
        // Clear the small prefs first (synchronously) so hasSaved()/setState see SIGNED_OUT
        // immediately; the AndroidKeyStore delete can be slower and is done off the caller thread.
        synchronized(lock) { removePrefs() }
        val t = Thread({ deleteKeystoreEntry() }, "omadesk-steam-key-delete")
        t.isDaemon = true
        t.start()
    }

    // ---------------------------------------------------------------------------------------------

    private fun hasSavedLocked(): Boolean {
        val iv = prefs.getString(KEY_IV, null)
        val ciphertext = prefs.getString(KEY_CIPHERTEXT, null)
        return !iv.isNullOrEmpty() && !ciphertext.isNullOrEmpty()
    }

    private fun hasAnyTokenKeyLocked(): Boolean =
        prefs.contains(KEY_VERSION) || prefs.contains(KEY_IV) || prefs.contains(KEY_CIPHERTEXT)

    private fun removePrefs() {
        try {
            prefs.edit().clear().commit()
        } catch (_: Throwable) {
        }
    }

    private fun wipeLocked(deleteKey: Boolean) {
        removePrefs()
        if (!deleteKey) return
        deleteKeystoreEntry()
    }

    private fun deleteKeystoreEntry() {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
            keyStore.load(null)
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        } catch (_: Throwable) {
        }
    }

    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
        keyStore.load(null)
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun getOrCreateKey(): SecretKey {
        existingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private companion object {
        const val PREFS_NAME = "omadesk_steam"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "omadesk_steam_token_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val AAD = "omadesk-steam-token-v1"
        val AAD_BYTES: ByteArray = AAD.toByteArray(Charsets.UTF_8)
        const val VERSION = 1
        const val PAYLOAD_VERSION = 1
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128

        const val KEY_VERSION = "version"
        const val KEY_IV = "iv"
        const val KEY_CIPHERTEXT = "ciphertext"
    }
}
