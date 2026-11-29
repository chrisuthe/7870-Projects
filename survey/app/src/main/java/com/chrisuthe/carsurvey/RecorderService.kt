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
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps the process alive while a section is recorded, a press is open or a touch is watched. It is sticky
 * only while a press is open (or while that is not known yet): then a killed process comes back by itself to
 * release it. It has nothing of its own: the engine is [Recorder]'s. Everything here runs on the main thread.
 */
class RecorderService : Service() {
    /** Somebody asked for a section, and it has not ended. */
    private var wanted = false
    private var sectionSeen = false

    /** What the last onStartCommand answered. */
    private var sticky = true
    private var lastStart = 0

    /** The engine has been made, or it is known that there is none. */
    private var ready = false

    private val noSection: Runnable = Runnable {
        if (ready && !sectionSeen) wanted = false
        if (ready) evaluate() else expectSection()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        lastStart = startId
        if (intent?.action == START) {
            pendingStarts.updateAndGet { maxOf(0, it - 1) }
            wanted = true
            sectionSeen = false
            expectSection()
        }
        Recorder.getAsync(this) { engine ->
            if (instance !== this) return@getAsync
            ready = true
            if (engine == null) wanted = false
            evaluate()
        }
        sticky = Recorder.current?.state?.open ?: !ready
        return if (sticky) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        main.removeCallbacks(noSection)
        // With a start on its way, the instance that comes uses the same engine.
        if (pendingStarts.get() == 0) Recorder.release()
    }

    private fun expectSection() {
        main.removeCallbacks(noSection)
        main.postDelayed(noSection, SECTION_WITHIN_MS)
    }

    private fun evaluate() {
        val s = Recorder.current?.state
        if (s?.section != null) {
            sectionSeen = true
        } else if (sectionSeen) {
            sectionSeen = false
            wanted = false
        }
        if (!ready) return
        val open = s?.open == true
        if (!wanted && !open && s?.touching != true) {
            stopSelfResult(lastStart) // Not if another start is on its way.
        } else if (open != sticky) {
            answerAgain(this)
        }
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
    internal class Watcher(private val app: Context) : EngineObserver {
        private data class Seen(val section: SectionId?, val open: Boolean, val touching: Boolean)

        private var last: Seen? = null

        override fun onState(s: EngineState) {
            val seen = Seen(s.section, s.open, s.touching)
            if (seen == last) return
            last = seen
            main.post { update(app) }
        }

        override fun onValue(code: Int, before: Int?, after: Int) = Unit
        override fun onTouch(e: TouchEvent) = Unit
        override fun onIdle() = Unit // The state says so too.
    }

    companion object {
        private const val START = "start"
        private const val HOLD = "hold"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION = 1

        /** After that long, a service that was started for a section that did not come stops. */
        private const val SECTION_WITHIN_MS = 10_000L

        private val main = Handler(Looper.getMainLooper())

        /** How many starts have been asked for and not arrived. */
        private val pendingStarts = AtomicInteger()

        /** Only used on the main thread. */
        private var instance: RecorderService? = null

        /** Call it while the app is on the screen. */
        fun start(context: Context) {
            pendingStarts.incrementAndGet()
            try {
                context.startForegroundService(Intent(context, RecorderService::class.java).setAction(START))
            } catch (t: Throwable) {
                pendingStarts.decrementAndGet()
                Recorder.problem("service: start ${t.javaClass.simpleName}")
            }
        }

        /** It stops once no press is open and no touch is watched. */
        fun stop(context: Context) {
            val app = context.applicationContext
            main.post {
                instance?.wanted = false
                update(app)
            }
        }

        /** On the main thread. An open press has the service even if nobody started it. */
        internal fun update(app: Context) {
            val service = instance
            if (service != null) {
                service.evaluate()
            } else if (Recorder.current?.state?.open == true) {
                answerAgain(app)
            }
        }

        /** Has onStartCommand asked again, since what it last answered is not right any more. */
        private fun answerAgain(context: Context) {
            try {
                context.startForegroundService(Intent(context, RecorderService::class.java).setAction(HOLD))
            } catch (t: Throwable) {
                Recorder.problem("service: hold ${t.javaClass.simpleName}")
            }
        }
    }
}
