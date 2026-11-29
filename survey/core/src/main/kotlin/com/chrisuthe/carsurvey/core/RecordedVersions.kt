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
        private val MCU = "\"m\":0,\"c\":34,".toByteArray()
        private val BOX = "\"m\":7,\"c\":1005,".toByteArray()

        /** As [EventLog] begins the line of a value that has strings. */
        private val BEGIN = Regex("""^\{"t":-?[0-9]+,"w":-?[0-9]+,"m":([0-9]+),"c":([0-9]+)(?:,"i":\[[^\]]*\])?(?:,"f":\[[^\]]*\])?,"s":\[""")

        /** Reads [events] to its end, without holding it. Asks [stopped] from time to time, and then throws [Stopped]. */
        fun read(events: InputStream, stopped: () -> Boolean): RecordedVersions {
            var mcu: String? = null
            var box: String? = null
            val block = ByteArray(BLOCK)
            val line = ByteArrayOutputStream()
            var tooLong = false

            fun whole(b: ByteArray, from: Int, to: Int) {
                if (!has(b, from, to, MCU) && !has(b, from, to, BOX)) return
                value(String(b, from, to - from, Charsets.UTF_8))?.let { (module, text) -> if (module == 0) mcu = text else box = text }
            }

            /** What a block ended in the middle of. */
            fun keep(to: ByteArray, from: Int, end: Int) {
                if (line.size() + end - from > LINE_MAX) tooLong = true else line.write(to, from, end - from)
            }

            while (true) {
                if (stopped()) throw Stopped()
                val n = events.read(block)
                if (n < 0) break
                var from = 0
                for (i in 0 until n) if (block[i] == '\n'.code.toByte()) {
                    if (line.size() == 0 && !tooLong) {
                        whole(block, from, i)
                    } else {
                        keep(block, from, i)
                        if (!tooLong) line.toByteArray().let { whole(it, 0, it.size) }
                        line.reset()
                        tooLong = false
                    }
                    from = i + 1
                }
                keep(block, from, n)
            }
            return RecordedVersions(mcu, box)
        }

        /** Whether the line can be one of the two: most are not, and nothing is made of those. */
        private fun has(b: ByteArray, from: Int, to: Int, what: ByteArray): Boolean {
            for (i in from..minOf(to, from + HEAD) - what.size) {
                var k = 0
                while (k < what.size && b[i + k] == what[k]) k++
                if (k == what.size) return true
            }
            return false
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
