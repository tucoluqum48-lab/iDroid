package dev.idroid.panel;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/* JADX INFO: loaded from: /tmp/ff120x/classes.dex */
final class Updater {
    private static final String DEFAULT_URL = "";
    static final String KEY_URL = "manifest_url";
    static final String PREFS = "fruitframe_update";

    private Updater() {
    }

    static String url(Context context) {
        return context.getSharedPreferences(PREFS, 0).getString(KEY_URL, DEFAULT_URL);
    }

    static void setUrl(Context context, String str) {
        context.getSharedPreferences(PREFS, 0).edit().putString(KEY_URL, str == null ? DEFAULT_URL : str.trim()).apply();
    }

    static void editUrl(final Activity activity, final Runnable runnable) {
        final EditText editText = new EditText(activity);
        editText.setInputType(17);
        editText.setHint("https://…/fruitframe-update.json");
        editText.setText(url(activity));
        LinearLayout linearLayout = new LinearLayout(activity);
        linearLayout.setOrientation(1);
        int iRound = Math.round(activity.getResources().getDisplayMetrics().density * 20.0f);
        linearLayout.setPadding(iRound, iRound / 2, iRound, 0);
        TextView textView = new TextView(activity);
        textView.setText("填写更新 JSON 地址，格式：{\"versionCode\":20261251,\"versionName\":\"1.0.5\",\"apkUrl\":\"https://…/app.apk\",\"notes\":\"更新说明\"}");
        linearLayout.addView(textView);
        linearLayout.addView(editText);
        new AlertDialog.Builder(activity).setTitle("更新源地址").setView(linearLayout).setPositiveButton("保存", new DialogInterface.OnClickListener() { // from class: dev.idroid.panel.Updater.0
            @Override // android.content.DialogInterface.OnClickListener
            public final void onClick(DialogInterface dialogInterface, int i) {
                Updater.lambda$editUrl$0(activity, editText, runnable, dialogInterface, i);
            }
        }).setNegativeButton("取消", (DialogInterface.OnClickListener) null).show();
    }

    static /* synthetic */ void lambda$editUrl$0(Activity activity, EditText editText, Runnable runnable, DialogInterface dialogInterface, int i) {
        setUrl(activity, editText.getText().toString());
        if (runnable != null) {
            runnable.run();
        }
    }

    static void checkAndDownload(final Activity activity) {
        final String strUrl = url(activity);
        if (strUrl.isEmpty()) {
            editUrl(activity, new Runnable() { // from class: dev.idroid.panel.Updater.2
                @Override // java.lang.Runnable
                public final void run() {
                    Updater.lambda$checkAndDownload$1(activity);
                }
            });
        } else {
            Toast.makeText(activity, "正在检查更新…", 0).show();
            new Thread(new Runnable() { // from class: dev.idroid.panel.Updater.3
                @Override // java.lang.Runnable
                public final void run() {
                    Updater.lambda$checkAndDownload$5(strUrl, activity);
                }
            }, "ff-update-check").start();
        }
    }

    static /* synthetic */ void lambda$checkAndDownload$1(Activity activity) {
        Toast.makeText(activity, "已保存更新源，再点一次检查更新", 0).show();
    }

    static /* synthetic */ void lambda$checkAndDownload$5(String str, final Activity activity) {
        try {
            HttpURLConnection httpURLConnection = (HttpURLConnection) new URL(str).openConnection();
            httpURLConnection.setConnectTimeout(12000);
            httpURLConnection.setReadTimeout(12000);
            httpURLConnection.setRequestProperty("User-Agent", "FruitFrame-Updater");
            ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
            InputStream inputStream = httpURLConnection.getInputStream();
            try {
                byte[] bArr = new byte[8192];
                int n;
                while ((n = inputStream.read(bArr)) > 0) {
                    byteArrayOutputStream.write(bArr, 0, n);
                }
            } finally {
                if (inputStream != null) inputStream.close();
            }
            JSONObject jSONObject = new JSONObject(new String(byteArrayOutputStream.toByteArray(), StandardCharsets.UTF_8));
            final int iOptInt = jSONObject.optInt("versionCode", 0);
            final String strOptString = jSONObject.optString("versionName", DEFAULT_URL);
            final String strOptString2 = jSONObject.optString("apkUrl", jSONObject.optString("url", DEFAULT_URL));
            final String strOptString3 = jSONObject.optString("notes", DEFAULT_URL);
            final int i2 = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionCode;
            activity.runOnUiThread(new Runnable() { // from class: dev.idroid.panel.Updater.4
                @Override // java.lang.Runnable
                public void run() {
                    Updater.lambda$checkAndDownload$3(iOptInt, i2, activity, strOptString, strOptString2, strOptString3);
                }
            });
        } catch (final Throwable th) {
            activity.runOnUiThread(new Runnable() { // from class: dev.idroid.panel.Updater.5
                @Override // java.lang.Runnable
                public void run() {
                    Updater.lambda$checkAndDownload$4(activity, th);
                }
            });
        }
    }

