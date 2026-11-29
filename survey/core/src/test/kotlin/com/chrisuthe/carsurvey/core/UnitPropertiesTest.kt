package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnitPropertiesTest {
    private val f = PrivacyFilter()
    private val masked = "<masked>"

    // The value alone

    @Test fun `an address of six pairs is masked`() {
        for (v in listOf(
            "00:1A:2b:3c:4D:5e", "00-1a-2b-3c-4d-5e", "x00:1a:2b:3c:4d:5ex", "wlan 00:1a:2b:3c:4d:5e up", "a00:1a:2b:3c:4d:5e", "00:1a:2b:3c:4d:5e:6f",
        )) assertEquals(v, masked, f.propertyValue(v))
        for (v in listOf("00:1a:2b:3c:4d", "12:30:45", "0:1:2:3:4:5", "gg:1a:2b:3c:4d:5g")) assertEquals(v, f.propertyValue(v))
    }

    @Test fun `fifteen digits in a row are masked`() {
        for (v in listOf("123456789012345", "x123456789012345", "1234567890123456789", "a 123456789012345 b")) {
            assertEquals(v, masked, f.propertyValue(v))
        }
        for (v in listOf("20230815123456", "12345678901234", "1234567.89012345", "12345678-90123456")) assertEquals(v, f.propertyValue(v))
    }

    @Test fun `what can be a car's number is masked`() {
        for (v in listOf(
            "1G6DV57P090123456", "1g6dv57p090123456", "vin=1G6DV57P090123456;", "1G6DV57P090123456XYZ", "ABCDEFGHJKLMNPRS1", "1ABCDEFGHJKLMNPRS",
            "ABCDEFGHJKLMNPRSTUVWX1", "1ABCDEFGHJKLMNPRSTUVWX",
        )) assertEquals(v, masked, f.propertyValue(v))
        for (v in listOf(
            "1G6DV57P09012345", // 16
            "ABCDEFGHJKLMNPRST", "abcdefghjklmnprst", // letters only
            "1G6DV57P0I0123456", "1G6DV57P0O0123456", "1G6DV57P0Q0123456", "1G6DV57P_90123456", // not what it is written with
        )) assertEquals(v, f.propertyValue(v))
    }

    @Test fun `twelve hex digits in a row are masked, if there are letters and digits among them`() {
        for (v in listOf("001a2b3c4d5e", "001A2B3C4D5E", "x001a2b3c4d5ex", "wlan 001a2b3c4d5e up", "aaaaaaaaaaa1", "1aaaaaaaaaaa", "00000000000a", "0123456789abcdef0123")) {
            assertEquals(v, masked, f.propertyValue(v))
        }
        for (v in listOf("001a2b3c4d5", "123456789012", "aabbccddeeff", "001a2b-3c4d5e", "001a2b3c4d5g", "00:1a:2b:3c:4d")) assertEquals(v, f.propertyValue(v))
    }

    @Test fun `ordinary values stay`() {
        for (v in listOf(
            "", "13", "33", "1024x768", "768x1024", "2023-08-15", "Tue Aug 15 10:20:30 CST 2023", "2023-08-15 10:20:30", "uis7870sc_2h10_nosec",
            "uis7870sc_2h10_nosec-user", "ums9620_1h10", "20230815.123456", "20230815123456", "1692066030", "TP1A.220624.014", "AYI_53_L7870_N32P48F64_3G_E60_V1.0", "UIS7870SC", "S101", "ums512",
            "release-keys", "userdebug", "arm64-v8a,armeabi-v7a,armeabi", "true", "0", "V2.1", "green", "2023-08-05", "eng.build.20230815.123456",
        )) assertEquals(v, f.propertyValue(v))
    }

    // The name

    @Test fun `who built it and fingerprints are left out`() {
        for (n in listOf(
            "ro.build.host", "ro.build.user", "RO.BUILD.HOST", "ro.build.fingerprint", "ro.product.build.fingerprint", "ro.build.version.fingerprint",
        )) assertFalse(n, UnitProperties.mayBeNamed(n))
        assertTrue(UnitProperties.mayBeNamed("ro.build.version.preview_sdk_fingerprint"))
    }

    @Test fun `a word that stands for something private leaves it out, also in the middle of others`() {
        for (w in listOf("wifi", "ssid", "blue", "phone", "contact", "imei", "serial", "account", "vin", "passw")) {
            for (n in listOf("persist.syu.my${w}x", "sys.fyt.$w", "ro.fyt.x${w}y", "ro.build.$w", "RO.FYT.${w.uppercase()}")) {
                assertFalse(n, UnitProperties.mayBeNamed(n))
            }
        }
    }

    @Test fun `some only where the unit keeps what was set`() {
        for (w in listOf("bt", "name", "user", "mail", "addr", "plate", "owner", "loc", "gps")) {
            for (p in listOf("persist.syu.", "persist.fyt.", "persist.lsec.", "sys.fyt.", "PERSIST.SYU.")) {
                assertFalse(p + w, UnitProperties.mayBeNamed("${p}x${w}y"))
                assertFalse(p + w, UnitProperties.mayBeNamed(p + w))
            }
            for (p in listOf("ro.product.", "ro.build.", "ro.board.")) assertTrue(p + w, UnitProperties.mayBeNamed("${p}x${w}y"))
            assertEquals("ro.fyt.x${w}y", w == "name" || w == "plate", UnitProperties.mayBeNamed("ro.fyt.x${w}y"))
        }
        assertTrue(UnitProperties.mayBeNamed("ro.fyt.template"))
    }

    @Test fun `there and in the unit maker's own ones, what stands for one unit leaves a name out`() {
        for (p in listOf("persist.syu.", "persist.fyt.", "persist.lsec.", "sys.fyt.", "ro.fyt.", "RO.FYT.", "Persist.Syu.")) {
            for (w in listOf("mac", "token", "uuid", "androidid", "device_id", "deviceid")) {
                for (n in listOf(w, "x${w}y", "a.$w", "wlan$w", w.uppercase())) assertFalse(p + n, UnitProperties.mayBeNamed(p + n))
            }
            for (n in listOf("devicesn", "sncode", "sn", "a.snx", "a_xsn", "xsn.a", "snx_a", "a.SNx", "sns")) assertFalse(p + n, UnitProperties.mayBeNamed(p + n))
            for (n in listOf("isnot", "a.xsny", "unsnap", "a.b", "s.n", "s_n", "uid", "device.x")) assertTrue(p + n, UnitProperties.mayBeNamed(p + n))
        }
        for (n in listOf("ro.build.mac", "ro.build.snx", "ro.product.machine", "ro.board.uuid", "ro.product.xsn")) assertTrue(n, UnitProperties.mayBeNamed(n))
    }

    @Test fun `names that must stay`() {
        for (n in listOf(
            "ro.product.name", "ro.build.version.release", "ro.fyt.canbus_id", "ro.board.platform", "ro.product.model", "ro.boot.verifiedbootstate",
            "ro.build.id", "ro.build.date.utc", "ro.product.locale", "persist.syu.isshowouttemp", "persist.fyt.keyboard", "persist.lsec.x", "sys.fyt.x",
            "ro.product.board",
        )) assertTrue(n, UnitProperties.mayBeNamed(n) && f.property(n))
    }

    // Both

    @Test fun `what was set on the unit is only written if it is plain`() {
        for (n in listOf("persist.syu.x", "sys.fyt.x", "PERSIST.SYU.X", "ro.fyt.x", "RO.FYT.X")) {
            for (v in listOf("", "1", "true", "a-b_c.d,e:f/g+h", "1024x768", "x".repeat(64))) assertEquals(v, UnitProperties.value(n, v))
            for (v in listOf(
                "Anna's phone", "two words", "a\"b", "名字", "x".repeat(65), "a@b.c", "a\nb", "1\n", "00:1a:2b:3c:4d:5e", "123456789012345",
            )) assertEquals(v, masked, UnitProperties.value(n, v))
        }
        assertEquals("Tue Aug 15", UnitProperties.value("ro.build.date", "Tue Aug 15"))
        assertEquals(masked, UnitProperties.value("ro.build.date", "123456789012345"))
    }

    @Test fun `and not if it can be one unit's number, or somebody's`() {
        for (n in listOf("persist.syu.x", "sys.fyt.x", "ro.fyt.x", "Ro.Fyt.x")) {
            for (v in listOf(
                "5551234567", "1234567890", "C02XG0FDH7J", "c02xg0fdh7j", "x-5551234567-y", "ABCDEF1234", "1234ABCDEF", "a1b2c3d4ef", "20230815123456", "001a2b3c4d5e",
            )) assertEquals("$n $v", masked, UnitProperties.value(n, v))
            for (v in listOf(
                "1", "true", "zh-CN", "1024x768", "ums9620_1h10", "uis7870sc_2h10_nosec-user", "123456789", "ABCDEFG123", "ABCDEFGHIJKLM", "20230815.123456", "V1.0-2023", "12345-67890",
            )) assertEquals("$n $v", v, UnitProperties.value(n, v))
        }
        for (v in listOf("20230815123456", "5551234567", "ABCDEF1234")) assertEquals(v, UnitProperties.value("ro.build.x", v))
        assertEquals("13", UnitProperties.value("ro.build.version.release", "13"))
        assertEquals("ums9620_1h10", UnitProperties.value("ro.product.board", "ums9620_1h10"))
    }

    @Test fun `of what getprop prints only what may, and the rest is counted`() {
        val p = UnitProperties.read(
            sequenceOf(
                "[ro.build.id]: [TP1A.220624.014]", "[ro.build.host]: [anna-pc]", "[ro.serialno]: [secret1]", "[persist.syu.btname]: [secret2]",
                "[persist.syu.car]: [secret 3]", "[ro.fyt.x]: [123456789012345]", "[ro.fyt.empty]: []", "[ro.fyt.br]: [a]b]", "nonsense", "",
                "[ro.build.lines]: [one", "two]", "[net.hostname]: [secret4]", "[sys.fyt.ok]: [1]", "[ro.product.x]: [a]b c]",
            ),
        )
        assertEquals(
            mapOf(
                "ro.build.id" to "TP1A.220624.014", "persist.syu.car" to masked, "ro.fyt.x" to masked, "ro.fyt.empty" to "", "ro.fyt.br" to masked,
                "sys.fyt.ok" to "1", "ro.product.x" to "a]b c",
            ),
            p.values,
        )
        assertEquals(3, p.masked)
        assertEquals(4, p.leftOut)
        assertFalse(p.values.toString(), "secret" in p.values.toString() || "anna" in p.values.toString())
    }
}
