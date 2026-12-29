package com.haasewald.remote;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.os.Build;
import com.haasewald.remote.core.Json;
import com.haasewald.remote.core.Release;
import com.haasewald.remote.core.RemoteException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * The Update button. Downloads the newest release from the app's public GitHub page and hands it to
 * Android's installer. Android keeps the app's data, and refuses any file not signed with the same key.
 */
final class Updater {
    private Updater() {}
    private static final long EVERY = 6L * 60 * 60 * 1000;
    private static volatile Release found;

    static void check(MainActivity a, int id, boolean auto) {
        SharedPreferences p = a.getSharedPreferences("updates", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis(), last = p.getLong("last", 0);
        if (auto && found == null && now >= last && now - last < EVERY) { a.reply(id, MainActivity.ok(null)); return; }
        new Thread(() -> {
            try {
                Release r = latest();
                p.edit().putLong("last", now).apply();
                found = r.build > BuildConfig.VERSION_CODE ? r : null;
                a.reply(id, MainActivity.ok(found == null ? null : Json.map("version", r.version, "build", r.build)));
            } catch (RemoteException e) { a.reply(id, MainActivity.fail(e.getMessage())); }
            catch (Exception e) { a.reply(id, MainActivity.fail("Couldn’t reach the update page. Check your internet connection.")); }
        }).start();
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "HaasewaldRemote");
        return c;
    }

    private static Release latest() throws IOException, RemoteException {
        HttpURLConnection c = open("https://api.github.com/repos/" + BuildConfig.REPO + "/releases/latest");
        try {
            int s = c.getResponseCode();
            if (s == 404) throw new RemoteException("No update has been published yet.");
            if (s == 403 || s == 429) throw new RemoteException("GitHub is busy. Try again in a few minutes.");
            if (s != 200) throw new RemoteException("The update page answered with an error (" + s + ").");
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] b = new byte[8192];
                for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            }
            return Release.parse(o.toString("UTF-8"), BuildConfig.REPO);
        } finally { c.disconnect(); }
    }

    static void install(MainActivity a, int id) {
        new Thread(() -> {
            PackageInstaller pi = a.getPackageManager().getPackageInstaller();
            int sid = -1;
            try {
                Release r = found != null ? found : latest();
                PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                sp.setAppPackageName(a.getPackageName());
                if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                sid = pi.createSession(sp);
                HttpURLConnection c = open(r.url);
                try (PackageInstaller.Session s = pi.openSession(sid)) {
                    if (c.getResponseCode() != 200) throw new IOException("download");
                    long total = r.size > 0 ? r.size : c.getContentLength(), done = 0;
                    try (InputStream in = c.getInputStream(); OutputStream out = s.openWrite("app.apk", 0, -1)) {
                        byte[] b = new byte[65536];
                        int shown = -1;
                        for (int n; (n = in.read(b)) > 0; ) {
                            out.write(b, 0, n);
                            done += n;
                            int pct = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
                            if (pct != shown) a.progress(shown = pct);
                        }
                        s.fsync(out);
                    }
                    if (r.size > 0 && done != r.size) throw new IOException("incomplete");
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    s.commit(PendingIntent.getBroadcast(a, sid, new Intent(a, InstallReceiver.class), flags).getIntentSender());
                } finally { c.disconnect(); }
                a.reply(id, MainActivity.ok(null));
            } catch (Exception e) {
                if (sid >= 0) try { pi.abandonSession(sid); } catch (RuntimeException ignored) { }
                a.reply(id, MainActivity.fail(e instanceof RemoteException ? e.getMessage() : "The download didn’t finish. Try again."));
            }
        }).start();
    }
}
