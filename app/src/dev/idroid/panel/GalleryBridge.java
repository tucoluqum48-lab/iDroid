package dev.idroid.panel;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Android gallery bridge for iDroid Ultra.
 *  - AndroidFolder "@gallery" exposes every MediaStore image/video to iOS Files without copies.
 *  - This class incrementally syncs Android photos/videos into the guest DCIM/100APPLE folder
 *    so the iOS Photos app can index and show the whole Android gallery.
 */
final class GalleryBridge {
    static final int REQ_PERMS = 7302;
    private static final String PREFS = "ultra";
    private static final String KEY_COUNT = "gallery_sync_count";
    private static final String KEY_AUTO = "gallery_auto";
    private static final String KEY_VIDEO = "gallery_sync_video";

    private static final AtomicBoolean syncing = new AtomicBoolean(false);
    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static volatile String lastStatus = "尚未同步";
    private static volatile int doneCount = 0;
    private static volatile int totalCount = 0;
    private static Handler main;
    private static final Set<String> synced = new HashSet<>();

    private GalleryBridge() { }

    static String[] requiredPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    static boolean hasPermission(Context c) {
        for (String p : requiredPermissions()) {
            if (c.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    static List<String> missingPermissions(Context c) {
        List<String> out = new ArrayList<>();
        for (String p : requiredPermissions()) {
            if (c.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) out.add(p);
        }
        return out;
    }

    static void requestPermissions(android.app.Activity a) {
        List<String> miss = missingPermissions(a);
        if (!miss.isEmpty()) a.requestPermissions(miss.toArray(new String[0]), REQ_PERMS);
    }

    static boolean autoSync(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO, true);
    }

    static void setAutoSync(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO, on).apply();
    }

    static boolean syncVideo(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_VIDEO, true);
    }

