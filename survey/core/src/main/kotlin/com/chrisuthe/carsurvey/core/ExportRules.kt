package com.chrisuthe.carsurvey.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the files are called that the tester gets. */
object ExportNames {
    private val STAMP = DateTimeFormatter.ofPattern("uuuuMMdd-HHmm", Locale.ROOT)
    private val OURS = Regex("""carsurvey-(vendor-)?[0-9]{8}-[0-9]{4}( \([0-9]+\))?\.zip""")

    fun main(wallMs: Long, zone: ZoneId): String = "carsurvey-${stamp(wallMs, zone)}.zip"

    fun vendor(wallMs: Long, zone: ZoneId): String = "carsurvey-vendor-${stamp(wallMs, zone)}.zip"

    /** Whether it is one that this app makes, also if Android put a number behind it. */
    fun isOurs(name: String): Boolean = OURS.matches(name)

    private fun stamp(wallMs: Long, zone: ZoneId) = STAMP.format(Instant.ofEpochMilli(wallMs).atZone(zone))
}

/** How much free space there must be before a file is begun. */
object ExportSpace {
    const val MB = 1024L * 1024
    private const val SPARE = 20 * MB

    /** It is text, which is far smaller in the zip. */
    fun forMain(contentBytes: Long): Long = contentBytes / 2 + SPARE

    fun forVendor(bytes: Long): Long = bytes + SPARE
}
