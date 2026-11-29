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

        /** What was set on the unit, and what its maker put there: both may be of one unit, or of somebody. */
        private val SET = listOf("persist.", "sys.")
        private const val MAKERS = "ro.fyt."
        private val OWN_WORDS = listOf(
            "bt", "user", "mail", "addr", "owner", "loc", "gps", "mac", "token", "uuid", "androidid", "device_id", "deviceid",
        )
        private val SET_WORDS = OWN_WORDS + listOf("name", "plate")
        private val RUN = Regex("[A-Za-z0-9]{10,}")
        private const val DIGITS = 4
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
                (if (isSet(lower)) SET_WORDS else if (isMakers(lower)) OWN_WORDS else emptyList()).none { it in lower } &&
                !(isOwn(lower) && lower.split('.', '_').any { it.startsWith("sn") || it.endsWith("sn") }) && filter.propertyValue(name) == name
        }

        internal fun value(name: String, value: String): String {
            val number = RUN.findAll(value).any { run -> run.value.count { it in '0'..'9' } >= DIGITS }
            return if (isOwn(name.lowercase()) && (number || !PLAIN.matches(value))) MASKED else filter.propertyValue(value)
        }

        private fun isSet(lower: String) = SET.any { lower.startsWith(it) }
        private fun isMakers(lower: String) = lower.startsWith(MAKERS)
        private fun isOwn(lower: String) = isSet(lower) || isMakers(lower)
    }
}
