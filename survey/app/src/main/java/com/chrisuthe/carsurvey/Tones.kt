package com.chrisuthe.carsurvey

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import com.chrisuthe.carsurvey.core.Tone
import com.chrisuthe.carsurvey.core.ToneWave
import com.chrisuthe.carsurvey.flow.NoSound
import com.chrisuthe.carsurvey.flow.Speaker

/** Plays the test tones as media. It asks for the sound and gives it back, and touches no volume. Main thread only. */
internal class Tones(private val app: Context, private val problem: (String) -> Unit) : Speaker {
    private val main = Handler(Looper.getMainLooper())
    private val manager: AudioManager get() = app.getSystemService(AudioManager::class.java)
    private var track: AudioTrack? = null
    private var focus: AudioFocusRequest? = null
    private var onEnd: ((NoSound?) -> Unit)? = null
    /** What comes about the sound of an earlier one does not count. */
    private var plays = 0
    private val over = Runnable { end(null) }

    override fun play(tone: Tone, gain: Float, onEnd: (NoSound?) -> Unit): NoSound? {
        stop()
        val no = ++plays
        try {
            val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(media)
                .setOnAudioFocusChangeListener({ if (it < 0 && no == plays) end(NoSound.TAKEN) }, main).build()
            focus = request
            if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                stop()
                return NoSound.REFUSED
            }
            val samples = ToneWave.stereo(tone.hz, MS, tone.left, tone.right, gain, RATE)
            val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
            val t = AudioTrack.Builder().setAudioAttributes(media).setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
            track = t
            check(t.write(samples, 0, samples.size) == samples.size)
            t.play()
            check(t.playState == AudioTrack.PLAYSTATE_PLAYING)
        } catch (e: Throwable) {
            problem("tone: ${e.javaClass.simpleName}")
            stop()
            return NoSound.FAILED
        }
        this.onEnd = onEnd
        main.postDelayed(over, MS + TAIL_MS)
        return null
    }

    override fun stop() {
        main.removeCallbacks(over)
        onEnd = null
        val t = track
        track = null
        if (t != null) {
            quietly { t.pause() } // At once. What was not played yet is gone with it.
            quietly { t.release() }
        }
        val f = focus
        focus = null
        if (f != null) quietly { manager.abandonAudioFocusRequest(f) }
    }

    private fun end(why: NoSound?) {
        val tell = onEnd
        stop()
        tell?.invoke(why)
        Hub.wake()
    }

    private inline fun quietly(what: () -> Unit) {
        try {
            what()
        } catch (e: Throwable) {
            problem("tone: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val MS = 2_000
        const val RATE = 48_000

        /** What is still on its way to the speakers when the last sample was taken. */
        const val TAIL_MS = 300L
    }
}
