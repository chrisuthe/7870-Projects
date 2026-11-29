package com.chrisuthe.carsurvey.core

/** One part of the survey: a run, or one of the fixed sections. */
data class SectionId(val value: String) {
    /** Whether it is recorded with one CAN setting, and may have touch tests. */
    val isRun: Boolean get() = value.startsWith("run:")

    companion object {
        val CURRENT = SectionId("run:current")
        val AUDIO = SectionId("audio")
        val RADIO = SectionId("radio")
        val DRIVE = SectionId("drive")
        val APPS = SectionId("apps")
        val NOTES = SectionId("notes")
        fun run(key: String) = SectionId("run:$key")
        fun added(n: Int) = SectionId("run:added-$n")
    }
}

enum class Outcome { DONE, SKIPPED, NOT_FITTED }

/** One thing the tester is asked to do. "Left" and "right" are the car's, seen from the driver's seat. */
sealed interface Step {
    val id: String
    val label: String

    data object Snapshot : Step {
        override val id = "snapshot"
        override val label = "Device snapshot"
    }

    data class PhysicalButton(val name: String) : Step {
        override val id get() = "button:$name"
        override val label get() = BUTTON_LABELS[name] ?: name
    }

    data object Units : Step {
        override val id = "units"
        override val label = "Temperature units"
    }

    data object ClimateOffOn : Step {
        override val id = "climate_off_on"
        override val label = "Climate off and on"
    }

    data class Body(val action: String) : Step {
        override val id get() = "body:$action"
        override val label get() = BODY_LABELS[action] ?: action
    }

    /** One question about how the sound is wired. */
    data class Wiring(val name: String) : Step {
        override val id get() = "wiring:$name"
        override val label get() = WIRING_LABELS[name] ?: name
    }

    /** Where one tone is heard, with one setting of the head unit. */
    data class Sound(val balance: Balance, val tone: Tone) : Step {
        override val id get() = "tone:${balance.key}:${tone.key}"
        override val label get() = "${balance.label}: ${tone.label}"
    }

    data class Radio(val band: String) : Step {
        override val id get() = "radio:$band"
        override val label get() = "${band.uppercase()} radio"
    }

    data object Drive : Step {
        override val id = "drive"
        override val label = "Drive"
    }

    data object Apps : Step {
        override val id = "apps"
        override val label = "Apps and restarts"
    }

    data object Notes : Step {
        override val id = "notes"
        override val label = "Notes"
    }

    data class Touch(val test: TouchTest) : Step {
        override val id get() = "touch:${test.key}"
        override val label get() = test.label
    }
}

/** A test tone. */
enum class Tone(val key: String, val label: String, val hz: Int, val left: Boolean, val right: Boolean) {
    LEFT("left", "left only", 400, true, false),
    RIGHT("right", "right only", 400, false, true),
    BOTH("both", "left and right", 400, true, true),
    LOW("low", "low tone, left and right", 40, true, true),
}

/** Fade and balance, as they are set on the head unit's own sound screen. */
enum class Balance(val key: String, val label: String) {
    CENTER("center", "Center"),
    FRONT("front", "Full front"),
    REAR("rear", "Full rear"),
    LEFT("left", "Full left"),
    RIGHT("right", "Full right"),
}

private val WIRING_LABELS = linkedMapOf(
    "amp" to "Amplifier",
    "rca" to "RCA outputs",
    "sub_lead" to "Subwoofer lead",
    "sub_source" to "Subwoofer with another source",
)

private const val LEFT = " (left as the driver sits)"
private const val RIGHT = " (right as the driver sits)"

private val BUTTON_LABELS = linkedMapOf(
    "ac" to "A/C button",
    "recirc" to "Recirculation button",
    "auto" to "AUTO button",
    "fan_up" to "Fan up button",
    "fan_down" to "Fan down button",
    "driver_temp_up" to "Driver temperature up",
    "driver_temp_down" to "Driver temperature down",
    "passenger_temp_up" to "Passenger temperature up",
    "passenger_temp_down" to "Passenger temperature down",
    "air_face" to "Air to face",
    "air_face_feet" to "Air to face and feet",
    "air_feet" to "Air to feet",
    "air_feet_glass" to "Air to feet and windshield",
    "front_defrost" to "Front defrost",
    "rear_defrost" to "Rear defrost",
    "sync" to "Sync button",
    "seat_heat_left" to "Seat heat, left seat$LEFT",
    "seat_heat_right" to "Seat heat, right seat$RIGHT",
    "seat_cool_left" to "Seat cooling, left seat$LEFT",
    "seat_cool_right" to "Seat cooling, right seat$RIGHT",
)

private val BODY_LABELS = linkedMapOf(
    "door_front_left" to "Front left door$LEFT",
    "door_front_right" to "Front right door$RIGHT",
    "door_rear_left" to "Rear left door$LEFT",
    "door_rear_right" to "Rear right door$RIGHT",
    "tailgate" to "Tailgate or trunk",
    "headlights_on" to "Headlights on",
    "headlights_off" to "Headlights off",
    "reverse" to "Reverse gear",
    "rev" to "Engine revs",
)

/** The sections of a survey for one car (null when it is not a known one) and the runs the tester added. */
class Survey(private val profile: CarProfile?, private val added: List<String>) {
    private val fixed = listOf(
        SectionId.AUDIO to "Audio", SectionId.RADIO to "Radio", SectionId.DRIVE to "Drive",
        SectionId.APPS to "Apps and restarts", SectionId.NOTES to "Notes",
    )

    fun sections(): List<SectionId> =
        listOf(SectionId.CURRENT) + suggested().map { SectionId.run(it.key) } +
            added.indices.map { SectionId.added(it + 1) } + fixed.map { it.first }

    fun title(s: SectionId): String {
        if (s == SectionId.CURRENT) return "Current setting"
        suggested().firstOrNull { SectionId.run(it.key) == s }?.let { return it.title }
        addedIndex(s)?.let { return added[it] }
        return fixed.firstOrNull { it.first == s }?.second ?: s.value
    }

    fun expects(s: SectionId, id: Int): Boolean {
        if (s == SectionId.CURRENT || addedIndex(s) != null) return id > 0
        return suggested().firstOrNull { SectionId.run(it.key) == s }?.expects(id) ?: false
    }

    /** [live] is the profile of the id now reported; a run ends with its touch tests, none when it is null. */
    fun steps(s: SectionId, live: CarProfile?): List<Step> {
        if (s == SectionId.AUDIO) return WIRING_LABELS.keys.map { Step.Wiring(it) } +
            Balance.entries.flatMap { b -> Tone.entries.map { Step.Sound(b, it) } }
        if (s == SectionId.RADIO) return listOf(Step.Radio("fm"), Step.Radio("am"))
        if (s == SectionId.DRIVE) return listOf(Step.Drive)
        if (s == SectionId.APPS) return listOf(Step.Apps)
        if (s == SectionId.NOTES) return listOf(Step.Notes)
        val isRun = s == SectionId.CURRENT || addedIndex(s) != null || suggested().any { SectionId.run(it.key) == s }
        if (!isRun) return emptyList()
        return listOf(Step.Snapshot) + BUTTON_LABELS.keys.map { Step.PhysicalButton(it) } +
            Step.Units + Step.ClimateOffOn + BODY_LABELS.keys.map { Step.Body(it) } +
            (live?.touches ?: emptyList()).map { Step.Touch(it) }
    }

    private fun suggested() = profile?.runs ?: emptyList()

    private fun addedIndex(s: SectionId): Int? =
        added.indices.firstOrNull { SectionId.added(it + 1) == s }
}
