package com.myriam.sayobridge;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

/**
 * Sayo Bridge v3 — Bluetooth LE.
 * Connects to a BLE serial module (HC-05 BLE clone, HM-10, JDY, …), subscribes
 * to its data characteristic and forwards 'D' / 'U' to the Geode mod on
 * 127.0.0.1:port over UDP.
 *
 * Bytes from the Arduino: 'D' pressed, 'U' released, 'P' heartbeat.
 * Bytes to the mod:       'D', 'U', and 'H' once when connected.
 */
public class BridgeService extends Service {

    public static final String EXTRA_ADDRESS = "address";
    public static final String EXTRA_PORT = "port";

    private static final String CHANNEL_ID = "sayo_bridge";
    private static final int NOTIF_ID = 1;
    private static final long CONNECT_TIMEOUT_MS = 15000;
    private static final long RETRY_DELAY_MS = 3000;

    private static final UUID CCCD = uuid16(0x2902);

    /** Known BLE serial services and their "data from module" characteristic. */
    private static final UUID[][] KNOWN = {
            {uuid16(0xFFE0), uuid16(0xFFE1)},                                       // HM-10 / JDY / most HC-05 BLE clones
            {UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e"),
             UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")},              // Nordic UART
            {UUID.fromString("49535343-fe7d-4ae5-8fa9-9fafd205e455"),
             UUID.fromString("49535343-1e4d-4bd9-ba61-23c647249616")},              // Microchip / ISSC
            {uuid16(0xFFF0), uuid16(0xFFF1)},                                       // some CC254x clones
    };

    private static UUID uuid16(int v) {
        return UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", v));
    }

    // ------------------------------------------------------------------ shared state for the UI

    public interface Listener {
        void onUpdate();
    }

    public static volatile Listener listener;
    public static volatile String status = "Stopped";
    public static volatile boolean connected = false;
    public static volatile boolean buttonDown = false;
    public static volatile long bytesReceived = 0;
    public static volatile long lastHeartbeatMs = 0;

    private static final StringBuilder RAW = new StringBuilder();
    private static final ArrayDeque<String> LOG = new ArrayDeque<>();

    public static void log(String line) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (LOG) {
            LOG.addLast(t + "  " + line);
            while (LOG.size() > 60) LOG.removeFirst();
        }
        notifyUi();
    }

    public static String getLog() {
        StringBuilder sb = new StringBuilder();
        synchronized (LOG) {
            for (String s : LOG) sb.append(s).append('\n');
        }
        return sb.toString();
    }

    public static String getRaw() {
        synchronized (RAW) {
            return RAW.toString();
        }
    }

    private static void addRaw(byte b) {
        synchronized (RAW) {
            RAW.append((b >= 32 && b < 127) ? (char) b : '·');
            if (RAW.length() > 60) RAW.delete(0, RAW.length() - 60);
        }
    }

    private static void notifyUi() {
        Listener l = listener;
        if (l != null) l.onUpdate();
    }

    // ------------------------------------------------------------------ service fields

    private HandlerThread thread;
    private Handler handler;
    private BluetoothGatt gatt;
    private String address;
    private boolean wantRunning = false;
    private int attempt = 0;

    private DatagramSocket udp;
    private DatagramPacket packet;
    private final byte[] one = new byte[1];

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        thread = new HandlerThread("sayo-ble");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String addr = intent.getStringExtra(EXTRA_ADDRESS);
        int port = intent.getIntExtra(EXTRA_PORT, 47800);
        startInForeground();

