// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared PIN / Face ID configuration for the *native* iOS Lock Screen.
 * The same tiny key=value file is read by libidroid_lock.dylib in SpringBoard and
 * Preferences and by the host bridge, so PIN changes made in iOS Settings and the host
 * stay in sync. Salted SHA-256, never the plain PIN.
 */
final class LockStore {
    static final File DIR_REL = new File("private/var/idroid");
    static final String CONF = "lock.conf";
    static final String STATE = "lock-state";
    static final String FAIL = "lock-fail-count";
    static final String FACE_REQ = "lock-face-request";
    static final String FACE_RES = "lock-face-result";
    static final String ENROLL_REQ = "lock-enroll-request";
    static final String ENROLL_RES = "lock-enroll-result";
    static final String FACE_CLEAR_REQ = "lock-face-clear-request";
    static final String FACE_CLEAR_RES = "lock-face-clear-result";
    static final String HOST_LOCK_REQ = "lock-host-request";
    static final String HOST_LOCK_ACTIVE = "lock-host-locked";
    static final String REFRESH_REQ = "lock-refresh-request";
    private static final String DEFAULT_PIN = "123456";
    private static final SecureRandom RNG = new SecureRandom();
    private static final Object LOCK = new Object();

    private LockStore() { }

    static File dir(File root) { return new File(root, DIR_REL.getPath()); }
    static File conf(File root) { return new File(dir(root), CONF); }
    static File file(File root, String name) { return new File(dir(root), name); }

    static File guestRoot(Context c) {
        return new File(Kernel.home(c), "root");
    }

    static synchronized void prepareForBoot(Context c, File root) {
        synchronized (LOCK) {
            File d = dir(root);
            if (!d.exists()) d.mkdirs();
            ensureConfig(c, root);
            // v4 shipped with a 4-digit default, but iOS 26's native passcode keypad defaults to
            // six digits. If the user never changed the default, move it to 123456 once.
            SharedPreferences up = c.getSharedPreferences("ultra", Context.MODE_PRIVATE);
            if (!up.getBoolean("lock_migrated_6digit", false)) {
                if (verifyPin(root, "1234")) {
                    setPin(root, DEFAULT_PIN);
                }
                up.edit().putBoolean("lock_migrated_6digit", true).apply();
            }
            if (FaceLite.hasTemplate(c) && UltraPrefs.faceEnabled(c) && !faceReady(root)) {
                setFaceReady(root, true);
            }
            for (String name : new String[]{STATE, FAIL, FACE_REQ, FACE_RES, ENROLL_REQ, ENROLL_RES,
                    FACE_CLEAR_REQ, FACE_CLEAR_RES, HOST_LOCK_REQ, REFRESH_REQ}) {
                File f = new File(d, name);
                if (f.exists()) f.delete();
            }
            // A fresh boot always starts on the native iOS Lock Screen.
            writeText(new File(d, STATE), "locked\n");
        }
    }

    static synchronized void ensureConfig(File root) {
        synchronized (LOCK) {
            File f = conf(root);
            if (!f.exists() || f.length() == 0) writeDefault(f, null);
        }
    }

    /** Creates the guest lock config, migrating a v3 host-overlay PIN if one existed. */
    static synchronized void ensureConfig(Context c, File root) {
        synchronized (LOCK) {
            File f = conf(root);
            if (!f.exists() || f.length() == 0) {
                SharedPreferences p = c.getSharedPreferences("ultra", Context.MODE_PRIVATE);
                String oldHash = p.getString("lock_pin_hash", null);
                String oldSalt = p.getString("lock_pin_salt", null);
                writeDefault(f, oldHash != null && !oldHash.isEmpty() ? new String[]{oldSalt, oldHash} : null);
                if (oldHash != null && !oldHash.isEmpty()) {
                    p.edit().putBoolean("lock_enabled", true).apply();
                }
            }
        }
    }

