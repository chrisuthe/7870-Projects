package com.chrisuthe.carsurvey.ui

internal enum class Look { PRIMARY, PLAIN, GREY }

internal class Btn(val label: String, val look: Look = Look.PLAIN, val action: () -> Unit)

internal enum class Style { BODY, STRONG, WARN }

internal data class Para(val text: String, val style: Style = Style.BODY)

/** A field to type into. What is typed is kept in the drafts under [key]. */
internal data class Field(val key: String, val label: String)

/** [on] is what is in force; a tap on it only asks for a change. */
internal class Tick(val label: String, val on: Boolean, val enabled: Boolean, val onTap: () -> Unit)

/**
 * One screen: a title, short text, the fields and buttons that scroll with it, and the [primary] buttons, which are
 * always in view. [status] is the line at the bottom.
 */
internal class Page(
    val title: String,
    val body: List<Para>,
    val fields: List<Field> = emptyList(),
    val tick: Tick? = null,
    val buttons: List<Btn> = emptyList(),
    val primary: List<Btn> = emptyList(),
    val status: String? = null,
    val onTitleHeld: (() -> Unit)? = null,
)
