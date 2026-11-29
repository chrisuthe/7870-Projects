package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Answer
import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Balance
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.LiveSignal
import com.chrisuthe.carsurvey.core.Refusal
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StopReason
import com.chrisuthe.carsurvey.core.Tone
import com.chrisuthe.carsurvey.core.TouchWatch
import com.chrisuthe.carsurvey.core.Trouble
import com.chrisuthe.carsurvey.core.Unseen
import com.chrisuthe.carsurvey.core.UsageLines

/** One thing that is wrong. [red] is for what makes a recording useless. */
internal data class Line(val text: String, val red: Boolean = false)

/** What the screens say where it is also recorded, or depends on something. */
internal object Words {
    private const val WHERE = "in your head unit's settings"

    const val BLUETOOTH = "Turn Bluetooth off on your phone first."
    const val KEEP_OPEN = "Keep this app open while recording. If you leave it, the recording may stop."
    const val STOPPED = "Recording has stopped."
    const val WAITING = "Waiting for the car…"
    const val NO_ANSWER = "The unit's own service does not answer. Restart the unit, or tap HOME and export what there is."
    const val STUCK = "That is noted, but the unit's own service has not come back from the last press. If this stays, restart the " +
        "unit itself, with its reset button or by taking its power away: switching the car off may only put it to sleep. " +
        "Nothing that was recorded is lost, and the app need not be uninstalled."
    const val NO_ENGINE = "The recording could not be started. Switch the head unit off and on, then try again."
    const val HELD =
        "A button press from before may not have been let go. Switch the car off and on."
    const val RAW_TICK = "Include full raw data for this setting; it could contain phone or media text"
    const val RAW_ON = "Full raw data: on — TAP TO TURN OFF"
    const val RAW =
        "This app does not know the messages of the CAN setting that is chosen $WHERE. Without the tick below it " +
            "records only their kind and size. With it, it records them whole, which tells us much more."
    const val INTERRUPTED = "The car's data was interrupted, so this one does not count."
    const val LEFT = "You left the app, so this one does not count."
    const val NOTHING_CHANGED = "No signal changed. That is fine."
    const val NOT_YET = "This part is not in this version yet."
    const val NO_NAMES = "Please don't include names or addresses."
    const val CAR_LOST = "The saved answers were damaged, so please say again which car this is."
    const val NAME_MISSING = "Type a name first, then tap again."
    const val FIND =
        "Usually: Settings > Car settings > CAN or Factory settings. Some units ask for a password; your seller can tell you. " +
            "If you can't find it, tap HOME: nothing is lost."
    const val PUT_BACK =
        "Choose the CAN setting $WHERE that you had before: the first one you wrote down or photographed. Then come back here."
    const val UNCHANGED = "It is still the one from when you tapped I'M CHANGING IT NOW."
    const val NOT_WRITTEN = "The recording is not being saved. Storage may be full or broken."
    const val DETAILS_LOST = "Storage is low: some details are not being saved."
    const val SOME_LOST = "Some of the recording was not saved."
    private const val KEEP_NOTE = "This is not the one you had at first. Keep your first note or photo; do not replace it."
    private val NOT_SURE = Option("NOT SURE", Answer.NOT_SURE.name)
    private val ALONE = setOf("NONE", NOT_SURE.value)
    private const val RECEPTION = "reception"
    private const val TAKE_TIME = "Take your time. Tap DONE when you are back."

    /** The line at the bottom of every screen of a run. */
    fun status(state: EngineState?, recording: String?): String = listOf(
        if (state?.connected == true) "Connected" else "Not connected",
        "CAN ${state?.id ?: "not known"}",
        if (recording != null) "Recording: $recording" else "Not recording",
    ).joinToString("  ")

    /** An id with its base and its type. */
    fun id(id: Int): String = "$id (${id and 0xFFFF} / ${id ushr 16})"

    fun setting(id: Int?): String =
        if (id == null) "The head unit has not said yet which CAN setting is chosen $WHERE."
        else "Now: CAN setting ${id(id)} $WHERE."

