package com.chrisuthe.carsurvey

import android.app.Application
import java.io.File

class SurveyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (_: Throwable) {
            "?"
        }
        val file = File(Recorder.filesDir(this), "crash.txt")
        Thread.setDefaultUncaughtExceptionHandler(
            CrashLog(file, version, Thread.getDefaultUncaughtExceptionHandler()),
        )
    }
}
