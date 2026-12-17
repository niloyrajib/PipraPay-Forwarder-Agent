package com.forwarderagent.companion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Re-arms the background jobs after a reboot or app update. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Prefs.connected(context)) return;
        Jobs.ensurePeriodic(context);
        if (Db.get(context).pendingCount() > 0) Jobs.scheduleRetry(context);
    }
}
