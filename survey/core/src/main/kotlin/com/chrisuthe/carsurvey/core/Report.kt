package com.chrisuthe.carsurvey.core

data class VendorApk(val pkg: String, val version: String, val sha256: String)

data class DeviceFacts(
    val build: String,
    val display: String,
    val mcu: String?,
    val boxVersion: String?,
    val ids: List<Int>,
    val vendor: List<VendorApk>,
)

/**
 * The readable summary at the front of the file the tester sends back. Plain text, "\n" line ends, no tabs, no
 * line over [WIDTH] characters. Everything typed by the tester is shown as text only. Each section is built
 * inside its own boundary, so one that fails says so and the rest is still written.
 */
object Report {
    private const val WIDTH = 100
    private const val TITLE_MAX = 80

    fun text(progress: Progress, survey: Survey, device: DeviceFacts, problems: List<String>): String =
        try {
            build(progress, survey, device, problems)
        } catch (t: Throwable) {
            "== Car Survey report ==\n${failed(t)}\n"
        }

    private fun failed(t: Throwable) = "(this part could not be written: ${t.javaClass.simpleName})"

    private fun build(progress: Progress, survey: Survey, device: DeviceFacts, problems: List<String>): String {
        val out = StringBuilder()
        fun part(title: String, body: Doc.() -> Unit) {
            var doc = Doc()
            try { doc.body() } catch (t: Throwable) { doc = Doc(); doc.line(failed(t)) }
            if (out.isNotEmpty()) out.append('\n')
            out.append("== ").append(heading(title)).append(" ==\n").append(doc.text())
        }
        fun hasOutcome(s: SectionId) = try { progress.recorded(s).isNotEmpty() } catch (t: Throwable) { true }

        // the survey's sections, then any that Progress holds and the survey does not list
        val known = runCatching { survey.sections() }
        val extra = runCatching { progress.recordedSections() }
        val listed = (known.getOrDefault(emptyList()) + extra.getOrDefault(emptyList())).distinct()

        part("Car Survey report") { intro(progress, survey, device) }
        part("Unit") { unit(device) }
        part("CAN settings") { canSettings(progress, survey, device, listed, ::hasOutcome) }
        (known.exceptionOrNull() ?: extra.exceptionOrNull())?.let { e -> part("Runs") { throw e } }
        for (s in listed.filter { it.isRun() && hasOutcome(it) }) {
            part(runCatching { survey.title(s) }.getOrDefault(s.value)) { run(progress, survey, s) }
        }
        for (s in listed.filter { !it.isRun() && hasOutcome(it) }) {
            part(runCatching { survey.title(s) }.getOrDefault(s.value)) {
                for (id in progress.recorded(s)) stepBlock(progress, s, id, labelOf(survey, s, id))
            }
        }
        part("Problems") {
            if (problems.isEmpty()) line("none") else problems.forEach { line(it) }
        }
        part("Left out for privacy") {
            line(
                "The report holds no phone or media text (calls, numbers, titles), no Bluetooth devices, no " +
                    "contacts, no location (only the speed is used), no serial numbers, no names of other apps " +
                    "unless the tester ticked them, and no raw data of unknown boxes unless the tester ticked it.",
                hang = 0,
            )
        }
        return out.toString()
    }

    private fun SectionId.isRun() = value.startsWith("run:")

    private fun unknown(progress: Progress) = if (progress.originalLost) "lost" else "not seen"

    private fun idText(id: Int): String {
        val name = Profiles.forId(id)?.let { " [${it.name}]" } ?: ""
        return "$id (base ${id and 0xFFFF}, type ${id ushr 16})$name"
    }

    private fun Doc.intro(progress: Progress, survey: Survey, device: DeviceFacts) {
        try { warning(progress, survey, device) } catch (t: Throwable) { line(failed(t)) }
        line(
            "This report was written by the Car Survey app on the tester's unit. It lists the unit, the CAN " +
                "settings the box reported, which physical buttons changed which signals, what the touch " +
                "buttons did to the car, and what the tester answered, so that it can be compared with ours.",
            hang = 0,
        )
    }

    /**
     * Whether the original CAN setting is back now. The id now is the last the box reported; when it is not
     * known the runs say, by what the tester restored. Needs nothing from the survey's own section list.
     */
    private fun Doc.warning(progress: Progress, survey: Survey, device: DeviceFacts) {
        val orig = progress.originalId
        val now = device.ids.lastOrNull()
        val runs = (runCatching { survey.sections() }.getOrDefault(emptyList()) + SectionId.CURRENT + progress.recordedSections())
            .distinct().filter { it.isRun() }
        val mayNot = "WARNING: the original CAN setting may not have been put back."
        val head: String
        if (orig == null) {
            if (!progress.originalLost && runs.none { progress.idsSeen(it).isNotEmpty() }) return
            head = mayNot
        } else if (now != null) {
            if (now == orig) return
            head = "WARNING: the CAN setting is not the original one."
        } else {
            val relevant = runs.filter {
                (it != SectionId.CURRENT && progress.recorded(it).isNotEmpty()) || progress.idsSeen(it).any { id -> id != orig }
            }
            val states = relevant.map { progress.restored(it) }
            if (states.all { it == Restored.VERIFIED }) return // also when there is nothing to warn about
            head = if (states.all { it != null }) {
                "WARNING: the tester says the original CAN setting was put back, the app could not check."
            } else mayNot
        }
        line(head)
        line("Original id: " + (orig?.let { idText(it) } ?: unknown(progress)))
        if (orig != null && now != null) line("Current id: " + idText(now))
        line("")
    }

