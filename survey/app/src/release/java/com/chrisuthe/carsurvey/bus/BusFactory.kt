package com.chrisuthe.carsurvey.bus

import android.content.Context
import com.chrisuthe.carsurvey.core.Bus

object BusFactory {
    /** Null if this is not a head unit. */
    fun create(context: Context, problem: (String) -> Unit): Bus? =
        if (SyuBus.isAvailable(context)) SyuBus(context, problem) else null
}
