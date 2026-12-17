package com.forwarderagent.companion;

import android.content.Context;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/** Drains the outbox to the server. Safe to call from any background thread. */
final class Uploader {

    static final int MAX_ATTEMPTS = 30;
    private static final ReentrantLock LOCK = new ReentrantLock();

    private Uploader() {}

    static int flush(Context ctx) {
        return flush(ctx, false);
    }

    /**
     * @param quick short timeouts, few rows, and don't wait for another flush already running
     *              (used from the SMS broadcast, which must finish quickly)
     * @return how many messages are still waiting (0 = all done)
     */
    static int flush(Context ctx, boolean quick) {
        Context c = ctx.getApplicationContext();
        Db db = Db.get(c);
        if (quick) {
            if (!LOCK.tryLock()) return db.pendingCount();
        } else {
            LOCK.lock();
        }
        try {
            if (!Prefs.connected(c) || Prefs.authFailed(c)) return db.pendingCount();

            String base = Prefs.baseUrl(c);
            String token = Prefs.token(c);

            List<Db.Row> rows = db.pending(quick ? 10 : 100);
            for (Db.Row r : rows) {
                try {
                    Api.Result res = Api.sendSms(base, token, "fa-" + r.id, r.sender, r.body, r.sim, r.ts, quick);
                    switch (res.outcome) {
                        case OK:
                            db.mark(r.id, Db.SENT, "Delivered");
                            break;
                        case DUPLICATE:
                            db.mark(r.id, Db.SENT, res.message);
                            break;
                        case REJECTED:
                            db.mark(r.id, Db.REJECTED, res.message);
                            break;
                        case AUTH_FAILED:
                            Prefs.setAuthFailed(c, true);
                            return db.pendingCount();
                        default: // RETRY: the server is up but refused for now
                            db.noteAttempt(r.id, res.message, MAX_ATTEMPTS);
                            return db.pendingCount();
                    }
                } catch (Api.BadReplyException e) {
                    // This one message got a garbage reply; don't let it block the rest of the queue.
                    db.noteAttempt(r.id, e.getMessage(), MAX_ATTEMPTS);
                } catch (IOException e) {
                    // Offline / timeout / DNS: stop and let the job scheduler retry.
                    String why = e.getMessage() == null ? "Network error" : e.getMessage();
                    db.noteAttempt(r.id, why, MAX_ATTEMPTS);
                    return db.pendingCount();
                }
            }
            if (!quick) db.purgeOld();
            return db.pendingCount();
        } finally {
            LOCK.unlock();
        }
    }
}
