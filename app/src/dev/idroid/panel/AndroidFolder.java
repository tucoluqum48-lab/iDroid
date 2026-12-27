// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.MediaStore;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only bridge for the tree chosen by the user. The guest never supplies a URI. */
final class AndroidFolder {
    private static final int PICK = 0x4644;
    private static final int READ = Intent.FLAG_GRANT_READ_URI_PERMISSION;
    /** Sentinel stored in shared-folders: serve all MediaStore images/videos as a virtual tree. */
    static final String GALLERY = "@gallery";
    static final String INTERNAL = "@internal";
    private static final String[] COLUMNS = { Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED };
    private static final ThreadPoolExecutor readers = new ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(6));
    private static final java.util.EnumMap<Device, LocalSocket> active = new java.util.EnumMap<>(Device.class);

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("shared-folders", Context.MODE_PRIVATE);
    }

    static void choose(Activity a, Device device) {
        String saved = prefs(a).getString(device.name(), null);
        Dialogs.Builder dialog = Dialogs.builder(a)
                .setTitle(R.string.folder_title)
                .setMessage(saved == null ? R.string.folder_detail : R.string.folder_title)
                .setPositiveButton(R.string.folder_choose, (d, i) -> {
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                            .addFlags(READ | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    try {
                        a.startActivityForResult(pick, PICK);
                    } catch (android.content.ActivityNotFoundException e) {
                        Toast.makeText(a, R.string.ipa_no_picker, Toast.LENGTH_LONG).show();
                    }
                }).setNegativeButton(android.R.string.cancel, null);
        if (saved != null) dialog.setNeutralButton(R.string.folder_stop, (d, i) -> set(a, device, null));
        Dialogs.Modal shown = dialog.show();
        if (saved != null) new Thread(() -> {
            Uri tree = Uri.parse(saved);
            Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            try (Cursor c = a.getContentResolver().query(root, new String[]{Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    String message = a.getString(R.string.folder_selected, c.getString(0));
                    a.runOnUiThread(() -> shown.setMessage(message));
                    return;
                }
            } catch (SecurityException | IllegalArgumentException e) {
                Log.i("iDroid", "Shared folder unavailable");
            }
            a.runOnUiThread(() -> shown.setMessage(a.getString(R.string.folder_failed)));
        }, "Shared folder name").start();
    }

    static void picked(Activity a, int request, int result, Intent data) {
        if (request != PICK || result != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        if (!DocumentsContract.isTreeUri(tree)) return;
        try {
            a.getContentResolver().takePersistableUriPermission(tree, READ);
            set(a, Device.current(a), tree.toString());
            Toast.makeText(a, R.string.folder_ready, Toast.LENGTH_LONG).show();
        } catch (SecurityException e) {
            Toast.makeText(a, R.string.folder_failed, Toast.LENGTH_LONG).show();
        }
    }

    static boolean galleryActive(Context c, Device d) {
        return d != null && GALLERY.equals(prefs(c).getString(d.name(), null));
    }

    /** One-tap: expose Android's whole photo/video library through the existing iOS Folder extension. */
    static boolean enableGallery(Context c, Device d) {
        if (d == null || !d.ios()) return false;
        SharedPreferences p = prefs(c);
        String old = p.getString(d.name(), null);
        p.edit().putString(d.name(), GALLERY).apply();
        stop(d);
        new Thread(() -> start(c, d), "Start gallery folder").start();
        if (old != null && !GALLERY.equals(old) && !p.getAll().containsValue(old)) {
            try { c.getContentResolver().releasePersistableUriPermission(Uri.parse(old), READ); }
            catch (SecurityException ignored) { }
        }
        return true;
    }

    static boolean internalActive(Context c, Device d) {
        return d != null && INTERNAL.equals(prefs(c).getString(d.name(), null));
    }

    /** One-tap: expose Android internal storage (all files, read-only) through the iOS Folder extension. */
    static boolean enableInternal(Context c, Device d) {
        if (d == null || !d.ios()) return false;
        SharedPreferences p = prefs(c);
        String old = p.getString(d.name(), null);
        p.edit().putString(d.name(), INTERNAL).apply();
        stop(d);
        new Thread(() -> start(c, d), "Start internal folder").start();
        if (old != null && !INTERNAL.equals(old) && !p.getAll().containsValue(old)) {
            try { c.getContentResolver().releasePersistableUriPermission(Uri.parse(old), READ); }
            catch (SecurityException | IllegalArgumentException ignored) { }
        }
        return true;
    }

    private static void set(Context c, Device device, String tree) {
        SharedPreferences p = prefs(c);
        String old = p.getString(device.name(), null);
        p.edit().putString(device.name(), tree).apply();
        if (tree == null) stop(device);
        else new Thread(() -> start(c, device), "Start shared folder").start();
        if (old != null && !p.getAll().containsValue(old)) {
            try { c.getContentResolver().releasePersistableUriPermission(Uri.parse(old), READ); }
            catch (SecurityException e) { Log.i("iDroid", "Folder permission already revoked"); }
        }
    }

    static synchronized void stop(Device device) {
        LocalSocket socket = active.remove(device);
        if (socket == null) return;
        // Wake accept on the listening descriptor. The listener thread owns close.
        try {
            android.system.Os.shutdown(socket.getFileDescriptor(), android.system.OsConstants.SHUT_RDWR);
        } catch (android.system.ErrnoException e) {
            Log.w("iDroid", "Cannot shut down folder listener", e);
        }
    }

    static synchronized void start(Context context, Device device) {
        if (!device.ios()) return;
        Context app = context.getApplicationContext();
        String saved = prefs(app).getString(device.name(), null);
        boolean gallery = GALLERY.equals(saved) || INTERNAL.equals(saved);
        if (saved == null || (!gallery && !app.getContentResolver().getPersistedUriPermissions().stream()
                .anyMatch(p -> p.isReadPermission() && saved.equals(p.getUri().toString())))) {
            stop(device);
            return;
        }
        File home = device.home(app);
        File path = new File(home, "folder.sock");
        if (active.containsKey(device) && path.exists()) return;
        stop(device);
        if (GuestFiles.copy(app, InstallJobs.HELPER + "PlugIns/Folder.appex/",
                new File(home, "folder-provider")) == 0) return;
        path.delete();
        LocalSocket socket = new LocalSocket(LocalSocket.SOCKET_STREAM);
        LocalServerSocket server;
        try {
            socket.bind(new LocalSocketAddress(path.getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
            server = new LocalServerSocket(socket.getFileDescriptor());
        } catch (IOException e) {
            try { socket.close(); } catch (IOException close) { e.addSuppressed(close); }
            Log.e("iDroid", "Cannot start Android folder listener", e);
            return;
        }
        active.put(device, socket);
        new Thread(() -> {
            try {
                for (;;) {
                    LocalSocket client = server.accept();
                    try {
                        readers.execute(() -> serve(app, device, client));
                    } catch (RejectedExecutionException busy) {
                        try { client.close(); } catch (IOException e) { Log.w("iDroid", "Closing excess client", e); }
                    }
                }
            } catch (IOException e) {
                synchronized (AndroidFolder.class) {
                    if (active.remove(device, socket)) Log.e("iDroid", "Android folder listener stopped", e);
                }
            } finally {
                try { socket.close(); } catch (IOException e) { Log.w("iDroid", "Closing folder listener", e); }
            }
        }, "Android folder").start();
    }

    private static void frame(DataOutputStream out, byte[] bytes) throws IOException {
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static void serve(Context app, Device device, LocalSocket peer) {
        try (LocalSocket socket = peer) {
            socket.setSoTimeout(5000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            int length = in.readInt();
            if (length < 1 || length > 65536) return;
            byte[] bytes = new byte[length];
            in.readFully(bytes);
            String saved = prefs(app).getString(device.name(), null);
            if (saved == null) {
                frame(out, "{\"error\":\"offline\"}".getBytes(StandardCharsets.UTF_8));
            } else {
                JSONObject request = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                try {
                    respond(app, device, saved, request, out);
                } catch (FileNotFoundException e) {
                    frame(out, "{\"error\":\"missing\"}".getBytes(StandardCharsets.UTF_8));
                }
            }
            out.flush();
        } catch (IOException | JSONException | RuntimeException e) {
            Log.w("iDroid", "Folder request failed: " + e.getClass().getSimpleName());
        }
    }

    // Resolve every component by enumerating the selected tree. A fabricated document ID
    // cannot select an unrelated document, even if Android has another grant for it.
    private static void respond(Context app, Device device, String saved, JSONObject request,
                                DataOutputStream out) throws IOException, JSONException {
        if (GALLERY.equals(saved)) {
            try {
                respondGallery(app, device, saved, request, out);
            } catch (SecurityException e) {
                frame(out, "{\"error\":\"offline\"}".getBytes(StandardCharsets.UTF_8));
            }
            return;
        }
        if (INTERNAL.equals(saved)) {
            try {
                respondInternal(app, device, saved, request, out);
            } catch (SecurityException e) {
                frame(out, "{\"error\":\"offline\"}".getBytes(StandardCharsets.UTF_8));
            }
            return;
        }
        Uri tree = Uri.parse(saved);
        ContentResolver resolver = app.getContentResolver();
        String op = request.getString("op");
        JSONArray path = request.getJSONArray("path");
        String id = DocumentsContract.getTreeDocumentId(tree);
        if (path.length() == 0 && "item".equals(op)) {
            Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, id);
            try (Cursor c = resolver.query(root, new String[]{Document.COLUMN_MIME_TYPE}, null, null, null)) {
                if (c == null || !c.moveToFirst() || !Document.MIME_TYPE_DIR.equals(c.getString(0)))
                    throw new FileNotFoundException();
            } catch (FileNotFoundException | SecurityException | IllegalArgumentException e) {
                frame(out, "{\"error\":\"offline\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
        }
        JSONObject item = new JSONObject().put("name", "Android").put("folder", true);
        for (int i = 0; i < path.length(); i++) {
            String child = path.getString(i);
            item = children(resolver, tree, id, child).getJSONObject(0);
            id = child;
        }
        JSONObject result = new JSONObject().put("item", item);
        if ("list".equals(op)) result.put("children", children(resolver, tree, id, null));
        if (!"get".equals(op)) {
            frame(out, result.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (item.getBoolean("folder")) throw new FileNotFoundException();
        try (InputStream source = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))) {
            if (source == null) throw new FileNotFoundException();
            frame(out, result.toString().getBytes(StandardCharsets.UTF_8));
            byte[] buffer = new byte[65536];
            for (int n; (n = source.read(buffer)) != -1; ) {
                if (!saved.equals(prefs(app).getString(device.name(), null))) throw new IOException("revoked");
                out.writeInt(n);
                out.write(buffer, 0, n);
            }
            out.writeInt(0);
        }
    }

    private static JSONArray children(ContentResolver resolver, Uri tree, String parent, String wanted)
            throws IOException, JSONException {
        Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent);
        JSONArray rows = new JSONArray();
        try (Cursor c = resolver.query(uri, COLUMNS, null, null, null)) {
            if (c == null) throw new IOException("No directory listing");
            while (c.moveToNext()) {
                String id = c.getString(0);
                if (wanted != null && !wanted.equals(id)) continue;
                JSONObject entry = new JSONObject().put("id", id).put("name", c.getString(1))
                        .put("folder", Document.MIME_TYPE_DIR.equals(c.getString(2)));
                if (!c.isNull(3)) entry.put("size", c.getLong(3));
                if (!c.isNull(4)) entry.put("modified", c.getLong(4));
                rows.put(entry);
                if (wanted != null) return rows;
            }
        }
        if (wanted != null) throw new FileNotFoundException();
        return rows;
    }

    // ---- Android internal storage (read-only, All Files Access) ----

    private static void respondInternal(Context app, Device device, String saved, JSONObject request,
                                        DataOutputStream out) throws IOException, JSONException {
        if (!android.os.Environment.isExternalStorageManager()) {
            frame(out, "{\"error\":\"offline\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        File root = android.os.Environment.getExternalStorageDirectory();
        String op = request.getString("op");
        JSONArray path = request.getJSONArray("path");
        File file = root;
        for (int i = 0; i < path.length(); i++) {
            String seg = path.getString(i);
            if (seg.isEmpty() || seg.equals(".") || seg.equals("..") || seg.indexOf('/') >= 0)
                throw new FileNotFoundException();
            file = new File(file, seg);
            if (!file.exists()) throw new FileNotFoundException();
        }
        JSONObject item = new JSONObject().put("name", path.length() == 0 ? "内部存储" : file.getName())
                .put("folder", file.isDirectory());
        if (path.length() > 0) item.put("id", file.getName());
        if (file.isFile()) item.put("size", file.length()).put("modified", file.lastModified());
        JSONObject result = new JSONObject().put("item", item);
        if ("list".equals(op)) {
            if (!file.isDirectory()) throw new FileNotFoundException();
            JSONArray rows = new JSONArray();
            File[] children = file.listFiles();
            if (children != null) {
                java.util.Arrays.sort(children, (a, b) -> {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                });
                for (File f : children) {
                    JSONObject row = new JSONObject().put("id", f.getName()).put("name", f.getName())
                            .put("folder", f.isDirectory());
                    if (f.isFile()) row.put("size", f.length()).put("modified", f.lastModified());
                    rows.put(row);
                }
            }
            result.put("children", rows);
        }
        if (!"get".equals(op)) {
            frame(out, result.toString().getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (file.isDirectory()) throw new FileNotFoundException();
        try (InputStream source = new FileInputStream(file)) {
            frame(out, result.toString().getBytes(StandardCharsets.UTF_8));
            byte[] buffer = new byte[65536];
            for (int n; (n = source.read(buffer)) != -1; ) {
                if (!saved.equals(prefs(app).getString(device.name(), null))) throw new IOException("revoked");
                out.writeInt(n);
                out.write(buffer, 0, n);
            }
            out.writeInt(0);
        }
    }

    // ---- virtual Android gallery (MediaStore) ----

    private static JSONObject galleryItem(String name, boolean folder, String id) throws JSONException {
        return new JSONObject().put("id", id).put("name", name).put("folder", folder);
    }

    private static void respondGallery(Context app, Device device, String saved, JSONObject request,
                                       DataOutputStream out) throws IOException, JSONException {
        ContentResolver resolver = app.getContentResolver();
        String op = request.getString("op");
        JSONArray path = request.getJSONArray("path");
        JSONObject item = galleryItem("Android", true, "root");
        if (path.length() == 0) {
            if ("list".equals(op)) {
                JSONArray rows = new JSONArray();
                rows.put(galleryItem("全部照片与视频", true, "all"));
                rows.put(galleryItem("相册", true, "albums"));
                frame(out, new JSONObject().put("item", item).put("children", rows)
                        .toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            frame(out, new JSONObject().put("item", item).toString().getBytes(StandardCharsets.UTF_8));
            return;
        }
        String first = path.getString(0);
        if ("all".equals(first) || "albums".equals(first)) {
            if (path.length() == 1) {
                String title = "all".equals(first) ? "全部照片与视频" : "相册";
                JSONObject dir = galleryItem(title, true, first);
                JSONObject result = new JSONObject().put("item", dir);
                if ("list".equals(op)) {
                    result.put("children", "all".equals(first)
                            ? listAllMedia(resolver, null, saved, app, device, null)
                            : listAlbums(resolver));
                }
                frame(out, result.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            if ("albums".equals(first) && path.length() == 2) {
                String id = path.getString(1);
                if (!id.startsWith("album:")) throw new FileNotFoundException();
                String bucket = id.substring("album:".length());
                JSONObject dir = galleryItem(bucket.isEmpty() ? "其他相册" : bucket, true, id);
                JSONObject result = new JSONObject().put("item", dir);
                if ("list".equals(op)) result.put("children", listAllMedia(resolver, bucket, saved, app, device, null));
                frame(out, result.toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            // path ends at a media child
            String mediaId = path.getString(path.length() - 1);
            String bucket = "albums".equals(first) && path.length() >= 3 && path.getString(1).startsWith("album:")
                    ? path.getString(1).substring("album:".length()) : null;
            String[] found = resolveMedia(resolver, mediaId, bucket, saved, app, device);
            JSONObject media = mediaItemFrom(found);
            if ("list".equals(op)) {
                frame(out, new JSONObject().put("item", media).put("children", new JSONArray())
                        .toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (!"get".equals(op)) {
                frame(out, new JSONObject().put("item", media).toString().getBytes(StandardCharsets.UTF_8));
                return;
            }
            Uri base = "img".equals(found[0]) ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            Uri uri = ContentUris.withAppendedId(base, Long.parseLong(found[1]));
            try (InputStream source = resolver.openInputStream(uri)) {
                if (source == null) throw new FileNotFoundException();
                frame(out, new JSONObject().put("item", media).toString().getBytes(StandardCharsets.UTF_8));
                byte[] buffer = new byte[65536];
                for (int n; (n = source.read(buffer)) != -1; ) {
                    if (!saved.equals(prefs(app).getString(device.name(), null))) throw new IOException("revoked");
                    out.writeInt(n);
                    out.write(buffer, 0, n);
                }
                out.writeInt(0);
            }
            return;
        }
        throw new FileNotFoundException();
    }

    private static JSONArray listAlbums(ContentResolver resolver) throws JSONException {
        final Map<String, Integer> buckets = new LinkedHashMap<>();
        for (Uri base : new Uri[]{MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI}) {
            try (Cursor c = resolver.query(base, new String[]{"bucket_display_name"}, null, null, null)) {
                if (c == null) continue;
                while (c.moveToNext()) {
                    String b = c.getString(0);
                    if (b == null || b.trim().isEmpty()) b = "其他相册";
                    Integer n = buckets.get(b);
                    buckets.put(b, n == null ? 1 : n + 1);
                }
            }
        }
        JSONArray rows = new JSONArray();
        for (Map.Entry<String, Integer> e : buckets.entrySet()) {
            JSONObject row = galleryItem(e.getKey(), true, "album:" + e.getKey());
            row.put("size", e.getValue());
            rows.put(row);
        }
        return rows;
    }

    private static JSONArray listAllMedia(ContentResolver resolver, String bucket, String saved,
                                          Context app, Device device, String wanted) throws JSONException {
        JSONArray rows = new JSONArray();
        boolean[] seen = new boolean[1];
        for (int kind = 0; kind < 2; kind++) {
            Uri base = kind == 0 ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            String k = kind == 0 ? "img" : "vid";
            String selection = bucket == null ? null : "bucket_display_name=?";
            String[] args = bucket == null ? null : new String[]{bucket};
            if (bucket != null && "其他相册".equals(bucket)) {
                selection = "(bucket_display_name IS NULL OR bucket_display_name='')";
                args = null;
            }
            String[] cols = {"_id", "_display_name", "_size", "date_modified", "mime_type"};
            try (Cursor c = resolver.query(base, cols, selection, args, "date_modified DESC")) {
                if (c == null) continue;
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String name = c.getString(1);
                    if (name == null || name.trim().isEmpty()) name = k + "_" + id;
                    if (wanted != null && !wanted.equals("m:" + k + ":" + id)) continue;
                    JSONObject row = galleryItem(uniqueName(rows, name, id), false, "m:" + k + ":" + id);
                    if (!c.isNull(2)) row.put("size", c.getLong(2));
                    long mod = c.getLong(3);
                    row.put("modified", mod > 10000000000L ? mod : mod * 1000L);
                    String mime = c.getString(4);
                    if (mime != null) row.put("mime", mime);
                    rows.put(row);
                    if (wanted != null) return rows;
                }
            }
        }
        return rows;
    }

    private static String uniqueName(JSONArray rows, String name, long id) {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && name.equals(row.optString("name"))) {
                int dot = name.lastIndexOf('.');
                return dot > 0 ? name.substring(0, dot) + "_" + id + name.substring(dot) : name + "_" + id;
            }
        }
        return name;
    }

    /** Returns {kind, mediaId, name, size, modified, mime}. */
    private static String[] resolveMedia(ContentResolver resolver, String mediaId, String bucket, String saved,
                                         Context app, Device device) throws IOException {
        if (mediaId == null || !mediaId.startsWith("m:")) throw new FileNotFoundException();
        String[] parts = mediaId.split(":", 3);
        if (parts.length != 3) throw new FileNotFoundException();
        String kind = parts[1];
        long id;
        try { id = Long.parseLong(parts[2]); } catch (NumberFormatException e) { throw new FileNotFoundException(); }
        Uri base = "img".equals(kind) ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                : "vid".equals(kind) ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : null;
        if (base == null) throw new FileNotFoundException();
        String[] cols = {"_id", "_display_name", "_size", "date_modified", "mime_type"};
        try (Cursor c = resolver.query(base, cols, "_id=?", new String[]{String.valueOf(id)}, null)) {
            if (c == null || !c.moveToFirst()) throw new FileNotFoundException();
            String name = c.getString(1);
            if (name == null || name.trim().isEmpty()) name = kind + "_" + id;
            if (bucket != null) {
                // Verify album membership when listing inside an album.
                String bucketName = null;
                try (Cursor b = resolver.query(base, new String[]{"bucket_display_name"}, "_id=?",
                        new String[]{String.valueOf(id)}, null)) {
                    if (b != null && b.moveToFirst()) bucketName = b.getString(0);
                }
                if (bucketName == null || bucketName.trim().isEmpty()) bucketName = "其他相册";
                if (!bucketName.equals(bucket)) throw new FileNotFoundException();
            }
            long mod = c.getLong(3);
            if (mod < 10000000000L) mod *= 1000L;
            return new String[]{kind, String.valueOf(id), name, String.valueOf(c.isNull(2) ? 0 : c.getLong(2)),
                    String.valueOf(mod), c.isNull(4) ? "" : c.getString(4)};
        }
    }

    private static JSONObject mediaItemFrom(String[] f) throws JSONException {
        JSONObject item = galleryItem(f[2], false, "m:" + f[0] + ":" + f[1]);
        item.put("size", Long.parseLong(f[3]));
        item.put("modified", Long.parseLong(f[4]));
        if (f[5] != null && !f[5].isEmpty()) item.put("mime", f[5]);
        return item;
    }
}
