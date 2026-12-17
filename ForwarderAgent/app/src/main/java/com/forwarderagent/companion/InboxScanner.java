package com.forwarderagent.companion;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.Telephony;

/** Safety net for messages the live broadcast missed after pairing. */
final class InboxScanner {

    private InboxScanner() {}

    static int scan(Context c) {
        if (!Prefs.connected(c)) return 0;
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
                if (!SmsFilter.shouldAcceptMessage(c, addr, body)) continue;
                int sim = iSub >= 0 ? Sim.slotFromSubscription(c, cur.getInt(iSub)) : 1;
                if (db.enqueue(addr, body, sim, date)) added++;
            }
        } catch (RuntimeException ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        if (maxDate > since) Prefs.setLastInboxDate(c, maxDate);
        return added;
    }
}
