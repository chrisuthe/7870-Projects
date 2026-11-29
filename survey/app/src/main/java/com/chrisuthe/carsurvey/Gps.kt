package com.chrisuthe.carsurvey

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import com.chrisuthe.carsurvey.flow.SpeedSource

/** Of a fix only the speed and the accuracy leave this file. Whatever is thrown here means that there is no GPS. */
internal class Gps(private val app: Context, private val problem: (String) -> Unit) : SpeedSource {
    private var listener: LocationListener? = null
    private val manager: LocationManager get() = app.getSystemService(LocationManager::class.java)

    override val allowed: Boolean
        get() = guarded(false) { app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED }

    override val ready: Boolean
        get() = allowed && guarded(false) { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) } // False if there is none.

    override fun start(onSpeed: (mps: Float, accuracyM: Float?) -> Unit): Boolean {
        val l = Listener(onSpeed)
        listener = l
        try {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, EVERY_MS, 0f, l, Looper.getMainLooper())
            return true
        } catch (e: SecurityException) {
            failed(e)
        } catch (t: Throwable) {
            failed(t)
        }
        stop()
        return false
    }

    override fun stop() {
        val l = listener ?: return
        listener = null
        guarded(Unit) { manager.removeUpdates(l) }
    }

    private inline fun <T> guarded(otherwise: T, what: () -> T): T = try {
        what()
    } catch (t: Throwable) {
        failed(t)
        otherwise
    }

    /** One line among the problems, without a message. */
    private fun failed(t: Throwable) = problem("gps: ${t.javaClass.simpleName}")

    private class Listener(private val onSpeed: (Float, Float?) -> Unit) : LocationListener {
        override fun onLocationChanged(l: Location) {
            if (l.hasSpeed()) onSpeed(l.speed, if (l.hasAccuracy()) l.accuracy else null)
        }

        // Android before 11 has none of its own for these.
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit

        @Deprecated("Only called by Android 9 and before")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    private companion object {
        const val EVERY_MS = 500L
    }
}
