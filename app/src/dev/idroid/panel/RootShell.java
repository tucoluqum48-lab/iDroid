package dev.idroid.panel;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Small, timeout-safe root shell helper used by the Ultra features. */
final class RootShell {
    static final class Result {
        final int code;
        final String out;
        final boolean timedOut;

        Result(int code, String out, boolean timedOut) {
            this.code = code;
            this.out = out == null ? "" : out.trim();
            this.timedOut = timedOut;
        }

        boolean ok() {
            return code == 0 && !timedOut;
        }
    }

    private static volatile Boolean available;
    private static volatile String suOutput = "";

    private RootShell() { }

    static boolean available() {
        Boolean known = available;
        if (known != null) return known;
        synchronized (RootShell.class) {
            known = available;
            if (known != null) return known;
            Result r = run("id", 5000);
            boolean ok = r.ok() && r.out.contains("uid=0");
            suOutput = r.out;
            available = ok;
            return ok;
        }
    }

    static Boolean cached() {
        return available;
    }

    static void reset() {
        synchronized (RootShell.class) {
            available = null;
            suOutput = "";
        }
    }

    static String suOutput() {
        return suOutput;
    }

    static Result run(String script, int timeoutMs) {
        return run(new String[]{"su", "-c", script}, timeoutMs);
    }

    static Result run(String[] command, int timeoutMs) {
        Process p = null;
        try {
            p = new ProcessBuilder(command).redirectErrorStream(true).start();
            final InputStream in = p.getInputStream();
            final ByteArrayOutputStream buf = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                byte[] b = new byte[4096];
                try {
                    int n;
                    while ((n = in.read(b)) > 0) {
                        if (buf.size() < 1024 * 1024) buf.write(b, 0, n);
                    }
                } catch (Exception ignored) {
                }
            }, "ultra-root-reader");
            reader.setDaemon(true);
            reader.start();
            boolean done = p.waitFor(Math.max(500, timeoutMs), TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroyForcibly();
                try { p.waitFor(400, TimeUnit.MILLISECONDS); } catch (Exception ignored) { }
                return new Result(-1, buf.toString(), true);
            }
            reader.join(300);
            String out = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            return new Result(p.exitValue(), out, false);
        } catch (Exception e) {
            if (p != null) p.destroyForcibly();
            return new Result(-1, e.toString(), false);
        }
    }

    /** Single-quote a value for sh. */
    static String q(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }
}