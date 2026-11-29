package com.chrisuthe.carsurvey.ui

internal enum class Look { PRIMARY, PLAIN, GREY }

/** With [finger], which is its name in the record, only a finger on the screen can use it. */
internal class Btn(val label: String, val look: Look = Look.PLAIN, val finger: String? = null, val action: () -> Unit)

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
)