    static /* synthetic */ void lambda$checkAndDownload$3(int i, int i2, final Activity activity, final String str, final String str2, String str3) {
        if (i <= i2) {
            Toast.makeText(activity, "已是最新版本（" + str + "）", 1).show();
            return;
        }
        if (str2.isEmpty()) {
            Toast.makeText(activity, "更新源缺少 apkUrl", 1).show();
            return;
        }
        AlertDialog.Builder title = new AlertDialog.Builder(activity).setTitle("发现新版本 " + str);
        if (str3.isEmpty()) {
            str3 = "是否下载并安装？";
        }
        title.setMessage(str3).setPositiveButton("下载并安装", new DialogInterface.OnClickListener() { // from class: dev.idroid.panel.Updater.6
            @Override // android.content.DialogInterface.OnClickListener
            public final void onClick(DialogInterface dialogInterface, int i3) {
                Updater.download(activity, str2, str);
            }
        }).setNegativeButton("取消", (DialogInterface.OnClickListener) null).show();
    }

    static /* synthetic */ void lambda$checkAndDownload$4(Activity activity, Throwable th) {
        Toast.makeText(activity, "检查更新失败：" + th.getMessage(), 1).show();
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void download(Activity activity, String str, String str2) {
        try {
            Context applicationContext = activity.getApplicationContext();
            final DownloadManager downloadManager = (DownloadManager) applicationContext.getSystemService("download");
            if (downloadManager == null) {
                return;
            }
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(str));
            request.setTitle("FruitFrame " + str2);
            request.setDescription("正在下载更新");
            request.setNotificationVisibility(1);
            request.setDestinationInExternalFilesDir(applicationContext, Environment.DIRECTORY_DOWNLOADS, "FruitFrame-" + str2 + ".apk");
            final long jEnqueue = downloadManager.enqueue(request);
            Toast.makeText(activity, "已开始下载更新", 0).show();
            BroadcastReceiver broadcastReceiver = new BroadcastReceiver() { // from class: dev.idroid.panel.Updater.1
                @Override // android.content.BroadcastReceiver
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || intent.getLongExtra("extra_download_id", -1L) != jEnqueue) {
                        return;
                    }
                    try {
                        context.unregisterReceiver(this);
                    } catch (Throwable th) {
                    }
                    Updater.install(context, downloadManager.getUriForDownloadedFile(jEnqueue));
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                activity.registerReceiver(broadcastReceiver, new IntentFilter("android.intent.action.DOWNLOAD_COMPLETE"), 2);
            } else {
                activity.registerReceiver(broadcastReceiver, new IntentFilter("android.intent.action.DOWNLOAD_COMPLETE"));
            }
        } catch (Throwable th) {
            Toast.makeText(activity, "下载失败：" + th.getMessage(), 1).show();
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void install(Context context, Uri uri) {
        if (uri == null) {
            return;
        }
        if (!context.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(context, "请先允许 FruitFrame 安装未知应用", 1).show();
            try {
                context.startActivity(new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES", Uri.parse("package:" + context.getPackageName())).addFlags(268435456));
            } catch (Throwable th) {
            }
        } else {
            try {
                context.startActivity(new Intent("android.intent.action.VIEW").setDataAndType(uri, "application/vnd.android.package-archive").addFlags(268435457));
            } catch (Throwable th2) {
                Toast.makeText(context, "安装失败：" + th2.getMessage(), 1).show();
            }
        }
    }
}
