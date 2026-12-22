package dev.idroid.panel;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

/**
 * Built-in equivalent of the supplied EmuGuard Xposed module, without needing Xposed:
 * transparent edge strips swallow Android's left/right back swipes while iDroid is in front,
 * and pressing volume-up + volume-down together toggles the shield (same chord as EmuGuard).
 * Root is only used to grant the overlay app-op automatically.
 */
final class GestureShield {
    private static final String TAG = "iDroidGestureShield";
    private static View leftView, rightView;
    private static WindowManager wm;
    private static boolean attached;
    private static volatile boolean locked;
    private static boolean upDown, downDown, chord;
    private static boolean granting;

    private GestureShield() { }

    static boolean isLocked() {
        return locked;
    }

    static void sync(Activity a) {
        Context c = a.getApplicationContext();
        if (!UltraPrefs.gestureShield(c)) {
            locked = false;
            detach();
            return;
        }
        locked = UltraPrefs.gestureLocked(c);
        if (!locked) {
            detach();
            return;
        }
        attach(a);
    }

    static void onPause() {
        detach();
    }

    static void setLocked(Activity a, boolean want) {
        locked = want;
        UltraPrefs.setGestureLocked(a, want);
        if (want) attach(a); else detach();
        Toast.makeText(a, want ? "手势已锁定（音量上+下解锁）" : "手势已解锁", Toast.LENGTH_SHORT).show();
    }

    static void toggle(Activity a) {
        setLocked(a, !locked);
    }

    private static void attach(Activity a) {
        if (attached) return;
        Context c = a.getApplicationContext();
        if (!Settings.canDrawOverlays(c)) {
            if (!granting) {
                granting = true;
                new Thread(() -> {
                    boolean ok = UltraRoot.grantOverlayPermission();
                    granting = false;
                    if (ok) new Handler(Looper.getMainLooper()).post(() -> {
                        if (locked && Device.current(c) != Device.MAC) attachNow(c);
                    });
                }, "ultra-overlay-grant").start();
            }
            return;
        }
        attachNow(c);
    }

    private static void attachNow(Context c) {
        if (attached) return;
        try {
            wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            int width = Math.max(8, Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 22f,
                    c.getResources().getDisplayMetrics())));
            leftView = makeStrip(c);
            rightView = makeStrip(c);
            WindowManager.LayoutParams l = new WindowManager.LayoutParams(
                    width, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT);
            l.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= 28) l.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            WindowManager.LayoutParams r = new WindowManager.LayoutParams(
                    width, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT);
            r.gravity = Gravity.TOP | Gravity.END;
            if (Build.VERSION.SDK_INT >= 28) r.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            wm.addView(leftView, l);
            wm.addView(rightView, r);
            attached = true;
        } catch (Throwable e) {
            android.util.Log.w(TAG, "cannot attach edge shield", e);
            detach();
        }
    }

    private static View makeStrip(Context c) {
        View v = new View(c);
        v.setBackgroundColor(Color.TRANSPARENT);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        v.setOnTouchListener((view, event) -> true);
        return v;
    }

    private static void detach() {
        if (!attached) return;
        try { if (wm != null && leftView != null) wm.removeViewImmediate(leftView); } catch (Throwable ignored) { }
        try { if (wm != null && rightView != null) wm.removeViewImmediate(rightView); } catch (Throwable ignored) { }
        leftView = rightView = null;
        attached = false;
    }

    /**
     * Call before MainActivity forwards a volume key to iOS. Returns true when the key was
     * consumed as part of the volume-up + volume-down chord.
     */
    static boolean handleKey(Activity a, KeyEvent e) {
        if (Device.current(a) == Device.MAC) return false;
        int kc = e.getKeyCode();
        if (kc != KeyEvent.KEYCODE_VOLUME_UP && kc != KeyEvent.KEYCODE_VOLUME_DOWN) return false;
        boolean up = kc == KeyEvent.KEYCODE_VOLUME_UP;
        int action = e.getAction();
        if (action == KeyEvent.ACTION_DOWN) {
            if (chord) return true;
            if (up) upDown = true; else downDown = true;
            if (upDown && downDown) {
                chord = true;
                toggle(a);
                return true;
            }
            return false;
        }
        if (action == KeyEvent.ACTION_UP) {
            if (up) upDown = false; else downDown = false;
            if (chord) {
                if (!upDown && !downDown) chord = false;
                return true;
            }
        }
        return false;
    }
}