    /** What the start of a run says, without the Bluetooth line and [setting]. */
    fun start(view: StartView, kind: RunStart.Kind, title: String, hint: String, note: Note): List<String> {
        val change = when (view) {
            StartView.INTRO, StartView.INTRO_OR_READY -> "Then tap I'M CHANGING IT NOW, and choose \"$title\" $WHERE."
            else -> "Recording. Change it $WHERE to \"$title\", then come back here."
        }
        val about = when (note) {
            Note.WRITE -> null
            Note.KEEP -> KEEP_NOTE
            Note.UNKNOWN -> "If you already have a note or photo of the one you had at first, keep it; do not replace it."
            Note.LOST -> "The app no longer knows which one you had at first. If you have a note or photo of it, keep it; do not replace it."
        }
        return when (view) {
            StartView.READY -> listOfNotNull(
                about,
                if (kind == RunStart.Kind.CURRENT) "Leave everything $WHERE as it is." else "This is the one for this part. It is already chosen.",
            )
            StartView.NO_ID -> listOf("Wait a moment. If nothing comes, you can carry on without the tests that press buttons.")
            StartView.INTRO, StartView.INTRO_OR_READY -> listOfNotNull(
                about,
                when (note) {
                    Note.WRITE -> "First write down or photograph the CAN setting you have now $WHERE. You will put it back afterwards."
                    Note.KEEP -> null
                    Note.LOST, Note.UNKNOWN -> "If you have none, write down or photograph the CAN setting you have now $WHERE."
                },
                change,
                hint.ifEmpty { null },
                FIND,
                if (kind != RunStart.Kind.ADDED) "The app sees by itself when you have chosen it."
                else "The app cannot tell which one you typed. Come back here and tap CONTINUE once it is chosen.",
            )
            StartView.CHANGING, StartView.OTHER -> listOfNotNull(
                change,
                hint.ifEmpty { null },
                FIND,
                "If the app does not see it, you can carry on without the tests that press buttons.",
                about,
            )
            StartView.MATCH -> listOfNotNull(
                if (kind == RunStart.Kind.ADDED) "Recording. Tap CONTINUE once \"$title\" is chosen $WHERE."
                else "Recording. This is the one for this part.",
                about,
            )
        }
    }

    fun sure(steps: Int): String = "Record $steps steps with the setting you have now?"

    fun begunWith(id: Int): String = "This run was begun with another CAN setting ($id)."

    fun noId(begunWith: Int): String =
        "The head unit has not said which CAN setting is chosen. This run was begun with ${id(begunWith)}."

    fun moved(start: Int, live: Int?): String =
        "The CAN setting $WHERE is now ${live?.let(::id) ?: "not known"}. This run is recorded with ${id(start)}."

    /** What a run has so far, as Home says it. The tests count apart. */
    fun progress(c: Count): String = when {
        c.done == 0 && c.soFar > 0 -> "${clock(c.soFar)} recorded so far"
        c.done == 0 -> "not started"
        c.ended && c.done == c.all -> "tests ended"
        c.done < c.all || c.testsDone < c.tests ->
            "✓ ${c.done} of ${c.all} done" + if (c.testsDone > 0 || (c.done == c.all && c.tests > 0)) ", tests ${c.testsDone} of ${c.tests}" else ""
        c.skipped > 0 -> "✓ done, ${c.skipped} skipped"
        else -> "✓ all done"
    }

    /** What is wrong with the saved answers, without the technical text. */
    fun answersTrouble(problems: List<String>, saving: Boolean): List<Line> = buildList {
        if (!saving) add(Line("Your answers are not being saved.", red = true))
        for (p in problems) when {
            "restored the previous copy" in p -> add(Line("Your last answer may be missing."))
            "could not be read" in p -> add(Line("Earlier answers could not be read."))
            saving -> add(Line("Some answers may not be saved."))
        }
    }.distinct()

    /** What the log's [problems] say that there was. */
    fun lost(problems: List<String>): Set<Trouble> = problems.mapNotNull { p ->
        when {
            "raw frames" in p -> Trouble.DETAILS_LOST
            listOf("events:", "steps:", "log:", "dropped ").any { p.startsWith(it) } -> Trouble.NOT_WRITTEN
            else -> null
        }
    }.toSet()

