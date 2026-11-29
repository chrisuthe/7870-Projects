package com.chrisuthe.carsurvey.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** When a page is built anew, after which no tap counts for a moment. */
class ShapeTest {
    private fun b(label: String, look: Look = Look.PLAIN) = Btn(label, look) {}

    private fun page(
        steady: Boolean, next: Look = Look.GREY, quieter: Look = Look.GREY, problem: Boolean = false, fields: Int = 0, ticks: Int = 2,
        last: String = "HOME", text: String = "Level 1 of 5",
    ) = Shape.of(
        Page(
            "t", listOfNotNull(Para("q", Style.STRONG), Para("no sound", Style.WARN).takeIf { problem }, Para(text)),
            fields = List(fields) { Field("f$it", "l") }, ticks = List(ticks) { Tick("$it", false, true) {} },
            primary = listOf(b("QUIETER", quieter), b("PLAY", Look.PRIMARY), b("NEXT", next)), others = listOf(b("SKIP"), b(last)),
            status = "s", steady = steady,
        ),
        null,
    )

    @Test fun `on a steady page neither a look nor a line of text builds it anew`() {
        val before = page(steady = true)
        assertEquals("NEXT, once something is ticked", before, page(steady = true, next = Look.PRIMARY))
        assertEquals("QUIETER, after LOUDER", before, page(steady = true, quieter = Look.PLAIN))
        assertEquals("a problem line", before, page(steady = true, problem = true))
        assertEquals(before, page(steady = true, problem = true, next = Look.PRIMARY, quieter = Look.PLAIN, text = "Level 2 of 5. Playing..."))
    }

    @Test fun `but another button, tick or field does, also there`() {
        val before = page(steady = true)
        assertNotEquals("another button in its place", before, page(steady = true, last = "STOP"))
        assertNotEquals(before, page(steady = true, ticks = 3))
        assertNotEquals(before, page(steady = true, fields = 1))
        val page = Page("t", emptyList(), primary = listOf(b("A")), steady = true)
        assertNotEquals("a notice", Shape.of(page, null), Shape.of(page, "text" to listOf("YES")))
        assertNotEquals("a page that is not steady", before, page(steady = false))
    }

    @Test fun `on every other page both still do`() {
        val before = page(steady = false)
        assertNotEquals(before, page(steady = false, next = Look.PRIMARY))
        assertNotEquals(before, page(steady = false, problem = true))
        assertEquals("not a text alone", before, page(steady = false, text = "other"))
    }

    @Test fun `with a field, lines that change move the buttons below them, and nothing else does`() {
        fun page(vararg lines: String, fields: Int = 1, next: Look = Look.GREY, tick: Boolean = false) = Page(
            "t", lines.map { Para(it) }, fields = List(fields) { Field("f$it", "l") }, ticks = listOf(Tick("a", tick, true) {}),
            primary = listOf(b("NEXT", next)), others = listOf(b("SKIP"), b("BACK")), steady = true,
        )
        val before = page("q")
        assertEquals("a line that appears", true, page("warning", "q").movesButtons(before))
        assertEquals("one that goes", true, before.movesButtons(page("warning", "q")))
        assertEquals("another text, which may be longer", true, page("q, and more").movesButtons(before))
        assertEquals("nothing", false, page("q").movesButtons(before))
        assertEquals("NEXT is live, something is ticked", false, page("q", next = Look.PRIMARY, tick = true).movesButtons(before))
        assertEquals("no field: the buttons are in the foot", false, page("warning", "q", fields = 0).movesButtons(page("q", fields = 0)))
        assertEquals("the first page", false, before.movesButtons(null))
    }

    @Test fun `a button of a steady page is still itself in another look, elsewhere it is not`() {
        val grey = b("NEXT", Look.GREY)
        val live = b("NEXT", Look.PRIMARY)
        assertEquals(true, grey.isStill(live, steady = true))
        assertEquals(false, grey.isStill(live, steady = false))
        for (steady in listOf(true, false)) {
            assertEquals(true, grey.isStill(b("NEXT", Look.GREY), steady))
            assertEquals("another label", false, grey.isStill(b("STOP", Look.GREY), steady))
            assertEquals("one that only a finger can use", false, grey.isStill(Btn("NEXT", Look.GREY, "SEND") {}, steady))
            assertEquals("gone", false, grey.isStill(null, steady))
        }
    }
}
