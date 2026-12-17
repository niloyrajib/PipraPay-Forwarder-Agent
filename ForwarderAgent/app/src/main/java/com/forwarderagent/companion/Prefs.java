package com.forwarderagent.companion;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Small wrapper around SharedPreferences. */
final class Prefs {

    /** Sender IDs PipraPay 3.0.0 whitelists. Refreshed from the server after connecting. */
    static final String[] DEFAULT_SENDERS = {
            "bkash", "nagad", "16216", "upay", "tap.", "ibbl .",
            "01847-348685", "16259", "pathaopay", "telecash", "09638-900800"
    };

    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("forwarder_agent", Context.MODE_PRIVATE);
    }

    static boolean connected(Context c) {
        return !token(c).isEmpty() && !baseUrl(c).isEmpty();
    }

    static String baseUrl(Context c) { return sp(c).getString("base_url", ""); }
    static String token(Context c) { return sp(c).getString("token", ""); }
    static String deviceName(Context c) { return sp(c).getString("device_name", ""); }

    static void saveConnection(Context c, String baseUrl, String token, String deviceName) {
        sp(c).edit()
                .putString("base_url", baseUrl)
                .putString("token", token)
                .putString("device_name", deviceName)
                .putBoolean("auth_failed", false)
                .putLong("last_inbox_date", System.currentTimeMillis())
                .putLong("connected_at", System.currentTimeMillis())
                .remove("senders")
                .remove("account_name")
                .remove("account_email")
                .apply();
    }

    static void clearConnection(Context c) {
        sp(c).edit()
                .remove("base_url").remove("token").remove("device_name")
                .remove("auth_failed").remove("last_inbox_date").remove("connected_at")
                .remove("senders").remove("account_name").remove("account_email")
                .apply();
    }

    static boolean autoForward(Context c) { return sp(c).getBoolean("auto_forward", true); }
    static void setAutoForward(Context c, boolean v) { sp(c).edit().putBoolean("auto_forward", v).apply(); }

    static boolean authFailed(Context c) { return sp(c).getBoolean("auth_failed", false); }
    static void setAuthFailed(Context c, boolean v) { sp(c).edit().putBoolean("auth_failed", v).apply(); }

    /** Only messages newer than this are picked up by the inbox scan (never old history). */
    static long lastInboxDate(Context c) { return sp(c).getLong("last_inbox_date", System.currentTimeMillis()); }
    static void setLastInboxDate(Context c, long v) { sp(c).edit().putLong("last_inbox_date", v).apply(); }

    static String accountName(Context c) { return sp(c).getString("account_name", ""); }
    static String accountEmail(Context c) { return sp(c).getString("account_email", ""); }
    static void setAccount(Context c, String name, String email) {
        sp(c).edit().putString("account_name", name).putString("account_email", email).apply();
    }

    // ---- sender whitelist ----

    static void setSenders(Context c, List<String> senders) {
        JSONArray a = new JSONArray();
        for (String s : senders) a.put(s);
        sp(c).edit().putString("senders", a.toString()).apply();
    }

    static Set<String> senders(Context c) {
        Set<String> out = new HashSet<>();
        String raw = sp(c).getString("senders", "");
        if (!raw.isEmpty()) {
            try {
                JSONArray a = new JSONArray(raw);
                for (int i = 0; i < a.length(); i++) out.add(norm(a.optString(i)));
            } catch (JSONException ignored) { /* fall back to defaults */ }
        }
        if (out.isEmpty()) {
            for (String s : DEFAULT_SENDERS) out.add(norm(s));
        }
        return out;
    }

    static List<String> sendersList(Context c) {
        return new ArrayList<>(senders(c));
    }

    /** The server compares senders lower-cased and trimmed, so we do the same. */
    static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    static boolean isAllowedSender(Context c, String address) {
        return senders(c).contains(norm(address));
    }
}