    /** What was saved of a step, for the tester. */
    fun saved(answers: Map<String, String>): List<String> = answers.flatMap { (key, value) ->
        when (key) {
            AnswerKeys.CHANGED -> changes(value, "")
            AnswerKeys.CHANGED + "2" -> changes(value, "Then: ")
            AnswerKeys.FOLLOWED -> listOf("Display changed to match: " + plain(value))
            AnswerKeys.CAMERA -> listOf("Camera picture: " + plain(value))
            StepRun.SETTING -> listOf("Temperature setting: " + plain(value))
            AnswerKeys.HEARD -> listOf("You heard it: " + several(value))
            AudioFlow.LEVEL -> listOf("Level: ${value.substringAfter('.')} of ${AudioFlow.MAX_LEVEL}")
            AudioFlow.SOUND -> listOf("It could not be played")
            "amp", "rca", "sub_lead", "sub_source" -> listOf(Step.Wiring(key).label + ": " + if (key == "sub_lead") written(value) else several(value))
            DriveFlow.SECONDS -> listOf(drove(value.toIntOrNull() ?: 0).trimEnd('.'))
            RECEPTION -> listOf("Reception: $value")
            AnswerKeys.NOTE -> listOf("Your note: $value")
            AnswerKeys.SENT -> listOf(arrived(answers).trimEnd('.'))
            AnswerKeys.BEFORE -> listOf("Signal before: $value")
            AnswerKeys.AFTER -> listOf("Signal after: $value")
            AnswerKeys.MOVED -> listOf(if (value == "true") "The signal changed" else "The signal did not change")
            AnswerKeys.ANSWER -> listOf("Did the car really change: " + plain(value))
            AnswerKeys.STOP -> listOf(stopped(value))
            TouchSaves.AGAIN_MAYBE -> listOf("It may have been pressed once more. There is no answer for that.")
            AnswerKeys.UNDO -> listOf(if (answers[AnswerKeys.UNDO_MAYBE] == "true") "The undo may have been sent" else "It was undone")
            else -> emptyList()
        }
    }

    private fun changes(saved: String, before: String): List<String> {
        if (saved == "none") return listOf(before + if (before.isEmpty()) "No signal changed" else "no signal changed")
        val all = saved.split(' ').map { c ->
            if (c.endsWith(":$MASKED")) return@map before + "Signal " + c.substringBefore(':') + ": changed"
            val values = c.substringAfter(':').split('>').map { if (it == "-") "none" else it }
            before + "Signal " + c.substringBefore(':') + ": " + values.joinToString(" -> ")
        }
        return all.take(ChangeList.SHOWN) +
            listOfNotNull((all.size - ChangeList.SHOWN).takeIf { it > 0 }?.let { "and $it more" })
    }

    private fun several(value: String) = value.split(' ').joinToString(", ") { plain(it) }
    private fun written(value: String) = if (value == NOT_SURE.value) NOT_SURE.label else value

    private fun plain(value: String) = value.replace('_', ' ')

    /** The steps of one thing that the tester is asked to do. */
    fun script(step: Step): List<Stage> = when (step) {
        is Step.Snapshot -> listOf(Stage.Wait("Hands off everything for 20 seconds. Touch no button in the car and no screen.", 20))
        is Step.PhysicalButton -> listOf(
            Stage.Do("Press ${BUTTONS[step.name] ?: "the ${step.label}"} once, on the car. Use the car's own button, not this screen.", 5),
            Stage.Ask("Did the climate display on the head unit change to match?", AnswerKeys.FOLLOWED, StepRun.YES_NO),
        )
        is Step.Units -> listOf(
            byHand("Switch the car's own display from F to C, or from C to F. Use the car's own buttons or menu. $TAKE_TIME"),
            byHand("Now switch the car's own display back to what it was. $TAKE_TIME"),
            Stage.Ask(
                "What does the head unit's temperature setting say?", StepRun.SETTING,
                listOf(Option("F", "F"), Option("C", "C"), Option("NOT SURE", "NOT_SURE")),
            ),
        )
        is Step.ClimateOffOn -> listOf(
            Stage.Do("Switch the climate off with the car's own button.", 10),
            Stage.Write("What does the head unit show for temperature now?", AnswerKeys.NOTE),
            Stage.Do("Switch the climate on again with the car's own button.", 10),
        )
        is Step.Body -> body(step)
        is Step.Wiring -> listOf(wiring(step.name))
        is Step.Sound -> sound(step.balance, step.tone)
        is Step.Radio -> listOf(radio())
        is Step.Drive, is Step.Apps, is Step.Notes -> emptyList() // They have screens of their own.
        is Step.Touch -> emptyList() // The touch tests have a screen of their own.
    }

