package com.mombotro.taskwatch;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Sends one short task to the ADD Task Watch over BLE. The watch holds a single task: a new
 * write replaces it, and an empty write clears it. Service and characteristic UUIDs match
 * firmware/toaster_fw/toaster_fw.ino.
 */
public class MainActivity extends Activity {
    static final UUID SVC = UUID.fromString("a4d70001-7a5c-4e3b-9c1f-0add7a5c0001");
    static final UUID TASK = UUID.fromString("a4d70002-7a5c-4e3b-9c1f-0add7a5c0001");
    static final int MAX_BYTES = 40;
    static final int REQ_PERM = 1;
    static final String PREF_LAST = "last_address";

    static final int BG = Color.parseColor("#0E1418");
    static final int FG = Color.parseColor("#E8F1F5");
    static final int MUTED = Color.parseColor("#7F939C");
    static final int CYAN = Color.parseColor("#31D8FF");
    static final int PANEL = Color.parseColor("#17222A");

    final Handler ui = new Handler(Looper.getMainLooper());
    final Map<String, BluetoothDevice> found = new LinkedHashMap<>();
    final Map<String, Integer> rssi = new LinkedHashMap<>();
    final Map<String, String> names = new LinkedHashMap<>();

    BluetoothAdapter adapter;
    BluetoothLeScanner scanner;
    BluetoothGatt gatt;
    BluetoothGattCharacteristic taskChar;
    SharedPreferences prefs;
    boolean scanning, connecting, discoveryStarted;
    String connectedAddress;

