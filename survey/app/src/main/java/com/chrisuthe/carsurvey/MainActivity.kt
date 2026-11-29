package com.chrisuthe.carsurvey

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.flow.Contacts
import com.chrisuthe.carsurvey.flow.Place
import com.chrisuthe.carsurvey.flow.SavedFile
import com.chrisuthe.carsurvey.ui.AgainScreen
import com.chrisuthe.carsurvey.ui.AppsScreen
import com.chrisuthe.carsurvey.ui.BeginScreen
import com.chrisuthe.carsurvey.ui.CarScreen
import com.chrisuthe.carsurvey.ui.DetailsScreen
import com.chrisuthe.carsurvey.ui.DriveScreen
import com.chrisuthe.carsurvey.ui.DroveScreen
import com.chrisuthe.carsurvey.ui.ExportScreen
import com.chrisuthe.carsurvey.ui.FinishedRunScreen
import com.chrisuthe.carsurvey.ui.FinishedScreen
import com.chrisuthe.carsurvey.ui.HomeScreen
import com.chrisuthe.carsurvey.ui.LoadingScreen
import com.chrisuthe.carsurvey.ui.LocationScreen
import com.chrisuthe.carsurvey.ui.LookScreen
import com.chrisuthe.carsurvey.ui.MoreScreen
import com.chrisuthe.carsurvey.ui.NameScreen
import com.chrisuthe.carsurvey.ui.NoIdScreen
import com.chrisuthe.carsurvey.ui.NotYetScreen
import com.chrisuthe.carsurvey.ui.NotesScreen
import com.chrisuthe.carsurvey.ui.NotificationsScreen
import com.chrisuthe.carsurvey.ui.RawScreen
import com.chrisuthe.carsurvey.ui.RestoreScreen
import com.chrisuthe.carsurvey.ui.ResumeScreen
import com.chrisuthe.carsurvey.ui.RunStartScreen
import com.chrisuthe.carsurvey.ui.Screen
import com.chrisuthe.carsurvey.ui.SoundScreen
import com.chrisuthe.carsurvey.ui.StartingScreen
import com.chrisuthe.carsurvey.ui.StepScreen
import com.chrisuthe.carsurvey.ui.SureScreen
import com.chrisuthe.carsurvey.ui.TouchScreen
import com.chrisuthe.carsurvey.ui.UnsupportedScreen
import com.chrisuthe.carsurvey.ui.WelcomeScreen

