package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

class SurveyTest {
    @get:Rule val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    private val cts = Profiles.forId(1507707)!!
    private val fixed = listOf("audio", "radio", "drive", "apps", "notes").map { SectionId(it) }

    @Test fun `every step id is unique within its section`() {
        val survey = Survey(cts, listOf("A", "B"))
        for (s in survey.sections()) for (live in listOf(cts, null)) {
            val steps = survey.steps(s, live)
            assertEquals(s.value, steps.size, steps.map { it.id }.toSet().size)
            assertTrue(steps.all { it.label.isNotBlank() })
        }
    }

    @Test fun `a run lists its steps in the decided order`() {
        val ids = Survey(cts, emptyList()).steps(SectionId.CURRENT, null).map { it.id }
        assertEquals(
            listOf("snapshot") + listOf(
                "ac", "recirc", "auto", "fan_up", "fan_down", "driver_temp_up", "driver_temp_down",
                "passenger_temp_up", "passenger_temp_down", "air_face", "air_face_feet", "air_feet",
                "air_feet_glass", "front_defrost", "rear_defrost", "sync", "seat_heat_left",
                "seat_heat_right", "seat_cool_left", "seat_cool_right",
            ).map { "button:$it" } + listOf("units", "climate_off_on") + listOf(
                "door_front_left", "door_front_right", "door_rear_left", "door_rear_right", "tailgate",
                "headlights_on", "headlights_off", "reverse", "rev",
            ).map { "body:$it" },
            ids,
        )
    }

    @Test fun `with a live profile a run ends with its touch tests in order`() {
        val steps = Survey(cts, emptyList()).steps(SectionId.CURRENT, cts)
        val tail = steps.takeLast(cts.touches.size)
        assertEquals(cts.touches.map { Step.Touch(it) }, tail)
        assertEquals(cts.touches.map { "touch:${it.key}" }, tail.map { it.id })
        assertEquals(cts.touches.map { it.label }, tail.map { it.label })
        assertEquals(steps.size - cts.touches.size, steps.count { it !is Step.Touch })
    }

    @Test fun `without one there are no touch steps in any run`() {
        val survey = Survey(cts, listOf("X"))
        for (s in survey.sections()) assertTrue(survey.steps(s, null).none { it is Step.Touch })
    }

    @Test fun `sections with the CTS profile, with none, and with two added runs`() {
        val v = { s: String -> SectionId(s) }
        assertEquals(
            listOf("run:current", "run:cts_l", "run:cts_h", "run:xp", "audio", "radio", "drive", "apps", "notes").map(v),
            Survey(cts, emptyList()).sections(),
        )
        assertEquals(listOf("run:current", "audio", "radio", "drive", "apps", "notes").map(v), Survey(null, emptyList()).sections())
        val two = Survey(cts, listOf("My first", "Second one"))
        assertEquals(
            listOf("run:current", "run:cts_l", "run:cts_h", "run:xp", "run:added-1", "run:added-2", "audio", "radio", "drive", "apps", "notes").map(v),
            two.sections(),
        )
        assertEquals(
            listOf("Current setting", "CTS_L (BNR)", "CTS_H (BNR)", "XP", "My first", "Second one", "Audio", "Radio", "Drive", "Apps and restarts", "Notes"),
            two.sections().map { two.title(it) },
        )
    }

    @Test fun `added and current runs expect any id`() {
        val survey = Survey(cts, listOf("A"))
        for (s in listOf(SectionId.CURRENT, SectionId.added(1))) {
            assertTrue(survey.expects(s, 1)); assertTrue(survey.expects(s, 999999))
            assertFalse(survey.expects(s, 0)); assertFalse(survey.expects(s, -5))
        }
    }

    @Test fun `suggested runs use their own expects and other sections expect nothing`() {
        val survey = Survey(cts, listOf("A"))
        assertTrue(survey.expects(SectionId.run("cts_l"), 1507707))
        assertFalse(survey.expects(SectionId.run("cts_l"), 1573243))
        assertTrue(survey.expects(SectionId.run("xp"), (7 shl 16) or 25))
        for (s in fixed + SectionId("run:nope") + SectionId.added(2)) assertFalse(survey.expects(s, 1507707))
    }

    @Test fun `audio asks how it is wired, and then plays four tones with each of five settings`() {
        val steps = Survey(cts, emptyList()).steps(SectionId.AUDIO, cts)
        assertEquals(listOf("wiring:amp", "wiring:rca", "wiring:sub_lead", "wiring:sub_source"), steps.take(4).map { it.id })
        assertEquals(
            listOf("center", "front", "rear", "left", "right").flatMap { b -> listOf("left", "right", "both", "low").map { "tone:$b:$it" } },
            steps.drop(4).map { it.id },
        )
        val tones = steps.drop(4).take(4).map { (it as Step.Sound).tone }
        assertEquals(listOf(400 to (true to false), 400 to (false to true), 400 to (true to true), 40 to (true to true)), tones.map { it.hz to (it.left to it.right) })
        assertEquals(steps.size, steps.map { it.label }.toSet().size)
    }

    @Test fun `radio has FM and AM`() =
        assertEquals(listOf("radio:fm" to "FM radio", "radio:am" to "AM radio"), Survey(null, emptyList()).steps(SectionId.RADIO, null).map { it.id to it.label })

    @Test fun `drive, apps and notes are one step each`() =
        assertEquals(
            listOf(listOf("drive"), listOf("apps"), listOf("notes")),
            listOf(SectionId.DRIVE, SectionId.APPS, SectionId.NOTES).map { s -> Survey(null, emptyList()).steps(s, null).map { it.id } },
        )

    @Test fun `the fixed sections have no touch tests whatever the id, and unknown ones have no steps`() {
        val survey = Survey(cts, emptyList())
        for (s in fixed) {
            assertFalse(s.isRun)
            assertTrue(s.value, survey.steps(s, cts).none { it is Step.Touch })
            assertEquals(survey.steps(s, null), survey.steps(s, cts))
        }
        assertTrue(survey.sections().filter { it !in fixed }.all { it.isRun })
        assertEquals(emptyList<Step>(), survey.steps(SectionId("run:nope"), cts))
    }

    @Test fun `labels name no car and say which side is meant`() {
        val steps = Survey(cts, emptyList()).steps(SectionId.CURRENT, null)
        assertTrue(steps.none { it.label.contains("Cadillac", true) || it.label.contains("CTS", true) })
        assertTrue(steps.first { it.id == "body:door_front_left" }.label.contains("as the driver sits"))
        assertTrue(steps.first { it.id == "button:seat_heat_right" }.label.contains("as the driver sits"))
    }
}
