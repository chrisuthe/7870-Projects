package com.chrisuthe.carsurvey

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.chrisuthe.carsurvey.core.UsageLines
import com.chrisuthe.carsurvey.flow.Usage
import com.chrisuthe.carsurvey.flow.UsageFile
import com.chrisuthe.carsurvey.flow.UsageResult
import java.util.concurrent.Executors

/** Hands numbers and package names over to [UsageLines], which says what is written of them. */
internal class UsageReport(private val app: Context, private val problem: (String) -> Unit) : Usage {
    private val file = UsageFile(Recorder.filesDir(app))
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "survey-usage").apply { isDaemon = true } }

    @Suppress("DEPRECATION") // What replaces it came with Android 10.
    override val allowed: Boolean
        get() = guarded(false) {
            app.getSystemService(AppOpsManager::class.java)
                .checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName) == AppOpsManager.MODE_ALLOWED
        }

    override fun read(events: Boolean, showAll: Boolean, onDone: (UsageResult?) -> Unit) = executor.execute {
        val result = guarded(null) { write(events, showAll) }
        Recorder.onMain {
            onDone(result)
            Hub.wake()
        }
    }

    private fun write(events: Boolean, showAll: Boolean): UsageResult {
        if (events && !allowed) return UsageResult(0, cut = false, access = false)
        val lines = UsageLines(showAll, app.packageName)
        val now = System.currentTimeMillis()
        val uptime = SystemClock.elapsedRealtime()
        if (events) {
            val all = app.getSystemService(UsageStatsManager::class.java).queryEvents(now - WEEK_MS, now)
            val e = UsageEvents.Event()
            while (all != null && all.hasNextEvent()) {
                all.getNextEvent(e)
                lines.event(e.timeStamp, e.eventType, e.packageName)
            }
        }
        guarded(Unit) { exits(lines) }
        file.write(lines.lines(now - uptime, uptime, now, access = events))
        return UsageResult(lines.events, lines.cut, access = events)
    }

    /** Never the description or the trace of one: they can hold anything. */
    private fun exits(lines: UsageLines) {
        if (Build.VERSION.SDK_INT < 30) return
        for (x in app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(app.packageName, 0, 0)) {
            lines.exit(x.timestamp, x.reason, x.status, x.importance)
        }
    }

    private inline fun <T> guarded(otherwise: T, what: () -> T): T = try {
        what()
    } catch (t: Throwable) {
        problem("usage: ${t.javaClass.simpleName}")
        otherwise
    }

    private companion object {
        const val WEEK_MS = 7 * 24 * 60 * 60_000L
    }
}
