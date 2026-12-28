// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.util.Log;

import java.io.Closeable;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.util.function.IntSupplier;

/**
 * Where the phone's linear actuator ends: iOS's haptics, which it plays as a waveform on an
 * audio device (guest/audio). Android has no way to play a waveform on a motor, so this finds
 * the events in it (HapticDetector) and plays those (Haptics). The app listens while it is on
 * the screen; the guest's driver connects each time iOS starts the actuator (open_haptic in
 * kernel/bsd.cpp) and sends a record each IO cycle: 16-bit samples, 48 kHz, one channel.
 */
final class HapticLink implements Closeable {

    private void dbg(String s) {
        try (java.io.FileOutputStream f = new java.io.FileOutputStream(
                new java.io.File(app.getFilesDir(), "haptic-debug.log"), true)) {
            f.write((SystemClock.uptimeMillis() + " " + s + "\n").getBytes());
        } catch (Throwable ignored) { }
    }
    private static final String TAG = "iDroidHaptic";
    private static final int RATE = 48000;
    private static final int STOPPED_MS = 100;  // without a record: iOS stopped the actuator
    private static final int STARTED_MS = 3000;  // of the Home Screen: iOS has started

    private final Context app;
    private final LocalSocket bound;
    private final LocalServerSocket listener;
    private final DelayedSink sink;
    private volatile boolean closed;
    private final java.util.Set<LocalSocket> peers =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    private static HapticLink live;

    /**
     * The process-wide haptic link: iOS keeps playing haptics (a notification's vibration,
     * ...) while the panel is in the background, so the link must outlive the Activity, as
     * AudioLink does. stopLive() is called when the guest system ends.
     */
    static synchronized HapticLink obtain(Context c, IntSupplier audioLatencyMs) {
        if (live != null && live.closed) live = null;
        if (live == null) live = open(c, audioLatencyMs);
        return live;
    }

    static synchronized void stopLive() {
        if (live != null) live.close();
        live = null;
    }

    /** Null for macOS (its audio driver has no actuator) or if the socket cannot be made. */
    static HapticLink open(Context c, IntSupplier audioLatencyMs) {
        Device device = Device.current(c);
        if (device == Device.MAC) return null;
        try {
            return new HapticLink(c, device.home(c), audioLatencyMs);
        } catch (IOException e) {
            Log.w(TAG, "cannot serve haptics", e);
            return null;
        }
    }

