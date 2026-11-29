package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Restored
import com.chrisuthe.carsurvey.core.SectionId

/** Whether the setting that the head unit had at first is back. */
internal object Restore {
    /** Whether the tester is to be asked to put it back: only while nothing is recorded. */
    fun needed(original: Int?, live: Int?, sectionActive: Boolean): Boolean =
        original != null && live != null && live != original && !sectionActive

    fun matches(original: Int?, live: Int?): Boolean = original != null && live == original

    /** The runs that may have left another setting behind: the ones that the report counts. */
    fun relevant(snap: Snap): List<SectionId> =
        (snap.survey.sections() + snap.outcomes.keys + snap.idsSeen.keys).distinct()
            .filter { it.value.startsWith("run:") }
            .filter { s ->
                (s != SectionId.CURRENT && !snap.outcomes[s].isNullOrEmpty()) ||
                    snap.idsSeen[s].orEmpty().any { it != snap.originalId }
            }

    /** What the tester says counts only where nothing is known yet. */
    fun toMark(snap: Snap, how: Restored): List<SectionId> = relevant(snap).filter {
        if (how == Restored.VERIFIED) snap.restored[it] != how else snap.restored[it] == null
    }
}
