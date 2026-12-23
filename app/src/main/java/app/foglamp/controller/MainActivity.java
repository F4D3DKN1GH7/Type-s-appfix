package app.foglamp.controller;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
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
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** The whole app: one screen, built in code, no extra libraries. */
public class MainActivity extends Activity implements LampManager.Host {

    private static final int BG = 0xff111214, PANEL = 0xff1b1d21, LINE = 0xff2b2e34, TEXT = 0xffeceef1,
            MUTED = 0xff9aa0a8, ACCENT = 0xff4da3ff, OK = 0xff3ecf8e, BAD = 0xffff6b6b, BTN = 0xff262a31;
    private static final int REQ_PERMS = 1, REQ_ENABLE_BT = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Protocol.LightState state = new Protocol.LightState();
    private final List<Button> paletteButtons = new ArrayList<>(), modeButtons = new ArrayList<>(), presetButtons = new ArrayList<>(),
            testButtons = new ArrayList<>();
    private final StringBuilder logText = new StringBuilder();

    private SharedPreferences prefs;
    private LampManager manager;
    private LinearLayout lampList, nearbyList, subRow;
    private TextView statusText, modeLabel, brightLabel, speedLabel, voltLabel, lvpInfo, logView, hint;
    private Button powerBtn, findBtn, readBtn;
    private CheckBox showAll;
    private View swatch;
    private EditText passwordField;
    private Protocol.Voltage lastVoltage;
    private final Runnable sendLight = () -> manager.sendLight();
    private int testIndex = Protocol.FIRST_HIDDEN_COLOR;
    private TextView testLabel;
    private SeekBar testSlider;
    private final Runnable sendTest = () -> manager.sendIndexTest(testIndex);

