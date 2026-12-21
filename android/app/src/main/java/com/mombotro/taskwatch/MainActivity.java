package com.mombotro.taskwatch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The screen for Task Watch. The Bluetooth link, the task list and the notifications live in
 * WatchService so they keep working with the screen off. This activity only shows state and
 * sends commands.
 */
public class MainActivity extends Activity {
    static final int MAX_BYTES = WatchService.MAX_BYTES;
    static final int REQ_PERM = 1;

    static final int BG = Color.parseColor("#0E1418");
    static final int FG = Color.parseColor("#E8F1F5");
    static final int MUTED = Color.parseColor("#7F939C");
    static final int CYAN = Color.parseColor("#31D8FF");
    static final int PANEL = Color.parseColor("#17222A");

    TextView status, onWatch;
    LinearLayout watchList, queueList, doneList;
    EditText input;
    Button add, sendNow, clear, clearDone;
    ImageButton[] iconBtns;
    int selectedIcon = 0;          // 0 = none, else chore icon id
    String lastPrefill = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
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

    Button button(String label, int fill, int textColor, boolean bold) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        if (bold) b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(rounded(fill, 12));
        return b;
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
        status.setPadding(0, dp(6), 0, dp(4));
        root.addView(status);
        onWatch = text("", 15, FG, false);
        onWatch.setPadding(0, 0, 0, dp(20));
        root.addView(onWatch);

        root.addView(text("WATCHES NEARBY", 12, MUTED, true));
        watchList = new LinearLayout(this);
        watchList.setOrientation(LinearLayout.VERTICAL);
        watchList.setPadding(0, dp(8), 0, dp(20));
        root.addView(watchList);

