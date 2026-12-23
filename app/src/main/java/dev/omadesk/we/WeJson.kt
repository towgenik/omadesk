package dev.omadesk.we

import java.math.BigDecimal
import java.math.BigInteger

internal sealed class WeJsonValue {
    data class Obj(val values: LinkedHashMap<String, WeJsonValue>) : WeJsonValue()
    data class Arr(val values: List<WeJsonValue>) : WeJsonValue()
    data class Str(val value: String) : WeJsonValue()
    data class Num(val raw: String) : WeJsonValue()
    data class Bool(val value: Boolean) : WeJsonValue()
    object Null : WeJsonValue()
}

internal class WeJsonException(message: String) : Exception(message)

/** Tiny dependency-free strict JSON parser/writer (JVM + Android safe, bounded depth). */
internal object WeJson {
    private const val MAX_DEPTH = 64
    private const val HEX = "0123456789abcdef"

    fun parse(text: String): WeJsonValue {
        val parser = Parser(text)
        parser.skipBomAndWs()
        if (parser.eof()) throw WeJsonException("empty JSON input")
        val value = parser.readValue(0)
        parser.skipWs()
        if (!parser.eof()) throw WeJsonException("unexpected trailing content at offset ${parser.pos}")
        return value
    }

    fun stringify(value: WeJsonValue): String {
        val sb = StringBuilder()
        write(sb, value)
        return sb.toString()
    }

    fun numAsLong(raw: String): Long? {
        raw.toLongOrNull()?.let { return it }
        if (raw.length > 48) return null
        return try {
            val stripped = BigDecimal(raw).stripTrailingZeros()
            if (stripped.scale() > 0) return null
            if (stripped.scale() < -20) return null
            val bi: BigInteger = stripped.toBigIntegerExact()
            if (bi < LONG_MIN || bi > LONG_MAX) null else bi.toLong()
        } catch (e: Exception) {
            null
        }
    }

    fun numAsString(raw: String): String = numAsLong(raw)?.toString() ?: raw

