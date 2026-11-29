package com.chrisuthe.carsurvey.bus

import android.content.Context
import com.chrisuthe.carsurvey.core.Bus

object BusFactory {
    /** A fake car where there is no real one. */
    fun create(context: Context, problem: (String) -> Unit): Bus? {
        FakeBus.latest = null
        Thread.sleep(FakeBus.slowMs)
        return if (SyuBus.isAvailable(context)) SyuBus(context, problem) else FakeBus().also { FakeBus.latest = it }
    }
}