    static void setSyncVideo(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_VIDEO, on).apply();
    }

    static int syncedCount(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_COUNT, 0);
    }

    static boolean isSyncing() {
        return syncing.get();
    }

    static String status(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append(hasPermission(c) ? "相册权限：已授权全部照片/视频" : "相册权限：未授权（请先点「授予安卓相册权限」）");
        sb.append("\n已同步到 iOS 照片库：").append(syncedCount(c)).append(" 项");
        if (syncing.get()) sb.append(" · 正在同步 ").append(doneCount).append("/").append(totalCount);
        sb.append("\n").append(lastStatus);
        String pi = photoImportStatus(c);
        if (!pi.isEmpty()) sb.append("\n照片框架导入结果：").append(pi);
        sb.append("\n文件直通：").append(AndroidFolder.galleryActive(c, Device.current(c))
                ? "已启用（iOS「文件」→ Android → 全部照片与视频 / 相册）" : "未启用");
        return sb.toString();
    }

    /** Starts the background auto-sync poller. Does nothing until media permission is granted. */
    static void start(Context context) {
        final Context app = context.getApplicationContext();
        if (!started.compareAndSet(false, true)) return;
        main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> {
            try { Thread.sleep(6000); } catch (InterruptedException e) { return; }
            while (true) {
                try {
                    if (autoSync(app) && hasPermission(app) && !syncing.get()) {
                        syncAll(app, null);
                    }
                    Thread.sleep(45000);
                } catch (Throwable e) {
                    try { Thread.sleep(15000); } catch (InterruptedException ignored) { break; }
                }
            }
        }, "idroid-gallery-auto");
        t.setDaemon(true);
        t.start();
    }

    static boolean syncAll(Context context, Runnable onDone) {
        final Context app = context.getApplicationContext();
        if (!hasPermission(app)) {
            lastStatus = "未授权相册权限，无法读取安卓相册";
            return false;
        }
        if (!syncing.compareAndSet(false, true)) {
            lastStatus = "同步任务已在运行中";
            return false;
        }
        final boolean withVideo = syncVideo(app);
        Thread t = new Thread(() -> {
            try {
                doSync(app, withVideo);
            } catch (Throwable e) {
                lastStatus = "同步失败：" + e.getClass().getSimpleName() + " " + e.getMessage();
            } finally {
                syncing.set(false);
                if (onDone != null) {
                    if (main != null) main.post(onDone);
                    else new Handler(Looper.getMainLooper()).post(onDone);
                }
            }
        }, "idroid-gallery-sync");
        t.setDaemon(true);
        t.start();
        return true;
    }

    private static void doSync(Context app, boolean withVideo) throws Exception {
        Device d = Device.current(app);
        if (d == null || !d.ios()) {
            lastStatus = "当前不是 iOS 设备，跳过同步";
            return;
        }
        File dest = new File(d.home(app), "root/private/var/mobile/Media/DCIM/100APPLE");
        if (!dest.isDirectory() && !dest.mkdirs()) {
            lastStatus = "无法创建 iOS 照片目录：" + dest.getAbsolutePath();
            return;
        }
        synchronized (synced) {
            if (synced.isEmpty()) loadIndex(app);
        }
        ContentResolver resolver = app.getContentResolver();
        List<MediaItem> items = new ArrayList<>();
        collect(resolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "img", items);
        if (withVideo) collect(resolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "vid", items);
        totalCount = items.size();
        doneCount = 0;
        int copied = 0, skipped = 0, failed = 0, known = syncedCount(app);
        List<String> fresh = new ArrayList<>();
        lastStatus = "扫描到 " + items.size() + " 项，开始同步到 iOS 照片库…";
        for (MediaItem it : items) {
            doneCount++;
            try {
                if (new StatFs(dest.getAbsolutePath()).getAvailableBytes() < 80L * 1024 * 1024) {
                    lastStatus = "存储空间不足（低于 80MB），已暂停；已同步 " + copied + " 项";
                    break;
                }
                String key = it.kind + "|" + it.id + "|" + it.dateModified + "|" + it.size;
                String safe = sanitize(it.displayName);
                if (!hasExtension(safe)) safe = safe + extensionFor(it.mime, it.kind);
                String fileName = "ANDROID_" + it.kind + "_" + it.id + "_" + safe;
                File outFile = new File(dest, fileName);
                boolean already;
                synchronized (synced) { already = synced.contains(key); }
                if (already && outFile.isFile() && outFile.length() > 0) {
                    skipped++;
                    continue;
                }
                File part = new File(dest, "." + fileName + ".part");
                Uri uri = ContentUris.withAppendedId(it.base, it.id);
                try (InputStream in = resolver.openInputStream(uri);
                     OutputStream out = new FileOutputStream(part)) {
                    if (in == null) throw new java.io.IOException("无法打开媒体流");
                    byte[] buf = new byte[131072];
                    for (int n; (n = in.read(buf)) != -1; ) out.write(buf, 0, n);
                }
                if (!part.renameTo(outFile)) {
                    // Some filesystems refuse replacing; delete target first.
                    if (outFile.exists()) outFile.delete();
                    if (!part.renameTo(outFile)) throw new java.io.IOException("重命名失败");
                }
                long modified = it.dateModified > 10000000000L ? it.dateModified : it.dateModified * 1000L;
                outFile.setLastModified(modified);
                synchronized (synced) {
                    if (synced.add(key)) appendIndex(app, key);
                }
                fresh.add("/private/var/mobile/Media/DCIM/100APPLE/" + fileName);
                known++;
                copied++;
                if (copied % 8 == 0) {
                    lastStatus = "正在同步：" + doneCount + "/" + totalCount + "（新增 " + copied + "，跳过 " + skipped + "）";
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_COUNT, known).apply();
                }
            } catch (Throwable e) {
                failed++;
            }
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_COUNT, known).apply();
        lastStatus = "同步完成：新增 " + copied + "，已存在 " + skipped + "，失败 " + failed
                + "；共 " + known + " 项在 iOS「照片」目录";
        if (!fresh.isEmpty()) {
            requestPhotoImport(app, d, fresh);
            lastStatus += "；已写照片框架导入请求 " + fresh.size() + " 项（打开 iOS「照片」后自动导入）";
        }
    }

    private static final class MediaItem {
        long id;
        String displayName, mime, kind;
        long size, dateModified;
        Uri base;
    }

    private static void collect(ContentResolver r, Uri base, String kind, List<MediaItem> out) {
        String[] cols = {"_id", "_display_name", "_size", "date_modified", "mime_type"};
        try (Cursor c = r.query(base, cols, null, null, "date_modified ASC")) {
            if (c == null) return;
            while (c.moveToNext()) {
                MediaItem it = new MediaItem();
                it.base = base;
                it.kind = kind;
                it.id = c.getLong(0);
                it.displayName = c.getString(1);
                if (it.displayName == null || it.displayName.trim().isEmpty()) it.displayName = kind + "_" + it.id;
                it.size = c.getLong(2);
                it.dateModified = c.getLong(3);
                it.mime = c.getString(4);
                out.add(it);
            }
        } catch (Throwable ignored) { }
    }

    private static String sanitize(String name) {
        if (name == null) return "media";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 96; i++) {
            char ch = name.charAt(i);
            if (ch < 32 || ch == '/' || ch == '\\' || ch == ':' || ch == '*' || ch == '?' || ch == '"'
                    || ch == '<' || ch == '>' || ch == '|') sb.append('_');
            else sb.append(ch);
        }
        String s = sb.toString().trim();
        if (s.isEmpty() || s.equals(".") || s.equals("..")) return "media";
        return s;
    }

    private static boolean hasExtension(String s) {
        int dot = s.lastIndexOf('.');
        return dot > 0 && dot < s.length() - 1 && s.length() - dot <= 6;
    }

    private static String extensionFor(String mime, String kind) {
        if (mime != null) {
            String m = mime.toLowerCase(Locale.ROOT);
            if (m.contains("jpeg")) return ".jpg";
            if (m.contains("png")) return ".png";
            if (m.contains("gif")) return ".gif";
            if (m.contains("webp")) return ".webp";
            if (m.contains("heic") || m.contains("heif")) return ".heic";
            if (m.contains("mp4")) return ".mp4";
            if (m.contains("quicktime")) return ".mov";
            if (m.contains("webm")) return ".webm";
            if (m.contains("3gpp")) return ".3gp";
        }
        return "vid".equals(kind) ? ".mp4" : ".jpg";
    }

    private static File idroidDir(Device d, Context app) {
        return new File(d.home(app), "root/private/var/idroid");
    }

    /** Last photo-import-result written by libidroid_photo.dylib (job imported failed skipped). */
    static String photoImportStatus(Context c) {
        Device d = Device.current(c);
        if (d == null) return "";
        File res = new File(idroidDir(d, c), "photo-import-result");
        if (!res.isFile()) return "";
        try {
            String s = new String(java.nio.file.Files.readAllBytes(res.toPath()), StandardCharsets.UTF_8).trim();
            return s.isEmpty() ? "" : s;
        } catch (Throwable e) { return ""; }
    }

    private static void requestPhotoImport(Context app, Device d, List<String> paths) {
        try {
            File dir = idroidDir(d, app);
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            StringBuilder sb = new StringBuilder();
            sb.append(System.currentTimeMillis()).append('\n');
            for (String p : paths) sb.append(p).append('\n');
            File tmp = new File(dir, "photo-import-request.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            File req = new File(dir, "photo-import-request");
            if (req.exists()) req.delete();
            tmp.renameTo(req);
        } catch (Throwable ignored) { }
    }

    private static void loadIndex(Context app) {
        File f = new File(app.getFilesDir(), "gallery-synced.txt");
        if (!f.isFile()) return;
        try {
            for (String line : java.nio.file.Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                if (!line.isEmpty()) synced.add(line);
            }
        } catch (Throwable ignored) { }
    }

    private static void appendIndex(Context app, String key) {
        try (FileOutputStream out = new FileOutputStream(new File(app.getFilesDir(), "gallery-synced.txt"), true)) {
            out.write((key + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) { }
    }
}