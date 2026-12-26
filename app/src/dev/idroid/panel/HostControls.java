package dev.idroid.panel;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.provider.Settings;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/* JADX INFO: loaded from: /tmp/ff120x/classes.dex */
final class HostControls {
    private static final String BT = "bluetooth-state";
    private static final String WIFI = "wifi-state";
    private static Context brightnessCtx;
    private static volatile boolean brightnessWorker;
    private static long btSettleUntil;
    private static long lastBrightnessAt;
    private static volatile boolean watcherStarted;
    private static long wifiSettleUntil;
    private static int knownWifi = -1;
    private static int knownBt = -1;
    private static boolean firstSync = true;
    private static int lastBrightness = -1;
    private static volatile int pendingBrightness = -1;

    private HostControls() {
    }

    static synchronized void start(Context context) {
        if (watcherStarted) {
            return;
        }
        watcherStarted = true;
        final Context applicationContext = context.getApplicationContext();
        HandlerThread handlerThread = new HandlerThread("ultra-host-controls");
        handlerThread.setDaemon(true);
        handlerThread.start();
        final Handler handler = new Handler(handlerThread.getLooper());
        handler.post(new Runnable() { // from class: dev.idroid.panel.HostControls.1
            @Override // java.lang.Runnable
            public void run() {
                try {
                    CellularData.syncFromGuest(applicationContext);
                    HostControls.sync(applicationContext);
                } catch (Throwable th) {
                }
                handler.postDelayed(this, 1000L);
            }
        });
    }

    private static File dir(Context context) {
        return new File(Kernel.home(context), "root/private/var/idroid");
    }