    /** What is said before a section that is not a run, also when it is gone on with. */
    fun begin(s: SectionId): List<Said> = when (s) {
        SectionId.AUDIO -> listOf(
            Said("Park first. Turn the volume down low.", strong = true),
            Said("First come a few questions about how the sound is wired. Then the app plays short, quiet tones, and you say where you hear them."),
            Said("For that you change fade and balance on the head unit's own sound screen. You can leave this app and come back at any time."),
        )
        SectionId.RADIO -> listOf(
            Said("Park first.", strong = true),
            Said("You listen to one FM and one AM station on the unit's own radio, and say how well they come in. You can leave this app for that and come back."),
        )
        SectionId.DRIVE -> listOf(
            Said("A passenger records about 5 minutes of ordinary driving. The driver does not touch the unit.", strong = true),
            Said("Nothing is asked while you drive, and no button is pressed."),
        )
        else -> emptyList()
    }

    /** The two pages of the drive. */
    fun drive(d: DriveFlow, recording: Boolean): List<Said> = if (d.driving) {
        listOfNotNull(
            Said("Recording.", strong = true).takeIf { recording },
            Said(STOPPED, warn = true).takeIf { !recording },
            Said("Tap STOP when you are done."),
        )
    } else {
        listOfNotNull(
            Said("For a passenger. The driver does not touch the unit.", strong = true),
            Said("Drive as usual for about 5 minutes: some stops, some faster road. After START there is nothing but STOP."),
            Said("A button press from before may not have been let go, so the drive is not started. Switch the car off and on.", warn = true)
                .takeIf { d.blocked },
            when (d.speed) {
                SpeedState.NOT_ALLOWED -> Said("$GPS_NOT_ALLOWED, so $WORTH_LESS", warn = true)
                SpeedState.OFF -> Said("GPS is off, so $WORTH_LESS", warn = true)
                SpeedState.NO_SIGNAL -> Said("GPS has no signal yet. Without it $WORTH_LESS", warn = true)
                SpeedState.SEEN, null -> null
            },
        )
    }

    private const val GPS_NOT_ALLOWED = "The app may not use the speed from GPS"
    private const val WORTH_LESS =
        "the drive is worth less: there is nothing to compare the car's own speed with. Record it all the same if you like."

    /** The page of Apps and restarts. */
    fun apps(a: AppsFlow): List<Said> = listOfNotNull(
        Said(
            "This asks Android for the last 7 days: which apps came and went, when the screen went on and off, and when the unit " +
                "started and shut down. With that we can see when an app closed or the unit restarted.",
        ),
        Said(
            "Only the app's name and the time are kept. Names are replaced by app1, app2 and so on, except those of the unit's own " +
                "software and of this app.",
        ),
        when {
            a.skipping -> Said("One moment...", strong = true)
            a.reading -> Said("Reading...", strong = true)
            a.screenMissing && !a.allowed -> Said("This unit has no such screen. Skip this one.", strong = true)
            !a.allowed -> Said("First tap OPEN USAGE ACCESS, choose Car Survey there, switch it on, and come back.", strong = true)
            else -> null
        },
        Said("It could not be saved. Storage may be full. Tap READ IT NOW to try again.", warn = true).takeIf { a.failed == UsageResult.NotSaved },
        Said(
            "Nothing could be read. Tap READ IT NOW again" +
                if (a.canSkip) ", or skip this one." else ". What was saved before is still there.",
            warn = true,
        ).takeIf { a.failed == UsageResult.Nothing },
        Said("What could be written without it was not saved. Storage may be full.", warn = true).takeIf { a.skipFailed },
        a.result?.let { Said("Saved: ${it.events} events.", strong = true) },
        Said("There were more than that. The newest ${UsageLines.MAX} are kept.").takeIf { a.result?.cut == true },
        a.before?.takeIf { a.result == null && !a.reading }?.let { Said("Done before: $it events. READ IT NOW reads it again.") },
    )

    const val ALL_NAMES = "Show all app names"
    const val NOTES =
        "Write what would help. What do you want to control? What does not work, and when? What did another app or another unit do better?"

