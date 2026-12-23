package app.foglamp.controller;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Finds and talks to the lamps. Everything here runs only while the app is on screen:
 * {@link #setForeground(boolean)} with false stops scanning and drops all connections.
 * All state is touched on the main thread; Bluetooth callbacks are posted there.
 */
@SuppressLint("MissingPermission")
public final class LampManager {

    public interface Host {
        Protocol.LightState lightState();
        String password();
        void onLampsChanged();
        void onVoltage(Protocol.Voltage v);
        void log(String line);
    }

    public static final int DISCONNECTED = 0, CONNECTING = 1, CONNECTED = 2;

    /** Something heard during a scan. */
    public static final class Seen {
        public String address, name, services = "";
        public int rssi;
        public boolean isLamp;
        public long lastSeen;
    }

    /** A lamp the user picked; remembered across launches. */
    public static final class Lamp {
        public final String address;
        public String name;
        public int state = DISCONNECTED;
        BluetoothGatt gatt;
        BluetoothGattCharacteristic write;
        final ArrayDeque<Runnable> ops = new ArrayDeque<>();
        boolean opBusy;
        int failures;
        long nextAttemptAt;
        int opToken;

        Lamp(String address) { this.address = address; }

        public String label() { return name != null && !name.isEmpty() ? name : address; }
    }

    private static final String[] NAME_PREFIXES = {"TYPE_S", "TPS_"};
    private static final long CONNECT_TIMEOUT_MS = 15000, OP_TIMEOUT_MS = 2500, SEEN_EXPIRY_MS = 10000;

    private final Context ctx;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final Protocol proto = new Protocol();
    private final Map<String, Seen> seen = new LinkedHashMap<>();
    private final Map<String, Lamp> lamps = new LinkedHashMap<>();

    private boolean foreground, browsing, scanning;
    private long lastNotify;

    public LampManager(Context ctx, Host host) {
        this.ctx = ctx.getApplicationContext();
        this.host = host;
        this.prefs = ctx.getSharedPreferences("lamps", Context.MODE_PRIVATE);
        for (String entry : prefs.getStringSet("remembered", new HashSet<>())) {
            String[] parts = entry.split("\\|", 2);
            Lamp l = new Lamp(parts[0]);
            if (parts.length > 1) l.name = parts[1];
            lamps.put(l.address, l);
        }
    }

    // ---------- public API ----------

    public Collection<Lamp> lamps() { return lamps.values(); }

    public boolean isBrowsing() { return browsing; }

    public boolean isScanning() { return scanning; }

    public boolean anyConnected() {
        for (Lamp l : lamps.values()) if (l.state == CONNECTED) return true;
        return false;
    }

    /** Nearby devices, lamps first, then by signal strength. */
    public List<Seen> nearby(boolean includeAll) {
        long now = SystemClock.elapsedRealtime();
        List<Seen> out = new ArrayList<>();
        for (Seen s : seen.values()) {
            if (now - s.lastSeen > SEEN_EXPIRY_MS) continue;
            if (includeAll || s.isLamp) out.add(s);
        }
        out.sort((a, b) -> a.isLamp != b.isLamp ? (a.isLamp ? -1 : 1) : Integer.compare(b.rssi, a.rssi));
        return out;
    }

    public void setForeground(boolean fg) {
        foreground = fg;
        if (!fg) {
            for (Lamp l : lamps.values()) drop(l, null);
            seen.clear();
        }
        updateScan();
    }

    /** Shows the list of nearby devices (keeps scanning while it is open). */
    public void setBrowsing(boolean b) {
        browsing = b;
        updateScan();
    }

    public void pick(Seen s) {
        Lamp l = lamps.get(s.address);
        if (l == null) {
            l = new Lamp(s.address);
            lamps.put(s.address, l);
        }
        l.name = s.name;
        l.failures = 0;
        l.nextAttemptAt = 0;
        saveRemembered();
        host.log("Picked " + l.label() + (s.isLamp ? "" : " (not recognised as a fog lamp — trying anyway)"));
        connect(l);
    }

    public void forget(Lamp l) {
        drop(l, null);
        lamps.remove(l.address);
        saveRemembered();
        host.onLampsChanged();
        updateScan();
    }

    public void sendLight() {
        Protocol.LightState s = host.lightState();
        for (Lamp l : lamps.values()) if (l.state == CONNECTED) write(l, proto.light(s));
    }

    /** Color test: see {@link Protocol#rgbTest}. */
    public void sendRgbTest(int test) {
        int brightness = host.lightState().brightness;
        host.log("Color test: " + Protocol.RGB_TEST_NAMES[test]);
        for (Lamp l : lamps.values()) if (l.state == CONNECTED) write(l, proto.rgbTest(test, brightness));
    }

    /** Color test: see {@link Protocol#indexTest}. */
    public void sendIndexTest(int index) {
        int brightness = host.lightState().brightness;
        host.log("Color test: color number " + index);
        for (Lamp l : lamps.values()) if (l.state == CONNECTED) write(l, proto.indexTest(index, brightness));
    }

    public void sendPassword() {
        for (Lamp l : lamps.values()) if (l.state == CONNECTED) write(l, proto.password(host.password()));
    }

    public void readVoltage() {
        for (Lamp l : lamps.values()) if (l.state == CONNECTED) write(l, proto.getVoltage());
    }

    public void setPreset(int index) {
        for (Lamp l : lamps.values()) if (l.state == CONNECTED) write(l, proto.setVoltage(Protocol.PRESETS[index]));
        main.postDelayed(this::readVoltage, 700);
    }

    // ---------- scanning ----------

    private BluetoothAdapter adapter() {
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        return bm == null ? null : bm.getAdapter();
    }

    private boolean needsScan() {
        if (!foreground) return false;
        if (browsing) return true;
        for (Lamp l : lamps.values()) if (l.state != CONNECTED) return true;
        return false;
    }

    /** Scans at full speed only while something is being looked for, and only while on screen. */
    public void updateScan() {
        BluetoothAdapter a = adapter();
        boolean want = needsScan() && a != null && a.isEnabled();
        if (want == scanning) return;
        BluetoothLeScanner sc = a == null ? null : a.getBluetoothLeScanner();
        if (sc == null) { scanning = false; return; }
        try {
            if (want) {
                ScanSettings settings = new ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                        .build();
                sc.startScan(null, settings, scanCallback);
                host.log("Scanning…");
            } else {
                sc.stopScan(scanCallback);
                host.log("Scan stopped");
            }
            scanning = want;
        } catch (RuntimeException e) {
            host.log("Scan error: " + e.getMessage());
            scanning = false;
        }
        host.onLampsChanged();
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult r) {
            main.post(() -> onSeen(r));
        }

        @Override
        public void onBatchScanResults(List<ScanResult> results) {
            main.post(() -> { for (ScanResult r : results) onSeen(r); });
        }

        @Override
        public void onScanFailed(int errorCode) {
            main.post(() -> {
                host.log("Scan failed (code " + errorCode + "). Toggle Bluetooth off and on, then reopen the app.");
                scanning = false;
                host.onLampsChanged();
            });
        }
    };

    private void onSeen(ScanResult r) {
        if (!foreground) return;
        BluetoothDevice dev = r.getDevice();
        String addr = dev.getAddress();
        Seen s = seen.get(addr);
        if (s == null) {
            s = new Seen();
            s.address = addr;
            seen.put(addr, s);
        }
        ScanRecord rec = r.getScanRecord();
        String name = rec != null ? rec.getDeviceName() : null;
        if (name == null) {
            try { name = dev.getName(); } catch (SecurityException ignored) { }
        }
        if (name != null) s.name = name;
        s.rssi = r.getRssi();
        s.lastSeen = SystemClock.elapsedRealtime();
        boolean lampService = false;
        StringBuilder svc = new StringBuilder();
        if (rec != null && rec.getServiceUuids() != null) {
            for (ParcelUuid u : rec.getServiceUuids()) {
                if (u.getUuid().equals(Protocol.SERVICE)) lampService = true;
                if (svc.length() > 0) svc.append(", ");
                svc.append(u.getUuid().toString().substring(0, 8).toUpperCase(Locale.US));
            }
        }
        s.services = svc.toString();
        s.isLamp = lampService || hasLampName(s.name);

        Lamp l = lamps.get(addr);
        if (l != null) {
            if (s.name != null) l.name = s.name;
            if (l.state == DISCONNECTED && SystemClock.elapsedRealtime() >= l.nextAttemptAt) connect(l);
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastNotify > 500) {
            lastNotify = now;
            host.onLampsChanged();
        }
    }

    private static boolean hasLampName(String n) {
        if (n == null) return false;
        for (String p : NAME_PREFIXES) if (n.toUpperCase(Locale.US).startsWith(p)) return true;
        return false;
    }

    // ---------- connections ----------

    private void connect(Lamp l) {
        BluetoothAdapter a = adapter();
        if (a == null || !foreground || l.state != DISCONNECTED) return;
        l.state = CONNECTING;
        host.log(l.label() + ": connecting…");
        BluetoothDevice dev = a.getRemoteDevice(l.address);
        l.gatt = dev.connectGatt(ctx, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        final BluetoothGatt g = l.gatt;
        main.postDelayed(() -> {
            if (l.gatt == g && l.state == CONNECTING) drop(l, "connection timed out");
        }, CONNECT_TIMEOUT_MS);
        host.onLampsChanged();
    }

    /** Closes the connection; if a reason is given, it counts as a failure and backs off. */
    private void drop(Lamp l, String reason) {
        if (l.gatt != null) {
            try { l.gatt.disconnect(); } catch (RuntimeException ignored) { }
            try { l.gatt.close(); } catch (RuntimeException ignored) { }
        }
        boolean wasConnected = l.state == CONNECTED;
        l.gatt = null;
        l.write = null;
        l.ops.clear();
        l.opBusy = false;
        l.state = DISCONNECTED;
        if (reason != null) {
            l.failures++;
            long backoff = Math.min(2000L << Math.min(l.failures - 1, 4), 30000L);
            l.nextAttemptAt = SystemClock.elapsedRealtime() + backoff;
            host.log(l.label() + ": " + reason + (foreground ? " — retrying in " + backoff / 1000 + " s" : ""));
        } else if (wasConnected) {
            host.log(l.label() + ": disconnected");
        }
        host.onLampsChanged();
        updateScan();
    }

    private Lamp lampFor(BluetoothGatt g) {
        Lamp l = lamps.get(g.getDevice().getAddress());
        return l != null && l.gatt == g ? l : null;
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            main.post(() -> {
                Lamp l = lampFor(g);
                if (l == null) { g.close(); return; }
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    main.postDelayed(() -> { if (l.gatt == g && !g.discoverServices()) drop(l, "service discovery failed"); }, 300);
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    drop(l, l.state == CONNECTED ? "connection lost" : "could not connect (status " + status + ")");
                }
            });
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            main.post(() -> {
                Lamp l = lampFor(g);
                if (l == null) return;
                BluetoothGattService svc = g.getService(Protocol.SERVICE);
                if (svc == null) {
                    StringBuilder sb = new StringBuilder();
                    for (BluetoothGattService s : g.getServices()) sb.append(s.getUuid()).append(' ');
                    host.log(l.label() + ": not a fog lamp controller. Services: " + sb.toString().trim());
                    drop(l, "fog lamp service not found");
                    l.nextAttemptAt = Long.MAX_VALUE;   // wrong device: stop retrying until picked again
                    return;
                }
                l.write = svc.getCharacteristic(Protocol.WRITE_CHAR);
                if (l.write == null) { drop(l, "write characteristic missing"); return; }
                BluetoothGattCharacteristic n = svc.getCharacteristic(Protocol.NOTIFY_CHAR);
                if (n != null) enableNotify(l, n);
                l.state = CONNECTED;
                l.failures = 0;
                host.log(l.label() + ": connected");
                write(l, proto.password(host.password()));
                write(l, proto.light(host.lightState()));
                write(l, proto.getVoltage());
                host.onLampsChanged();
                updateScan();
            });
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            main.post(() -> {
                Lamp l = lampFor(g);
                if (l == null) return;
                if (status != BluetoothGatt.GATT_SUCCESS) host.log(l.label() + ": write failed (status " + status + ")");
                opDone(l);
            });
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            main.post(() -> { Lamp l = lampFor(g); if (l != null) opDone(l); });
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            main.post(() -> onReply(g, value));
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (Build.VERSION.SDK_INT >= 33) return;   // the newer callback above handles it
            byte[] value = c.getValue();
            main.post(() -> onReply(g, value));
        }
    };

    private void onReply(BluetoothGatt g, byte[] raw) {
        Lamp l = lampFor(g);
        if (l == null || raw == null || raw.length < 20) return;
        byte[] d = Protocol.decrypt(raw);
        int cmd = d[2] & 0xff, status = d[3] & 0xff;
        host.log(l.label() + " ← cmd " + cmd + " status " + status);
        if ((d[0] & 0xff) != Protocol.HEADER) return;
        if (cmd == Protocol.CMD_PASSWORD && status != 0) host.log(l.label() + ": password rejected — enter the lamp password");
        if (cmd == Protocol.CMD_SET_VOLTAGE) host.log(l.label() + ": battery protection " + (status == 0 ? "saved" : "NOT saved"));
        if (cmd == Protocol.CMD_GET_VOLTAGE) host.onVoltage(Protocol.parseVoltage(d));
    }

    // ---------- GATT operation queue (Android allows one at a time) ----------

    @SuppressWarnings("deprecation")
    private void enableNotify(Lamp l, BluetoothGattCharacteristic n) {
        enqueue(l, () -> {
            BluetoothGatt g = l.gatt;
            BluetoothGattDescriptor d = n.getDescriptor(Protocol.CCCD);
            if (g == null || !g.setCharacteristicNotification(n, true) || d == null) { opDone(l); return; }
            boolean ok;
            if (Build.VERSION.SDK_INT >= 33) {
                ok = g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS;
            } else {
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                ok = g.writeDescriptor(d);
            }
            if (!ok) opDone(l);
        });
    }

    @SuppressWarnings("deprecation")
    private void write(Lamp l, byte[] data) {
        enqueue(l, () -> {
            BluetoothGatt g = l.gatt;
            BluetoothGattCharacteristic c = l.write;
            if (g == null || c == null) { opDone(l); return; }
            int type = (c.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                    ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
            boolean ok;
            if (Build.VERSION.SDK_INT >= 33) {
                ok = g.writeCharacteristic(c, data, type) == BluetoothStatusCodes.SUCCESS;
            } else {
                c.setWriteType(type);
                c.setValue(data);
                ok = g.writeCharacteristic(c);
            }
            if (!ok) { host.log(l.label() + ": write not accepted"); opDone(l); }
        });
    }

    private void enqueue(Lamp l, Runnable op) {
        l.ops.add(op);
        if (!l.opBusy) next(l);
    }

    private void next(Lamp l) {
        Runnable op = l.ops.poll();
        if (op == null) { l.opBusy = false; return; }
        l.opBusy = true;
        final int token = ++l.opToken;
        main.postDelayed(() -> { if (l.opBusy && l.opToken == token) opDone(l); }, OP_TIMEOUT_MS);
        op.run();
    }

    private void opDone(Lamp l) {
        l.opBusy = false;
        next(l);
    }

    private void saveRemembered() {
        Set<String> set = new HashSet<>();
        for (Lamp l : lamps.values()) set.add(l.address + (l.name != null ? "|" + l.name : ""));
        prefs.edit().putStringSet("remembered", set).apply();
    }
}
