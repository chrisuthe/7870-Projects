package com.chrisuthe.carsurvey

import android.app.Activity
import com.chrisuthe.carsurvey.ui.Btn

/** Nothing in a release build. */
@Suppress("UNUSED_PARAMETER")
internal object DebugMenu {
    const val ENABLED = false
    fun open(activity: Activity) = Unit
    fun stepButton(stepId: String): Btn? = null
}
