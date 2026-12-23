package dev.omadesk.remote

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.EllipticCurve
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Remote Play MVP crypto (see `agents/remote-play-implementation.md`).
 *
 * P-256 ECDH + HKDF-SHA256 (ticket as salt, session id in info) + AES-256-GCM frames.
 * Pure JCA implementation so the same code runs on Android API 33+ and JVM 17 without
 * provider-specific classes; interoperable with the browser WebCrypto client.
 */
object RemoteCrypto {
    const val MAX_PLAINTEXT_BYTES = 4096
    const val MAX_FRAME_BYTES = 8192

    /** 16 random bytes, base64url without padding. */
    fun newTicketB64u(): String {
        val bytes = ByteArray(TICKET_BYTES)
        secureRandom.nextBytes(bytes)
        return b64u(bytes)
    }

    /** Base64url without padding (RFC 4648 §5). */
    fun b64u(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /**
     * Strict canonical base64url (no padding) decode.
     *
     * Rejects padding characters, whitespace, standard-base64 `+`/`/`, impossible
     * lengths (`len % 4 == 1`), and non-canonical encodings with non-zero trailing
     * bits. Returns null on any failure. An empty string decodes to an empty array.
     */
    fun unb64u(s: String): ByteArray? {
        if (s.length % 4 == 1) return null
        for (i in s.indices) {
            val c = s[i]
            val ok = (c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') || c == '-' || c == '_'
            if (!ok) return null
        }
        return try {
            val decoded = Base64.getUrlDecoder().decode(s)
            // Re-encoding catches non-zero unused trailing bits and any provider leniency.
            if (b64u(decoded) == s) decoded else null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * HKDF-SHA256 (RFC 5869) extract + expand.
     *
     * An empty salt is treated as 32 zero bytes per RFC 5869 §2.2. [info] may be empty.
     *
     * @throws IllegalArgumentException if [length] is not in `1..255*32`.
     */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..(255 * HASH_LEN)) { "invalid HKDF-SHA256 output length: $length" }
        val effectiveSalt = if (salt.isEmpty()) ByteArray(HASH_LEN) else salt
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        val output = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        try {
            while (offset < length) {
                mac.init(SecretKeySpec(prk, "HmacSHA256"))
                mac.update(t)
                mac.update(info)
                mac.update(counter.toByte())
                val block = mac.doFinal()
                t.fill(0)
                t = block
                val take = minOf(block.size, length - offset)
                System.arraycopy(block, 0, output, offset, take)
                offset += take
                counter++
            }
        } finally {
            prk.fill(0)
            t.fill(0)
        }
        return output
    }

    /** Generates a fresh ephemeral P-256 key pair for one WebSocket handshake. */
    fun newSession(): RemoteCryptoSession {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"), secureRandom)
        val keyPair = generator.generateKeyPair()
        val publicKey = keyPair.public as? ECPublicKey
            ?: throw IllegalStateException("EC key pair generator returned a non-EC public key")
        val publicKeyB64u = b64u(publicKey.encoded)
        return RemoteCryptoSession.create(keyPair, publicKey.params, publicKeyB64u, secureRandom)
    }

    private const val TICKET_BYTES = 16
    private const val HASH_LEN = 32

    private val secureRandom: SecureRandom by lazy { SecureRandom() }

    internal fun hexUpper(bytes: ByteArray): String {
        val digits = "0123456789ABCDEF"
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = digits[v ushr 4]
            out[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(out)
    }
}

/**
 * One handshake's ephemeral P-256 key and, once [acceptPeer] succeeds, its AES-256-GCM
 * frame cipher.
 *
 * Lifecycle: create with [RemoteCrypto.newSession], share [publicKeyB64u] in the
 * `challenge` (or `hello` from the client side), then call [acceptPeer] exactly once.
 * Any call to [acceptPeer] consumes the session — even a failed one — so a handshake
 * attempt cannot be used as a key-derivation oracle; create a fresh session to retry.
 * After [isReady] is true, [encryptJson] / [decryptJson] are thread-safe.
 */
class RemoteCryptoSession private constructor(
    keyPair: KeyPair,
    private val ownParams: ECParameterSpec,
    /** Own ephemeral P-256 public key as X.509 SubjectPublicKeyInfo DER, base64url unpadded. */
    val publicKeyB64u: String,
    private val random: SecureRandom,
) {
    private var ownPrivateKey: PrivateKey? = keyPair.private

    @Volatile
    private var aesKey: SecretKeySpec? = null

    @Volatile
    private var sasValue: String? = null

    @Volatile
    private var attempted: Boolean = false

    /** 4 uppercase hex characters derived from SHA-256(key) once the key is derived. */
    val sas: String?
        get() = sasValue

    fun isReady(): Boolean = aesKey != null && sasValue != null

    /**
     * Imports the peer's P-256 SPKI key and derives the session key:
     * `HKDF-SHA256(sharedX, salt = ticket, info = "omadesk/remote/v1/$sessionIdB64u", 32)`.
     *
     * Returns false on any validation/derivation failure. Can succeed at most once per
     * session; any later (or earlier failed) call returns false. Never throws for
     * malformed peer input.
     */
    @Synchronized
    fun acceptPeer(peerPublicKeyB64u: String, ticketB64u: String, sessionIdB64u: String): Boolean {
        if (attempted) return false
        attempted = true
        if (aesKey != null || sasValue != null) return false
        var ticketBytes: ByteArray? = null
        var shared: ByteArray? = null
        var derived: ByteArray? = null
        try {
            val privateKey = ownPrivateKey ?: return false
            val ticket = RemoteCrypto.unb64u(ticketB64u) ?: return false
            ticketBytes = ticket
            if (ticket.size != TICKET_BYTES) return false
            val sessionBytes = RemoteCrypto.unb64u(sessionIdB64u) ?: return false
            if (sessionBytes.isEmpty()) return false

            val peerBytes = RemoteCrypto.unb64u(peerPublicKeyB64u) ?: return false
            // P-256 SPKI is 91 bytes; allow a little headroom, reject absurd inputs early.
            if (peerBytes.isEmpty() || peerBytes.size > 512) return false
            val peerKey = try {
                KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peerBytes)) as? ECPublicKey
            } catch (_: Exception) {
                null
            } ?: return false
            if (!isP256Params(peerKey.params, ownParams)) return false
            if (!isOnCurve(peerKey.w, ownParams.curve)) return false

            val agreement = KeyAgreement.getInstance("ECDH")
            agreement.init(privateKey)
            agreement.doPhase(peerKey, true)
            val rawShared = agreement.generateSecret()
            shared = rawShared
            val shared32 = when {
                rawShared.size == X_COORD_BYTES -> rawShared
                rawShared.size in 1 until X_COORD_BYTES -> ByteArray(X_COORD_BYTES).also {
                    System.arraycopy(rawShared, 0, it, X_COORD_BYTES - rawShared.size, rawShared.size)
                }
                else -> return false
            }
            if (shared32.all { it == 0.toByte() }) return false

            val info = (INFO_PREFIX + sessionIdB64u).toByteArray(StandardCharsets.UTF_8)
            val keyBytes = RemoteCrypto.hkdfSha256(shared32, ticket, info, KEY_BYTES)
            derived = keyBytes
            val sasText = computeSas(keyBytes)
            val keySpec = SecretKeySpec(keyBytes, "AES")
            sasValue = sasText
            aesKey = keySpec // publish last so sas != null implies ready
            return true
        } catch (_: Exception) {
            return false
        } finally {
            ticketBytes?.fill(0)
            shared?.fill(0)
            derived?.fill(0)
            // Ephemeral private key is no longer needed after the single attempt.
            ownPrivateKey = null
        }
    }

    /**
     * Encrypts [json] as UTF-8 AES-256-GCM with a fresh random 96-bit IV.
     * Wire frame: `[12-byte IV][ciphertext][16-byte tag]`.
     * Returns null when not ready, plaintext exceeds 4096 UTF-8 bytes, or on error.
     */
    fun encryptJson(json: String): ByteArray? {
        val key = aesKey ?: return null
        val plain = json.toByteArray(StandardCharsets.UTF_8)
        try {
            if (plain.size > RemoteCrypto.MAX_PLAINTEXT_BYTES) return null
            val iv = ByteArray(IV_BYTES)
            random.nextBytes(iv)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            val ciphertext = cipher.doFinal(plain)
            val frameLen = IV_BYTES + ciphertext.size
            if (frameLen > RemoteCrypto.MAX_FRAME_BYTES) return null
            return ByteArray(frameLen).also { out ->
                System.arraycopy(iv, 0, out, 0, IV_BYTES)
                System.arraycopy(ciphertext, 0, out, IV_BYTES, ciphertext.size)
            }
        } catch (_: GeneralSecurityException) {
            return null
        } finally {
            plain.fill(0)
        }
    }

    /**
     * Authenticates and decrypts a binary frame produced by [encryptJson].
     * Returns the JSON string, or null when not ready, malformed/oversized, not valid
     * UTF-8, or authentication fails.
     */
    fun decryptJson(frame: ByteArray): String? {
        val key = aesKey ?: return null
        if (frame.size < MIN_FRAME_BYTES || frame.size > RemoteCrypto.MAX_FRAME_BYTES) return null
        var plain: ByteArray? = null
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, frame, 0, IV_BYTES))
            plain = cipher.doFinal(frame, IV_BYTES, frame.size - IV_BYTES)
            if (plain.size > RemoteCrypto.MAX_PLAINTEXT_BYTES) return null
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(plain)).toString()
            } catch (_: CharacterCodingException) {
                null
            }
        } catch (_: GeneralSecurityException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        } finally {
            plain?.fill(0)
        }
    }

    private fun computeSas(key: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        val out = RemoteCrypto.hexUpper(digest.copyOfRange(0, 2))
        digest.fill(0)
        return out
    }

    companion object {
        internal fun create(
            keyPair: KeyPair,
            ownParams: ECParameterSpec,
            publicKeyB64u: String,
            random: SecureRandom,
        ): RemoteCryptoSession = RemoteCryptoSession(keyPair, ownParams, publicKeyB64u, random)

        private const val KEY_BYTES = 32
        private const val X_COORD_BYTES = 32
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8
        private const val MIN_FRAME_BYTES = IV_BYTES + TAG_BYTES
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TICKET_BYTES = 16
        private const val INFO_PREFIX = "omadesk/remote/v1/"
        private const val P256_FIELD_BITS = 256
        private const val P256_ORDER_HEX = "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551"

        /** Validates that parsed peer parameters describe exactly the same P-256 group as ours. */
        private fun isP256Params(peer: ECParameterSpec, ours: ECParameterSpec): Boolean {
            if (peer.curve.field.fieldSize != P256_FIELD_BITS) return false
            if (peer.order != ours.order) return false
            if (peer.cofactor != ours.cofactor) return false
            if (peer.order != BigInteger(P256_ORDER_HEX, 16)) return false
            if (peer.generator.affineX != ours.generator.affineX) return false
            if (peer.generator.affineY != ours.generator.affineY) return false
            val peerCurve = peer.curve
            val ourCurve = ours.curve
            if (peerCurve.a != ourCurve.a || peerCurve.b != ourCurve.b) return false
            val peerField = peerCurve.field
            val ourField = ourCurve.field
            if (peerField is ECFieldFp && ourField is ECFieldFp) {
                if (peerField.p != ourField.p) return false
            } else if (peerField != ourField) {
                return false
            }
            return true
        }

        /** Explicit point-on-curve check (short Weierstrass y^2 = x^3 + ax + b over Fp). */
        private fun isOnCurve(point: ECPoint, curve: EllipticCurve): Boolean {
            if (point == ECPoint.POINT_INFINITY) return false
            val field = curve.field as? ECFieldFp ?: return false
            val p = field.p
            val x = point.affineX
            val y = point.affineY
            if (x.signum() < 0 || x >= p || y.signum() < 0 || y >= p) return false
            val lhs = y.multiply(y).mod(p)
            val rhs = x.multiply(x).multiply(x)
                .add(curve.a.multiply(x))
                .add(curve.b)
                .mod(p)
            return lhs == rhs
        }
    }
}
