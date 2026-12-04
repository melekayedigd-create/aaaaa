package com.myriam.sayobridge;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity implements BridgeService.Listener {

    private static final int BG = Color.rgb(16, 16, 26);
    private static final int CARD = Color.rgb(30, 30, 46);

    private final List<String> addresses = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    private Spinner deviceSpinner;
    private EditText portInput;
    private TextView statusText, buttonView, linkView, rawView, logView;

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("sayo", MODE_PRIVATE);
        setContentView(buildUi());
        askPermissions();
    }

    @Override
    protected void onResume() {
        super.onResume();
        BridgeService.listener = this;
        if (addresses.isEmpty()) showSavedDevice();
        refresh();
        ui.post(ticker);
    }

    @Override
    protected void onPause() {
        stopScan();
        BridgeService.listener = null;
        ui.removeCallbacks(ticker);
        super.onPause();
    }

    /** Refreshes the "link alive" indicator twice a second. */
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 500);
        }
    };

    // ---------------------------------------------------------------- UI

    private ScrollView buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(18);
        root.setPadding(p, p, p, p);

        TextView title = label("Sayo Bridge", 26, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);
        root.addView(label("Arduino + HC-05 button → Geometry Dash", 14, Color.LTGRAY));
        root.addView(gap(12));

        // --- setup card
        LinearLayout setup = card();
        setup.addView(label("1. Tap SCAN, then pick your module (HC-05). Bluetooth LE — no pairing needed.", 14, Color.WHITE));
        deviceSpinner = new Spinner(this);
        setup.addView(deviceSpinner, mw());
        setup.addView(gap(8));
        setup.addView(label("2. Port (same as the mod setting)", 14, Color.WHITE));
        portInput = new EditText(this);
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        portInput.setTextColor(Color.WHITE);
        portInput.setText(String.valueOf(prefs.getInt("port", 47800)));
        setup.addView(portInput, mw());
        setup.addView(gap(8));

        LinearLayout buttons = new LinearLayout(this);
        buttons.addView(button("START", v -> start()), weight());
        buttons.addView(button("STOP", v -> stop()), weight());
        buttons.addView(button("SCAN", v -> scan()), weight());
        setup.addView(buttons, mw());
        root.addView(setup, mw());
        root.addView(gap(12));

        // --- live card
        LinearLayout live = card();
        statusText = label("Stopped", 16, Color.rgb(140, 200, 255));
        statusText.setTypeface(Typeface.DEFAULT_BOLD);
        live.addView(statusText);
        live.addView(gap(6));
        linkView = label("", 14, Color.GRAY);
        live.addView(linkView);
        live.addView(gap(10));
        buttonView = label("BUTTON: up", 34, Color.GRAY);
        buttonView.setGravity(Gravity.CENTER);
        buttonView.setTypeface(Typeface.DEFAULT_BOLD);
        live.addView(buttonView, mw());
        live.addView(gap(10));
        live.addView(label("Data received from the HC-05:", 13, Color.LTGRAY));
        rawView = label("(nothing yet)", 15, Color.rgb(120, 255, 140));
        rawView.setTypeface(Typeface.MONOSPACE);
        live.addView(rawView, mw());
        root.addView(live, mw());
        root.addView(gap(12));

        // --- log card
        LinearLayout logCard = card();
        LinearLayout logHead = new LinearLayout(this);
        TextView lt = label("Log", 16, Color.WHITE);
        lt.setTypeface(Typeface.DEFAULT_BOLD);
        logHead.addView(lt, weight());
        logHead.addView(button("COPY LOG", v -> copyLog()));
        logCard.addView(logHead, mw());
        logView = label("", 12, Color.rgb(200, 200, 200));
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logCard.addView(logView, mw());
        root.addView(logCard, mw());
        root.addView(gap(12));

        root.addView(label("Tips: disconnect/force-stop Serial Bluetooth Terminal first (the module accepts only "
                + "one connection). Then open Geometry Dash through the Geode launcher and leave this app "
                + "running in the background.", 13, Color.GRAY));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.addView(root);
        return scroll;
    }

    private TextView label(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView gap(int h) {
        TextView t = new TextView(this);
        t.setHeight(dp(h));
        return t;
    }

    private Button button(String text, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        int p = dp(14);
        c.setPadding(p, p, p, p);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp(12));
        c.setBackground(bg);
        return c;
    }

    private LinearLayout.LayoutParams mw() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    // ---------------------------------------------------------------- live refresh

    @Override
    public void onUpdate() {
        runOnUiThread(this::refresh);
    }

    private void refresh() {
        if (statusText == null) return;
        statusText.setText(BridgeService.status);

        boolean down = BridgeService.buttonDown && BridgeService.connected;
        buttonView.setText(down ? "BUTTON: DOWN" : "BUTTON: up");
        buttonView.setTextColor(down ? Color.rgb(120, 255, 140) : Color.GRAY);

        long since = System.currentTimeMillis() - BridgeService.lastHeartbeatMs;
        if (!BridgeService.connected) {
            linkView.setText("Link: not connected");
            linkView.setTextColor(Color.GRAY);
        } else if (BridgeService.lastHeartbeatMs > 0 && since < 2000) {
            linkView.setText("Link: ♥ Arduino data arriving  (" + BridgeService.bytesReceived + " bytes)");
            linkView.setTextColor(Color.rgb(120, 255, 140));
        } else {
            linkView.setText("Link: connected, but NO data from the Arduino — check the RXD wire");
            linkView.setTextColor(Color.rgb(255, 170, 80));
        }

        String raw = BridgeService.getRaw();
        rawView.setText(raw.isEmpty() ? "(nothing yet)" : raw);
        logView.setText(BridgeService.getLog());
    }

    private void copyLog() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("Sayo Bridge log", BridgeService.getLog()));
        Toast.makeText(this, "Log copied", Toast.LENGTH_SHORT).show();
    }

    // ---------------------------------------------------------------- permissions & devices

    private String[] neededPermissions() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            need.add(Manifest.permission.BLUETOOTH_SCAN);
            need.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33) need.add(Manifest.permission.POST_NOTIFICATIONS);
        List<String> missing = new ArrayList<>();
        for (String p : need) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        return missing.toArray(new String[0]);
    }

    private void askPermissions() {
        String[] missing = neededPermissions();
        if (missing.length > 0) requestPermissions(missing, 1);
    }

    private boolean canUseBluetooth() {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    // ---------------------------------------------------------------- BLE scan

    private final List<String> names = new ArrayList<>();
    private BluetoothLeScanner scanner;
    private boolean scanning = false;

    /** Before any scan, show the module used last time so START works right away. */
    private void showSavedDevice() {
        names.clear();
        addresses.clear();
        String saved = prefs.getString("address", "");
        if (!saved.isEmpty()) {
            names.add(prefs.getString("name", "Last used") + "   " + saved);
            addresses.add(saved);
        } else {
            names.add("Tap SCAN to find your module");
        }
        updateSpinner(0);
    }

    private void updateSpinner(int select) {
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                new ArrayList<>(names));
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        deviceSpinner.setAdapter(a);
        if (!names.isEmpty()) deviceSpinner.setSelection(Math.min(select, names.size() - 1));
    }

    @SuppressLint("MissingPermission")
    private void scan() {
        if (!canUseBluetooth()) {
            askPermissions();
            return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(this, "Turn Bluetooth on first", Toast.LENGTH_SHORT).show();
            return;
        }
        stopScan();
        names.clear();
        addresses.clear();
        names.add("Scanning… (8 s)");
        updateSpinner(0);
        names.clear();

        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) return;
        scanning = true;
        scanner.startScan(scanCallback);
        BridgeService.log("Scanning for BLE modules…");
        ui.postDelayed(this::stopScan, 8000);
    }

    @SuppressLint("MissingPermission")
    private void stopScan() {
        if (!scanning) return;
        scanning = false;
        try { if (scanner != null) scanner.stopScan(scanCallback); } catch (Exception ignored) { }
        BridgeService.log("Scan done: " + addresses.size() + " device(s)");
        if (addresses.isEmpty()) {
            names.add("Nothing found — is the module powered? (LED blinking)");
            updateSpinner(0);
        }
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @SuppressLint("MissingPermission")
        @Override
        public void onScanResult(int callbackType, ScanResult r) {
            BluetoothDevice d = r.getDevice();
            String addr = d.getAddress();
            if (addresses.contains(addr)) return;
            String n = d.getName();
            if (n == null && r.getScanRecord() != null) n = r.getScanRecord().getDeviceName();
            if (n == null) return;   // skip nameless devices
            addresses.add(addr);
            names.add(n + "   " + addr + "   (" + r.getRssi() + " dBm)");
            int select = 0;
            String saved = prefs.getString("address", "");
            for (int i = 0; i < addresses.size(); i++) {
                String nm = names.get(i).toUpperCase();
                if (addresses.get(i).equals(saved)) { select = i; break; }
                if (nm.startsWith("HC-0")) select = i;
            }
            final int sel = select;
            runOnUiThread(() -> updateSpinner(sel));
        }

        @Override
        public void onScanFailed(int errorCode) {
            BridgeService.log("Scan failed, code " + errorCode);
        }
    };

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (canUseBluetooth()) scan();
    }

    // ---------------------------------------------------------------- start / stop

    private void start() {
        if (!canUseBluetooth()) {
            askPermissions();
            return;
        }
        int i = deviceSpinner.getSelectedItemPosition();
        if (i < 0 || i >= addresses.size()) {
            Toast.makeText(this, "Tap SCAN and pick your module first", Toast.LENGTH_SHORT).show();
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException e) {
            port = 47800;
        }
        stopScan();
        String address = addresses.get(i);
        String label = names.size() > i ? names.get(i).split("   ")[0] : "Module";
        prefs.edit().putString("address", address).putString("name", label)
                .putInt("port", port).apply();

        Intent it = new Intent(this, BridgeService.class)
                .putExtra(BridgeService.EXTRA_ADDRESS, address)
                .putExtra(BridgeService.EXTRA_PORT, port);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(it);
        else startService(it);
    }

    private void stop() {
        stopService(new Intent(this, BridgeService.class));
    }
}
