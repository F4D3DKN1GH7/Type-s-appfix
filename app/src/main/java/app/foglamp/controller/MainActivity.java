package app.foglamp.controller;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Shows the screen (a page bundled in assets/ui) and connects it to {@link LampManager}.
 * The page is local: the app has no internet permission and the page can't open other addresses.
 */
public class MainActivity extends Activity implements LampManager.Host {

    private static final String PAGE = "file:///android_asset/ui/index.html";
    private static final int BG = 0xff020306, REQ_PERMS = 1, REQ_ENABLE_BT = 2, REQ_PICTURE = 3;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Protocol.LightState state = new Protocol.LightState();
    private final StringBuilder logText = new StringBuilder();

    private SharedPreferences prefs;
    private LampManager manager;
    private WebView web;
    private ValueCallback<Uri[]> pictureCallback;
    private Protocol.Voltage lastVoltage;
    private String message = "";
    private boolean pageReady, showAll, askedForPermission, lightWaiting;
    private final Runnable sendLight = () -> { lightWaiting = false; manager.sendLight(); };
    private final Runnable push = this::push;

    // ---------- lifecycle ----------

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        prefs = getSharedPreferences("ui", MODE_PRIVATE);
        loadState();
        manager = new LampManager(this, this);
        web = buildWebView();
        setContentView(web);
        web.loadUrl(PAGE);
    }

    @Override
    protected void onStart() {
        super.onStart();
        web.onResume();
        // The first time, nothing happens until Connect is pressed.
        if (!manager.lamps().isEmpty()) startLamps(false, true);
    }

    @Override
    protected void onStop() {
        super.onStop();
        web.onPause();
        // Nothing stays running in the background: send the last change, then stop scanning and drop the lamps.
        main.removeCallbacks(sendLight);
        if (lightWaiting) sendLight.run();
        manager.setBrowsing(false);
        manager.setForeground(false);
    }

    @Override
    protected void onDestroy() {
        pageReady = false;
        main.removeCallbacks(push);
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (code != REQ_PERMS || results.length == 0) return;
        if (hasPermissions()) startLamps(true, !manager.isBrowsing());
        else setMessage("Allow Nearby devices in settings");
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REQ_ENABLE_BT && result == RESULT_OK) startLamps(true, !manager.isBrowsing());
        if (code == REQ_PICTURE && pictureCallback != null) {
            pictureCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            pictureCallback = null;
        }
    }

    /**
     * Turns Bluetooth work on, asking for what is missing (only once if the user didn't ask for it),
     * and connects the lamps. Without connect it only listens, for picking by hand.
     */
    private void startLamps(boolean userAsked, boolean connect) {
        if (!hasPermissions()) {
            if (userAsked || !askedForPermission) {
                askedForPermission = true;
                requestPermissions(requiredPermissions(), REQ_PERMS);
            }
            return;
        }
        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        BluetoothAdapter a = bm == null ? null : bm.getAdapter();
        if (a == null) { setMessage("This phone has no Bluetooth"); return; }
        manager.setForeground(true);   // also notices Bluetooth being switched on later
        if (!a.isEnabled()) {
            setMessage("Turn on Bluetooth");
            if (userAsked) {
                try { startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT); }
                catch (SecurityException | ActivityNotFoundException ignored) { }
            }
            return;
        }
        setMessage("");
        if (connect) manager.start();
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

    @Override
    public void onLampsChanged() {
        if (manager == null) return;
        if (manager.isScanning() || manager.anyConnected()) message = "";
        if (!manager.anyConnected()) lastVoltage = null;
        pushSoon();
    }

    @Override
    public void onVoltage(Protocol.Voltage v) {
        lastVoltage = v;
        pushSoon();
    }

    @Override
    public void log(String line) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        logText.insert(0, t + "  " + line + "\n");
        if (logText.length() > 8000) logText.setLength(8000);
        pushSoon();
    }

    private void setMessage(String m) {
        message = m;
        pushSoon();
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
        main.removeCallbacks(sendLight);
        lightWaiting = true;
        main.postDelayed(sendLight, immediate ? 0 : 90);
    }

    /** Tells the page what changed, at most once per moment however many things did. */
    private void pushSoon() {
        main.removeCallbacks(push);
        main.postDelayed(push, 30);
    }

    private void push() {
        if (!pageReady) return;
        try {
            JSONObject o = new JSONObject();
            JSONArray lamps = new JSONArray(), nearby = new JSONArray();
            for (LampManager.Lamp l : manager.lamps()) {
                lamps.put(new JSONObject().put("address", l.address).put("name", l.label()).put("state", l.state));
            }
            if (manager.isBrowsing()) {
                for (LampManager.Seen s : manager.nearby(showAll)) {
                    nearby.put(new JSONObject().put("address", s.address).put("name", s.name == null ? "" : s.name)
                            .put("rssi", s.rssi).put("lamp", s.isLamp));
                }
            }
            Object volt = JSONObject.NULL;
            Protocol.Voltage v = lastVoltage;
            if (v != null) {
                volt = new JSONObject().put("now", v.current / 10.0).put("preset", v.presetName()).put("low", v.lLevel / 10.0);
            }
            o.put("lamps", lamps).put("nearby", nearby).put("volt", volt).put("searching", manager.isSearching())
                    .put("browsing", manager.isBrowsing()).put("message", message).put("log", logText.toString());
            web.evaluateJavascript("Native.on(" + o + ")", null);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------- the page ----------

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})   // only ever shows the bundled page
    private WebView buildWebView() {
        WebView w = new WebView(this);
        w.setBackgroundColor(BG);
        w.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        w.setVerticalScrollBarEnabled(false);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setUseWideViewPort(true);        // the page is drawn 390 wide and scaled to the phone
        s.setLoadWithOverviewMode(true);
        s.setTextZoom(100);
        s.setAllowFileAccess(false);       // the bundled page still loads
        w.addJavascriptInterface(new Bridge(), "Android");
        w.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (pictureCallback != null) pictureCallback.onReceiveValue(null);
                pictureCallback = callback;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
                try {
                    startActivityForResult(i, REQ_PICTURE);
                } catch (ActivityNotFoundException e) {
                    log("No app on this phone can pick a picture");
                    pictureCallback = null;
                    return false;
                }
                return true;
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) log("Screen error: " + m.message() + " (line " + m.lineNumber() + ")");
                return true;
            }
        });
        return w;
    }

    private File picture(String name) {
        if (!name.matches("photo|soft|bg")) throw new IllegalArgumentException(name);
        return new File(getFilesDir(), name + ".txt");
    }

    /** What the page can call. Calls arrive on another thread, so anything about lamps moves to the main one. */
    private final class Bridge {

        @JavascriptInterface
        public String init() throws JSONException {
            JSONObject look = new JSONObject().put("on", state.on).put("mode", state.mode).put("sub", state.sub)
                    .put("color", state.color).put("bright", state.brightness).put("speed", state.speed);
            return new JSONObject().put("look", look).put("password", MainActivity.this.password())
                    .put("ui", new JSONObject(prefs.getString("screen", "{}"))).toString();
        }

        @JavascriptInterface public void ready() { main.post(() -> { pageReady = true; push(); }); }

        @JavascriptInterface
        public void look(boolean on, int mode, int sub, int color, int brightness, int speed, boolean immediate) {
            main.post(() -> {
                state.on = on;
                state.mode = mode;
                state.sub = sub;
                state.color = color;
                state.brightness = brightness;
                state.speed = speed;
                apply(immediate);
            });
        }

        @JavascriptInterface public void connect() { main.post(() -> startLamps(true, true)); }

        @JavascriptInterface public void disconnect() { main.post(() -> manager.stop()); }

        @JavascriptInterface public void guard(int preset) { main.post(() -> manager.setPreset(preset)); }

        @JavascriptInterface
        public void browse(boolean on, boolean all) {
            main.post(() -> {
                showAll = all;
                if (on && !manager.isBrowsing() && !manager.isScanning()) startLamps(true, false);
                manager.setBrowsing(on);
                pushSoon();
            });
        }

        @JavascriptInterface
        public void pick(String address) {
            main.post(() -> {
                LampManager.Seen s = manager.seen(address);
                if (s != null) manager.pick(s);
            });
        }

        @JavascriptInterface
        public void forget(String address) {
            main.post(() -> {
                LampManager.Lamp l = manager.lamp(address);
                if (l != null) manager.forget(l);
            });
        }

        @JavascriptInterface
        public void password(String value) {
            prefs.edit().putString("password", value).apply();
            main.post(() -> { manager.sendPassword(); log("Password saved"); });
        }

        @JavascriptInterface public void saveUi(String json) { prefs.edit().putString("screen", json).apply(); }

        @JavascriptInterface
        public void savePicture(String name, String dataUrl) {
            try { Files.write(picture(name).toPath(), dataUrl.getBytes(StandardCharsets.UTF_8)); }
            catch (IOException e) { main.post(() -> log("Could not save the picture: " + e.getMessage())); }
        }

        @JavascriptInterface
        public String loadPicture(String name) {
            File f = picture(name);
            if (!f.exists()) return "";
            try { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }
            catch (IOException e) { return ""; }
        }
    }
}
