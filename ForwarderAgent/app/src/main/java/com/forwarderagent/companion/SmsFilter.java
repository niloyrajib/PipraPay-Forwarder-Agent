package com.forwarderagent.companion;

import android.content.Context;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Validates allowed payment senders, EBL PLC "credited with BDT XXXX", and Order Amount matching. */
final class SmsFilter {

    private static final Pattern CREDITED_BDT = Pattern.compile(
            "credited\\s+with\\s+bdt\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern ANY_BDT = Pattern.compile(
            "\\b(?:bdt|tk)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)",
            Pattern.CASE_INSENSITIVE);

    private SmsFilter() {}

    static boolean isEbl(String sender) {
        return "ebl plc".equals(Prefs.norm(sender));
    }

    static Double parseCreditedBdt(String body) {
        if (body == null) return null;
        Matcher m = CREDITED_BDT.matcher(body);
        if (!m.find()) return null;
        return parsePositive(m.group(1));
    }

    static Double parseAnyBdt(String body) {
        Double credited = parseCreditedBdt(body);
        if (credited != null) return credited;
        if (body == null) return null;
        Matcher m = ANY_BDT.matcher(body);
        if (!m.find()) return null;
        return parsePositive(m.group(1));
    }

    static Double parseOrderAmount(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        return parsePositive(raw.trim());
    }

    private static Double parsePositive(String raw) {
        if (raw == null) return null;
        try {
            double v = Double.parseDouble(raw.replace(",", "").trim());
            return (!Double.isNaN(v) && !Double.isInfinite(v) && v > 0) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String formatBdt(double amount) {
        return String.format(Locale.US, "%,.2f", amount);
    }

    static boolean shouldAcceptMessage(Context c, String sender, String body) {
        if (sender == null || body == null || !Prefs.isAllowedSender(c, sender)) {
            return false;
        }
        boolean ebl = isEbl(sender);
        Double detected = ebl ? parseCreditedBdt(body) : parseAnyBdt(body);
        if (ebl && detected == null) {
            return false;
        }
        Double expected = parseOrderAmount(Prefs.expectedOrderAmount(c));
        if (expected != null) {
            if (detected == null) return false;
            return Math.round(detected * 100.0) == Math.round(expected * 100.0);
        }
        return true;
    }
}
