package dev.omadesk.remote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Tests for the Remote Play MVP crypto contract (`agents/remote-play-implementation.md`).
 *
 * The fixed Node/WebCrypto vector below was generated once with Node v26.15.0
 * (`crypto.webcrypto.subtle`, ECDH P-256 + HKDF-SHA256 + AES-256-GCM) so JCA's SPKI/PKCS8
 * parsing, ECDH raw-X output, HKDF and AES-GCM frame layout are proven byte-identical to
 * what the browser client computes.
 */
class RemoteCryptoTest {
    // ---- Node WebCrypto interop vector (P-256, ticket 16B, session 16B, AES-256-GCM) ----
    private val hostSpkiB64u =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEVWqujb_zA63nmjnejGmY7Qr9v5iSfK_O4JymI9rRBKGhiV73MNl2_pxzs24PbA9eCGEydmTDB8hXJoGdoS6Jkw"
    private val hostPkcs8B64u =
        "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgc119G2yUSiXLH_aIYqYSafNJ3hoTZTenqleF_lpSU4OhRANCAARVaq6Nv_MDreeaOd6MaZjtCv2_mJJ8r87gnKYj2tEEoaGJXvcw2Xb-nHOzbg9sD14IYTJ2ZMMHyFcmgZ2hLomT"
    private val clientSpkiB64u =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEFn2GNTzJEMpMqefSt1QBcxIUhGFasPrsVkLFZs0ojcpD-iasPUjteXsRjrNcqUiqizpBUGPTwu_5we8AZpuViA"
    private val clientPkcs8B64u =
        "MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgCLdW8D3fK2MxV9d2leU4YvpO5gC0rWsL08yAc3aMZemhRANCAAQWfYY1PMkQykyp59K3VAFzEhSEYVqw-uxWQsVmzSiNykP6Jqw9SO15exGOs1ypSKqLOkFQY9PC7_nB7wBmm5WI"
    private val ticketB64u = "M7Lg44NDra0CfzJgYrPopA"
    private val sessionB64u = "EKW3jF-g1UeLC0t8--eQ4g"
    private val sharedHex = "a7af0cc11b23c2c18fe97533f6831a90b1847a1e29b86ad5cea999fb49761a8c"
    private val keyHex = "07a6828e07176ad4baea7151572c2042d9fb6f2eea7540ee1e08da14fdcb9e7f"
    private val sasHex = "3F44"
    private val ivHex = "c358c193625baf6376033e49"
    private val vectorPlaintext = "{\"type\":\"join\",\"name\":\"Alice\",\"role\":\"gamepad\"}"
    private val vectorFrameHex =
        "c358c193625baf6376033e491fa77f1b518c7b7f14a24cf52ca0e22951cb107d6a394b024c5d3e458840dca912bc27457efcf26819f143eff9e6145ef2e764783602abd94f1ed555e8cf20"

    // ---- Node WebCrypto HKDF empty-salt vector (48-byte OKM) ----
    private val emptySaltIkm = "omadesk-remote-hkdf-ikm"
    private val emptySaltInfo = "omadesk/remote/v1/salt-test"
    private val emptySaltOkmHex =
        "d5a7b5f8bce38146e44c230050a2360933d67238ccfe3d5d4b9b9b4e3a23705950654d52db6b24f5d2d185cd2230ce8a"

    // ---- helpers ----