    const val PASSENGER = "I am a passenger."

    /** Minutes and seconds. */
    fun clock(seconds: Int): String {
        val minutes = "${seconds / 60 % 60}"
        val rest = "${seconds % 60}".padStart(2, '0')
        return if (seconds < 3_600) "$minutes:$rest" else "${seconds / 3_600}:${minutes.padStart(2, '0')}:$rest"
    }

    fun drove(seconds: Int): String = "Recorded for ${clock(seconds)}."

    fun level(level: Int, playing: Boolean): String = "Level $level of ${AudioFlow.MAX_LEVEL}" + if (playing) ". Playing..." else ""

    /** Why no tone was heard, or not all of it. */
    fun noSound(why: NoSound): String = when (why) {
        NoSound.REFUSED -> "Another app has the sound now, so the tone was not played. Tap PLAY again, or tick NOT SURE."
        NoSound.FAILED -> "The tone could not be played. Tap PLAY again, or tick NOT SURE."
        NoSound.TAKEN -> "Another app took the sound, so the tone stopped. Tap PLAY again, or tick NOT SURE."
    }

    private fun wiring(name: String): Stage = when (name) {
        "amp" -> Stage.Ask(
            "Which amplifier does the car have?", name,
            listOf(Option("FACTORY BOSE", "BOSE"), Option("OTHER", "OTHER"), NOT_SURE),
        )
        "rca" -> Stage.Pick(
            "Which of the head unit's RCA outputs are connected, and to what? Tick them, and type what they go to.", name,
            listOf("FRONT", "REAR", "SUB", "NONE").map { Option(it, it) } + NOT_SURE, ALONE, note = true,
        )
        "sub_lead" -> Stage.Write(
            "Where does the subwoofer's lead go? For example: to the head unit's SUB output, or to the amplifier.", name, notSure = true,
        )
        else -> Stage.Ask("Does the subwoofer play with another source, for example the radio or Bluetooth?", name, StepRun.YES_NO)
    }

    private fun sound(b: Balance, t: Tone): List<Stage> {
        val set = when (b) {
            Balance.CENTER -> "fade and balance to the center."
            Balance.FRONT -> "fade all the way to the front, and balance to the center."
            Balance.REAR -> "fade all the way to the rear, and balance to the center."
            Balance.LEFT -> "balance all the way to the left, and fade to the center."
            Balance.RIGHT -> "balance all the way to the right, and fade to the center."
        }
        val heard = Stage.Pick(
            "${b.label}: ${t.label}. Tap PLAY, then tick where you hear it.", AnswerKeys.HEARD,
            listOf("FL" to "FL (front left)", "FR" to "FR (front right)", "RL" to "RL (rear left)", "RR" to "RR (rear right)", "SUB" to "SUB", "NONE" to "NONE")
                .map { Option(it.second, it.first) } + NOT_SURE,
            ALONE, tone = t,
        )
        val tell = Stage.Tell("On the head unit's own sound screen, set $set Then come back.")
        return listOf(tell, heard)
    }

    private fun radio() = Stage.Ask(
        "Open the unit's own radio, tune to a station you know, let it play for 30 seconds, then come back.", RECEPTION,
        listOf("CLEAR", "WEAK", "NOTHING").map { Option(it, it) }, note = true,
    )

    private fun byHand(text: String) = Stage.Do(text, 60, byHand = true)

    private fun body(step: Step.Body): List<Stage> = when (step.action) {
        "tailgate" -> listOf(byHand("Open the tailgate or trunk, then close it. $TAKE_TIME"))
        "headlights_on" -> listOf(Stage.Do("Switch the headlights on.", 10))
        "headlights_off" -> listOf(Stage.Do("Switch the headlights off.", 10))
        "reverse" -> listOf(
            byHand("Foot on the brake. Shift to R, wait 5 seconds, shift back to P, then tap DONE."),
            Stage.Ask("Did the camera picture appear?", AnswerKeys.CAMERA, StepRun.YES_NO),
        )
        "rev" -> listOf(
            byHand("Only in Park, with the parking brake on. Hold the engine at about 2000 rpm for 10 seconds, then tap DONE."),
        )
        else -> listOf(byHand("Open the ${step.label.replaceFirstChar { it.lowercase() }}, then close it. $TAKE_TIME"))
    }

