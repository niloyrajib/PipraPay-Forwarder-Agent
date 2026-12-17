package com.forwarderagent.companion;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanner;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;

import org.json.JSONObject;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PERMS = 10;

    private static final int C_PRIMARY = 0xFF1A56DB;
    private static final int C_BG = 0xFFF4F6FA;
    private static final int C_TEXT = 0xFF0F172A;
    private static final int C_MUTED = 0xFF64748B;
    private static final int C_OK = 0xFF16A34A;
    private static final int C_WARN = 0xFFD97706;
    private static final int C_BAD = 0xFFDC2626;
    private static final int C_CARD = 0xFFFFFFFF;
    private static final int C_LINE = 0xFFE2E8F0;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private LinearLayout root;
    private boolean shownConnected;
    private boolean built;
    private long lastServerRefresh;

    // connect screen
    private EditText etUrl;
    private EditText etOtp;
    private EditText etName;
    private Button btnConnect;
    private TextView tvConnectStatus;

    // dashboard
    private TextView tvServer;
    private String serverSummary = "Not loaded yet";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
        sv.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(24));
        sv.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!built || Prefs.connected(this) != shownConnected || shownConnected) render();
        built = true;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdown();
    }

    private void render() {
        if (Prefs.connected(this)) showDashboard();
        else showConnect();
    }

    // ------------------------------------------------------------------ connect screen

    private void showConnect() {
        shownConnected = false;
        root.removeAllViews();
        addHeader("Forwarder Agent", "Companion app for your PipraPay server");

        LinearLayout card = card();
        card.addView(tv("Connect to your server", 18, C_TEXT, true));
        card.addView(space(4));
        card.addView(tv("In the PipraPay admin panel open Devices, tap Connect device, then scan the QR code "
                + "or type the details below.", 14, C_MUTED, false));
        card.addView(space(14));

        Button scan = button("Scan QR code", true);
        scan.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scanQr();
            }
        });
        card.addView(scan);

        TextView or = tv("or enter manually", 13, C_MUTED, false);
        or.setGravity(Gravity.CENTER);
        or.setPadding(0, dp(12), 0, dp(4));
        card.addView(or);

        etUrl = field("Site URL, e.g. https://pay.example.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etOtp = field("One-time password",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        etName = field("Device name", InputType.TYPE_CLASS_TEXT);
        etName.setText(Build.MODEL);
        card.addView(etUrl);
        card.addView(etOtp);
        card.addView(etName);
        card.addView(space(8));

        btnConnect = button("Connect", true);
        btnConnect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                connect(etUrl.getText().toString(), etOtp.getText().toString(), etName.getText().toString());
            }
        });
        card.addView(btnConnect);

        tvConnectStatus = tv("", 14, C_MUTED, false);
        tvConnectStatus.setPadding(0, dp(10), 0, 0);
        card.addView(tvConnectStatus);
        root.addView(card);

        LinearLayout info = card();
        info.addView(tv("How it works", 15, C_TEXT, true));
        info.addView(space(4));
        info.addView(tv("Payment SMS from bKash, Nagad, Rocket, EBL PLC (credited with BDT) and the other "
                + "supported senders are forwarded to your server within seconds. Messages from other "
                + "senders are ignored.", 14, C_MUTED, false));
        root.addView(info);
    }

    private void scanQr() {
        try {
            GmsBarcodeScannerOptions opts = new GmsBarcodeScannerOptions.Builder()
                    .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                    .build();
            GmsBarcodeScanner scanner = GmsBarcodeScanning.getClient(this, opts);
            scanner.startScan()
                    .addOnSuccessListener(barcode -> onQr(barcode.getRawValue()))
                    .addOnFailureListener(e -> setConnectStatus(
                            "Could not open the scanner. Enter the details manually.", C_BAD));
        } catch (Throwable t) {
            setConnectStatus("QR scanning isn't available on this phone. Enter the details manually.", C_BAD);
        }
    }

    private void onQr(String raw) {
        int i = raw == null ? -1 : raw.lastIndexOf("----");
        if (i <= 0 || i + 4 >= raw.length()) {
            setConnectStatus("That QR code isn't a PipraPay device code.", C_BAD);
            return;
        }
        String url = raw.substring(0, i).trim();
        String otp = raw.substring(i + 4).trim();
        etUrl.setText(url);
        etOtp.setText(otp);
        connect(url, otp, etName.getText().toString());
    }

    private void connect(String urlInput, String otp, String nameInput) {
        final String base = Api.normalizeBase(urlInput);
        final String password = otp == null ? "" : otp.trim();
        if (base.isEmpty() || password.isEmpty()) {
            setConnectStatus("Enter the site URL and the one-time password.", C_BAD);
            return;
        }
        final String name = TextUtils.isEmpty(nameInput == null ? "" : nameInput.trim())
                ? Build.MODEL : nameInput.trim();

        btnConnect.setEnabled(false);
        setConnectStatus("Connecting...", C_MUTED);

        final Context app = getApplicationContext();
        io.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String token = Api.login(base, password, name,
                            Build.MANUFACTURER + " " + Build.MODEL,
                            "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")",
                            appVersion());
                    Db.get(app).clear();
                    Prefs.saveConnection(app, base, token, name);
                    try {
                        Prefs.setSenders(app, Api.senders(base, token));
                    } catch (Exception ignored) {
                    }
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            Jobs.ensurePeriodic(app);
                            render();
                            ensurePermissions();
                        }
                    });
                } catch (final Api.ApiException e) {
                    failConnect(e.title + ": " + e.getMessage());
                } catch (final IOException e) {
                    failConnect("Could not reach the server. " + (e.getMessage() == null ? "" : e.getMessage()));
                } catch (final RuntimeException e) {
                    failConnect("Unexpected error: " + e);
                }
            }
        });
    }

    private void failConnect(final String msg) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (btnConnect != null) btnConnect.setEnabled(true);
                setConnectStatus(msg, C_BAD);
            }
        });
    }

    private void setConnectStatus(String msg, int color) {
        if (tvConnectStatus == null) return;
        tvConnectStatus.setText(msg);
        tvConnectStatus.setTextColor(color);
    }

    // ------------------------------------------------------------------ dashboard

    private void showDashboard() {
        shownConnected = true;
        root.removeAllViews();
        final Context c = getApplicationContext();
        final Db db = Db.get(c);

        String host = Uri.parse(Prefs.baseUrl(c)).getHost();
        addHeader("Forwarder Agent", host == null ? Prefs.baseUrl(c) : host);

        // ---- connection status
        LinearLayout status = card();
        boolean authFailed = Prefs.authFailed(c);
        TextView state = tv(authFailed ? "Disconnected by server" : "Connected",
                18, authFailed ? C_BAD : C_OK, true);
        status.addView(state);
        status.addView(space(4));
        String who = Prefs.accountName(c);
        if (!who.isEmpty() && !Prefs.accountEmail(c).isEmpty()) who += "  (" + Prefs.accountEmail(c) + ")";
        status.addView(tv("Device: " + Prefs.deviceName(c) + (who.isEmpty() ? "" : "\nAccount: " + who),
                14, C_MUTED, false));
        if (authFailed) {
            status.addView(space(8));
            status.addView(tv("The server no longer recognises this device (it may have been deleted in the "
                    + "admin panel). Disconnect and connect again with a new QR code.", 14, C_BAD, false));
        }
        root.addView(status);

        // ---- allowed senders + EBL PLC order amount check + permissions
        LinearLayout fwd = card();
        fwd.addView(tv("Receive payment SMS", 16, C_TEXT, true));
        fwd.addView(space(4));
        List<String> allowed = Prefs.sendersList(c);
        fwd.addView(tv("Allowed senders (" + allowed.size() + "): " + TextUtils.join(", ", allowed),
                13, C_MUTED, false));
        fwd.addView(space(8));
        fwd.addView(tv("EBL PLC checks \"credited with BDT XXXX\" and optional Order Amount match:",
                13, C_MUTED, false));
        final EditText etOrderAmount = field("Order Amount in BDT (optional, e.g. 1500.00)",
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etOrderAmount.setText(Prefs.expectedOrderAmount(c));
        fwd.addView(etOrderAmount);
        fwd.addView(space(8));

        LinearLayout amtRow = new LinearLayout(this);
        amtRow.setOrientation(LinearLayout.HORIZONTAL);
        Button saveAmt = button("Apply Order Amount", true);
        saveAmt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String raw = etOrderAmount.getText().toString().trim();
                if (raw.isEmpty()) {
                    Prefs.setExpectedOrderAmount(c, "");
                    toast("Order amount check cleared (accepting all valid amounts)");
                } else if (SmsFilter.parseOrderAmount(raw) == null) {
                    toast("Enter a valid positive BDT amount");
                    return;
                } else {
                    Prefs.setExpectedOrderAmount(c, raw);
                    toast("Order amount match set to BDT " + SmsFilter.formatBdt(SmsFilter.parseOrderAmount(raw)));
                }
                render();
            }
        });
        LinearLayout.LayoutParams lpSave = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpSave.setMargins(0, 0, dp(4), 0);
        amtRow.addView(saveAmt, lpSave);

        Button clearAmt = button("Clear", false);
        clearAmt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setExpectedOrderAmount(c, "");
                toast("Order amount check cleared");
                render();
            }
        });
        LinearLayout.LayoutParams lpClear = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lpClear.setMargins(dp(4), 0, 0, 0);
        amtRow.addView(clearAmt, lpClear);
        fwd.addView(amtRow);

        fwd.addView(space(10));
        boolean recv = has(Manifest.permission.RECEIVE_SMS);
        boolean read = has(Manifest.permission.READ_SMS);
        boolean phone = has(Manifest.permission.READ_PHONE_STATE);
        fwd.addView(permLine("Receive SMS (required)", recv));
        fwd.addView(permLine("Read SMS (catches missed messages)", read));
        fwd.addView(permLine("Phone state (detects SIM 1 / SIM 2)", phone));
        if (!(recv && read && phone)) {
            fwd.addView(space(8));
            Button grant = button("Grant permissions", true);
            grant.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    requestPermissions(new String[]{Manifest.permission.RECEIVE_SMS,
                            Manifest.permission.READ_SMS, Manifest.permission.READ_PHONE_STATE}, REQ_PERMS);
                }
            });
            fwd.addView(grant);
            if (Build.VERSION.SDK_INT >= 33) {
                fwd.addView(space(6));
                fwd.addView(tv("Android 13+ blocks SMS permissions for apps installed from a file. If the button "
                        + "does nothing: Settings > Apps > Forwarder Agent > menu (three dots) > "
                        + "Allow restricted settings, then try again.", 12, C_MUTED, false));
            }
        }
        if (!isIgnoringBattery()) {
            fwd.addView(space(8));
            fwd.addView(tv("Battery optimisation can stop SMS delivery on some phones. Allow Forwarder Agent to "
                    + "run in the background.", 13, C_WARN, false));
            fwd.addView(space(6));
            Button batt = button("Allow background activity", false);
            batt.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showIgnoreBatteryDialog();
                }
            });
            fwd.addView(batt);
        }
        root.addView(fwd);

        // ---- queue + Auto Sync / Manual Sync
        LinearLayout queue = card();
        final boolean autoSync = Prefs.autoForward(c);
        queue.addView(tv("Messages on this device", 16, C_TEXT, true));
        queue.addView(space(10));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int pending = db.count(Db.PENDING);
        int issues = db.count(Db.REJECTED) + db.count(Db.FAILED);
        addStat(row, String.valueOf(pending), "Waiting", pending > 0 ? C_WARN : C_TEXT);
        addStat(row, String.valueOf(db.count(Db.SENT)), "Delivered", C_OK);
        addStat(row, String.valueOf(issues), "Issues", issues > 0 ? C_BAD : C_TEXT);
        queue.addView(row);

        queue.addView(space(12));
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnAuto = button("Auto Sync", autoSync);
        btnAuto.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setAutoForward(c, true);
                if (Db.get(c).pendingCount() > 0 && !Prefs.authFailed(c)) {
                    syncNow((Button) v);
                } else {
                    toast("Auto Sync enabled — new messages will sync automatically");
                    render();
                }
            }
        });
        LinearLayout.LayoutParams lpAuto = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpAuto.setMargins(0, 0, dp(4), 0);
        modeRow.addView(btnAuto, lpAuto);

        Button btnManual = button("Manual Sync", !autoSync);
        btnManual.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setAutoForward(c, false);
                toast("Manual Sync enabled — tap Manual Sync now to send");
                render();
            }
        });
        LinearLayout.LayoutParams lpManual = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpManual.setMargins(dp(4), 0, 0, 0);
        modeRow.addView(btnManual, lpManual);
        queue.addView(modeRow);

        queue.addView(space(6));
        queue.addView(tv(autoSync
                ? "Auto Sync: automatically forwards whenever any payment SMS is received."
                : "Manual Sync: received messages wait in outbox until you tap Manual Sync now.",
                12, C_MUTED, false));

        queue.addView(space(10));
        String syncLabel = autoSync
                ? "Sync now"
                : (pending > 0 ? "Manual Sync now (" + pending + " waiting)" : "Manual Sync now");
        Button sync = button(syncLabel, true);
        sync.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                syncNow((Button) v);
            }
        });
        queue.addView(sync);
        root.addView(queue);

        // ---- server
        LinearLayout server = card();
        server.addView(tv("On the server", 16, C_TEXT, true));
        server.addView(space(6));
        tvServer = tv(serverSummary, 14, C_MUTED, false);
        server.addView(tvServer);
        server.addView(space(10));
        Button refresh = button("Refresh from server", false);
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refreshServer(true);
            }
        });
        server.addView(refresh);
        server.addView(space(8));
        Button clear = button("Clear server data...", false);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearServerData();
            }
        });
        server.addView(clear);
        root.addView(server);

        // ---- activity
        LinearLayout act = card();
        act.addView(tv("Recent activity", 16, C_TEXT, true));
        List<Db.Row> rows = db.recent(15);
        if (rows.isEmpty()) {
            act.addView(space(6));
            act.addView(tv("Nothing yet. New payment SMS will appear here.", 14, C_MUTED, false));
        }
        SimpleDateFormat fmt = new SimpleDateFormat("d MMM, HH:mm", Locale.getDefault());
        for (Db.Row r : rows) {
            act.addView(space(10));
            String label;
            int color;
            switch (r.status) {
                case Db.SENT: label = "Delivered"; color = C_OK; break;
                case Db.REJECTED: label = "Rejected"; color = C_BAD; break;
                case Db.FAILED: label = "Failed"; color = C_BAD; break;
                default: label = "Waiting"; color = C_WARN; break;
            }
            TextView head = tv(r.sender + "  -  " + label + "  -  " + fmt.format(new Date(r.ts)), 13, color, true);
            act.addView(head);
            TextView body = tv(r.body == null ? "" : r.body, 13, C_MUTED, false);
            body.setMaxLines(2);
            body.setEllipsize(TextUtils.TruncateAt.END);
            act.addView(body);
            if (r.status != Db.SENT && r.note != null && !r.note.isEmpty()) {
                act.addView(tv(r.note, 12, color, false));
            }
        }
        root.addView(act);

        Button disconnect = button("Disconnect this phone", false);
        disconnect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDisconnect();
            }
        });
        root.addView(disconnect);

        Jobs.ensurePeriodic(c);
        if (System.currentTimeMillis() - lastServerRefresh > 60000) refreshServer(false);
    }

    private void showIgnoreBatteryDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Allow the app to run in the background")
                .setMessage("To ensure payment SMS are received and auto synced immediately without being stopped by battery optimization, allow Forwarder Agent to run in the background.")
                .setNegativeButton("No", null)
                .setPositiveButton("Yes", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        requestIgnoreBattery();
                    }
                })
                .show();
    }

    private void syncNow(final Button btn) {
        btn.setEnabled(false);
        btn.setText("Syncing...");
        final Context app = getApplicationContext();
        io.execute(new Runnable() {
            @Override
            public void run() {
                Db.get(app).retryFailed();
                InboxScanner.scan(app);
                final int left = Uploader.flush(app);
                if (left > 0 && Prefs.autoForward(app) && !Prefs.authFailed(app)) Jobs.scheduleRetry(app);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        toast(left == 0 ? "All messages delivered" : left + " message(s) still waiting - will retry");
                        render();
                    }
                });
            }
        });
    }

    private void refreshServer(final boolean userInitiated) {
        final Context app = getApplicationContext();
        lastServerRefresh = System.currentTimeMillis();
        if (userInitiated && tvServer != null) tvServer.setText("Loading...");
        io.execute(new Runnable() {
            @Override
            public void run() {
                String summary;
                boolean stateChanged = false;
                String base = Prefs.baseUrl(app);
                String token = Prefs.token(app);
                try {
                    List<String> s = Api.senders(base, token);
                    if (!s.isEmpty()) Prefs.setSenders(app, s);
                    if (Prefs.authFailed(app)) {
                        Prefs.setAuthFailed(app, false);
                        stateChanged = true;
                        if (Prefs.autoForward(app) && Db.get(app).pendingCount() > 0) Jobs.scheduleRetry(app);
                    }
                    try {
                        JSONObject j = Api.accountInfo(base, token);
                        Prefs.setAccount(app, j.optString("fullname", ""), j.optString("email", ""));
                        summary = "Stored: " + j.optInt("stored_count") + "    Used: " + j.optInt("used_count")
                                + "    Errors: " + j.optInt("error_count");
                    } catch (Api.ApiException e) {
                        summary = "Counts unavailable: " + e.getMessage();
                    }
                } catch (Api.ApiException e) {
                    summary = e.title + ": " + e.getMessage();
                    if (e.title.toLowerCase(Locale.ROOT).contains("authentication")) {
                        Prefs.setAuthFailed(app, true);
                        stateChanged = true;
                    }
                } catch (IOException e) {
                    summary = "Offline - could not reach the server";
                }
                final String text = summary;
                final boolean changed = stateChanged;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        serverSummary = text;
                        if (changed) render();
                        else if (tvServer != null) tvServer.setText(text);
                    }
                });
            }
        });
    }

    private void confirmClearServerData() {
        final boolean[] checked = {false, false, false};
        new AlertDialog.Builder(this)
                .setTitle("Clear server data")
                .setMultiChoiceItems(new CharSequence[]{"Stored (approved / awaiting review)", "Used", "Errors"},
                        checked, new android.content.DialogInterface.OnMultiChoiceClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which, boolean isChecked) {
                                checked[which] = isChecked;
                            }
                        })
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        if (!checked[0] && !checked[1] && !checked[2]) {
                            toast("Nothing selected");
                            return;
                        }
                        deleteServerData(checked[0], checked[1], checked[2]);
                    }
                })
                .show();
    }

    private void deleteServerData(final boolean stored, final boolean used, final boolean error) {
        final Context app = getApplicationContext();
        io.execute(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    Api.deleteData(Prefs.baseUrl(app), Prefs.token(app), stored, used, error);
                    msg = "Deleted from the server";
                } catch (Api.ApiException e) {
                    msg = e.title + ": " + e.getMessage();
                } catch (IOException e) {
                    msg = "Could not reach the server";
                }
                final String m = msg;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        toast(m);
                        refreshServer(true);
                    }
                });
            }
        });
    }

    private void confirmDisconnect() {
        new AlertDialog.Builder(this)
                .setTitle("Disconnect this phone?")
                .setMessage("Forwarding stops and the queue on this phone is cleared. You can remove the device "
                        + "from the PipraPay admin panel too.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Disconnect", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        Context app = getApplicationContext();
                        Jobs.cancelAll(app);
                        Prefs.clearConnection(app);
                        Db.get(app).clear();
                        serverSummary = "Not loaded yet";
                        render();
                    }
                })
                .show();
    }

    // ------------------------------------------------------------------ permissions

    private boolean has(String perm) {
        return checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    private void ensurePermissions() {
        if (!has(Manifest.permission.RECEIVE_SMS) || !has(Manifest.permission.READ_SMS)
                || !has(Manifest.permission.READ_PHONE_STATE)) {
            requestPermissions(new String[]{Manifest.permission.RECEIVE_SMS,
                    Manifest.permission.READ_SMS, Manifest.permission.READ_PHONE_STATE}, REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMS) render();
    }

    private boolean isIgnoringBattery() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void requestIgnoreBattery() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
                toast("Open Settings > Battery and allow background activity for Forwarder Agent");
            }
        }
    }

    // ------------------------------------------------------------------ small UI helpers

    private String appVersion() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v == null ? "1.0.0" : v;
        } catch (Exception e) {
            return "1.0.0";
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable bg(int color, int radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) g.setStroke(dp(1), strokeColor);
        return g;
    }

    private TextView tv(String text, int sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private View space(int heightDp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(heightDp)));
        return v;
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(16), dp(16), dp(16));
        l.setBackground(bg(C_CARD, 16, C_LINE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(12));
        l.setLayoutParams(lp);
        return l;
    }

    private void addHeader(String title, String subtitle) {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.VERTICAL);
        h.setPadding(dp(4), 0, dp(4), dp(14));
        h.addView(tv(title, 26, C_TEXT, true));
        h.addView(tv(subtitle, 14, C_MUTED, false));
        root.addView(h);
    }

    private Button button(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(primary ? 0xFFFFFFFF : C_PRIMARY);
        b.setBackground(primary ? bg(C_PRIMARY, 12, 0) : bg(0xFFFFFFFF, 12, C_PRIMARY));
        b.setMinHeight(dp(48));
        b.setStateListAnimator(null);
        return b;
    }

    private EditText field(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(inputType);
        e.setSingleLine(true);
        e.setTextSize(15);
        e.setTextColor(C_TEXT);
        e.setHintTextColor(0xFF94A3B8);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        e.setBackground(bg(0xFFF8FAFC, 10, C_LINE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(8), 0, 0);
        e.setLayoutParams(lp);
        return e;
    }

    private TextView permLine(String label, boolean granted) {
        TextView t = tv((granted ? "✓  " : "✗  ") + label, 14, granted ? C_OK : C_BAD, false);
        t.setPadding(0, dp(2), 0, dp(2));
        return t;
    }

    private void addStat(LinearLayout row, String number, String label, int color) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(8), dp(12), dp(8), dp(12));
        t.setBackground(bg(0xFFF8FAFC, 12, C_LINE));
        TextView n = tv(number, 24, color, true);
        n.setGravity(Gravity.CENTER);
        TextView l = tv(label, 12, C_MUTED, false);
        l.setGravity(Gravity.CENTER);
        t.addView(n);
        t.addView(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        row.addView(t, lp);
    }
}
