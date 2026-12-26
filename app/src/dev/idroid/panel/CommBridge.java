package dev.idroid.panel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.FileObserver;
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
import java.nio.file.OpenOption;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;

/* JADX INFO: loaded from: /tmp/ff120x/classes.dex */
final class CommBridge {
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static volatile String lastCarrier;
    private static volatile long lastSmsAt;
    private static Handler main;

    private CommBridge() {
    }

    static void start(Context context) {
        final Context applicationContext = context.getApplicationContext();
        if (STARTED.compareAndSet(false, true)) {
            main = new Handler(Looper.getMainLooper());
            Thread thread = new Thread(new Runnable() { // from class: dev.idroid.panel.CommBridge.4
                @Override // java.lang.Runnable
                public final void run() {
                    CommBridge.loop(applicationContext);
                }
            }, "idroid-comm-bridge");
            thread.setDaemon(true);
            thread.start();
            main.post(new Runnable() { // from class: dev.idroid.panel.CommBridge.5
                @Override // java.lang.Runnable
                public final void run() {
                    CommBridge.lambda$start$1(applicationContext);
                }
            });
            registerSms(applicationContext);
        }
    }

    static /* synthetic */ void lambda$start$1(Context context) {
        File fileDir = dir(context);
        if (fileDir != null) {
            new File(fileDir, "call-incoming").delete();
        }
        watchCalls(context);
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static File dir(Context context) {
        Device deviceCurrent = Device.current(context);
        if (deviceCurrent == null || !deviceCurrent.ios()) {
            return null;
        }
        return new File(deviceCurrent.home(context), "root/private/var/idroid");
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void write(File file, String str) {
        try {
            File parentFile = file.getParentFile();
            if (parentFile != null && !parentFile.exists()) {
                parentFile.mkdirs();
            }
            File file2 = new File(parentFile, file.getName() + ".tmp");
            Files.write(file2.toPath(), str.getBytes(StandardCharsets.UTF_8), new OpenOption[0]);
            try {
                Files.move(file2.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable th) {
                Files.move(file2.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable th2) {
        }
    }

    static long lastSmsAt() {
        return lastSmsAt;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void loop(final Context context) {
        final Object obj = new Object();
        long j = 0;
        String path = null;
        FileObserver fileObserver = null;
        while (true) {
            try {
                File fileDir = dir(context);
                if (fileDir != null) {
                    if (!fileDir.getPath().equals(path)) {
                        if (fileObserver != null) {
                            try {
                                fileObserver.stopWatching();
                            } catch (Throwable th) {
                            }
                            fileObserver = null;
                        }
                        path = fileDir.getPath();
                        if (fileDir.isDirectory()) {
                            try {
                                fileObserver = new FileObserver(fileDir.getPath(), 392) { // from class: dev.idroid.panel.CommBridge.1
                                    @Override // android.os.FileObserver
                                    public void onEvent(int i, String str) {
                                        synchronized (obj) {
                                            obj.notifyAll();
                                        }
                                    }
                                };
                                fileObserver.startWatching();
                            } catch (Throwable th2) {
                                fileObserver = null;
                            }
                        }
                    }
                    File file = new File(fileDir, "sms-request");
                    if (file.isFile()) {
                        String str = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                        file.delete();
                        int iIndexOf = str.indexOf(10);
                        if (iIndexOf > 0) {
                            final String strSendSms = TelecomBridge.sendSms(context, str.substring(0, iIndexOf).trim().split(",")[0].trim(), str.substring(iIndexOf + 1).trim());
                            main.post(new Runnable() { // from class: dev.idroid.panel.CommBridge.0
                                @Override // java.lang.Runnable
                                public final void run() {
                                    CommBridge.lambda$loop$2(context, strSendSms);
                                }
                            });
                        }
                    }
                    long jCurrentTimeMillis = System.currentTimeMillis();
                    if (jCurrentTimeMillis - j > 60000) {
                        try {
                            publishCarrier(context, fileDir);
                            j = jCurrentTimeMillis;
                        } catch (Throwable th3) {
                            j = jCurrentTimeMillis;
                            try {
                                Thread.sleep(2000L);
                            } catch (InterruptedException e) {
                                return;
                            }
                        }
                    }
                }
                synchronized (obj) {
                    try {
                        try {
                            obj.wait(1500L);
                        } catch (Throwable th4) {
                            throw th4;
                        }
                    } catch (InterruptedException e2) {
                        return;
                    }
                }
            } catch (Throwable th5) {
                try {
                    Thread.sleep(2000L);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    static /* synthetic */ void lambda$loop$2(Context context, String str) {
        Toast.makeText(context, str, 0).show();
    }

    private static void publishCarrier(Context context, File file) {
        if (!TelecomBridge.hasPermission(context, "android.permission.READ_PHONE_STATE")) {
            if (!"no-perm".equals(lastCarrier)) {
                lastCarrier = "no-perm";
                return;
            }
            return;
        }
        try {
            TelephonyManager telephonyManager = (TelephonyManager) context.getSystemService(TelephonyManager.class);
            if (telephonyManager == null) {
                return;
            }
            String networkOperatorName = telephonyManager.getNetworkOperatorName();
            if (networkOperatorName == null || networkOperatorName.isEmpty()) {
                networkOperatorName = telephonyManager.getSimOperatorName();
            }
            if (networkOperatorName != null && !networkOperatorName.isEmpty()) {
                write(new File(file, "carrier-info"), networkOperatorName + "\n");
                if (!networkOperatorName.equals(lastCarrier)) {
                    lastCarrier = networkOperatorName;
                }
                return;
            }
            if (!"empty".equals(lastCarrier)) {
                lastCarrier = "empty";
            }
        } catch (Throwable th) {
        }
    }

    private static void watchCalls(final Context context) {
        try {
            TelephonyManager telephonyManager = (TelephonyManager) context.getSystemService(TelephonyManager.class);
            if (telephonyManager == null) {
                return;
            }
            telephonyManager.listen(new PhoneStateListener() { // from class: dev.idroid.panel.CommBridge.2
                @Override // android.telephony.PhoneStateListener
                public void onCallStateChanged(int i, String str) {
                    File fileDir = CommBridge.dir(context);
                    if (fileDir == null) {
                        return;
                    }
                    File file = new File(fileDir, "call-incoming");
                    if (i == 1) {
                        if (str == null || str.isEmpty()) {
                            str = "unknown number";
                        }
                        CommBridge.write(file, str + "\n");
                        return;
                    }
                    if (i == 0) {
                        file.delete();
                    }
                }
            }, 32);
        } catch (Throwable th) {
        }
    }

    private static void registerSms(final Context context) {
        try {
            BroadcastReceiver broadcastReceiver = new BroadcastReceiver() { // from class: dev.idroid.panel.CommBridge.3
                @Override // android.content.BroadcastReceiver
                public void onReceive(Context context2, Intent intent) {
                    try {
                        SmsMessage[] messagesFromIntent = Telephony.Sms.Intents.getMessagesFromIntent(intent);
                        if (messagesFromIntent != null && messagesFromIntent.length != 0) {
                            StringBuilder sb = new StringBuilder();
                            String originatingAddress = messagesFromIntent[0].getOriginatingAddress();
                            for (SmsMessage smsMessage : messagesFromIntent) {
                                if (smsMessage != null && smsMessage.getMessageBody() != null) {
                                    sb.append(smsMessage.getMessageBody());
                                }
                            }
                            File fileDir = CommBridge.dir(context);
                            if (fileDir == null) {
                                return;
                            }
                            long unused = CommBridge.lastSmsAt = System.currentTimeMillis();
                            File file = new File(fileDir, "sms-incoming");
                            StringBuilder sb2 = new StringBuilder();
                            if (originatingAddress == null) {
                                originatingAddress = "unknown";
                            }
                            CommBridge.write(file, sb2.append(originatingAddress).append("\n").append((Object) sb).append("\n").toString());
                        }
                    } catch (Throwable th) {
                    }
                }
            };
            IntentFilter intentFilter = new IntentFilter("android.provider.Telephony.SMS_RECEIVED");
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(broadcastReceiver, intentFilter, 2);
            } else {
                context.registerReceiver(broadcastReceiver, intentFilter);
            }
        } catch (Throwable th) {
        }
    }
}
