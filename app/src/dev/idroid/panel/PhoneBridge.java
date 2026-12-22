package dev.idroid.panel;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Receives dial requests written by libidroid_phone.dylib inside the iOS guest (Phone app /
 * SpringBoard) and places the real call with the host Android SIM. No baseband is emulated;
 * this makes the iOS dialer itself usable.
 */
final class PhoneBridge {
    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static volatile String lastStatus = "尚未收到 iOS 拨号请求";
    private static volatile long lastAt;
    private static Handler main;

    private PhoneBridge() { }

    static void start(Context context) {
        final Context app = context.getApplicationContext();
        if (!started.compareAndSet(false, true)) return;
        main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Device d = Device.current(app);
                    if (d != null && d.ios()) {
                        File req = new File(d.home(app), "root/private/var/idroid/phone-request");
                        if (req.isFile()) {
                            String num = new String(Files.readAllBytes(req.toPath()), StandardCharsets.UTF_8).trim();
                            req.delete();
                            if (isDialable(num)) dispatch(app, num);
                        }
                    }
                    Thread.sleep(350);
                } catch (Throwable e) {
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) { break; }
                }
            }
        }, "idroid-phone-bridge");
        t.setDaemon(true);
        t.start();
    }

    private static boolean isDialable(String s) {
        if (s == null || s.length() < 2 || s.length() > 48) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isDigit(c) || c == '+' || c == '*' || c == '#' || c == ',' || c == ';')) return false;
        }
        return true;
    }

    private static void dispatch(Context app, String num) {
        lastAt = System.currentTimeMillis();
        boolean canCall = app.checkSelfPermission(android.Manifest.permission.CALL_PHONE)
                == PackageManager.PERMISSION_GRANTED;
        Intent intent;
        if (canCall) {
            intent = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(num)));
            lastStatus = "已从 iOS 拨号发出：" + num + "（安卓 SIM 直拨）";
        } else {
            intent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(num)));
            lastStatus = "已拦截 iOS 拨号：" + num + "（未授权 CALL_PHONE，已打开安卓拨号盘）";
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            app.startActivity(intent);
        } catch (Throwable e) {
            try {
                Intent dial = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(num)));
                dial.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(dial);
                lastStatus = "已打开安卓拨号盘：" + num;
            } catch (Throwable e2) {
                lastStatus = "拨号失败：" + e2.getMessage();
            }
        }
        if (main != null) main.post(() -> Toast.makeText(app, lastStatus, Toast.LENGTH_SHORT).show());
    }

    static String status(Context c) {
        boolean perm = TelecomBridge.hasPermission(c, android.Manifest.permission.CALL_PHONE);
        String s = lastStatus;
        if (lastAt > 0) {
            s += " · " + new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                    .format(new java.util.Date(lastAt));
        }
        return s + (perm ? "" : " · 提示：授予「拨打电话」权限后可直接呼叫");
    }
}