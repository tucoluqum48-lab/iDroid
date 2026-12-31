package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.system.Os;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Ultra built-in loopback relay: listens on 127.0.0.1:19836 (or a chosen port) and forwards every
 * accepted connection to a Mac running macos_nac_relay. It replaces the old manual SSH reverse
 * tunnel while keeping the guest's loopback-only NAC signer contract intact.
 */
final class UltraRelay {
    private static final String TAG = "iDroidUltraRelay";
    private static final Object LOCK = new Object();
    private static ServerSocket server;
    private static Thread worker;
    private static volatile boolean running;
    private static volatile int accepted;

    private UltraRelay() { }

    static synchronized void start(Context context) {
        Context c = context.getApplicationContext();
        synchronized (LOCK) {
            closeLocked();
            if (!UltraPrefs.relayEnabled(c)) {
                setStatus(c, "已关闭");
                return;
            }
            String spec = UltraPrefs.relayRemote(c).trim();
            int colon = spec.lastIndexOf(':');
            if (colon <= 0 || colon == spec.length() - 1) {
                setStatus(c, "未配置有效的 Mac 中继地址（格式：IP:端口，例如 192.168.1.20:19836）");
                return;
            }
            final String host = spec.substring(0, colon).trim();
            final int rport;
            try {
                rport = Integer.parseInt(spec.substring(colon + 1).trim());
            } catch (NumberFormatException e) {
                setStatus(c, "Mac 中继端口无效");
                return;
            }
            if (rport < 1 || rport > 65535) {
                setStatus(c, "Mac 中继端口超出范围");
                return;
            }
            int lport = UltraPrefs.relayPort(c);
            if (lport < 1024 || lport > 65535) lport = 19836;
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), lport));
                ss.setReceiveBufferSize(16 * 1024);
                server = ss;
                running = true;
                accepted = 0;
                final Context app = c;
                final int port = lport;
                worker = new Thread(() -> serve(app, ss, host, rport, port), "ultra-relay");
                worker.setDaemon(true);
                worker.start();
                String conf = writeNacConf(c, lport);
                setStatus(c, "运行中 · 127.0.0.1:" + port + " → " + host + ":" + rport
                        + (conf.isEmpty() ? "" : " · " + conf));
            } catch (IOException | RuntimeException e) {
                setStatus(c, "转发启动失败：" + e.getMessage());
                Log.w(TAG, "relay bind failed", e);
            }
        }
    }

    static synchronized void stop(Context context) {
        synchronized (LOCK) {
            closeLocked();
            setStatus(context.getApplicationContext(), "已关闭");
            removeNacConfIfManaged(context.getApplicationContext());
        }
    }

    private static void closeLocked() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) { }
        server = null;
        Thread t = worker;
        worker = null;
        if (t != null) t.interrupt();
    }

    private static void serve(Context c, ServerSocket ss, String host, int rport, int lport) {
        int failures = 0;
        while (running && !ss.isClosed()) {
            try {
                final Socket client = ss.accept();
                new Thread(() -> forward(c, client, host, rport, lport), "ultra-relay-conn").start();
                failures = 0;
            } catch (IOException e) {
                if (running) {
                    failures++;
                    setStatus(c, "接受连接失败（" + failures + "）：" + e.getMessage());
                    try { Thread.sleep(500); } catch (InterruptedException ie) { return; }
                }
            }
        }
    }

    private static void forward(Context c, Socket client, String host, int rport, int lport) {
        Socket remote = null;
        try {
            client.setTcpNoDelay(true);
            remote = new Socket();
            remote.connect(new InetSocketAddress(host, rport), 5000);
            remote.setTcpNoDelay(true);
            accepted++;
            setStatus(c, "运行中 · 已转发 " + accepted + " 次 · 127.0.0.1:" + lport + " → " + host + ":" + rport);
            final Socket r = remote;
            Thread up = pump(client.getInputStream(), r.getOutputStream(), "up");
            Thread down = pump(r.getInputStream(), client.getOutputStream(), "dn");
            up.join(15 * 60 * 1000L);
            down.join(1000L);
        } catch (Exception e) {
            Log.w(TAG, "relay connection failed: " + host + ":" + rport, e);
            if (running) setStatus(c, "Mac 中继不可达：" + host + ":" + rport + " · " + e.getMessage());
        } finally {
            try { client.close(); } catch (IOException ignored) { }
            try { if (remote != null) remote.close(); } catch (IOException ignored) { }
        }
    }

    private static Thread pump(InputStream in, OutputStream out, String name) {
        Thread t = new Thread(() -> {
            byte[] b = new byte[16 * 1024];
            try {
                int n;
                while ((n = in.read(b)) > 0) {
                    out.write(b, 0, n);
                    out.flush();
                }
            } catch (IOException ignored) {
            } finally {
                try { out.close(); } catch (IOException ignored) { }
            }
        }, "ultra-relay-" + name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static String writeNacConf(Context c, int lport) {
        String nonce = UltraPrefs.relayNonce(c).trim();
        if (!validNonce(nonce)) return "未写入 nac_signer.conf（nonce 需 8-128 位可见 ASCII）";
        File root = new File(Kernel.home(c), "root");
        if (!root.isDirectory()) return "Guest root 尚未安装";
        File dir = new File(root, "private/var/hakios_sapd");
        File conf = new File(dir, "nac_signer.conf");
        String body = "# managed by iDroid Ultra\n"
                + "endpoint=127.0.0.1:" + lport + "\n"
                + "nonce=" + nonce + "\n"
                + "enabled=1\n"
                + "diag=0\n";
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return "无法创建 " + dir;
            File tmp = new File(dir, ".nac_signer.conf.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            try { Os.chmod(tmp.getPath(), 0600); } catch (Exception ignored) { }
            if (!tmp.renameTo(conf)) {
                try (FileOutputStream out = new FileOutputStream(conf)) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
            try { Os.chmod(conf.getPath(), 0600); } catch (Exception ignored) { }
            UltraPrefs.prefs(c).edit().putBoolean("relay_conf_managed", true).apply();
            return "NAC 配置已写入";
        } catch (Exception e) {
            return "NAC 配置写入失败：" + e.getMessage();
        }
    }

    private static void removeNacConfIfManaged(Context c) {
        SharedPreferences p = UltraPrefs.prefs(c);
        if (!p.getBoolean("relay_conf_managed", false)) return;
        File root = new File(Kernel.home(c), "root");
        File conf = new File(root, "private/var/hakios_sapd/nac_signer.conf");
        if (conf.isFile()) conf.delete();
        p.edit().putBoolean("relay_conf_managed", false).apply();
    }

    private static boolean validNonce(String s) {
        if (s.length() < 8 || s.length() > 128) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < 0x21 || ch > 0x7e) return false;
        }
        return true;
    }

    private static void setStatus(Context c, String s) {
        UltraPrefs.prefs(c).edit().putString("relay_status", s)
                .putLong("relay_time", System.currentTimeMillis()).apply();
    }

    static String status(Context c) {
        return UltraPrefs.prefs(c).getString("relay_status", "未启动");
    }
}
