package com.forwarderagent.companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restores periodic inbox scans and retries pending uploads after device reboot or app update. */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        Context app = context.getApplicationContext();
        if (!Prefs.connected(app)) return;
        Jobs.ensurePeriodic(app);
        if (Prefs.autoForward(app) && !Prefs.authFailed(app) && Db.get(app).pendingCount() > 0) {
            Jobs.scheduleRetry(app);
        }
    }
}
