package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.system.Os;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Built-in FairPlay/App Store automation: auto-import .cred files, arm marker, trigger scan and report service health. */
final class StoreAuto {
    private static final String TAG = "iDroidStoreAuto";
    private static final int CRED_BYTES = 16;
    private static final Pattern NAME_SELECTOR = Pattern.compile(
            "(?i)^([0-9a-f]{8})[_-]([0-9a-f]{8})\\.cred(?:ential)?$");
    private static final Pattern SELECTOR = Pattern.compile(
            "(?i)^([0-9a-f]{8})\\s*[_:-]\\s*([0-9a-f]{8})$");

    private StoreAuto() { }

    static File guestRoot(Context c) {
        return new File(Kernel.home(c), "root");
    }

    static File fairplayDir(Context c) {
        return new File(guestRoot(c), "private/var/hakios/fairplay");
    }

    static File inboxDir(Context c) {
        return new File(c.getExternalFilesDir(null), "fairplay-inbox");
    }

    static int countCreds(Context c) {
        File[] files = fairplayDir(c).listFiles();
        if (files == null) return 0;
        int n = 0;
        for (File f : files) {
            String name = f.getName().toLowerCase(Locale.ROOT);
            if (f.isFile() && !name.startsWith(".") && !name.endsWith(".tmp") && name.endsWith(".cred")) n++;
        }
        return n;
    }

    static boolean autoImportEnabled(Context c) {
        return UltraPrefs.prefs(c).getBoolean("auto_import_cred", true);
    }

    static void maybeAuto(final Context context) {
        final Context c = context.getApplicationContext();
        if (!autoImportEnabled(c)) return;
        SharedPreferences p = UltraPrefs.prefs(c);
        long now = System.currentTimeMillis();
        if (now - p.getLong("store_auto_time", 0L) < 30000L) return;
        p.edit().putLong("store_auto_time", now).apply();
        int imported = autoImport(c);
        int n = countCreds(c);
        long lastScan = p.getLong("store_scan_time", 0L);
        int lastCode = p.getInt("store_scan_code", 0);
        if (imported > 0 || (n > 0 && lastScan == 0 && now > 20000L)
                || (n > 0 && lastCode != 200 && now - lastScan > 60000L)) {
            scan(c, null);
        }
    }

    static void maybeAutoAsync(final Context context, final Runnable done) {
        final Context c = context.getApplicationContext();
        Thread t = new Thread(() -> {
            try { maybeAuto(c); } catch (Throwable e) { Log.w(TAG, "auto failed", e); }
            if (done != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(done);
        }, "ultra-store-auto");
        t.setDaemon(true);
        t.start();
    }

    /** Copy valid credential files from the app's fairplay-inbox folder into the guest and trigger decrypt. */
    static int autoImport(Context c) {
        File inbox = inboxDir(c);
        File[] files = inbox.listFiles();
        if (files == null) return 0;
        SharedPreferences p = UltraPrefs.prefs(c);
        int done = 0;
        for (File f : files) {
            if (!f.isFile()) continue;
            String name = f.getName();
            if (name.startsWith(".")) continue;
            String key = name + "|" + f.length() + "|" + f.lastModified();
            if (key.equals(p.getString("store_imported_" + safeKey(name), ""))) continue;
            String selector = selectorFromName(name);
            if (selector == null) {
                File side = new File(inbox, name + ".selector");
                if (side.isFile()) {
                    try { selector = parseSelector(new String(readSmall(side, 128), StandardCharsets.UTF_8)); } catch (IOException ignored) { }
                }
            }
            if (selector == null) continue;
            try {
                byte[] bytes = readSmall(f, CRED_BYTES + 1);
                if (bytes.length != CRED_BYTES) continue;
                writeCredential(c, bytes, selector);
                p.edit().putString("store_imported_" + safeKey(name), key).apply();
                done++;
            } catch (IOException e) {
                Log.w(TAG, "auto import failed: " + name, e);
            }
        }
        if (done > 0) {
            p.edit().putString("store_import_result", "自动导入 " + done + " 个 .cred 并触发解密")
                    .putLong("store_import_time", System.currentTimeMillis()).apply();
        }
        return done;
    }

    /** Import one selected .cred from the Android file picker. */
    static String importFromUri(Context c, Uri uri, String selector) throws IOException {
        byte[] bytes;
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法打开所选文件");
            bytes = readStream(in, 256);
        }
        if (bytes.length != CRED_BYTES) throw new IOException("凭证必须是 16 字节的 .cred 文件（当前 " + bytes.length + " 字节）");
        String sel = parseSelector(selector);
        if (sel == null) throw new IOException("selector 格式应为 user:kid（各 8 位十六进制）");
        writeCredential(c, bytes, sel);
        return sel + ".cred";
    }

