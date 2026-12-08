package com.android.wk2sleeptest;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** A boot during a parked test means a reboot or a power cut; log it and carry on. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        Log2.w(c, "BOOT_COMPLETED");
        SleepTestService.start(c);
        AlarmReceiver.schedule(c);
    }
}
