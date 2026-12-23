package dev.omadesk.remote

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64

/**
 * Data carried in the URL fragment of a remote-play join link.
 *
 * [sessionId] and [ticket] are canonical base64url (no padding) encodings of 16 random bytes
 * (22 characters). [lan] is an `host:port` endpoint and [tunnel] is an `https://host[:port]`
 * origin without a trailing slash. At least one of [lan]/[tunnel] must be present; [lan] may be
 * omitted when [tunnel] is set (mobile data with no shareable LAN address) and vice versa.
 */
data class RemoteJoinInfo(
    val version: Int = 1,
    val sessionId: String,
    val ticket: String,
    val expirySeconds: Long,
    val lan: String? = null,
    val tunnel: String? = null,
)

/**
 * Pure-JVM join-link codec for Omadesk Remote.
 *
 * Payload: base64url (no padding) of compact JSON
 * `{"v":1,"s":"<sessionId>","t":"<ticket>","e":<expiry>,"a":"<lan>","u":"<tunnel>"}`
 * with optional `a`/`u` omitted when null/blank, but at least one of them present.
 * The payload lives only in the URL fragment.
 */
object RemoteLink {
    const val VERSION: Int = 1
    const val DEFAULT_PORT: Int = 8787

    private const val ID_BYTES = 16
    private const val ID_CHARS = 22
    private const val MAX_ENDPOINT_CHARS = 255
    private const val MAX_PAYLOAD_CHARS = 2048
    private const val MAX_JSON_BYTES = 1536
    private const val MAX_URL_CHARS = 4096
    private const val MAX_DISPLAY_NAME_CHARS = 32
    private const val DEFAULT_DISPLAY_NAME = "Player"

    private val ALLOWED_KEYS = setOf("v", "s", "t", "e", "a", "u")

    private val random = SecureRandom()
    private val b64uEncoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    private val b64uDecoder: Base64.Decoder = Base64.getUrlDecoder()

    /** New random session id: 16 bytes, base64url without padding. */
    fun newSessionId(): String = newRandomId()

    /** New random ticket: 16 bytes, base64url without padding. */
    fun newTicket(): String = newRandomId()

    private fun newRandomId(): String {
        val bytes = ByteArray(ID_BYTES)
        random.nextBytes(bytes)
        return b64uEncoder.encodeToString(bytes)
    }

    /**
     * Encode [info] as a URL-fragment payload.
     *
     * @throws IllegalArgumentException if any field is invalid (bad ids, non-positive expiry,
     * invalid LAN endpoint or tunnel origin).
     */
    fun encodePayload(info: RemoteJoinInfo): String =
        encodePayloadOrNull(info) ?: throw IllegalArgumentException("Invalid RemoteJoinInfo")

