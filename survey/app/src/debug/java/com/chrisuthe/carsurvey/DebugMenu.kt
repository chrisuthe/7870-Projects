package com.chrisuthe.carsurvey

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.EditText
import com.chrisuthe.carsurvey.bus.FakeBus
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Tap
import com.chrisuthe.carsurvey.ui.Btn

/** A long press on a title. All of it needs the fake car. */
internal object DebugMenu {
    const val ENABLED = true

    fun open(activity: Activity) {
        val fake = FakeBus.latest ?: return
        val items = listOf<Pair<String, () -> Unit>>(
            "CAN id" to { choose(activity, FakeBus.IDS.map { it.toString() }) { fake.setId(FakeBus.IDS[it]) } },
            "What a press does (now ${fake.press})" to {
                choose(activity, FakeBus.Press.entries.map { it.name }) { fake.press = FakeBus.Press.entries[it] }
            },
            (if (fake.gone) "Vendor back" else "Vendor gone") to { fake.gone = !fake.gone },
            "Vendor back in 5 s" to { Handler(Looper.getMainLooper()).postDelayed({ fake.gone = false }, 5_000) },
            "Disconnect for 3 s" to { fake.blink() },
            "Move code..." to { ask(activity) { fake.move(it) } },
            "One press, in a section" to { press() },
            "The next engine takes ${if (FakeBus.slowMs == 0L) 20 else 0} s" to {
                FakeBus.slowMs = if (FakeBus.slowMs == 0L) 20_000 else 0
            },
        )
        choose(activity, items.map { it.first }) { items[it].second() }
    }

    /** Does in the fake car what the step asks for. */
    fun stepButton(stepId: String): Btn? =
        FakeBus.latest?.let { fake -> Btn("DEBUG: do it") { fake.physical(stepId) } }

    /** What there is to recover from is made by pressing, and then killing the app. */
    private fun press() = Recorder.startSection(SectionId.CURRENT) {
        Handler(Looper.getMainLooper()).postDelayed({
            val engine = Recorder.current
            val test = engine?.state?.profile?.touches?.firstOrNull()
            val id = engine?.state?.id
            if (engine != null && test != null && id != null) {
                val tap = Tap(-1, SectionId.CURRENT, id)
                engine.confirm(Confirm.entries.toSet(), tap)
                engine.touch(test, tap)
            }
        }, 1_500)
    }

    private fun choose(activity: Activity, items: List<String>, on: (Int) -> Unit) {
        AlertDialog.Builder(activity).setItems(items.toTypedArray()) { _, i -> on(i) }.show()
    }

    private fun ask(activity: Activity, on: (Int) -> Unit) {
        val field = EditText(activity).apply { inputType = InputType.TYPE_CLASS_NUMBER }
        AlertDialog.Builder(activity).setView(field)
            .setPositiveButton("Move") { _, _ -> field.text.toString().toIntOrNull()?.let(on) }.show()
    }
}
