package dev.idroid.panel;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Telephony;
import android.telephony.PhoneStateListener;
import android.telephony.SmsMessage;
import android.telephony.TelephonyManager;
import android.widget.Toast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Host SIM communication bridge v2: iOS guest writes sms-request (ChatKit hook), we send it
 * with the host SIM; incoming SMS / ringing calls are mirrored into the guest as files that
 * libidroid_phone turns into native iOS banners; carrier name is published for CoreTelephony.
 */
final class CommBridge {
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static Handler main;

    private CommBridge() { }

    static void start(Context context) {
        final Context app = context.getApplicationContext();
        if (!STARTED.compareAndSet(false, true)) return;
        main = new Handler(Looper.getMainLooper());
        Thread t = new Thread(() -> loop(app), "idroid-comm-bridge");
        t.setDaemon(true);
        t.start();
        main.post(() -> watchCalls(app));
        registerSms(app);
    }

    private static File dir(Context app) {
        Device d = Device.current(app);
        if (d == null || !d.ios()) return null;
        return new File(d.home(app), "root/private/var/idroid");
    }

    private static void write(File f, String s) {
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            Files.write(f.toPath(), s.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) { }
    }

    private static void loop(Context app) {
        long lastCarrier = 0;
        while (true) {
            try {
                File dir = dir(app);
                if (dir != null) {
                    File req = new File(dir, "sms-request");
                    if (req.isFile()) {
                        String all = new String(Files.readAllBytes(req.toPath()), StandardCharsets.UTF_8);
                        req.delete();
                        int nl = all.indexOf('\n');
                        if (nl > 0) {
                            String dests = all.substring(0, nl).trim();
                            String body = all.substring(nl + 1).trim();
                            String dest = dests.split(",")[0].trim();
                            String result = TelecomBridge.sendSms(app, dest, body);
                            main.post(() -> Toast.makeText(app, result, Toast.LENGTH_SHORT).show());
                        }
                    }
                    long now = System.currentTimeMillis();
                    if (now - lastCarrier > 20000) {
                        lastCarrier = now;
                        publishCarrier(app, dir);
                    }
                }
                Thread.sleep(300);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                try { Thread.sleep(1000); } catch (InterruptedException ie) { return; }
            }
        }
    }

    private static void publishCarrier(Context app, File dir) {
        if (!TelecomBridge.hasPermission(app, Manifest.permission.READ_PHONE_STATE)) return;
        try {
            TelephonyManager tm = app.getSystemService(TelephonyManager.class);
            if (tm == null) return;
            String op = tm.getNetworkOperatorName();
            if (op == null || op.isEmpty()) op = tm.getSimOperatorName();
            if (op == null || op.isEmpty()) return;
            write(new File(dir, "carrier-info"), op + "\n");
        } catch (Throwable ignored) { }
    }

    @SuppressWarnings("deprecation")
    private static void watchCalls(Context app) {
        try {
            TelephonyManager tm = app.getSystemService(TelephonyManager.class);
            if (tm == null) return;
            tm.listen(new PhoneStateListener() {
                @Override
                public void onCallStateChanged(int state, String incomingNumber) {
                    File dir = dir(app);
                    if (dir == null) return;
                    File f = new File(dir, "call-incoming");
                    if (state == TelephonyManager.CALL_STATE_RINGING) {
                        String num = incomingNumber == null || incomingNumber.isEmpty()
                                ? "unknown number" : incomingNumber;
                        write(f, num + "\n");
                    } else if (state == TelephonyManager.CALL_STATE_IDLE) {
                        f.delete();
                    }
                }
            }, PhoneStateListener.LISTEN_CALL_STATE);
        } catch (Throwable ignored) { }
    }

    private static void registerSms(Context app) {
        try {
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    try {
                        SmsMessage[] msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent);
                        if (msgs == null || msgs.length == 0) return;
                        StringBuilder body = new StringBuilder();
                        String addr = msgs[0].getOriginatingAddress();
                        for (SmsMessage m : msgs) if (m != null && m.getMessageBody() != null) body.append(m.getMessageBody());
                        File dir = dir(app);
                        if (dir == null) return;
                        write(new File(dir, "sms-incoming"),
                                (addr == null ? "unknown" : addr) + "\n" + body + "\n");
                    } catch (Throwable ignored) { }
                }
            };
            IntentFilter f = new IntentFilter(Telephony.Sms.Intents.SMS_RECEIVED_ACTION);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            else app.registerReceiver(r, f);
        } catch (Throwable ignored) { }
    }
}