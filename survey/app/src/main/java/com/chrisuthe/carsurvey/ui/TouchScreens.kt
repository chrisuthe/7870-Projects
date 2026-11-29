package com.chrisuthe.carsurvey.ui

import android.os.SystemClock
import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.core.Answer
import com.chrisuthe.carsurvey.flow.Place
import com.chrisuthe.carsurvey.flow.TestPage
import com.chrisuthe.carsurvey.flow.TouchFlow
import com.chrisuthe.carsurvey.flow.Words
import com.chrisuthe.carsurvey.flow.secondsLeft

/** The pages of one touch test. Which one is shown, and what its buttons do, is decided by [TouchFlow]. */
internal class TouchScreen(host: MainActivity, private val place: Place.AtStep) : RunScreen(host, place.section) {
    private val tests get() = flow.tests
    private val home get() = btn("HOME") { flow.home() }
    private val back get() = btn("BACK") { flow.back() }
    private val next get() = primary("NEXT") { tests.next() }

    /** It holds the place where SEND was, so that nothing else moves to where a finger is. */
    private val watching get() = btn("WATCHING", Look.GREY) {}

    /** The only two buttons that press something in the car. */
    private val undo get() = listOfNotNull(finger("UNDO", "UNDO", Look.PLAIN) { tests.takeBack() }.takeIf { tests.undoOffered })
    private val send get() = finger("SEND ONE PRESS", "SEND", Look.PRIMARY) { tests.send() }

    override val notices: Boolean get() = tests.page != TestPage.LOCKOUT

    override fun first(): Page? = if (tests.page == TestPage.LOCKOUT) lockout() else null

    override fun running(): Page = when (tests.page) {
        TestPage.LOCKOUT -> lockout()
        TestPage.INTRO -> page(
            "Touch tests", listOf(primary("CONTINUE") { tests.begin() }), listOf(btn("SKIP ALL TESTS") { tests.skipAll() }, back, home),
        )
        TestPage.WAITING -> page(numbered, emptyList(), listOf(back, home))
        TestPage.CONFIRM -> confirm()
        TestPage.TEST -> page(
            numbered, listOf(send),
            listOf(if (tests.keptAnswers) btn("NEXT") { tests.next() } else btn("SKIP") { tests.skip() }, back, home),
        )
        TestPage.PRESSING, TestPage.UNDOING, TestPage.OTHER_PRESS -> page(numbered, listOf(watching), listOf(home))
        TestPage.WATCHING, TestPage.UNDO_WATCHING -> page(numbered, listOf(watching), listOf(home), listOf(countdown()))
        TestPage.ASKING -> page(
            numbered,
            listOf(
                primary("YES") { tests.answer(Answer.YES) }, primary("NO") { tests.answer(Answer.NO) },
                primary("NOT SURE") { tests.answer(Answer.NOT_SURE) },
            ),
            undo + home,
        )
        TestPage.CUT -> page(numbered, listOf(primary("CONTINUE") { tests.again() }), listOf(home))
        TestPage.OFFER_STOP -> page(
            numbered, listOf(primary("STOP THE TESTS") { tests.stopTests() }, primary("GO ON") { tests.goOn() }), listOf(home),
        )
        TestPage.STOP -> page("The tests end here", listOf(next), undo + home)
        TestPage.UNDONE -> page(numbered, listOf(next), listOf(home))
        TestPage.RECORDED -> page(
            numbered, listOf(next), undo + btn("PRESS IT ONCE MORE") { tests.again() } + home,
        )
        TestPage.DONE_BEFORE -> page(
            numbered,
            listOfNotNull(next, btn("DO IT AGAIN") { tests.again() }.takeIf { !tests.stopped(section) }),
            listOf(back, home),
            savedLines(flow.saved(section, place.step.id)).drop(1),
        )
        null -> page(numbered, emptyList(), listOf(home))
    }

    private val numbered: String
        get() = tests.testsOf(section).let { "Touch test ${it.indexOf(place.step) + 1} of ${it.size}" }

    private fun said(): List<Para> =
        tests.text().map { Para(it.text, if (it.warn) Style.WARN else if (it.strong) Style.STRONG else Style.BODY) }

    private fun page(title: String, primary: List<Btn>, others: List<Btn>, more: List<Para> = emptyList()) = Page(
        title, warnings() + said() + more, primary = primary, others = others, status = status(section), slow = true,
    )

    private fun countdown() = Para(
        "Watching... " + secondsLeft((tests.visit?.sinceMs ?: 0) + TouchFlow.WATCH_MS, SystemClock.elapsedRealtime()), Style.STRONG,
    )

    private fun confirm() = Page(
        "Before a press",
        warnings() + said(),
        ticks = tests.confirms.map { c -> Tick(Words.confirm(c), tests.ticked(c), true) { tests.tick(c) } },
        primary = listOf(if (tests.allTicked) primary("CONTINUE") { tests.confirm() } else btn("CONTINUE", Look.GREY) {}),
        others = listOfNotNull(
            btn("SKIP ALL TESTS") { tests.skipAll() }.takeIf { tests.visit?.needsConfirm != true }, back, home,
        ),
        status = status(section),
        slow = true,
    )

    private fun lockout() = Page(
        "A button may be held",
        warnings() + said(),
        primary = when {
            tests.asksCycled -> listOf(primary("YES") { tests.cycled(true) }, btn("NO") { tests.cycled(false) })
            flow.state?.lockedOut == true -> listOf(primary("I SWITCHED THE CAR OFF AND ON") { tests.askCycled() })
            else -> emptyList()
        },
        others = listOf(home),
        status = status(section),
        slow = true,
    )
}