    private static void writeDefault(File f, String[] migrated) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("enabled", "1");
        if (migrated != null) {
            m.put("pin_salt", migrated[0] == null ? "idroid" : migrated[0]);
            m.put("pin_hash", migrated[1]);
        } else {
            String salt = randomHex(16);
            m.put("pin_salt", salt);
            m.put("pin_hash", hash(salt, DEFAULT_PIN));
        }
        m.put("face_enabled", "0");
        m.put("face_ready", "0");
        writeMap(f, m);
    }

    private static Map<String, String> readMap(File root) {
        ensureConfig(root);
        Map<String, String> m = new LinkedHashMap<>();
        byte[] raw = readBytes(conf(root));
        if (raw == null) return m;
        String text = new String(raw, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) m.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
        }
        return m;
    }

    private static void writeMap(File f, Map<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        writeText(f, sb.toString());
    }

    static boolean isEnabled(File root) {
        synchronized (LOCK) {
            return !"0".equals(readMap(root).get("enabled"));
        }
    }

    static void setEnabled(File root, boolean enabled) {
        synchronized (LOCK) {
            Map<String, String> m = readMap(root);
            m.put("enabled", enabled ? "1" : "0");
            writeMap(conf(root), m);
        }
    }

    static boolean hasPin(File root) {
        synchronized (LOCK) {
            String h = readMap(root).get("pin_hash");
            return h != null && !h.isEmpty();
        }
    }

    static boolean verifyPin(File root, String pin) {
        if (pin == null) return false;
        synchronized (LOCK) {
            Map<String, String> m = readMap(root);
            String salt = m.get("pin_salt");
            String expect = m.get("pin_hash");
            if (expect == null || expect.isEmpty()) return DEFAULT_PIN.equals(pin);
            String sal = salt == null ? "idroid" : salt;
            if (expect.equalsIgnoreCase(hash(sal, pin))) return true;
            // v3 host-overlay LockGate used SHA-256(salt + pin) without the colon; accept it once
            // so upgrading keeps the PIN the user already set.
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                String legacy = hex(md.digest((sal + pin).getBytes(StandardCharsets.UTF_8)));
                return expect.equalsIgnoreCase(legacy);
            } catch (Exception e) {
                return false;
            }
        }
    }

    static void setPin(File root, String pin) {
        if (pin == null || pin.isEmpty()) return;
        synchronized (LOCK) {
            Map<String, String> m = readMap(root);
            String salt = randomHex(16);
            m.put("enabled", "1");
            m.put("pin_salt", salt);
            m.put("pin_hash", hash(salt, pin));
            writeMap(conf(root), m);
        }
    }

    static boolean faceReady(File root) {
        synchronized (LOCK) {
            Map<String, String> m = readMap(root);
            return "1".equals(m.get("face_enabled")) && "1".equals(m.get("face_ready"));
        }
    }

    static void setFaceReady(File root, boolean ready) {
        synchronized (LOCK) {
            Map<String, String> m = readMap(root);
            m.put("face_ready", ready ? "1" : "0");
            // Enrollment toggle also enables use of Face ID for unlock.
            m.put("face_enabled", ready ? "1" : "0");
            writeMap(conf(root), m);
        }
    }

    /** Called when Android locks or the power button turns the host screen off. */
    static void requestHostLock(File root) {
        synchronized (LOCK) {
            if (!isEnabled(root)) return;
            dir(root).mkdirs();
            // Marker keeps the guest Face ID loop paused while the host panel is off/locked.
            writeText(file(root, HOST_LOCK_ACTIVE), "1\n");
            writeText(file(root, STATE), "locked\n");
            writeText(file(root, HOST_LOCK_REQ), "1\n");
        }
    }

    static void clearHostLockActive(File root) {
        synchronized (LOCK) {
            File f = file(root, HOST_LOCK_ACTIVE);
            if (f.exists()) f.delete();
        }
    }

    static boolean isGuestLocked(File root) {
        synchronized (LOCK) {
            String s = readText(file(root, STATE));
            return s != null && s.trim().startsWith("locked");
        }
    }

    static String describe(Context c) {
        File root = guestRoot(c);
        boolean enabled = isEnabled(root);
        boolean face = faceReady(root) && FaceLite.hasTemplate(c);
        String guest = isGuestLocked(root) ? "iOS 当前：已锁定" : "iOS 当前：已解锁";
        return (enabled ? "原生 iOS 锁屏已启用" : "原生 iOS 锁屏已关闭（上滑直接进入）")
                + " · " + guest
                + " · 4~8 位密码在系统锁屏生效（初始 123456，可在 iOS 设置修改/关闭）"
                + " · " + (face ? "2D 面容已启用" : "2D 面容未启用");
    }

    static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        RNG.nextBytes(b);
        return hex(b);
    }

    static String hash(String salt, String pin) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return hex(md.digest((salt + ":" + pin).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    static byte[] readBytes(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 1 << 20)];
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            if (off == buf.length) return buf;
            byte[] out = new byte[off];
            System.arraycopy(buf, 0, out, 0, off);
            return out;
        } catch (IOException e) {
            return null;
        }
    }

    static String readText(File f) {
        byte[] b = readBytes(f);
        return b == null ? null : new String(b, StandardCharsets.UTF_8);
    }

    static void writeText(File f, String text) {
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) dir.mkdirs();
        File tmp = new File(dir, f.getName() + ".tmp." + android.os.Process.myPid());
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            return;
        }
        if (!tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(f);
        }
    }
}
