package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 2D Face ID v2 (host lock screen): several front-camera frames -> 16x16 luminance vectors
 * (mean removed, normalised) -> compare against up to MAX_TEMPLATES stored templates
 * (multi-face / multi-frame). No ML stack; a 2D convenience unlock, not biometric SE.
 */
final class FaceLite {
    private static final String PREFS = "ultra";
    private static final String KEY_TEMPLATE = "face_template";       // legacy v1 single template
    private static final String KEY_TEMPLATES = "face_templates_v2";  // ';' separated templates
    private static final int ENROLL_FRAMES = 4;
    private static final int VERIFY_FRAMES = 3;
    private static final int MAX_TEMPLATES = 6;
    private static final AtomicBoolean busy = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    interface Callback { void done(boolean ok, String message, float score); }

    private FaceLite() { }

    static boolean hasTemplate(Context c) {
        return !loadTemplates(c).isEmpty();
    }

    static String summary(Context c) {
        int n = loadTemplates(c).size();
        return n > 0 ? "已录入 2D 面容模板（v2 · " + n + " 份 · 16×16 灰度向量）" : "尚未录入 2D 面容模板";
    }

    static void clearTemplate(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_TEMPLATE).remove(KEY_TEMPLATES).apply();
    }

    private static String encode(float[] v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(String.format(Locale.US, "%.4f", v[i]));
        }
        return sb.toString();
    }

    private static float[] decode(String s) {
        if (s == null || s.isEmpty()) return null;
        String[] parts = s.split(",");
        if (parts.length != 256) return null;
        float[] v = new float[256];
        try {
            for (int i = 0; i < 256; i++) v[i] = Float.parseFloat(parts[i]);
            return v;
        } catch (NumberFormatException e) { return null; }
    }

    private static List<float[]> loadTemplates(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        List<float[]> out = new ArrayList<>();
        String multi = p.getString(KEY_TEMPLATES, null);
        if (multi != null && !multi.isEmpty()) {
            for (String s : multi.split(";")) {
                float[] v = decode(s);
                if (v != null) out.add(v);
            }
        }
        if (out.isEmpty()) {
            float[] v = decode(p.getString(KEY_TEMPLATE, null));
            if (v != null) out.add(v);
        }
        return out;
    }

    private static void saveTemplates(Context c, List<float[]> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(';');
            sb.append(encode(list.get(i)));
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_TEMPLATES, sb.toString()).remove(KEY_TEMPLATE).apply();
    }

    static void enroll(Context c, Callback cb) {
        captureFrames(c, ENROLL_FRAMES, (vecs, err) -> {
            if (vecs == null || vecs.isEmpty()) { post(cb, false, err == null ? "未捕捉到画面" : err, 0); return; }
            List<float[]> list = loadTemplates(c);
            for (float[] v : vecs) {
                if (list.size() >= MAX_TEMPLATES) list.remove(0);
                list.add(v);
            }
            saveTemplates(c, list);
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean("face_enabled", true).apply();
            post(cb, true, "2D 面容已录入（" + vecs.size() + " 帧，共 " + list.size() + " 份模板）", 1f);
        });
    }

    static void verify(Context c, Callback cb) {
        List<float[]> tpl = loadTemplates(c);
        if (tpl.isEmpty()) { post(cb, false, "未录入模板", 0); return; }
        captureFrames(c, VERIFY_FRAMES, (vecs, err) -> {
            if (vecs == null || vecs.isEmpty()) { post(cb, false, err == null ? "未捕捉到画面" : err, 0); return; }
            float best = 0;
            for (float[] v : vecs) for (float[] t : tpl) {
                float sc = cosine(v, t);
                if (sc > best) best = sc;
            }
            float threshold = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat("face_threshold", 0.80f);
            boolean ok = best >= threshold;
            post(cb, ok, String.format(Locale.US, "相似度 %.2f", best), best);
        });
    }

    private static void post(Callback cb, boolean ok, String msg, float score) {
        if (cb != null) MAIN.post(() -> cb.done(ok, msg, score));
    }

    private interface FramesCb { void done(List<float[]> vecs, String error); }

    private static void captureFrames(Context context, int want, FramesCb cb) {
        if (!busy.compareAndSet(false, true)) {
            if (cb != null) cb.done(null, "相机忙，请稍后重试");
            return;
        }
        final Context app = context.getApplicationContext();
        final Handler main = new Handler(Looper.getMainLooper());
        final boolean[] finished = new boolean[1];
        final Camera[] camRef = new Camera[1];
        final List<float[]> got = new ArrayList<>();
        final Runnable timeout = () -> {
            List<float[]> snapshot;
            synchronized (got) { snapshot = new ArrayList<>(got); }
            finishFrames(main, cb, finished, camRef, snapshot, "相机超时");
        };
        main.post(() -> {
            try {
                int camId = -1;
                Camera.CameraInfo info = new Camera.CameraInfo();
                for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                    Camera.getCameraInfo(i, info);
                    if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) { camId = i; break; }
                }
                if (camId < 0) camId = 0;
                Camera cam = Camera.open(camId);
                camRef[0] = cam;
                Camera.Parameters params = cam.getParameters();
                try {
                    Camera.Size best = null;
                    for (Camera.Size s : params.getSupportedPreviewSizes()) {
                        if (best == null || Math.abs(s.width - 320) + Math.abs(s.height - 240)
                                < Math.abs(best.width - 320) + Math.abs(best.height - 240)) best = s;
                    }
                    if (best != null) params.setPreviewSize(best.width, best.height);
                } catch (Throwable ignored) { }
                try { params.setPreviewFormat(android.graphics.ImageFormat.NV21); } catch (Throwable ignored) { }
                try { cam.setParameters(params); } catch (Throwable ignored) { }
                SurfaceTexture st = new SurfaceTexture(0);
                try { cam.setPreviewTexture(st); } catch (Throwable ignored) { }
                cam.setPreviewCallback((data, camera) -> {
                    List<float[]> snapshot = null;
                    try {
                        Camera.Size sz = camera.getParameters().getPreviewSize();
                        float[] v = feature(data, sz.width, sz.height);
                        if (v != null) {
                            synchronized (got) {
                                got.add(v);
                                if (got.size() >= want) snapshot = new ArrayList<>(got);
                            }
                        }
                    } catch (Throwable ignored) { }
                    if (snapshot != null) finishFrames(main, cb, finished, camRef, snapshot, null);
                });
                cam.startPreview();
                main.postDelayed(timeout, 4500);
            } catch (Throwable e) {
                finishFrames(main, cb, finished, camRef, null, "相机不可用：" + e.getClass().getSimpleName());
            }
        });
    }

    private static void finishFrames(Handler main, FramesCb cb, boolean[] finished, Camera[] camRef,
                                     List<float[]> vecs, String err) {
        synchronized (finished) {
            if (finished[0]) return;
            finished[0] = true;
        }
        try {
            if (camRef[0] != null) {
                camRef[0].setPreviewCallback(null);
                try { camRef[0].stopPreview(); } catch (Throwable ignored) { }
                camRef[0].release();
                camRef[0] = null;
            }
        } catch (Throwable ignored) { }
        busy.set(false);
        if (cb != null) cb.done(vecs, err);
    }

    private static float[] feature(byte[] nv21, int w, int h) {
        if (nv21 == null || w <= 0 || h <= 0 || nv21.length < w * h) return null;
        int side = Math.min(w, h);
        int ox = (w - side) / 2, oy = (h - side) / 2;
        int[] gray = new int[256];
        long sum = 0, sum2 = 0;
        for (int gy = 0; gy < 16; gy++) {
            int y0 = oy + gy * side / 16;
            int y1 = oy + Math.max(y0 + 1, (gy + 1) * side / 16);
            for (int gx = 0; gx < 16; gx++) {
                int x0 = ox + gx * side / 16;
                int x1 = ox + Math.max(x0 + 1, (gx + 1) * side / 16);
                long s = 0; int n = 0;
                for (int y = y0; y < y1 && y < h; y += 2) {
                    int row = y * w;
                    for (int x = x0; x < x1 && x < w; x += 2) {
                        int v = nv21[row + x] & 0xff;
                        s += v; n++;
                    }
                }
                int val = n > 0 ? (int) (s / n) : 0;
                gray[gy * 16 + gx] = val;
                sum += val; sum2 += val * val;
            }
        }
        double mean = sum / 256.0;
        double variance = sum2 / 256.0 - mean * mean;
        if (mean < 18 || variance < 4.0) return null; // dark / blank scene
        float[] v = new float[256];
        double norm = 0;
        for (int i = 0; i < 256; i++) {
            v[i] = (float) (gray[i] - mean);
            norm += v[i] * v[i];
        }
        norm = Math.sqrt(norm);
        if (norm < 1e-4) return null;
        for (int i = 0; i < 256; i++) v[i] /= norm;
        return v;
    }

    private static float cosine(float[] a, float[] b) {
        float dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length && i < b.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na < 1e-6f || nb < 1e-6f) return 0f;
        return dot / (float) Math.sqrt(na * nb);
    }
}