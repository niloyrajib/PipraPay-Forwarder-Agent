package com.forwarderagent.companion;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/** Persistent outbox: every SMS is stored here first, then uploaded, so nothing is lost offline. */
final class Db extends SQLiteOpenHelper {

    static final int PENDING = 0;
    static final int SENT = 1;
    static final int REJECTED = 2;
    static final int FAILED = 3;

    static final class Row {
        long id;
        String sender;
        String body;
        String note;
        int sim;
        int status;
        int attempts;
        long ts;
        long updated;
    }

    private static Db instance;

    static synchronized Db get(Context c) {
        if (instance == null) instance = new Db(c.getApplicationContext());
        return instance;
    }

    private Db(Context c) {
        super(c, "outbox.db", null, 1);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE outbox ("
                + "_id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "uid TEXT NOT NULL UNIQUE,"
                + "sender TEXT, body TEXT, sim INTEGER, ts INTEGER,"
                + "status INTEGER NOT NULL DEFAULT 0,"
                + "attempts INTEGER NOT NULL DEFAULT 0,"
                + "note TEXT, updated INTEGER)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // single schema version so far
    }

    /** Same sender + same text means the same message, whether it came from the broadcast or the inbox scan. */
    static String uid(String sender, String body) {
        return Prefs.norm(sender) + "|" + sha1(body == null ? "" : body);
    }

    private static String sha1(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }

    /** @return true if newly queued, false if this message is already known. */
    synchronized boolean enqueue(String sender, String body, int sim, long ts) {
        ContentValues v = new ContentValues();
        v.put("uid", uid(sender, body));
        v.put("sender", sender);
        v.put("body", body);
        v.put("sim", sim);
        v.put("ts", ts);
        v.put("status", PENDING);
        v.put("attempts", 0);
        v.put("updated", System.currentTimeMillis());
        return getWritableDatabase().insertWithOnConflict("outbox", null, v,
                SQLiteDatabase.CONFLICT_IGNORE) != -1;
    }

    synchronized List<Row> pending(int limit) {
        return query("status = " + PENDING, "ts ASC", limit);
    }

    synchronized List<Row> recent(int limit) {
        return query(null, "updated DESC", limit);
    }

    private List<Row> query(String where, String order, int limit) {
        List<Row> out = new ArrayList<>();
        Cursor c = getReadableDatabase().query("outbox",
                new String[]{"_id", "sender", "body", "sim", "ts", "status", "attempts", "note", "updated"},
                where, null, null, null, order, String.valueOf(limit));
        try {
            while (c.moveToNext()) {
                Row r = new Row();
                r.id = c.getLong(0);
                r.sender = c.getString(1);
                r.body = c.getString(2);
                r.sim = c.getInt(3);
                r.ts = c.getLong(4);
                r.status = c.getInt(5);
                r.attempts = c.getInt(6);
                r.note = c.getString(7);
                r.updated = c.getLong(8);
                out.add(r);
            }
        } finally {
            c.close();
        }
        return out;
    }

    synchronized void mark(long id, int status, String note) {
        ContentValues v = new ContentValues();
        v.put("status", status);
        v.put("note", note);
        v.put("updated", System.currentTimeMillis());
        getWritableDatabase().update("outbox", v, "_id = ?", new String[]{String.valueOf(id)});
    }

    /** Records a failed attempt; gives up (FAILED) after maxAttempts. */
    synchronized void noteAttempt(long id, String note, int maxAttempts) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("UPDATE outbox SET attempts = attempts + 1, note = ?, updated = ? WHERE _id = ?",
                new Object[]{note, System.currentTimeMillis(), id});
        db.execSQL("UPDATE outbox SET status = " + FAILED + " WHERE _id = ? AND attempts >= ? AND status = "
                + PENDING, new Object[]{id, maxAttempts});
    }

    synchronized int count(int status) {
        Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM outbox WHERE status = ?",
                new String[]{String.valueOf(status)});
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    synchronized int pendingCount() {
        return count(PENDING);
    }

    /** Moves FAILED items back to the queue (used by the "Sync now" button). */
    synchronized void retryFailed() {
        getWritableDatabase().execSQL("UPDATE outbox SET status = " + PENDING + ", attempts = 0 WHERE status = "
                + FAILED);
    }

    synchronized void clear() {
        getWritableDatabase().delete("outbox", null, null);
    }

    /** Housekeeping: drop delivered rows older than 90 days. */
    synchronized void purgeOld() {
        long cutoff = System.currentTimeMillis() - 90L * 24 * 60 * 60 * 1000;
        getWritableDatabase().delete("outbox", "status != " + PENDING + " AND updated < ?",
                new String[]{String.valueOf(cutoff)});
    }
}
