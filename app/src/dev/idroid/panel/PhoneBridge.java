package dev.idroid.panel;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Telephony;
import android.telecom.TelecomManager;
import android.telephony.PhoneStateListener;
import android.telephony.SmsMessage;
import android.telephony.TelephonyManager;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/* JADX INFO: loaded from: /tmp/ff120x/classes.dex */
final class PhoneBridge {
    private static volatile long lastAt;
    private static Handler main;
    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static volatile String lastStatus = "尚未收到 iOS 拨号请求";

    private PhoneBridge() {
    }

    static void start(Context context) {
        final Context applicationContext = context.getApplicationContext();
        if (started.compareAndSet(false, true)) {
            main = new Handler(Looper.getMainLooper());
            Thread thread = new Thread(new Runnable() { // from class: dev.idroid.panel.PhoneBridge.5
                @Override // java.lang.Runnable
                public final void run() {
                    PhoneBridge.lambda$start$0(applicationContext);
                }
            }, "idroid-phone-bridge");
            thread.setDaemon(true);
            thread.start();
        }
    }

    static /* synthetic */ void lambda$start$0(Context context) {
        final Object obj = new Object();
        FileObserver fileObserver = null;
        String path = null;
        while (true) {
            try {
                Device deviceCurrent = Device.current(context);
                File file = (deviceCurrent == null || !deviceCurrent.ios()) ? null : new File(deviceCurrent.home(context), "root/private/var/idroid");
                if (file == null) {
                    if (fileObserver != null) {
                        try {
                            fileObserver.stopWatching();
                        } catch (Throwable th) {
                        }
                        fileObserver = null;
                        path = null;
                    }
                    synchronized (obj) {
                        obj.wait(1500L);
                    }
                } else {
                    if (!file.getPath().equals(path)) {
                        if (fileObserver != null) {
                            try {
                                fileObserver.stopWatching();
                            } catch (Throwable th2) {
                            }
                            fileObserver = null;
                        }
                        path = file.getPath();
                        if (file.isDirectory()) {
                            try {
                                fileObserver = new FileObserver(file.getPath(), 392) { // from class: dev.idroid.panel.PhoneBridge.1
                                    @Override // android.os.FileObserver
                                    public void onEvent(int i, String str) {
                                        synchronized (obj) {
                                            obj.notifyAll();
                                        }
                                    }
                                };
                                fileObserver.startWatching();
                            } catch (Throwable th3) {
                                fileObserver = null;
                            }
                        }
                    }
                    File file2 = new File(file, "phone-request");
                    if (file2.isFile()) {
                        String strTrim = new String(Files.readAllBytes(file2.toPath()), StandardCharsets.UTF_8).trim();
                        file2.delete();
                        if (isDialable(strTrim)) {
                            dispatch(context, strTrim);
                        }
                    }
                    synchronized (obj) {
                        try {
                            try {
                                obj.wait(1500L);
                            } catch (Throwable th4) {
                                throw th4;
                            }
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
            } catch (Throwable th5) {
                try {
                    Thread.sleep(2000L);
                } catch (InterruptedException e2) {
                    return;
                }
            }
        }
    }

    private static File guestDir(Context context) {
        try {
            Device deviceCurrent = Device.current(context);
            if (deviceCurrent != null && deviceCurrent.ios()) {
                File file = new File(deviceCurrent.home(context), "root/private/var/idroid");
                if (!file.exists()) {
                    file.mkdirs();
                }
                return file;
            }
            return null;
        } catch (Throwable th) {
            return null;
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void writeGuest(Context context, String str, String str2) {
        try {
            File fileGuestDir = guestDir(context);
            if (fileGuestDir == null) {
                return;
            }
            File file = new File(fileGuestDir, str);
            FileOutputStream fileOutputStream = new FileOutputStream(file);
            try {
                fileOutputStream.write(str2.getBytes(StandardCharsets.UTF_8));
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

    private static void startIncoming(final Context context) {
        if (context.checkSelfPermission("android.permission.READ_PHONE_STATE") != 0) {
            return;
        }
        TelephonyManager telephonyManager = (TelephonyManager) context.getSystemService(TelephonyManager.class);
        if (telephonyManager != null) {
            telephonyManager.listen(new PhoneStateListener() { // from class: dev.idroid.panel.PhoneBridge.2
                @Override // android.telephony.PhoneStateListener
                public void onCallStateChanged(int i, String str) {
                    super.onCallStateChanged(i, str);
                    if (i == 1) {
                        if (str == null || str.isEmpty()) {
                            str = "未知号码";
                        }
                        PhoneBridge.writeGuest(context, "call-incoming", str);
                        String unused = PhoneBridge.lastStatus = "宿主来电：" + str + "（在安卓系统接听）";
                    }
                }
            }, 32);
        }
        try {
            if (context.checkSelfPermission("android.permission.RECEIVE_SMS") != 0) {
                return;
            }
            BroadcastReceiver broadcastReceiver = new BroadcastReceiver() { // from class: dev.idroid.panel.PhoneBridge.3
                @Override // android.content.BroadcastReceiver
                public void onReceive(Context context2, Intent intent) {
                    try {
                        SmsMessage[] messagesFromIntent = Telephony.Sms.Intents.getMessagesFromIntent(intent);
                        if (messagesFromIntent != null && messagesFromIntent.length != 0) {
                            String displayOriginatingAddress = messagesFromIntent[0].getDisplayOriginatingAddress();
                            StringBuilder sb = new StringBuilder();
                            for (SmsMessage smsMessage : messagesFromIntent) {
                                if (smsMessage != null) {
                                    sb.append(smsMessage.getDisplayMessageBody());
                                }
                            }
                            Context context3 = context;
                            StringBuilder sb2 = new StringBuilder();
                            if (displayOriginatingAddress == null) {
                                displayOriginatingAddress = "未知号码";
                            }
                            PhoneBridge.writeGuest(context3, "sms-incoming", sb2.append(displayOriginatingAddress).append("\n").append((Object) sb).toString());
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

    private static boolean isDialable(String str) {
        if (str == null || str.length() < 2 || str.length() > 48) {
            return false;
        }
        for (int i = 0; i < str.length(); i++) {
            char cCharAt = str.charAt(i);
            if (!Character.isDigit(cCharAt) && cCharAt != '+' && cCharAt != '*' && cCharAt != '#' && cCharAt != ',' && cCharAt != ';') {
                return false;
            }
        }
        return true;
    }

    private static void dispatch(final Context context, String str) {
        Intent intent;
        lastAt = System.currentTimeMillis();
        boolean z = context.checkSelfPermission("android.permission.CALL_PHONE") == 0;
        Uri uri = Uri.parse("tel:" + Uri.encode(str));
        if (z) {
            try {
                TelecomManager telecomManager = (TelecomManager) context.getSystemService(TelecomManager.class);
                if (telecomManager != null) {
                    telecomManager.placeCall(uri, new Bundle());
                    lastStatus = "已从 iOS 拨号发出：" + str + "（宿主 SIM 直拨）";
                    if (main != null) {
                        main.post(new Runnable() { // from class: dev.idroid.panel.PhoneBridge.0
                            @Override // java.lang.Runnable
                            public final void run() {
                                PhoneBridge.lambda$dispatch$1(context);
                            }
                        });
                        return;
                    }
                    return;
                }
            } catch (Throwable th) {
            }
        }
        if (z) {
            intent = new Intent("android.intent.action.CALL", uri);
            lastStatus = "已从 iOS 拨号发出：" + str + "（宿主 SIM 直拨）";
        } else {
            intent = new Intent("android.intent.action.DIAL", uri);
            lastStatus = "已拦截 iOS 拨号：" + str + "（未授权 CALL_PHONE，已打开安卓拨号盘）";
        }
        intent.addFlags(268435456);
        try {
            context.startActivity(intent);
        } catch (Throwable th2) {
            try {
                Intent intent2 = new Intent("android.intent.action.DIAL", uri);
                intent2.addFlags(268435456);
                context.startActivity(intent2);
                lastStatus = "已打开安卓拨号盘：" + str;
            } catch (Throwable th3) {
                lastStatus = "拨号失败：" + th3.getMessage();
            }
        }
        if (main != null) {
            main.post(new Runnable() { // from class: dev.idroid.panel.PhoneBridge.4
                @Override // java.lang.Runnable
                public final void run() {
                    PhoneBridge.lambda$dispatch$2(context);
                }
            });
        }
    }

    static /* synthetic */ void lambda$dispatch$1(Context context) {
        Toast.makeText(context, lastStatus, 0).show();
    }

    static /* synthetic */ void lambda$dispatch$2(Context context) {
        Toast.makeText(context, lastStatus, 0).show();
    }

    static String status(Context context) {
        boolean zHasPermission = TelecomBridge.hasPermission(context, "android.permission.CALL_PHONE");
        String str = lastStatus;
        if (lastAt > 0) {
            str = str + " · " + new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(lastAt));
        }
        return str + (zHasPermission ? "" : " · 提示：授予「拨打电话」权限后可直接呼叫");
    }
}
