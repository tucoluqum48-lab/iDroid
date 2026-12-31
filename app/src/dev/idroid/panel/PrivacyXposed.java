// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.app.AndroidAppHelper;
import android.content.ContentResolver;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.RemoteViews;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Classic Xposed/LSPosed module embedded in the Ultra APK. Loaded by LSPosed into
 * com.android.systemui, it removes HyperOS/MIUI privacy indicators (camera, microphone,
 * location, screen projection) from both the status bar prompt and Control Center.
 */
public class PrivacyXposed implements IXposedHookLoadPackage {
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String MIUI_PRIVACY =
            "com.android.systemui.statusbar.privacy.MiuiPrivacyControllerImpl";
    private static final String MIUI_FLARES =
            "com.android.systemui.statusbar.privacy.MiuiPrivacyFlaresDotController";
    private static volatile long sLastCheck;
    private static volatile boolean sHide = true;

    private static boolean hideActive() {
        long now = SystemClock.uptimeMillis();
        if (now - sLastCheck < 1500) return sHide;
        sLastCheck = now;
        try {
            ContentResolver cr = AndroidAppHelper.currentApplication().getContentResolver();
            sHide = Settings.Global.getInt(cr, "idroid_privacy_hide", 1) != 0;
        } catch (Throwable ignored) {
            sHide = true;
        }
        return sHide;
    }

    private static final String[] AOSP_PREFIXES = {
            "com.android.systemui.privacy.",
            "com.android.systemui.statusbar.privacy.",
            "com.android.systemui.statusbar.phone.privacy."
    };

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!SYSTEM_UI.equals(lp.packageName)) return;
        XposedBridge.log("iDroidUltraPrivacy: hooking SystemUI");
        ClassLoader cl = lp.classLoader;

        hook(lp, MIUI_PRIVACY, "onPrivacyItemsChanged", new Class[]{List.class}, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!hideActive()) return;
                if (param.args[0] instanceof List) param.args[0] = filterList((List<?>) param.args[0]);
            }
        });
        hook(lp, MIUI_PRIVACY, "setStatus",
                new Class[]{int.class, String.class, Bundle.class}, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!hideActive()) return;
                String action = param.args[1] instanceof String ? (String) param.args[1] : "";
                if (!"action_update_prompt".equals(action)
                        && !"action_control_center_update_prompt".equals(action)) return;
                if (!(param.args[2] instanceof Bundle)) return;
                Bundle src = (Bundle) param.args[2];
                Bundle copy = new Bundle(src);
                int[] types = src.getIntArray("key_prompt_type");
                if (types != null) copy.putIntArray("key_prompt_type", zero(types));
                param.args[2] = copy;
                // All four prompt kinds are hidden -> clear the prompt view as well.
                param.args[0] = Integer.valueOf(0);
            }
        });
        hook(lp, MIUI_FLARES, "updateLastMiuiPromptInfo",
                new Class[]{RemoteViews.class, int[].class}, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!hideActive()) return;
                param.args[1] = new int[4];
            }
        });

        for (String prefix : AOSP_PREFIXES) {
            hook(lp, prefix + "PrivacyConfig", "isLocationEnabled",
                    new Class[]{}, boolHook(false));
            hook(lp, prefix + "PrivacyConfig", "isMicCameraEnabled",
                    new Class[]{}, boolHook(false));
            hook(lp, prefix + "PrivacyConfig", "isMediaProjectionEnabled",
                    new Class[]{}, boolHook(false));
            hook(lp, prefix + "PrivacyItemController", "processNewList",
                    new Class[]{List.class}, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!hideActive()) return;
                    Object r = param.getResult();
                    if (r instanceof List) param.setResult(filterList((List<?>) r));
                }
            });
            hook(lp, prefix + "PrivacyItemController", "updatePrivacyList",
                    new Class[]{}, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!hideActive()) return;
                    filterControllerList(param.thisObject);
                }
            });
        }
    }

    private static XC_MethodHook boolHook(final boolean value) {
        return new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!hideActive()) return;
                param.setResult(Boolean.valueOf(value));
            }
        };
    }

    private static void hook(XC_LoadPackage.LoadPackageParam lp, String cls, String method,
                             Class<?>[] params, XC_MethodHook cb) {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(cls, lp.classLoader);
            if (c == null) return;
            Method m = null;
            for (Class<?> cur = c; cur != null && m == null; cur = cur.getSuperclass()) {
                try { m = cur.getDeclaredMethod(method, params); }
                catch (NoSuchMethodException ignored) { }
            }
            if (m == null) return;
            XposedBridge.hookMethod(m, cb);
            XposedBridge.log("iDroidUltraPrivacy: hooked " + cls + "." + method);
        } catch (Throwable t) {
            XposedBridge.log("iDroidUltraPrivacy: skip " + cls + "." + method + ": " + t);
        }
    }

    private static int[] zero(int[] src) {
        int[] out = src == null ? new int[4] : src.clone();
        for (int i = 0; i < out.length; i++) out[i] = 0;
        return out;
    }

    private static List<Object> filterList(List<?> list) {
        List<Object> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item == null) continue;
            try {
                Field f = field(item.getClass(), "privacyType");
                Object type = f == null ? null : f.get(item);
                // Every privacy type is hidden.
                if (type != null) continue;
            } catch (Throwable ignored) { }
            out.add(item);
        }
        return out;
    }

    private static void filterControllerList(Object controller) {
        if (controller == null) return;
        try {
            Field f = field(controller.getClass(), "privacyList");
            if (f == null) return;
            Object cur = f.get(controller);
            if (cur instanceof List) {
                List<Object> filtered = filterList((List<?>) cur);
                if (filtered.size() != ((List<?>) cur).size()) f.set(controller, filtered);
            }
        } catch (Throwable ignored) { }
    }

    private static Field field(Class<?> c, String name) {
        for (Class<?> cur = c; cur != null; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) { }
        }
        return null;
    }
}
