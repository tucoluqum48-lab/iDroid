package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Map;

/** Settings for the iDroid Ultra enhancements. All defaults are chosen for a smooth 120 Hz session. */
final class UltraPrefs {
    static final String PREFS = "ultra";
    static final String VERSION = "1.0.0";

    static final String PERF_EXTREME = "extreme";
    static final String PERF_BALANCED = "balanced";
    static final String PERF_POWER = "powersave";
    static final String PERF_OFF = "off";

    static final String ORIENT_FIX = "fix";
    static final String ORIENT_PORTRAIT = "portrait";
    static final String ORIENT_SYSTEM = "system";
    static final String ORIENT_OFF = "off";

    /** Visible model profiles, with the board / target type that MobileGestalt reads. */
    static final String[][] MODELS = {
            {"iPhone14,7", "iPhone 14 Plus（原机）", "D27AP", "D27"},
            {"iPhone15,2", "iPhone 14 Pro", "D73AP", "D73"},
            {"iPhone15,3", "iPhone 14 Pro Max", "D74AP", "D74"},
            {"iPhone16,1", "iPhone 15 Pro", "D84AP", "D84"},
            {"iPhone16,2", "iPhone 15 Pro Max", "D83AP", "D83"},
            {"iPhone17,1", "iPhone 16 Pro", "D93AP", "D93"},
            {"iPhone17,2", "iPhone 16 Pro Max", "D94AP", "D94"},
            {"iPhone19,3", "iPhone 18 Pro Max", "D98AP", "D98"},
    };

    private UltraPrefs() { }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean forceFps(Context c) {
        return prefs(c).getBoolean("force_fps_on", true);
    }

    static int forcedHz(Context c) {
        int hz = prefs(c).getInt("force_fps_hz", 120);
        if (hz < 30) hz = 30;
        if (hz > 240) hz = 240;
        return hz;
    }

    static boolean clipSync(Context c) {
        return prefs(c).getBoolean("clip_sync", true);
    }

    static boolean refreshGuard(Context c) {
        return prefs(c).getBoolean("refresh_guard", true);
    }

    static String perfProfile(Context c) {
        String p = prefs(c).getString("perf_profile", PERF_EXTREME);
        if (PERF_EXTREME.equals(p) || PERF_BALANCED.equals(p) || PERF_POWER.equals(p) || PERF_OFF.equals(p)) return p;
        return PERF_EXTREME;
    }

    static boolean rootBoost(Context c) {
        return prefs(c).getBoolean("root_boost", true);
    }

    static boolean processPriority(Context c) {
        return prefs(c).getBoolean("process_priority", true);
    }

    static boolean disableAnim(Context c) {
        return prefs(c).getBoolean("disable_anim", false);
    }

    static boolean hidePrivacyDot(Context c) {
        return prefs(c).getBoolean("hide_privacy_dot", true);
    }

    static String orientationMode(Context c) {
        String m = prefs(c).getString("orientation_mode", ORIENT_FIX);
        if (ORIENT_PORTRAIT.equals(m) || ORIENT_SYSTEM.equals(m) || ORIENT_OFF.equals(m) || ORIENT_FIX.equals(m)) return m;
        return ORIENT_FIX;
    }

    static boolean gestureShield(Context c) {
        return prefs(c).getBoolean("gesture_shield", true);
    }

    static boolean gestureDefaultLock(Context c) {
        return prefs(c).getBoolean("gesture_default_lock", true);
    }

    static boolean gestureLocked(Context c) {
        return prefs(c).getBoolean("gesture_locked", gestureDefaultLock(c));
    }

    static void setGestureLocked(Context c, boolean locked) {
        prefs(c).edit().putBoolean("gesture_locked", locked).apply();
    }

    static String modelSpoof(Context c) {
        String m = prefs(c).getString("model_spoof", "iPhone14,7");
        for (String[] row : MODELS) if (row[0].equals(m)) return m;
        return "iPhone14,7";
    }

    static String modelLabel(String model) {
        for (String[] row : MODELS) if (row[0].equals(model)) return row[1];
        return "iPhone 14 Plus（原机）";
    }

    static String modelBoard(String model) {
        for (String[] row : MODELS) if (row[0].equals(model)) return row[2];
        return "D27AP";
    }

    static String modelTarget(String model) {
        for (String[] row : MODELS) if (row[0].equals(model)) return row[3];
        return "D27";
    }

    static Map<String, String> modelLabels() {
        Map<String, String> out = new LinkedHashMap<>();
        for (String[] row : MODELS) out.put(row[0], row[1]);
        return out;
    }

    static String perfLabel(String p) {
        if (PERF_BALANCED.equals(p)) return "均衡";
        if (PERF_POWER.equals(p)) return "省电";
        if (PERF_OFF.equals(p)) return "关闭（不调整 CPU/GPU）";
        return "极致性能";
    }

    static String orientLabel(String m) {
        if (ORIENT_PORTRAIT.equals(m)) return "强制竖屏";
        if (ORIENT_SYSTEM.equals(m)) return "仅跟随安卓方向锁";
        if (ORIENT_OFF.equals(m)) return "关闭（恢复 iDroid 原始行为）";
        return "修复方向锁（推荐）";
    }

    static boolean appleKeepalive(Context c) {
        return prefs(c).getBoolean("apple_keepalive", true);
    }

    static boolean relayEnabled(Context c) {
        return prefs(c).getBoolean("relay_enabled", false);
    }

    static String relayRemote(Context c) {
        return prefs(c).getString("relay_remote", "");
    }

    static int relayPort(Context c) {
        int p = prefs(c).getInt("relay_port", 19836);
        return p >= 1024 && p <= 65535 ? p : 19836;
    }

    static String relayNonce(Context c) {
        return prefs(c).getString("relay_nonce", "");
    }

    static boolean hostLockSync(Context c) {
        return prefs(c).getBoolean("host_lock_sync", true);
    }

    static boolean faceEnabled(Context c) {
        return prefs(c).getBoolean("face_enabled", false);
    }

    static void setFaceEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean("face_enabled", on).apply();
    }

    static boolean galleryAuto(Context c) { return GalleryBridge.autoSync(c); }
}
