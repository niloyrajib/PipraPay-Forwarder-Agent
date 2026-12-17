package com.forwarderagent.companion;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;

/** Works out which SIM slot an SMS arrived on. PipraPay expects 1 = SIM 1, anything else = SIM 2. */
final class Sim {

    private Sim() {}

    /** @return 1 or 2 (defaults to 1 when the device doesn't tell us). */
    static int slotFromIntent(Context c, Intent i) {
        int slot = i.getIntExtra("slot", -1);                                       // many OEMs
        if (slot < 0) slot = i.getIntExtra("android.telephony.extra.SLOT_INDEX", -1); // AOSP
        if (slot >= 0) return slot == 0 ? 1 : 2;

        int sub = i.getIntExtra("subscription", -1);
        if (sub < 0) sub = i.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", -1);
        return slotFromSubscription(c, sub);
    }

    static int slotFromSubscription(Context c, int subId) {
        if (subId < 0) return 1;
        if (c.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return 1;
        }
        try {
            SubscriptionManager sm = (SubscriptionManager) c.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            if (sm == null) return 1;
            SubscriptionInfo info = sm.getActiveSubscriptionInfo(subId);
            if (info == null) return 1;
            return info.getSimSlotIndex() == 0 ? 1 : 2;
        } catch (SecurityException e) {
            return 1;
        }
    }
}
