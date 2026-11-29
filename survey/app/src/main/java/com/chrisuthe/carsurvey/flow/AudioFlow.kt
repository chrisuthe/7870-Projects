package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Balance
import com.chrisuthe.carsurvey.core.Tone

/** Why there is no sound. */
internal enum class NoSound { REFUSED, FAILED, TAKEN }

/** Plays one tone at a time. */
internal interface Speaker {
    /**
     * Null if it plays, and then [onEnd] is called once, later: with null when it was played to its end. Not after
     * [stop], and not if it does not play.
     */
    fun play(tone: Tone, gain: Float, onEnd: (NoSound?) -> Unit): NoSound?
    fun stop()
}

/** The level of the tones, and the one that is played now. What ends a page or a section ends the tone. */
internal class AudioFlow(private val speaker: Speaker) {
    /** 1 to [MAX_LEVEL], in tenths of full scale. */
    var level = 1
        private set
    var playing = false
        private set

    /** Whether the tone of this page was played, or it was tried. */
    var tried = false
        private set
    var problem: NoSound? = null
        private set

    /** The setting of the head unit for which IT IS SET was tapped last, in this section and since it was asked for any. */
    var set: Balance? = null

    /** The level at which it was. */
    private var triedGain = ""

    /** Moves on with every tone: what comes later about an earlier one does not count. */
    private var plays = 0

    val gain: String get() = "0.$level"

    fun play(tone: Tone) {
        if (playing) return
        val mine = ++plays
        tried = true
        triedGain = gain
        playing = true
        problem = speaker.play(tone, level / 10f) { why ->
            if (mine == plays && playing) {
                playing = false
                problem = why
            }
        }
        if (problem != null) playing = false
    }

    fun louder() {
        if (level < MAX_LEVEL) level++
    }

    fun quieter() {
        if (level > 1) level--
    }

    fun stop() {
        if (playing) speaker.stop()
        playing = false
    }

    /** Another page. */
    fun newPage() {
        stop()
        tried = false
        problem = null
    }

    /** A section begins. */
    fun begun() {
        newPage()
        level = 1
        set = null
    }

    fun answers(): Map<String, String> = LinkedHashMap<String, String>().also { a ->
        a[LEVEL] = triedGain
        problem?.let { a[SOUND] = it.name.lowercase() }
    }

    companion object {
        const val LEVEL = "level"
        const val SOUND = "sound"
        const val MAX_LEVEL = 5
    }
}