    private HapticLink(Context c, File home, IntSupplier audioLatencyMs) throws IOException {
        app = c.getApplicationContext();
        File path = new File(home, "haptic.sock");  // beside the root: where ikernel looks
        path.delete();  // only here: as this link closes, the next one's may be there
        bound = new LocalSocket(LocalSocket.SOCKET_SEQPACKET);
        try {
            bound.bind(new LocalSocketAddress(path.getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
            listener = new LocalServerSocket(bound.getFileDescriptor());
        } catch (IOException e) {
            bound.close();
            throw e;
        }
        sink = new DelayedSink(() -> Haptics.of(app), audioLatencyMs);
        Thread t = new Thread(this::serve, "haptic-link");
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            shutdown(bound.getFileDescriptor());  // ends accept()
            for (LocalSocket p : peers) shutdown(p.getFileDescriptor());
        }
        sink.close();
    }

    private static void shutdown(FileDescriptor fd) {
        try { Os.shutdown(fd, OsConstants.SHUT_RDWR); } catch (ErrnoException ignored) { }
    }

    private void serve() {
        try {
            while (!closed) {
                LocalSocket accepted = listener.accept();
                if (accepted == null) continue;
                boolean ours = false;
                try {
                    ours = accepted.getPeerCredentials().getUid() == android.os.Process.myUid();
                } catch (Exception ignored) { }
                if (!ours) {
                    try { accepted.close(); } catch (IOException ignored) { }
                    continue;
                }
                // More than one iOS process keeps the actuator open at once (SpringBoard and the
                // app whose keyboard is up, say): one connection per thread so a live one does
                // not block the others in the listen backlog.
                final LocalSocket peer = accepted;
                dbg("accept");
                peers.add(peer);
                Thread t = new Thread(() -> {
                    try {
                        play(peer.getFileDescriptor());
                    } catch (ErrnoException e) {
                        Log.w(TAG, "haptic link", e);
                    } finally {
                        peers.remove(peer);
                        try { peer.close(); } catch (IOException ignored) { }
                    }
                }, "haptic-link");
                t.setPriority(Thread.MAX_PRIORITY - 1);
                t.start();
            }
        } catch (IOException e) {
            if (!closed) Log.w(TAG, "haptic link closed", e);
        } finally {
            try { listener.close(); } catch (IOException ignored) { }
            try { bound.close(); } catch (IOException ignored) { }
        }
    }

    /** One connection's haptics, until it ends. Records arriving before the Home Screen
     *  guard opens are read and discarded as they come (never queued for playback), and
     *  detection starts fresh from the first record after the guard; a 30 s deadline stops
     *  a boot that never reaches the guard from pinning this thread on the connection. */
    private static final long KEY_DEDUPE_MS = 70;
    private static final long UI_DEDUPE_MS = 35;
    private static long lastKeyMs;
    private static long lastUiMs;

    private static boolean tag8(byte[] b, String tag) {
        for (int i = 0; i < 8; i++) if (b[i] != (byte) tag.charAt(i)) return false;
        return true;
    }

    private static AudioTrack clickTrack;
    private static boolean clickFailed;

    /** Keyboard click fallback: iOS's own keyboard sound is not output on this guest, so one
     *  is synthesized here and played when libidroid_haptic reports a key press (FFKBD001). */
    private static synchronized void click() {
        try {
            if (clickTrack == null) {
                if (clickFailed) return;
                int sr = 48000;
                int n = 864;  // 18 ms
                short[] pcm = new short[n];
                java.util.Random rnd = new java.util.Random(7);
                for (int i = 0; i < n; i++) {
                    double t = i / (double) sr;
                    double env = Math.exp(-t / 0.0035);
                    double s = 0.55 * Math.sin(2 * Math.PI * 2600 * t) + 0.45 * (rnd.nextDouble() * 2 - 1);
                    pcm[i] = (short) (s * env * 14000);
                }
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
                AudioTrack t = new AudioTrack.Builder()
                        .setAudioAttributes(attrs)
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sr)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setBufferSizeInBytes(pcm.length * 2)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build();
                t.write(pcm, 0, pcm.length);
                clickTrack = t;
            }
            clickTrack.stop();
            clickTrack.reloadStaticData();
            clickTrack.play();
        } catch (Throwable e) {
            clickFailed = true;
        }
    }

    private void play(FileDescriptor fd) throws ErrnoException {
        HapticDetector detector = null;
        long deadline = System.currentTimeMillis() + 30_000;
        byte[] record = new byte[1 << 14];  // an IO cycle is 256 samples, 4096 at most
        StructPollfd poll = new StructPollfd();
        poll.fd = fd;
        poll.events = (short) OsConstants.POLLIN;
        try {
            while (!closed) {
                if (detector == null) {
                    if (HomeReady.isSince(app, STARTED_MS))
                        detector = new HapticDetector(RATE, sink);
                    else if (System.currentTimeMillis() > deadline) return;
                }
                int timeout = detector != null ? (detector.active() ? STOPPED_MS : -1) : 200;
                if (detector != null && detector.awaitingAttack()) timeout = 16; // three 256-frame cycles
                if (Os.poll(new StructPollfd[] {poll}, timeout) == 0) {
                    if (detector != null) detector.end();
                    continue;
                }
                int n = Os.read(fd, record, 0, record.length);
                if (n <= 0) return;
                if (n >= 8) dbg("read " + n + " " + new String(record, 0, 8));
                // FruitFrame's libidroid_haptic tags its records with an 8-byte magic before
                // the 16-bit mono PCM ("FFHAPTIC" for system feedback, "FFKBD001" for a key).
                if (n >= 8 && tag8(record, "FFNTF001")) { sink.buzz(true); continue; }
                if (n >= 8 && tag8(record, "FFCALL01")) { sink.buzz(false); continue; }
                boolean keyPressed = n >= 8 && tag8(record, "FFKBD001");
                boolean uiHaptic = n >= 8 && tag8(record, "FFHAPTIC");
                // FruitFrame 1.2.0 drops repeats: a key's feedback within 70 ms and a UI
                // haptic within 35 ms of the last one do not buzz again.
                long nowMs = SystemClock.uptimeMillis();
                if (keyPressed) {
                    if (nowMs - lastKeyMs < KEY_DEDUPE_MS) continue;
                    lastKeyMs = nowMs;
                } else if (uiHaptic) {
                    if (nowMs - lastUiMs < UI_DEDUPE_MS) continue;
                    lastUiMs = nowMs;
                }
                if (n >= 8 && (uiHaptic || keyPressed)) {
                    System.arraycopy(record, 8, record, 0, n - 8);
                    n -= 8;
                    if (n <= 0) { if (keyPressed) click(); continue; }
                }
                if (keyPressed) click();
                // A record read while the guard was still closed may already postdate
                // readiness (the poll above spanned it): start detection on it instead
                // of discarding the first post-guard record.
                if (detector == null && HomeReady.isSince(app, STARTED_MS))
                    detector = new HapticDetector(RATE, sink);
                if (detector != null) detector.feed(record, n);
            }
        } catch (java.io.InterruptedIOException e) {
            // The connection ends with it.
        } finally {
            if (detector != null) detector.end();
        }
    }