        root.addView(text("ICON (OPTIONAL)", 12, MUTED, true));
        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setPadding(0, dp(8), 0, dp(20));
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
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_BYTES)});
        input.setBackground(rounded(PANEL, 12));
        input.setPadding(dp(16), dp(14), dp(16), dp(14));
        input.setOnEditorActionListener((v, actionId, e) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) { addToList(); return true; }
            return false;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        root.addView(input, lp);

        add = button("Add to list", CYAN, Color.BLACK, true);
        add.setTextSize(18);
        add.setOnClickListener(v -> addToList());
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(-1, dp(56));
        ap.topMargin = dp(16);
        root.addView(add, ap);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        sendNow = button("Send now", PANEL, FG, false);
        sendNow.setOnClickListener(v -> sendNow());
        clear = button("Clear task", PANEL, FG, false);
        clear.setOnClickListener(v -> WatchService.clearWatch());
        LinearLayout.LayoutParams r1 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        LinearLayout.LayoutParams r2 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        r2.leftMargin = dp(10);
        row2.addView(sendNow, r1);
        row2.addView(clear, r2);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.topMargin = dp(10);
        root.addView(row2, rp);

        TextView upNext = text("UP NEXT", 12, MUTED, true);
        upNext.setPadding(0, dp(28), 0, 0);
        root.addView(upNext);
        queueList = new LinearLayout(this);
        queueList.setOrientation(LinearLayout.VERTICAL);
        queueList.setPadding(0, dp(8), 0, dp(24));
        root.addView(queueList);

        TextView done = text("DONE", 12, MUTED, true);
        root.addView(done);
        doneList = new LinearLayout(this);
        doneList.setOrientation(LinearLayout.VERTICAL);
        doneList.setPadding(0, dp(8), 0, dp(8));
        root.addView(doneList);
        clearDone = button("Clear done list", PANEL, FG, false);
        clearDone.setOnClickListener(v -> { WatchService.clearDoneLog(); refresh(); });
        LinearLayout.LayoutParams cdp = new LinearLayout.LayoutParams(-1, dp(48));
        cdp.bottomMargin = dp(20);
        root.addView(clearDone, cdp);

        TextView stop = text("Stop background connection", 13, MUTED, false);
        stop.setGravity(Gravity.CENTER);
        stop.setPadding(0, dp(12), 0, dp(12));
        stop.setOnClickListener(v -> { WatchService.stop(); refresh(); });
        root.addView(stop);

        setContentView(scroll);
        refresh();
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

    /** Read the form. Returns null (and says why) if there is nothing valid to send. */
    WatchService.Item readForm() {
        String t = input.getText().toString().trim();
        if (t.isEmpty() && selectedIcon == 0) { status.setText("Pick an icon or type a task first"); return null; }
        int n = t.getBytes(StandardCharsets.UTF_8).length;
        if (n > MAX_BYTES) { status.setText("Too long: " + n + " of " + MAX_BYTES + " bytes"); return null; }
        return new WatchService.Item(selectedIcon, t);
    }

    void resetForm() {
        input.setText("");
        selectedIcon = 0;
        lastPrefill = "";
        markIcons();
    }

    void addToList() {
        WatchService.Item it = readForm();
        if (it == null) return;
        WatchService.addTask(it.icon, it.text);
        resetForm();
    }

    void sendNow() {
        WatchService.Item it = readForm();
        if (it == null) return;
        WatchService.sendNow(it.icon, it.text);
        resetForm();
    }

    // Name a watch so two can be told apart. Empty = back to its own name (shown as the hint).
    void renameDialog(String addr, String advertised) {
        WatchService s = WatchService.inst;
        if (s == null) return;
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint(advertised);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        name.setText(s.nickname(addr));
        name.setSelection(name.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("Name this watch")
                .setView(name)
                .setPositiveButton("Save", (d, w) -> WatchService.rename(addr, name.getText().toString()))
                .setNeutralButton("Reset", (d, w) -> WatchService.rename(addr, ""))
                .setNegativeButton("Cancel", null)
                .show();
    }

    void refresh() {
        WatchService s = WatchService.inst;
        boolean ready = s != null && s.ready;
        status.setText(s == null ? "Background connection is off" : s.status);
        if (s == null) onWatch.setText("");
        else if (s.current != null) onWatch.setText("On the watch: " + s.current.label());
        else onWatch.setText(ready ? (s.watchHasTask ? "The watch has a task" : "The watch has no task") : "");

        for (Button b : new Button[]{sendNow, clear}) { b.setEnabled(ready); b.setAlpha(ready ? 1f : 0.4f); }
        add.setEnabled(s != null);
        add.setAlpha(s != null ? 1f : 0.4f);

        watchList.removeAllViews();
        if (s == null || s.found.isEmpty()) {
            watchList.addView(text(s == null ? "Open the app to restart it" : "Looking for a watch…", 15, MUTED, false));
        } else {
            List<Map.Entry<String, WatchService.Found>> es = new ArrayList<>(s.found.entrySet());
            Collections.sort(es, (a, c) -> c.getValue().rssi - a.getValue().rssi);
            for (Map.Entry<String, WatchService.Found> e : es) {
                String addr = e.getKey();
                boolean isConn = ready && addr.equals(s.connectedAddress);
                Button btn = button(s.nameFor(addr, e.getValue()) + (isConn ? "   ✓ connected" : "   tap to connect  ·  " + e.getValue().rssi + " dBm"),
                        isConn ? CYAN : PANEL, isConn ? Color.BLACK : FG, false);
                btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                btn.setTextSize(16);
                btn.setOnClickListener(v -> WatchService.connectTo(addr));
                btn.setOnLongClickListener(v -> { renameDialog(addr, e.getValue().name); return true; });
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(52));
                p.bottomMargin = dp(8);
                watchList.addView(btn, p);
            }
            watchList.addView(text("Long-press a watch to name it", 13, MUTED, false));
        }

        queueList.removeAllViews();
        List<WatchService.Item> q = WatchService.queueSnapshot();
        if (q.isEmpty()) {
            queueList.addView(text("The list is empty. Add tasks and they go to the watch one at a time as each is done.", 14, MUTED, false));
        }
        for (int i = 0; i < q.size(); i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(rounded(PANEL, 12));
            row.setPadding(dp(14), 0, dp(4), 0);
            WatchService.Item it = q.get(i);
            TextView label = text((i + 1) + "   " + it.label(), 17, FG, false);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
            Button x = button("✕", PANEL, MUTED, false);
            x.setBackground(null);
            x.setOnClickListener(v -> { WatchService.removeQueued(idx); refresh(); });
            row.addView(x, new LinearLayout.LayoutParams(dp(56), dp(52)));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(52));
            p.bottomMargin = dp(8);
            queueList.addView(row, p);
        }

        doneList.removeAllViews();
        List<WatchService.Done> ds = WatchService.doneSnapshot();
        if (ds.isEmpty()) doneList.addView(text("Finished tasks show up here.", 14, MUTED, false));
        SimpleDateFormat fmt = new SimpleDateFormat("EEE h:mm a", Locale.getDefault());
        clearDone.setEnabled(!ds.isEmpty());
        clearDone.setAlpha(ds.isEmpty() ? 0.4f : 1f);
        for (int i = 0; i < ds.size(); i++) {
            final int idx = i;
            WatchService.Done d = ds.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(rounded(PANEL, 12));
            row.setPadding(dp(14), 0, dp(4), 0);
            TextView check = text("✓", 17, CYAN, true);
            check.setPadding(0, 0, dp(12), 0);
            row.addView(check);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(text(d.item.label(), 16, FG, false));
            col.addView(text(fmt.format(new java.util.Date(d.at)), 12, MUTED, false));
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
            Button x = button("✕", PANEL, MUTED, false);
            x.setBackground(null);
            x.setOnClickListener(v -> { WatchService.removeDone(idx); refresh(); });
            row.addView(x, new LinearLayout.LayoutParams(dp(56), dp(56)));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, dp(60));
            rp.bottomMargin = dp(8);
            doneList.addView(row, rp);
        }
    }

    // ---------- permissions + service ----------
    String[] needed() {
        List<String> n = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            n.add(Manifest.permission.BLUETOOTH_SCAN);
            n.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            n.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33) n.add(Manifest.permission.POST_NOTIFICATIONS);
        return n.toArray(new String[0]);
    }

    boolean hasBlePerms() {
        for (String p : needed()) {
            if (p.equals(Manifest.permission.POST_NOTIFICATIONS)) continue;   // helpful, not required
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    boolean hasAllPerms() {
        for (String p : needed()) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        WatchService.onChanged = this::refresh;
        if (!hasAllPerms()) {
            status.setText("Allow Bluetooth and notifications");
            requestPermissions(needed(), REQ_PERM);
        } else {
            startWatchService();
        }
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        WatchService.onChanged = null;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != REQ_PERM) return;
        if (hasBlePerms()) startWatchService();
        else status.setText("Bluetooth permission is needed to find the watch");
    }

    void startWatchService() {
        startForegroundService(new Intent(this, WatchService.class));
    }
}