    private fun hex(s: String): ByteArray {
        require(s.length % 2 == 0)
        return ByteArray(s.length / 2) { i ->
            s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") {
        (it.toInt() and 0xFF).toString(16).padStart(2, '0')
    }

    private fun expectedSas(key: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(key).copyOfRange(0, 2).toHex().uppercase()

    private class Handshake(
        val host: RemoteCryptoSession,
        val client: RemoteCryptoSession,
        val ticket: String,
        val sessionId: String,
    )

    private fun handshake(
        ticket: String = RemoteCrypto.newTicketB64u(),
        sessionId: String = RemoteCrypto.newTicketB64u(),
    ): Handshake {
        val host = RemoteCrypto.newSession()
        val client = RemoteCrypto.newSession()
        assertTrue(host.acceptPeer(client.publicKeyB64u, ticket, sessionId))
        assertTrue(client.acceptPeer(host.publicKeyB64u, ticket, sessionId))
        return Handshake(host, client, ticket, sessionId)
    }

    /** Test-only peek at the derived AES key to check the SAS formula / craft edge frames. */
    private fun aesKeyOf(session: RemoteCryptoSession): ByteArray {
        val field = RemoteCryptoSession::class.java.getDeclaredField("aesKey")
        field.isAccessible = true
        val spec = field.get(session) as SecretKeySpec
        return spec.encoded
    }

    /** Test-only injection of a known AES key so authenticated malformed/oversize frames can be crafted. */
    private fun sessionWithRawKey(key: ByteArray): RemoteCryptoSession {
        val session = RemoteCrypto.newSession()
        val field = RemoteCryptoSession::class.java.getDeclaredField("aesKey")
        field.isAccessible = true
        field.set(session, SecretKeySpec(key, "AES"))
        return session
    }

    private fun gcmFrame(key: ByteArray, iv: ByteArray, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plain)
    }

    private fun privateKey(pkcs8B64u: String): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(RemoteCrypto.unb64u(pkcs8B64u)!!))