    TextView status;
    LinearLayout watchList;
    EditText input;
    Button send, clear;
    ImageButton[] iconBtns;
    int selectedIcon = 0;          // 0 = none, else chore icon id
    String lastPrefill = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("taskwatch", MODE_PRIVATE);
        buildUi();
    }

    // ---------- UI ----------
    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    GradientDrawable rounded(int fill, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(40), dp(20), dp(24));
        scroll.addView(root);

        root.addView(text("Task Watch", 28, CYAN, true));
        status = text("Starting…", 15, MUTED, false);
        status.setPadding(0, dp(6), 0, dp(24));
        root.addView(status);

        root.addView(text("WATCHES NEARBY", 12, MUTED, true));
        watchList = new LinearLayout(this);
        watchList.setOrientation(LinearLayout.VERTICAL);
        watchList.setPadding(0, dp(8), 0, dp(24));
        root.addView(watchList);

        root.addView(text("ICON (OPTIONAL)", 12, MUTED, true));
        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setPadding(0, dp(8), 0, dp(24));
        iconBtns = new ImageButton[ChoreIcons.IDS.length];
        for (int i = 0; i < iconBtns.length; i++) {
            ImageButton ib = new ImageButton(this);
            ib.setImageResource(ChoreIcons.DRAWABLES[i]);
            ib.setScaleType(ImageView.ScaleType.FIT_CENTER);
            ib.setPadding(dp(8), dp(8), dp(8), dp(8));
            ib.setContentDescription(ChoreIcons.LABELS[i]);
            final int idx = i;
            ib.setOnClickListener(v -> selectIcon(idx));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(0, dp(76), 1f);
            if (i > 0) ip.leftMargin = dp(8);
            iconRow.addView(ib, ip);
            iconBtns[i] = ib;
        }
        root.addView(iconRow);
        markIcons();

        root.addView(text("TASK", 12, MUTED, true));
        input = new EditText(this);
        input.setHint("Fold laundry");
        input.setHintTextColor(MUTED);
        input.setTextColor(FG);
        input.setTextSize(24);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_BYTES)});
        input.setBackground(rounded(PANEL, 12));
        input.setPadding(dp(16), dp(14), dp(16), dp(14));
        input.setOnEditorActionListener((v, actionId, e) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) { sendTask(); return true; }
            return false;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        root.addView(input, lp);

        send = new Button(this);
        send.setText("Send to watch");
        send.setTextSize(18);
        send.setAllCaps(false);
        send.setTextColor(Color.BLACK);
        send.setTypeface(Typeface.DEFAULT_BOLD);
        send.setBackground(rounded(CYAN, 12));
        send.setOnClickListener(v -> sendTask());
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, dp(56));
        sp.topMargin = dp(16);
        root.addView(send, sp);

        clear = new Button(this);
        clear.setText("Clear task");
        clear.setAllCaps(false);
        clear.setTextColor(FG);
        clear.setBackground(rounded(PANEL, 12));
        clear.setOnClickListener(v -> writeTask(new byte[0], "Cleared"));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, dp(48));
        cp.topMargin = dp(10);
        root.addView(clear, cp);

        setContentView(scroll);
        refreshUi();
    }

    // Tap an icon to pick it (fills the task text with its name); tap again to drop it.
    void selectIcon(int idx) {
        int id = ChoreIcons.IDS[idx];
        String label = ChoreIcons.LABELS[idx];
        String cur = input.getText().toString();
        if (selectedIcon == id) {
            selectedIcon = 0;
            if (cur.equals(label)) input.setText("");
        } else {
            selectedIcon = id;
            if (cur.isEmpty() || cur.equals(lastPrefill)) { input.setText(label); input.setSelection(label.length()); }
            lastPrefill = label;
        }
        markIcons();
    }

    void markIcons() {
        for (int i = 0; i < iconBtns.length; i++) {
            GradientDrawable g = rounded(PANEL, 12);
            if (ChoreIcons.IDS[i] == selectedIcon) g.setStroke(dp(3), CYAN);
            iconBtns[i].setBackground(g);
            iconBtns[i].setAlpha(selectedIcon == 0 || ChoreIcons.IDS[i] == selectedIcon ? 1f : 0.45f);
        }
    }

    void setStatus(String s) { ui.post(() -> status.setText(s)); }

    void refreshUi() {
        ui.post(() -> {
            boolean ready = taskChar != null;
            send.setEnabled(ready);
            clear.setEnabled(ready);
            send.setAlpha(ready ? 1f : 0.4f);
            clear.setAlpha(ready ? 1f : 0.4f);
            watchList.removeAllViews();
            if (found.isEmpty()) {
                watchList.addView(text(scanning ? "Looking for a watch…" : "No watch found", 15, MUTED, false));
                return;
            }
            List<String> addrs = new ArrayList<>(found.keySet());
            Collections.sort(addrs, (a, c) -> rssi.get(c) - rssi.get(a));
            for (String a : addrs) {
                boolean isConn = a.equals(connectedAddress) && taskChar != null;
                Button btn = new Button(this);
                btn.setAllCaps(false);
                btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                btn.setTextSize(16);
                btn.setTextColor(isConn ? Color.BLACK : FG);
                btn.setBackground(rounded(isConn ? CYAN : PANEL, 12));
                btn.setText(names.get(a) + (isConn ? "   ✓ connected" : "   tap to connect  ·  " + rssi.get(a) + " dBm"));
                btn.setOnClickListener(v -> connect(a));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(52));
                p.bottomMargin = dp(8);
                watchList.addView(btn, p);
            }
        });
    }

    // ---------- permissions + scanning ----------
    String[] needed() {
        if (Build.VERSION.SDK_INT >= 31)
            return new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    boolean hasPerms() {
        for (String p : needed())
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!hasPerms()) {
            setStatus("Allow Bluetooth access to find the watch");
            requestPermissions(needed(), REQ_PERM);
        } else {
            startScan();
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != REQ_PERM) return;
        if (hasPerms()) startScan();
        else setStatus("Bluetooth permission is needed to find the watch");
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopScan();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (gatt != null) { gatt.close(); gatt = null; }
    }

    final ScanCallback scanCb = new ScanCallback() {
        @Override
        public void onScanResult(int type, ScanResult r) {
            ScanRecord rec = r.getScanRecord();
            String name = rec != null && rec.getDeviceName() != null ? rec.getDeviceName() : null;
            boolean hasSvc = false;
            if (rec != null && rec.getServiceUuids() != null)
                for (ParcelUuid u : rec.getServiceUuids()) if (SVC.equals(u.getUuid())) hasSvc = true;
            if (!hasSvc && (name == null || !name.startsWith("ADD Watch"))) return;
            String addr = r.getDevice().getAddress();
            found.put(addr, r.getDevice());
            rssi.put(addr, r.getRssi());
            names.put(addr, name != null ? name : "ADD Watch");
            if (!connecting && gatt == null && addr.equals(prefs.getString(PREF_LAST, ""))) connect(addr);
            refreshUi();
        }

        @Override
        public void onScanFailed(int code) { setStatus("Scan failed (" + code + ")"); }
    };

    void startScan() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null || !adapter.isEnabled()) { setStatus("Turn Bluetooth on"); return; }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null || scanning) return;
        found.clear(); rssi.clear(); names.clear();
        scanner.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb);
        scanning = true;
        if (taskChar == null) setStatus("Looking for the watch…");
        refreshUi();
        // Exactly one watch in range after a moment: connect without asking.
        ui.postDelayed(() -> {
            if (gatt == null && !connecting && taskChar == null && found.size() == 1)
                connect(found.keySet().iterator().next());
        }, 2500);
    }

    void stopScan() {
        if (scanner != null && scanning && hasPerms()) scanner.stopScan(scanCb);
        scanning = false;
    }

    // ---------- connection ----------
    void connect(String addr) {
        BluetoothDevice d = found.get(addr);
        if (d == null || connecting) return;
        if (gatt != null) { gatt.close(); gatt = null; taskChar = null; }
        connecting = true;
        discoveryStarted = false;
        connectedAddress = addr;
        setStatus("Connecting to " + names.get(addr) + "…");
        stopScan();
        gatt = d.connectGatt(this, false, gattCb, BluetoothDevice.TRANSPORT_LE);
    }

    void startDiscovery(BluetoothGatt g) {
        if (discoveryStarted) return;
        discoveryStarted = true;
        g.discoverServices();
    }

    final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int st, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED && st == BluetoothGatt.GATT_SUCCESS) {
                g.requestMtu(64);                              // room for a 40-byte task in one write
                ui.postDelayed(() -> startDiscovery(g), 1500); // fallback if onMtuChanged never fires
            } else {
                g.close();
                gatt = null;
                taskChar = null;
                connecting = false;
                connectedAddress = null;
                setStatus(st == BluetoothGatt.GATT_SUCCESS ? "Watch disconnected" : "Could not connect (" + st + ")");
                refreshUi();
                ui.post(MainActivity.this::startScan);
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int st) { startDiscovery(g); }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int st) {
            connecting = false;
            BluetoothGattService svc = g.getService(SVC);
            taskChar = svc == null ? null : svc.getCharacteristic(TASK);
            if (taskChar == null) {
                setStatus("That device has no task service");
            } else {
                prefs.edit().putString(PREF_LAST, connectedAddress).apply();
                setStatus("Connected to " + names.get(connectedAddress));
            }
            refreshUi();
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int st) {
            setStatus(st == BluetoothGatt.GATT_SUCCESS ? pendingOk : "Send failed (" + st + ")");
        }
    };

    // ---------- sending ----------
    String pendingOk = "Sent";

    void sendTask() {
        String t = input.getText().toString().trim();
        if (t.isEmpty() && selectedIcon == 0) { setStatus("Pick an icon or type a task first"); return; }
        byte[] tb = t.getBytes(StandardCharsets.UTF_8);
        if (tb.length > MAX_BYTES) { setStatus("Too long: " + tb.length + " of " + MAX_BYTES + " bytes"); return; }
        byte[] out = tb;
        if (selectedIcon > 0) {              // watch format: [0x01, icon id] + UTF-8 text
            out = new byte[tb.length + 2];
            out[0] = 1;
            out[1] = (byte) selectedIcon;
            System.arraycopy(tb, 0, out, 2, tb.length);
        }
        writeTask(out, "Sent: " + (t.isEmpty() ? "icon" : t));
        input.setText("");
        selectedIcon = 0;
        lastPrefill = "";
        markIcons();
    }

    @SuppressWarnings("deprecation")
    void writeTask(byte[] bytes, String okMessage) {
        if (gatt == null || taskChar == null) { setStatus("Not connected to a watch"); return; }
        pendingOk = okMessage;
        boolean started;
        if (Build.VERSION.SDK_INT >= 33) {
            started = gatt.writeCharacteristic(taskChar, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                    == BluetoothGatt.GATT_SUCCESS;
        } else {
            taskChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            taskChar.setValue(bytes);
            started = gatt.writeCharacteristic(taskChar);
        }
        if (!started) setStatus("Send failed to start, try again");
    }
}