    private fun Doc.unit(device: DeviceFacts) {
        line("Build: ${device.build}")
        line("Display: ${device.display}")
        line("MCU: ${device.mcu ?: "not reported"}")
        line("Box version: ${device.boxVersion ?: "not reported"}")
        if (device.vendor.isEmpty()) {
            line("Vendor software: none reported")
            return
        }
        line("Vendor software:")
        for (v in device.vendor) {
            val verdict = when (VendorHashes.same(v.pkg, v.sha256)) {
                true -> "same as ours"
                false -> "DIFFERENT from ours"
                null -> "we hold no copy"
            }
            line("${v.pkg}: version ${v.version}, sha256 ${v.sha256.take(12).lowercase()}, $verdict", 2)
        }
    }

    private fun Doc.canSettings(
        progress: Progress, survey: Survey, device: DeviceFacts, sections: List<SectionId>, hasOutcome: (SectionId) -> Boolean,
    ) {
        line("Original: " + (progress.originalId?.let { idText(it) } ?: unknown(progress)))
        if (device.ids.isNotEmpty()) line("Reported by the box now: " + device.ids.joinToString(", ") { idText(it) })
        val raw = progress.rawIncluded
        for (s in sections.filter { it.isRun() }) {
            val ids = progress.idsSeen(s)
            if (ids.isEmpty() && !hasOutcome(s)) continue
            line(survey.title(s) + ":")
            if (ids.isEmpty()) line("ids seen: none", 2) else {
                line("ids seen:", 2)
                ids.forEach { line(idText(it), 4) }
            }
            line("full raw data: " + if (s in raw) "included" else "not included", 2)
        }
        val notDone = sections.filter { !hasOutcome(it) }
        if (notDone.isNotEmpty()) {
            line("")
            line("Not done: " + notDone.joinToString(", ") { survey.title(it) })
        }
    }

    private fun labelOf(survey: Survey, s: SectionId, id: String) =
        survey.steps(s, null).firstOrNull { it.id == id }?.label ?: id

    private fun Doc.run(progress: Progress, survey: Survey, s: SectionId) {
        val known = survey.steps(s, null)
        val tests = progress.idsSeen(s).mapNotNull { Profiles.forId(it) }.distinct()
            .flatMap { it.touches }.distinctBy { it.key }.map { Step.Touch(it) }
        val shown = (known + tests).map { it.id }.toSet()
        val buttons = known.filterIsInstance<Step.PhysicalButton>()
        val rest = known.filter { it !is Step.PhysicalButton } // snapshot, units, climate and body steps
        fun has(id: String) = progress.outcome(s, id) != null

        val rows = buttons.filter { has(it.id) }
        if (rows.isNotEmpty()) {
            line("Physical buttons:")
            val width = rows.maxOf { it.label.length }
            for (b in rows) {
                val a = progress.answers(s, b.id)
                val outcome = progress.outcome(s, b.id)!!
                val cell = if (outcome != Outcome.DONE) outcomeText(outcome) else
                    "codes changed: ${a[AnswerKeys.CHANGED] ?: "-"}  display followed: ${a[AnswerKeys.FOLLOWED] ?: "-"}"
                line(b.label.padEnd(width) + "  " + cell, 2)
                rest(a, if (outcome == Outcome.DONE) setOf(AnswerKeys.CHANGED, AnswerKeys.FOLLOWED) else emptySet())
            }
        }
        val others = rest.filter { has(it.id) }.map { it.id to it.label } +
            progress.recorded(s).filter { it !in shown }.map { it to it }
        if (others.isNotEmpty()) {
            line("Steps:")
            others.forEach { (id, label) -> stepBlock(progress, s, id, label) }
        }
        val touches = tests.filter { has(it.id) }
        if (touches.isNotEmpty()) {
            line("Touch tests:")
            touches.forEach { touchLine(progress, s, it) }
        }
    }

    private fun Doc.stepBlock(progress: Progress, s: SectionId, id: String, label: String) {
        line("${label}: ${outcomeText(progress.outcome(s, id)!!)}", 2)
        for ((k, v) in progress.answers(s, id).entries.sortedBy { it.key }) line("${k}: ${v}", 4)
    }

    /** The answers a row or line did not show, as "key: value" lines in key order. */
    private fun Doc.rest(answers: Map<String, String>, shown: Set<String>) {
        for ((k, v) in answers.entries.sortedBy { it.key }) if (k !in shown) line("$k: $v", 4)
    }

