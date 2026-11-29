package com.chrisuthe.carsurvey

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.StepKind
import com.chrisuthe.carsurvey.core.Tap
import com.chrisuthe.carsurvey.core.TouchTest
import com.chrisuthe.carsurvey.core.Trouble
import com.chrisuthe.carsurvey.flow.Car
import com.chrisuthe.carsurvey.flow.Device
import com.chrisuthe.carsurvey.flow.Flow
import com.chrisuthe.carsurvey.flow.Permissions

/** Where the tester is, for as long as the process lives. Only used on the main thread. */
internal object Session {
    private val car = object : Car {
        override val state: EngineState? get() = Recorder.current?.state
        override val trouble: Set<Trouble> get() = Recorder.trouble
        override val logProblems: List<String> get() = Recorder.logProblems
        override fun start(section: SectionId, onOutcome: (StartOutcome) -> Unit) = Recorder.startSection(section, onOutcome)
        override fun cancelStart() = Recorder.cancelStart()
        override fun end() = Recorder.endSection()
        override fun step(stepId: String, kind: StepKind, text: String) {
            Recorder.current?.step(stepId, kind, text)
        }

        override fun fullRaw(on: Boolean) {
            Recorder.current?.setFullRaw(on)
        }

        override fun touched() {
            Recorder.current?.touched()
        }

        override fun powerCycled() {
            Recorder.current?.testerPowerCycled()
        }

        override fun confirm(items: Set<Confirm>, tap: Tap) {
            Recorder.current?.confirm(items, tap)
        }

        override fun speed(mps: Float, accuracyM: Float?) {
            Recorder.current?.onGps(mps, accuracyM)
        }

        override fun sendPress(test: TouchTest, tap: Tap) {
            Recorder.current?.touch(test, tap)
        }

        override fun sendUndo(test: TouchTest, tap: Tap) {
            Recorder.current?.undo(test, tap)
        }

        override fun keepStopped(section: SectionId) {
            Recorder.current?.keepStopped(section)
        }
    }

    private val permissions = object : Permissions {
        override val notifications: Boolean
            get() = Build.VERSION.SDK_INT >= 33 && missing("android.permission.POST_NOTIFICATIONS")
        override val location: Boolean get() = missing(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private val device by lazy { Device(Gps(Recorder.app, Recorder::problem), Tones(Recorder.app, Recorder::problem), UsageReport(Recorder.app, Recorder::problem), Exporter(Recorder.app)) }

    val flow: Flow by lazy { Flow(car, Recorder.store, permissions, device, SystemClock::elapsedRealtime) }

    private fun missing(permission: String) =
        Recorder.app.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
}
