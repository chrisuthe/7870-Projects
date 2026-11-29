package com.chrisuthe.carsurvey.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import com.chrisuthe.carsurvey.flow.Finger

/** Draws a [Page]. As long as only its texts change, the views stay, and with them what is typed and scrolled. */
internal class PageView(
    context: Context,
    private val drafts: MutableMap<String, String>,
    private val onTitleHeld: (() -> Unit)?,
    private val taps: Taps,
) : LinearLayout(context) {
    interface Taps {
        /** What the page was made for. */
        val drawn: Any

        /** Whether there is, or was in this gesture, more than one contact on the window. */
        val manyContacts: Boolean

        /** A tap on what was on the screen when [drawn] was [seen], if it is [still] what it was. */
        fun tapped(label: String, seen: Any, still: () -> Boolean, what: () -> Unit)

        /** The same, of a finger on the button [name]. */
        fun pressed(name: String, label: String, seen: Any, still: () -> Boolean, what: () -> Unit)

        /** A finger on a button, that does not count. */
        fun notTaken(name: String, why: Finger.No, seen: Any)
    }

    private var shape: Shape? = null
    private var page: Page? = null
    private var notice: Notice? = null
    private var builtMs = 0L
    private var built = false
    private var hiddenUntilMs = 0L
    private lateinit var title: TextView
    private val paras = ArrayList<TextView>()
    private var parasOf: List<Style> = emptyList()
    private lateinit var texts: LinearLayout

    /** The buttons of the page, with what each of them is now and how it looks. */
    private class Shown(val view: TextView, val now: () -> Btn?, var look: Look)

    private val buttons = ArrayList<Shown>()
    private val rows = ArrayList<View>()
    private val ticks = ArrayList<CheckBox>()
    private var scroll: ScrollView? = null

    /** Moves on whenever the buttons are others, or were hidden. */
    private var generation = 0
    private var status: TextView? = null
    private val unhide = Runnable { hideOrShow() }
    private val main = Handler(Looper.getMainLooper())

    /** Said on every screen. */
    class Notice(val text: String, val buttons: List<Btn>)

    init {
        orientation = VERTICAL
        fitsSystemWindows = true
        setBackgroundColor(BACK)
    }

    fun show(p: Page, n: Notice?) {
        val last = page
        page = p
        keepScreenOn = p.stayOn
        notice = n
        val now = Shape.of(p, n?.let { it.text to it.buttons.map { b -> b.label } })
        val before = shape
        if (now != before) {
            shape = now
            val y = if (before != null && now.labels == before.labels) scroll?.scrollY else null
            build(p, n)
            if (y != null && y > 0) scroll?.let { s -> s.post { s.scrollTo(0, y) } }
            val other = before != null && now.labels != before.labels
            val asks = before != null && now.notice?.second.orEmpty() != before.notice?.second.orEmpty()
            if ((p.slow && other) || asks) hide() else hideOrShow()
        } else if (p.movesButtons(last)) {
            builtMs = SystemClock.elapsedRealtime()
        }
        set(title, p.title)
        fillTexts(p)
        for (b in buttons) b.now()?.takeIf { it.look != b.look }?.let { b.look = it.look; b.view.paint(it.look) }
        p.body.forEachIndexed { i, para -> set(paras[i], para.text) }
        p.ticks.forEachIndexed { i, t ->
            set(ticks[i], t.label)
            ticks[i].isChecked = t.on
            ticks[i].isEnabled = t.enabled
        }
        status?.let { set(it, p.status.orEmpty()) }
    }

    /** The app comes back to the screen. */
    fun cameBack() {
        if (page?.slow == true) hide()
    }

    /** The screen is a new one. */
    fun fresh() {
        builtMs = SystemClock.elapsedRealtime()
        if (page?.slow == true) hide()
    }

    private fun hide() {
        generation++
        hiddenUntilMs = SystemClock.elapsedRealtime() + HIDDEN_MS
        hideOrShow()
    }

    private fun hideOrShow() {
        val left = hiddenUntilMs - SystemClock.elapsedRealtime()
        for (r in rows) r.visibility = if (left > 0) INVISIBLE else VISIBLE
        removeCallbacks(unhide)
        if (left > 0) postDelayed(unhide, left)
    }

    private fun set(v: TextView, text: String) {
        if (v.text.toString() != text) v.text = text
    }

    private fun build(p: Page, n: Notice?) {
        generation++ // First: a button that is taken away from under a finger is told so meanwhile.
        removeAllViews()
        rows.clear()
        buttons.clear()
        ticks.clear()
        status = null
        if (built) builtMs = SystemClock.elapsedRealtime()
        built = true

        if (n != null) {
            val box = LinearLayout(context).apply {
                orientation = VERTICAL
                setBackgroundColor(WARN_BACK)
                setPadding(dp(16), dp(8), dp(16), dp(8))
            }
            box.addView(text(20f, Color.WHITE).apply { text = n.text })
            n.buttons.forEachIndexed { i, b -> box.addView(button(b) { notice?.buttons?.getOrNull(i) }.also(rows::add), wide().apply { topMargin = dp(8) }) }
            addView(box, wide())
        }
        title = text(26f, Color.WHITE).apply {
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(12), dp(16), dp(4))
            onTitleHeld?.let { held ->
                setOnLongClickListener {
                    held()
                    true
                }
            }
        }
        addView(title, wide())

        val inner = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), 0, dp(16), dp(4))
        }
        texts = LinearLayout(context).apply { orientation = VERTICAL }
        paras.clear()
        parasOf = emptyList()
        inner.addView(texts, wide())
        fillTexts(p)
        for (f in p.fields) addField(inner, f)
        p.ticks.indices.forEach { i ->
            val box = CheckBox(context).apply {
                textSize = 20f
                setTextColor(Color.WHITE)
                buttonTintList = ColorStateList.valueOf(ACCENT)
                minHeight = dp(BUTTON)
                setPadding(dp(8), dp(8), 0, dp(8))
                // Only what is in force is shown: the tap changes nothing by itself.
                setOnClickListener {
                    val t = page?.ticks?.getOrNull(i) ?: return@setOnClickListener
                    isChecked = t.on
                    if (ready()) taps.tapped(t.label, taps.drawn, { page?.ticks?.getOrNull(i)?.let { it.enabled && it.label == t.label } == true }) { t.onTap() }
                }
            }
            ticks += box
        }
        if (p.shortTicks) {
            ticks.chunked(inRow()).forEach { some ->
                val row = LinearLayout(context)
                for (box in some) row.addView(box, LayoutParams(0, MATCH_PARENT, 1f))
                inner.addView(row, wide())
            }
        } else {
            for (box in ticks) inner.addView(box, wide())
        }
        inner.addView(Space(context), LayoutParams(MATCH_PARENT, 0, 1f))
        addButtons(inner, p.list) { page?.list.orEmpty() }
        // Under a keyboard there would be no room left for the field.
        val othersScroll = p.fields.isNotEmpty()
        if (othersScroll) addButtons(inner, p.others) { page?.others.orEmpty() }
        val scroll = ScrollView(context).also { scroll = it }.apply {
            isFillViewport = true
            isScrollbarFadingEnabled = false
            addView(inner, wide())
        }
        addView(scroll, LayoutParams(MATCH_PARENT, 0, 1f))

        val foot = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(4))
        }
        // A button that is half scrolled away must not be close to one of these.
        if (p.primary.isNotEmpty() || p.others.isNotEmpty()) addView(line(), LayoutParams(MATCH_PARENT, dp(1)))
        addButtons(foot, p.primary) { page?.primary.orEmpty() }
        if (!othersScroll) addButtons(foot, p.others) { page?.others.orEmpty() }
        addView(foot, wide())
        if (p.status != null) {
            addView(line(), LayoutParams(MATCH_PARENT, dp(1)))
            status = text(18f, SOFT).apply { setPadding(dp(16), dp(4), dp(16), dp(4)) }
            addView(status, wide())
        }
    }

    /** The lines of text have a place of their own, so that they can change without the buttons. */
    private fun fillTexts(p: Page) {
        val styles = p.body.map { it.style }
        if (styles == parasOf) return
        parasOf = styles
        texts.removeAllViews()
        paras.clear()
        for (style in styles) texts.addView(para(style).also(paras::add), wide())
    }

    private fun para(style: Style) = when (style) {
        Style.BODY -> text(20f, SOFT)
        Style.STRONG -> text(24f, Color.WHITE).apply { typeface = Typeface.DEFAULT_BOLD }
        Style.WARN -> text(20f, WARN).apply { typeface = Typeface.DEFAULT_BOLD }
        Style.RED -> text(20f, RED).apply { typeface = Typeface.DEFAULT_BOLD }
    }.apply { setPadding(0, dp(6), 0, dp(6)) }

    private fun addField(to: LinearLayout, f: Field) {
        to.addView(text(18f, SOFT).apply { text = f.label }, wide())
        val edit = EditText(context).apply {
            textSize = 20f
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                if (f.big) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
            minimumHeight = dp(BUTTON) // Being one line takes its own minimum height away.
            filters = arrayOf(InputFilter.LengthFilter(if (f.big) BIG_MAX else TYPED_MAX))
            background = box(FIELD)
            setPadding(dp(16), 0, dp(16), 0)
            if (f.big) {
                minLines = BIG_LINES
                gravity = Gravity.TOP
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            contentDescription = f.label
            setText(drafts[f.key].orEmpty())
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) { drafts[f.key] = s.toString() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            })
        }
        to.addView(edit, wide().apply { setMargins(0, dp(4), 0, dp(8)) })
    }

    /**
     * Two in a row; the one that is left over has a row of its own. On a low, wide screen up to four, as otherwise
     * there would be no room for what is asked.
     */
    private fun addButtons(to: LinearLayout, buttons: List<Btn>, now: () -> List<Btn>) {
        buttons.indices.chunked(inRow()).forEach { some ->
            val row = LinearLayout(context)
            for (i in some) row.addView(button(buttons[i]) { now().getOrNull(i) }, LayoutParams(0, MATCH_PARENT, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            to.addView(row, wide())
            rows += row
        }
    }

    private fun inRow() = resources.configuration.let { if (it.screenHeightDp < LOW && it.screenWidthDp >= WIDE) 4 else 2 }

    private fun button(b: Btn, now: () -> Btn?): TextView {
        fun still() = b.isStill(now(), page?.steady == true)
        if (b.finger != null) return fingerButton(b, b.finger, ::still) { now()?.action?.invoke() }
        return Button(context).apply {
            dress(b)
            setOnClickListener { if (ready() && still()) taps.tapped(b.label, taps.drawn, ::still) { now()?.action?.invoke() } }
            buttons += Shown(this, now, b.look)
        }
    }

    private fun fingerButton(b: Btn, name: String, still: () -> Boolean, what: () -> Unit) = FingerButton(
        context,
        ready = { ready() && SystemClock.elapsedRealtime() >= hiddenUntilMs },
        many = { taps.manyContacts },
        seen = { Seen(taps.drawn, generation) },
        // Both of these later: while a touch is being handed down, no view may be taken away.
        onEnd = { end, at ->
            at as Seen
            main.post { when {
                at.generation != generation || !still() -> taps.notTaken(name, Finger.No.PAGE_CHANGED, at.drawn)
                end is Finger.End.Refused -> taps.notTaken(name, end.why, at.drawn)
                else -> taps.pressed(name, b.label, at.drawn, still, what)
            } }
        },
        onLost = { at -> main.post { if (changedSince(at as Seen)) taps.notTaken(name, Finger.No.PAGE_CHANGED, at.drawn) } },
    ).apply { dress(b) }

    /** What was on the screen when a finger came down. */
    private class Seen(val drawn: Any, val generation: Int)

    /** Android also takes a finger away where the page is the same. */
    private fun changedSince(s: Seen) = s.generation != generation || !isAttachedToWindow || taps.drawn != s.drawn

    private fun TextView.dress(b: Btn) {
        text = b.label
        textSize = 20f
        isAllCaps = false
        minHeight = dp(BUTTON)
        minimumHeight = dp(BUTTON)
        gravity = Gravity.CENTER
        stateListAnimator = null
        setPadding(dp(12), dp(8), dp(12), dp(8))
        paint(b.look)
    }

    private fun TextView.paint(look: Look) {
        val (back, fore) = when (look) {
            Look.PRIMARY -> ACCENT to Color.BLACK
            Look.PLAIN -> PLAIN to Color.WHITE
            Look.GREY -> GREY to GREY_TEXT
        }
        typeface = if (look == Look.PRIMARY) Typeface.DEFAULT_BOLD else Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(fore)
        background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), box(back), null)
    }

    /** A second tap on what was there before must not land on what is there now. */
    private fun ready() = SystemClock.elapsedRealtime() - builtMs >= SETTLE_MS

    private fun text(sp: Float, color: Int) = TextView(context).apply {
        textSize = sp
        setTextColor(color)
    }

    private fun box(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(10).toFloat()
    }

    private fun line() = View(context).apply { setBackgroundColor(LINE) }
    private fun wide() = LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()

    private companion object {
        const val BUTTON = 72
        const val LOW = 640
        const val WIDE = 900
        const val SETTLE_MS = 400L
        const val HIDDEN_MS = 1_000L
        const val TYPED_MAX = 200
        const val BIG_MAX = 4_000
        const val BIG_LINES = 6
        val BACK = Color.rgb(8, 12, 16)
        val SOFT = Color.rgb(222, 230, 238)
        val ACCENT = Color.rgb(255, 196, 0)
        val PLAIN = Color.rgb(48, 62, 78)
        val GREY = Color.rgb(24, 31, 39)
        val GREY_TEXT = Color.rgb(150, 164, 178)
        val FIELD = Color.rgb(34, 44, 56)
        val LINE = Color.rgb(90, 104, 120)
        val WARN = Color.rgb(255, 213, 79)
        val RED = Color.rgb(255, 120, 110)
        val WARN_BACK = Color.rgb(140, 40, 0)
    }
}
