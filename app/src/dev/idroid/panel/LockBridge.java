// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * File bridge between the guest's native iOS SpringBoard lock screen and the host's
 * 2D FaceLite camera matcher. libidroid_lock.dylib drops lock-face-request; we verify a
 * front-camera frame against the enrolled 16x16 vector and write 1/0 back.
 */
final class LockBridge {
    private static final String TAG = "iDroidLock";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);

    private LockBridge() { }

    static void start(Context context) {
        if (!STARTED.compareAndSet(false, true)) return;
        final Context app = context.getApplicationContext();
        Thread t = new Thread(() -> loop(app), "ultra-lock-bridge");
        t.setDaemon(true);
        t.start();
    }

    private static void loop(Context app) {
        while (true) {
            try {
                File root = LockStore.guestRoot(app);
                File dir = LockStore.dir(root);
                if (!dir.exists()) dir.mkdirs();
                File faceReq = new File(dir, LockStore.FACE_REQ);
                if (faceReq.exists() && faceReq.delete()) {
                    boolean ok = false;
                    if (!BUSY.getAndSet(true)) {
                        try {
                            ok = verify(app);
                        } finally {
                            BUSY.set(false);
                        }
                    }
                    LockStore.writeText(new File(dir, LockStore.FACE_RES), ok ? "1\n" : "0\n");
                }
                File enrollReq = new File(dir, LockStore.ENROLL_REQ);
                if (enrollReq.exists() && enrollReq.delete()) {
                    boolean ok = false;
                    if (!BUSY.getAndSet(true)) {
                        try {
                            ok = enroll(app);
                        } finally {
                            BUSY.set(false);
                        }
                    }
                    if (ok) {
                        LockStore.setFaceReady(root, true);
                        UltraPrefs.setFaceEnabled(app, true);
                    }
                    LockStore.writeText(new File(dir, LockStore.ENROLL_RES), ok ? "1\n" : "0\n");
                }
                File clearReq = new File(dir, LockStore.FACE_CLEAR_REQ);
                if (clearReq.exists() && clearReq.delete()) {
                    FaceLite.clearTemplate(app);
                    LockStore.setFaceReady(root, false);
                    UltraPrefs.setFaceEnabled(app, false);
                    LockStore.writeText(new File(dir, LockStore.FACE_CLEAR_RES), "1\n");
                }
                Thread.sleep(110);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                Log.w(TAG, "face bridge loop", e);
                try { Thread.sleep(500); } catch (InterruptedException ie) { return; }
            }
        }
    }

    private static boolean verify(Context app) {
        if (!FaceLite.hasTemplate(app)) return false;
        CountDownLatch latch = new CountDownLatch(1);
        boolean[] result = {false};
        MAIN.post(() -> FaceLite.verify(app, (ok, msg, score) -> {
            result[0] = ok;
            latch.countDown();
        }));
        try { latch.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        return result[0];
    }

    private static boolean enroll(Context app) {
        CountDownLatch latch = new CountDownLatch(1);
        boolean[] result = {false};
        MAIN.post(() -> FaceLite.enroll(app, (ok, msg, score) -> {
            result[0] = ok;
            latch.countDown();
        }));
        try { latch.await(6, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        return result[0];
    }
}
