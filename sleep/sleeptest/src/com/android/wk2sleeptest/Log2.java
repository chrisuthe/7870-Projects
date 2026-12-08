package com.android.wk2sleeptest;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Logs to logcat (tag SleepTest) and to files/sleeptest.log in the app's external
 * folder, so a sleep that drops Wi-Fi ADB loses nothing.
 *
 * Each line carries elapsedRealtime (counts suspend) and uptimeMillis (stops in
 * suspend). "slept" is their difference: the total time suspended since boot. If it
 * grew between two lines, the unit was suspended in between.
 */
final class Log2 {
    static final String TAG = "SleepTest";
    private static final SimpleDateFormat CLOCK =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);

    static synchronized void w(Context c, String msg) {
        long el = SystemClock.elapsedRealtime();
        long up = SystemClock.uptimeMillis();
        String line = String.format(Locale.US, "%s el=%.1f slept=%.1f %s",
                CLOCK.format(new Date()), el / 1000.0, (el - up) / 1000.0, msg);
        Log.i(TAG, line);
        try {
            File dir = c.getApplicationContext().getExternalFilesDir(null);
            if (dir == null) return;
            File f = new File(dir, "sleeptest.log");
            if (f.length() > 4_000_000) f.renameTo(new File(dir, "sleeptest.log.1"));
            try (FileWriter fw = new FileWriter(f, true)) {
                fw.write(line);
                fw.write('\n');
            }
        } catch (Throwable t) {
            Log.w(TAG, "log file write failed: " + t);
        }
    }

    private Log2() {}
}
