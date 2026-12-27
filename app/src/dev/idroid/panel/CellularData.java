package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/* JADX INFO: loaded from: /tmp/ff120x/classes.dex */
final class CellularData {
    private static final String GUEST_FILE = "private/var/idroid/cellular-state";
    static final String KEY = "cellular_data_on";
    private static boolean firstSync = true;

    private CellularData() {
    }

    static boolean enabled(Context context) {
        SharedPreferences sharedPreferencesPrefs = UltraPrefs.prefs(context);
        if (sharedPreferencesPrefs.contains(KEY)) {
            return sharedPreferencesPrefs.getBoolean(KEY, true);
        }
        return true;
    }

    private static File file(Context context) {
        return new File(new File(Kernel.home(context), "root"), GUEST_FILE);
    }

    static void set(Context context, boolean z) {
        UltraPrefs.prefs(context).edit().putBoolean(KEY, z).apply();
        writeGuest(context, z);
        applyAndroid(context, z);
    }

    static void writeGuest(Context context, boolean z) {
        try {
            File file = file(context);
            File parentFile = file.getParentFile();
            if (parentFile != null && !parentFile.exists()) {
                parentFile.mkdirs();
            }
            FileOutputStream fileOutputStream = new FileOutputStream(file);
            try {
                fileOutputStream.write((z ? "1\n" : "0\n").getBytes(StandardCharsets.UTF_8));
                fileOutputStream.close();
                file.setReadable(true, false);
                file.setWritable(true, false);
            } catch (Throwable th) {
                try {
                    fileOutputStream.close();
                } catch (Throwable th2) {
                    th.addSuppressed(th2);
                }
                throw th;
            }
        } catch (Throwable th3) {
        }
    }

    static void applyAndroid(Context context, final boolean z) {
        Thread thread = new Thread(new Runnable() { // from class: dev.idroid.panel.CellularData.0
            @Override // java.lang.Runnable
            public final void run() {
                CellularData.lambda$applyAndroid$0(z);
            }
        }, "ultra-cellular");
        thread.setDaemon(true);
        thread.start();
    }

    static /* synthetic */ void lambda$applyAndroid$0(boolean z) {
        try {
            if (RootShell.available()) {
                String str = "enable";
                StringBuilder sbAppend = new StringBuilder().append("svc data ").append(z ? "enable" : "disable").append(" >/dev/null 2>&1; cmd phone data ");
                if (!z) {
                    str = "disable";
                }
                RootShell.run(sbAppend.append(str).append(" >/dev/null 2>&1; true").toString(), 4000);
            }
        } catch (Throwable th) {
        }
    }

    static void syncFromGuest(Context context) {
        boolean zEnabled;
        try {
            File file = file(context);
            if (!file.isFile()) {
                zEnabled = enabled(context);
                writeGuest(context, zEnabled);
            } else {
                String strTrim = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
                if (strTrim.isEmpty()) {
                    return;
                } else {
                    zEnabled = !"0".equals(strTrim);
                }
            }
            boolean zEnabled2 = enabled(context);
            boolean z = firstSync;
            firstSync = false;
            if (z || zEnabled != zEnabled2) {
                if (zEnabled != zEnabled2) {
                    UltraPrefs.prefs(context).edit().putBoolean(KEY, zEnabled).apply();
                }
                applyAndroid(context, zEnabled);
            }
        } catch (Throwable th) {
        }
    }
}