/** Shows the screen of where the tester is. Opening it makes the engine, so that a press left open is released. */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val flow get() = Session.flow
    internal val contacts = Contacts()
    private var asked = false
    private var shownFor: Any? = null
    private var screen: Screen? = null
    private val draw: () -> Unit = { redraw() }
    private val ticker = object : Runnable {
        override fun run() {
            if (Recorder.current == null && !Recorder.unsupported) ask()
            Hub.wake()
            main.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        redraw()
    }

    override fun onStart() {
        super.onStart()
        Hub.onNews = draw
        flow.shown(true)
        screen?.cameBack()
        ask()
        main.post(ticker)
    }

    /** Something else comes to the screen: no tone goes on there. Being stopped comes a moment later. */
    override fun onPause() {
        super.onPause()
        if (!isChangingConfigurations) flow.audio.stop()
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacks(ticker)
        // After a quick reopening it is already the next one's.
        if (Hub.onNews !== draw) return
        Hub.onNews = null
        // Turning the screen leaves nothing.
        if (!isChangingConfigurations) {
            Hub.flush()
            flow.shown(false)
        }
    }

    @Deprecated("The way back on Android 12 and before, and with this target still after it")
    override fun onBackPressed() {
        if (screen?.onBack() != true) finish()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        contacts.on(event.actionMasked == MotionEvent.ACTION_DOWN, event.pointerCount)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            flow.touched()
            flow.firstTouch(event.getToolType(0), event.source, event.flags, event.pointerCount)
        }
        return super.dispatchTouchEvent(event)
    }

    /** Where the tester can give this app access to which apps were used. */
    internal fun openUsageAccess() = try {
        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
    } catch (_: Exception) { // There is none, or it may not be opened.
        flow.apps.noScreen()
    }

    /** Lets the tester choose an app that [file] is given to. */
    internal fun share(file: SavedFile) {
        val uri = Uri.parse(file.uri)
        val send = Intent(Intent.ACTION_SEND).setType(Exporter.TYPE).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(file.name, uri)
        ifThereIsAnApp { startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
    }

    /** Lets the tester choose a place for a copy of [file]. */
    internal fun choosePlace(file: SavedFile) = ifThereIsAnApp { startActivityForResult(aPlace().putExtra(Intent.EXTRA_TITLE, file.name), PLACE) }

    /** Whether there is an app for that. */
    internal val canChoosePlace: Boolean by lazy { packageManager.resolveActivity(aPlace(), 0) != null }

    private fun aPlace() = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(Exporter.TYPE)

    private fun ifThereIsAnApp(what: () -> Unit) = try {
        what()
    } catch (_: Exception) { // There is none, or it may not be opened.
        flow.export.noApp()
    }

    @Deprecated("What replaces it is not in Android itself")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code != PLACE) return
        flow.export.placed(data?.data?.toString().takeIf { result == RESULT_OK })
        redraw()
    }

    /** Asks Android for what the screen gave the reason for. Whatever the answer is, it goes on. */
    internal fun ask(permissions: Array<String>) = requestPermissions(permissions, PERMISSIONS)

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        val here = flow.place == Place.Notifications || flow.place == Place.Location
        if (code == PERMISSIONS && here && results.isNotEmpty()) flow.permissionAnswered()
        redraw()
    }

    private fun ask() {
        if (asked) return
        asked = true
        Recorder.getAsync(this) {
            asked = false
            flow.isHeadUnit = !Recorder.unsupported
            Hub.wake()
        }
    }

    /** The screen of where the tester is now, kept if it is the one that is shown. */
    internal fun redraw() {
        val place: Any = if (flow.startingLong) STARTING else flow.place
        // A step that was left and entered again is another one.
        val now = Triple(place, flow.step, flow.tests.visit)
        val s = screen
        if (s != null && now == shownFor) return s.refresh()
        shownFor = now
        show(screenOf(place))
    }

    internal fun show(s: Screen) {
        currentFocus?.let { hideKeyboard(it) }
        screen = s
        setContentView(s.view())
    }

    private fun hideKeyboard(v: View) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun screenOf(place: Any): Screen = when (place) {
        STARTING -> StartingScreen(this)
        Place.Unsupported -> UnsupportedScreen(this)
        Place.Welcome -> WelcomeScreen(this)
        Place.Notifications -> NotificationsScreen(this)
        Place.Location -> LocationScreen(this)
        Place.WhichCar -> CarScreen(this)
        Place.Details -> DetailsScreen(this)
        Place.Home -> HomeScreen(this)
        Place.More -> MoreScreen(this)
        Place.AddRun -> NameScreen(this, Place.AddRun)
        is Place.Rename -> NameScreen(this, place)
        Place.Apps -> AppsScreen(this)
        Place.Notes -> NotesScreen(this)
        is Place.NotYet -> NotYetScreen(this, place.title)
        is Place.Start -> RunStartScreen(this, place)
        is Place.Sure -> SureScreen(this, place)
        is Place.Again -> AgainScreen(this, place)
        is Place.NoId -> NoIdScreen(this, place)
        is Place.Resume -> ResumeScreen(this, place)
        is Place.FinishedRun -> FinishedRunScreen(this, place.section)
        is Place.Look -> LookScreen(this, place)
        is Place.Raw -> RawScreen(this, place)
        is Place.Begin -> BeginScreen(this, place)
        is Place.AtStep -> when (place.step) {
            is Step.Touch -> TouchScreen(this, place)
            is Step.Sound -> SoundScreen(this, place)
            is Step.Drive -> DriveScreen(this, place)
            else -> StepScreen(this, place)
        }
        is Place.Drove -> DroveScreen(this, place)
        is Place.Finished -> FinishedScreen(this, place.section)
        Place.PutBack -> RestoreScreen(this)
        Place.Export -> ExportScreen(this)
        else -> LoadingScreen(this)
    }

    internal companion object {
        val LOCATION = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        private const val TICK_MS = 200L
        private const val PERMISSIONS = 1
        private const val PLACE = 2
        private val STARTING = Any()
    }
}
