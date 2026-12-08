package com.android.wk2sleeptest;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

import java.util.Arrays;

/**
 * Keeps the process up while the unit is awake and logs what the vendor side does around
 * sleep: MAIN module codes from com.syu.ms, its sleep and ACC broadcasts, screen and
 * airplane mode changes.
 *
 * Driven from adb (the receiver needs android.permission.DUMP, which the shell holds):
 *   am broadcast -a com.android.wk2sleeptest.CTL --ei airplane 0   MAIN cmd 48: sleep airplane off (1 on)
 *   am broadcast -a com.android.wk2sleeptest.CTL --ei rtc 15        RTC alarm every 15 min (0 off)
 *   am broadcast -a com.android.wk2sleeptest.CTL --ei hold 60       stay awake 60 s now
 */
public class SleepTestService extends Service {
    static final String CTL = "com.android.wk2sleeptest.CTL";

    // com.syu.ipc wire format, as in probe/ (recovered from com.syu.air).
    private static final String TOOLKIT_DESC = "com.syu.ipc.IRemoteToolkit";
    private static final String MODULE_DESC = "com.syu.ipc.IRemoteModule";
    private static final String CB_DESC = "com.syu.ipc.IModuleCallback";
    private static final int MODULE_MAIN = 0;
    private static final int TXN_GET_MODULE = 1, TXN_CMD = 1, TXN_REGISTER = 3;

    private static final int C_SLEEP_AIRPLANE = 48;
    private static final int[] WATCH = {2, 3, 38, 43, 50, 76, 103};

    private IBinder main;
    private final Callback callback = new Callback();

    static void start(Context c) {
        c.getApplicationContext().startForegroundService(
                new Intent(c.getApplicationContext(), SleepTestService.class));
    }

    static String codeName(int code) {
        switch (code) {
            case 2: return "U_STANDBY";
            case 3: return "U_BLACK_SCREEN";
            case 38: return "U_MCU_POWER_OPTION(sleep mode)";
            case 43: return "U_ARM_SLEEP_WAKEUP";
            case 50: return "U_ACC_ON";
            case 76: return "sleep_airplane";
            case 103: return "sleeping";
            default: return "code" + code;
        }
    }

    /** Called on every start: each startForegroundService() call expects it. */
    private void goForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                "sleeptest", "Sleep test", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "sleeptest")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("WK2 sleep test running")
                .setOngoing(true)
                .build();
        startForeground(1, n);
    }

    @Override public void onCreate() {
        super.onCreate();
        goForeground();
        Log2.w(this, "service started");

        IntentFilter events = new IntentFilter();
        events.addAction("android.intent.action.ACTION_MT_COMMAND_SLEEP_IN");
        events.addAction("android.intent.action.ACTION_MT_COMMAND_SLEEP_OUT");
        events.addAction("com.syu.ms");
        events.addAction(Intent.ACTION_SCREEN_ON);
        events.addAction(Intent.ACTION_SCREEN_OFF);
        events.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
        registerReceiver(eventReceiver, events);
        registerReceiver(ctlReceiver, new IntentFilter(CTL), android.Manifest.permission.DUMP, null);

        Intent tk = new Intent("com.syu.ms.toolkit").setPackage("com.syu.ms");
        if (!bindService(tk, conn, Context.BIND_AUTO_CREATE)) {
            Log2.w(this, "toolkit bind refused");
        }
        AlarmReceiver.schedule(this);
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        goForeground();
        return START_STICKY;
    }

    @Override public void onDestroy() {
        Log2.w(this, "service destroyed");
        unregisterReceiver(eventReceiver);
        unregisterReceiver(ctlReceiver);
        unbindService(conn);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    private final BroadcastReceiver eventReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            Bundle x = i.getExtras();
            StringBuilder sb = new StringBuilder("event ").append(a);
            if (x != null) {
                for (String k : x.keySet()) sb.append(' ').append(k).append('=').append(x.get(k));
            }
            Log2.w(c, sb.toString());
        }
    };

    private final BroadcastReceiver ctlReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (i.hasExtra("airplane")) {
                int v = i.getIntExtra("airplane", 1);
                try {
                    cmd(C_SLEEP_AIRPLANE, v);
                    Log2.w(c, "ctl: sent MAIN cmd " + C_SLEEP_AIRPLANE + " {" + v + "}");
                } catch (Throwable t) {
                    Log2.w(c, "ctl: MAIN cmd " + C_SLEEP_AIRPLANE + " failed: " + t);
                }
            }
            if (i.hasExtra("rtc")) AlarmReceiver.setMinutes(c, i.getIntExtra("rtc", 0));
            if (i.hasExtra("hold")) Hold.run(c, "adb", Math.min(i.getIntExtra("hold", 30), 900));
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder svc) {
            try {
                main = getRemoteModule(svc, MODULE_MAIN);
                if (main == null) { Log2.w(SleepTestService.this, "MAIN module is null"); return; }
                for (int code : WATCH) register(main, code);
                Log2.w(SleepTestService.this, "toolkit: MAIN bound, watching " + Arrays.toString(WATCH));
            } catch (Throwable t) {
                Log2.w(SleepTestService.this, "toolkit error: " + t);
            }
        }
        @Override public void onServiceDisconnected(ComponentName n) {
            main = null;
            Log2.w(SleepTestService.this, "toolkit disconnected (com.syu.ms died?)");
        }
    };

    private IBinder getRemoteModule(IBinder toolkit, int id) throws RemoteException {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(TOOLKIT_DESC);
            d.writeInt(id);
            toolkit.transact(TXN_GET_MODULE, d, r, 0);
            r.readException();
            return r.readStrongBinder();
        } finally { d.recycle(); r.recycle(); }
    }

    private void register(IBinder module, int code) throws RemoteException {
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(MODULE_DESC);
            d.writeStrongBinder(callback);
            d.writeInt(code);
            d.writeInt(1);
            module.transact(TXN_REGISTER, d, r, 0);
            r.readException();
        } finally { d.recycle(); r.recycle(); }
    }

    private void cmd(int code, int value) throws RemoteException {
        if (main == null) throw new IllegalStateException("MAIN module not bound");
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(MODULE_DESC);
            d.writeInt(code);
            d.writeIntArray(new int[]{value});
            d.writeFloatArray(null);
            d.writeStringArray(null);
            main.transact(TXN_CMD, d, r, 0);
            r.readException();
        } finally { d.recycle(); r.recycle(); }
    }

    /** com.syu.ms calls this with each MAIN code update. */
    private final class Callback extends Binder implements IInterface {
        Callback() { attachInterface(this, CB_DESC); }

        @Override public IBinder asBinder() { return this; }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(CB_DESC);
                return true;
            }
            if (code == 1) {
                data.enforceInterface(CB_DESC);
                int c = data.readInt();
                int[] ints = data.createIntArray();
                data.createFloatArray();
                data.createStringArray();
                Log2.w(SleepTestService.this, "MAIN " + codeName(c) + " = " + Arrays.toString(ints));
                if (reply != null) reply.writeNoException();
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    }
}
