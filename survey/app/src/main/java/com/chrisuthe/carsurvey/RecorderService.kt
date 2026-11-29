package com.chrisuthe.carsurvey

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.chrisuthe.carsurvey.core.EngineObserver
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.TouchEvent

/**
 * Keeps the process alive while a section is recorded, a press is open or a touch is watched. It is
 * always sticky, so that a process that was killed comes back by itself to release a press, whenever the kill
 * came. What comes back resumes no section: it makes the engine and stops as soon as nothing is open or watched.
 * It decides nothing: that is [ServicePolicy]'s. Everything here runs on the main thread.
 */
class RecorderService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        Recorder.policy.onStartCommand(startId)
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance !== this) return
        instance = null
        Recorder.policy.onServiceDestroyed()
    }

    private fun goForeground() {
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW),
            )
            val open = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("Car Survey is recording")
                .setContentIntent(open)
                .setOngoing(true)
                .build()
            startForeground(NOTIFICATION, notification)
        } catch (t: Throwable) {
            // Android 12 may refuse it after a restart: what there is to release is released all the same.
            Recorder.problem("service: foreground ${t.javaClass.simpleName}")
        }
    }

    /** Tells the main thread when something changed that decides about the service. */
    internal class Watcher : EngineObserver {
        private data class Seen(val section: SectionId?, val open: Boolean, val touching: Boolean)

        private var last: Seen? = null

        override fun onState(s: EngineState) {
            val seen = Seen(s.section, s.open, s.touching)
            if (seen == last) return
            last = seen
            main.post { Recorder.policy.onChange() }
        }

        override fun onValue(code: Int, before: Int?, after: Int) = Unit
        override fun onTouch(e: TouchEvent) = Unit
        override fun onIdle() = Unit // The state says so too.
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val NOTIFICATION = 1

        private val main = Handler(Looper.getMainLooper())

        /** Only used on the main thread. */
        private var instance: RecorderService? = null

        /** For a section that the caller starts itself, within 10 s. Call it while the app is on the screen. */
        fun start(context: Context) {
            Recorder.onMain { Recorder.policy.startService() }
        }

        /** Ends the section. The service stops once no press is open and no touch is watched. */
        fun stop(context: Context) {
            Recorder.endSection()
        }

        /** False if Android refuses it. */
        internal fun startNow(app: Context): Boolean = try {
            app.startForegroundService(Intent(app, RecorderService::class.java))
            true
        } catch (t: Throwable) {
            Recorder.problem("service: start ${t.javaClass.simpleName}")
            false
        }

        internal fun foreground() {
            instance?.goForeground()
        }

        /** Not if another start is on its way. */
        internal fun stopSelf(startId: Int) {
            instance?.stopSelfResult(startId)
        }
    }
}