    private val TOUCH_KEYS = setOf(
        AnswerKeys.SENT, AnswerKeys.MOVED, AnswerKeys.ANSWER, AnswerKeys.BEFORE, AnswerKeys.AFTER,
        AnswerKeys.STOP, AnswerKeys.UNDO, AnswerKeys.UNDO_MOVED, AnswerKeys.SEND_FAILED, AnswerKeys.UNDO_MAYBE,
    )

    private fun Doc.touchLine(progress: Progress, s: SectionId, step: Step.Touch) {
        val a = progress.answers(s, step.id)
        val sent = a[AnswerKeys.SENT] == "true"
        val moved = a[AnswerKeys.MOVED]?.let { if (it == "true") true else if (it == "false") false else null }
        val answer = a[AnswerKeys.ANSWER]?.let { n -> Answer.entries.firstOrNull { it.name == n } }
        val failed = a[AnswerKeys.SEND_FAILED] == "true"
        val unseen = a[AnswerKeys.WHY].orEmpty().split(", ").any { it in Unseen.ALL }
        val verdict = when {
            !sent -> "NOT SENT"
            unseen || moved == null || answer == null || answer == Answer.NOT_SURE -> "UNSURE"
            moved && answer == Answer.YES -> "WORKED"
            moved -> "SIGNAL ONLY (signal moved, car did not)"
            answer == Answer.YES -> "CAR ONLY (car moved, no signal)"
            failed -> "UNSURE" // That it did nothing says nothing.
            else -> "NOTHING"
        }
        val parts = mutableListOf(step.label)
        if (!sent) {
            parts += outcomeText(progress.outcome(s, step.id)!!).let { if (it == "done") "not sent" else it }
        } else {
            parts += if (failed) "sent, error: may not have arrived" else if (unseen) "may have been sent" else "sent"
            parts += "${a[AnswerKeys.BEFORE] ?: "?"} > ${a[AnswerKeys.AFTER] ?: "?"}"
            parts += a[AnswerKeys.ANSWER]?.let { "answered $it" } ?: "no answer"
            parts += "stop ${a[AnswerKeys.STOP] ?: "none"}"
            parts += if (a[AnswerKeys.UNDO] == "true") {
                (if (a[AnswerKeys.UNDO_MAYBE] == "true") "undo may have been sent" else "undo sent") + when (a[AnswerKeys.UNDO_MOVED]) {
                    "true" -> ", signal moved"
                    "false" -> ", signal did not move"
                    else -> ""
                }
            } else "no undo"
        }
        line("$verdict: " + parts.joinToString(" | "), 2)
        rest(a, if (sent) TOUCH_KEYS else setOf(AnswerKeys.SENT))
    }

    private fun outcomeText(o: Outcome) = when (o) {
        Outcome.DONE -> "done"
        Outcome.SKIPPED -> "skipped"
        Outcome.NOT_FITTED -> "not fitted"
    }

    /**
     * Text from the tester or the unit as text only: control characters other than newline, the line and
     * paragraph separators, the bidi controls and unpaired surrogates become "?". Other characters stay.
     */
    private fun clean(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                sb.append(c).append(s[i + 1]); i += 2; continue
            }
            val bad = c.isSurrogate() ||
                (c != '\n' && c.category == CharCategory.CONTROL) ||
                c.category == CharCategory.LINE_SEPARATOR || c.category == CharCategory.PARAGRAPH_SEPARATOR ||
                c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'
            sb.append(if (bad) '?' else c)
            i++
        }
        return sb.toString()
    }

    /** A title on one line, cut short when it is long. */
    private fun heading(title: String): String {
        val one = clean(title).replace('\n', ' ')
        if (one.length <= TITLE_MAX) return one
        val cut = if (one[TITLE_MAX - 3].isHighSurrogate()) TITLE_MAX - 4 else TITLE_MAX - 3
        return one.substring(0, cut) + "..."
    }

    /** Lines of text, wrapped at [WIDTH]; a wrapped line or a line after a newline sits [hang] deeper than its first. */
    private class Doc {
        private val sb = StringBuilder()

        fun text() = sb.toString()

        fun line(text: String, indent: Int = 0, hang: Int = 2) {
            val cont = " ".repeat(indent + hang)
            var prefix = " ".repeat(indent)
            for (segment in clean(text).split('\n')) {
                var rest = segment
                while (prefix.length + rest.length > WIDTH) {
                    val room = WIDTH - prefix.length
                    val space = rest.lastIndexOf(' ', room)
                    val cut = if (space > 0) space else if (rest[room - 1].isHighSurrogate()) room - 1 else room
                    emit(prefix + rest.substring(0, cut))
                    rest = rest.substring(if (space > 0) cut + 1 else cut)
                    prefix = cont
                }
                emit(prefix + rest)
                prefix = cont
            }
        }

        private fun emit(s: String) { sb.append(s.trimEnd()).append('\n') }
    }
}
