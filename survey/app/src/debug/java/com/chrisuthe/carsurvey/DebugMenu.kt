package com.chrisuthe.carsurvey

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import com.chrisuthe.carsurvey.bus.FakeBus
import com.chrisuthe.carsurvey.ui.Btn
import com.chrisuthe.carsurvey.ui.FingerButton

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
            "Click SEND and UNDO without a finger" to { clickThem(activity.window.decorView) },
            "The next engine takes ${if (FakeBus.slowMs == 0L) 20 else 0} s" to {
                FakeBus.slowMs = if (FakeBus.slowMs == 0L) 20_000 else 0
            },
        )
        choose(activity, items.map { it.first }) { items[it].second() }
    }

    /** Does in the fake car what the step asks for. */
    fun stepButton(stepId: String): Btn? =
        FakeBus.latest?.let { fake -> Btn("DEBUG: do it") { fake.physical(stepId) } }

    /** In every way that does not need one. Nothing may be pressed by that. */
    private fun clickThem(v: View) {
        if (v is ViewGroup) for (i in 0 until v.childCount) clickThem(v.getChildAt(i))
        if (v !is FingerButton) return
        val said = listOf(
            v.performClick(), v.callOnClick(), v.performLongClick(), v.requestFocus(),
            v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null),
            v.performAccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, null),
            v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)),
            v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)),
        )
        Log.i("CarSurvey", "clicked ${v.text}: $said")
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
