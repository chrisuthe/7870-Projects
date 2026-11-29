package com.chrisuthe.carsurvey

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ScrollView
import android.widget.TextView

/** Shows what the engine is at. Opening it makes the engine, so that a press left open is released. */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var text: TextView
    private var asked = false
    private val refresh = object : Runnable {
        override fun run() {
            if (Recorder.current == null && !Recorder.unsupported) ask()
            show()
            main.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        text = TextView(this).apply { textSize = 18f; setPadding(32, 32, 32, 32) }
        setContentView(ScrollView(this).apply { addView(text) })
        if (savedInstanceState == null) DebugExtras.handle(this, intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        DebugExtras.handle(this, intent)
    }

    override fun onStart() {
        super.onStart()
        ask()
        main.post(refresh)
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacks(refresh)
    }

    private fun ask() {
        if (asked) return
        asked = true
        Recorder.getAsync(this) {
            asked = false
            show()
        }
    }

    private fun show() {
        if (Recorder.unsupported) {
            text.text = "This is not an FYT/SYU head unit."
            return
        }
        val s = Recorder.current?.state
        text.text = buildString {
            append("engine: ").append(if (s == null) "no" else "yes").append('\n')
            append("connected: ").append(s?.connected ?: false).append('\n')
            append("id: ").append(s?.id ?: "none").append('\n')
            append("section: ").append(s?.section?.value ?: "none").append('\n')
            append("press open: ").append(s?.open ?: false).append('\n')
            append("locked out: ").append(s?.lockedOut ?: false).append('\n')
            append("values: ").append(s?.values?.size ?: 0).append('\n')
            Recorder.problems.forEach { append(it).append('\n') }
        }
    }

    private companion object {
        const val REFRESH_MS = 500L
    }
}
