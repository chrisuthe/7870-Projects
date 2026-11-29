package com.chrisuthe.carsurvey.core

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** What the MCU and the decoder box last said that they are, as it is in the recorded events: the filter let it through. */
class RecordedVersions(val mcu: String?, val box: String?) {
    companion object {
        private const val BLOCK = 64 * 1024

        /** A line that is longer is none of these. */
        private const val LINE_MAX = 64 * 1024
        private const val HEAD = 80
        private const val VALUE_MAX = 200
        private const val MCU = "\"m\":0,\"c\":34,"
        private const val BOX = "\"m\":7,\"c\":1005,"

        /** As [EventLog] begins the line of a value that has strings. */
        private val BEGIN = Regex("""^\{"t":-?\d+,"w":-?\d+,"m":(\d+),"c":(\d+)(?:,"i":\[[^]]*])?(?:,"f":\[[^]]*])?,"s":\[""")

        /** Reads [events] to its end, without holding it. Asks [stopped] from time to time, and then throws [Stopped]. */
        fun read(events: InputStream, stopped: () -> Boolean): RecordedVersions {
            var mcu: String? = null
            var box: String? = null
            val block = ByteArray(BLOCK)
            val line = ByteArrayOutputStream()
            var tooLong = false

            fun ended() {
                val bytes = line.toByteArray()
                val head = String(bytes, 0, minOf(bytes.size, HEAD), Charsets.ISO_8859_1)
                if (!tooLong && (MCU in head || BOX in head)) {
                    value(String(bytes, Charsets.UTF_8))?.let { (module, text) -> if (module == 0) mcu = text else box = text }
                }
                line.reset()
                tooLong = false
            }

            while (true) {
                if (stopped()) throw Stopped()
                val n = events.read(block)
                if (n < 0) break
                var from = 0
                for (i in 0 until n) if (block[i] == '\n'.code.toByte()) {
                    if (line.size() + i - from > LINE_MAX) tooLong = true else line.write(block, from, i - from)
                    ended()
                    from = i + 1
                }
                if (line.size() + n - from > LINE_MAX) tooLong = true else line.write(block, from, n - from)
            }
            return RecordedVersions(mcu, box)
        }

        /** The module, and what it said, if the line is one of the two and says something. */
        private fun value(line: String): Pair<Int, String>? {
            val begin = BEGIN.find(line) ?: return null
            val module = when (begin.groupValues[1] to begin.groupValues[2]) {
                "0" to "34" -> 0
                "7" to "1005" -> 7
                else -> return null
            }
            val all = strings(line, begin.range.last + 1) ?: return null
            val text = all.firstOrNull { it.isNotBlank() && it != "<null>" } ?: return null
            val cut = text.take(VALUE_MAX)
            return module to if (cut.length < text.length && cut.last().isHighSurrogate()) cut.dropLast(1) else cut
        }

        /** What [Json] wrote, up to the end of the line. Null if it did not. */
        private fun strings(s: String, from: Int): List<String>? {
            val all = ArrayList<String>()
            var i = from
            while (i < s.length && s[i] == '"') {
                val one = StringBuilder()
                i++
                while (true) {
                    val c = s.getOrNull(i++) ?: return null
                    if (c == '"') break
                    if (c != '\\') {
                        one.append(c)
                        continue
                    }
                    when (val e = s.getOrNull(i++) ?: return null) {
                        '"', '\\' -> one.append(e)
                        'n' -> one.append('\n')
                        'r' -> one.append('\r')
                        't' -> one.append('\t')
                        'b' -> one.append('\b')
                        'f' -> one.append('\u000C')
                        'u' -> {
                            val code = s.substring(i, minOf(i + 4, s.length)).takeIf { it.length == 4 }?.toIntOrNull(16) ?: return null
                            one.append(code.toChar())
                            i += 4
                        }
                        else -> return null
                    }
                }
                all += one.toString()
                if (s.getOrNull(i) == ',') i++
            }
            val rest = s.substring(minOf(i, s.length))
            return all.takeIf { rest == "]}" || (rest.startsWith("],\"n\":\"") && rest.endsWith("\"}")) }
        }
    }
}
