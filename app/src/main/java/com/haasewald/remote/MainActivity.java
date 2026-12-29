package com.haasewald.remote;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.haasewald.remote.core.Hub;
import com.haasewald.remote.core.Json;
import com.haasewald.remote.core.Net;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

public class MainActivity extends Activity {
    static final String PREFS = "remote", STATE = "state";
    private static Hub hub; // survives rotation
    private WebView web;
    private volatile boolean volumeKeys;

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(16, 20, 18));
        root.setOnApplyWindowInsetsListener((v, in) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
            } else v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(), in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            return in;
        });
        setContentView(root);
        try {
            if (hub == null) hub = makeHub(getApplicationContext());
        } catch (Exception e) {
            // Leave the saved data alone so an update can still rescue it.
            TextView t = new TextView(this);
            t.setTextColor(Color.WHITE);
            t.setPadding(48, 96, 48, 48);
            t.setText("Your saved devices couldn’t be read. Nothing was deleted. Please send this to Claude: " + e);
            root.addView(t);
            return;
        }
        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(16, 20, 18));
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; } // never leave the app's own page
        });
        web.addJavascriptInterface(new Bridge(), "Native");
        root.addView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    private static Hub makeHub(Context c) throws IOException {
        SharedPreferences p = c.getSharedPreferences(PREFS, MODE_PRIVATE);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (InputStream in = c.getAssets().open("lg_pairing.json")) {
            byte[] b = new byte[4096];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        }
        return new Hub(new Hub.Store() {
            @Override public String load() { return p.getString(STATE, ""); }
            @Override public void save(String json) { p.edit().putString(STATE, json).commit(); }
        }, MainActivity::wifiIp, o.toString("UTF-8"));
    }

    private static String wifiIp() {
        String any = "";
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    String ip = a.getHostAddress();
                    if (!Net.isPrivateIp(ip)) continue;
                    if (n.getName().startsWith("wlan")) return ip;
                    any = ip;
                }
            }
        } catch (IOException ignored) { }
        return any;
    }

    private void js(String code) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    void reply(int id, String json) { js("onReply(" + id + "," + json + ")"); }

    final class Bridge {
        @JavascriptInterface public void call(int id, String method, String args) {
            switch (method) {
                case "version": reply(id, ok(Json.map("name", BuildConfig.VERSION_NAME, "build", BuildConfig.VERSION_CODE))); return;
                case "updateCheck": Updater.check(MainActivity.this, id, Boolean.TRUE.equals(Json.obj(Json.parse(args)).get("auto"))); return;
                case "updateInstall": Updater.install(MainActivity.this, id); return;
                default: hub.call(method, args, json -> reply(id, json));
            }
        }
        @JavascriptInterface public void haptic() {
            runOnUiThread(() -> { if (web != null) web.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); });
        }
        /** True while a remote is on screen, so the phone's side buttons change the TV's volume. */
        @JavascriptInterface public void volumeKeys(boolean on) { volumeKeys = on; }
        @JavascriptInterface public void leave() { runOnUiThread(() -> moveTaskToBack(true)); }
    }

    static String ok(Object v) { return Json.write(Json.map("ok", true, "value", v)); }
    static String fail(String m) { return Json.write(Json.map("ok", false, "error", m)); }
    void progress(int pct) { js("onUpdateProgress(" + pct + ")"); }

    @Override public boolean onKeyDown(int code, KeyEvent e) {
        if (volumeKeys && (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            js("onVolumeKey(" + (code == KeyEvent.KEYCODE_VOLUME_UP) + ")");
            return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override public boolean onKeyUp(int code, KeyEvent e) {
        if (volumeKeys && (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN)) return true;
        return super.onKeyUp(code, e);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (web == null) super.onBackPressed(); else js("onBack()");
    }

    @Override protected void onDestroy() {
        if (web != null) { web.destroy(); web = null; }
        super.onDestroy();
    }
}
