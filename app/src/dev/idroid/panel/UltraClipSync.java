// SPDX-License-Identifier: GPL-3.0-or-later
package dev.idroid.panel;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Automatic two-way clipboard bridge: Android clipboard <-> iOS pasteboard (SpringBoard dylib). */
final class UltraClipSync {
    private static final String DIR = "private/var/idroid";
    private static final String CLIP_ANDROID = "clip-android";
    private static final String CLIP_IOS = "clip-ios";

    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static Context app;
    private static ClipboardManager cm;
    private static String lastSent = "";
    private static String lastAppliedIos = "";
    private static boolean running;

    private static final ClipboardManager.OnPrimaryClipChangedListener listener =
            UltraClipSync::onAndroidClipboard;

    private static final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!running) return;
            readIos();
            ui.postDelayed(this, 500);
        }
    };

    private static void init(Context c) {
        if (app == null) app = c.getApplicationContext();
        if (cm == null) cm = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
    }

    static synchronized void start(Context c) {
        init(c);
        if (running || cm == null) return;
        running = true;
        cm.addOnPrimaryClipChangedListener(listener);
        ui.post(poll);
    }

    static synchronized void stop() {
        if (!running) return;
        running = false;
        ui.removeCallbacks(poll);
        if (cm != null) cm.removeOnPrimaryClipChangedListener(listener);
    }

    private static File file(String name) {
        File root = LockStore.guestRoot(app);
        return new File(new File(root, DIR), name);
    }

    private static void writeAtomic(File f, String text) {
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        File tmp = new File(dir, f.getName() + ".tmp." + android.os.Process.myPid());
        try (FileOutputStream o = new FileOutputStream(tmp)) {
            o.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) { return; }
        tmp.renameTo(f);
    }

    private static String readAll(File f) {
        if (!f.isFile()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 8192)];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8) : null;
        } catch (IOException e) { return null; }
    }

    private static void onAndroidClipboard() {
        if (!running || cm == null) return;
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence cs = clip.getItemAt(0).coerceToText(app);
        String text = cs == null ? null : cs.toString();
        if (text == null || text.isEmpty()) return;
        if (text.equals(lastAppliedIos)) return;  // came from iOS
        if (text.equals(lastSent)) return;
        lastSent = text;
        writeAtomic(file(CLIP_ANDROID), text);
    }

    private static void readIos() {
        String text = readAll(file(CLIP_IOS));
        if (text == null || text.isEmpty()) return;
        if (text.equals(lastAppliedIos)) return;
        lastAppliedIos = text;
        try {
            cm.setPrimaryClip(ClipData.newPlainText("idroid", text));
        } catch (Throwable ignored) { }
    }
}
