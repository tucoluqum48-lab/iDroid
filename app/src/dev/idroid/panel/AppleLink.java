package dev.idroid.panel;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.util.Log;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;

/** Persistent Apple reachability watchdog + auto FairPlay scan driver. */
final class AppleLink {
    private static final String TAG = "iDroidAppleLink";
    private static final String PROBE = "https://www.apple.com/library/test/success.html";
    private static Thread worker;
    private static volatile boolean running;

    private AppleLink() { }

    static synchronized void start(Context context) {
        final Context c = context.getApplicationContext();
        stop();
        if (!UltraPrefs.appleKeepalive(c)) {
            UltraPrefs.prefs(c).edit().putString("apple_status", "已关闭").apply();
            return;
        }
        running = true;
        worker = new Thread(() -> loop(c), "ultra-apple-link");
        worker.setDaemon(true);
        worker.start();
    }

    static synchronized void stop() {
        running = false;
        Thread t = worker;
        worker = null;
        if (t != null) t.interrupt();
    }

    private static void loop(Context c) {
        int misses = 0;
        while (running && UltraPrefs.appleKeepalive(c)) {
            if (probe(c)) misses = 0; else misses++;
            if (misses == 2 || misses == 5) {
                try {
                    ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
                    Network active = cm == null ? null : cm.getActiveNetwork();
                    if (active != null) NetworkLink.restart(c, Kernel.home(c));
                } catch (Throwable t) {
                    Log.w(TAG, "network refresh failed", t);
                }
            }
            try { StoreAuto.maybeAuto(c); } catch (Throwable t) { Log.w(TAG, "auto store scan failed", t); }
            try { Thread.sleep(15000L); } catch (InterruptedException e) { return; }
        }
    }

    static void probeNowAsync(final Context context) {
        final Context c = context.getApplicationContext();
        Thread t = new Thread(() -> probe(c), "ultra-apple-probe");
        t.setDaemon(true);
        t.start();
    }

    private static boolean probe(Context c) {
        long t0 = System.currentTimeMillis();
        String err = null;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(PROBE).openConnection();
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(5000);
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "iDroidUltra/2.0 (AppleReachability)");
            int code = conn.getResponseCode();
            if (code >= 500 || code == 403 || code == 407) err = "HTTP " + code;
        } catch (Exception e) {
            err = e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            if (conn != null) conn.disconnect();
        }
        long ms = System.currentTimeMillis() - t0;
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(new java.util.Date());
        if (err == null) {
            UltraPrefs.prefs(c).edit()
                    .putBoolean("apple_ok", true)
                    .putString("apple_status", "Apple 官网在线 · " + ms + " ms · " + stamp)
                    .putLong("apple_last", System.currentTimeMillis()).apply();
            return true;
        }
        UltraPrefs.prefs(c).edit()
                .putBoolean("apple_ok", false)
                .putString("apple_status", "Apple 官网不可达：" + err + " · " + stamp)
                .putLong("apple_last", System.currentTimeMillis()).apply();
        return false;
    }

    static String status(Context c) {
        return UltraPrefs.prefs(c).getString("apple_status", "未检测");
    }
}
