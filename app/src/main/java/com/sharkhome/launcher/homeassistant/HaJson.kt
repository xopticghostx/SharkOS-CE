package com.sharkhome.launcher.homeassistant

/**
 * Pure-Kotlin JSON parser and serializer so Home Assistant state parsing, capability extraction,
 * service-payload serialization, and tab-card persistence work identically on Android and JVM unit tests
 * without touching `org.json.*` Android SDK stubs.
 */
object HaJson {

    fun parseValue(json: String): Any? {
        val parser = Parser(json)
        val value = parser.readValue()
        parser.skipWhitespace()
        if (!parser.eof()) {
            throw IllegalArgumentException("Unexpected trailing character at position ${parser.pos}")
        }
        return value
    }

    @Suppress("UNCHECKED_CAST")
    fun parseArray(json: String): List<Any?> {
        val v = parseValue(json)
        if (v !is List<*>) throw IllegalArgumentException("Expected JSON array")
        return v as List<Any?>
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(json: String): Map<String, Any?> {
        val v = parseValue(json)
        if (v !is Map<*, *>) throw IllegalArgumentException("Expected JSON object")
        return v as Map<String, Any?>
    }

    fun stringify(value: Any?): String {
        val sb = StringBuilder()
        writeJson(sb, value)
        return sb.toString()
    }

    private fun writeJson(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int, is Long -> sb.append(value.toString())
            is Number -> {
                val d = value.toDouble()
                if (!d.isFinite()) sb.append("null") else {
                    val l = d.toLong()
                    if (d == l.toDouble() && !value.toString().contains('.')) sb.append(l) else sb.append(d)
                }
            }
            is String -> writeString(sb, value)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (k == null) continue
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k.toString())
                    sb.append(':')
                    writeJson(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeJson(sb, item)
                }
                sb.append(']')
            }
            is Array<*> -> {
                sb.append('[')
                value.forEachIndexed { i, item ->
                    if (i > 0) sb.append(',')
                    writeJson(sb, item)
                }
                sb.append(']')
            }
            else -> writeString(sb, value.toString())
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val s: String) {
        var pos = 0

        fun eof(): Boolean = pos >= s.length

        fun skipWhitespace() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun readValue(): Any? {
            skipWhitespace()
            if (eof()) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val ch = s[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> throw IllegalArgumentException("Unexpected character '$ch' at $pos")
            }
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // '{'
            val out = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!eof() && s[pos] == '}') {
                pos++
                return out
            }
            while (true) {
                skipWhitespace()
                if (eof() || s[pos] != '"') throw IllegalArgumentException("Expected object key at $pos")
                val key = readString()
                skipWhitespace()
                if (eof() || s[pos] != ':') throw IllegalArgumentException("Expected ':' at $pos")
                pos++
                val value = readValue()
                out[key] = value
                skipWhitespace()
                if (eof()) throw IllegalArgumentException("Unterminated object at $pos")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return out
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun readArray(): List<Any?> {
            pos++ // '['
            val out = ArrayList<Any?>()
            skipWhitespace()
            if (!eof() && s[pos] == ']') {
                pos++
                return out
            }
            while (true) {
                out.add(readValue())
                skipWhitespace()
                if (eof()) throw IllegalArgumentException("Unterminated array at $pos")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return out
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun readString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) throw IllegalArgumentException("Unterminated escape at $pos")
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw IllegalArgumentException("Invalid unicode escape at $pos")
                                val hex = s.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> throw IllegalArgumentException("Invalid escape '\\$esc' at ${pos - 1}")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun readLiteral(expected: String, result: Any?): Any? {
            if (!s.startsWith(expected, pos)) {
                throw IllegalArgumentException("Expected '$expected' at $pos")
            }
            pos += expected.length
            return result
        }

        private fun readNumber(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            if (pos >= s.length || s[pos] !in '0'..'9') throw IllegalArgumentException("Invalid number at $start")
            while (pos < s.length && s[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                if (pos >= s.length || s[pos] !in '0'..'9') throw IllegalArgumentException("Invalid fraction at $start")
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                if (pos >= s.length || s[pos] !in '0'..'9') throw IllegalArgumentException("Invalid exponent at $start")
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val raw = s.substring(start, pos)
            return if (isFloat) {
                raw.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid number '$raw'")
            } else {
                raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid number '$raw'")
            }
        }
    }
}
