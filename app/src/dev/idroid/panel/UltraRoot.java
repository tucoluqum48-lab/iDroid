package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Applies the Ultra root-side features: refresh-rate lock, CPU/GPU tuning, privacy-dot RRO. */
final class UltraRoot {
    private static final String TAG = "iDroidUltraRoot";
    private static final Object APPLY_LOCK = new Object();

    private UltraRoot() { }

    static void applyAsync(Context c, Runnable done) {
        final Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            try { applyAll(app); } catch (Throwable e) { Log.w(TAG, "applyAll failed", e); }
            if (done != null) new Handler(Looper.getMainLooper()).post(done);
        }, "ultra-root-apply");
        t.setDaemon(true);
        t.start();
    }

    static void applyAll(Context c) {
        synchronized (APPLY_LOCK) {
            String status;
            if (!RootShell.available()) {
                status = "未获取到 root（su 返回：" + RootShell.suOutput() + "）";
                saveStatus(c, status, "root unavailable");
                return;
            }
            StringBuilder note = new StringBuilder();
            String script = buildScript(c);
            RootShell.Result r = RootShell.run(script, 12000);
            note.append(r.ok() ? "Root 设置已应用" : "部分命令失败（exit " + r.code + "）");
            if (!r.out.isEmpty()) note.append(" · ").append(firstLine(r.out));

            // RRO overlay: install/enable/hide, or disable when the option is off.
            String privacy;
            try {
                privacy = syncPrivacyOverlay(c);
            } catch (Throwable e) {
                privacy = "隐私指示器 RRO 失败：" + e;
                Log.w(TAG, "privacy overlay", e);
            }
            note.append(" · ").append(privacy);
            saveStatus(c, note.toString(), privacy);
            Log.i(TAG, note.toString());
        }
    }

    private static void saveStatus(Context c, String status, String privacy) {
        UltraPrefs.prefs(c).edit()
                .putString("root_status", status)
                .putString("privacy_status", privacy)
                .putLong("root_time", System.currentTimeMillis())
                .apply();
    }

    static String status(Context c) {
        return UltraPrefs.prefs(c).getString("root_status", "尚未应用");
    }

    static String privacyStatus(Context c) {
        return UltraPrefs.prefs(c).getString("privacy_status", "尚未执行");
    }

    private static String firstLine(String s) {
        int n = s.indexOf('\n');
        String line = n < 0 ? s : s.substring(0, n);
        return line.length() > 120 ? line.substring(0, 120) + "…" : line;
    }

    private static String buildScript(Context c) {
        StringBuilder s = new StringBuilder();
        s.append("set +e\n");
        int hz = UltraPrefs.forcedHz(c);
        if (UltraPrefs.forceFps(c)) {
            // Put the panel in its fastest mode and keep Android's own peak floor at the target.
            s.append("settings put system peak_refresh_rate ").append(hz).append(".0\n");
            s.append("settings put system min_refresh_rate ").append(hz).append(".0\n");
        }
        // Allow the in-app edge gesture shield overlay without a manual Settings trip.
        s.append("appops set dev.idroid.panel SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1\n");

        // Animation scale never touched iOS smoothness; restore once if an old build changed it.
        if (UltraPrefs.prefs(c).getBoolean("anim_changed_by_ultra", false)) {
            s.append("settings put global window_animation_scale 1.0\n");
            s.append("settings put global transition_animation_scale 1.0\n");
            s.append("settings put global animator_duration_scale 1.0\n");
        }

        if (UltraPrefs.rootBoost(c)) {
            String p = UltraPrefs.perfProfile(c);
            s.append("GOV_BAK=/data/local/tmp/idroid_ultra_governors.bak\n");
            s.append("MIN_BAK=/data/local/tmp/idroid_ultra_minfreq.bak\n");
            s.append("if [ ! -s \"$MIN_BAK\" ]; then : > \"$MIN_BAK\"; ")
                    .append("for f in /sys/devices/system/cpu/cpufreq/policy*/scaling_min_freq ")
                    .append("/sys/class/kgsl/kgsl-3d0/devfreq/min_freq /sys/class/devfreq/*/min_freq; do ")
                    .append("[ -f \"$f\" ] && echo \"$f $(cat \"$f\" 2>/dev/null)\" >> \"$MIN_BAK\"; done; fi\n");
            s.append("floor_cpu() { for f in /sys/devices/system/cpu/cpufreq/policy*/scaling_min_freq; do ")
                    .append("[ -f \"$f\" ] || continue; m=$(cat \"${f%scaling_min_freq}scaling_max_freq\" 2>/dev/null); ")
                    .append("[ -n \"$m\" ] && echo \"$m\" > \"$f\" 2>/dev/null; done; }\n");
            s.append("floor_gpu() { for f in /sys/class/kgsl/kgsl-3d0/devfreq/min_freq /sys/class/devfreq/*/min_freq; do ")
                    .append("[ -f \"$f\" ] || continue; m=$(cat \"${f%min_freq}max_freq\" 2>/dev/null); ")
                    .append("[ -n \"$m\" ] && echo \"$m\" > \"$f\" 2>/dev/null; done; }\n");
            s.append("unfloor() { while read f m; do [ -n \"$f\" ] && [ -n \"$m\" ] && echo \"$m\" > \"$f\" 2>/dev/null; done < \"$MIN_BAK\" 2>/dev/null; }\n");
            s.append("if [ ! -s \"$GOV_BAK\" ]; then : > \"$GOV_BAK\"; ")
                    .append("for f in /sys/devices/system/cpu/cpufreq/policy*/scaling_governor ")
                    .append("/sys/class/kgsl/kgsl-3d0/devfreq/governor /sys/class/devfreq/*/governor; do ")
                    .append("[ -f \"$f\" ] && echo \"$f $(cat \"$f\" 2>/dev/null)\" >> \"$GOV_BAK\"; done; fi\n");
            s.append("set_cpu() { for f in /sys/devices/system/cpu/cpufreq/policy*/scaling_governor; do ")
                    .append("[ -f \"$f\" ] || continue; for g in \"$@\"; do ")
                    .append("if grep -qw \"$g\" \"${f%scaling_governor}available_governors\" 2>/dev/null; then echo \"$g\" > \"$f\" 2>/dev/null; break; fi; ")
                    .append("done; done; }\n");
            s.append("set_gpu() { for f in /sys/class/kgsl/kgsl-3d0/devfreq/governor /sys/class/devfreq/*/governor; do ")
                    .append("[ -f \"$f\" ] || continue; for g in \"$@\"; do ")
                    .append("if grep -qw \"$g\" \"${f%governor}available_governors\" 2>/dev/null; then echo \"$g\" > \"$f\" 2>/dev/null; break; fi; ")
                    .append("done; done; }\n");
            if (UltraPrefs.PERF_EXTREME.equals(p)) {
                s.append("set_cpu performance schedutil walt\n");
                s.append("set_gpu performance msm-adreno-tz simple_ondemand\n");
                s.append("floor_cpu\nfloor_gpu\n");
                s.append("echo 1 > /proc/sys/kernel/sched_boost 2>/dev/null\n");
                s.append("echo 1024 > /proc/sys/kernel/sched_util_clamp_min 2>/dev/null\n");
                s.append("echo 0 > /proc/sys/kernel/sched_energy_aware 2>/dev/null\n");
            } else if (UltraPrefs.PERF_BALANCED.equals(p)) {
                s.append("set_cpu schedutil walt sched_pixel\n");
                s.append("set_gpu msm-adreno-tz simple_ondemand performance\n");
                s.append("unfloor\n");
                s.append("echo 0 > /proc/sys/kernel/sched_boost 2>/dev/null\n");
                s.append("echo 1 > /proc/sys/kernel/sched_energy_aware 2>/dev/null\n");
            } else if (UltraPrefs.PERF_POWER.equals(p)) {
                s.append("set_cpu powersave conservative schedutil\n");
                s.append("set_gpu powersave simple_ondemand msm-adreno-tz\n");
                s.append("unfloor\n");
            } else {
                s.append("while read f g; do [ -n \"$f\" ] && [ -n \"$g\" ] && echo \"$g\" > \"$f\" 2>/dev/null; done < \"$GOV_BAK\" 2>/dev/null\n");
                s.append("unfloor\n");
            }
        }
        if (UltraPrefs.processPriority(c)) {
            s.append("for pid in $(pidof dev.idroid.panel 2>/dev/null); do ")
                    .append("renice -n -8 -p \"$pid\" >/dev/null 2>&1; ")
                    .append("echo -1000 > \"/proc/$pid/oom_score_adj\" 2>/dev/null; done\n");
        }
        s.append("echo ULTRA_ROOT_OK\n");
        return s.toString();
    }

    /**
     * HyperOS 4 ignores AOSP's DeviceConfig privacy flags, so hide the indicator with three
     * independent layers: the embedded LSPosed module (MIUI + AOSP SystemUI hooks), the RRO
     * config override, and the AOSP DeviceConfig flags. The Xposed module reads the global
     * setting idroid_privacy_hide, so toggling takes effect without another reboot.
     */
    static String syncPrivacyOverlay(Context c) {
        if (!RootShell.available()) return "没有 root，无法修改隐私指示器开关";
        SharedPreferences p = UltraPrefs.prefs(c);
        boolean want = UltraPrefs.hidePrivacyDot(c);
        if (!want) {
            boolean wasOn = p.getBoolean("privacy_rro_wanted", false)
                    || p.getBoolean("privacy_rro_installed", false)
                    || p.getBoolean("privacy_lsp_done", false);
            RootShell.run("settings put global idroid_privacy_hide 0 >/dev/null 2>&1; "
                    + "cmd device_config put privacy camera_mic_icons_enabled true >/dev/null 2>&1; "
                    + "cmd device_config put privacy media_projection_indicators_enabled true >/dev/null 2>&1; "
                    + "cmd overlay disable --user 0 dev.idroid.ultra.privacy >/dev/null 2>&1; "
                    + (wasOn ? "pkill -f com.android.systemui 2>/dev/null; " : "")
                    + "true", 7000);
            p.edit().putBoolean("privacy_rro_wanted", false).apply();
            return "隐私绿点已恢复显示";
        }

        StringBuilder out = new StringBuilder();
        // 1. Global switch read by the embedded Xposed module + AOSP DeviceConfig fallback.
        RootShell.run("settings put global idroid_privacy_hide 1 >/dev/null 2>&1; "
                + "cmd device_config put privacy camera_mic_icons_enabled false >/dev/null 2>&1; "
                + "cmd device_config put privacy location_indicators_enabled false >/dev/null 2>&1; "
                + "cmd device_config put privacy media_projection_indicators_enabled false >/dev/null 2>&1", 6000);

        // 2. RRO override for config_enablePrivacyDot/config_enablePrivacyChipAnimation.
        boolean was = p.getBoolean("privacy_rro_wanted", false);
        File outApk = new File(c.getCacheDir(), "idroid-ultra-privacy-rro.apk");
        boolean rro = false;
        try (InputStream in = c.getAssets().open("ultra/privacy-overlay.apk");
             OutputStream os = new FileOutputStream(outApk)) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) os.write(b, 0, n);
            StringBuilder s = new StringBuilder();
            s.append("pm install -r -d --user 0 ").append(RootShell.q(outApk.getPath()))
                    .append(" >/dev/null 2>&1 || pm install -r ").append(RootShell.q(outApk.getPath())).append(" >/dev/null 2>&1\n");
            s.append("cmd overlay enable --user 0 dev.idroid.ultra.privacy >/dev/null 2>&1\n");
            s.append("cmd overlay list --user 0 2>/dev/null | grep 'dev.idroid.ultra.privacy'\n");
            RootShell.Result r = RootShell.run(s.toString(), 15000);
            rro = r.out.contains("dev.idroid.ultra.privacy");
            if (rro) out.append("RRO 已启用");
        } catch (Exception e) {
            out.append("RRO 资源缺失(").append(e.getMessage()).append(")");
        }

        // 3. Embedded classic Xposed module, auto-added to LSPosed/Vector scope SystemUI.
        if (p.getBoolean("privacy_lsp_done", false)) {
            out.append(" · LSPosed 模块已启用");
        } else {
            String lsp = "NO_LSPOSED";
            try { lsp = LsposedPrivacy.enable(c); } catch (Throwable e) { lsp = "LSPOSED_ERR:" + e.getMessage(); Log.w(TAG, "LSPosed", e); }
            if (lsp.startsWith("LSPOSED_ENABLED")) {
                out.append(" · LSPosed 模块已启用并重启 SystemUI");
                p.edit().putBoolean("privacy_lsp_done", true).apply();
            } else if (lsp.startsWith("LSPOSED_LIST")) out.append(" · 已写入 LSPosed modules.list（需重启手机加载）");
            else if (lsp.startsWith("LSPOSED_DB")) out.append(" · LSPosed 数据库不兼容，已写 modules.list（请在 LSPosed 里勾选本应用并重启）");
            else if (lsp.startsWith("NO_LSPOSED")) out.append(" · 未检测到 LSPosed（RRO/DeviceConfig 已启用；启用 LSPosed 后模块自动生效）");
            else out.append(" · ").append(lsp);
        }

        // 4. Restart SystemUI once if the RRO was newly enabled or LSPosed isn't handling it.
        if (rro && !was) RootShell.run("pkill -f com.android.systemui 2>/dev/null; true", 3000);
        p.edit().putBoolean("privacy_rro_wanted", rro).putBoolean("privacy_rro_installed", rro).apply();
        String result = out.toString();
        if (result.isEmpty()) result = "隐私指示器隐藏未生效";
        else result = "隐私指示器已隐藏（" + result + "）";
        return result;
    }

    /** Grant overlay permission through root so the edge shield can attach immediately. */
    static boolean grantOverlayPermission() {
        if (!RootShell.available()) return false;
        RootShell.Result r = RootShell.run("appops set dev.idroid.panel SYSTEM_ALERT_WINDOW allow; echo OK", 4000);
        return r.out.contains("OK");
    }
}