    private fun publicKey(spkiB64u: String): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(RemoteCrypto.unb64u(spkiB64u)!!))

    private fun ecdh(privateKey: PrivateKey, peer: PublicKey): ByteArray {
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(privateKey)
        agreement.doPhase(peer, true)
        return agreement.generateSecret()
    }

    // ---- HKDF ----

    @Test
    fun hkdfMatchesRfc5869TestCase1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")
        val okm = RemoteCrypto.hkdfSha256(ikm, salt, info, 42)
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            okm.toHex(),
        )
        // RFC 5869 test case 1 PRK, checked through the extract step's HMAC.
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        assertEquals(
            "077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5",
            mac.doFinal(ikm).toHex(),
        )
    }

    @Test
    fun hkdfMatchesWebCryptoEmptySaltVector() {
        val ikm = emptySaltIkm.toByteArray(Charsets.UTF_8)
        val info = emptySaltInfo.toByteArray(Charsets.UTF_8)
        val okm = RemoteCrypto.hkdfSha256(ikm, ByteArray(0), info, 48)
        assertEquals(emptySaltOkmHex, okm.toHex())
        // RFC 5869: absent/empty salt is HashLen (32) zero bytes.
        assertArrayEquals(okm, RemoteCrypto.hkdfSha256(ikm, ByteArray(32), info, 48))
    }

    @Test
    fun hkdfRejectsInvalidLengthsAndSupportsBoundaries() {
        val ikm = byteArrayOf(1, 2, 3)
        val salt = ByteArray(16) { it.toByte() }
        val info = "info".toByteArray()
        assertThrows(IllegalArgumentException::class.java) { RemoteCrypto.hkdfSha256(ikm, salt, info, 0) }
        assertThrows(IllegalArgumentException::class.java) { RemoteCrypto.hkdfSha256(ikm, salt, info, -1) }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteCrypto.hkdfSha256(ikm, salt, info, 255 * 32 + 1)
        }
        assertEquals(1, RemoteCrypto.hkdfSha256(ikm, salt, info, 1).size)
        assertEquals(32, RemoteCrypto.hkdfSha256(ikm, salt, info, 32).size)
        val max = RemoteCrypto.hkdfSha256(ikm, salt, info, 255 * 32)
        assertEquals(255 * 32, max.size)
    }

    // ---- base64url ----

    @Test
    fun b64uRoundTripAndRejectsNonCanonicalInput() {
        assertEquals("M7Lg44NDra0CfzJgYrPopA", RemoteCrypto.b64u(hex("33b2e0e38343adad027f326062b3e8a4")))
        assertEquals("", RemoteCrypto.b64u(ByteArray(0)))
        for (size in 0..40) {
            val bytes = ByteArray(size) { ((it * 37 + 11) and 0xFF).toByte() }
            val encoded = RemoteCrypto.b64u(bytes)
            assertFalse(encoded.contains('='))
            assertFalse(encoded.contains('+'))
            assertFalse(encoded.contains('/'))
            assertArrayEquals(bytes, RemoteCrypto.unb64u(encoded))
        }
        // Canonical unpadded encodings decode.
        assertArrayEquals(ByteArray(0), RemoteCrypto.unb64u(""))
        assertArrayEquals(byteArrayOf(0), RemoteCrypto.unb64u("AA"))
        assertArrayEquals(byteArrayOf(0, 0), RemoteCrypto.unb64u("AAA"))
        assertArrayEquals(byteArrayOf(0, 0, 0), RemoteCrypto.unb64u("AAAA"))
        assertArrayEquals(hex("fbff"), RemoteCrypto.unb64u("-_8"))

        // Invalid characters, padding, whitespace, impossible lengths, non-zero trailing bits.
        val rejected = listOf(
            "A", "AAAAA", "AB", "AAB", "AA==", "AA=", "A A", "AA\n", "AA+A", "AA/A",
            "AAA=", "====", "not base64!", "éééé", "AA\u0000", "A\r\nAA", " ",
        )
        for (bad in rejected) {
            assertNull("expected null for <$bad>", RemoteCrypto.unb64u(bad))
        }
    }

    @Test
    fun newTicketIsRandom16ByteBase64Url() {
        val tickets = (0 until 20).map { RemoteCrypto.newTicketB64u() }
        for (t in tickets) {
            assertEquals(22, t.length)
            assertFalse(t.contains('='))
            val bytes = RemoteCrypto.unb64u(t)
            assertNotNull(bytes)
            assertEquals(16, bytes!!.size)
            assertEquals(t, RemoteCrypto.b64u(bytes))
        }
        assertEquals(20, tickets.toSet().size)
    }

    // ---- session setup ----

    @Test
    fun newSessionExposesValidP256SpkiAndStartsUnready() {
        val a = RemoteCrypto.newSession()
        val b = RemoteCrypto.newSession()
        assertFalse(a.isReady())
        assertNull(a.sas)
        assertNull(a.encryptJson("{}"))
        assertNull(a.decryptJson(ByteArray(64)))
        assertTrue(a.publicKeyB64u != b.publicKeyB64u)

        val der = RemoteCrypto.unb64u(a.publicKeyB64u)!!
        assertFalse(a.publicKeyB64u.contains('='))
        assertEquals(91, der.size) // P-256 SPKI: 26-byte header + 65-byte uncompressed point
        assertEquals(0x04, der[der.size - 65].toInt() and 0xFF)
        val parsed = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der)) as ECPublicKey
        assertEquals(256, parsed.params.curve.field.fieldSize)
        assertEquals(
            java.math.BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16),
            parsed.params.order,
        )
        assertArrayEquals(der, parsed.encoded)
    }

    @Test
    fun twoSessionsHandshakeSameSasAndExchangeMessages() {
        val h = handshake()
        assertTrue(h.host.isReady())
        assertTrue(h.client.isReady())
        val sas = h.host.sas
        assertNotNull(sas)
        assertEquals(4, sas!!.length)
        assertTrue("SAS must be uppercase hex: $sas", Regex("[0-9A-F]{4}").matches(sas))
        assertEquals(sas, h.client.sas)
        // Independently verify SAS = first 2 bytes of SHA-256(key), uppercase hex.
        assertEquals(expectedSas(aesKeyOf(h.host)), sas)
        assertEquals(expectedSas(aesKeyOf(h.client)), sas)
        assertArrayEquals(aesKeyOf(h.host), aesKeyOf(h.client))
        assertEquals(32, aesKeyOf(h.host).size)

        val messages = listOf(
            """{"type":"join","name":"Alice","role":"gamepad"}""",
            """{"type":"pad","seq":4294967295,"lx":-1.0,"ly":1.0,"rx":0.25,"ry":-0.5,"lt":0,"rt":1,"buttons":2047,"hat":8}""",
            """{"type":"join","name":"Ünïcødé 😀 日本語","role":"view"}""",
            "",
        )
        for (msg in messages) {
            val hostFrame = h.host.encryptJson(msg)
            assertNotNull(hostFrame)
            assertEquals(12 + msg.toByteArray(Charsets.UTF_8).size + 16, hostFrame!!.size)
            assertEquals(msg, h.client.decryptJson(hostFrame))
            assertNull(h.host.decryptJson(ByteArray(0)))

            val clientFrame = h.client.encryptJson(msg)
            assertNotNull(clientFrame)
            assertEquals(msg, h.host.decryptJson(clientFrame!!))
        }

        // Fresh random IV per frame even for identical plaintext.
        val one = h.host.encryptJson(messages[0])!!
        val two = h.host.encryptJson(messages[0])!!
        assertFalse(one.contentEquals(two))
        assertFalse(one.copyOfRange(0, 12).contentEquals(two.copyOfRange(0, 12)))
        assertEquals(messages[0], h.client.decryptJson(one))
        assertEquals(messages[0], h.client.decryptJson(two))
    }

    @Test
    fun sessionSasUsesKnownWebCryptoKeyVectorFormula() {
        // Fixed Node vector key -> SAS "3F44" (computed independently of RemoteCryptoSession).
        val key = deriveNodeVectorKey()
        assertEquals(keyHex, key.toHex())
        assertEquals(sasHex, expectedSas(key))
        // And a live session's SAS follows that same formula over its own derived key.
        val h = handshake()
        assertEquals(expectedSas(aesKeyOf(h.host)), h.host.sas)
        assertEquals(expectedSas(aesKeyOf(h.client)), h.client.sas)
    }

    @Test
    fun nodeWebCryptoVectorInterop() {
        val hostPrivate = privateKey(hostPkcs8B64u)
        val hostPublic = publicKey(hostSpkiB64u)
        val clientPrivate = privateKey(clientPkcs8B64u)
        val clientPublic = publicKey(clientSpkiB64u)

        // JCA preserves the exact WebCrypto SPKI DER bytes.
        assertArrayEquals(RemoteCrypto.unb64u(hostSpkiB64u), hostPublic.encoded)
        assertArrayEquals(RemoteCrypto.unb64u(clientSpkiB64u), clientPublic.encoded)

        // ECDH raw 32-byte X coordinate matches WebCrypto deriveBits(..., 256) both directions.
        assertArrayEquals(hex(sharedHex), ecdh(hostPrivate, clientPublic))
        assertArrayEquals(hex(sharedHex), ecdh(clientPrivate, hostPublic))

        val ticket = RemoteCrypto.unb64u(ticketB64u)!!
        assertEquals(16, ticket.size)
        val info = "omadesk/remote/v1/$sessionB64u".toByteArray(Charsets.UTF_8)
        val key = RemoteCrypto.hkdfSha256(hex(sharedHex), ticket, info, 32)
        assertEquals(keyHex, key.toHex())
        assertEquals(sasHex, expectedSas(key))

        // AES-256-GCM with fixed key/IV yields the exact WebCrypto ciphertext||tag frame.
        val iv = hex(ivHex)
        val frame = gcmFrame(key, iv, vectorPlaintext.toByteArray(Charsets.UTF_8))
        assertEquals(vectorFrameHex, frame.toHex())

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val decoded = cipher.doFinal(hex(vectorFrameHex), 12, hex(vectorFrameHex).size - 12)
        assertEquals(vectorPlaintext, String(decoded, Charsets.UTF_8))
    }

    private fun deriveNodeVectorKey(): ByteArray {
        val shared = ecdh(privateKey(hostPkcs8B64u), publicKey(clientSpkiB64u))
        assertArrayEquals(hex(sharedHex), shared)
        return RemoteCrypto.hkdfSha256(
            shared,
            RemoteCrypto.unb64u(ticketB64u)!!,
            "omadesk/remote/v1/$sessionB64u".toByteArray(Charsets.UTF_8),
            32,
        )
    }

    // ---- acceptPeer validation / failure handling ----

    @Test
    fun acceptPeerRejectsInvalidTicketSessionAndPeerEncoding() {
        val peer = RemoteCrypto.newSession()
        val ticket = RemoteCrypto.newTicketB64u()
        val sessionId = RemoteCrypto.newTicketB64u()

        fun rejects(pub: String = peer.publicKeyB64u, t: String = ticket, s: String = sessionId) {
            val candidate = RemoteCrypto.newSession()
            assertFalse("acceptPeer should reject pub=${pub.take(24)} t=${t.take(24)} s=${s.take(24)}",
                candidate.acceptPeer(pub, t, s))
            assertFalse(candidate.isReady())
            assertNull(candidate.sas)
            assertNull(candidate.encryptJson("{}"))
            assertNull(candidate.decryptJson(ByteArray(64)))
        }

        // Ticket must be canonical base64url decoding to exactly 16 bytes.
        rejects(t = "")
        rejects(t = RemoteCrypto.b64u(ByteArray(0)))
        rejects(t = RemoteCrypto.b64u(ByteArray(15)))
        rejects(t = RemoteCrypto.b64u(ByteArray(17)))
        rejects(t = RemoteCrypto.b64u(ByteArray(32)))
        rejects(t = ticket + "=")
        rejects(t = ticket.dropLast(1) + "+")
        rejects(t = "A")

        // Session id must be canonical base64url and non-empty.
        rejects(s = "")
        rejects(s = sessionId + "=")
        rejects(s = sessionId + "!")
        rejects(s = "A")
        rejects(s = "AB") // non-canonical trailing bits

        // Peer key must be canonical base64url of a valid P-256 SPKI.
        rejects(pub = "")
        rejects(pub = "not base64!")
        rejects(pub = peer.publicKeyB64u + "=")
        rejects(pub = "AAAA")
        rejects(pub = RemoteCrypto.b64u(ByteArray(32)))
        rejects(pub = RemoteCrypto.b64u(ByteArray(600) { 1 }))
    }

    @Test
    fun acceptPeerRejectsNonP256AndOffCurvePeerKeys() {
        val ticket = RemoteCrypto.newTicketB64u()
        val sessionId = RemoteCrypto.newTicketB64u()

        // Valid EC key on a different curve (P-384).
        val p384 = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp384r1"))
        }.generateKeyPair()
        val s1 = RemoteCrypto.newSession()
        assertFalse(s1.acceptPeer(RemoteCrypto.b64u(p384.public.encoded), ticket, sessionId))
        assertFalse(s1.isReady())

        // P-256 SPKI with a point flipped off the curve.
        val peer = RemoteCrypto.newSession()
        val spki = RemoteCrypto.unb64u(peer.publicKeyB64u)!!
        val offCurve = spki.copyOf()
        offCurve[offCurve.lastIndex] = (offCurve[offCurve.lastIndex].toInt() xor 0x01).toByte()
        val s2 = RemoteCrypto.newSession()
        assertFalse(s2.acceptPeer(RemoteCrypto.b64u(offCurve), ticket, sessionId))
        assertFalse(s2.isReady())

        // Raw uncompressed point bytes are not a valid SPKI structure.
        val rawPoint = RemoteCrypto.b64u(spki.copyOfRange(spki.size - 65, spki.size))
        val s3 = RemoteCrypto.newSession()
        assertFalse(s3.acceptPeer(rawPoint, ticket, sessionId))
        assertFalse(s3.isReady())
    }

    @Test
    fun acceptPeerCanOnlyBeUsedOnce() {
        val h = handshake()
        val originalKey = aesKeyOf(h.host).copyOf()
        val originalSas = h.host.sas
        val third = RemoteCrypto.newSession()

        assertFalse(h.host.acceptPeer(third.publicKeyB64u, h.ticket, h.sessionId))
        assertTrue(h.host.isReady())
        assertEquals(originalSas, h.host.sas)
        assertArrayEquals(originalKey, aesKeyOf(h.host))
        // Existing channel keeps working after the rejected second attempt.
        val frame = h.client.encryptJson("""{"type":"ping","seq":1}""")!!
        assertEquals("""{"type":"ping","seq":1}""", h.host.decryptJson(frame))

        // A failed first attempt consumes the session too (retry requires a new session).
        val consumed = RemoteCrypto.newSession()
        assertFalse(consumed.acceptPeer("AAAA", h.ticket, h.sessionId))
        assertFalse(consumed.acceptPeer(third.publicKeyB64u, h.ticket, h.sessionId))
        assertFalse(consumed.isReady())
        assertNull(consumed.sas)
    }

    @Test
    fun wrongTicketOrSessionIdCannotDecrypt() {
        val host = RemoteCrypto.newSession()
        val goodClient = RemoteCrypto.newSession()
        val ticket = RemoteCrypto.newTicketB64u()
        val sessionId = RemoteCrypto.newTicketB64u()
        assertTrue(host.acceptPeer(goodClient.publicKeyB64u, ticket, sessionId))
        assertTrue(goodClient.acceptPeer(host.publicKeyB64u, ticket, sessionId))

        val hostFrame = host.encryptJson("""{"type":"pong","seq":7,"t":123}""")!!
        assertEquals("""{"type":"pong","seq":7,"t":123}""", goodClient.decryptJson(hostFrame))

        // Same host ephemeral key, different ticket -> different derived key.
        var otherTicket = RemoteCrypto.newTicketB64u()
        while (otherTicket == ticket) otherTicket = RemoteCrypto.newTicketB64u()
        val wrongTicketClient = RemoteCrypto.newSession()
        assertTrue(wrongTicketClient.acceptPeer(host.publicKeyB64u, otherTicket, sessionId))
        assertTrue(wrongTicketClient.isReady())
        assertNull(wrongTicketClient.decryptJson(hostFrame))
        val wrongTicketFrame = wrongTicketClient.encryptJson("""{"type":"ping","seq":1}""")!!
        assertNull(goodClient.decryptJson(wrongTicketFrame))
        assertNull(host.decryptJson(wrongTicketFrame))

        // Same ticket, different session id -> different derived key (info bound).
        var otherSession = RemoteCrypto.newTicketB64u()
        while (otherSession == sessionId) otherSession = RemoteCrypto.newTicketB64u()
        val wrongSessionClient = RemoteCrypto.newSession()
        assertTrue(wrongSessionClient.acceptPeer(host.publicKeyB64u, ticket, otherSession))
        assertTrue(wrongSessionClient.isReady())
        assertNull(wrongSessionClient.decryptJson(hostFrame))
        assertNull(goodClient.decryptJson(wrongSessionClient.encryptJson("{}")!!))
    }

    // ---- frame integrity / limits ----

    @Test
    fun decryptRejectsTamperedOrMalformedFrames() {
        val h = handshake()
        val json = """{"type":"pad","seq":1,"lx":0.5,"ly":-0.25,"buttons":3,"hat":2}"""
        val frame = h.client.encryptJson(json)!!
        assertEquals(json, h.host.decryptJson(frame))

        for (index in listOf(0, 5, 11, 12, 13, frame.size / 2, frame.size - 17, frame.size - 1)) {
            val tampered = frame.copyOf()
            tampered[index] = (tampered[index].toInt() xor 0x01).toByte()
            assertNull("tampering index $index must fail authentication", h.host.decryptJson(tampered))
        }
        // Truncations and garbage frames.
        assertNull(h.host.decryptJson(frame.copyOfRange(0, frame.size - 1)))
        assertNull(h.host.decryptJson(frame.copyOfRange(0, 27)))
        assertNull(h.host.decryptJson(frame.copyOfRange(0, 12)))
        assertNull(h.host.decryptJson(ByteArray(0)))
        assertNull(h.host.decryptJson(ByteArray(27)))
        assertNull(h.host.decryptJson(ByteArray(28)))
        assertNull(h.host.decryptJson(ByteArray(8192)))
        assertNull(h.host.decryptJson(ByteArray(8193)))
        assertNull(h.host.decryptJson(ByteArray(16384)))
        // Frame encrypted under the wrong key.
        val other = handshake()
        assertNull(other.host.decryptJson(frame))
        // Valid frame still decrypts after the failed attempts.
        assertEquals(json, h.host.decryptJson(frame))
        // Ciphertext from the peer is also rejected before the handshake key exists.
        assertNull(RemoteCrypto.newSession().decryptJson(frame))
    }

    @Test
    fun encryptEnforcesUtf8PlaintextLimit() {
        val h = handshake()
        val maxAscii = "a".repeat(RemoteCrypto.MAX_PLAINTEXT_BYTES)
        val maxFrame = h.host.encryptJson(maxAscii)
        assertNotNull(maxFrame)
        assertEquals(12 + 4096 + 16, maxFrame!!.size)
        assertEquals(maxAscii, h.client.decryptJson(maxFrame))
        assertNull(h.host.encryptJson("a".repeat(4097)))

        // Limit counts UTF-8 bytes, not UTF-16 chars.
        val maxTwoByte = "é".repeat(2048) // 4096 bytes
        assertEquals(2048, maxTwoByte.length)
        val twoByteFrame = h.host.encryptJson(maxTwoByte)
        assertNotNull(twoByteFrame)
        assertEquals(maxTwoByte, h.client.decryptJson(twoByteFrame!!))
        assertNull(h.host.encryptJson("é".repeat(2049))) // 4098 bytes
        assertNull(h.host.encryptJson("😀".repeat(1025))) // 4100 bytes
        assertNotNull(h.host.encryptJson("😀".repeat(1024))) // 4096 bytes

        // Empty plaintext is a valid 28-byte authenticated frame.
        val emptyFrame = h.host.encryptJson("")
        assertNotNull(emptyFrame)
        assertEquals(28, emptyFrame!!.size)
        assertEquals("", h.client.decryptJson(emptyFrame))
        assertTrue(RemoteCrypto.MAX_FRAME_BYTES >= 12 + RemoteCrypto.MAX_PLAINTEXT_BYTES + 16)
    }

    @Test
    fun decryptRejectsAuthenticatedOversizePlaintextAndInvalidUtf8() {
        // Inject a known key so we can authenticate frames with arbitrary plaintext contents.
        val key = hex(keyHex)
        val session = sessionWithRawKey(key)
        val iv = hex(ivHex)

        assertEquals(vectorPlaintext, session.decryptJson(hex(vectorFrameHex)))
        assertEquals("a".repeat(4096), session.decryptJson(gcmFrame(key, iv, ByteArray(4096) { 'a'.code.toByte() })))
        assertNull(session.decryptJson(gcmFrame(key, iv, ByteArray(4097) { 'a'.code.toByte() })))
        assertNull(session.decryptJson(gcmFrame(key, iv, ByteArray(6000) { 'b'.code.toByte() })))

        // Strict UTF-8: malformed sequences fail the whole frame.
        val invalidUtf8 = listOf(
            byteArrayOf(0xC3.toByte(), 0x28),
            byteArrayOf(0x80.toByte()),
            byteArrayOf(0xE2.toByte(), 0x82.toByte()),
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()), // UTF-8-encoded surrogate
            byteArrayOf(0xC0.toByte(), 0xAF.toByte()), // overlong '/'
            byteArrayOf(0xFF.toByte()),
        )
        for (bad in invalidUtf8) {
            assertNull(session.decryptJson(gcmFrame(key, iv, bad)))
        }
        assertEquals("😀", session.decryptJson(gcmFrame(key, iv, "😀".toByteArray(Charsets.UTF_8))))
        assertEquals("", session.decryptJson(gcmFrame(key, iv, ByteArray(0))))
    }

    @Test
    fun concurrentEncryptDecryptIsThreadSafe() {
        val h = handshake()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = (0 until 4).map { worker ->
                pool.submit<Boolean> {
                    for (i in 0 until 40) {
                        val seq = worker * 1000 + i
                        val toHost = """{"type":"pad","seq":$seq,"lx":0.5,"ly":-0.5,"buttons":${i and 0x7FF}}"""
                        val frame = h.client.encryptJson(toHost) ?: return@submit false
                        if (h.host.decryptJson(frame) != toHost) return@submit false
                        val toClient = """{"type":"pong","seq":$seq,"t":${1_700_000_000_000L + seq}}"""
                        val reply = h.host.encryptJson(toClient) ?: return@submit false
                        if (h.client.decryptJson(reply) != toClient) return@submit false
                    }
                    true
                }
            }
            for (future in futures) assertTrue(future.get(30, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
    }
}
