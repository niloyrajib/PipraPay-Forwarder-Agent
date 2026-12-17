import { Api, BadReplyException, NetworkException } from './api';
import { Db, OutboxStatus } from './db';
import { Prefs } from './prefs';

export const MAX_ATTEMPTS = 30;

let flushing = false;

export const Uploader = {
  async flush(quick = false): Promise<number> {
    if (flushing) {
      return Db.pendingCount();
    }
    flushing = true;
    try {
      if (!Prefs.connected() || Prefs.authFailed()) {
        return Db.pendingCount();
      }

      const base = Prefs.baseUrl();
      const token = Prefs.token();
      const rows = Db.pending(quick ? 10 : 100);

      for (const r of rows) {
        try {
          const res = await Api.sendSms(
            base,
            token,
            `fa-${r.id}`,
            r.sender,
            r.body,
            r.sim,
            r.ts,
            quick
          );

          switch (res.outcome) {
            case 'OK':
              Db.mark(r.id, OutboxStatus.SENT, 'Delivered');
              break;
            case 'DUPLICATE':
              Db.mark(r.id, OutboxStatus.SENT, res.message);
              break;
            case 'REJECTED':
              Db.mark(r.id, OutboxStatus.REJECTED, res.message);
              break;
            case 'AUTH_FAILED':
              Prefs.setAuthFailed(true);
              return Db.pendingCount();
            default:
              Db.noteAttempt(r.id, res.message, MAX_ATTEMPTS);
              return Db.pendingCount();
          }
        } catch (err) {
          if (err instanceof BadReplyException) {
            Db.noteAttempt(r.id, err.message, MAX_ATTEMPTS);
          } else if (err instanceof NetworkException) {
            Db.noteAttempt(r.id, err.message || 'Network error', MAX_ATTEMPTS);
            return Db.pendingCount();
          } else {
            const msg = err instanceof Error ? err.message : 'Network error';
            Db.noteAttempt(r.id, msg, MAX_ATTEMPTS);
            return Db.pendingCount();
          }
        }
      }

      if (!quick) Db.purgeOld();
      return Db.pendingCount();
    } finally {
      flushing = false;
    }
  },
};
