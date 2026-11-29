package com.chrisuthe.carsurvey.flow

/**
 * Whether what touches a button that presses something in the car is one finger, and one tap. Knows no view: it is
 * told what comes, and answers once, when the finger is up.
 */
internal class Finger {
    /** Why a touch does not count. */
    enum class No(val text: String, val log: String) {
        NOT_A_FINGER("That did not count: it was not a finger on the screen. Tap the button with one finger.", "not a finger"),
        COVERED("That did not count: another app is drawn over the button. Close it, then tap again.", "another app over it"),
        SECOND("That did not count: a second finger was on the screen. Tap with one finger.", "a second finger"),
        SLIPPED("That did not count: the finger slipped off the button. Tap again.", "slipped off"),
        TOO_LONG("That did not count: the finger was on the button for too long. Tap it briefly.", "too long"),
        PAGE_CHANGED("The page changed while your finger was on the button. Tap again.", "the page changed"),
        TOO_SOON("Wait two seconds, then tap again.", "too soon"),
    }

    sealed interface End {
        data object Taken : End
        data class Refused(val why: No) : End
    }

    /** [finger] is false for anything else that points, and for what another app does in its place. */
    data class Contact(val finger: Boolean, val covered: Boolean, val inside: Boolean, val fingers: Int, val atMs: Long)

    private var downMs: Long? = null
    private var why: No? = null

    fun down(c: Contact) {
        downMs = c.atMs
        why = null
        look(c)
    }

    fun move(c: Contact) {
        if (downMs != null) look(c)
    }

    /** Null if there was no down: then it is not a tap at all. */
    fun up(c: Contact): End? {
        val since = downMs ?: return null
        look(c)
        if (c.atMs - since !in 0..LONGEST_MS) note(No.TOO_LONG)
        downMs = null
        return why?.let { End.Refused(it) } ?: End.Taken
    }

    /** Android took it away. */
    fun cancel() {
        downMs = null
    }

    private fun look(c: Contact) {
        if (!c.finger) note(No.NOT_A_FINGER)
        if (c.covered) note(No.COVERED)
        if (c.fingers != 1) note(No.SECOND)
        if (!c.inside) note(No.SLIPPED)
    }

    /** The first that there was. */
    private fun note(n: No) {
        if (why == null) why = n
    }

    companion object {
        const val LONGEST_MS = 3_000L
    }
}
