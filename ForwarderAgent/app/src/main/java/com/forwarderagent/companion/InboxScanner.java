package com.forwarderagent.companion;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.Telephony;

/**
 * Safety net for messages the live broadcast missed (phone off, app force-stopped, OEM task killer).
 * Only looks at messages that arrived AFTER the device was connected, so old payment history is never
 * pushed to PipraPay (an old "received Tk 500" SMS could otherwise be matched to a new pending order).
 */
final class InboxScanner {

    private InboxScanner() {}

    /** @return number of newly queued messages. */
    static int scan(Context c) {
        if (!Prefs.connected(c) || !Prefs.autoForward(c)) return 0;
        if (c.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return 0;

        long since = Prefs.lastInboxDate(c);
        long maxDate = since;
        int added = 0;
        Db db = Db.get(c);

        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(Telephony.Sms.Inbox.CONTENT_URI, null,
                    "date > ?", new String[]{String.valueOf(since)}, "date ASC");
            if (cur == null) return 0;
            int iAddr = cur.getColumnIndex("address");
            int iBody = cur.getColumnIndex("body");
            int iDate = cur.getColumnIndex("date");
            int iSub = cur.getColumnIndex("sub_id");
            if (iAddr < 0 || iBody < 0 || iDate < 0) return 0;

            while (cur.moveToNext()) {
                String addr = cur.getString(iAddr);
                String body = cur.getString(iBody);
                long date = cur.getLong(iDate);
                if (date > maxDate) maxDate = date;
                if (addr == null || body == null || !Prefs.isAllowedSender(c, addr)) continue;
                int sim = iSub >= 0 ? Sim.slotFromSubscription(c, cur.getInt(iSub)) : 1;
                if (db.enqueue(addr, body, sim, date)) added++;
            }
        } catch (RuntimeException ignored) {
            // provider unavailable on this device: nothing we can do
        } finally {
            if (cur != null) cur.close();
        }
        if (maxDate > since) Prefs.setLastInboxDate(c, maxDate);
        return added;
    }
}
