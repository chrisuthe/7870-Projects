package com.android.wk2sleeptest;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Telephony;
import android.telephony.SmsMessage;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Any text wakes a hold: "hold 120" holds 120 s (at most 900), anything else 30 s.
 * Telephony's own wake lock lasts about 3 s, so the hold's wake lock is taken here,
 * before onReceive returns. The sender and the text are not logged.
 */
public class SmsReceiver extends BroadcastReceiver {
    private static final Pattern HOLD = Pattern.compile("(?i)\\bhold\\s+(\\d{1,4})");

    @Override public void onReceive(Context c, Intent i) {
        StringBuilder body = new StringBuilder();
        try {
            for (SmsMessage m : Telephony.Sms.Intents.getMessagesFromIntent(i)) {
                if (m != null && m.getMessageBody() != null) body.append(m.getMessageBody());
            }
        } catch (Throwable ignored) {}
        int secs = 30;
        Matcher h = HOLD.matcher(body);
        if (h.find()) secs = Math.min(Integer.parseInt(h.group(1)), 900);
        Log2.w(c, "SMS received (" + body.length() + " chars)");
        SleepTestService.start(c);
        Hold.run(c, "sms", secs);
    }
}