    private static void writeState(File file, boolean z) {
        try {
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

    private static boolean readState(File file, boolean z) {
        if (!file.isFile()) {
            return z;
        }
        try {
            String strTrim = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
            return strTrim.isEmpty() ? z : !"0".equals(strTrim);
        } catch (Throwable th) {
            return z;
        }
    }

    private static boolean hostWifi(Context context) {
        try {
            WifiManager wifiManager = (WifiManager) context.getApplicationContext().getSystemService(WifiManager.class);
            return wifiManager != null && wifiManager.isWifiEnabled();
        } catch (Throwable th) {
            return false;
        }
    }

    private static Boolean hostBt(Context context) {
        try {
            BluetoothManager bluetoothManager = (BluetoothManager) context.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = bluetoothManager != null ? bluetoothManager.getAdapter() : BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                return Boolean.valueOf(adapter.isEnabled());
            }
            return null;
        } catch (Throwable th) {
            return null;
        }
    }

    private static void root(String str, int i) {
        if (RootShell.available()) {
            try {
                RootShell.run(str, i);
            } catch (Throwable th) {
            }
        }
    }

    private static void applyWifi(final boolean z) {
        Thread thread = new Thread(new Runnable() { // from class: dev.idroid.panel.HostControls.2
            @Override // java.lang.Runnable
            public final void run() {
                HostControls.lambda$applyWifi$0(z);
            }
        }, "ultra-wifi");
        thread.setDaemon(true);
        thread.start();
    }

    static /* synthetic */ void lambda$applyWifi$0(boolean z) {
        root("svc wifi " + (z ? "enable" : "disable") + " >/dev/null 2>&1; cmd wifi set-wifi-enabled " + (z ? "enabled" : "disabled") + " >/dev/null 2>&1; true", 4000);
    }

    private static void applyBt(final boolean z) {
        Thread thread = new Thread(new Runnable() { // from class: dev.idroid.panel.HostControls.3
            @Override // java.lang.Runnable
            public final void run() {
                HostControls.lambda$applyBt$1(z);
            }
        }, "ultra-bt");
        thread.setDaemon(true);
        thread.start();
    }

    static /* synthetic */ void lambda$applyBt$1(boolean z) {
        root("svc bluetooth " + (z ? "enable" : "disable") + " >/dev/null 2>&1; cmd bluetooth_manager " + (z ? "enable" : "disable") + " >/dev/null 2>&1; true", 4000);
    }

    static synchronized void sync(Context context) {
        if (context == null) {
            return;
        }
        try {
            Device deviceCurrent = Device.current(context);
            if (deviceCurrent != null && deviceCurrent.ios()) {
                File fileDir = dir(context);
                long jElapsedRealtime = SystemClock.elapsedRealtime();
                File file = new File(fileDir, WIFI);
                File file2 = new File(fileDir, BT);
                boolean zHostWifi = hostWifi(context);
                boolean z = true;
                if (firstSync) {
                    firstSync = false;
                    knownWifi = zHostWifi ? 1 : 0;
                    writeState(file, knownWifi != 0);
                    Boolean boolHostBt = hostBt(context);
                    if (boolHostBt != null) {
                        knownBt = boolHostBt.booleanValue() ? 1 : 0;
                        if (knownBt == 0) {
                            z = false;
                        }
                        writeState(file2, z);
                    }
                    return;
                }
                if (knownWifi < 0) {
                    knownWifi = zHostWifi ? 1 : 0;
                }
                if (!file.isFile()) {
                    writeState(file, knownWifi != 0);
                } else {
                    int i = readState(file, knownWifi != 0) ? 1 : 0;
                    if (i != knownWifi) {
                        knownWifi = i;
                        // The guest's Wi-Fi off is not applied: host Wi-Fi is what iOS's APNs
                        // push goes through (with it off, no iOS notifications arrive).
                        if (i != 0) applyWifi(true);
                        wifiSettleUntil = jElapsedRealtime + 3000;
                    } else if (jElapsedRealtime >= wifiSettleUntil) {
                        if ((zHostWifi ? 1 : 0) != knownWifi) {
                            knownWifi = zHostWifi ? 1 : 0;
                            writeState(file, knownWifi != 0);
                        }
                    }
                }
                Boolean boolHostBt2 = hostBt(context);
                if (knownBt < 0) {
                    knownBt = (boolHostBt2 == null || boolHostBt2.booleanValue()) ? 1 : 0;
                }
                if (!file2.isFile()) {
                    if (knownBt == 0) {
                        z = false;
                    }
                    writeState(file2, z);
                } else {
                    int i2 = readState(file2, knownBt != 0) ? 1 : 0;
                    if (i2 != knownBt) {
                        knownBt = i2;
                        if (i2 == 0) {
                            z = false;
                        }
                        applyBt(z);
                        btSettleUntil = jElapsedRealtime + 3000;
                    } else if (boolHostBt2 != null && jElapsedRealtime >= btSettleUntil) {
                        if ((boolHostBt2.booleanValue() ? 1 : 0) != knownBt) {
                            knownBt = boolHostBt2.booleanValue() ? 1 : 0;
                            if (knownBt == 0) {
                                z = false;
                            }
                            writeState(file2, z);
                        }
                    }
                }
            }
        } catch (Throwable th) {
        }
    }

    private static void writeBrightness(Context context, int i) {
        int i2;
        boolean zOk;
        try {
            i2 = Settings.System.getInt(context.getContentResolver(), "screen_brightness_max", 255);
        } catch (Throwable th) {
            i2 = 255;
        }
        if (i2 <= 0) {
            i2 = 255;
        }
        try {
            int iMax = Math.max(1, Math.round((i * i2) / 100.0f));
            if (!RootShell.available()) {
                zOk = false;
            } else {
                zOk = RootShell.run("settings put system screen_brightness_mode 0; settings put system screen_brightness " + iMax, 3000).ok();
            }
            if (!zOk && Settings.System.canWrite(context)) {
                Settings.System.putInt(context.getContentResolver(), "screen_brightness_mode", 0);
                Settings.System.putInt(context.getContentResolver(), "screen_brightness", Math.min(255, iMax));
            }
        } catch (Throwable th2) {
        }
    }

    static synchronized void applyBrightness(Context context, int i) {
        if (context == null || i < 0) {
            return;
        }
        brightnessCtx = context.getApplicationContext();
        pendingBrightness = Math.max(0, Math.min(100, i));
        if (brightnessWorker) {
            return;
        }
        brightnessWorker = true;
        Thread thread = new Thread(new Runnable() { // from class: dev.idroid.panel.HostControls.0
            @Override // java.lang.Runnable
            public final void run() {
                HostControls.lambda$applyBrightness$2();
            }
        }, "ultra-host-brightness");
        thread.setDaemon(true);
        thread.start();
    }

    /* JADX WARN: Bottom block not found for handler: all -> 0x0045 */
    /*
        Code decompiled incorrectly, please refer to instructions dump.
        To view partially-correct add '--show-bad-code' argument
    */
    static /* synthetic */ void lambda$applyBrightness$2() {
        while (true) {
            int pending;
            Context ctx;
            synchronized (HostControls.class) {
                pending = pendingBrightness;
                pendingBrightness = -1;
                ctx = brightnessCtx;
            }
            if (pending < 0 || ctx == null) break;
            try {
                writeBrightness(ctx, pending);
                Thread.sleep(160L);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable th) {
                break;
            }
        }
        boolean again = false;
        Context c = null;
        int p = -1;
        synchronized (HostControls.class) {
            brightnessWorker = false;
            if (pendingBrightness >= 0 && brightnessCtx != null) {
                c = brightnessCtx;
                p = pendingBrightness;
                pendingBrightness = -1;
                again = true;
            }
        }
        if (again) applyBrightness(c, p);
    }
}