    private val LONG_MIN: BigInteger = BigInteger.valueOf(Long.MIN_VALUE)
    private val LONG_MAX: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)

    private fun write(sb: StringBuilder, value: WeJsonValue) {
        when (value) {
            is WeJsonValue.Obj -> {
                sb.append('{')
                var first = true
                for ((k, v) in value.values) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k)
                    sb.append(':')
                    write(sb, v)
                }
                sb.append('}')
            }
            is WeJsonValue.Arr -> {
                sb.append('[')
                var first = true
                for (v in value.values) {
                    if (!first) sb.append(',')
                    first = false
                    write(sb, v)
                }
                sb.append(']')
            }
            is WeJsonValue.Str -> writeString(sb, value.value)
            is WeJsonValue.Num -> sb.append(value.raw)
            is WeJsonValue.Bool -> sb.append(if (value.value) "true" else "false")
            WeJsonValue.Null -> sb.append("null")
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> when {
                    c < ' ' || Character.isSurrogate(c) -> {
                        sb.append("\\u")
                        val code = c.code
                        sb.append(HEX[(code shr 12) and 0xF])
                        sb.append(HEX[(code shr 8) and 0xF])
                        sb.append(HEX[(code shr 4) and 0xF])
                        sb.append(HEX[code and 0xF])
                    }
                    else -> sb.append(c)
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val text: String) {
        var pos: Int = 0
        private val len: Int = text.length

        fun eof(): Boolean = pos >= len

        fun skipBomAndWs() {
            if (pos < len && text[pos] == '\uFEFF') pos++
            skipWs()
        }

        fun skipWs() {
            while (pos < len) {
                when (text[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        fun readValue(depth: Int): WeJsonValue {
            if (depth > MAX_DEPTH) throw WeJsonException("JSON nesting too deep")
            skipWs()
            if (pos >= len) throw WeJsonException("unexpected end of JSON")
            return when (val c = text[pos]) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> WeJsonValue.Str(readString())
                't' -> {
                    expectLiteral("true")
                    WeJsonValue.Bool(true)
                }
                'f' -> {
                    expectLiteral("false")
                    WeJsonValue.Bool(false)
                }
                'n' -> {
                    expectLiteral("null")
                    WeJsonValue.Null
                }
                '-', in '0'..'9' -> WeJsonValue.Num(readNumber())
                else -> throw WeJsonException("unexpected character '$c' at offset $pos")
            }
        }

        private fun readObject(depth: Int): WeJsonValue {
            pos++ // {
            val map = LinkedHashMap<String, WeJsonValue>()
            skipWs()
            if (pos < len && text[pos] == '}') {
                pos++
                return WeJsonValue.Obj(map)
            }
            while (true) {
                skipWs()
                if (pos >= len) throw WeJsonException("unterminated object")
                if (text[pos] != '"') throw WeJsonException("expected string key at offset $pos")
                val key = readString()
                skipWs()
                if (pos >= len || text[pos] != ':') throw WeJsonException("expected ':' at offset $pos")
                pos++
                val value = readValue(depth + 1)
                map[key] = value
                skipWs()
                if (pos >= len) throw WeJsonException("unterminated object")
                when (text[pos]) {
                    ',' -> {
                        pos++
                        skipWs()
                        if (pos < len && text[pos] == '}') throw WeJsonException("trailing comma in object")
                        if (pos < len && text[pos] != '"') throw WeJsonException("expected string key at offset $pos")
                    }
                    '}' -> {
                        pos++
                        return WeJsonValue.Obj(map)
                    }
                    else -> throw WeJsonException("expected ',' or '}' at offset $pos")
                }
            }
        }

        private fun readArray(depth: Int): WeJsonValue {
            pos++ // [
            val list = ArrayList<WeJsonValue>()
            skipWs()
            if (pos < len && text[pos] == ']') {
                pos++
                return WeJsonValue.Arr(list)
            }
            while (true) {
                skipWs()
                if (pos >= len) throw WeJsonException("unterminated array")
                if (text[pos] == ']') throw WeJsonException("trailing comma in array")
                list.add(readValue(depth + 1))
                skipWs()
                if (pos >= len) throw WeJsonException("unterminated array")
                when (text[pos]) {
                    ',' -> {
                        pos++
                        skipWs()
                        if (pos < len && text[pos] == ']') throw WeJsonException("trailing comma in array")
                    }
                    ']' -> {
                        pos++
                        return WeJsonValue.Arr(list)
                    }
                    else -> throw WeJsonException("expected ',' or ']' at offset $pos")
                }
            }
        }

        private fun readString(): String {
            if (pos >= len || text[pos] != '"') throw WeJsonException("expected string at offset $pos")
            pos++
            val sb = StringBuilder()
            while (pos < len) {
                val c = text[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= len) throw WeJsonException("unterminated escape sequence")
                        when (val e = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > len) throw WeJsonException("truncated unicode escape")
                                var code = 0
                                for (i in 0 until 4) {
                                    val d = hexDigit(text[pos + i])
                                    if (d < 0) throw WeJsonException("invalid unicode escape")
                                    code = (code shl 4) or d
                                }
                                pos += 4
                                sb.append(code.toChar())
                            }
                            else -> throw WeJsonException("invalid escape character '$e'")
                        }
                    }
                    c < ' ' -> throw WeJsonException("unescaped control character in string")
                    else -> sb.append(c)
                }
            }
            throw WeJsonException("unterminated string")
        }

        private fun readNumber(): String {
            val start = pos
            if (pos < len && text[pos] == '-') pos++
            if (pos >= len) throw WeJsonException("invalid number")
            val first = text[pos]
            if (first == '0') {
                pos++
                if (pos < len && text[pos] in '0'..'9') throw WeJsonException("invalid number with leading zero")
            } else if (first in '1'..'9') {
                while (pos < len && text[pos] in '0'..'9') pos++
            } else {
                throw WeJsonException("invalid number at offset $start")
            }
            if (pos < len && text[pos] == '.') {
                pos++
                if (pos >= len || text[pos] !in '0'..'9') throw WeJsonException("invalid number fraction")
                while (pos < len && text[pos] in '0'..'9') pos++
            }
            if (pos < len && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (pos < len && (text[pos] == '+' || text[pos] == '-')) pos++
                if (pos >= len || text[pos] !in '0'..'9') throw WeJsonException("invalid number exponent")
                while (pos < len && text[pos] in '0'..'9') pos++
            }
            return text.substring(start, pos)
        }

        private fun expectLiteral(literal: String) {
            if (pos + literal.length > len || text.regionMatches(pos, literal, 0, literal.length).not()) {
                throw WeJsonException("invalid literal at offset $pos")
            }
            pos += literal.length
        }

        private fun hexDigit(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }
    }
}
