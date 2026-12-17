package com.forwarderagent.companion;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Client for the PipraPay 3.0.0 "companion" endpoint.
 */
final class Api {

    enum Outcome { OK, DUPLICATE, REJECTED, AUTH_FAILED, RETRY }

    static final class BadReplyException extends IOException {
        BadReplyException(String message) {
            super(message);
        }
    }

    static final class Result {
        final Outcome outcome;
        final String message;
        Result(Outcome outcome, String message) {
            this.outcome = outcome;
            this.message = message;
        }
    }

    static final class ApiException extends Exception {
        final String title;
        ApiException(String title, String message) {
            super(message);
            this.title = title;
        }
    }

    private Api() {}

    static String normalizeBase(String input) {
        String s = input == null ? "" : input.trim();
        if (s.isEmpty()) return "";
        if (!s.toLowerCase().startsWith("http://") && !s.toLowerCase().startsWith("https://")) {
            s = "https://" + s;
        }
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static String login(String base, String otp, String name, String model,
                        String androidLevel, String appVersion) throws IOException, ApiException {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("action-companion", "login");
        f.put("onetimepassword", otp.trim());
        f.put("name", name);
        f.put("model", model);
        f.put("android_level", androidLevel);
        f.put("app_version", appVersion);
        JSONObject j = post(base, f);
        if (isOk(j)) {
            String token = j.optString("token", "");
            if (!token.isEmpty()) return token;
        }
        throw new ApiException(j.optString("title", "Login failed"),
                j.optString("message", "The server did not accept this one-time password."));
    }

    static JSONObject accountInfo(String base, String token) throws IOException, ApiException {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("action-companion", "account-information");
        f.put("token", token);
        JSONObject j = post(base, f);
        if (isOk(j)) return j;
        throw new ApiException(j.optString("title", "Request failed"),
                j.optString("message", "Could not load account information."));
    }

    static List<String> senders(String base, String token) throws IOException, ApiException {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("action-companion", "sms-transmit-sender");
        f.put("token", token);
        JSONObject j = post(base, f);
        if (!isOk(j)) {
            throw new ApiException(j.optString("title", "Request failed"),
                    j.optString("message", "Could not load sender list."));
        }
        List<String> out = new ArrayList<>();
        JSONArray a = j.optJSONArray("senders");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                String s = a.optString(i, "");
                if (!s.isEmpty()) out.add(s);
            }
        }
        return out;
    }

    static Result sendSms(String base, String token, String id, String sender, String message,
                          int simSlot, long timestampMillis, boolean quick) throws IOException {
        JSONArray list = new JSONArray();
        JSONObject item = new JSONObject();
        try {
            item.put("id", id);
            item.put("sender", sender);
            item.put("message", message);
            item.put("simSlot", String.valueOf(simSlot));
            item.put("timestamp", String.valueOf(timestampMillis));
        } catch (JSONException e) {
            throw new IOException(e);
        }
        list.put(item);

        Map<String, String> f = new LinkedHashMap<>();
        f.put("action-companion", "sms-transmit-bulk");
        f.put("token", token);
        f.put("sms_list", list.toString());
        JSONObject j = post(base, f, quick ? 8000 : 15000, quick ? 10000 : 30000);

        if (isOk(j)) return new Result(Outcome.OK, j.optString("message", "Delivered"));

        String title = j.optString("title", "");
        String msg = j.optString("message", title);
        String lower = title.toLowerCase();
        if (lower.contains("authentication")) return new Result(Outcome.AUTH_FAILED, msg);
        if (lower.contains("duplicate")) return new Result(Outcome.DUPLICATE, "Already on server");
        if (lower.contains("invalid or unknown")) {
            return new Result(Outcome.REJECTED, "Server could not read this message");
        }
        return new Result(Outcome.RETRY, title.isEmpty() ? msg : title);
    }

    static void deleteData(String base, String token, boolean stored, boolean used, boolean error)
            throws IOException, ApiException {
        Map<String, String> f = new LinkedHashMap<>();
        f.put("action-companion", "delete-sms-data");
        f.put("token", token);
        f.put("stored", stored ? "yes" : "no");
        f.put("used", used ? "yes" : "no");
        f.put("error", error ? "yes" : "no");
        JSONObject j = post(base, f);
        if (!isOk(j)) {
            throw new ApiException(j.optString("title", "Request failed"),
                    j.optString("message", "Could not delete data."));
        }
    }

    private static boolean isOk(JSONObject j) {
        return "true".equalsIgnoreCase(j.optString("status", ""));
    }

    private static JSONObject post(String base, Map<String, String> form) throws IOException {
        return post(base, form, 15000, 30000);
    }

    private static JSONObject post(String base, Map<String, String> form, int connectMs, int readMs)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                    .append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
        }
        byte[] body = sb.toString().getBytes(StandardCharsets.UTF_8);

        HttpURLConnection c = (HttpURLConnection) new URL(base + "/").openConnection();
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.setDoOutput(true);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "ForwarderAgent/1.0 (Android)");
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream os = c.getOutputStream()) {
                os.write(body);
            }

            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                throw new IOException("The server redirected to " + (loc == null ? "another address" : loc)
                        + ". Use that exact address as the Site URL (check http/https and www).");
            }

            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = in == null ? "" : readAll(in);

            int start = text.indexOf('{');
            if (start >= 0) {
                try {
                    Object o = new JSONTokener(text.substring(start)).nextValue();
                    if (o instanceof JSONObject) return (JSONObject) o;
                } catch (JSONException ignored) { }
            }
            throw new BadReplyException("Unexpected reply from the server (HTTP " + code
                    + "). Check that the Site URL is your PipraPay root address.");
        } finally {
            c.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > 1024 * 1024) break;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
