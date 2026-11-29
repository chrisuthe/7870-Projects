package com.chrisuthe.carsurvey.ui

internal enum class Look { PRIMARY, PLAIN, GREY }

/** With [finger], which is its name in the record, only a finger on the screen can use it. */
internal class Btn(val label: String, val look: Look = Look.PLAIN, val finger: String? = null, val action: () -> Unit) {
    /** Whether [now], which is in its place, is this one. */
    fun isStill(now: Btn?, steady: Boolean): Boolean = now != null && now.label == label && (steady || now.look == look) && now.finger == finger
}

internal enum class Style { BODY, STRONG, WARN, RED }

internal data class Para(val text: String, val style: Style = Style.BODY)

/** A field to type into. What is typed is kept in the drafts under [key]. A [big] one has several lines. */
internal data class Field(val key: String, val label: String, val big: Boolean = false)

/** [on] is what is in force; a tap on it only asks for a change. */
internal class Tick(val label: String, val on: Boolean, val enabled: Boolean, val onTap: () -> Unit)

/**
 * One screen: a title, short text, fields and the [list] of buttons that scroll with it. Under them, always in
 * view, the [primary] buttons, and then the [others]. [status] is the line at the bottom. With [slow] there is no
 * button for a second whenever one of them is another one than before. With [shortTicks] the ticks are in rows, as
 * the buttons are. With [stayOn] the screen does not go off.
 * A [steady] page is not built anew for a line of text or the look of a button, so that no tap is lost by that.
 */
internal class Page(
    val title: String,
    val body: List<Para>,
    val fields: List<Field> = emptyList(),
    val ticks: List<Tick> = emptyList(),
    val list: List<Btn> = emptyList(),
    val primary: List<Btn> = emptyList(),
    val others: List<Btn> = emptyList(),
    val status: String? = null,
    val slow: Boolean = false,
    val shortTicks: Boolean = false,
    val stayOn: Boolean = false,
    val steady: Boolean = false,
) {
    /** Where there is a field the [others] scroll with the text, so that a line that comes or goes moves them. */
    fun movesButtons(before: Page?): Boolean = before != null && fields.isNotEmpty() && body != before.body
}

/** What a page is built of. As long as it is the same, its views stay. [notice] is its text and its buttons. */
internal data class Shape(
    val paras: List<Style>, val fields: List<Field>, val ticks: Int, val list: List<Pair<String, Look>>,
    val primary: List<Pair<String, Look>>, val others: List<Pair<String, Look>>,
    val notice: Pair<String, List<String>>?, val status: Boolean, val steady: Boolean,
) {
    val labels get() = (list + primary + others).map { it.first }

    companion object {
        fun of(p: Page, notice: Pair<String, List<String>>?): Shape {
            fun looks(b: List<Btn>) = b.map { it.label to if (p.steady) Look.PLAIN else it.look }
            val paras = if (p.steady) emptyList() else p.body.map { it.style }
            return Shape(paras, p.fields, p.ticks.size, looks(p.list), looks(p.primary), looks(p.others), notice, p.status != null, p.steady)
        }
    }
}