    private static void writeCredential(Context c, byte[] bytes, String selector) throws IOException {
        File dir = fairplayDir(c);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建 " + dir);
        try { Os.chmod(dir.getPath(), 0700); } catch (Exception ignored) { }
        File target = new File(dir, selector.toLowerCase(Locale.ROOT) + ".cred");
        File tmp = new File(dir, "." + target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(bytes); }
        try { Os.chmod(tmp.getPath(), 0600); } catch (Exception ignored) { }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream out = new FileOutputStream(target)) { out.write(bytes); }
            tmp.delete();
        }
        try { Os.chmod(target.getPath(), 0600); } catch (Exception ignored) { }
        File armed = new File(guestRoot(c), "private/var/containers/Bundle/Application/.rw_fpdec_armed");
        File appDir = armed.getParentFile();
        if (appDir != null && !appDir.isDirectory()) appDir.mkdirs();
        try (FileOutputStream out = new FileOutputStream(armed)) { out.write("1\n".getBytes(StandardCharsets.UTF_8)); }
        try { Os.chmod(armed.getPath(), 0644); } catch (Exception ignored) { }
    }

    static void scanAsync(final Context context, final ScanDone done) {
        Thread t = new Thread(() -> scan(context.getApplicationContext(), done), "ultra-store-scan");
        t.setDaemon(true);
        t.start();
    }

    static void requestScan(final Context context) {
        final Context c = context.getApplicationContext();
        Thread t = new Thread(() -> scan(c, null), "ultra-store-scan");
        t.setDaemon(true);
        t.start();
    }

    static void scan(final Context context, final ScanDone done) {
        final Context c = context.getApplicationContext();
        String result;
        int code = -1;
        try {
            result = http(c, "POST", "http://127.0.0.1:6969/v1/fairplay/scan", 5000, 120000);
            code = result.startsWith("HTTP ") ? Integer.parseInt(result.substring(5, 8)) : 200;
        } catch (Exception e) {
            result = "扫描失败：" + e.getMessage();
        }
        final int fcode = code;
        final String fres = trim(result);
        UltraPrefs.prefs(c).edit()
                .putString("store_scan_result", fres)
                .putInt("store_scan_code", fcode)
                .putLong("store_scan_time", System.currentTimeMillis()).apply();
        if (done != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> done.done(fres));
    }

    static String refreshHealth(Context c) {
        StringBuilder sb = new StringBuilder();
        try {
            String h = http(c, "GET", "http://127.0.0.1:6969/health", 1200, 2000);
            sb.append("redwood_anisetted(6969)").append(h.startsWith("HTTP 2") ? " 在线" : " 异常: " + trim(h));
            UltraPrefs.prefs(c).edit().putString("store_health_6969", sb.toString()).apply();
        } catch (Exception e) {
            sb.append("redwood_anisetted(6969) 离线: ").append(e.getMessage());
            UltraPrefs.prefs(c).edit().putString("store_health_6969", sb.toString()).apply();
        }
        sb.append("\n");
        try {
            String h = http(c, "GET", "http://127.0.0.1:8099/readyz", 1200, 2000);
            sb.append("sapd(8099)").append(h.startsWith("HTTP 2") ? " 就绪" : " 异常: " + trim(h));
            UltraPrefs.prefs(c).edit().putString("store_health_8099", sb.toString()).apply();
        } catch (Exception e) {
            sb.append("sapd(8099) 离线: ").append(e.getMessage());
            UltraPrefs.prefs(c).edit().putString("store_health_8099", sb.toString()).apply();
        }
        return sb.toString();
    }

    static String status(Context c) {
        SharedPreferences p = UltraPrefs.prefs(c);
        int n = countCreds(c);
        StringBuilder sb = new StringBuilder();
        sb.append("凭证：").append(n == 0 ? "未导入" : n + " 个 .cred 已就绪");
        String h = p.getString("store_health_6969", "");
        if (!h.isEmpty()) sb.append("\n").append(h);
        String scan = p.getString("store_scan_result", "");
        if (!scan.isEmpty()) {
            long t = p.getLong("store_scan_time", 0L);
            sb.append("\n最近扫描：").append(t == 0 ? "未知" : new java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new java.util.Date(t)));
            sb.append("\n").append(scan.length() > 260 ? scan.substring(0, 260) + "…" : scan);
        } else {
            sb.append("\n最近扫描：尚未触发");
        }
        String imp = p.getString("store_import_result", "");
        if (!imp.isEmpty()) sb.append("\n").append(imp);
        return sb.toString();
    }

    static String http(Context c, String method, String url, int connectMs, int readMs) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setRequestMethod(method);
        if ("POST".equals(method)) {
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(0);
            try (OutputStream out = conn.getOutputStream()) { out.flush(); }
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = in == null ? "" : new String(readStream(in, 65536), StandardCharsets.UTF_8);
        conn.disconnect();
        return "HTTP " + code + " " + body;
    }

    private static byte[] readSmall(File f, int cap) throws IOException {
        try (InputStream in = new FileInputStream(f)) { return readStream(in, cap); }
    }

    private static byte[] readStream(InputStream in, int cap) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int total = 0;
        for (int n; (n = in.read(b)) > 0; ) {
            if (total + n > cap) throw new IOException("文件过大（上限 " + cap + " 字节）");
            out.write(b, 0, n);
            total += n;
        }
        return out.toByteArray();
    }

    private static String selectorFromName(String name) {
        Matcher m = NAME_SELECTOR.matcher(name);
        if (!m.matches()) return null;
        return m.group(1).toLowerCase(Locale.ROOT) + "_" + m.group(2).toLowerCase(Locale.ROOT);
    }

    static String parseSelector(String raw) {
        if (raw == null) return null;
        Matcher m = SELECTOR.matcher(raw.trim());
        if (!m.matches()) return null;
        return m.group(1).toLowerCase(Locale.ROOT) + "_" + m.group(2).toLowerCase(Locale.ROOT);
    }

    static String selectorFromUriName(Uri uri) {
        String last = uri == null ? null : uri.getLastPathSegment();
        if (last == null) return null;
        int slash = last.lastIndexOf('/');
        if (slash >= 0) last = last.substring(slash + 1);
        return selectorFromName(last);
    }

    private static String safeKey(String s) {
        return s.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    private static String trim(String s) {
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > 600 ? s.substring(0, 600) + "…" : s;
    }

    interface ScanDone {
        void done(String result);
    }
}
