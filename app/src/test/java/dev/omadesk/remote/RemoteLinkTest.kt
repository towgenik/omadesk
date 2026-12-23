package dev.omadesk.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class RemoteLinkTest {
    private val session = "AAAAAAAAAAAAAAAAAAAAAA" // 16 zero bytes, canonical b64u
    private val ticket = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(ByteArray(16) { (it + 1).toByte() })

    private fun payloadOf(json: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray(StandardCharsets.UTF_8))

    private fun jsonWith(
        version: Any? = 1,
        s: Any? = session,
        t: Any? = ticket,
        e: Any? = 1_800_000_000L,
        extra: String = "",
    ): String {
        val parts = ArrayList<String>()
        if (version != null) parts.add("\"v\":${jsonValue(version)}")
        if (s != null) parts.add("\"s\":${jsonValue(s)}")
        if (t != null) parts.add("\"t\":${jsonValue(t)}")
        if (e != null) parts.add("\"e\":${jsonValue(e)}")
        if (extra.isNotEmpty()) parts.add(extra)
        return "{" + parts.joinToString(",") + "}"
    }

    private data class Raw(val json: String)

    private fun jsonValue(v: Any?): String = when (v) {
        null -> "null"
        is Raw -> v.json
        is String -> "\"$v\""
        is Number -> v.toString()
        is Boolean -> v.toString()
        else -> error("unsupported")
    }

    private fun info(
        lan: String? = "192.168.1.5:8787",
        tunnel: String? = "https://omadesk.trycloudflare.com",
        expiry: Long = 1_800_000_000L,
    ) = RemoteJoinInfo(
        version = 1,
        sessionId = session,
        ticket = ticket,
        expirySeconds = expiry,
        lan = lan,
        tunnel = tunnel,
    )

    private fun assertEncodeRejected(candidate: RemoteJoinInfo, label: String = candidate.toString()) {
        var threw = false
        try {
            RemoteLink.encodePayload(candidate)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("expected IllegalArgumentException for $label", threw)
    }

    @Test
    fun newSessionIdAndTicketAreRandomCanonical16ByteTokens() {
        val ids = HashSet<String>()
        val tickets = HashSet<String>()
        repeat(32) {
            val id = RemoteLink.newSessionId()
            val ticket = RemoteLink.newTicket()
            ids.add(id)
            tickets.add(ticket)
            for (token in listOf(id, ticket)) {
                assertEquals(22, token.length)
                assertTrue(token.all { it.isLetterOrDigit() || it == '-' || it == '_' })
                assertFalse(token.contains('='))
                assertEquals(16, Base64.getUrlDecoder().decode(token).size)
            }
        }
        assertEquals(32, ids.size)
        assertEquals(32, tickets.size)
        assertTrue(ids.intersect(tickets).isEmpty())
    }

    @Test
    fun roundtripWithLanAndTunnel() {
        val original = info()
        val payload = RemoteLink.encodePayload(original)
        val decoded = RemoteLink.decodePayload(payload)
        assertEquals(original, decoded)
    }

    @Test
    fun roundtripLanOnlyOmitsTunnelField() {
        val original = info(tunnel = null)
        val payload = RemoteLink.encodePayload(original)
        val decoded = RemoteLink.decodePayload(payload)
        assertEquals(original, decoded)
        assertNull(decoded?.tunnel)
        val json = String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8)
        assertTrue(json.contains("\"a\":\"192.168.1.5:8787\""))
        assertFalse(json.contains("\"u\""))
    }

    @Test
    fun roundtripTunnelOnlyOmitsLanField() {
        val original = info(lan = null)
        val payload = RemoteLink.encodePayload(original)
        val decoded = RemoteLink.decodePayload(payload)
        assertEquals(original, decoded)
        val json = String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8)
        assertTrue(json.contains("\"u\":\"https://omadesk.trycloudflare.com\""))
        assertFalse(json.contains("\"a\""))
    }

    @Test
    fun blankEndpointsAreTreatedAsOmittedButAtLeastOneEndpointIsRequired() {
        // Neither a nor u: the payload cannot describe a reachable host, so it is rejected.
        val bare = info(lan = null, tunnel = null)
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith())))
        assertEncodeRejected(bare)
        assertEncodeRejected(info(lan = "   ", tunnel = ""))

        // A blank LAN is omitted when a tunnel is present (tunnel-only payload).
        val blankLan = info(lan = "   ")
        val tunnelOnly = info(lan = null)
        val tunnelPayload = RemoteLink.encodePayload(blankLan)
        assertEquals(tunnelOnly, RemoteLink.decodePayload(tunnelPayload))
        val tunnelJson = String(Base64.getUrlDecoder().decode(tunnelPayload), StandardCharsets.UTF_8)
        assertFalse(tunnelJson.contains("\"a\""))
        assertTrue(tunnelJson.contains("\"u\":\"https://omadesk.trycloudflare.com\""))

        // A blank tunnel is omitted when a LAN endpoint is present (LAN-only payload).
        val lanOnly = info(tunnel = "")
        val lanPayload = RemoteLink.encodePayload(lanOnly)
        assertEquals(info(tunnel = null), RemoteLink.decodePayload(lanPayload))
        val lanJson = String(Base64.getUrlDecoder().decode(lanPayload), StandardCharsets.UTF_8)
        assertTrue(lanJson.contains("\"a\":\"192.168.1.5:8787\""))
        assertFalse(lanJson.contains("\"u\""))
    }

    @Test
    fun tunnelOnlyPayloadRoundtripsThroughDecodeParseLinkAndLinkBuild() {
        val tunnelOnly = info(lan = null)
        val payload = RemoteLink.encodePayload(tunnelOnly)
        assertEquals(tunnelOnly, RemoteLink.decodePayload(payload))
        // Handcrafted host payload without "a" (the tunnel-only case emitted by RemoteServer).
        assertEquals(tunnelOnly, RemoteLink.decodePayload(payloadOf(jsonWith(extra = "\"u\":\"https://omadesk.trycloudflare.com\""))))

        val link = RemoteLink.buildTunnelLink("https://omadesk.trycloudflare.com", tunnelOnly)
        assertEquals("https://omadesk.trycloudflare.com/join#$payload", link)
        assertEquals(tunnelOnly, RemoteLink.parseLink(link))
        // Building a tunnel link from endpoint-less info fills in the tunnel origin.
        val filled = RemoteLink.buildTunnelLink("https://omadesk.trycloudflare.com", info(lan = null, tunnel = null))
        assertEquals(tunnelOnly, RemoteLink.parseLink(filled))

        // Legacy payloads with both endpoints stay accepted.
        assertEquals(info(), RemoteLink.decodePayload(RemoteLink.encodePayload(info())))
        // LAN-only payloads stay accepted.
        assertEquals(info(tunnel = null), RemoteLink.decodePayload(RemoteLink.encodePayload(info(tunnel = null))))

        // Neither endpoint is rejected in every entry point.
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith())))
        assertEncodeRejected(info(lan = null, tunnel = null))
    }

    @Test
    fun payloadIsCompactJsonInBase64UrlWithoutPadding() {
        val payload = RemoteLink.encodePayload(info())
        assertTrue(payload.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertFalse(payload.contains('='))
        assertFalse(payload.contains('+'))
        assertFalse(payload.contains('/'))
        assertEquals(payload, Base64.getUrlEncoder().withoutPadding().encodeToString(Base64.getUrlDecoder().decode(payload)))
        val json = String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8)
        assertTrue(json.startsWith("{\"v\":1,\"s\":\"$session\",\"t\":\"$ticket\",\"e\":1800000000,\"a\":\"192.168.1.5:8787\",\"u\":\"https://"))
        assertFalse(json.contains(" "))
        assertFalse(json.contains("\n"))
        assertTrue(json.endsWith("}"))
    }

    @Test
    fun acceptsLongMaxExpiryAndRejectsMalformedPayloadStrings() {
        val max = info(expiry = Long.MAX_VALUE)
        assertEquals(max, RemoteLink.decodePayload(RemoteLink.encodePayload(max)))

        assertNull(RemoteLink.decodePayload(null))
        assertNull(RemoteLink.decodePayload(""))
        assertNull(RemoteLink.decodePayload("not base64!"))
        assertNull(RemoteLink.decodePayload("e30")) // "{}"
        assertNull(RemoteLink.decodePayload("e30=")) // padded
        assertNull(RemoteLink.decodePayload("A")) // truncated
        assertNull(RemoteLink.decodePayload("a".repeat(2049))) // oversized
        assertNull(RemoteLink.decodePayload("!!!!"))
        assertNull(RemoteLink.decodePayload(payloadOf("not json")))
        assertNull(RemoteLink.decodePayload(payloadOf("[]")))
        assertNull(RemoteLink.decodePayload(payloadOf("\"string\"")))
    }

    @Test
    fun rejectsTruncatedTrailingGarbageDuplicateAndUnknownKeys() {
        val good = RemoteLink.encodePayload(info())
        assertNull(RemoteLink.decodePayload(good.dropLast(3)))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith() + " trailing")))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith().dropLast(1))))
        val dup = "{\"v\":1,\"v\":1,\"s\":\"$session\",\"t\":\"$ticket\",\"e\":1}"
        assertNull(RemoteLink.decodePayload(payloadOf(dup)))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(extra = "\"x\":1"))))
        // Trailing comma / malformed separators.
        assertNull(RemoteLink.decodePayload(payloadOf("{\"v\":1,\"s\":\"$session\",\"t\":\"$ticket\",\"e\":1,}")))
        assertNull(RemoteLink.decodePayload(payloadOf("{\"v\":1 \"s\":\"$session\"}")))
    }

    @Test
    fun rejectsBadVersion() {
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(version = 2))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(version = 0))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(version = "1"))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(version = 1.0))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(version = true))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(version = null))))
        assertNotNull(RemoteLink.decodePayload(payloadOf(jsonWith(extra = "\"a\":\"192.168.1.5:8787\""))))
    }

    @Test
    fun rejectsInvalidSessionAndTicketIds() {
        val shortId = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(15))
        val longId = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(17))
        val paddedId = Base64.getUrlEncoder().encodeToString(ByteArray(16)) // ends with '=='
        val exploded = session.dropLast(1) + "!"

        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(s = shortId))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(s = longId))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(s = paddedId))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(s = exploded))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(s = ""))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(s = null))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(t = shortId))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(t = paddedId))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(t = null))))
        // Non-canonical last character: same 16 zero bytes but with non-zero trailing pad bits.
        val nonCanonicalId = session.dropLast(1) + "B"
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(s = nonCanonicalId))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(t = nonCanonicalId))))
        // '=' padding is rejected.
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(s = session + "=="))))
    }

    @Test
    fun rejectsInvalidExpiry() {
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(e = 0))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(e = -5))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(e = "1800000000"))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(e = 1.5))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(e = 1800000000.0))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(e = null))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(e = Raw("99999999999999999999999999")))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(e = true))))
        assertNotNull(RemoteLink.decodePayload(payloadOf(jsonWith(e = 1, extra = "\"a\":\"192.168.1.5:8787\""))))
    }

    @Test
    fun acceptsValidLanEndpoints() {
        for (lan in listOf(
            "192.168.1.5:8787",
            "10.0.0.1:1",
            "127.0.0.1:65535",
            "[::1]:8787",
            "[fe80::1]:8787",
            "localhost:8787",
            "phone.local:8787",
            "my-host:8080",
        )) {
            val decoded = RemoteLink.decodePayload(RemoteLink.encodePayload(info(lan = lan, tunnel = null)))
            assertNotNull("expected valid LAN $lan", decoded)
            assertEquals(lan, decoded?.lan)
        }
    }

    @Test
    fun rejectsInvalidLanEndpoints() {
        val bad = listOf(
            "",
            "   ",
            "192.168.1.5", // no port
            "192.168.1.5:", // empty port
            "192.168.1.5:0",
            "192.168.1.5:65536",
            "192.168.1.5:08787",
            "192.168.1.5:abc",
            "192.168.1.5:8787 ", // trailing space
            " 192.168.1.5:8787",
            "192.168.1.5:8787\n",
            "192.168.1.5:8787/evil",
            "http://192.168.1.5:8787",
            "user@192.168.1.5:8787",
            "192.168.1.5:8787?x=1",
            "192.168.1.5:8787#x",
            "999.1.1.1:8787",
            "01.2.3.4:8787",
            "::1:8787", // unbracketed IPv6
            "[::1]", // no port
            "[::1]8787",
            "[:::1]:8787",
            "[12345::1]:8787",
            "host name:8787",
            "host_name:8787",
            "a".repeat(250) + ":8787", // overlong
        )
        for (lan in bad) {
            // A valid tunnel is present so rejection is caused by the bad LAN value itself.
            assertNull(
                "expected invalid LAN '$lan'",
                RemoteLink.decodePayload(payloadOf(jsonWith(extra = "\"a\":${jsonValue(lan)},\"u\":\"https://example.com\""))),
            )
        }
    }

    @Test
    fun acceptsValidTunnelOrigins() {
        for (tunnel in listOf(
            "https://omadesk.trycloudflare.com",
            "https://example.com",
            "https://example.com:8443",
            "https://sub-domain.example.co.id",
            "https://[2001:db8::1]",
            "https://[::1]:8443",
            "https://localhost",
        )) {
            val decoded = RemoteLink.decodePayload(RemoteLink.encodePayload(info(lan = null, tunnel = tunnel)))
            assertNotNull("expected valid tunnel $tunnel", decoded)
            assertEquals(tunnel, decoded?.tunnel)
        }
    }

    @Test
    fun rejectsInvalidTunnelOrigins() {
        val bad = listOf(
            "",
            "   ",
            "http://example.com",
            "https://",
            "https://example.com/",
            "https://example.com/path",
            "https://example.com?x=1",
            "https://example.com#frag",
            "https://user@example.com",
            "https://example.com:0",
            "https://example.com:99999",
            "https://example.com:",
            "https://example.com ",
            " https://example.com",
            "https://example.com\n",
            "https://exa mple.com",
            "https://exa\"mple.com",
            "https://[::1]:8443/",
            "HTTPS://example.com",
            "ftp://example.com",
            "https://" + "a".repeat(250),
        )
        for (tunnel in bad) {
            // A valid LAN endpoint is present so rejection is caused by the bad tunnel value itself.
            assertNull(
                "expected invalid tunnel '$tunnel'",
                RemoteLink.decodePayload(payloadOf(jsonWith(extra = "\"a\":\"192.168.1.5:8787\",\"u\":${jsonValue(tunnel)}"))),
            )
        }
    }

    @Test
    fun rejectsInvalidOptionalFieldTypesInPayload() {
        val goodLan = "\"a\":\"192.168.1.5:8787\""
        val goodTunnel = "\"u\":\"https://example.com\""
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(extra = "\"a\":123,$goodTunnel"))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(extra = "\"a\":null,$goodTunnel"))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(extra = "\"a\":\"\",$goodTunnel"))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(extra = "\"a\":[],$goodTunnel"))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(extra = "$goodLan,\"u\":true"))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(extra = "$goodLan,\"u\":null"))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(extra = "$goodLan,\"u\":\"\""))))
        assertNull(RemoteLink.decodePayload(payloadOf(jsonWith(extra = "$goodLan,\"u\":{}"))))
    }

    @Test
    fun encodePayloadRejectsInvalidInfo() {
        val invalid = listOf(
            info().copy(version = 2),
            info().copy(sessionId = "short"),
            info().copy(ticket = "!" + ticket.drop(1)),
            info().copy(expirySeconds = 0),
            info().copy(expirySeconds = -1),
            info(tunnel = null).copy(lan = "bad lan"),
            info(lan = null).copy(tunnel = "https://example.com/"),
            info(lan = null, tunnel = null),
            info(lan = "   ", tunnel = ""),
        )
        for (candidate in invalid) assertEncodeRejected(candidate)
    }

    @Test
    fun buildLinksAndLinksList() {
        val both = info()
        val payload = RemoteLink.encodePayload(both)
        assertEquals("http://192.168.1.5:8787/join#$payload", RemoteLink.buildLanLink("192.168.1.5:8787", both))
        assertEquals("https://omadesk.trycloudflare.com/join#$payload", RemoteLink.buildTunnelLink("https://omadesk.trycloudflare.com", both))
        assertEquals(
            listOf(
                "http://192.168.1.5:8787/join#$payload",
                "https://omadesk.trycloudflare.com/join#$payload",
            ),
            RemoteLink.links(both),
        )
        val lanOnlyPayload = RemoteLink.encodePayload(info(tunnel = null))
        assertEquals(listOf("http://192.168.1.5:8787/join#$lanOnlyPayload"), RemoteLink.links(info(tunnel = null)))
        val tunnelOnlyPayload = RemoteLink.encodePayload(info(lan = null))
        assertEquals(listOf("https://omadesk.trycloudflare.com/join#$tunnelOnlyPayload"), RemoteLink.links(info(lan = null)))
        assertTrue(RemoteLink.links(info(lan = null, tunnel = null)).isEmpty())

        assertNull(RemoteLink.buildLanLink(null, both))
        assertNull(RemoteLink.buildLanLink("bad endpoint", both))
        assertNull(RemoteLink.buildLanLink("192.168.1.5", both))
        assertNull(RemoteLink.buildTunnelLink(null, both))
        assertNull(RemoteLink.buildTunnelLink("http://example.com", both))
        assertNull(RemoteLink.buildTunnelLink("https://example.com/", both))
        assertNull(RemoteLink.buildLanLink("192.168.1.5:8787", info().copy(expirySeconds = -1)))
        assertNull(RemoteLink.buildTunnelLink("https://example.com", info().copy(ticket = "bad")))
    }

    @Test
    fun parseLinkAcceptsHttpAndHttpsJoinAndRootPaths() {
        val both = info()
        val payload = RemoteLink.encodePayload(both)
        val urls = listOf(
            "http://192.168.1.5:8787/join#$payload",
            "http://192.168.1.5:8787/#$payload",
            "http://192.168.1.5:8787/join?foo=bar#$payload",
            "http://localhost:8787/join#$payload",
            "http://[::1]:8787/join#$payload",
            "https://omadesk.trycloudflare.com/join#$payload",
            "https://omadesk.trycloudflare.com/#$payload",
            "https://omadesk.trycloudflare.com:8443/join?x=1&y=2#$payload",
        )
        for (url in urls) {
            assertEquals("failed $url", both, RemoteLink.parseLink(url))
        }
    }

    @Test
    fun parseLinkRejectsUnsafeSchemesAndMissingOrMalformedFragments() {
        val payload = RemoteLink.encodePayload(info())
        val bad = listOf(
            null,
            "",
            "javascript:alert(1)#$payload",
            "data:text/html,#$payload",
            "file:///join#$payload",
            "ftp://example.com/join#$payload",
            "HTTP://192.168.1.5:8787/join#$payload", // scheme must be lowercase
            "http://192.168.1.5:8787/join",
            "http://192.168.1.5:8787/join#",
            "http://192.168.1.5:8787/join#not-valid!",
            "http://192.168.1.5:8787/join#$payload#extra",
            "http://192.168.1.5:8787/other#$payload",
            "http://192.168.1.5:8787/join/extra#$payload",
            "http://192.168.1.5/join#$payload", // http requires explicit port
            "http://192.168.1.5:8787#payload",
            "http://user@192.168.1.5:8787/join#$payload",
            "http://192.168.1.5:8787 /join#$payload",
            " http://192.168.1.5:8787/join#$payload",
            "http:///join#$payload",
            "https://example.com/join#",
            "https://example.com/join#bad!",
            "https://example.com:99999/join#$payload",
            "https://example.com/join#$payload\n",
        )
        for (url in bad) {
            assertNull("expected reject: $url", RemoteLink.parseLink(url))
        }
    }

    @Test
    fun parseLinkIgnoresQueryAndDoesNotTrustAuthorityOrPathForPayload() {
        // Query values that look like another payload are ignored; only the fragment is decoded.
        val payload = RemoteLink.encodePayload(info(lan = null, tunnel = "https://example.com"))
        val other = RemoteLink.encodePayload(info(lan = null, tunnel = "https://other.example"))
        val url = "https://example.com/join?payload=$other&session=$session#$payload"
        assertEquals(info(lan = null, tunnel = "https://example.com"), RemoteLink.parseLink(url))
        // Plain http link to any authority still decodes the same payload (payload is self-contained).
        val lan = RemoteLink.parseLink("http://10.0.0.9:9999/join?x=1#${RemoteLink.encodePayload(info(tunnel = null))}")
        assertEquals(info(tunnel = null), lan)
    }

    @Test
    fun sanitizeDisplayNameNormalizesAndBounds() {
        assertEquals("Alice", RemoteLink.sanitizeDisplayName("  Alice  "))
        assertEquals("Player", RemoteLink.sanitizeDisplayName(null))
        assertEquals("Player", RemoteLink.sanitizeDisplayName(""))
        assertEquals("Player", RemoteLink.sanitizeDisplayName("   \t\n "))
        assertEquals("Ghost", RemoteLink.sanitizeDisplayName("\u0000\u0007\u001F\u007F", fallback = "Ghost"))
        assertEquals("Guest", RemoteLink.sanitizeDisplayName("", fallback = "  Guest  "))
        assertEquals("Player", RemoteLink.sanitizeDisplayName("", fallback = ""))
        assertEquals("Player", RemoteLink.sanitizeDisplayName("", fallback = "\u0001\u0002"))
        assertEquals("ABC", RemoteLink.sanitizeDisplayName("A\u0000B\u202EC\u0007"))
        assertEquals("AliceBob", RemoteLink.sanitizeDisplayName("Alice\nBob"))
        assertEquals("AB", RemoteLink.sanitizeDisplayName("  A\tB  "))
        assertEquals("Pemain", RemoteLink.sanitizeDisplayName("Pemain", fallback = "Player"))
        assertEquals("玩家", RemoteLink.sanitizeDisplayName("  玩家  "))
    }

    @Test
    fun sanitizeDisplayNameCapsAt32CharsWithoutSplittingSurrogates() {
        assertEquals(32, RemoteLink.sanitizeDisplayName("a".repeat(100)).length)
        assertEquals("a".repeat(32), RemoteLink.sanitizeDisplayName("a".repeat(100)))
        val long = "x".repeat(31) + "😀😀" // high surrogate at index 31 would be split at 32
        val sanitized = RemoteLink.sanitizeDisplayName(long)
        assertEquals("x".repeat(31), sanitized)
        assertFalse(sanitized.last().isHighSurrogate())
        val exact = "😀".repeat(8) // 16 UTF-16 units
        assertEquals(exact, RemoteLink.sanitizeDisplayName(exact))
        val mixed = "a" + "😀".repeat(20)
        val cut = RemoteLink.sanitizeDisplayName(mixed)
        assertTrue(cut.length <= 32)
        assertFalse(cut.last().isHighSurrogate())
    }

    @Test
    fun sanitizeDisplayNameStripsFormatAndLineSeparatorCharacters() {
        val raw = "Al\u200Bice\u2028X\u2029Y\u0085Z"
        val cleaned = RemoteLink.sanitizeDisplayName(raw)
        assertEquals("AliceXYZ", cleaned)
    }

    @Test
    fun decodedTokensAreDistinctAndIdLike() {
        val id1 = RemoteLink.newSessionId()
        val id2 = RemoteLink.newSessionId()
        assertNotEquals(id1, id2)
        val link = RemoteLink.buildLanLink("192.168.0.2:8787", RemoteJoinInfo(sessionId = id1, ticket = id2, expirySeconds = 123))!!
        val decoded = RemoteLink.parseLink(link)!!
        assertEquals(id1, decoded.sessionId)
        assertEquals(id2, decoded.ticket)
        assertEquals(123L, decoded.expirySeconds)
        assertEquals("192.168.0.2:8787", decoded.lan)
        assertNull(decoded.tunnel)
    }
}