        handler.post(() -> {
            if (wantRunning && addr != null && addr.equals(address)) {
                log("Already running — keeping the current connection");
                return;
            }
            closeGatt();
            address = addr;
            attempt = 0;
            wantRunning = true;
            try {
                if (udp == null) udp = new DatagramSocket();
                packet = new DatagramPacket(one, 1, InetAddress.getByName("127.0.0.1"), port);
            } catch (Exception e) {
                setStatus("Network error: " + e.getMessage());
                return;
            }
            log("Start → " + addr + "  (port " + port + ")");
            connectNow();
        });
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.post(() -> {
            wantRunning = false;
            handler.removeCallbacksAndMessages(null);
            closeGatt();
            if (udp != null) udp.close();
            udp = null;
            setStatus("Stopped");
            log("Stopped");
            thread.quitSafely();
        });
        super.onDestroy();
    }

    // ------------------------------------------------------------------ connection

    private final Runnable connectTimeout = () -> {
        if (!connected && wantRunning) {
            log("No answer after " + (CONNECT_TIMEOUT_MS / 1000) + " s");
            closeGatt();
            scheduleRetry();
        }
    };

    @SuppressLint("MissingPermission")
    private void connectNow() {
        if (!wantRunning) return;
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            setStatus("This tablet has no Bluetooth");
            return;
        }
        if (!adapter.isEnabled()) {
            setStatus("Bluetooth is off — turn it on");
            scheduleRetry();
            return;
        }
        attempt++;
        setStatus("Connecting (BLE)… attempt " + attempt);
        log("BLE connect attempt " + attempt);
        try {
            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (Build.VERSION.SDK_INT >= 23) {
                gatt = device.connectGatt(this, false, callback, BluetoothDevice.TRANSPORT_LE);
            } else {
                gatt = device.connectGatt(this, false, callback);
            }
            handler.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS);
        } catch (Exception e) {
            log("Connect error: " + e);
            scheduleRetry();
        }
    }

    private final Runnable retry = () -> connectNow();

    private void scheduleRetry() {
        if (!wantRunning) return;
        setStatus("Not connected — retrying in 3 s");
        handler.removeCallbacks(retry);
        handler.postDelayed(retry, RETRY_DELAY_MS);
    }

    @SuppressLint("MissingPermission")
    private void closeGatt() {
        handler.removeCallbacks(connectTimeout);
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) {
            try { g.disconnect(); } catch (Exception ignored) { }
            try { g.close(); } catch (Exception ignored) { }
        }
        if (connected || buttonDown) releaseButton();
        connected = false;
        notifyUi();
    }

    private void releaseButton() {
        buttonDown = false;
        send((byte) 'U');
    }

    private void send(byte b) {
        DatagramSocket u = udp;
        DatagramPacket p = packet;
        if (u == null || p == null) return;
        synchronized (one) {
            one[0] = b;
            try { u.send(p); } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ GATT callbacks

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int st, int newState) {
            handler.post(() -> {
                if (g != gatt) return;   // old connection
                if (newState == BluetoothProfile.STATE_CONNECTED && st == BluetoothGatt.GATT_SUCCESS) {
                    log("BLE link up — looking for the data channel…");
                    setStatus("Linked — discovering services…");
                    g.discoverServices();
                } else {
                    log("BLE disconnected (status " + st + ")");
                    closeGatt();
                    scheduleRetry();
                }
            });
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onServicesDiscovered(BluetoothGatt g, int st) {
            handler.post(() -> {
                if (g != gatt) return;
                if (st != BluetoothGatt.GATT_SUCCESS) {
                    log("Service discovery failed (status " + st + ")");
                    closeGatt();
                    scheduleRetry();
                    return;
                }
                BluetoothGattCharacteristic ch = findDataCharacteristic(g);
                if (ch == null) {
                    log("No data channel found. Services on this module:");
                    for (BluetoothGattService s : g.getServices()) log("  service " + s.getUuid());
                    setStatus("Connected but no data channel — send me the log");
                    return;
                }
                log("Data channel: " + ch.getUuid());
                g.setCharacteristicNotification(ch, true);
                BluetoothGattDescriptor d = ch.getDescriptor(CCCD);
                if (d != null) {
                    boolean indicate = (ch.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0;
                    byte[] v = indicate ? BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                                        : BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE;
                    if (Build.VERSION.SDK_INT >= 33) {
                        g.writeDescriptor(d, v);
                    } else {
                        d.setValue(v);
                        g.writeDescriptor(d);
                    }
                }
                handler.removeCallbacks(connectTimeout);
                connected = true;
                attempt = 0;
                setStatus("Connected ✔  → Geometry Dash");
                log("CONNECTED");
                send((byte) 'H');
            });
        }

        // Android 13+
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            handleBytes(value);
        }

        // Android 12 and older
        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT < 33) handleBytes(c.getValue());
        }
    };

    private BluetoothGattCharacteristic findDataCharacteristic(BluetoothGatt g) {
        // 1) known serial modules
        for (UUID[] pair : KNOWN) {
            BluetoothGattService s = g.getService(pair[0]);
            if (s != null) {
                BluetoothGattCharacteristic c = s.getCharacteristic(pair[1]);
                if (c != null) return c;
            }
        }
        // 2) anything that can notify, outside the standard Bluetooth services
        for (BluetoothGattService s : g.getServices()) {
            String u = s.getUuid().toString();
            if (u.startsWith("00001800") || u.startsWith("00001801")
                    || u.startsWith("0000180a") || u.startsWith("0000180f")) continue;
            for (BluetoothGattCharacteristic c : s.getCharacteristics()) {
                int p = c.getProperties();
                if ((p & (BluetoothGattCharacteristic.PROPERTY_NOTIFY
                        | BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) {
                    return c;
                }
            }
        }
        return null;
    }

    private void handleBytes(byte[] data) {
        if (data == null) return;
        for (byte b : data) {
            bytesReceived++;
            addRaw(b);
            if (b == 'D' || b == 'U') {
                buttonDown = (b == 'D');
                send(b);
            } else if (b == 'P') {
                lastHeartbeatMs = System.currentTimeMillis();
            }
        }
        notifyUi();
    }

    // ------------------------------------------------------------------ notification

    private void setStatus(String s) {
        status = s;
        notifyUi();
        updateNotification(s);
    }

    private Notification buildNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        CHANNEL_ID, "Sayo Bridge", NotificationManager.IMPORTANCE_LOW));
            }
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return b.setContentTitle("Sayo Bridge")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    private void startInForeground() {
        Notification n = buildNotification("Starting…");
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void updateNotification(String text) {
        if (!wantRunning) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        try { nm.notify(NOTIF_ID, buildNotification(text)); } catch (Exception ignored) { }
    }
}
