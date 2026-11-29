package com.chrisuthe.carsurvey

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.io.File

class SurveyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Recorder.attach(this)
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (_: Throwable) {
            "?"
        }
        val file = File(Recorder.filesDir(this), "crash.txt")
        Thread.setDefaultUncaughtExceptionHandler(
            CrashLog(file, version, Thread.getDefaultUncaughtExceptionHandler()),
        )
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = Recorder.policy.onActivityStarted()
            override fun onActivityStopped(activity: Activity) = Recorder.policy.onActivityStopped()
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