    // Use one queue for taps and both edges of a vibration. A falling audio delay must
    // never let a stop overtake its start. Equal deadlines run in insertion order.
    static final class DelayedSink implements HapticDetector.Sink, Closeable {
        private HapticDetector.Sink target;  // guarded by this
        private final IntSupplier delayMs;
        private final HandlerThread thread = new HandlerThread("haptic-sync");
        private final Handler handler;
        private long lastDeadline;
        private long sustainDelay = -1;
        private boolean closed;

        DelayedSink(java.util.function.Supplier<HapticDetector.Sink> factory, IntSupplier delayMs) {
            this.delayMs = delayMs;
            thread.start();
            handler = new Handler(thread.getLooper());
            // Probe the vibrator on the playback queue, before the first event.
            // Do not hold the monitor over Binder calls: close() can race startup.
            handler.post(() -> {
                HapticDetector.Sink ready;
                try {
                    ready = factory.get();
                } catch (RuntimeException e) {
                    Log.w(TAG, "cannot initialize haptics", e);
                    return;
                }
                synchronized (this) {
                    if (!closed) target = ready;
                }
            });
        }

        @Override
        public synchronized boolean separateAttacks() {
            return target != null && target.separateAttacks();
        }

        private synchronized void dispatch(Runnable action, boolean sustain) {
            if (closed) return;
            long now = SystemClock.uptimeMillis();
            long delay = sustain && sustainDelay >= 0 ? sustainDelay : delayMs.getAsInt();
            lastDeadline = Math.max(lastDeadline, now + delay);
            // A vibration can outlast its sound. Keep the start's effective offset
            // through all strength changes and the end, even when audio goes idle.
            if (sustain && sustainDelay < 0) sustainDelay = lastDeadline - now;
            handler.postAtTime(() -> {
                synchronized (this) {
                    if (!closed && target != null) action.run();
                }
            }, lastDeadline);
        }

        private long lastBuzzAt;

        /** iOS's notification and ring vibrations the phone dylib tags (FFNTF001 / FFCALL01):
         *  a two-pulse buzz for a notification and four pulses for a ringing call, with the
         *  bounds FruitFrame uses to keep a storm of records from buzzing again and again. */
        synchronized void buzz(boolean notification) {
            long now = SystemClock.uptimeMillis();
            if (now - lastBuzzAt < (notification ? 650 : 900)) return;
            lastBuzzAt = now;
            if (notification) {
                pulse(0.82f, 190f, 0);
                pulse(0.58f, 170f, 150);
            } else {
                pulse(0.88f, 190f, 0);
                pulse(0.56f, 170f, 220);
                pulse(0.88f, 190f, 480);
                pulse(0.56f, 170f, 700);
            }
        }

        private void pulse(float strength, float hz, long delayMs) {
            handler.postDelayed(() -> {
                synchronized (this) {
                    if (!closed && target != null) target.tap(strength, hz);
                }
            }, delayMs);
        }

        @Override
        public void tap(float strength, float hz) {
            dispatch(() -> target.tap(strength, hz), false);
        }

        @Override
        public void sustain(float strength, float hz) {
            dispatch(() -> target.sustain(strength, hz), true);
        }

        @Override
        public synchronized void sustainEnd() {
            dispatch(() -> target.sustainEnd(), true);
            sustainDelay = -1;
        }

        @Override
        public synchronized void close() {
            closed = true;
            thread.quit();
            if (target != null) target.sustainEnd();
        }
    }
}
