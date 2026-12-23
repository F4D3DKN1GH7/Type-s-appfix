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
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.SystemClock;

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
        CommandQueue queue;
        int failures;
        long nextAttemptAt;

        Lamp(String address) { this.address = address; }

        public String label() { return name != null && !name.isEmpty() ? name : address; }
    }

    private static final String[] NAME_PREFIXES = {"TYPE_S", "TPS_"};
    private static final long CONNECT_TIMEOUT_MS = 15000, NOTIFY_TIMEOUT_MS = 2500, SEEN_EXPIRY_MS = 10000,
            FIRST_RETRY_MS = 1000, MAX_RETRY_MS = 5000, DRAIN_MS = 2000, DRAIN_CHECK_MS = 50, AUTO_PICK_MS = 3000;
    /** The kit has two lamps, but one hub can stand for both. */
    private static final int AUTO_PICK_MAX = 2;

    private final Context ctx;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final Protocol proto = new Protocol();
    private final Map<String, Seen> seen = new LinkedHashMap<>();
    private final Map<String, Lamp> lamps = new LinkedHashMap<>();

    private boolean foreground, browsing, scanning, watchingBluetooth;
    private boolean paused, autoPick, autoPickWaiting;
    private final Runnable takeStrongest = this::takeStrongest;
    private long lastNotify, drainUntil;
    private final Runnable drain = this::drain;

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

    /** Looking for or connecting to a lamp the user wants. */
    public boolean isSearching() {
        if (!foreground || paused) return false;
        if (autoPick) return scanning;
        for (Lamp l : lamps.values()) {
            if (l.state == CONNECTING || (scanning && l.state == DISCONNECTED && l.nextAttemptAt != Long.MAX_VALUE)) return true;
        }
        return false;
    }

    /** Connects the remembered lamps, or the first time the fog lamps heard best. */
    public void start() {
        paused = false;
        for (Lamp l : lamps.values()) { l.failures = 0; l.nextAttemptAt = 0; }
        if (lamps.isEmpty()) autoPick = true;
        updateScan();
        host.onLampsChanged();
    }

    /** Disconnects and stays that way until {@link #start()}, a pick, or the next time the app opens. */
    public void stop() {
        paused = true;
        cancelAutoPick();
        for (Lamp l : lamps.values()) if (l.state != DISCONNECTED) drop(l, null);
        updateScan();
        host.onLampsChanged();
    }

    private void cancelAutoPick() {
        autoPick = autoPickWaiting = false;
        main.removeCallbacks(takeStrongest);
    }

    private void takeStrongest() {
        if (!autoPick) return;
        List<Seen> heard = nearby(false);
        cancelAutoPick();
        if (heard.isEmpty()) { autoPick = true; return; }   // gone again: keep listening
        for (Seen s : heard.subList(0, Math.min(AUTO_PICK_MAX, heard.size()))) pick(s);
        updateScan();
    }

    public Seen seen(String address) { return seen.get(address); }

    public Lamp lamp(String address) { return lamps.get(address); }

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
        if (fg && !foreground) paused = false;
        if (!fg) cancelAutoPick();
        foreground = fg;
        main.removeCallbacks(drain);
        watchBluetooth(fg);
        if (!fg) {
            seen.clear();
            drainUntil = SystemClock.elapsedRealtime() + DRAIN_MS;
            drain();
        }
        updateScan();
    }

    /** After leaving the screen: disconnects each lamp once its last commands are through, or time is up. */
    private void drain() {
        boolean timeUp = SystemClock.elapsedRealtime() >= drainUntil, waiting = false;
        for (Lamp l : lamps.values()) {
            if (l.state == CONNECTED && !timeUp && !l.queue.isIdle()) waiting = true;
            else if (l.state != DISCONNECTED) drop(l, null);
        }
        if (waiting) main.postDelayed(drain, DRAIN_CHECK_MS);
    }

    /** Recovers by itself when Bluetooth is switched off and on while the app is open. */
    private final BroadcastReceiver bluetoothState = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int state = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (state == BluetoothAdapter.STATE_OFF) {
                scanning = false;
                for (Lamp l : lamps.values()) if (l.state != DISCONNECTED) drop(l, null);
                host.log("Bluetooth is off");
                host.onLampsChanged();
            } else if (state == BluetoothAdapter.STATE_ON) {
                host.log("Bluetooth is on");
                for (Lamp l : lamps.values()) if (l.nextAttemptAt != Long.MAX_VALUE) l.nextAttemptAt = 0;
                updateScan();
            }
        }
    };

    private void watchBluetooth(boolean on) {
        if (on == watchingBluetooth) return;
        watchingBluetooth = on;
        if (on) ctx.registerReceiver(bluetoothState, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
        else ctx.unregisterReceiver(bluetoothState);
    }

    /** Shows the list of nearby devices (keeps scanning while it is open). */
    public void setBrowsing(boolean b) {
        browsing = b;
        updateScan();
    }

    public void pick(Seen s) {
        paused = false;
        cancelAutoPick();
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
        if (browsing || autoPick) return true;
        if (paused) return false;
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
            if (!paused && l.state == DISCONNECTED && SystemClock.elapsedRealtime() >= l.nextAttemptAt) connect(l);
        }
        if (autoPick && s.isLamp && !autoPickWaiting) {
            autoPickWaiting = true;   // give the other lamp a moment to be heard too
            main.postDelayed(takeStrongest, AUTO_PICK_MS);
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
        if (l.queue != null) l.queue.close();
        l.queue = null;
        l.state = DISCONNECTED;
        if (reason != null) {
            l.failures++;
            long backoff = Math.min(FIRST_RETRY_MS << Math.min(l.failures - 1, 4), MAX_RETRY_MS);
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
                if (status != BluetoothGatt.GATT_SUCCESS || g.getServices().isEmpty()) {
                    drop(l, "could not read the lamp's services (status " + status + ")");   // a weak signal, not a wrong device
                    return;
                }
                BluetoothGattService svc = g.getService(Protocol.SERVICE);
                if (svc == null) {
                    host.log(l.label() + ": not a fog lamp controller. Services: " + serviceList(g));
                    drop(l, "fog lamp service not found");
                    l.nextAttemptAt = Long.MAX_VALUE;   // wrong device: stop retrying until picked again
                    return;
                }
                l.write = svc.getCharacteristic(Protocol.WRITE_CHAR);
                if (l.write == null) { drop(l, "write characteristic missing"); return; }
                l.queue = new CommandQueue(new GattLink(l, g));
                l.state = CONNECTED;
                host.log(l.label() + ": connected. Services: " + serviceList(g));
                BluetoothGattCharacteristic n = svc.getCharacteristic(Protocol.NOTIFY_CHAR);
                if (n == null || !enableNotify(g, n)) l.queue.open();
                else {
                    CommandQueue q = l.queue;
                    main.postDelayed(() -> { if (l.queue == q) q.open(); }, NOTIFY_TIMEOUT_MS);
                }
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
                if (l.queue != null) l.queue.onWritten(status == BluetoothGatt.GATT_SUCCESS, status);
            });
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            main.post(() -> { Lamp l = lampFor(g); if (l != null && l.queue != null) l.queue.open(); });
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
        if (l.queue != null) l.queue.onReply(cmd);
        if (cmd == Protocol.CMD_LIGHT && status != 0) host.log(l.label() + ": light command refused");
        if (cmd == Protocol.CMD_PASSWORD && status != 0) host.log(l.label() + ": password rejected — enter the lamp password");
        if (cmd == Protocol.CMD_SET_VOLTAGE) host.log(l.label() + ": battery protection " + (status == 0 ? "saved" : "NOT saved"));
        if (cmd == Protocol.CMD_GET_VOLTAGE) host.onVoltage(Protocol.parseVoltage(d));
    }

    // ---------- sending (Android allows one Bluetooth operation at a time) ----------

    /** Turns on the lamp's answers. Commands start once this is done. */
    @SuppressWarnings("deprecation")
    private static boolean enableNotify(BluetoothGatt g, BluetoothGattCharacteristic n) {
        BluetoothGattDescriptor d = n.getDescriptor(Protocol.CCCD);
        if (!g.setCharacteristicNotification(n, true) || d == null) return false;
        if (Build.VERSION.SDK_INT >= 33) {
            return g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS;
        }
        d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
        return g.writeDescriptor(d);
    }

    private void write(Lamp l, byte[] data) {
        if (l.queue != null) l.queue.add(data);
    }

    private static String serviceList(BluetoothGatt g) {
        StringBuilder sb = new StringBuilder();
        for (BluetoothGattService s : g.getServices()) sb.append(s.getUuid()).append(' ');
        return sb.toString().trim();
    }

    /** Connects a lamp's {@link CommandQueue} to Android's Bluetooth. */
    private final class GattLink implements CommandQueue.Link {
        private final Lamp lamp;
        private final BluetoothGatt gatt;

        GattLink(Lamp lamp, BluetoothGatt gatt) { this.lamp = lamp; this.gatt = gatt; }

        @Override
        @SuppressWarnings("deprecation")
        public boolean write(byte[] data) {
            BluetoothGattCharacteristic c = lamp.write;
            if (lamp.gatt != gatt || c == null) return false;
            int type = (c.getProperties() & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                    ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
            if (Build.VERSION.SDK_INT >= 33) {
                return gatt.writeCharacteristic(c, data, type) == BluetoothStatusCodes.SUCCESS;
            }
            c.setWriteType(type);
            c.setValue(data);
            return gatt.writeCharacteristic(c);
        }

        @Override public void after(long ms, Runnable r) { main.postDelayed(r, ms); }

        @Override public void log(String line) { host.log(lamp.label() + ": " + line); }

        @Override public void onDelivered() { lamp.failures = 0; }

        @Override
        public void onStalled(String reason) {
            if (lamp.gatt == gatt) drop(lamp, reason);
        }
    }

    private void saveRemembered() {
        Set<String> set = new HashSet<>();
        for (Lamp l : lamps.values()) set.add(l.address + (l.name != null ? "|" + l.name : ""));
        prefs.edit().putStringSet("remembered", set).apply();
    }
}
