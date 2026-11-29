package com.chrisuthe.carsurvey.core

/**
 * A small JSON writer. Maps, lists, int and float arrays, strings, numbers, booleans and null; compact,
 * with every control character, U+2028/2029 and lone surrogate escaped. NaN and infinite numbers, which
 * JSON cannot hold, are written as the strings "NaN", "Infinity" and "-Infinity".
 */
internal object Json {
    fun write(value: Any?): String = StringBuilder().also { append(it, value) }.toString()

    private fun append(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is String -> string(sb, value)
            is Boolean -> sb.append(value)
            is Int, is Long -> sb.append(value.toString())
            is Float -> if (value.isNaN() || value.isInfinite()) string(sb, value.toString()) else sb.append(value)
            is Double -> if (value.isNaN() || value.isInfinite()) string(sb, value.toString()) else sb.append(value)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    string(sb, k.toString())
                    sb.append(':')
                    append(sb, v)
                }
                sb.append('}')
            }
            is IntArray -> list(sb, value.asList())
            is FloatArray -> list(sb, value.asList())
            is List<*> -> list(sb, value)
            else -> throw IllegalArgumentException("not JSON: ${value.javaClass.simpleName}")
        }
    }

    private fun list(sb: StringBuilder, items: List<*>) {
        sb.append('[')
        items.forEachIndexed { i, v ->
            if (i > 0) sb.append(',')
            append(sb, v)
        }
        sb.append(']')
    }

    private fun string(sb: StringBuilder, s: String) {
        sb.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c == '\b' -> sb.append("\\b")
                c == '\u000C' -> sb.append("\\f")
                c < ' ' || c == '\u2028' || c == '\u2029' -> unicode(sb, c)
                c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> {
                    sb.append(c).append(s[i + 1])
                    i++
                }
                c.isSurrogate() -> unicode(sb, c)
                else -> sb.append(c)
            }
            i++
        }
        sb.append('"')
    }

    private fun unicode(sb: StringBuilder, c: Char) {
        sb.append('\\').append('u')
        for (shift in intArrayOf(12, 8, 4, 0)) sb.append(HEX[(c.code shr shift) and 0xF])
    }

    private const val HEX = "0123456789abcdef"
}
