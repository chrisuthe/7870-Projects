package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.Refusal
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.Trouble

/** One thing that is wrong. [red] is for what makes a recording useless. */
internal data class Line(val text: String, val red: Boolean = false)

/** What the screens say where it is also recorded, or depends on something. */
internal object Words {
    private const val WHERE = "in your head unit's settings"

    const val BLUETOOTH = "Turn Bluetooth off on your phone first."
    const val KEEP_OPEN = "Keep this app open while recording. If you leave it, the recording may stop."
    const val STOPPED = "Recording has stopped."
    const val WAITING = "Waiting for the car…"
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

    /** What a run has so far, as Home says it. */
    fun progress(c: Count): String = when {
        c.done == 0 -> "not started"
        c.done < c.all -> "✓ ${c.done} of ${c.all} done"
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
            AnswerKeys.NOTE -> listOf("Your note: $value")
            else -> emptyList()
        }
    }

    private fun changes(saved: String, before: String): List<String> {
        if (saved == "none") return listOf(before + if (before.isEmpty()) "No signal changed" else "no signal changed")
        val all = saved.split(' ').map { c ->
            val values = c.substringAfter(':').split('>').map { if (it == "-") "none" else it }
            before + "Signal " + c.substringBefore(':') + ": " + values.joinToString(" -> ")
        }
        return all.take(ChangeList.SHOWN) +
            listOfNotNull((all.size - ChangeList.SHOWN).takeIf { it > 0 }?.let { "and $it more" })
    }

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
        is Step.Touch -> emptyList() // The touch tests have a screen of their own.
    }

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

    /** Why a touch test was not done, in one plain sentence. */
    fun refusal(why: Refusal): String = when (why) {
        Refusal.NOT_CONNECTED -> "The head unit is not answering right now. Wait a moment, then try again."
        Refusal.WRONG_ID -> "This test is not for the CAN setting that is chosen $WHERE."
        Refusal.NOT_CONFIRMED -> "Please go through the short checklist again first."
        Refusal.MOVING -> "The car seems to be moving. This only works while it is parked."
        Refusal.TOO_SOON -> "That was a little quick. Wait two seconds, then tap again."
        Refusal.PRESS_OPEN -> "The last button press is still being finished. Wait a moment, then try again."
        Refusal.LOCKED_OUT -> "The last button press may not have been let go. Switch the car off and on before continuing."
        Refusal.VETO_AUTO -> "The climate is in AUTO. Switch AUTO off with the car's own button, then try again."
        Refusal.VETO_FAN -> "Set the fan to the middle with the car's own buttons, then try again."
        Refusal.VETO_TEMP -> "Set the temperature to the middle with the car's own buttons, then try again."
        Refusal.VETO_POWER -> "The climate is off. Switch it on with the car's own button, then try again."
        Refusal.STOPPED -> "The button tests of this part have ended. Use the car's own controls."
        Refusal.NOT_ON_LIST -> "This button cannot be pressed from here."
    }
}
