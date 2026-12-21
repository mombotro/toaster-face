package com.mombotro.taskwatch;

import android.Manifest;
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
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelUuid;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;

/**
 * Owns the Bluetooth link to the watch so it survives the screen turning off.
 *
 * - Keeps the task list. The watch holds one task; when the child marks it done the watch
 *   reports it, this service posts a notification and sends the next task in the list.
 * - Writes the phone's local time to the watch on every connect and before every task.
 *
 * Everything here runs on the main thread. Bluetooth callbacks hop onto it first.
 * Characteristics match firmware/toaster_fw/toaster_fw.ino.
 */
public class WatchService extends Service {
    static final UUID SVC = UUID.fromString("a4d70001-7a5c-4e3b-9c1f-0add7a5c0001");
    static final UUID TASK = UUID.fromString("a4d70002-7a5c-4e3b-9c1f-0add7a5c0001");
    static final UUID TIME = UUID.fromString("a4d70003-7a5c-4e3b-9c1f-0add7a5c0001");
    static final UUID STATUS = UUID.fromString("a4d70004-7a5c-4e3b-9c1f-0add7a5c0001");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    static final int MAX_BYTES = 40;

    static final String CH_CONN = "watch_connection";
    static final String CH_DONE = "task_done";
    static final int NOTIF_FG = 1;

    /** One chore: optional icon id (0 = none) plus text (may be empty when there is an icon). */
    static class Item {
        final int icon;
        final String text;
        Item(int icon, String text) { this.icon = icon; this.text = text; }

        String label() {
            if (!text.isEmpty()) return text;
            for (int i = 0; i < ChoreIcons.IDS.length; i++) if (ChoreIcons.IDS[i] == icon) return ChoreIcons.LABELS[i];
            return "Task";
        }

        JSONObject toJson() throws JSONException { return new JSONObject().put("i", icon).put("t", text); }
        static Item from(JSONObject o) { return new Item(o.optInt("i", 0), o.optString("t", "")); }
    }

    /** A finished task and when it was marked done. */
    static class Done {
        final Item item;
        final long at;
        Done(Item item, long at) { this.item = item; this.at = at; }
    }

    static final int MAX_DONE = 50;

    static class Found {
        BluetoothDevice dev;
        String name;
        int rssi;
    }

    // ---- state shared with the UI (main thread only) ----
    static WatchService inst;
    static Runnable onChanged;
    String status = "Starting…";
    boolean ready;                      // connected and services found
    String connectedAddress;
    final LinkedHashMap<String, Found> found = new LinkedHashMap<>();
    final ArrayList<Item> queue = new ArrayList<>();
    final ArrayList<Done> doneLog = new ArrayList<>();   // newest first
    Item current;                       // the task we last sent that is still on the watch
    boolean watchHasTask;

    // ---- internals ----
    final Handler main = new Handler(Looper.getMainLooper());
    SharedPreferences prefs;
    BluetoothAdapter adapter;
    BluetoothLeScanner scanner;
    BluetoothGatt gatt;
    BluetoothGattCharacteristic taskC, timeC, statusC;
    boolean scanning, connecting, discoveryStarted;

    // one GATT operation at a time
    interface Op { boolean start(); }
    final ArrayDeque<Op> ops = new ArrayDeque<>();
    boolean busy;
    Runnable opOk, opFail;
    java.util.function.Consumer<byte[]> readCb;
    final Runnable opTimeout = () -> {
        Runnable f = opFail;
        opOk = null; opFail = null; readCb = null;
        if (f != null) f.run();
        opDone();
    };

