package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.Refusal
import com.chrisuthe.carsurvey.core.Step

/** What the screens say where it is also recorded, or depends on something. */
internal object Words {
    private const val WHERE = "in your head unit's settings"

    const val BLUETOOTH = "Turn Bluetooth off on your phone now, so that nothing from your phone is recorded."
    const val KEEP_OPEN = "Keep this app open while recording. If you leave it, the recording may stop."
    const val STOPPED = "Recording has stopped."
    const val NO_ENGINE = "The recording could not be started. Switch the head unit off and on, then try again."
    const val HELD =
        "A button press from before may not have been let go. Switch the car off and on."
    const val RAW_TICK = "Include full raw data for this setting; it could contain phone or media text"
    const val RAW =
        "This app does not know the messages of the CAN setting that is chosen $WHERE. Without the tick below it " +
            "records only their kind and size. With it, it records them whole, which tells us much more."
    const val INTERRUPTED = "The car's data was interrupted, so this one does not count."
    const val NOTHING_CHANGED = "No signal changed. That is fine."
    const val NOT_YET = "This part is not in this version yet."

    /** The line at the bottom of every screen of a run. */
    fun status(state: EngineState?, recording: String?): String = listOf(
        if (state?.connected == true) "Connected" else "Not connected",
        "CAN ${state?.id ?: "not known"}",
        if (recording != null) "Recording: $recording" else "Not recording",
    ).joinToString("  ")

    fun setting(id: Int?): String =
        if (id == null) "The head unit has not said yet which CAN setting is chosen $WHERE."
        else "Now: CAN setting $id ($WHERE)."

    /** What the start of a run says, without the Bluetooth line and [setting]. */
    fun start(view: StartView, kind: RunStart.Kind, title: String): List<String> = when (view) {
        StartView.READY ->
            if (kind == RunStart.Kind.CURRENT) listOf("Leave everything in your head unit's settings as it is.")
            else listOf("This is the one for this part. It is already chosen.")
        StartView.NO_ID -> listOf("Wait a moment. If nothing comes, you can carry on without the tests that press buttons.")
        StartView.INTRO, StartView.INTRO_OR_READY -> listOf(
            "First write down or photograph the CAN setting you have now $WHERE. You will put it back afterwards.",
            "Then tap I'M CHANGING IT NOW, and choose \"$title\" $WHERE.",
            if (kind != RunStart.Kind.ADDED) "The app sees by itself when you have chosen it."
            else "The app cannot tell which one you typed. Come back here and tap CONTINUE once it is chosen.",
        )
        StartView.CHANGING, StartView.OTHER -> listOf(
            "Recording. Change it $WHERE to \"$title\", then come back here.",
            "If the app does not see it, you can carry on without the tests that press buttons.",
        )
        StartView.MATCH ->
            if (kind == RunStart.Kind.ADDED) listOf("Recording. Tap CONTINUE once \"$title\" is chosen $WHERE.")
            else listOf("Recording. This is the one for this part.")
    }

    fun notOriginal(original: Int): String =
        "This is not the CAN setting you had at first ($original). If you can, put that one back first $WHERE."

    fun idMoved(start: Int, live: Int): String =
        "The CAN setting $WHERE is now $live. This part was started with $start."

    fun problem(line: String): String = "Your answers may not be saved: $line"

    /** The steps of one thing that the tester is asked to do. */
    fun script(step: Step): List<Stage> = when (step) {
        is Step.Snapshot -> listOf(Stage.Wait("Hands off everything for 20 seconds. Touch no button in the car and no screen.", 20))
        is Step.PhysicalButton -> listOf(
            Stage.Do("Press ${step.label} once on the car. Use the car's own button, not this screen.", 5),
            Stage.Ask("Did the climate display on the head unit change to match?", AnswerKeys.FOLLOWED, StepRun.YES_NO),
        )
        is Step.Units -> listOf(
            Stage.Do("Switch the car's own display from F to C, or from C to F. Use the car's own buttons or menu.", 5),
            Stage.Do("Now switch the car's own display back to what it was.", 5),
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

    private fun body(step: Step.Body): List<Stage> = when (step.action) {
        "tailgate" -> listOf(Stage.Do("Open the tailgate or trunk, then close it.", 5))
        "headlights_on" -> listOf(Stage.Do("Switch the headlights on.", 5))
        "headlights_off" -> listOf(Stage.Do("Switch the headlights off.", 5))
        "reverse" -> listOf(
            Stage.Do("Foot on the brake. Shift to reverse, hold it there for 5 seconds, then shift back to Park.", 5),
            Stage.Ask("Did the camera picture appear?", AnswerKeys.CAMERA, StepRun.YES_NO),
        )
        "rev" -> listOf(
            Stage.Do("Only in Park, with the parking brake on. Hold the engine at about 2000 rpm for 10 seconds.", 10),
        )
        else -> listOf(Stage.Do("Open this door once, then close it: ${step.label}.", 5))
    }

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
