package com.android.wk2sleeptest;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Keeps the unit awake for a while with a partial wake lock, logging a tick every 5 s,
 * and does one network check, to show the unit can do real work after a wake.
 */
final class Hold {
    private static final long TICK_MS = 5000;
    private static Handler handler;

    private static synchronized Handler handler() {
        if (handler == null) {
            HandlerThread t = new HandlerThread("hold");
            t.start();
            handler = new Handler(t.getLooper());
        }
        return handler;
    }

    /** Takes the wake lock now, on the caller's thread, so the unit cannot suspend first. */
    static void run(Context c, final String why, final int seconds) {
        final Context app = c.getApplicationContext();
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        final PowerManager.WakeLock wl =
                pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wk2sleeptest:" + why);
        wl.acquire(seconds * 1000L + 30_000L);      // safety timeout past the hold
        final long start = SystemClock.elapsedRealtime();
        final long end = start + seconds * 1000L;
        Log2.w(app, "hold " + why + ": start, " + seconds + "s");

        Handler h = handler();
        h.post(() -> Log2.w(app, "hold " + why + ": " + netCheck(app)));
        h.post(new Runnable() {
            @Override public void run() {
                long now = SystemClock.elapsedRealtime();
                if (now >= end) {
                    Log2.w(app, "hold " + why + ": done after " + (now - start) / 1000 + "s");
                    if (wl.isHeld()) wl.release();
                    return;
                }
                Log2.w(app, "hold " + why + ": tick " + (now - start) / 1000 + "s");
                handler().postDelayed(this, Math.min(TICK_MS, end - now));
            }
        });
    }

    /** The active network and one HTTPS request that carries no data of ours. */
    static String netCheck(Context app) {
        StringBuilder sb = new StringBuilder("net ");
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            if (nc == null) return sb.append("none").toString();
            sb.append(nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "cellular"
                    : nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wifi" : "other");
        } catch (Throwable t) {
            return sb.append("error ").append(t).toString();
        }
        long t0 = SystemClock.elapsedRealtime();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("https://connectivitycheck.gstatic.com/generate_204")
                    .openConnection();
            c.setConnectTimeout(10_000);
            c.setReadTimeout(10_000);
            c.setUseCaches(false);
            int code = c.getResponseCode();
            sb.append(", http ").append(code);
        } catch (Throwable t) {
            sb.append(", http failed: ").append(t.getClass().getSimpleName());
        } finally {
            if (c != null) c.disconnect();
        }
        return sb.append(" in ").append(SystemClock.elapsedRealtime() - t0).append("ms").toString();
    }

    private Hold() {}
}
