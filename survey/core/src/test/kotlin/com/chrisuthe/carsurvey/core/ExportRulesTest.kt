package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneId
import java.util.Locale

class ExportRulesTest {
    private val mb = 1024L * 1024

    // Names

    @Test fun `names are by local time, in plain digits`() {
        val before = Locale.getDefault()
        try {
            for (l in listOf(Locale.US, Locale.forLanguageTag("ar-SA-u-nu-arab"), Locale.forLanguageTag("th-TH-u-ca-buddhist"))) {
                Locale.setDefault(l)
                assertEquals("carsurvey-20261129-1405.zip", ExportNames.main(1_795_961_159_000, ZoneId.of("UTC")))
                assertEquals("carsurvey-vendor-20261129-0805.zip", ExportNames.vendor(1_795_961_159_000, ZoneId.of("America/Chicago")))
            }
        } finally {
            Locale.setDefault(before)
        }
        assertEquals("carsurvey-19700101-0000.zip", ExportNames.main(0, ZoneId.of("UTC")))
    }

    @Test fun `only its own names are its own`() {
        for (n in listOf(
            "carsurvey-20261129-1405.zip", "carsurvey-vendor-20261129-1405.zip", "carsurvey-20261129-1405 (1).zip", "carsurvey-vendor-20261129-1405 (12).zip",
        )) assertTrue(n, ExportNames.isOurs(n))
        for (n in listOf(
            "", "x.zip", "carsurvey.zip", "carsurvey-.zip", "carsurvey-20261129-1405.zip.tmp", "xcarsurvey-20261129-1405.zip", "carsurvey-notes.zip",
            "carsurvey-20261129-1405.ZIP", "carsurvey-20261129-1405.zip\n", "../carsurvey-20261129-1405.zip", "carsurvey-20261129-1405(1).zip",
            "carsurvey-20261129-1405 ().zip", "carsurvey-other-20261129-1405.zip", "carsurvey-2026112-1405.zip",
        )) assertFalse(n, ExportNames.isOurs(n))
    }

    // Space

    @Test fun `half of what is compressed, all of what is not, and 20 MB`() {
        assertEquals(20 * mb, ExportSpace.forMain(0))
        assertEquals(70 * mb, ExportSpace.forMain(100 * mb))
        assertEquals(270 * mb, ExportSpace.forMain(500 * mb))
        assertEquals(120 * mb, ExportSpace.forVendor(100 * mb))
    }

    // The unit

    @Test fun `a part that fails says what was thrown and nothing of its message, and the others are there`() {
        val d = DeviceParts()
        d.part("build") { mapOf("MODEL" to "X", "n" to 3, "list" to listOf(1, 2)) }
        d.part("cameras") { throw SecurityException("com.private.app may not") }
        d.part("audio") { throw OutOfMemoryError("secret") }
        d.part("none") { null }
        d.part("odd") { listOf(Any()) }
        assertEquals(
            """{"build":{"MODEL":"X","n":3,"list":[1,2]},"cameras":{"error":"SecurityException"},"audio":{"error":"OutOfMemoryError"},"none":null,""" +
                """"odd":{"error":"IllegalArgumentException"}}""",
            d.json(),
        )
        assertEquals(
            listOf("device: cameras SecurityException", "device: audio OutOfMemoryError", "device: odd IllegalArgumentException"), d.problems,
        )
    }

    @Test fun `a class without a name is an error too`() {
        val d = DeviceParts()
        d.part("x") { throw object : IOException("m") {} }
        assertEquals("""{"x":{"error":"Exception"}}""", d.json())
    }

    @Test fun `what is found out later is not in the first`() {
        val d = DeviceParts()
        d.part("a") { 1 }
        d.part("b") { throw IOException() }
        val more = d.copy()
        more.part("c") { 2 }
        more.part("d") { throw IOException() }
        assertEquals("""{"a":1,"b":{"error":"IOException"}}""", d.json())
        assertEquals("""{"a":1,"b":{"error":"IOException"},"c":2,"d":{"error":"IOException"}}""", more.json())
        assertEquals(1, d.problems.size)
        assertEquals(2, more.problems.size)
    }

    // The unit's own software

    private val ours = "2171900b8fe50b4ce2598e06813d4b15c0f25fc24d9dc1770615fb4e1484d8f1"
    private fun pkg(name: String, sha: String? = "ab", error: String? = null) = VendorPackage(name, "1.2", 12, 34, sha, error, 5, 6)

    @Test fun `only the maker's packages have names`() {
        for (n in listOf("com.syu.ms", "com.syu.canbus", "com.fyt.x", "com.syu.a.b")) assertTrue(n, VendorPackage.isVendor(n))
        for (n in listOf("com.syu", "com.syux.ms", "com.fytx", "xcom.syu.ms", "com.android.x", "com.hidden", "COM.SYU.MS", "", "com.syu.")) {
            assertFalse(n, VendorPackage.isVendor(n))
        }
    }

    @Test fun `what is written of one`() {
        assertEquals(
            linkedMapOf(
                "name" to "com.syu.ms", "version" to "1.2", "code" to 12L, "bytes" to 34L, "sha256" to ours, "same" to true, "first" to 5L, "last" to 6L,
            ),
            pkg("com.syu.ms", ours).facts(),
        )
        assertEquals(false, pkg("com.syu.ms").facts()["same"])
        assertNull("we hold no copy", pkg("com.fyt.x").facts()["same"])
        val none = pkg("com.syu.ms", null, "IOException").facts()
        assertEquals("IOException", none["error"])
        assertFalse(none.toString(), "sha256" in none || "same" in none)
    }

    @Test fun `a version that can be one unit's number is masked, there and in the report`() {
        val p = VendorPackage("com.syu.ms", "1G6DV57P090123456", 12, 34, ours, null, 5, 6)
        assertEquals("<masked>", p.facts()["version"])
        assertEquals("<masked>", p.apk()!!.version)
        assertEquals(true, p.masked)
        assertEquals(false, pkg("com.syu.ms").masked)
        assertEquals("1.2.20230815", VendorPackage("com.syu.ms", "1.2.20230815", 1, 1, ours, null, 5, 6).facts()["version"])
    }

    @Test fun `what is masked is counted`() {
        val m = Masks()
        assertEquals(listOf("a", null, "<masked>", "<masked>"), listOf("a", null, "00:1a:2b:3c:4d:5e", "123456789012345").map { m.of(it) })
        assertEquals(2, m.count)
        assertEquals("once more for each time", "<masked>", m.of("123456789012345"))
        assertEquals(3, m.count)
    }

    @Test fun `the report compares only what there is a hash of`() {
        assertEquals(VendorApk("com.syu.ms", "1.2", ours), pkg("com.syu.ms", ours).apk())
        assertNull(pkg("com.syu.ms", null, "IOException").apk())
    }

    @Test fun `three packages can be added, if they are not ours`() {
        val all = listOf(
            pkg("com.syu.ms", ours), pkg("com.syu.canbus"), pkg("com.syu.air"), pkg("com.syu.radio"), pkg("com.fyt.x"), pkg("com.syu.ms2"), pkg("com.private"),
        )
        assertEquals(listOf("com.syu.canbus", "com.syu.air"), VendorPackage.offered(all).map { it.name })
        assertEquals(
            "one that could not be read counts as not ours", listOf("com.syu.ms"),
            VendorPackage.offered(listOf(pkg("com.syu.ms", null, "IOException"))).map { it.name },
        )
        assertEquals(emptyList<VendorPackage>(), VendorPackage.offered(emptyList()))
    }
}
