package dev.idroid.panel;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.Settings;
import android.provider.Telephony;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilenameFilter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.ToLongFunction;

/* JADX INFO: loaded from: /tmp/ff120x/classes.dex */
public class NotificationBridge extends NotificationListenerService {
    static final String CHANNEL = "ios-notify";
    static final String DIR = "root/private/var/idroid";
    private static final String IOS_PREFIX = "ios-notify-";
    private static final int SLOTS = 16;
    private static final String TAG = "iDroidNotify";
    private static volatile boolean connected;
    private static final AtomicBoolean started = new AtomicBoolean(false);
    private static final Map<String, Long> recentIos = new HashMap();

    static void start(Context context) {
        final Context applicationContext = context.getApplicationContext();
        ensureChannel(applicationContext);
        try {
            requestRebind(new ComponentName(applicationContext, (Class<?>) NotificationBridge.class));
        } catch (Throwable th) {
        }
        if (started.compareAndSet(false, true)) {
            Thread thread = new Thread(new Runnable() { // from class: dev.idroid.panel.NotificationBridge.0
                @Override // java.lang.Runnable
                public final void run() {
                    NotificationBridge.lambda$start$0(applicationContext);
                }
            }, "idroid-ios-notify");
            thread.setDaemon(true);
            thread.start();
        }
    }

