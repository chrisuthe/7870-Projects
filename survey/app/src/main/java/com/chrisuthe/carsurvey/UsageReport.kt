package com.chrisuthe.carsurvey

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.chrisuthe.carsurvey.flow.Usage
import com.chrisuthe.carsurvey.flow.UsageFile
import com.chrisuthe.carsurvey.flow.UsageReader
import com.chrisuthe.carsurvey.flow.UsageResult
import com.chrisuthe.carsurvey.flow.UsageSource
import java.util.concurrent.Executors

/** Hands numbers and package names over to [UsageReader], on a thread of its own. */
internal class UsageReport(private val app: Context, private val problem: (String) -> Unit) : Usage, UsageSource {
    private val reader = UsageReader(this, UsageFile(Recorder.filesDir(app)), app.packageName, ::failed)
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "survey-usage").apply { isDaemon = true } }

    @Suppress("DEPRECATION") // What replaces it came with Android 10.
    override val allowed: Boolean
        get() = try {
            app.getSystemService(AppOpsManager::class.java)
                .checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName) == AppOpsManager.MODE_ALLOWED
        } catch (t: Throwable) {
            failed(t)
            false
        }

    override val wallMs: Long get() = System.currentTimeMillis()
    override val uptimeMs: Long get() = SystemClock.elapsedRealtime()

    override fun read(events: Boolean, showAll: Boolean, onDone: (UsageResult) -> Unit) = executor.execute {
        val result = reader.read(events, showAll)
        Recorder.onMain {
            onDone(result)
            Hub.wake()
        }
    }

    override fun clean() = executor.execute { reader.clean() }

    override fun events(to: (t: Long, type: Int, pkg: String?) -> Unit): Boolean {
        val now = wallMs
        val all: UsageEvents = app.getSystemService(UsageStatsManager::class.java).queryEvents(now - WEEK_MS, now) ?: return false
        val e = UsageEvents.Event()
        while (all.hasNextEvent()) {
            all.getNextEvent(e)
            to(e.timeStamp, e.eventType, e.packageName)
        }
        return true
    }

    /** Never the description or the trace of one: they can hold anything. */
    override fun exits(to: (t: Long, reason: Int, status: Int, importance: Int) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) return
        for (x in app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(app.packageName, 0, 0)) {
            to(x.timestamp, x.reason, x.status, x.importance)
        }
    }

    private fun failed(t: Throwable) = problem("usage: ${t.javaClass.simpleName}")

    private companion object {
        const val WEEK_MS = 7 * 24 * 60 * 60_000L
    }
}
