package dev.idroid.panel;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.File;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/* JADX INFO: loaded from: /tmp/ff120x/classes.dex */
final class LockBridge {
    private static final String TAG = "iDroidLock";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);

    private LockBridge() {
    }

    static void start(Context context) {
        if (STARTED.compareAndSet(false, true)) {
            final Context applicationContext = context.getApplicationContext();
            Thread thread = new Thread(new Runnable() { // from class: dev.idroid.panel.LockBridge.1
                @Override // java.lang.Runnable
                public final void run() {
                    LockBridge.loop(applicationContext);
                }
            }, "ultra-lock-bridge");
            thread.setDaemon(true);
            thread.start();
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void loop(Context context) {
        boolean zEnroll;
        while (true) {
            try {
                File fileGuestRoot = LockStore.guestRoot(context);
                File fileDir = LockStore.dir(fileGuestRoot);
                if (!fileDir.exists()) {
                    fileDir.mkdirs();
                }
                File file = new File(fileDir, "lock-face-request");
                if (file.exists() && file.delete()) {
                    String strVerify = "0 0";
                    if (!BUSY.getAndSet(true)) {
                        try {
                            strVerify = verify(context);
                            BUSY.set(false);
                        } catch (Throwable th) {
                            BUSY.set(false);
                            throw th;
                        }
                    }
                    LockStore.writeText(new File(fileDir, "lock-face-result"), strVerify + "\n");
                }
                File file2 = new File(fileDir, "lock-enroll-request");
                if (file2.exists() && file2.delete()) {
                    if (BUSY.getAndSet(true)) {
                        zEnroll = false;
                    } else {
                        try {
                            zEnroll = enroll(context);
                            BUSY.set(false);
                        } catch (Throwable th2) {
                            BUSY.set(false);
                            throw th2;
                        }
                    }
                    if (zEnroll) {
                        LockStore.setFaceReady(fileGuestRoot, true);
                        UltraPrefs.setFaceEnabled(context, true);
                    }
                    LockStore.writeText(new File(fileDir, "lock-enroll-result"), zEnroll ? "1\n" : "0\n");
                }
                File file3 = new File(fileDir, "lock-face-clear-request");
                if (file3.exists() && file3.delete()) {
                    FaceLite.clearTemplate(context);
                    LockStore.setFaceReady(fileGuestRoot, false);
                    UltraPrefs.setFaceEnabled(context, false);
                    LockStore.writeText(new File(fileDir, "lock-face-clear-result"), "1\n");
                }
                Thread.sleep(110L);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable th3) {
                Log.w(TAG, "face bridge loop", th3);
                try {
                    Thread.sleep(500L);
                } catch (InterruptedException e2) {
                    return;
                }
            }
        }
    }

    private static String verify(final Context context) {
        if (!FaceLite.hasTemplate(context)) {
            Log.i(TAG, "face verify: no v2 template enrolled");
            return "0 0";
        }
        final CountDownLatch countDownLatch = new CountDownLatch(1);
        final String[] strArr = {"0 0"};
        MAIN.post(new Runnable() { // from class: dev.idroid.panel.LockBridge.4
            @Override // java.lang.Runnable
            public final void run() {
                LockBridge.lambda$verify$2(context, strArr, countDownLatch);
            }
        });
        try {
            countDownLatch.await(5L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
        }
        Log.i(TAG, "face verify: " + strArr[0]);
        return strArr[0];
    }

    static /* synthetic */ void lambda$verify$2(Context context, final String[] strArr, final CountDownLatch countDownLatch) {
        FaceLite.verify(context, new FaceLite.Callback() { // from class: dev.idroid.panel.LockBridge.0
            @Override // dev.idroid.panel.FaceLite.Callback
            public final void done(boolean z, String str, float f) {
                LockBridge.lambda$verify$1(strArr, countDownLatch, z, str, f);
            }
        });
    }

    static /* synthetic */ void lambda$verify$1(String[] strArr, CountDownLatch countDownLatch, boolean z, String str, float f) {
        strArr[0] = (z ? "1 " : "0 ") + String.format(Locale.US, "%.4f", Float.valueOf(f)) + " " + str;
        countDownLatch.countDown();
    }

    private static boolean enroll(final Context context) {
        final CountDownLatch countDownLatch = new CountDownLatch(1);
        final boolean[] zArr = {false};
        MAIN.post(new Runnable() { // from class: dev.idroid.panel.LockBridge.3
            @Override // java.lang.Runnable
            public final void run() {
                LockBridge.lambda$enroll$4(context, zArr, countDownLatch);
            }
        });
        try {
            countDownLatch.await(6L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
        }
        return zArr[0];
    }

    static /* synthetic */ void lambda$enroll$4(Context context, final boolean[] zArr, final CountDownLatch countDownLatch) {
        FaceLite.enroll(context, new FaceLite.Callback() { // from class: dev.idroid.panel.LockBridge.2
            @Override // dev.idroid.panel.FaceLite.Callback
            public final void done(boolean z, String str, float f) {
                LockBridge.lambda$enroll$3(zArr, countDownLatch, z, str, f);
            }
        });
    }

    static /* synthetic */ void lambda$enroll$3(boolean[] zArr, CountDownLatch countDownLatch, boolean z, String str, float f) {
        zArr[0] = z;
        countDownLatch.countDown();
    }
}
