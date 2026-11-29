package com.chrisuthe.carsurvey

import android.content.Context
import android.content.pm.PackageInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import com.chrisuthe.carsurvey.core.DeviceParts
import com.chrisuthe.carsurvey.core.Masks
import com.chrisuthe.carsurvey.core.PrivacyFilter
import com.chrisuthe.carsurvey.core.Stopped
import com.chrisuthe.carsurvey.core.UnitProperties
import com.chrisuthe.carsurvey.core.VendorPackage
import com.chrisuthe.carsurvey.core.nameOf
import com.chrisuthe.carsurvey.flow.DeviceReading
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Reads what kind of unit this is. Only what is listed here is read, and what decides about it is in core. */
internal class DeviceInfo(private val app: Context) {
    private val filter = PrivacyFilter()

    fun read(stopped: () -> Boolean): DeviceReading {
        val parts = DeviceParts()
        val masks = Masks()
        var packages = emptyList<VendorPackage>()
        parts.part("app") { own().let { mapOf("version" to it.versionName, "code" to codeOf(it)) } }
        parts.part("build") { build(masks) }
        parts.part("display") { display() }
        parts.part("packages") {
            packages = packages(stopped)
            packages.map { it.facts() }
        }
        var properties = 0
        parts.part("properties") {
            val p = properties()
            properties = p.masked
            mapOf("leftOut" to p.leftOut, "values" to p.values)
        }
        parts.part("masked") { masks.count + packages.count { it.masked } + properties }
        parts.part("cameras") { cameras() }
        parts.part("audioOutputs") { audio().getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type } }
        parts.part("volumes") { STREAMS.mapValues { (_, s) -> mapOf("now" to audio().getStreamVolume(s), "max" to audio().getStreamMaxVolume(s)) } }
        return DeviceReading(parts, packages, line { buildLine() }, line { displayLine() })
    }

    private fun line(read: () -> String): String = try { read() } catch (t: Throwable) { nameOf(t) }

    private fun own(): PackageInfo = app.packageManager.getPackageInfo(app.packageName, 0)

    @Suppress("DEPRECATION") // What replaces it came with Android 9.
    private fun codeOf(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    private fun said(s: String?): String? = s?.let { filter.propertyValue(it) }

    private fun build(masks: Masks): Map<String, Any?> = linkedMapOf(
        "MODEL" to masks.of(Build.MODEL), "BRAND" to masks.of(Build.BRAND), "MANUFACTURER" to masks.of(Build.MANUFACTURER), "DEVICE" to masks.of(Build.DEVICE),
        "PRODUCT" to masks.of(Build.PRODUCT), "BOARD" to masks.of(Build.BOARD), "HARDWARE" to masks.of(Build.HARDWARE), "DISPLAY" to masks.of(Build.DISPLAY),
        "ID" to masks.of(Build.ID), "TYPE" to masks.of(Build.TYPE), "TAGS" to masks.of(Build.TAGS), "TIME" to Build.TIME,
        "SUPPORTED_ABIS" to Build.SUPPORTED_ABIS.map { masks.of(it) }, "RELEASE" to masks.of(Build.VERSION.RELEASE), "SDK_INT" to Build.VERSION.SDK_INT,
        "INCREMENTAL" to masks.of(Build.VERSION.INCREMENTAL), "SECURITY_PATCH" to masks.of(Build.VERSION.SECURITY_PATCH),
    )

    private fun buildLine() =
        "Android ${said(Build.VERSION.RELEASE)} (SDK ${Build.VERSION.SDK_INT}), ${said(Build.MANUFACTURER)} ${said(Build.MODEL)}, ${said(Build.DISPLAY)}"

    private fun screen(): Display = checkNotNull(app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY))

    @Suppress("DEPRECATION") // What replaces it came with Android 12.
    private fun metrics() = DisplayMetrics().also { screen().getRealMetrics(it) }

    private fun fontScale() = app.resources.configuration.fontScale

    private fun display(): Map<String, Any?> = metrics().let { m ->
        linkedMapOf(
            "width" to m.widthPixels, "height" to m.heightPixels, "density" to m.density, "dpi" to m.densityDpi, "xdpi" to m.xdpi, "ydpi" to m.ydpi,
            "refreshRate" to screen().refreshRate, "rotation" to screen().rotation, "fontScale" to fontScale(),
        )
    }

    private fun displayLine() = metrics().let { m ->
        "${m.widthPixels}x${m.heightPixels}, ${m.densityDpi} dpi, ${screen().refreshRate} Hz, rotation ${screen().rotation}, font ${fontScale()}"
    }

    private fun packages(stopped: () -> Boolean): List<VendorPackage> =
        app.packageManager.getInstalledPackages(0).filter { VendorPackage.isVendor(it.packageName) }.sortedBy { it.packageName }.map { p ->
            var hash: String? = null
            var error: String? = null
            val file = p.applicationInfo?.sourceDir?.let { File(it) }
            try {
                hash = hash(checkNotNull(file), stopped)
            } catch (t: Throwable) {
                error = nameOf(t)
            }
            VendorPackage(
                p.packageName, p.versionName ?: "?", codeOf(p), file?.length() ?: 0, hash, error, p.firstInstallTime, p.lastUpdateTime,
            )
        }

    private fun hash(file: File, stopped: () -> Boolean): String {
        val sha = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(BLOCK)
        file.inputStream().use { s ->
            while (true) {
                if (stopped()) throw Stopped()
                val n = s.read(block)
                if (n < 0) break
                sha.update(block, 0, n)
            }
        }
        return sha.digest().joinToString("") { HEX[(it.toInt() shr 4) and 0xF].toString() + HEX[it.toInt() and 0xF] }
    }

    /** What getprop prints, if it does so in time. */
    private fun properties(): UnitProperties {
        val p = ProcessBuilder("getprop").redirectErrorStream(true).start()
        try {
            val text = FutureTask { p.inputStream.use { s -> read(s::read) } }
            Thread(text, "survey-getprop").apply { isDaemon = true }.start()
            return UnitProperties.read(text.get(GETPROP_S, TimeUnit.SECONDS).lineSequence())
        } finally {
            p.destroyForcibly()
        }
    }

    /** The first [GETPROP_MAX] bytes. */
    private fun read(from: (ByteArray) -> Int): String {
        val all = ByteArrayOutputStream()
        val block = ByteArray(BLOCK)
        while (all.size() < GETPROP_MAX) {
            val n = from(block)
            if (n < 0) break
            all.write(block, 0, minOf(n, GETPROP_MAX - all.size()))
        }
        return all.toString("UTF-8")
    }

    private fun cameras(): List<Map<String, Any?>> {
        val all = app.getSystemService(CameraManager::class.java)
        return all.cameraIdList.map { mapOf("id" to it, "facing" to all.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING)) }
    }

    private fun audio() = app.getSystemService(AudioManager::class.java)

    private companion object {
        const val HEX = "0123456789abcdef"
        const val BLOCK = 64 * 1024
        const val GETPROP_S = 5L
        const val GETPROP_MAX = 1024 * 1024
        val STREAMS = linkedMapOf(
            "voice" to AudioManager.STREAM_VOICE_CALL, "system" to AudioManager.STREAM_SYSTEM, "ring" to AudioManager.STREAM_RING,
            "music" to AudioManager.STREAM_MUSIC, "alarm" to AudioManager.STREAM_ALARM, "notification" to AudioManager.STREAM_NOTIFICATION,
        )
    }
}
