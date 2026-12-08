package com.android.wk2sleeptest;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** An exact RTC_WAKEUP alarm chain: each alarm logs how late it was, holds 10 s and re-arms. */
public class AlarmReceiver extends BroadcastReceiver {
    private static final String PREFS = "sleeptest";
    private static final String KEY_MIN = "rtc_minutes";
    static final int DEFAULT_MINUTES = 15;

    @Override public void onReceive(Context c, Intent i) {
        long due = i.getLongExtra("due", 0);
        long late = due == 0 ? -1 : (System.currentTimeMillis() - due) / 1000;
        Log2.w(c, "RTC alarm fired, " + late + "s after it was due");
        SleepTestService.start(c);
        schedule(c);
        Hold.run(c, "rtc", 10);
    }

    static int minutes(Context c) {
        return c.getSharedPreferences(PREFS, 0).getInt(KEY_MIN, DEFAULT_MINUTES);
    }

    static void setMinutes(Context c, int min) {
        c.getSharedPreferences(PREFS, 0).edit().putInt(KEY_MIN, min).apply();
        if (min > 0) schedule(c); else cancel(c);
    }

    /** Replaces any pending alarm with one due in minutes(c) minutes. */
    static void schedule(Context c) {
        int min = minutes(c);
        if (min <= 0) return;
        long due = System.currentTimeMillis() + min * 60_000L;
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due, pending(c, due));
        Log2.w(c, "RTC alarm set for " + min + " min from now");
    }

    static void cancel(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.cancel(pending(c, 0));
        Log2.w(c, "RTC alarms off");
    }

    private static PendingIntent pending(Context c, long due) {
        Intent i = new Intent(c, AlarmReceiver.class).putExtra("due", due);
        return PendingIntent.getBroadcast(c, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
