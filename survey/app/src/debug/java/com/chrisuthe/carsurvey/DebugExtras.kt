package com.chrisuthe.carsurvey

import android.content.Context
import android.content.Intent
import com.chrisuthe.carsurvey.bus.FakeBus
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.Engine
import com.chrisuthe.carsurvey.core.SectionId

/**
 * Extras of the launcher intent, until there is a debug menu. Only the section can be started and ended this
 * way on a real head unit; all that could reach a send needs the fake car.
 */
object DebugExtras {
    fun handle(context: Context, intent: Intent) {
        intent.getStringExtra("section")?.let { Recorder.startSection(context, SectionId(it)) }
        val engine = Recorder.current // Even one that is shutting down, for which getAsync would wait.
        if (engine != null) apply(engine, intent) else Recorder.getAsync(context) { if (it != null) apply(it, intent) }
    }

    private fun apply(engine: Engine, intent: Intent) {
        if (intent.hasExtra("end")) engine.endSection()
        val fake = FakeBus.latest ?: return
        intent.getStringExtra("fake")?.let { fake.press = FakeBus.Press.valueOf(it) }
        intent.getIntExtra("id", 0).takeIf { it != 0 }?.let(fake::setId)
        if (intent.hasExtra("disconnect")) fake.disconnect()
        if (intent.hasExtra("reconnect")) fake.reconnect()
        val key = intent.getStringExtra("press") ?: return
        val test = engine.state.profile?.touches?.firstOrNull { it.key == key } ?: return
        engine.confirm(Confirm.entries.toSet())
        engine.touch(test)
    }
}
