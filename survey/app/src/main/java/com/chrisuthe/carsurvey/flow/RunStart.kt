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

/** What the tester is to do about the note of the setting they had at first. */
internal enum class Note {
    WRITE,

    /** Another one is chosen now: the first note is the right one. */
    KEEP,

    /** Nobody knows which one was the first. */
    LOST,

    /** It is not known which one is chosen now, nor whether there is a note yet. */
    UNKNOWN,
}

/**
 * How a run was started: the latest start, all of them in order, and how often it was started [again], which is
 * what tells its steps apart: a step with another number is not done in this round. [otherCar] is whether it is without
 * tests because its id was not the chosen car's at a start, or the car was changed since: then it stays so until it is
 * started again. [carriedOn] is whether it is without them, also, because the tester carried on without them.
 */
internal data class StartInfo(
    val id: Int?, val withoutTests: Boolean, val starts: List<Pair<Int?, Boolean>>, val again: Int, val otherCar: Boolean = false,
    val carriedOn: Boolean = withoutTests && !otherCar,
) {
    fun answers(): Map<String, String> = LinkedHashMap<String, String>().also { a ->
        id?.let { a[ID] = it.toString() }
        a[WITHOUT_TESTS] = withoutTests.toString()
        a[STARTS] = starts.joinToString(" ") { "${it.first ?: "-"}:${it.second}" }
        if (again > 0) a[AGAIN] = again.toString()
        if (otherCar) a[OTHER_CAR] = "true"
        if (otherCar && carriedOn) a[CARRIED_ON] = "true"
    }

    /** [otherCar] is whether the id is not the chosen car's. */
    fun next(id: Int?, withoutTests: Boolean, again: Boolean, otherCar: Boolean): StartInfo {
        val other = otherCar || (this.otherCar && !again)
        val without = withoutTests || other
        return StartInfo(id, without, starts + (id to without), this.again + if (again) 1 else 0, other, withoutTests)
    }

    /** The car was changed to one that its id is not of. */
    fun ofOtherCar() = copy(withoutTests = true, otherCar = true)

    companion object {
        const val ID = "id"
        const val AGAIN = "again"
        private const val WITHOUT_TESTS = "withoutTests"
        private const val STARTS = "starts"
        private const val OTHER_CAR = "otherCar"
        private const val CARRIED_ON = "carriedOn"

        val NONE = StartInfo(null, false, emptyList(), 0)

        fun of(answers: Map<String, String>?): StartInfo? {
            if (answers == null) return null
            val id = answers[ID]?.toIntOrNull()
            val without = answers[WITHOUT_TESTS] == "true"
            val starts = answers[STARTS]?.split(' ')?.mapNotNull { s ->
                val (a, b) = s.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
                val n = a.toIntOrNull()
                if ((n == null && a != "-") || (b != "true" && b != "false")) null else n to (b == "true")
            } ?: listOf(id to without) // As it was saved before there was a list.
            val other = answers[OTHER_CAR] == "true"
            return StartInfo(id, without, starts, answers[AGAIN]?.toIntOrNull() ?: 0, other, without && (!other || answers[CARRIED_ON] == "true"))
        }
    }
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
     * recorded is what the run says.
     */
    fun resumesAt(live: Int?, expected: Boolean, start: StartInfo?): Boolean =
        live != null && start != null && live == start.id && (start.withoutTests || expected)

    /** Whether a start at [live] would mix two settings in one run. A run that had no id yet takes the first that comes. */
    fun isAnother(live: Int?, start: StartInfo?): Boolean = live != null && start?.id != null && start.id != live
}