    // ---------- lifecycle ----------
    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        prefs = getSharedPreferences("taskwatch", MODE_PRIVATE);
        loadState();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_CONN, "Watch connection", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CH_DONE, "Task done", NotificationManager.IMPORTANCE_DEFAULT));
        Notification n = fgNotification(status);
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIF_FG, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else
            startForeground(NOTIF_FG, n);
        startScan();
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        if (adapter == null || (!scanning && gatt == null)) startScan();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public void onDestroy() {
        super.onDestroy();
        main.removeCallbacksAndMessages(null);
        stopScan();
        if (gatt != null) { gatt.close(); gatt = null; }
        inst = null;
        if (onChanged != null) onChanged.run();
    }

    // ---------- UI commands ----------
    static void stop() {
        if (inst != null) inst.stopSelf();
    }

    static void connectTo(String addr) {
        if (inst != null) inst.connect(addr);
    }

    /** Append to the list. If the watch is idle, the first item goes out straight away. */
    static void addTask(int icon, String text) {
        if (inst == null) return;
        inst.queue.add(new Item(icon, text));
        inst.saveState();
        inst.trySendNext();
        inst.changed();
    }

    /** Replace whatever is on the watch with this task, ahead of the list. */
    static void sendNow(int icon, String text) {
        if (inst != null) inst.sendItem(new Item(icon, text), false);
    }

    /** Take the current task off the watch. If the list has more, the next one follows. */
    static void clearWatch() {
        if (inst == null || !inst.ready || inst.taskC == null) return;
        inst.writeChar(inst.taskC, new byte[0], () -> {
            inst.current = null;
            inst.watchHasTask = false;
            inst.saveState();
            inst.setStatus("Cleared");
        }, null);
    }

    static void removeDone(int index) {
        if (inst == null || index < 0 || index >= inst.doneLog.size()) return;
        inst.doneLog.remove(index);
        inst.saveState();
        inst.changed();
    }

    static void clearDoneLog() {
        if (inst == null) return;
        inst.doneLog.clear();
        inst.saveState();
        inst.changed();
    }

    static void removeQueued(int index) {
        if (inst == null || index < 0 || index >= inst.queue.size()) return;
        inst.queue.remove(index);
        inst.saveState();
        inst.changed();
    }

    // ---------- state ----------
    void changed() { if (onChanged != null) onChanged.run(); }

    // ---------- watch names (kept on this phone, keyed by the watch's Bluetooth address) ----------
    String nickname(String addr) {
        try { return new JSONObject(prefs.getString("names", "{}")).optString(addr, ""); }
        catch (JSONException e) { return ""; }
    }

    /** The name to show: the user's name for this watch, or the name it advertises. */
    String nameFor(String addr, Found f) {
        String n = nickname(addr);
        return !n.isEmpty() ? n : f != null ? f.name : "watch";
    }

    /** Empty name: back to the advertised name. */
    static void rename(String addr, String name) {
        WatchService s = inst;
        if (s == null) return;
        try {
            JSONObject o = new JSONObject(s.prefs.getString("names", "{}"));
            if (name.trim().isEmpty()) o.remove(addr); else o.put(addr, name.trim());
            s.prefs.edit().putString("names", o.toString()).apply();
        } catch (JSONException ignored) {}
        s.changed();
    }

    void setStatus(String s) {
        status = s;
        getSystemService(NotificationManager.class).notify(NOTIF_FG, fgNotification(s));
        changed();
    }

    void saveState() {
        try {
            JSONArray a = new JSONArray();
            for (Item it : queue) a.put(it.toJson());
            JSONArray d = new JSONArray();
            for (Done x : doneLog) d.put(x.item.toJson().put("at", x.at));
            prefs.edit().putString("queue", a.toString()).putString("done_log", d.toString())
                    .putString("current", current == null ? "" : current.toJson().toString()).apply();
        } catch (JSONException ignored) { }
    }

    void loadState() {
        try {
            JSONArray a = new JSONArray(prefs.getString("queue", "[]"));
            for (int i = 0; i < a.length(); i++) queue.add(Item.from(a.getJSONObject(i)));
            JSONArray d = new JSONArray(prefs.getString("done_log", "[]"));
            for (int i = 0; i < d.length(); i++) {
                JSONObject o = d.getJSONObject(i);
                doneLog.add(new Done(Item.from(o), o.optLong("at", 0)));
            }
            String c = prefs.getString("current", "");
            if (!c.isEmpty()) current = Item.from(new JSONObject(c));
        } catch (JSONException ignored) { }
    }

    // ---------- notifications ----------
    PendingIntent openApp() {
        return PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    Notification fgNotification(String text) {
        return new Notification.Builder(this, CH_CONN)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("Task Watch")
                .setContentText(text)
                .setContentIntent(openApp())
                .setOngoing(true)
                .build();
    }

    void notifyDone(String what) {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        Notification n = new Notification.Builder(this, CH_DONE)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Task done")
                .setContentText(what)
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build();
        getSystemService(NotificationManager.class).notify(100 + (int) (System.currentTimeMillis() % 100000), n);
    }

    // ---------- scanning ----------
    boolean hasPerms() {
        String[] need = Build.VERSION.SDK_INT >= 31
                ? new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        for (String p : need) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    final ScanCallback scanCb = new ScanCallback() {
        @Override
        public void onScanResult(int type, ScanResult r) {
            ScanRecord rec = r.getScanRecord();
            String name = rec != null ? rec.getDeviceName() : null;
            boolean hasSvc = false;
            if (rec != null && rec.getServiceUuids() != null)
                for (ParcelUuid u : rec.getServiceUuids()) if (SVC.equals(u.getUuid())) hasSvc = true;
            if (!hasSvc && (name == null || !name.startsWith("ADD Watch"))) return;
            String addr = r.getDevice().getAddress();
            Found f = found.get(addr);
            if (f == null) { f = new Found(); found.put(addr, f); }
            f.dev = r.getDevice();
            f.rssi = r.getRssi();
            f.name = name != null ? name : "ADD Watch";
            if (!connecting && gatt == null && addr.equals(prefs.getString("last_address", ""))) connect(addr);
            changed();
        }

        @Override
        public void onScanFailed(int code) { setStatus("Scan failed (" + code + ")"); }
    };

    void startScan() {
        if (!hasPerms()) { setStatus("Bluetooth permission is needed"); return; }
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            setStatus("Turn Bluetooth on");
            main.postDelayed(this::startScan, 3000);
            return;
        }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null || scanning || gatt != null) return;
        found.clear();
        scanner.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb);
        scanning = true;
        setStatus("Looking for the watch…");
        main.postDelayed(() -> {   // exactly one watch in range: connect without asking
            if (gatt == null && !connecting && found.size() == 1) connect(found.keySet().iterator().next());
        }, 2500);
    }

    void stopScan() {
        if (scanner != null && scanning && hasPerms()) scanner.stopScan(scanCb);
        scanning = false;
    }

    // ---------- connection ----------
    void connect(String addr) {
        Found f = found.get(addr);
        if (f == null || connecting) return;
        if (gatt != null) { gatt.close(); gatt = null; }
        resetLink();
        connecting = true;
        discoveryStarted = false;
        connectedAddress = addr;
        setStatus("Connecting to " + nameFor(addr, f) + "…");
        stopScan();
        gatt = f.dev.connectGatt(this, false, gattCb, BluetoothDevice.TRANSPORT_LE);
    }

    void resetLink() {
        ops.clear();
        busy = false;
        opOk = null; opFail = null; readCb = null;
        main.removeCallbacks(opTimeout);
        ready = false;
        taskC = timeC = statusC = null;
    }

    void startDiscovery(BluetoothGatt g) {
        if (g != gatt || discoveryStarted) return;
        discoveryStarted = true;
        g.discoverServices();
    }

    final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int st, int newState) {
            main.post(() -> {
                if (g != gatt) { g.close(); return; }
                if (newState == BluetoothProfile.STATE_CONNECTED && st == BluetoothGatt.GATT_SUCCESS) {
                    g.requestMtu(64);                                  // room for icon prefix + 40-byte task
                    main.postDelayed(() -> startDiscovery(g), 1500);   // fallback if onMtuChanged never fires
                } else {
                    g.close();
                    gatt = null;
                    connecting = false;
                    connectedAddress = null;
                    resetLink();
                    setStatus(st == BluetoothGatt.GATT_SUCCESS ? "Watch disconnected" : "Could not connect (" + st + ")");
                    main.postDelayed(WatchService.this::startScan, 2000);
                }
            });
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int st) { main.post(() -> startDiscovery(g)); }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int st) { main.post(() -> onDiscovered(g)); }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int st) {
            main.post(() -> {
                Runnable cb = st == BluetoothGatt.GATT_SUCCESS ? opOk : opFail;
                opOk = null; opFail = null;
                if (st != BluetoothGatt.GATT_SUCCESS) setStatus("Send failed (" + st + ")");
                if (cb != null) cb.run();
                opDone();
            });
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int st) { main.post(() -> opDone()); }

        @SuppressWarnings("deprecation")
        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int st) {
            byte[] v = c.getValue() == null ? new byte[0] : c.getValue().clone();
            main.post(() -> {
                java.util.function.Consumer<byte[]> cb = readCb;
                readCb = null;
                if (cb != null && st == BluetoothGatt.GATT_SUCCESS) cb.accept(v);
                opDone();
            });
        }

        @SuppressWarnings("deprecation")
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (!STATUS.equals(c.getUuid())) return;
            byte[] v = c.getValue() == null ? new byte[0] : c.getValue().clone();
            main.post(() -> onStatus(v));
        }
    };

    void onDiscovered(BluetoothGatt g) {
        if (g != gatt) return;
        connecting = false;
        BluetoothGattService svc = g.getService(SVC);
        taskC = svc == null ? null : svc.getCharacteristic(TASK);
        timeC = svc == null ? null : svc.getCharacteristic(TIME);       // null on older firmware
        statusC = svc == null ? null : svc.getCharacteristic(STATUS);   // null on older firmware
        if (taskC == null) { setStatus("That device has no task service"); return; }
        ready = true;
        prefs.edit().putString("last_address", connectedAddress).apply();
        Found f = found.get(connectedAddress);
        setStatus("Connected to " + nameFor(connectedAddress, f));

        if (statusC != null) {
            enqueue(() -> {
                g.setCharacteristicNotification(statusC, true);
                BluetoothGattDescriptor d = statusC.getDescriptor(CCCD);
                if (d == null) return false;
                if (Build.VERSION.SDK_INT >= 33)
                    return g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS;
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                return g.writeDescriptor(d);
            });
        }
        writeTime();
        if (statusC != null) {
            enqueue(() -> {
                readCb = this::onStatus;
                return g.readCharacteristic(statusC);
            });
        }
    }

    // ---------- GATT operation queue ----------
    void enqueue(Op op) {
        ops.add(op);
        pump();
    }

    void pump() {
        if (busy || gatt == null) return;
        Op o = ops.poll();
        if (o == null) return;
        busy = true;
        if (!o.start()) { busy = false; pump(); return; }
        main.postDelayed(opTimeout, 5000);
    }

    void opDone() {
        main.removeCallbacks(opTimeout);
        busy = false;
        pump();
    }

    @SuppressWarnings("deprecation")
    void writeChar(BluetoothGattCharacteristic c, byte[] data, Runnable ok, Runnable fail) {
        enqueue(() -> {
            opOk = ok;
            opFail = fail;
            if (Build.VERSION.SDK_INT >= 33)
                return gatt.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS;
            c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            c.setValue(data);
            return gatt.writeCharacteristic(c);
        });
    }

    // ---------- time ----------
    /** Local wall-clock seconds as uint32 little-endian: UTC plus the phone's zone offset. */
    void writeTime() {
        if (timeC == null) return;
        long now = System.currentTimeMillis();
        long local = (now + TimeZone.getDefault().getOffset(now)) / 1000;
        byte[] b = {(byte) local, (byte) (local >> 8), (byte) (local >> 16), (byte) (local >> 24)};
        writeChar(timeC, b, null, null);
    }

    // ---------- tasks ----------
    /** Status from the watch: [hasTask, doneCount]. doneCount rising means a task was completed. */
    void onStatus(byte[] v) {
        if (v.length < 2) return;
        watchHasTask = v[0] != 0;
        int done = v[1] & 0xFF;
        int last = prefs.getInt("last_done", -1);
        prefs.edit().putInt("last_done", done).apply();
        if (last >= 0 && done != last) {       // first read after install only records the count
            Item it = current != null ? current : new Item(0, "A task");
            current = null;
            doneLog.add(0, new Done(it, System.currentTimeMillis()));
            while (doneLog.size() > MAX_DONE) doneLog.remove(doneLog.size() - 1);
            saveState();
            notifyDone(it.label());
        }
        if (!watchHasTask && current != null) { current = null; saveState(); }   // cleared on the watch itself
        changed();
        trySendNext();
    }

    /** Idle watch plus a waiting list: send the next task. */
    void trySendNext() {
        if (!ready || watchHasTask || queue.isEmpty()) return;
        Item it = queue.remove(0);
        saveState();
        sendItem(it, true);
    }

    void sendItem(Item it, boolean fromQueue) {
        if (!ready || taskC == null) { setStatus("Not connected to a watch"); if (fromQueue) { queue.add(0, it); saveState(); } return; }
        byte[] tb = it.text.getBytes(StandardCharsets.UTF_8);
        if (tb.length > MAX_BYTES) { setStatus("Too long: " + tb.length + " of " + MAX_BYTES + " bytes"); return; }
        byte[] out = tb;
        if (it.icon > 0) {                      // watch format: [0x01, icon id] + UTF-8 text
            out = new byte[tb.length + 2];
            out[0] = 1;
            out[1] = (byte) it.icon;
            System.arraycopy(tb, 0, out, 2, tb.length);
        }
        watchHasTask = true;                    // optimistic: stops a second status update sending another
        writeTime();
        writeChar(taskC, out, () -> {
            current = it;
            saveState();
            setStatus("Sent: " + it.label());
        }, () -> {
            watchHasTask = false;
            if (fromQueue) { queue.add(0, it); saveState(); }
            changed();
        });
        changed();
    }

    static List<Done> doneSnapshot() {
        return inst == null ? new ArrayList<>() : new ArrayList<>(inst.doneLog);
    }

    static List<Item> queueSnapshot() {
        return inst == null ? new ArrayList<>() : new ArrayList<>(inst.queue);
    }
}