    /** What to press, so that it reads naturally. The labels are for lists. */
    private val BUTTONS = mapOf(
        "ac" to "the A/C button",
        "recirc" to "the recirculation button",
        "auto" to "the AUTO button",
        "fan_up" to "the fan up button",
        "fan_down" to "the fan down button",
        "driver_temp_up" to "the driver's temperature up button",
        "driver_temp_down" to "the driver's temperature down button",
        "passenger_temp_up" to "the passenger's temperature up button",
        "passenger_temp_down" to "the passenger's temperature down button",
        "air_face" to "the button for air to the face",
        "air_face_feet" to "the button for air to the face and feet",
        "air_feet" to "the button for air to the feet",
        "air_feet_glass" to "the button for air to the feet and windshield",
        "front_defrost" to "the front defrost button",
        "rear_defrost" to "the rear defrost button",
        "sync" to "the sync button",
        "seat_heat_left" to "the seat heat button of the left seat (left as the driver sits)",
        "seat_heat_right" to "the seat heat button of the right seat (right as the driver sits)",
        "seat_cool_left" to "the seat cooling button of the left seat (left as the driver sits)",
        "seat_cool_right" to "the seat cooling button of the right seat (right as the driver sits)",
    )

    // ---- the touch tests ----

    const val WARNING = "This presses a real climate button in your car. Use the car's own controls if anything looks wrong."
    private const val UNCHECKED = "so the app cannot check that the car is standing still. Make sure that it is."
    const val CYCLED = "Did you switch the ignition off, and on again?"
    const val TESTS_END = "Tests end for this run. Use the car's own controls."
    const val MAYBE = "The button may have been pressed once."
    private const val UNDO_UNSEEN = "The undo may have been sent, but the car's answer was not seen."
    private const val UNDO_MAYBE = "The undo may have been sent."
    private const val FAILED = "The press may not have arrived."
    private const val UNDO_NOT_SENT = "The undo was not sent."
    private const val HELD_OPEN = "A button press may not have been let go."
    private const val OUT_OF_REACH =
        "A button press may not have been let go, and the app can't reach the car now. Use the car's own controls. " +
            "If a button seems held, switch the car off and on."
    const val CHANGED = "Did the car really change? Look and listen, do not go by the screen."
    const val CHANGED_BEFORE = "Before you undid it: did the car really change?"
    private const val MINUTE = "One moment."

    /** What the tester confirms with one tick. */
    fun confirm(c: Confirm): String = when (c) {
        Confirm.PARKED -> "The car is in Park and the parking brake is on."
        Confirm.ENGINE_RUNNING -> "The engine is running."
        Confirm.CLIMATE_ON -> "The climate control is on."
        Confirm.AUTO_OFF -> "AUTO is off. I switched it off with the car's own button."
        Confirm.FAN_MIDDLE -> "The fan is in the middle of its range."
        Confirm.TEMP_MIDDLE -> "The temperature is in the middle of its range."
    }

    /** What is known of a press, from what was saved of it. */
    private fun arrived(answers: Map<String, String>): String = when {
        answers[AnswerKeys.SEND_FAILED] == "true" -> FAILED
        answers[AnswerKeys.WHY].orEmpty().split(", ").any { it in Unseen.ALL } -> MAYBE
        else -> "The button was pressed once."
    }

    /** As [refusal], where it is said of the undo. */
    private fun undoRefusal(why: Refusal): String = when (why) {
        Refusal.NOT_ON_LIST -> "It can't be undone from here any more. Use the car's own controls."
        Refusal.WRONG_ID -> "Another CAN setting is chosen $WHERE now."
        Refusal.STOPPED -> "The button tests of this part have ended. Use the car's own controls."
        else -> refusal(why)
    }

