package com.chrisuthe.carsurvey.ui

import android.view.View
import com.chrisuthe.carsurvey.DebugMenu
import com.chrisuthe.carsurvey.Hub
import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.Session
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.flow.Finger
import com.chrisuthe.carsurvey.flow.Flow
import com.chrisuthe.carsurvey.flow.Line
import com.chrisuthe.carsurvey.flow.Said
import com.chrisuthe.carsurvey.flow.SpeedState
import com.chrisuthe.carsurvey.flow.Words

/** One thing that the activity shows. */
internal abstract class Screen(val host: MainActivity) {
    /** Called once. */
    abstract fun view(): View

    /** Something may have changed. */
    abstract fun refresh()

    /** False if the app is to be left. */
    abstract fun onBack(): Boolean

    /** The app comes back to the screen. */
    open fun cameBack() = Unit
}

/** A screen that is a [Page]. It only says what there is; what a tap does is decided by the [flow]. */
internal abstract class PageScreen(host: MainActivity) : Screen(host) {
    protected val flow: Flow = Session.flow
    private val view by lazy {
        PageView(host, flow.drafts, { DebugMenu.open(host) }.takeIf { DebugMenu.ENABLED }, taps)
    }
    private var drawn = flow.drawn()
    private val taps = object : PageView.Taps {
        override val drawn: Any get() = this@PageScreen.drawn
        override val manyContacts: Boolean get() = host.contacts.many
        override fun pressed(name: String, label: String, seen: Any, still: () -> Boolean, what: () -> Unit) =
            this@PageScreen.pressed(name, label, seen as Flow.Drawn, still, what)

        override fun tapped(label: String, seen: Any, still: () -> Boolean, what: () -> Unit) =
            this@PageScreen.tapped(label, seen as Flow.Drawn, still, what)

        override fun notTaken(name: String, why: Finger.No, seen: Any) {
            Hub.flush()
            flow.tests.notTaken(name, why, seen as Flow.Drawn)
            host.redraw()
        }
    }

    protected abstract fun page(): Page

    override fun view(): View {
        refresh()
        view.fresh()
        return view
    }

    override fun refresh() {
        drawn = flow.drawn()
        view.show(page(), notice())
    }

    /** The unit's own BACK. */
    override fun onBack(): Boolean {
        var stays = true
        tapped("BACK", drawn, { true }) { stays = flow.back() }
        return stays
    }

    override fun cameBack() = view.cameBack()

    /**
     * What was said before the tap counts before it. After that it counts only if the screen is still the one that
     * was drawn, and what was tapped is [still] what it was.
     */
    private fun tapped(label: String, before: Flow.Drawn, still: () -> Boolean, what: () -> Unit) {
        Hub.flush()
        val there = flow.drawn() == before
        if (there) refresh() // Within a step the buttons may be others by now.
        flow.tap(label, before, there && still(), what)
        host.redraw()
    }

    /** As [tapped], but a finger is told if the page is another one by now. */
    private fun pressed(name: String, label: String, before: Flow.Drawn, still: () -> Boolean, what: () -> Unit) {
        Hub.flush()
        val there = flow.drawn() == before
        if (there) refresh()
        if (there && still()) flow.tap(label, before, same = true, what) else flow.tests.notTaken(name, Finger.No.PAGE_CHANGED, before)
        host.redraw()
    }

    protected fun btn(label: String, look: Look = Look.PLAIN, what: () -> Unit) = Btn(label, look, null, what)

    /** Presses something in the car. */
    protected fun finger(label: String, name: String, look: Look, what: () -> Unit) = Btn(label, look, name, what)

    protected fun primary(label: String, what: () -> Unit) = btn(label, Look.PRIMARY, what)

    protected fun status(section: SectionId): String =
        Words.status(flow.state, flow.title(section).takeIf { flow.recording && flow.run?.section == section })

    protected fun lines(all: List<Line>) = all.map { Para(it.text, if (it.red) Style.RED else Style.WARN) }

    protected fun said(all: List<Said>) = all.map { Para(it.text, if (it.warn) Style.WARN else if (it.strong) Style.STRONG else Style.BODY) }

    /** What is said on every screen of a run. */
    protected fun warnings(): List<Para> =
        lines(flow.troubles(home = false)) +
            listOfNotNull(Para(Words.NO_ANSWER, Style.WARN).takeIf { flow.noAnswer }) +
            listOfNotNull(Para(Words.KEEP_OPEN, Style.WARN).takeIf { flow.recording && flow.run?.noService == true })

    private fun notice(): PageView.Notice? {
        if (!flow.held || !notices) return null
        if (!flow.noticeButtons) return PageView.Notice(Words.HELD, emptyList())
        val tests = flow.tests
        return when {
            tests.asksCycled -> PageView.Notice(
                Words.CYCLED, listOf(btn("YES") { tests.cycled(true) }, btn("NO") { tests.cycled(false) }),
            )
            flow.state?.lockedOut == true ->
                PageView.Notice(if (tests.stuck) Words.STUCK else Words.HELD, listOf(btn("I SWITCHED THE CAR OFF AND ON") { tests.askCycled() }))
            else -> PageView.Notice(Words.HELD, emptyList())
        }
    }

    /** Beside the sentence that the speed from GPS may not be used. What Android answers is seen in that sentence alone. */
    protected fun allow(): List<Btn> =
        listOf(btn("ALLOW") { host.ask(MainActivity.LOCATION) }).filter { flow.gps.state == SpeedState.NOT_ALLOWED }

    /** Whether the screen does not say itself that a press may be held. */
    protected open val notices: Boolean get() = true
}
