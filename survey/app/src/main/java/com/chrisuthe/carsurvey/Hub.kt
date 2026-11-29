package com.chrisuthe.carsurvey

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.chrisuthe.carsurvey.core.EngineObserver
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.TouchEvent
import com.chrisuthe.carsurvey.flow.News
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hands over what the engines and the store say to the main thread, at most ten times a second and in order. What
 * is called from other threads only queues.
 */
internal object Hub : EngineObserver {
    private const val EVERY_MS = 100L

    /** The engine saves what it knows on a thread of its own, at about the time it says so. */
    private const val SAVED_BY_THEN_MS = 1_000L

    private val main = Handler(Looper.getMainLooper())
    private val news = ConcurrentLinkedQueue<News>()
    private val posted = AtomicBoolean()

    @Volatile
    private var refresh = false

    @Volatile
    private var lastMs = 0L

    private data class Seen(val connected: Boolean, val id: Int?, val section: String?, val raw: Boolean)

    /** Written by the one engine thread that there is. */
    @Volatile
    private var seen: Seen? = null

    /** Draws the screen, if there is one. Only used on the main thread. */
    var onNews: (() -> Unit)? = null

    override fun onState(s: EngineState) {
        val now = Seen(s.connected, s.id, s.section?.value, s.fullRaw)
        val before = seen
        seen = now
        if (now.connected != before?.connected || now.id != before.id) news.add(News.Break(SystemClock.elapsedRealtime()))
        if (now != before) refresh = true
        wake()
    }

    override fun onValue(code: Int, before: Int?, after: Int) {
        news.add(News.Value(code, before, after, SystemClock.elapsedRealtime()))
        wake()
    }

    override fun onUnmasked(code: Int, after: Int) {
        news.add(News.Unmasked(code, after, SystemClock.elapsedRealtime()))
        wake()
    }

    override fun onMasked(code: Int) {
        news.add(News.Masked(code, SystemClock.elapsedRealtime()))
        wake()
    }

    override fun onTouch(e: TouchEvent) {
        news.add(News.Touch(e, SystemClock.elapsedRealtime()))
        wake()
    }

    override fun onIdle() = wake()

    /** Something may have changed. From any thread. */
    fun wake() {
        if (!posted.compareAndSet(false, true)) return
        val wait = lastMs + EVERY_MS - SystemClock.elapsedRealtime()
        main.postDelayed(deliver, wait.coerceIn(0, EVERY_MS))
    }

    private val deliver = Runnable {
        posted.set(false)
        lastMs = SystemClock.elapsedRealtime()
        if (refresh) {
            refresh = false
            Recorder.store.refresh()
            main.postDelayed({ Recorder.store.refresh() }, SAVED_BY_THEN_MS)
        }
        update()
    }

    /** What was said until now counts before what the tester does now. On the main thread. */
    fun flush() = Session.flow.update(taken())

    private fun update() {
        Session.flow.update(taken())
        onNews?.invoke()
    }

    private fun taken(): List<News> {
        val all = ArrayList<News>()
        while (true) all.add(news.poll() ?: break)
        return all
    }
}