    /** Why the tests of a run have ended, as it was saved. */
    fun stopped(reason: String?): String = when (StopReason.entries.firstOrNull { it.name == reason }) {
        StopReason.POWER -> "The signal of climate on and off changed."
        StopReason.DEFROST -> "The signal of a defroster changed."
        StopReason.AUTO -> "The signal of AUTO changed."
        StopReason.WRONG_WAY -> "The signal changed in the wrong direction."
        null -> when (reason) {
            TouchSaves.NOT_WATCHED -> "The car's answer was not seen. $MAYBE"
            TouchSaves.UNDO_NOT_WATCHED -> "The car's answer to the undo was not seen. $UNDO_MAYBE"
            TouchSaves.KILLED_UNDO -> "The app was closed while an undo was being watched, so the car's answer to it was not seen. $UNDO_MAYBE"
            TouchSaves.KILLED -> "The app was closed while a press was being watched, so the car's answer was not seen. $MAYBE"
            else -> "The tests of this run were stopped before."
        }
    }

    /** What a press did, by the signal. */
    fun signal(code: Int, r: TouchWatch.Result): String = when {
        r.before == null && r.after == null -> "The car sent no signal."
        r.before == null -> "Signal $code: none -> ${r.after}"
        r.after == null || (r.after == r.before && !r.moved) -> "The signal did not change."
        r.after == r.before -> "The signal changed, and is ${r.after} again."
        else -> "Signal $code: ${r.before} -> ${r.after}"
    }

    private fun undone(v: TouchRun): List<Said> {
        if (!v.undone) return emptyList()
        val r = v.undoResult
        return listOf(
            when {
                r == null -> Said(UNDO_UNSEEN, warn = true)
                v.undoCut -> Said("The undo may have been sent, but the car's data was interrupted.", warn = true)
                v.undoFailed -> Said("The undo may not have arrived. " + signal(v.test.code, r), warn = true)
                r.moved && r.before != null && r.after != null && r.before != r.after -> Said("Undone: ${r.before} -> ${r.after}")
                else -> Said("The undo was pressed. " + signal(v.test.code, r))
            },
        )
    }

    /** What a page of the touch tests says, in order. */
    fun test(page: TestPage, v: TouchRun, tests: TouchFlow, state: EngineState?): List<Said> = buildList {
        val label = v.test.label
        val undo = tests.undoLabel(v.test)
        if (tests.hasButton) v.notTaken?.let { add(Said(it.text, warn = true)) }
        v.refusal?.let { why ->
            val by = v.refusedBy?.let { " S" + signalIs(it).drop(1) + "." }.orEmpty()
            add(Said((if (v.ofUndo) "$UNDO_NOT_SENT " + undoRefusal(why) else refusal(why)) + by, warn = true))
        }
        if (v.notSent) add(Said(if (v.ofUndo) UNDO_NOT_SENT else "It was not sent.", warn = true))
        val result = v.result
        when (page) {
            TestPage.LOCKOUT -> when {
                tests.asksCycled -> add(Said(CYCLED, strong = true))
                state?.lockedOut == true -> {
                    add(Said("A button press may not have been let go: switch the car off and on before continuing.", strong = true))
                    if (tests.stuck) add(Said(STUCK, warn = true))
                    add(Said("Until then nothing more is pressed."))
                }
                // Nothing is ever sent on another id than the press was.
                state?.connected != true || state.id != v.id -> add(Said(OUT_OF_REACH, strong = true))
                else -> {
                    add(Said("$HELD_OPEN The app is trying to let it go.", strong = true))
                    add(Said(MINUTE))
                }
            }
            TestPage.INTRO -> {
                add(Said("Next come the touch tests. The app can press a few climate buttons for you, one tap each, and you say what the car did."))
                add(Said("This has never been tried on this car.", strong = true))
                when (tests.speed) {
                    SpeedState.NOT_ALLOWED -> add(Said("$GPS_NOT_ALLOWED, $UNCHECKED", warn = true))
                    SpeedState.OFF -> add(Said("GPS is off, $UNCHECKED", warn = true))
                    SpeedState.NO_SIGNAL -> add(Said("GPS has no signal yet, $UNCHECKED", warn = true))
                    SpeedState.SEEN -> Unit
                }
                add(Said("Keep this app open, and a hand near the car's own controls. Nobody's hands in the vents or in the engine bay. You can stop at any time."))
            }
            TestPage.WAITING -> add(Said(WAITING, strong = true))
            TestPage.CONFIRM -> {
                add(Said(WARNING, strong = true))
                add(Said("Tick what is true now. If something is not, set it with the car's own controls first."))
            }
            TestPage.TEST -> {
                add(Said("$label, one press", strong = true))
                state?.values?.get(v.test.code)?.let { add(Said("Signal ${v.test.code} now: $it")) }
                add(Said(WARNING))
            }
            TestPage.PRESSING -> add(Said("Pressing: $label...", strong = true))
            TestPage.UNDOING -> add(Said("Undoing: $undo...", strong = true))
            TestPage.WATCHING -> add(Said("$label, one press. Look at the car and listen.", strong = true))
            TestPage.UNDO_WATCHING -> add(Said("To undo it: $undo, one press. Look at the car and listen.", strong = true))
            TestPage.OTHER_PRESS -> {
                add(Said("The last press is still being watched.", strong = true))
                add(Said(MINUTE))
            }
            TestPage.ASKING -> {
                add(Said("$label, one press."))
                if (result != null) add(Said(signal(v.test.code, result)))
                addAll(undone(v))
                if (v.sendFailed) add(Said(FAILED, warn = true))
                add(Said(if (v.undone) CHANGED_BEFORE else CHANGED, strong = true))
            }
            TestPage.CUT -> add(Said("$INTERRUPTED $MAYBE", strong = true))
            TestPage.OFFER_STOP -> add(Said("The car does not seem to take these presses.", strong = true))
            TestPage.UNDONE -> {
                add(Said("$label, one press."))
                addAll(undone(v))
            }
            TestPage.RECORDED -> {
                add(Said("Recorded: $label", strong = true))
                addAll(recorded(v))
            }
            TestPage.STOP -> {
                add(Said(stopped(tests.stopReason(v.section)), strong = true))
                if (tests.undoUnseen(v.section)) add(Said(UNDO_UNSEEN, strong = true))
                add(Said(TESTS_END, strong = true))
                if (v.result != null) add(Said("$label, one press."))
                addAll(recorded(v))
            }
            TestPage.DONE_BEFORE -> {
                add(Said("$label: done before.", strong = true))
                if (tests.stopped(v.section)) add(Said(stopped(tests.stopReason(v.section)) + " " + TESTS_END, strong = true))
            }
        }
        if (tests.undoOffered) add(Said("UNDO presses $undo once."))
    }

