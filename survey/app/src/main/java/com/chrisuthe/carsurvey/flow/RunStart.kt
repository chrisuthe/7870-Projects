package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.KnownHandlers
import com.chrisuthe.carsurvey.core.SectionId

/** What the screen at the start of a run offers. */
internal enum class StartView {
    /** It is as it should be: CONTINUE starts the recording. */
    READY,

    /** The head unit has not said yet what it is set to. */
    NO_ID,

    /** Another setting is to be chosen first: I'M CHANGING IT NOW. */
    INTRO,

    /** As INTRO, but nobody can know whether it is chosen already: both ways are offered. */
    INTRO_OR_READY,

    /** Recording, and it has not said yet what it is set to. */
    CHANGING,

    /** Recording, and it is the one that this run is about: CONTINUE. */
    MATCH,

    /** Recording, and it is another one: CARRY ON WITHOUT TESTS. */
    OTHER,
}

internal object RunStart {
    enum class Kind { CURRENT, SUGGESTED, ADDED }

    fun kind(s: SectionId): Kind = when {
        s == SectionId.CURRENT -> Kind.CURRENT
        s.value.startsWith("run:added-") -> Kind.ADDED
        else -> Kind.SUGGESTED
    }

    fun view(kind: Kind, live: Int?, expected: Boolean, recording: Boolean): StartView = when {
        recording && live == null -> StartView.CHANGING
        recording && expected -> StartView.MATCH
        recording -> StartView.OTHER
        kind == Kind.ADDED && live != null -> StartView.INTRO_OR_READY
        kind == Kind.CURRENT && live == null -> StartView.NO_ID
        live != null && expected -> StartView.READY
        else -> StartView.INTRO
    }

    /** The tick is only for ids whose messages we do not know. */
    fun asksForRaw(live: Int?): Boolean = live != null && KnownHandlers.of(live) == null

    /**
     * Whether RESUME may go straight to a step. Otherwise it goes through the start of the run, so that what is
     * recorded is what the run says. Only a suggested run knows by itself which ids are its own.
     */
    fun resumesAt(kind: Kind, live: Int?, expected: Boolean, startId: Int?, withoutTests: Boolean): Boolean = when {
        live == null -> false
        live == startId -> withoutTests || expected
        else -> kind == Kind.SUGGESTED && expected
    }
}