    // ---------- lifecycle ----------

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        prefs = getSharedPreferences("ui", MODE_PRIVATE);
        loadState();
        manager = new LampManager(this, this);
        setContentView(buildUi());
        render();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!hasPermissions()) {
            requestPermissions(requiredPermissions(), REQ_PERMS);
            return;
        }
        startIfReady();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Nothing runs in the background: stop scanning and drop the lamps when the app leaves the screen.
        manager.setForeground(false);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != REQ_PERMS) return;
        if (hasPermissions()) startIfReady();
        else hint("Bluetooth permission is needed to find the lamps. Allow \"Nearby devices\" in the app's settings.", true);
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REQ_ENABLE_BT) startIfReady();
    }

    private void startIfReady() {
        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        BluetoothAdapter a = bm == null ? null : bm.getAdapter();
        if (a == null) { hint("This phone has no Bluetooth.", true); return; }
        if (!a.isEnabled()) {
            hint("Turn on Bluetooth to find the lamps.", true);
            try { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT); }
            catch (SecurityException ignored) { }
            return;
        }
        hint(null, false);
        boolean first = manager.lamps().isEmpty();
        manager.setForeground(true);
        if (first) manager.setBrowsing(true);
        render();
    }

    private String[] requiredPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private boolean hasPermissions() {
        for (String p : requiredPermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    // ---------- LampManager.Host ----------

    @Override public Protocol.LightState lightState() { return state; }

    @Override public String password() { return prefs.getString("password", ""); }

    @Override public void onLampsChanged() { render(); }

    @Override
    public void onVoltage(Protocol.Voltage v) {
        lastVoltage = v;
        renderVoltage();
    }

    @Override
    public void log(String line) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        logText.insert(0, t + "  " + line + "\n");
        if (logText.length() > 8000) logText.setLength(8000);
        if (logView != null) logView.setText(logText);
    }

    // ---------- state ----------

    private void loadState() {
        state.on = prefs.getBoolean("on", true);
        state.mode = prefs.getInt("mode", 1);
        state.sub = prefs.getInt("sub", 1);
        state.color = prefs.getInt("color", 0);
        state.brightness = prefs.getInt("brightness", 100);
        state.speed = prefs.getInt("speed", 50);
    }

    private void apply(boolean immediate) {
        prefs.edit().putBoolean("on", state.on).putInt("mode", state.mode).putInt("sub", state.sub)
                .putInt("color", state.color).putInt("brightness", state.brightness).putInt("speed", state.speed).apply();
        render();
        main.removeCallbacks(sendLight);
        main.postDelayed(sendLight, immediate ? 0 : 90);
    }

    // ---------- UI ----------

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout root = vertical();
        root.setPadding(dp(16), dp(20), dp(16), dp(32));
        scroll.addView(root);

        TextView title = text("Fog Lamp Controller", 22, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        // Lamps
        LinearLayout lampsPanel = panel(root);
        LinearLayout row = horizontal();
        findBtn = button("Find lamps", true);
        findBtn.setOnClickListener(v -> manager.setBrowsing(!manager.isBrowsing()));
        row.addView(findBtn, new LinearLayout.LayoutParams(0, dp(48), 1));
        powerBtn = button("On", false);
        powerBtn.setOnClickListener(v -> { state.on = !state.on; apply(true); });
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(88), dp(48));
        pp.leftMargin = dp(10);
        row.addView(powerBtn, pp);
        lampsPanel.addView(row);
        statusText = text("", 13, MUTED);
        statusText.setPadding(0, dp(8), 0, 0);
        lampsPanel.addView(statusText);
        hint = text("", 13, 0xffffcf6b);
        hint.setVisibility(View.GONE);
        lampsPanel.addView(hint);
        lampList = vertical();
        lampsPanel.addView(lampList);
        nearbyList = vertical();
        lampsPanel.addView(nearbyList);

        // Color
        LinearLayout colorPanel = panel(root);
        LinearLayout colorHead = labelRow(colorPanel, "Color");
        swatch = new View(this);
        colorHead.addView(swatch, new LinearLayout.LayoutParams(dp(26), dp(26)));
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(12);
        for (int r = 0; r < 4; r++) {
            for (int h = 0; h < 12; h++) {
                int idx = h * 4 + r;
                Button b = new Button(this);
                b.setTag(idx);
                b.setOnClickListener(v -> { state.color = idx; state.on = true; apply(true); });
                GridLayout.LayoutParams lp = new GridLayout.LayoutParams(GridLayout.spec(r), GridLayout.spec(h, 1f));
                lp.width = 0;
                lp.height = dp(30);
                lp.setMargins(dp(2), dp(2), dp(2), dp(2));
                grid.addView(b, lp);
                paletteButtons.add(b);
            }
        }
        colorPanel.addView(grid);
        Button white = button("White", false);
        white.setTag(48);
        white.setTextColor(0xff111111);
        white.setOnClickListener(v -> { state.color = 48; state.on = true; apply(true); });
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        wp.topMargin = dp(6);
        colorPanel.addView(white, wp);
        paletteButtons.add(white);

        // Brightness & speed
        LinearLayout sliders = panel(root);
        brightLabel = valueLabel(labelRow(sliders, "Brightness"));
        sliders.addView(slider(1, 100, state.brightness, v -> { state.brightness = v; apply(false); }));
        speedLabel = valueLabel(labelRow(sliders, "Speed (effects)"));
        sliders.addView(slider(0, 100, state.speed, v -> { state.speed = v; apply(false); }));

        // Modes
        LinearLayout modes = panel(root);
        modeLabel = valueLabel(labelRow(modes, "Mode"));
        GridLayout modeGrid = new GridLayout(this);
        modeGrid.setColumnCount(4);
        for (int i = 0; i < Protocol.MODE_IDS.length; i++) {
            int id = Protocol.MODE_IDS[i];
            Button b = button(Protocol.MODE_NAMES[i], false);
            b.setTag(id);
            b.setOnClickListener(v -> { state.mode = id; state.on = true; apply(true); });
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams(GridLayout.spec(i / 4), GridLayout.spec(i % 4, 1f));
            lp.width = 0;
            lp.height = dp(46);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            modeGrid.addView(b, lp);
            modeButtons.add(b);
        }
        modes.addView(modeGrid);
        subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.VERTICAL);
        modes.addView(subRow);

        // Battery protection
        LinearLayout battery = panel(root);
        voltLabel = valueLabel(labelRow(battery, "Battery protection"));
        battery.addView(text("The lamps have no shut-off timer. They switch themselves off only when the car " +
                "battery drops below a set voltage. This shows and changes that setting.", 13, MUTED));
        LinearLayout presets = horizontal();
        presets.setPadding(0, dp(8), 0, 0);
        for (int i = 0; i < Protocol.PRESET_NAMES.length; i++) {
            int idx = i;
            Button b = button(Protocol.PRESET_NAMES[i], false);
            b.setTag(Protocol.PRESET_NAMES[i]);
            b.setOnClickListener(v -> choosePreset(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), 1);
            lp.setMargins(dp(3), 0, dp(3), 0);
            presets.addView(b, lp);
            presetButtons.add(b);
        }
        battery.addView(presets);
        lvpInfo = text("Connect, then tap Read.", 13, MUTED);
        lvpInfo.setPadding(0, dp(8), 0, 0);
        battery.addView(lvpInfo);
        readBtn = button("Read from lamps", false);
        readBtn.setOnClickListener(v -> manager.readVoltage());
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        rp.topMargin = dp(8);
        battery.addView(readBtn, rp);

        buildColorTest(root);

        // Password & log
        LinearLayout misc = panel(root);
        labelRow(misc, "Lamp password & log");
        misc.addView(text("Leave blank unless you set a password on the lamps in the old app. " +
                "It is kept only on this phone.", 13, MUTED));
        passwordField = new EditText(this);
        passwordField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passwordField.setTextColor(TEXT);
        passwordField.setHintTextColor(MUTED);
        passwordField.setHint("Lamp password (optional)");
        passwordField.setSingleLine(true);
        passwordField.setText(password());
        LinearLayout pwRow = horizontal();
        pwRow.addView(passwordField, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button savePw = button("Save", false);
        savePw.setOnClickListener(v -> {
            prefs.edit().putString("password", passwordField.getText().toString().trim()).apply();
            manager.sendPassword();
            log("Password saved");
        });
        pwRow.addView(savePw, new LinearLayout.LayoutParams(dp(80), dp(46)));
        misc.addView(pwRow);
        logView = text("", 11, MUTED);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setPadding(0, dp(8), 0, 0);
        misc.addView(logView);
        return scroll;
    }

    /** Temporary panel for finding out whether the lamps accept colors beyond the 49 known ones. */
    private void buildColorTest(LinearLayout root) {
        LinearLayout p = panel(root);
        labelRow(p, "Color test (experimental)");
        p.addView(text("Tries colors the official app never sends. Use it parked. " +
                "If the lamps act oddly, tap Back to normal, or cut their power and turn them on again.", 13, 0xffffcf6b));

        TextView one = text("1. Tap each one. Blue means full color works. Red means it was ignored.", 13, MUTED);
        one.setPadding(0, dp(12), 0, dp(8));
        p.addView(one);
        LinearLayout tests = horizontal();
        for (int i = 0; i < Protocol.RGB_TEST_NAMES.length; i++) {
            int n = i;
            testButton(tests, Protocol.RGB_TEST_NAMES[i], () -> manager.sendRgbTest(n));
        }
        p.addView(tests);

        TextView two = text("2. Step through the extra color numbers and note any new colors.", 13, MUTED);
        two.setPadding(0, dp(14), 0, 0);
        p.addView(two);
        testSlider = slider(Protocol.FIRST_HIDDEN_COLOR, 255, testIndex, this::tryIndex);
        p.addView(testSlider);
        LinearLayout steps = horizontal();
        testButton(steps, "−", () -> tryIndex(testIndex - 1));
        testLabel = text("Number " + testIndex, 15, TEXT);
        testLabel.setGravity(Gravity.CENTER);
        steps.addView(testLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        testButton(steps, "+", () -> tryIndex(testIndex + 1));
        p.addView(steps);

        LinearLayout back = horizontal();
        back.setPadding(0, dp(12), 0, 0);
        testButton(back, "Back to normal", () -> apply(true));
        p.addView(back);
    }

    private void testButton(LinearLayout row, String label, Runnable action) {
        Button b = button(label, false);
        b.setTextSize(13);
        b.setOnClickListener(v -> {
            main.removeCallbacks(sendTest);
            main.removeCallbacks(sendLight);
            action.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(46), 1);
        lp.setMargins(dp(3), 0, dp(3), 0);
        row.addView(b, lp);
        testButtons.add(b);
    }

    private void tryIndex(int index) {
        testIndex = Math.max(Protocol.FIRST_HIDDEN_COLOR, Math.min(255, index));
        testLabel.setText("Number " + testIndex);
        testSlider.setProgress(testIndex);
        main.removeCallbacks(sendLight);
        main.removeCallbacks(sendTest);
        main.postDelayed(sendTest, 90);
    }

    private void choosePreset(int idx) {
        if (idx == 0) {
            new AlertDialog.Builder(this)
                    .setMessage("Turn off battery protection? The lamps will then stay on until the battery is flat.")
                    .setPositiveButton("Turn off", (d, w) -> manager.setPreset(0))
                    .setNegativeButton("Cancel", null)
                    .show();
        } else {
            manager.setPreset(idx);
        }
    }

    private void render() {
        if (statusText == null) return;
        boolean connected = manager.anyConnected();
        powerBtn.setEnabled(connected);
        powerBtn.setAlpha(connected ? 1f : 0.45f);
        powerBtn.setText(state.on ? "On" : "Off");
        style(powerBtn, state.on ? OK : BTN, false);
        powerBtn.setTextColor(state.on ? 0xff08130d : TEXT);
        readBtn.setEnabled(connected);
        for (Button b : presetButtons) b.setEnabled(connected);
        for (Button b : testButtons) {
            b.setEnabled(connected);
            b.setAlpha(connected ? 1f : 0.45f);
        }
        testSlider.setEnabled(connected);
        findBtn.setText(manager.isBrowsing() ? "Done" : "Find lamps");

        // remembered lamps
        lampList.removeAllViews();
        int nConnected = 0;
        for (LampManager.Lamp l : manager.lamps()) {
            if (l.state == LampManager.CONNECTED) nConnected++;
            String st = l.state == LampManager.CONNECTED ? "connected" : l.state == LampManager.CONNECTING ? "connecting…" : "waiting for lamp";
            int dot = l.state == LampManager.CONNECTED ? OK : l.state == LampManager.CONNECTING ? ACCENT : BAD;
            LinearLayout r = deviceRow(dot, l.label(), st);
            Button forget = smallButton("Forget");
            forget.setOnClickListener(v -> manager.forget(l));
            r.addView(forget);
            lampList.addView(r);
        }
        if (manager.lamps().isEmpty()) statusText.setText("No lamps yet. Tap Find lamps and pick yours from the list.");
        else statusText.setText(nConnected + " of " + manager.lamps().size() + " lamp(s) connected" + (manager.isScanning() ? " · searching" : ""));

        // nearby devices
        nearbyList.removeAllViews();
        if (manager.isBrowsing()) {
            TextView head = text("Nearby", 13, MUTED);
            head.setPadding(0, dp(12), 0, dp(4));
            nearbyList.addView(head);
            if (showAll == null) {
                showAll = new CheckBox(this);
                showAll.setText("Show all nearby devices");
                showAll.setTextColor(MUTED);
                showAll.setOnCheckedChangeListener((c, on) -> render());
            }
            if (showAll.getParent() != null) ((ViewGroup) showAll.getParent()).removeView(showAll);
            nearbyList.addView(showAll);
            List<LampManager.Seen> list = manager.nearby(showAll.isChecked());
            if (list.isEmpty()) {
                nearbyList.addView(text(showAll.isChecked() ? "Nothing heard yet…"
                        : "No fog lamps heard yet. Make sure the lamps have power and nothing else is connected to them, " +
                        "or tick \"Show all nearby devices\".", 13, MUTED));
            }
            for (LampManager.Seen s : list) {
                String name = s.name != null ? s.name : "(no name)";
                String detail = s.address + " · " + s.rssi + " dBm" + (s.isLamp ? " · fog lamp" : "")
                        + (TextUtils.isEmpty(s.services) ? "" : " · " + s.services);
                LinearLayout r = deviceRow(s.isLamp ? OK : MUTED, name, detail);
                Button use = smallButton("Use");
                use.setOnClickListener(v -> { manager.pick(s); manager.setBrowsing(false); });
                r.addView(use);
                nearbyList.addView(r);
            }
        }

        // color, modes, sliders
        for (Button b : paletteButtons) {
            int idx = (Integer) b.getTag();
            int c = 0xff000000 | Protocol.paletteRgb(idx);
            GradientDrawable g = new GradientDrawable();
            g.setColor(c);
            g.setCornerRadius(dp(7));
            g.setStroke(dp(idx == state.color ? 3 : 1), idx == state.color ? ACCENT : 0x66000000);
            b.setBackground(g);
        }
        GradientDrawable sw = new GradientDrawable();
        sw.setColor(0xff000000 | Protocol.paletteRgb(state.color));
        sw.setCornerRadius(dp(7));
        swatch.setBackground(sw);
        for (Button b : modeButtons) style(b, BTN, (Integer) b.getTag() == state.mode);
        String modeName = "";
        for (int i = 0; i < Protocol.MODE_IDS.length; i++) if (Protocol.MODE_IDS[i] == state.mode) modeName = Protocol.MODE_NAMES[i];
        boolean hasSub = Protocol.LightState.hasSub(state.mode);
        modeLabel.setText(hasSub ? modeName + " " + state.sub : modeName);
        subRow.removeAllViews();
        if (hasSub) {
            for (int rowStart = 1; rowStart <= 10; rowStart += 5) {
                LinearLayout r = horizontal();
                r.setPadding(0, dp(6), 0, 0);
                for (int i = rowStart; i < rowStart + 5; i++) {
                    int n = i;
                    Button b = button(String.valueOf(i), false);
                    style(b, BTN, i == state.sub);
                    b.setOnClickListener(v -> { state.sub = n; apply(true); });
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1);
                    lp.setMargins(dp(3), 0, dp(3), 0);
                    r.addView(b, lp);
                }
                subRow.addView(r);
            }
        }
        brightLabel.setText(state.brightness + "%");
        speedLabel.setText(String.valueOf(state.speed));
        renderVoltage();
    }

    private void renderVoltage() {
        Protocol.Voltage v = lastVoltage;
        String name = v == null ? null : v.presetName();
        for (Button b : presetButtons) style(b, BTN, b.getTag().equals(name));
        if (v == null) { voltLabel.setText("—"); return; }
        voltLabel.setText(String.format(Locale.US, "Battery now %.1f V", v.current / 10f));
        if (v.disabled()) {
            lvpInfo.setText("Protection is OFF: the lamps will stay on until the battery is flat.");
        } else {
            lvpInfo.setText(String.format(Locale.US,
                    "%s: off after the battery stays under %.1f V for %s, or under %.1f V for %s. They can turn back on above %.1f V.",
                    name, v.lLevel / 10f, duration(v.lTime), v.llLevel / 10f, duration(v.llTime), v.recovery / 10f));
        }
    }

    private static String duration(int s) {
        return s >= 60 && s % 60 == 0 ? (s / 60) + " min" : s + " s";
    }

    private void hint(String msg, boolean show) {
        if (hint == null) return;
        hint.setText(msg);
        hint.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    // ---------- small view helpers ----------

    private interface IntCallback { void on(int v); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout vertical() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout horizontal() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private LinearLayout panel(LinearLayout root) {
        LinearLayout p = vertical();
        GradientDrawable g = new GradientDrawable();
        g.setColor(PANEL);
        g.setCornerRadius(dp(14));
        g.setStroke(dp(1), LINE);
        p.setBackground(g);
        p.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        root.addView(p, lp);
        return p;
    }

    private LinearLayout labelRow(LinearLayout parent, String label) {
        LinearLayout r = horizontal();
        TextView t = text(label, 13, MUTED);
        r.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.setPadding(0, 0, 0, dp(8));
        parent.addView(r);
        return r;
    }

    private TextView valueLabel(LinearLayout row) {
        TextView t = text("", 13, MUTED);
        row.addView(t);
        return t;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String label, boolean primary) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primary ? Color.WHITE : TEXT);
        style(b, primary ? ACCENT : BTN, false);
        return b;
    }

    private Button smallButton(String label) {
        Button b = button(label, false);
        b.setTextSize(13);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), dp(4), dp(12), dp(4));
        return b;
    }

    private void style(Button b, int fill, boolean selected) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(10));
        g.setStroke(dp(selected ? 2 : 1), selected ? ACCENT : LINE);
        b.setBackground(g);
        b.setStateListAnimator(null);
    }

    private LinearLayout deviceRow(int dotColor, String title, String detail) {
        LinearLayout r = horizontal();
        r.setPadding(0, dp(6), 0, dp(6));
        View dot = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(dotColor);
        dot.setBackground(g);
        LinearLayout.LayoutParams dp9 = new LinearLayout.LayoutParams(dp(9), dp(9));
        dp9.rightMargin = dp(10);
        r.addView(dot, dp9);
        LinearLayout texts = vertical();
        texts.addView(text(title, 15, TEXT));
        texts.addView(text(detail, 12, MUTED));
        r.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return r;
    }

    private SeekBar slider(int min, int max, int value, IntCallback cb) {
        SeekBar s = new SeekBar(this);
        s.setMin(min);
        s.setMax(max);
        s.setProgress(value);
        s.setPadding(dp(8), dp(12), dp(8), dp(16));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) { if (fromUser) cb.on(p); }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        return s;
    }
}
