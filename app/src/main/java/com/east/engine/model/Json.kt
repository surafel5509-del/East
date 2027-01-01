package com.east.engine.model

/**
 * Minimal dependency-free JSON reader/writer.
 * Used instead of org.json so the scene model is fully unit-testable on the JVM.
 * Values: null, Boolean, Double, String, List<Any?>, Map<String, Any?> (ordered).
 */
object Json {

    fun write(value: Any?): String {
        val sb = StringBuilder()
        writeValue(sb, value)
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> writeString(sb, v)
            is Boolean -> sb.append(if (v) "true" else "false")
            is Number -> {
                val d = v.toDouble()
                if (d == d.toLong().toDouble() && d.isFinite()) sb.append(d.toLong().toString())
                else sb.append(d.toString())
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, value) in v) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k.toString())
                    sb.append(':')
                    writeValue(sb, value)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in v) { if (!first) sb.append(','); first = false; writeValue(sb, item) }
                sb.append(']')
            }
            else -> writeString(sb, v.toString())
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch.code < 0x20) sb.append(String.format("\\u%04x", ch.code)) else sb.append(ch)
            }
        }
        sb.append('"')
    }

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipWs()
        val v = p.parseValue()
        p.skipWs()
        return v
    }

    private class Parser(val text: String) {
        var pos = 0
        fun skipWs() { while (pos < text.length && text[pos].isWhitespace()) pos++ }
        fun peek(): Char = if (pos < text.length) text[pos] else throw IllegalArgumentException("Unexpected end of JSON at $pos")

        fun parseValue(): Any? = when (peek()) {
            '{' -> parseObject()
            '[' -> parseArray()
            '"' -> parseString()
            't' -> { expect("true"); true }
            'f' -> { expect("false"); false }
            'n' -> { expect("null"); null }
            else -> parseNumber()
        }

        fun expect(lit: String) {
            if (!text.startsWith(lit, pos)) throw IllegalArgumentException("Expected '$lit' at $pos")
            pos += lit.length
        }

        fun parseObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            pos++ // {
            skipWs()
            if (peek() == '}') { pos++; return map }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                if (peek() != ':') throw IllegalArgumentException("Expected ':' at $pos")
                pos++
                skipWs()
                map[key] = parseValue()
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    '}' -> { pos++; return map }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        fun parseArray(): List<Any?> {
            val list = ArrayList<Any?>()
            pos++ // [
            skipWs()
            if (peek() == ']') { pos++; return list }
            while (true) {
                skipWs()
                list.add(parseValue())
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    ']' -> { pos++; return list }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        fun parseString(): String {
            if (peek() != '"') throw IllegalArgumentException("Expected string at $pos")
            pos++
            val sb = StringBuilder()
            while (true) {
                if (pos >= text.length) throw IllegalArgumentException("Unterminated string")
                val ch = text[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= text.length) throw IllegalArgumentException("Bad escape")
                        when (val e = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                if (pos + 4 > text.length) throw IllegalArgumentException("Bad \\u escape")
                                sb.append(text.substring(pos, pos + 4).toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Bad escape '\\$e'")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
        }

        fun parseNumber(): Double {
            val start = pos
            if (peek() == '-') pos++
            while (pos < text.length && text[pos].let { it.isDigit() || it == '.' || it == 'e' || it == 'E' || it == '+' || it == '-' }) pos++
            if (start == pos) throw IllegalArgumentException("Invalid JSON value at $pos")
            return text.substring(start, pos).toDouble()
        }
    }
}

/* ---------- Typed access helpers over parsed JSON ---------- */
@Suppress("UNCHECKED_CAST")
fun Any?.asMap(): Map<String, Any?> = (this as? Map<String, Any?>) ?: emptyMap()
@Suppress("UNCHECKED_CAST")
fun Any?.asList(): List<Any?> = (this as? List<Any?>) ?: emptyList()
fun Any?.asDouble(def: Double = 0.0): Double = (this as? Number)?.toDouble() ?: def
fun Any?.asFloat(def: Float = 0f): Float = asDouble(def.toDouble()).toFloat()
fun Any?.asInt(def: Int = 0): Int = asDouble(def.toDouble()).toInt()
fun Any?.asBool(def: Boolean = false): Boolean = (this as? Boolean) ?: def
fun Any?.asString(def: String = ""): String = (this as? String) ?: def