    static /* synthetic */ void lambda$start$0(android.content.Context context) {
        try {
            Thread.sleep(1200L);
        } catch (InterruptedException e) {
            return;
        }
        try {
            Device device = Device.current(context);
            if (device != null && device.ios()) {
                File dir = new File(device.home(context), DIR);
                for (int i = 0; i < SLOTS; i++) {
                    File f = new File(dir, "android-notify-" + i);
                    if (f.isFile() && System.currentTimeMillis() - f.lastModified() > 60000L) {
                        f.delete();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        while (true) {
            try {
                pollIosFiles(context);
                Thread.sleep(450L);
            } catch (Throwable t) {
                Log.w(TAG, "ios poll", t);
                try {
                    Thread.sleep(1500L);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    static boolean isEnabled(Context context) {
        try {
            String string = Settings.Secure.getString(context.getContentResolver(), "enabled_notification_listeners");
            if (string != null && !string.isEmpty()) {
                ComponentName componentName = new ComponentName(context, (Class<?>) NotificationBridge.class);
                for (String str : string.split(":")) {
                    if (componentName.equals(ComponentName.unflattenFromString(str))) {
                        return true;
                    }
                }
                return false;
            }
            return false;
        } catch (Throwable th) {
        }
        return false;
    }

    static boolean connected() {
        return connected;
    }

    static void openSettings(Context context) {
        try {
            context.startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS").addFlags(268435456));
        } catch (Throwable th) {
            try {
                context.startActivity(new Intent("android.settings.SETTINGS").addFlags(268435456));
            } catch (Throwable th2) {
            }
        }
    }

    private static void ensureChannel(Context context) {
        NotificationManager notificationManager = (NotificationManager) context.getSystemService(NotificationManager.class);
        if (notificationManager == null) {
            return;
        }
        NotificationChannel notificationChannel = new NotificationChannel(CHANNEL, "iOS 通知", 4);
        notificationChannel.setDescription("来自果框 iOS 的通知（iOS 端已响铃/震动）");
        notificationChannel.setSound(null, null);
        notificationChannel.enableVibration(false);
        notificationChannel.setLockscreenVisibility(1);
        notificationManager.createNotificationChannel(notificationChannel);
    }

    @Override // android.app.Service
    public void onCreate() {
        super.onCreate();
        ensureChannel(this);
    }

    @Override // android.service.notification.NotificationListenerService
    public void onListenerConnected() {
        super.onListenerConnected();
        connected = true;
        ensureChannel(this);
        Log.i(TAG, "listener connected");
    }

    @Override // android.service.notification.NotificationListenerService
    public void onListenerDisconnected() {
        connected = false;
        Log.i(TAG, "listener disconnected");
        super.onListenerDisconnected();
    }

    private static String clean(CharSequence charSequence, int i) {
        if (charSequence == null) {
            return "";
        }
        String strTrim = charSequence.toString().replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim();
        return strTrim.length() > i ? strTrim.substring(0, i) : strTrim;
    }

    private static String defaultSmsPackage(Context context) {
        try {
            return Telephony.Sms.getDefaultSmsPackage(context);
        } catch (Throwable th) {
            return null;
        }
    }

    private static String bodyOf(Notification notification) {
        Bundle bundle = notification.extras;
        if (bundle == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        try {
            Parcelable[] parcelableArray = bundle.getParcelableArray("android.messages");
            if (parcelableArray != null && parcelableArray.length > 0) {
                for (int iMax = Math.max(0, parcelableArray.length - 4); iMax < parcelableArray.length; iMax++) {
                    if (parcelableArray[iMax] instanceof Bundle) {
                        Bundle bundle2 = (Bundle) parcelableArray[iMax];
                        String strClean = clean(bundle2.getCharSequence("sender"), 40);
                        String strClean2 = clean(bundle2.getCharSequence("text"), 300);
                        if (!strClean2.isEmpty()) {
                            if (sb.length() > 0) {
                                sb.append('\n');
                            }
                            if (!strClean.isEmpty()) {
                                sb.append(strClean).append(": ");
                            }
                            sb.append(strClean2);
                        }
                    }
                }
            }
        } catch (Throwable th) {
        }
        if (sb.length() == 0) {
            CharSequence charSequence = bundle.getCharSequence("android.bigText");
            CharSequence charSequence2 = bundle.getCharSequence("android.text");
            CharSequence charSequence3 = bundle.getCharSequence("android.subText");
            String strClean3 = clean(charSequence, 500);
            String strClean4 = clean(charSequence2, 500);
            String strClean5 = clean(charSequence3, 120);
            if (!strClean3.isEmpty()) {
                sb.append(strClean3);
            } else if (!strClean4.isEmpty()) {
                sb.append(strClean4);
            }
            if (strClean5.length() > 0 && sb.indexOf(strClean5) < 0) {
                if (sb.length() > 0) {
                    sb.append(" · ");
                }
                sb.append(strClean5);
            }
        }
        return sb.toString();
    }

    @Override // android.service.notification.NotificationListenerService
    public void onNotificationPosted(StatusBarNotification statusBarNotification) {
        try {
            handlePosted(statusBarNotification);
        } catch (Throwable th) {
            Log.w(TAG, "android notify", th);
        }
    }

    private void handlePosted(StatusBarNotification statusBarNotification) {
        String packageName;
        Notification notification;
        String strClean;
        if (statusBarNotification == null || (packageName = statusBarNotification.getPackageName()) == null || packageName.equals(getPackageName()) || (notification = statusBarNotification.getNotification()) == null || (notification.flags & 578) != 0) {
            return;
        }
        String str = notification.category;
        if ("call".equals(str) || "transport".equals(str) || "progress".equals(str) || packageName.equals("android") || packageName.equals("com.android.systemui") || packageName.startsWith("com.android.") || packageName.startsWith("com.miui.") || packageName.startsWith("com.xiaomi.")) {
            return;
        }
        String strDefaultSmsPackage = defaultSmsPackage(this);
        long jLastSmsAt = CommBridge.lastSmsAt();
        if (!((strDefaultSmsPackage != null && packageName.equals(strDefaultSmsPackage)) || packageName.contains("mms") || packageName.contains("messaging")) || System.currentTimeMillis() - jLastSmsAt >= 15000) {
            File file = null;
            String strClean2 = clean(notification.extras == null ? null : notification.extras.getCharSequence("android.title"), 120);
            String strBodyOf = bodyOf(notification);
            if (strClean2.isEmpty() && strBodyOf.isEmpty()) {
                return;
            }
            String key = statusBarNotification.getKey() == null ? packageName : statusBarNotification.getKey();
            synchronized (recentIos) {
                long jCurrentTimeMillis = System.currentTimeMillis();
                Long l = recentIos.get("android:" + key);
                if (l == null || jCurrentTimeMillis - l.longValue() >= 1800) {
                    recentIos.put("android:" + key, Long.valueOf(jCurrentTimeMillis));
                    Iterator<Map.Entry<String, Long>> it = recentIos.entrySet().iterator();
                    while (it.hasNext()) {
                        if (jCurrentTimeMillis - it.next().getValue().longValue() > 30000) {
                            it.remove();
                        }
                    }
                    try {
                        PackageManager packageManager = getPackageManager();
                        strClean = clean(packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)), 64);
                    } catch (Throwable th) {
                        strClean = packageName;
                    }
                    if (!strClean.isEmpty()) {
                        packageName = strClean;
                    }
                    Device deviceCurrent = Device.current(this);
                    if (deviceCurrent == null || !deviceCurrent.ios()) {
                        return;
                    }
                    File file2 = new File(deviceCurrent.home(this), DIR);
                    if (file2.isDirectory() || file2.mkdirs()) {
                        for (int i = 0; i < SLOTS; i++) {
                            File file3 = new File(file2, "android-notify-" + i);
                            if (!file3.exists()) {
                                file = file3;
                                break;
                            }
                        }
                        if (file == null) {
                            return;
                        }
                        String str2 = packageName + "\n" + strClean2 + "\n" + strBodyOf + "\n1\n";
                        File file4 = new File(file2, file.getName() + ".tmp");
                        try {
                            FileOutputStream fileOutputStream = new FileOutputStream(file4);
                            try {
                                fileOutputStream.write(str2.getBytes(StandardCharsets.UTF_8));
                                fileOutputStream.close();
                                if (!file4.renameTo(file)) {
                                    file4.delete();
                                }
                            } catch (Throwable th2) {
                                try {
                                    fileOutputStream.close();
                                } catch (Throwable th3) {
                                    th2.addSuppressed(th3);
                                }
                                throw th2;
                            }
                        } catch (Throwable th4) {
                            file4.delete();
                        }
                    }
                }
            }
        }
    }

    /* JADX WARN: Multi-variable type inference failed */
    private static void pollIosFiles(Context context) {
        File[] fileArrListFiles;
        Device deviceCurrent = Device.current(context);
        if (deviceCurrent == null || !deviceCurrent.ios()) {
            return;
        }
        Context context2 = context;
        File file = new File(deviceCurrent.home(context2), DIR);
        if (!file.isDirectory() || (fileArrListFiles = file.listFiles(new FilenameFilter() { // from class: dev.idroid.panel.NotificationBridge.1
            @Override // java.io.FilenameFilter
            public final boolean accept(File file2, String str) {
                return NotificationBridge.lambda$pollIosFiles$1(file2, str);
            }
        })) == null || fileArrListFiles.length == 0) {
            return;
        }
        Arrays.sort(fileArrListFiles, Comparator.comparingLong(new ToLongFunction() { // from class: dev.idroid.panel.NotificationBridge.2
            @Override // java.util.function.ToLongFunction
            public final long applyAsLong(Object obj) {
                return ((File) obj).lastModified();
            }
        }));
        long jCurrentTimeMillis = System.currentTimeMillis();
        int length = fileArrListFiles.length;
        char c = 0;
        int i = 0;
        while (i < length) {
            File file2 = fileArrListFiles[i];
            if (jCurrentTimeMillis - file2.lastModified() > 30000) {
                file2.delete();
            } else {
                String text = "";
                try {
                    text = readText(file2);
                } catch (Throwable th) {
                }
                file2.delete();
                if (text.isEmpty()) {
                    continue;
                } else {
                    String[] strArrSplit = text.split("\n", -1);
                    if (strArrSplit.length < 4) {
                        continue;
                    } else {
                        String strTrim = strArrSplit[c].trim();
                        String strTrim2 = strArrSplit[1].trim();
                        String strTrim3 = strArrSplit[2].trim();
                        String strTrim4 = strArrSplit[3].trim();
                        boolean c2 = strArrSplit.length > 4 && strArrSplit[4].trim().startsWith("1");
                        if (!strTrim2.isEmpty()) {
                            strTrim = strTrim2;
                        } else if (strTrim.isEmpty()) {
                            strTrim = "iOS";
                        }
                        if (!strTrim3.isEmpty() || !strTrim4.isEmpty()) {
                            String str = strTrim + "|" + strTrim3 + "|" + strTrim4;
                            synchronized (recentIos) {
                                Long l = recentIos.get(str);
                                if (l == null || jCurrentTimeMillis - l.longValue() >= 8000) {
                                    recentIos.put(str, Long.valueOf(jCurrentTimeMillis));
                                    Iterator<Map.Entry<String, Long>> it = recentIos.entrySet().iterator();
                                    while (it.hasNext()) {
                                        if (jCurrentTimeMillis - it.next().getValue().longValue() > 30000) {
                                            it.remove();
                                        }
                                    }
                                    postIos(context2, strTrim, strTrim3, strTrim4, c2, jCurrentTimeMillis);
                                }
                            }
                        }
                    }
                }
            }
            i++;
            c = 0;
            context2 = context;
        }
    }

    static /* synthetic */ boolean lambda$pollIosFiles$1(File file, String str) {
        return str.startsWith(IOS_PREFIX) && str.endsWith(".txt");
    }

    private static String readText(File file) throws Exception {
        byte[] bArr = new byte[2048];
        FileInputStream fileInputStream = new FileInputStream(file);
        int i = 0;
        while (i < 2048) {
            try {
                int i2 = fileInputStream.read(bArr, i, 2048 - i);
                if (i2 <= 0) {
                    break;
                }
                i += i2;
            } catch (Throwable th) {
                try {
                    fileInputStream.close();
                } catch (Throwable th2) {
                    th.addSuppressed(th2);
                }
                throw th;
            }
        }
        fileInputStream.close();
        return new String(bArr, 0, i, StandardCharsets.UTF_8);
    }

    private static void postIos(Context context, String str, String str2, String str3, boolean z, long j) {
        NotificationManager notificationManager = (NotificationManager) context.getSystemService(NotificationManager.class);
        if (notificationManager == null) {
            return;
        }
        ensureChannel(context);
        Notification.Builder defaults = new Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_launcher_monochrome).setContentTitle(str2.isEmpty() ? str : str + " · " + str2).setContentText(str3.isEmpty() ? str2 : str3).setSubText("来自 iOS").setContentIntent(PendingIntent.getActivity(context, 0, new Intent(context, (Class<?>) MainActivity.class).addFlags(268435456), 67108864)).setAutoCancel(true).setOnlyAlertOnce(false).setWhen(j).setShowWhen(true).setCategory("msg").setVisibility(1).setDefaults(0);
        if (!str3.isEmpty() || !str2.isEmpty()) {
            Notification.BigTextStyle bigTextStyle = new Notification.BigTextStyle();
            if (str2.isEmpty()) {
                str2 = str3;
            } else if (!str3.isEmpty()) {
                str2 = str2 + "\n" + str3;
            }
            defaults.setStyle(bigTextStyle.bigText(str2));
        }
        notificationManager.notify(str, (int) (2147483647L & j), defaults.build());
    }
}
