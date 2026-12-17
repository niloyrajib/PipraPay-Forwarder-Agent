package com.forwarderagent.companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.provider.Telephony;
import android.telephony.SmsMessage;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Receives incoming SMS, queues the ones from payment senders, and uploads them right away. */
public class SmsReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (intent == null || !Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(intent.getAction())) return;
        if (!Prefs.connected(context) || !Prefs.autoForward(context)) return;

        SmsMessage[] parts = Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (parts == null || parts.length == 0) return;

        // A long SMS arrives in several parts: glue them back together per sender.
        Map<String, StringBuilder> bodies = new LinkedHashMap<>();
        long ts = 0;
        for (SmsMessage m : parts) {
            if (m == null) continue;
            String from = m.getOriginatingAddress();
            if (from == null) continue;
            StringBuilder sb = bodies.get(from);
            if (sb == null) {
                sb = new StringBuilder();
                bodies.put(from, sb);
            }
            String part = m.getMessageBody();
            if (part != null) sb.append(part);
            if (ts == 0) ts = m.getTimestampMillis();
        }
        if (ts == 0) ts = System.currentTimeMillis();

        int sim = Sim.slotFromIntent(context, intent);
        boolean queued = false;
        Db db = Db.get(context);
        for (Map.Entry<String, StringBuilder> e : bodies.entrySet()) {
            if (!Prefs.isAllowedSender(context, e.getKey())) continue; // not a payment sender
            if (db.enqueue(e.getKey(), e.getValue().toString(), sim, ts)) queued = true;
        }
        if (!queued) return;

        final Context app = context.getApplicationContext();
        // Safety net first: if the quick upload below doesn't finish, a job will pick the SMS up.
        Jobs.scheduleRetry(app);

        // The broadcast must be released quickly (ordered broadcast, ~10 s budget), so the upload
        // uses short timeouts and a watchdog releases the broadcast after 8 s regardless.
        final PendingResult pending = goAsync();
        final AtomicBoolean released = new AtomicBoolean(false);
        final Handler main = new Handler(Looper.getMainLooper());
        final Runnable release = new Runnable() {
            @Override
            public void run() {
                if (released.compareAndSet(false, true)) pending.finish();
            }
        };
        main.postDelayed(release, 8000);

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Uploader.flush(app, true);
                } catch (Throwable ignored) {
                    // the scheduled job will retry
                } finally {
                    main.post(release);
                }
            }
        }, "sms-upload").start();
    }
}