    private fun encodePayloadOrNull(info: RemoteJoinInfo): String? {
        if (info.version != VERSION) return null
        if (!isCanonicalId(info.sessionId) || !isCanonicalId(info.ticket)) return null
        if (info.expirySeconds <= 0L) return null
        val lan = info.lan?.takeIf { it.isNotBlank() }
        val tunnel = info.tunnel?.takeIf { it.isNotBlank() }
        if (lan != null && !isValidLanEndpoint(lan)) return null
        if (tunnel != null && !isValidTunnelOrigin(tunnel)) return null
        // A payload with neither endpoint is unusable: the client would have nothing to join.
        if (lan == null && tunnel == null) return null

        // All accepted values are restricted ASCII (ids are base64url, endpoints allow only
        // letters, digits, '.', '-', ':', '[', ']' and the fixed https:// prefix), so no JSON
        // string escaping is required beyond the surrounding quotes.
        val json = buildString(160) {
            append("{\"v\":").append(VERSION)
            append(",\"s\":\"").append(info.sessionId).append('"')
            append(",\"t\":\"").append(info.ticket).append('"')
            append(",\"e\":").append(info.expirySeconds)
            if (lan != null) append(",\"a\":\"").append(lan).append('"')
            if (tunnel != null) append(",\"u\":\"").append(tunnel).append('"')
            append('}')
        }
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > MAX_JSON_BYTES) return null
        val payload = b64uEncoder.encodeToString(bytes)
        return payload.takeIf { it.length <= MAX_PAYLOAD_CHARS }
    }

    /**
     * Strictly decode a fragment payload. Returns null on any malformed input: invalid/non-canonical
     * base64url, bad UTF-8/JSON, wrong version/types, unknown keys, non-canonical ids, non-positive
     * expiry or invalid endpoints.
     */
    fun decodePayload(payload: String?): RemoteJoinInfo? {
        if (payload.isNullOrEmpty() || payload.length > MAX_PAYLOAD_CHARS) return null
        for (c in payload) if (!isB64uChar(c)) return null
        val bytes = try {
            b64uDecoder.decode(payload)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.isEmpty() || bytes.size > MAX_JSON_BYTES) return null
        // Reject padded / non-canonical encodings (trailing bits, '=' padding, etc.).
        if (b64uEncoder.encodeToString(bytes) != payload) return null

        val json = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            return null
        }

        val obj = try {
            MiniJson.parseObject(json)
        } catch (_: MiniJson.ParseFailure) {
            return null
        } ?: return null
        if (!ALLOWED_KEYS.containsAll(obj.keys)) return null

        val version = obj["v"] as? Long ?: return null
        if (version != VERSION.toLong()) return null
        val session = obj["s"] as? String ?: return null
        val ticket = obj["t"] as? String ?: return null
        if (!isCanonicalId(session) || !isCanonicalId(ticket)) return null
        val expiry = obj["e"] as? Long ?: return null
        if (expiry <= 0L) return null

        val lan = if (obj.containsKey("a")) {
            val value = obj["a"] as? String ?: return null
            if (!isValidLanEndpoint(value)) return null
            value
        } else {
            null
        }
        val tunnel = if (obj.containsKey("u")) {
            val value = obj["u"] as? String ?: return null
            if (!isValidTunnelOrigin(value)) return null
            value
        } else {
            null
        }
        if (lan == null && tunnel == null) return null

        return RemoteJoinInfo(
            version = VERSION,
            sessionId = session,
            ticket = ticket,
            expirySeconds = expiry,
            lan = lan,
            tunnel = tunnel,
        )
    }

    /**
     * Build `http://<lanEndpoint>/join#<payload>`, or null when the endpoint/info is invalid.
     * If [RemoteJoinInfo.lan] is null/blank it is filled in from [lanEndpoint] so the payload
     * describes the link it travels in; an explicit valid `info.lan` is preserved.
     */
    fun buildLanLink(lanEndpoint: String?, info: RemoteJoinInfo): String? {
        if (lanEndpoint == null || !isValidLanEndpoint(lanEndpoint)) return null
        val effective = if (info.lan.isNullOrBlank()) info.copy(lan = lanEndpoint) else info
        val payload = encodePayloadOrNull(effective) ?: return null
        return "http://$lanEndpoint/join#$payload"
    }

    /**
     * Build `<tunnelOrigin>/join#<payload>`, or null when the origin/info is invalid.
     * If [RemoteJoinInfo.tunnel] is null/blank it is filled in from [tunnelOrigin] so the payload
     * describes the link it travels in; an explicit valid `info.tunnel` is preserved.
     */
    fun buildTunnelLink(tunnelOrigin: String?, info: RemoteJoinInfo): String? {
        if (tunnelOrigin == null || !isValidTunnelOrigin(tunnelOrigin)) return null
        val effective = if (info.tunnel.isNullOrBlank()) info.copy(tunnel = tunnelOrigin) else info
        val payload = encodePayloadOrNull(effective) ?: return null
        return "$tunnelOrigin/join#$payload"
    }

    /**
     * Parse a join URL and decode its fragment payload. Accepts `http://host:port/join#...`,
     * `http://host:port/#...` and `https://.../join#...` (or `/`); query parameters are ignored and
     * only the fragment is trusted. Returns null for other schemes, missing/invalid fragments or
     * any malformed payload.
     */
    fun parseLink(url: String?): RemoteJoinInfo? {
        if (url.isNullOrEmpty() || url.length > MAX_URL_CHARS) return null
        for (c in url) {
            if (c.code <= 0x20 || c.code == 0x7F) return null
        }
        val scheme: String
        val schemeLen: Int
        when {
            url.regionMatches(0, "http://", 0, 7, ignoreCase = false) -> {
                scheme = "http"
                schemeLen = 7
            }
            url.regionMatches(0, "https://", 0, 8, ignoreCase = false) -> {
                scheme = "https"
                schemeLen = 8
            }
            else -> return null
        }

        val hashIdx = url.indexOf('#')
        if (hashIdx < 0 || hashIdx == url.length - 1) return null
        val fragment = url.substring(hashIdx + 1)
        // A second '#' (or anything else outside base64url) will be rejected by decodePayload.
        val beforeFragment = url.substring(schemeLen, hashIdx)

        val queryIdx = beforeFragment.indexOf('?')
        val pathAndAuthority = if (queryIdx >= 0) beforeFragment.substring(0, queryIdx) else beforeFragment
        val slashIdx = pathAndAuthority.indexOf('/')
        if (slashIdx <= 0) return null
        val authority = pathAndAuthority.substring(0, slashIdx)
        val path = pathAndAuthority.substring(slashIdx)
        if (path != "/join" && path != "/") return null
        if (!isAuthorityChars(authority)) return null
        if (!isValidHostPort(authority, requirePort = scheme == "http")) return null

        return decodePayload(fragment)
    }

    /**
     * LAN link first (when present), then tunnel link (when present); empty when the info has
     * neither endpoint (there is no link to build and no payload to carry).
     */
    fun links(info: RemoteJoinInfo): List<String> {
        val lan = info.lan?.takeIf { it.isNotBlank() }
        val tunnel = info.tunnel?.takeIf { it.isNotBlank() }
        if (lan == null && tunnel == null) return emptyList()
        val payload = encodePayload(info)
        val result = ArrayList<String>(2)
        if (lan != null) result.add("http://$lan/join#$payload")
        if (tunnel != null) result.add("$tunnel/join#$payload")
        return result
    }

    /**
     * Normalize a client-supplied display name: strip control/format characters, trim, cap at
     * 32 UTF-16 chars (without splitting a surrogate pair), and fall back to [fallback] (or
     * `"Player"`) when nothing usable remains.
     */
    fun sanitizeDisplayName(raw: String?, fallback: String = DEFAULT_DISPLAY_NAME): String {
        val cleaned = stripUnsafeDisplayChars(raw.orEmpty()).trim()
        val bounded = truncateDisplayName(cleaned)
        if (bounded.isNotEmpty()) return bounded
        val fb = truncateDisplayName(stripUnsafeDisplayChars(fallback).trim())
        return fb.ifEmpty { DEFAULT_DISPLAY_NAME }
    }

    private fun isUnsafeDisplayChar(ch: Char): Boolean {
        if (ch.isISOControl()) return true
        return when (Character.getType(ch)) {
            Character.FORMAT.toInt(),
            Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(),
            -> true
            else -> false
        }
    }

    private fun stripUnsafeDisplayChars(value: String): String = buildString(value.length) {
        for (ch in value) if (!isUnsafeDisplayChar(ch)) append(ch)
    }

    private fun truncateDisplayName(value: String): String {
        if (value.length <= MAX_DISPLAY_NAME_CHARS) return value
        var end = MAX_DISPLAY_NAME_CHARS
        if (value[end - 1].isHighSurrogate()) end--
        return value.substring(0, end).trimEnd()
    }

    private fun isB64uChar(c: Char): Boolean =
        (c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') || c == '-' || c == '_'

    private fun isCanonicalId(value: String): Boolean {
        if (value.length != ID_CHARS) return false
        for (c in value) if (!isB64uChar(c)) return false
        val decoded = try {
            b64uDecoder.decode(value)
        } catch (_: IllegalArgumentException) {
            return false
        }
        return decoded.size == ID_BYTES && b64uEncoder.encodeToString(decoded) == value
    }

    /** Characters allowed in a host[:port] authority (IPv6 literals require brackets). */
    private fun isAuthorityChars(value: String): Boolean {
        if (value.isEmpty() || value.length > MAX_ENDPOINT_CHARS) return false
        for (c in value) {
            val ok = (c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') ||
                c == '.' || c == '-' || c == ':' || c == '[' || c == ']'
            if (!ok) return false
        }
        return true
    }

    private fun isValidLanEndpoint(value: String): Boolean {
        if (value.length > MAX_ENDPOINT_CHARS || !isAuthorityChars(value)) return false
        return isValidHostPort(value, requirePort = true)
    }

    private fun isValidTunnelOrigin(value: String): Boolean {
        if (value.length > MAX_ENDPOINT_CHARS || !value.startsWith("https://")) return false
        val authority = value.substring(8)
        if (!isAuthorityChars(authority)) return false
        return isValidHostPort(authority, requirePort = false)
    }

    private fun isValidHostPort(authority: String, requirePort: Boolean): Boolean {
        if (authority.isEmpty() || authority.length > MAX_ENDPOINT_CHARS) return false
        var port: String? = null
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close < 0) return false
            if (!isBracketedIpv6(authority.substring(0, close + 1))) return false
            val rest = authority.substring(close + 1)
            if (rest.isNotEmpty()) {
                if (!rest.startsWith(":") || rest.length == 1) return false
                port = rest.substring(1)
            } else if (requirePort) {
                return false
            }
        } else {
            val colon = authority.indexOf(':')
            val host: String
            if (colon >= 0) {
                if (authority.indexOf(':', colon + 1) >= 0) return false
                host = authority.substring(0, colon)
                port = authority.substring(colon + 1)
                if (port.isEmpty()) return false
            } else {
                if (requirePort) return false
                host = authority
            }
            if (!isAsciiHost(host)) return false
        }
        if (port != null) {
            if (port.length !in 1..5 || !port.all { it in '0'..'9' }) return false
            if (port.length > 1 && port[0] == '0') return false
            val number = port.toIntOrNull() ?: return false
            if (number !in 1..65535) return false
        }
        return true
    }

    private fun isAsciiHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (host.all { it in '0'..'9' || it == '.' }) return isIpv4(host)
        val labels = host.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 }) return false
        return labels.all { label ->
            label.first() != '-' && label.last() != '-' && label.all {
                (it in 'a'..'z') || (it in 'A'..'Z') || (it in '0'..'9') || it == '-'
            }
        }
    }

    private fun isIpv4(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it in '0'..'9' } &&
                (part.length == 1 || part[0] != '0') &&
                (part.toIntOrNull() ?: return false) in 0..255
        }
    }

    private fun isBracketedIpv6(value: String): Boolean {
        if (value.length < 4 || !value.startsWith("[") || !value.endsWith("]")) return false
        val inner = value.substring(1, value.length - 1)
        if (inner.isEmpty() || inner.length > 45) return false
        if (!inner.contains(':')) return false
        if (!inner.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) return false
        if (inner.contains(":::")) return false
        val hasCompression = inner.contains("::")
        if (!hasCompression && inner.count { it == ':' } != 7) return false
        if (hasCompression && inner.split("::").size != 2) return false
        val parts = inner.split(':')
        if (!hasCompression && parts.size != 8) return false
        if (hasCompression && parts.size > 8) return false
        for ((index, part) in parts.withIndex()) {
            if (part.isEmpty()) continue
            if (part.contains('.')) {
                if (index != parts.lastIndex || !isIpv4(part)) return false
            } else {
                if (part.length !in 1..4) return false
                if (!part.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return false
            }
        }
        return parts.any { it.isNotEmpty() }
    }

    /** Minimal strict JSON reader producing Map<String, Any?>, String, Long, Double, Boolean, null. */
    private object MiniJson {
        class ParseFailure : RuntimeException()

        private const val MAX_DEPTH = 8

        fun parseObject(text: String): Map<String, Any?>? {
            val parser = Parser(text)
            val value = parser.parseDocument()
            @Suppress("UNCHECKED_CAST")
            return value as? Map<String, Any?>
        }

        private class Parser(private val src: String) {
            private var pos = 0

            fun parseDocument(): Any? {
                skipWhitespace()
                val value = parseValue(0)
                skipWhitespace()
                if (pos != src.length) fail()
                return value
            }

            private fun parseValue(depth: Int): Any? {
                if (depth > MAX_DEPTH) fail()
                if (pos >= src.length) fail()
                return when (val c = src[pos]) {
                    '{' -> parseObject(depth + 1)
                    '"' -> parseString()
                    't' -> { expectLiteral("true"); true }
                    'f' -> { expectLiteral("false"); false }
                    'n' -> { expectLiteral("null"); null }
                    '-', in '0'..'9' -> parseNumber()
                    else -> fail("unexpected '$c'")
                }
            }

            private fun parseObject(depth: Int): Map<String, Any?> {
                pos++ // '{'
                val map = LinkedHashMap<String, Any?>()
                skipWhitespace()
                if (peek() == '}') {
                    pos++
                    return map
                }
                while (true) {
                    skipWhitespace()
                    if (peek() != '"') fail("object key")
                    val key = parseString()
                    if (map.containsKey(key)) fail("duplicate key")
                    skipWhitespace()
                    if (peek() != ':') fail("missing colon")
                    pos++
                    skipWhitespace()
                    map[key] = parseValue(depth)
                    skipWhitespace()
                    when (val c = peek()) {
                        ',' -> {
                            pos++
                            skipWhitespace()
                            if (peek() == '}') fail("trailing comma")
                        }
                        '}' -> {
                            pos++
                            return map
                        }
                        else -> fail("object separator '$c'")
                    }
                }
            }

            private fun parseString(): String {
                pos++ // opening quote
                val sb = StringBuilder()
                while (pos < src.length) {
                    val c = src[pos++]
                    when {
                        c == '"' -> return sb.toString()
                        c == '\\' -> {
                            if (pos >= src.length) fail("escape")
                            val esc = src[pos++]
                            when (esc) {
                                '"' -> sb.append('"')
                                '\\' -> sb.append('\\')
                                '/' -> sb.append('/')
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (pos + 4 > src.length) fail("unicode escape")
                                    var code = 0
                                    for (i in 0 until 4) {
                                        val h = src[pos + i]
                                        val digit = when (h) {
                                            in '0'..'9' -> h - '0'
                                            in 'a'..'f' -> h - 'a' + 10
                                            in 'A'..'F' -> h - 'A' + 10
                                            else -> fail("unicode escape")
                                        }
                                        code = (code shl 4) or digit
                                    }
                                    pos += 4
                                    sb.append(code.toChar())
                                }
                                else -> fail("bad escape")
                            }
                        }
                        c.code < 0x20 -> fail("control in string")
                        else -> sb.append(c)
                    }
                }
                fail("unterminated string")
            }

            private fun parseNumber(): Any {
                val start = pos
                if (src[pos] == '-') pos++
                if (pos >= src.length) fail("number")
                if (src[pos] == '0') {
                    pos++
                    if (pos < src.length && src[pos] in '0'..'9') fail("leading zero")
                } else if (src[pos] in '1'..'9') {
                    while (pos < src.length && src[pos] in '0'..'9') pos++
                } else {
                    fail("number")
                }
                var isInteger = true
                if (pos < src.length && src[pos] == '.') {
                    isInteger = false
                    pos++
                    if (pos >= src.length || src[pos] !in '0'..'9') fail("fraction")
                    while (pos < src.length && src[pos] in '0'..'9') pos++
                }
                if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                    isInteger = false
                    pos++
                    if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                    if (pos >= src.length || src[pos] !in '0'..'9') fail("exponent")
                    while (pos < src.length && src[pos] in '0'..'9') pos++
                }
                val token = src.substring(start, pos)
                if (isInteger) {
                    token.toLongOrNull()?.let { return it }
                }
                val d = token.toDoubleOrNull() ?: fail("number value")
                if (!d.isFinite()) fail("non-finite number")
                return d
            }

            private fun expectLiteral(literal: String) {
                if (!src.startsWith(literal, pos)) fail("literal")
                pos += literal.length
            }

            private fun peek(): Char {
                if (pos >= src.length) fail("eof")
                return src[pos]
            }

            private fun skipWhitespace() {
                while (pos < src.length) {
                    when (src[pos]) {
                        ' ', '\t', '\n', '\r' -> pos++
                        else -> return
                    }
                }
            }

            private fun fail(message: String = "malformed json"): Nothing = throw ParseFailure()
        }
    }
}
