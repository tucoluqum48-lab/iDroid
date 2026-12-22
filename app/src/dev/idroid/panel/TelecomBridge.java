package dev.idroid.panel;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.provider.Telephony;
import android.telephony.SmsManager;
import android.telephony.TelephonyManager;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Host-SIM communications bridge for iDroid Ultra. It uses the Android phone's own SIM for
 * calls/SMS and exposes mobile-network diagnostics. The iOS guest has no emulated baseband,
 * so this bridge is the phone-side way to make real calls and SMS from inside iDroid.
 */
final class TelecomBridge {
    static final int REQ_PERMS = 7301;
    static final String[] PERMS = {
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_PHONE_NUMBERS,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.RECEIVE_SMS
    };

    private TelecomBridge() { }

    static boolean hasPermission(Context c, String p) {
        return c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    static List<String> missingPermissions(Context c) {
        List<String> miss = new ArrayList<>();
        for (String p : PERMS) if (!hasPermission(c, p)) miss.add(p);
        return miss;
    }

    static void requestPermissions(Activity a) {
        List<String> miss = missingPermissions(a);
        if (!miss.isEmpty()) a.requestPermissions(miss.toArray(new String[0]), REQ_PERMS);
    }

    static String summary(Context c) {
        StringBuilder sb = new StringBuilder();
        boolean phoneState = hasPermission(c, Manifest.permission.READ_PHONE_STATE);
        TelephonyManager tm = c.getSystemService(TelephonyManager.class);
        if (tm == null) {
            sb.append("SIM：TelephonyManager 不可用");
        } else if (!phoneState) {
            sb.append("SIM：未授予「电话状态」权限，无法读取运营商/信号");
        } else {
            try {
                String op = tm.getNetworkOperatorName();
                String simOp = tm.getSimOperatorName();
                int state = tm.getSimState();
                int net = tm.getDataNetworkType();
                String netName = networkTypeName(net);
                sb.append("SIM：").append(op == null || op.isEmpty() ? (simOp == null || simOp.isEmpty() ? "未知运营商" : simOp) : op);
                sb.append(" · 状态 ").append(simStateName(state));
                sb.append(" · 移动数据 ").append(netName == null ? "未知" : netName);
                if (tm.getSimState() == TelephonyManager.SIM_STATE_READY) {
                    int sig = -1;
                    try { sig = tm.getSignalStrength().getLevel(); } catch (Throwable ignored) { }
                    if (sig >= 0) sb.append(" · 信号 ").append(sig).append("/4");
                }
                String num = null;
                if (hasPermission(c, Manifest.permission.READ_PHONE_NUMBERS)) {
                    try { num = tm.getLine1Number(); } catch (Throwable ignored) { }
                }
                if (num != null && !num.isEmpty()) sb.append(" · 本机号码 ").append(num);
            } catch (Throwable e) {
                sb.append("SIM：读取失败（").append(e.getMessage()).append("）");
            }
        }
        sb.append("\n").append(networkSummary(c));
        return sb.toString();
    }

    private static String networkTypeName(int type) {
        switch (type) {
            case TelephonyManager.NETWORK_TYPE_NR: return "5G NR";
            case TelephonyManager.NETWORK_TYPE_LTE: return "4G LTE";
            case TelephonyManager.NETWORK_TYPE_HSPAP: return "HSPA+";
            case TelephonyManager.NETWORK_TYPE_HSPA: return "HSPA";
            case TelephonyManager.NETWORK_TYPE_UMTS: return "3G UMTS";
            case TelephonyManager.NETWORK_TYPE_HSDPA: return "HSDPA";
            case TelephonyManager.NETWORK_TYPE_HSUPA: return "HSUPA";
            case TelephonyManager.NETWORK_TYPE_EDGE: return "EDGE";
            case TelephonyManager.NETWORK_TYPE_GPRS: return "GPRS";
            case TelephonyManager.NETWORK_TYPE_CDMA: return "CDMA";
            case TelephonyManager.NETWORK_TYPE_EVDO_0: return "EVDO 0";
            case TelephonyManager.NETWORK_TYPE_EVDO_A: return "EVDO A";
            case TelephonyManager.NETWORK_TYPE_EVDO_B: return "EVDO B";
            case TelephonyManager.NETWORK_TYPE_1xRTT: return "1xRTT";
            case TelephonyManager.NETWORK_TYPE_EHRPD: return "eHRPD";
            case TelephonyManager.NETWORK_TYPE_IDEN: return "iDEN";
            case TelephonyManager.NETWORK_TYPE_GSM: return "GSM";
            case TelephonyManager.NETWORK_TYPE_TD_SCDMA: return "TD-SCDMA";
            case TelephonyManager.NETWORK_TYPE_IWLAN: return "IWLAN";
            case TelephonyManager.NETWORK_TYPE_UNKNOWN: return "未知";
            default: return "类型 " + type;
        }
    }

    private static String simStateName(int state) {
        switch (state) {
            case TelephonyManager.SIM_STATE_READY: return "就绪";
            case TelephonyManager.SIM_STATE_ABSENT: return "无 SIM";
            case TelephonyManager.SIM_STATE_PIN_REQUIRED: return "需要 PIN";
            case TelephonyManager.SIM_STATE_PUK_REQUIRED: return "需要 PUK";
            case TelephonyManager.SIM_STATE_NETWORK_LOCKED: return "网络锁定";
            case TelephonyManager.SIM_STATE_NOT_READY: return "未就绪";
            case TelephonyManager.SIM_STATE_PERM_DISABLED: return "永久停用";
            case TelephonyManager.SIM_STATE_CARD_IO_ERROR: return "卡 IO 错误";
            case TelephonyManager.SIM_STATE_CARD_RESTRICTED: return "受限";
            default: return "状态 " + state;
        }
    }

    static String networkSummary(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (cm == null) return "移动网络：ConnectivityManager 不可用";
        Network n = cm.getActiveNetwork();
        if (n == null) return "移动网络：当前没有可用默认网络（Wi-Fi / 蜂窝均不可用）";
        NetworkCapabilities caps = cm.getNetworkCapabilities(n);
        LinkProperties lp = cm.getLinkProperties(n);
        StringBuilder sb = new StringBuilder("移动网络：");
        if (caps != null) {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) sb.append("蜂窝数据 ");
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) sb.append("Wi-Fi ");
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) sb.append("VPN ");
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) sb.append("以太网 ");
            sb.append(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? "· 已联网 " : "· 未验证 ");
        }
        if (lp != null && lp.getDnsServers() != null) {
            List<String> dns = new ArrayList<>();
            for (java.net.InetAddress a : lp.getDnsServers()) {
                if (a != null) dns.add(a.getHostAddress());
                if (dns.size() >= 4) break;
            }
            if (!dns.isEmpty()) sb.append("· DNS ").append(android.text.TextUtils.join(",", dns));
        }
        return sb.toString();
    }

    static String triggerNetworkRefresh(Context c) {
        try {
            NetworkLink.restart(c.getApplicationContext(), Kernel.home(c));
            return "移动网络 / DNS 桥已刷新（network-v4 与 network-dns 重新发布）";
        } catch (Throwable e) {
            return "网络刷新失败：" + e.getMessage();
        }
    }

    static String sendSms(Context c, String dest, String text) {
        if (!hasPermission(c, Manifest.permission.SEND_SMS)) return "缺少发送短信权限";
        if (dest == null || dest.trim().isEmpty()) return "请填写收件人号码";
        if (text == null || text.isEmpty()) return "短信内容不能为空";
        try {
            SmsManager sm;
            if (Build.VERSION.SDK_INT >= 31) {
                sm = c.getSystemService(SmsManager.class);
            } else {
                sm = SmsManager.getDefault();
            }
            if (sm == null) sm = SmsManager.getDefault();
            ArrayList<String> parts = sm.divideMessage(text);
            if (parts.size() <= 1) sm.sendTextMessage(dest.trim(), null, text, null, null);
            else sm.sendMultipartTextMessage(dest.trim(), null, parts, null, null);
            return "短信已交给宿主 SIM 发送到 " + dest.trim();
        } catch (Throwable e) {
            return "发送短信失败：" + e.getMessage();
        }
    }

    static void dial(Activity a, String number) {
        if (!hasPermission(a, Manifest.permission.CALL_PHONE)) {
            android.widget.Toast.makeText(a, "缺少拨打电话权限", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        try {
            a.startActivity(new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(number.trim()))));
        } catch (Throwable e) {
            android.widget.Toast.makeText(a, "拨号失败：" + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
        }
    }

    static String recentInbox(Context c, int limit) {
        if (!hasPermission(c, Manifest.permission.READ_SMS)) return "缺少读取短信权限";
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault());
        try (Cursor cur = c.getContentResolver().query(
                Telephony.Sms.Inbox.CONTENT_URI,
                new String[]{"address", "body", "date"}, null, null, "date DESC")) {
            if (cur == null) return "短信收件箱不可用";
            int count = 0;
            while (cur.moveToNext() && count < limit) {
                String addr = cur.getString(0);
                String body = cur.getString(1);
                long date = cur.getLong(2);
                if (sb.length() > 0) sb.append("\n\n");
                sb.append("【").append(fmt.format(new Date(date))).append("】").append(addr).append("\n").append(body);
                count++;
            }
            if (count == 0) return "收件箱暂无短信";
        } catch (Throwable e) {
            return "读取短信失败：" + e.getMessage();
        }
        return sb.toString();
    }
}
