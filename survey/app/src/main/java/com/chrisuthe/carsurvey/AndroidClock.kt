package com.chrisuthe.carsurvey

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.chrisuthe.carsurvey.core.Clock

class AndroidClock(context: Context) : Clock {
    private val resolver = context.contentResolver

    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()

    override fun wallMs(): Long = System.currentTimeMillis()

    override fun bootCount(): Int = try {
        Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1)
    } catch (_: Throwable) {
        -1
    }
}
