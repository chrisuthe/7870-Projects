package com.chrisuthe.carsurvey.core

/** What stands in the place of what may not be written. */
internal const val MASKED = "<masked>"

/** What of the unit's properties may be written: [values] by name, how many of them are [masked], and how many names are [leftOut]. */
class UnitProperties private constructor(val values: Map<String, String>, val masked: Int, val leftOut: Int) {
    companion object {
        private val filter = PrivacyFilter()
        private val LINE = Regex("""\[([^\]]+)\]: \[(.*)\]""")
        private val BUILDER = setOf("ro.build.host", "ro.build.user")

        /** Anywhere in a name: run together with others the filter does not see them. */
        private val WORDS = listOf("wifi", "ssid", "blue", "phone", "contact", "imei", "serial", "account", "vin", "passw")

        /** Where the unit keeps what was set on it. */
        private val SET = listOf("persist.", "sys.")
        private val SET_WORDS = listOf("bt", "name", "user", "mail", "addr", "plate", "owner", "loc", "gps")
        private val PLAIN = Regex("""[A-Za-z0-9._:,/+\-]{0,64}""")

        /** [lines] are as getprop prints them. One of several lines is left out. */
        fun read(lines: Sequence<String>): UnitProperties {
            val values = LinkedHashMap<String, String>()
            var masked = 0
            var leftOut = 0
            for (line in lines) {
                val (name, value) = LINE.matchEntire(line)?.destructured ?: continue
                if (!filter.property(name) || !mayBeNamed(name)) {
                    leftOut++
                    continue
                }
                val written = value(name, value)
                if (written != value) masked++
                values[name] = written
            }
            return UnitProperties(values, masked, leftOut)
        }

        /** Beside [PrivacyFilter.property], which knows whole words only. */
        internal fun mayBeNamed(name: String): Boolean {
            val lower = name.lowercase()
            return lower !in BUILDER && !lower.endsWith(".fingerprint") && WORDS.none { it in lower } &&
                !(isSet(lower) && SET_WORDS.any { it in lower }) && filter.propertyValue(name) == name
        }

        internal fun value(name: String, value: String): String =
            if (isSet(name.lowercase()) && !PLAIN.matches(value)) MASKED else filter.propertyValue(value)

        private fun isSet(lower: String) = SET.any { lower.startsWith(it) }
    }
}
