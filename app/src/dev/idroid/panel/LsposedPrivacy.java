// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import java.io.File;

/**
 * Enables the embedded classic Xposed module (dev.idroid.panel / PrivacyXposed) in
 * LSPosed/Vector scope com.android.systemui, without the user tapping through the manager.
 * Supports both the SQLite scope DB and the older modules.list text file; if LSPosed isn't
 * installed the RRO + DeviceConfig fallbacks still apply.
 */
final class LsposedPrivacy {
    private static final String TAG = "iDroidPrivacy";
    private static final String PKG = "dev.idroid.panel";
    private static final String TARGET = "com.android.systemui";
    private static final String DB = "/data/adb/lspd/config/modules_config.db";
    private static final String LIST = "/data/adb/lspd/config/modules.list";

    private LsposedPrivacy() { }

    static boolean detected() {
        RootShell.Result r = RootShell.run(
                "for d in /data/adb/lspd /data/adb/modules/zygisk_lsposed "
                        + "/data/adb/modules/zygisk_vector /data/adb/modules/riru_lsposed "
                        + "/data/adb/modules/lsposed; do [ -e \"$d\" ] && echo \"$d\"; done",
                4000);
        return r.out.contains("/data/adb/");
    }

    static String enable(Context c) {
        if (!detected()) return "NO_LSPOSED";
        File db = new File(c.getCacheDir(), "ultra_lsp_modules_config.db");
        //noinspection ResultOfMethodCallIgnored
        db.delete();
        RootShell.Result cp = RootShell.run(
                "mkdir -p /data/adb/lspd/config; cp -f " + RootShell.q(DB) + " "
                        + RootShell.q(db.getPath()) + " && chmod 666 " + RootShell.q(db.getPath())
                        + "; [ -f " + RootShell.q(DB + "-wal") + " ] && cp -f " + RootShell.q(DB + "-wal") + " "
                        + RootShell.q(db.getPath() + "-wal") + " && chmod 666 " + RootShell.q(db.getPath() + "-wal")
                        + "; [ -f " + RootShell.q(DB + "-shm") + " ] && cp -f " + RootShell.q(DB + "-shm") + " "
                        + RootShell.q(db.getPath() + "-shm") + " && chmod 666 " + RootShell.q(db.getPath() + "-shm") + "; true",
                8000);
        if (!cp.ok() || db.length() < 32) {
            // Older/partial LSPosed: only the modules.list exists.
            RootShell.run("grep -qxF " + RootShell.q(PKG) + " " + RootShell.q(LIST)
                    + " 2>/dev/null || echo " + RootShell.q(PKG) + " >> " + RootShell.q(LIST), 5000);
            return "LSPOSED_LIST_ONLY";
        }
        SQLiteDatabase sdb = null;
        boolean wrote = false;
        try {
            sdb = SQLiteDatabase.openDatabase(db.getPath(), null, SQLiteDatabase.OPEN_READWRITE);
            String apk = c.getPackageCodePath().replace("'", "''");
            sdb.beginTransaction();
            try {
                sdb.execSQL("INSERT OR REPLACE INTO modules(module_pkg_name, apk_path, enabled, auto_include) "
                        + "VALUES ('" + PKG + "', '" + apk + "', 1, 0)");
                sdb.execSQL("INSERT OR IGNORE INTO scope(mid, app_pkg_name, user_id) "
                        + "SELECT mid, '" + TARGET + "', 0 FROM modules WHERE module_pkg_name='" + PKG + "'");
                sdb.setTransactionSuccessful();
                wrote = true;
            } catch (Throwable t) {
                Log.w(TAG, "LSPosed DB schema fallback", t);
            } finally {
                try { sdb.endTransaction(); } catch (Throwable ignored) { }
            }
            try (android.database.Cursor cur = sdb.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
                if (cur != null) cur.moveToFirst();
            } catch (Throwable ignored) { }
        } catch (Throwable t) {
            Log.w(TAG, "LSPosed DB open failed", t);
        } finally {
            if (sdb != null) try { sdb.close(); } catch (Throwable ignored) { }
        }
        if (!wrote) {
            RootShell.run("grep -qxF " + RootShell.q(PKG) + " " + RootShell.q(LIST)
                    + " 2>/dev/null || echo " + RootShell.q(PKG) + " >> " + RootShell.q(LIST), 5000);
            //noinspection ResultOfMethodCallIgnored
            db.delete();
            return "LSPOSED_DB_UNSUPPORTED";
        }
        RootShell.Result r = RootShell.run(
                "cp -f " + RootShell.q(DB) + " " + RootShell.q(DB + ".ultra-bak") + " 2>/dev/null; "
                        + "if cp -f " + RootShell.q(db.getPath()) + " " + RootShell.q(DB)
                        + " && chown 0:0 " + RootShell.q(DB) + " && chmod 600 " + RootShell.q(DB)
                        + " && (restorecon " + RootShell.q(DB) + " 2>/dev/null || true); then "
                        + "if [ -f " + RootShell.q(db.getPath() + "-wal") + " ]; then "
                        + "cp -f " + RootShell.q(db.getPath() + "-wal") + " " + RootShell.q(DB + "-wal")
                        + " && chown 0:0 " + RootShell.q(DB + "-wal") + " && chmod 600 " + RootShell.q(DB + "-wal")
                        + " && (restorecon " + RootShell.q(DB + "-wal") + " 2>/dev/null || true); else rm -f " + RootShell.q(DB + "-wal") + "; fi; "
                        + "rm -f " + RootShell.q(DB + "-shm") + "; echo DB_OK; else "
                        + "[ -f " + RootShell.q(DB + ".ultra-bak") + " ] && cp -f " + RootShell.q(DB + ".ultra-bak") + " " + RootShell.q(DB) + "; echo DB_FAIL; fi; "
                        + "grep -qxF " + RootShell.q(PKG) + " " + RootShell.q(LIST)
                        + " 2>/dev/null || echo " + RootShell.q(PKG) + " >> " + RootShell.q(LIST) + "; "
                        + "pkill -f com.android.systemui 2>/dev/null; true",
                10000);
        //noinspection ResultOfMethodCallIgnored
        new File(db.getPath() + "-wal").delete();
        //noinspection ResultOfMethodCallIgnored
        new File(db.getPath() + "-shm").delete();
        //noinspection ResultOfMethodCallIgnored
        db.delete();
        if (!r.out.contains("DB_OK")) return "LSPOSED_DB_WRITE_FAILED";
        return r.timedOut ? "LSPOSED_ENABLED_SLOW" : "LSPOSED_ENABLED";
    }
}