    private fun recorded(v: TouchRun): List<Said> = buildList {
        val r = v.result ?: return@buildList
        add(Said(if (v.cut) "$INTERRUPTED $MAYBE" else signal(v.test.code, r)))
        if (v.sendFailed) add(Said(FAILED))
        v.answer?.let { a ->
            add(Said("You said: " + when (a) {
                Answer.YES -> "the car did change."
                Answer.NO -> "the car did not change."
                Answer.NOT_SURE -> "not sure."
            }))
        }
        addAll(undone(v))
    }

    /** For the record; on the page it is a sentence. */
    fun signalIs(s: LiveSignal): String = "signal ${s.code} is ${s.value ?: "unknown"}"

    /** Why a touch test was not done, in one plain sentence. */
    fun refusal(why: Refusal): String = when (why) {
        Refusal.NOT_CONNECTED -> "The head unit is not answering right now. Wait a moment, then try again."
        Refusal.WRONG_ID -> "This test is not for the CAN setting that is chosen $WHERE."
        Refusal.NOT_CONFIRMED -> "Please go through the short checklist again first."
        Refusal.MOVING -> "The car seems to be moving. Park first. If it is parked, wait a moment and tap again."
        Refusal.TOO_SOON -> "That was a little quick. Wait two seconds, then tap again."
        Refusal.PRESS_OPEN -> "The last button press is still being finished. Wait a moment, then try again."
        Refusal.LOCKED_OUT -> "The last button press may not have been let go. Switch the car off and on before continuing."
        Refusal.VETO_AUTO -> "The climate is in AUTO. Switch AUTO off with the car's own button, then try again."
        Refusal.VETO_FAN -> "Set the fan to the middle with the car's own buttons, then try again."
        Refusal.VETO_TEMP -> "Set the temperature to the middle with the car's own buttons, then try again."
        Refusal.VETO_POWER -> "The climate is off. Switch it on with the car's own button, then try again."
        Refusal.STOPPED -> "The button tests of this part have ended. Use the car's own controls."
        Refusal.NOT_ON_LIST -> "This button cannot be pressed from here."
        Refusal.WRONG_CAR -> "The tests are only for the car that they were made for, and that is not the one that you chose."
    }
}
