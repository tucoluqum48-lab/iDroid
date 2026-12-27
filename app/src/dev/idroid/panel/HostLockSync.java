// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.PowerManager;
import android.util.Log;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Mirrors the host Android lock state into the guest iOS native lock screen:
 * power button / screen off and keyguard lock immediately write lock-host-request,
 * which libidroid_lock.dylib in SpringBoard turns into lockUIFromSource: 1.
 */
final class HostLockSync {
    private static final String TAG = "iDroidLock";
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean HOST_LOCKED = new AtomicBoolean(false);
    private static volatile Context appContext;
    private static BroadcastReceiver receiver;

    private HostLockSync() { }

    static void start(Context context) {
        if (!STARTED.compareAndSet(false, true)) return;
        final Context app = context.getApplicationContext();
        appContext = app;
        try {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent intent) {
                    String action = intent == null ? null : intent.getAction();
                    if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                        // Power button or display timeout: lock even before the poller notices.
                        lockGuest(app);
                    } else {
                        evaluate(app);
                    }
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(receiver, filter);
            }
        } catch (Throwable e) {
            Log.w(TAG, "host lock receiver", e);
        }
        evaluate(app);
        Thread t = new Thread(() -> loop(app), "ultra-host-lock");
        t.setDaemon(true);
        t.start();
    }

    private static void loop(Context app) {
        while (true) {
            try {
                evaluate(app);
                Thread.sleep(280);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                Log.w(TAG, "host lock poll", e);
                try { Thread.sleep(800); } catch (InterruptedException ie) { return; }
            }
        }
    }

    private static void evaluate(Context app) {
        KeyguardManager km = app.getSystemService(KeyguardManager.class);
        PowerManager pm = app.getSystemService(PowerManager.class);
        boolean locked = (km != null && (km.isKeyguardLocked() || km.isDeviceLocked()))
                || (pm != null && !pm.isInteractive());
        File root = LockStore.guestRoot(app);
        if (locked) {
            lockGuest(app);
        } else {
            HOST_LOCKED.set(false);
            LockStore.clearHostLockActive(root);
        }
    }

    private static void lockGuest(Context app) {
        if (!UltraPrefs.hostLockSync(app)) return;
        if (HOST_LOCKED.getAndSet(true)) return;
        LockStore.requestHostLock(LockStore.guestRoot(app));
    }
}