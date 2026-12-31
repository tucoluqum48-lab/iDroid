package dev.idroid.panel;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/* JADX INFO: loaded from: /tmp/ff120x/classes.dex */
final class FaceV4 {
    private static final int ALL_SLOTS = 43;
    private static final int CENTER_SLOTS = 3;
    private static final float DEFAULT_THRESHOLD = 0.58f;
    private static final int DET_SLOTS = 16;
    private static final int DIM = 1600;
    private static final int ENROLL_FRAMES = 6;
    private static final int EXTRA_CENTER_SLOTS = 24;
    static final String FILE = "face_templates_v4.bin";
    private static final long FRAME_INTERVAL_MS = 120;
    private static final int GRID = 40;
    private static final int HOG_DIM = 128;
    private static final int LBP_BINS = 59;
    private static final int LBP_CELLS = 4;
    private static final int LBP_DIM = 944;
    private static final int MAGIC = 1178818100;
    private static final long SETTLE_MS = 320;
    private static final int SLOT_COUNT = 19;
    private static final int TIMEOUT_MS = 4200;
    private static final int VEC = 2672;
    private static final int VERIFY_FRAMES = 7;
    private static final float[] CENTER_SCALES = {0.55f, 0.68f, 0.82f};
    private static final float[] DET_SCALES = {0.9f, 1.08f};
    private static final float[] EXTRA_OFFSETS = {-0.14f, 0.0f, 0.14f};
    private static final AtomicBoolean busy = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int[] LBP_MAP = buildLbpMap();

    private interface FramesCb {
        void done(List<float[][]> list, String str);
    }

    private FaceV4() {
    }

    private static File templateFile(Context context) {
        return new File(context.getFilesDir(), FILE);
    }

    private static int[] buildLbpMap() {
        int[] iArr = new int[256];
        int i = 0;
        for (int i2 = 0; i2 < 256; i2++) {
            int i3 = 0;
            int i4 = 0;
            while (i3 < 8) {
                int i5 = (i2 >> i3) & 1;
                i3++;
                if (i5 != ((i2 >> (i3 & VERIFY_FRAMES)) & 1)) {
                    i4++;
                }
            }
            if (i4 <= 2) {
                iArr[i2] = i;
                i++;
            } else {
                iArr[i2] = -1;
            }
        }
        if (i <= 58) {
            for (int i6 = 0; i6 < 256; i6++) {
                if (iArr[i6] < 0) {
                    iArr[i6] = 58;
                }
            }
            return iArr;
        }
        throw new IllegalStateException("uniform LBP overflow " + i);
    }

    static boolean hasTemplate(Context context) {
        try {
            return loadTemplates(templateFile(context)) != null;
        } catch (IOException e) {
            return false;
        }
    }

    static void clear(Context context) {
        templateFile(context).delete();
        try {
            Context applicationContext = context.getApplicationContext();
            context.getSharedPreferences("ultra", 0).edit().remove("face_threshold").apply();
            if (applicationContext != null) {
                applicationContext.getSharedPreferences("ultra", 0).edit().remove("face_threshold").apply();
            }
        } catch (Throwable th) {
        }
    }

    static void enroll(final Context context, final FaceLite.Callback callback) {
        capture(context, ENROLL_FRAMES, true, new FramesCb() { // from class: dev.idroid.panel.FaceV4.3
            @Override // dev.idroid.panel.FaceV4.FramesCb
            public final void done(List list, String str) {
                FaceV4.lambda$enroll$0(callback, context, list, str);
            }
        });
    }

    static /* synthetic */ void lambda$enroll$0(FaceLite.Callback callback, Context context, List list, String str) {
        if (list == null || list.isEmpty()) {
            post(callback, false, str == null ? "未检测到可用画面" : str, 0.0f);
            return;
        }
        float[][] fArr = (float[][]) Array.newInstance((Class<?>) Float.TYPE, SLOT_COUNT, VEC);
        int[] iArr = new int[SLOT_COUNT];
        Iterator it = list.iterator();
        while (it.hasNext()) {
            float[][] fArr2 = (float[][]) it.next();
            if (fArr2 != null) {
                for (int i = 0; i < SLOT_COUNT && i < fArr2.length; i++) {
                    float[] fArr3 = fArr2[i];
                    if (fArr3 != null) {
                        iArr[i] = iArr[i] + 1;
                        float[] fArr4 = fArr[i];
                        for (int i2 = 0; i2 < VEC; i2++) {
                            fArr4[i2] = fArr4[i2] + fArr3[i2];
                        }
                    }
                }
            }
        }
        float[][] fArr5 = new float[SLOT_COUNT][];
        int i3 = 0;
        for (int i4 = 0; i4 < SLOT_COUNT; i4++) {
            if (iArr[i4] >= 2) {
                float[] fArr6 = new float[VEC];
                float f = 1.0f / iArr[i4];
                for (int i5 = 0; i5 < VEC; i5++) {
                    fArr6[i5] = fArr[i4][i5] * f;
                }
                normalizeParts(fArr6);
                fArr5[i4] = fArr6;
                i3++;
            }
        }
        boolean z = false;
        for (int i6 = DET_SLOTS; i6 < SLOT_COUNT; i6++) {
            if (fArr5[i6] != null) {
                z = true;
            }
        }
        if (!z || i3 < 2) {
            post(callback, false, "画面不够清晰，请正对手机再试", 0.0f);
            return;
        }
        try {
            saveTemplates(context, fArr5);
            new File(context.getFilesDir(), "face_templates_v2.bin").delete();
            FaceV3.clear(context);
            context.getSharedPreferences("ultra", 0).edit().remove("face_threshold").putBoolean("face_enabled", true).apply();
            debug(context, "enroll ok slots=" + i3 + " center=" + z);
            post(callback, true, "高精度面容已录入（" + i3 + " 组模板）", 1.0f);
        } catch (IOException e) {
            post(callback, false, "保存模板失败", 0.0f);
        }
    }

    static void verify(final Context context, final FaceLite.Callback callback) {
        try {
            final float[][] fArrLoadTemplates = loadTemplates(templateFile(context));
            if (fArrLoadTemplates == null) {
                post(callback, false, "未录入高精度面容模板", 0.0f);
            } else {
                capture(context, VERIFY_FRAMES, false, new FramesCb() { // from class: dev.idroid.panel.FaceV4.6
                    @Override // dev.idroid.panel.FaceV4.FramesCb
                    public final void done(List list, String str) {
                        FaceV4.lambda$verify$1(callback, fArrLoadTemplates, context, list, str);
                    }
                });
            }
        } catch (IOException e) {
            post(callback, false, "未录入高精度面容模板", 0.0f);
        }
    }

    static /* synthetic */ void lambda$verify$1(FaceLite.Callback callback, float[][] fArr, Context context, List list, String str) {
        if (list == null || list.isEmpty()) {
            if (str == null) {
                str = "未检测到人脸";
            }
            post(callback, false, str, 0.0f);
            return;
        }
        ArrayList arrayList = new ArrayList();
        Iterator it = list.iterator();
        while (it.hasNext()) {
            float[][] fArr2 = (float[][]) it.next();
            if (fArr2 != null) {
                float fMax = 0.0f;
                for (int i = 0; i < DET_SLOTS; i++) {
                    if (fArr[i] != null) {
                        int i2 = i ^ 1;
                        if (i2 < DET_SLOTS && fArr2[i2] != null) {
                            fMax = Math.max(fMax, similarity(fArr[i], fArr2[i2]));
                        }
                        if (fArr2[i] != null) {
                            fMax = Math.max(fMax, similarity(fArr[i], fArr2[i]));
                        }
                    }
                }
                for (int i3 = DET_SLOTS; i3 < SLOT_COUNT; i3++) {
                    if (fArr[i3] != null) {
                        for (int i4 = DET_SLOTS; i4 < fArr2.length; i4++) {
                            if (fArr2[i4] != null) {
                                fMax = Math.max(fMax, similarity(fArr[i3], fArr2[i4]));
                            }
                        }
                    }
                }
                if (fMax > 0.0f) {
                    arrayList.add(Float.valueOf(fMax));
                }
            }
        }
        if (arrayList.isEmpty()) {
            post(callback, false, "未检测到可用人脸", 0.0f);
            return;
        }
        Collections.sort(arrayList, Collections.reverseOrder());
        int size = arrayList.size();
        float fFloatValue = ((Float) arrayList.get(0)).floatValue();
        float fFloatValue2 = size > 1 ? ((Float) arrayList.get(1)).floatValue() : fFloatValue;
        float f = (fFloatValue + fFloatValue2) * 0.5f;
        float fThreshold = threshold(context);
        boolean z = f >= fThreshold;
        debug(context, String.format(Locale.US, "verify ok=%s score=%.3f best=%.3f second=%.3f thr=%.2f frames=%d", Boolean.valueOf(z), Float.valueOf(f), Float.valueOf(fFloatValue), Float.valueOf(fFloatValue2), Float.valueOf(fThreshold), Integer.valueOf(size)));
        post(callback, z, String.format(Locale.US, "相似度 %.3f（阈值 %.2f）", Float.valueOf(f), Float.valueOf(fThreshold)), f);
    }

    private static float threshold(Context context) {
        return Math.max(0.52f, Math.min(context.getSharedPreferences("ultra", 0).getFloat("face_threshold", DEFAULT_THRESHOLD), 0.6f));
    }

    private static void post(final FaceLite.Callback callback, final boolean z, final String str, final float f) {
        if (callback != null) {
            MAIN.post(new Runnable() { // from class: dev.idroid.panel.FaceV4.0
                @Override // java.lang.Runnable
                public final void run() {
                    callback.done(z, str, f);
                }
            });
        }
    }

    private static void debug(Context context, String str) {
        try {
            FileOutputStream fileOutputStream = new FileOutputStream(new File(context.getFilesDir(), "face-debug.log"), true);
            try {
                fileOutputStream.write((System.currentTimeMillis() + " " + str + "\n").getBytes(StandardCharsets.UTF_8));
                fileOutputStream.close();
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

    private static void saveTemplates(Context context, float[][] fArr) throws IOException {
        File fileTemplateFile = templateFile(context);
        File file = new File(context.getFilesDir(), "face_templates_v4.bin.tmp");
        DataOutputStream dataOutputStream = new DataOutputStream(new FileOutputStream(file));
        try {
            dataOutputStream.writeInt(MAGIC);
            dataOutputStream.writeInt(GRID);
            dataOutputStream.writeInt(SLOT_COUNT);
            for (int i = 0; i < SLOT_COUNT; i++) {
                float[] fArr2 = fArr[i];
                if (fArr2 == null) {
                    dataOutputStream.writeInt(0);
                    for (int i2 = 0; i2 < VEC; i2++) {
                        dataOutputStream.writeFloat(0.0f);
                    }
                } else {
                    dataOutputStream.writeInt(1);
                    for (int i3 = 0; i3 < VEC; i3++) {
                        dataOutputStream.writeFloat(fArr2[i3]);
                    }
                }
            }
            dataOutputStream.close();
            if (!file.renameTo(fileTemplateFile)) {
                if (fileTemplateFile.exists()) {
                    fileTemplateFile.delete();
                }
                if (!file.renameTo(fileTemplateFile)) {
                    throw new IOException("rename failed");
                }
            }
        } catch (Throwable th) {
            try {
                dataOutputStream.close();
            } catch (Throwable th2) {
                th.addSuppressed(th2);
            }
            throw th;
        }
    }

    private static float[][] loadTemplates(File file) throws IOException {
        if (!file.isFile() || file.length() != 203160) {
            return null;
        }
        float[][] fArr = new float[SLOT_COUNT][];
        DataInputStream dataInputStream = new DataInputStream(new FileInputStream(file));
        try {
            if (dataInputStream.readInt() != MAGIC || dataInputStream.readInt() != GRID || dataInputStream.readInt() != SLOT_COUNT) {
                throw new IOException("bad header");
            }
            int i = 0;
            for (int i2 = 0; i2 < SLOT_COUNT; i2++) {
                int i3 = dataInputStream.readInt();
                float[] fArr2 = new float[VEC];
                float f = 0.0f;
                for (int i4 = 0; i4 < VEC; i4++) {
                    fArr2[i4] = dataInputStream.readFloat();
                    if (!Float.isFinite(fArr2[i4])) {
                        throw new IOException("bad float");
                    }
                    f += fArr2[i4] * fArr2[i4];
                }
                if (i3 != 0 && f > 1.0E-6f) {
                    fArr[i2] = fArr2;
                    i++;
                }
            }
            if (i == 0) {
                dataInputStream.close();
                return null;
            }
            dataInputStream.close();
            return fArr;
        } catch (Throwable th) {
            try {
                dataInputStream.close();
            } catch (Throwable th2) {
                th.addSuppressed(th2);
            }
            throw th;
        }
    }

    private static void capture(final Context context, final int i, final boolean z, final FramesCb framesCb) {
        if (!busy.compareAndSet(false, true)) {
            if (framesCb != null) {
                framesCb.done(null, "相机忙，请稍后重试");
                return;
            }
            return;
        }
        final boolean[] zArr = new boolean[1];
        final Camera[] cameraArr = new Camera[1];
        final ArrayList arrayList = new ArrayList();
        final HandlerThread handlerThread = new HandlerThread("face-cam");
        handlerThread.start();
        final Handler handler = new Handler(handlerThread.getLooper());
        final Runnable runnable = new Runnable() { // from class: dev.idroid.panel.FaceV4.1
            @Override // java.lang.Runnable
            public final void run() {
                FaceV4.finish(framesCb, zArr, cameraArr, arrayList, handlerThread, "相机超时");
            }
        };
        handler.post(new Runnable() { // from class: dev.idroid.panel.FaceV4.2
            @Override // java.lang.Runnable
            public final void run() {
                FaceV4.lambda$capture$6(cameraArr, context, z, zArr, arrayList, i, framesCb, handlerThread, handler, runnable);
            }
        });
    }

    static /* synthetic */ void lambda$capture$6(final Camera[] cameraArr, final Context context, boolean z, final boolean[] zArr, final List list, final int i, final FramesCb framesCb, final HandlerThread handlerThread, Handler handler, Runnable runnable) {
        int i2;
        boolean z2;
        try {
            Camera.CameraInfo cameraInfo = new Camera.CameraInfo();
            int i3 = 0;
            while (true) {
                if (i3 >= Camera.getNumberOfCameras()) {
                    i3 = -1;
                    break;
                }
                Camera.getCameraInfo(i3, cameraInfo);
                if (cameraInfo.facing == 1) {
                    break;
                } else {
                    i3++;
                }
            }
            if (i3 < 0) {
                i3 = 0;
            }
            Camera cameraOpen = Camera.open(i3);
            cameraArr[0] = cameraOpen;
            Camera.Parameters parameters = cameraOpen.getParameters();
            Camera.Size previewSize = null;
            try {
                for (Camera.Size size : parameters.getSupportedPreviewSizes()) {
                    int iAbs = Math.abs(size.width - 480) + Math.abs(size.height - 360);
                    if (previewSize == null || iAbs < Math.abs(previewSize.width - 480) + Math.abs(previewSize.height - 360)) {
                        previewSize = size;
                    }
                }
                if (previewSize != null) {
                    parameters.setPreviewSize(previewSize.width, previewSize.height);
                }
            } catch (Throwable th) {
            }
            try {
                parameters.setPreviewFormat(17);
            } catch (Throwable th2) {
            }
            try {
                parameters.setAutoExposureLock(false);
            } catch (Throwable th3) {
            }
            try {
                parameters.setAutoWhiteBalanceLock(false);
            } catch (Throwable th4) {
            }
            try {
                int maxNumDetectedFaces = parameters.getMaxNumDetectedFaces();
                z2 = maxNumDetectedFaces > 0;
                i2 = maxNumDetectedFaces;
            } catch (Throwable th5) {
                i2 = 0;
                z2 = false;
            }
            try {
                cameraOpen.setParameters(parameters);
            } catch (Throwable th6) {
            }
            final float[] fArr = {-1.0f, -1.0f, 0.0f};
            if (z2) {
                try {
                    cameraOpen.setFaceDetectionListener(new Camera.FaceDetectionListener() { // from class: dev.idroid.panel.FaceV4.4
                        @Override // android.hardware.Camera.FaceDetectionListener
                        public final void onFaceDetection(Camera.Face[] faceArr, Camera camera) {
                            FaceV4.lambda$capture$4(fArr, faceArr, camera);
                        }
                    });
                } catch (Throwable th7) {
                }
            }
            if (previewSize == null) {
                previewSize = cameraOpen.getParameters().getPreviewSize();
            }
            final int i4 = previewSize.width;
            final int i5 = previewSize.height;
            final boolean[] zArr2 = new boolean[1];
            final boolean[] zArr3 = new boolean[1];
            debug(context, "capture " + i4 + "x" + i5 + " faceDetect=" + z2 + " maxFaces=" + i2 + (z ? " enroll" : " verify"));
            try {
                cameraOpen.setPreviewTexture(new SurfaceTexture(0));
            } catch (Throwable th8) {
            }
            final long jUptimeMillis = SystemClock.uptimeMillis();
            final long[] jArr = {0};
            cameraOpen.setPreviewCallback(new Camera.PreviewCallback() { // from class: dev.idroid.panel.FaceV4.5
                @Override // android.hardware.Camera.PreviewCallback
                public final void onPreviewFrame(byte[] bArr, Camera camera) {
                    FaceV4.lambda$capture$5(zArr, jUptimeMillis, zArr3, i4, i5, context, jArr, fArr, zArr2, list, i, framesCb, cameraArr, handlerThread, bArr, camera);
                }
            });
            cameraOpen.startPreview();
            if (z2) {
                try {
                    cameraOpen.startFaceDetection();
                } catch (Throwable th9) {
                }
            }
            handler.postDelayed(runnable, 4200L);
        } catch (Throwable th10) {
            finish(framesCb, zArr, cameraArr, list, handlerThread, "相机不可用：" + th10.getClass().getSimpleName());
        }
    }

    static /* synthetic */ void lambda$capture$4(float[] fArr, Camera.Face[] faceArr, Camera camera) {
        if (faceArr == null || faceArr.length == 0) {
            return;
        }
        Camera.Face face = null;
        int i = -1;
        for (Camera.Face face2 : faceArr) {
            if (face2 != null && face2.rect != null) {
                Rect rect = face2.rect;
                int iMax = Math.max(1, rect.width()) * Math.max(1, rect.height());
                if (iMax > i) {
                    face = face2;
                    i = iMax;
                }
            }
        }
        if (face == null) {
            return;
        }
        Rect rect2 = face.rect;
        float f = ((rect2.left + rect2.right) / 4000.0f) + 0.5f;
        float f2 = ((rect2.top + rect2.bottom) / 4000.0f) + 0.5f;
        float fMax = Math.max(Math.abs(rect2.right - rect2.left), Math.abs(rect2.bottom - rect2.top)) / 2000.0f;
        if (f < 0.02f || f > 0.98f || f2 < 0.02f || f2 > 0.98f) {
            return;
        }
        fArr[0] = clamp(f, 0.02f, 0.98f);
        fArr[1] = clamp(f2, 0.02f, 0.98f);
        fArr[2] = clamp(fMax, 0.12f, 0.98f);
    }

    static /* synthetic */ void lambda$capture$5(boolean[] zArr, long j, boolean[] zArr2, int i, int i2, Context context, long[] jArr, float[] fArr, boolean[] zArr3, List list, int i3, FramesCb framesCb, Camera[] cameraArr, HandlerThread handlerThread, byte[] bArr, Camera camera) {
        boolean z;
        int iMin;
        if (zArr[0]) {
            return;
        }
        try {
            long jUptimeMillis = SystemClock.uptimeMillis();
            if (jUptimeMillis - j < SETTLE_MS) {
                return;
            }
            if (!zArr2[0]) {
                zArr2[0] = true;
                long j2 = 0;
                int i4 = 0;
                for (int i5 = 0; i5 < i * i2; i5 += 64) {
                    j2 += (long) (bArr[i5] & 255);
                    i4++;
                }
                if (i4 > 0 && j2 / i4 < 62.0f) {
                    try {
                        Camera.Parameters parameters = camera.getParameters();
                        int maxExposureCompensation = parameters.getMaxExposureCompensation();
                        int exposureCompensation = parameters.getExposureCompensation();
                        if (maxExposureCompensation > 0 && (iMin = Math.min(maxExposureCompensation, Math.max(1, Math.round(maxExposureCompensation * 0.75f)))) != exposureCompensation) {
                            parameters.setExposureCompensation(iMin);
                            camera.setParameters(parameters);
                            debug(context, "low light exposureComp " + exposureCompensation + " -> " + iMin);
                        }
                    } catch (Throwable th) {
                    }
                }
            }
            if (jUptimeMillis - jArr[0] < FRAME_INTERVAL_MS) {
                return;
            }
            float[][] fArrDescriptors = descriptors(bArr, i, i2, fArr);
            int length = fArrDescriptors.length;
            int i6 = 0;
            while (true) {
                if (i6 >= length) {
                    z = false;
                    break;
                } else {
                    if (fArrDescriptors[i6] != null) {
                        z = true;
                        break;
                    }
                    i6++;
                }
            }
            if (z) {
                if (fArrDescriptors[DET_SLOTS] != null) {
                    zArr3[0] = true;
                }
                jArr[0] = jUptimeMillis;
                synchronized (list) {
                    list.add(fArrDescriptors);
                }
                if (list.size() >= i3) {
                    finish(framesCb, zArr, cameraArr, list, handlerThread, null);
                }
            }
        } catch (Throwable th2) {
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void finish(FramesCb framesCb, boolean[] zArr, Camera[] cameraArr, List<float[][]> list, HandlerThread handlerThread, String str) {
        ArrayList arrayList;
        synchronized (zArr) {
            if (zArr[0]) {
                return;
            }
            zArr[0] = true;
            try {
                if (cameraArr[0] != null) {
                    try {
                        cameraArr[0].setPreviewCallback(null);
                    } catch (Throwable th) {
                    }
                    try {
                        cameraArr[0].stopFaceDetection();
                    } catch (Throwable th2) {
                    }
                    try {
                        cameraArr[0].stopPreview();
                    } catch (Throwable th3) {
                    }
                    try {
                        cameraArr[0].release();
                    } catch (Throwable th4) {
                    }
                    cameraArr[0] = null;
                }
            } catch (Throwable th5) {
            }
            if (handlerThread != null) {
                try {
                    handlerThread.quit();
                } catch (Throwable th6) {
                }
            }
            busy.set(false);
            synchronized (list) {
                arrayList = new ArrayList(list);
            }
            if (framesCb != null) {
                ArrayList arrayList2 = arrayList.isEmpty() ? null : arrayList;
                if (!arrayList.isEmpty()) {
                    str = null;
                }
                framesCb.done(arrayList2, str);
            }
        }
    }

    private static float[][] descriptors(byte[] bArr, int i, int i2, float[] fArr) {
        int i3;
        int i4;
        int i5 = i;
        int i6 = i2;
        int i7 = i5 + 1;
        int[] iArr = new int[(i6 + 1) * i7];
        for (int i8 = 0; i8 < i6; i8++) {
            int i9 = i8 * i5;
            int i10 = 0;
            for (int i11 = 0; i11 < i5; i11++) {
                i10 += bArr[i9 + i11] & 255;
                iArr[((i8 + 1) * i7) + i11 + 1] = iArr[(i8 * i7) + i11 + 1] + i10;
            }
        }
        float[][] fArr2 = new float[ALL_SLOTS][];
        int iMin = Math.min(i, i2);
        if (!(fArr != null && fArr[2] > 0.01f)) {
            i3 = 1;
        } else {
            float f = fArr[0];
            float f2 = fArr[1];
            int iMax = Math.max(80, Math.round(iMin * clamp(fArr[2] * 1.55f, 0.4f, 0.98f)));
            int i12 = iMax > iMin ? iMin : iMax;
            float f3 = 1.0f - f2;
            float f4 = 1.0f - f;
            i3 = 1;
            int i13 = 0;
            float[][] fArr3 = {new float[]{f, f2}, new float[]{f3, f}, new float[]{f4, f3}, new float[]{f2, f4}, new float[]{f4, f2}, new float[]{f, f3}, new float[]{f2, f}, new float[]{f3, f4}};
            int i14 = 0;
            while (i14 < 8) {
                int i15 = i13;
                while (i15 < DET_SCALES.length) {
                    int iMax2 = Math.max(80, Math.min(iMin, Math.round(i12 * DET_SCALES[i15])));
                    float f5 = iMax2 / 2.0f;
                    int i16 = i13;
                    fArr2[(DET_SCALES.length * i14) + i15] = feature(iArr, i5, i6, i7, Math.max(i16, Math.min(i5 - iMax2, Math.round((fArr3[i14][i13] * i5) - f5))), Math.max(i16, Math.min(i6 - iMax2, Math.round((fArr3[i14][1] * i6) - f5))), iMax2);
                    i15++;
                    i5 = i;
                    i6 = i2;
                    i13 = 0;
                }
                i14++;
                i5 = i;
                i6 = i2;
                i13 = 0;
            }
            iArr = iArr;
        }
        int i17 = 0;
        while (true) {
            i4 = 3;
            if (i17 >= 3) {
                break;
            }
            int iMax3 = Math.max(80, Math.min(iMin, Math.round(iMin * CENTER_SCALES[i17])));
            fArr2[i17 + DET_SLOTS] = feature(iArr, i, i2, i7, (i - iMax3) / 2, (i2 - iMax3) / 2, iMax3);
            i17++;
        }
        int i18 = SLOT_COUNT;
        int i19 = 0;
        while (i19 < i4) {
            int iMax4 = Math.max(80, Math.min(iMin, Math.round(iMin * CENTER_SCALES[i19])));
            int i20 = 0;
            while (i20 < i4) {
                int i21 = i18;
                int i22 = 0;
                while (i22 < i4) {
                    int i23 = i3;
                    if (i22 != i23 || i20 != i23) {
                        int i24 = iMax4 / 2;
                        fArr2[i21] = feature(iArr, i, i2, i7, Math.max(0, Math.min(i - iMax4, ((i / 2) + Math.round(EXTRA_OFFSETS[i22] * i)) - i24)), Math.max(0, Math.min(i2 - iMax4, ((i2 / 2) + Math.round(EXTRA_OFFSETS[i20] * i2)) - i24)), iMax4);
                        i21++;
                    }
                    i22++;
                    i = i;
                    i2 = i2;
                    i4 = 3;
                    i3 = 1;
                }
                i20++;
                i = i;
                i2 = i2;
                i18 = i21;
                i4 = 3;
                i3 = 1;
            }
            i19++;
            i4 = 3;
            i3 = 1;
        }
        return fArr2;
    }

    private static float[] feature(int[] iArr, int i, int i2, int i3, int i4, int i5, int i6) {
        float[] fArr = new float[DIM];
        float f = Float.MAX_VALUE;
        float f2 = -3.4028235E38f;
        int i7 = 0;
        double d = 0.0d;
        while (true) {
            if (i7 >= GRID) {
                break;
            }
            long j = i6;
            int i8 = i5 + ((int) ((((long) i7) * j) / 40));
            int i9 = i7 + 1;
            int i10 = i7;
            int iMin = i5 + ((int) ((((long) i9) * j) / 40));
            if (iMin <= i8) {
                iMin = Math.min(i2, i8 + 1);
            }
            int i11 = 0;
            for (int i12 = GRID; i11 < i12; i12 = GRID) {
                float[] fArr2 = fArr;
                int i13 = i4 + ((int) ((((long) i11) * j) / 40));
                int i14 = i11 + 1;
                int iMin2 = i4 + ((int) ((((long) i14) * j) / 40));
                if (iMin2 <= i13) {
                    iMin2 = Math.min(i, i13 + 1);
                }
                int i15 = iMin * i3;
                int i16 = i8 * i3;
                float fMax = (((iArr[i15 + iMin2] - iArr[i16 + iMin2]) - iArr[i15 + i13]) + iArr[i16 + i13]) / Math.max(1, (iMin2 - i13) * (iMin - i8));
                fArr2[(i10 * GRID) + i11] = fMax;
                float f3 = f;
                d += (double) fMax;
                f = fMax < f3 ? fMax : f3;
                if (fMax > f2) {
                    f2 = fMax;
                }
                fArr = fArr2;
                i11 = i14;
            }
            i7 = i9;
        }
        float[] fArr3 = fArr;
        if (d / 1600.0d < 4.0d || f2 - f < 6.0f) {
            return null;
        }
        int[] iArr2 = new int[64];
        for (int i17 = 0; i17 < DIM; i17++) {
            int iBin64 = bin64(fArr3[i17]);
            iArr2[iBin64] = iArr2[iBin64] + 1;
        }
        float[] fArr4 = new float[64];
        int i18 = 0;
        for (int i19 = 0; i19 < 64; i19++) {
            i18 += iArr2[i19];
            fArr4[i19] = (i18 / 1600.0f) * 255.0f;
        }
        float[] fArr5 = new float[DIM];
        int i20 = 0;
        for (int i21 = DIM; i20 < i21; i21 = DIM) {
            fArr5[i20] = fArr4[bin64(fArr3[i20])];
            i20++;
        }
        double[] dArr = new double[1681];
        double[] dArr2 = new double[1681];
        int i22 = 0;
        while (true) {
            if (i22 >= GRID) {
                break;
            }
            int i23 = 0;
            double d2 = 0.0d;
            double d3 = 0.0d;
            for (int i24 = GRID; i23 < i24; i24 = GRID) {
                float f4 = fArr5[(i22 * GRID) + i23];
                d2 += (double) f4;
                d3 += (double) (f4 * f4);
                int i25 = ((i22 + 1) * 41) + i23 + 1;
                int i26 = (i22 * 41) + i23 + 1;
                dArr[i25] = dArr[i26] + d2;
                dArr2[i25] = dArr2[i26] + d3;
                i23++;
            }
            i22++;
        }
        float[] fArr6 = new float[DIM];
        int i27 = 0;
        double d4 = 0.0d;
        while (true) {
            int i28 = GRID;
            if (i27 >= GRID) {
                break;
            }
            int i29 = 0;
            int iMax = Math.max(0, i27 - 3);
            int iMin3 = Math.min(GRID, i27 + 4);
            int i30 = 0;
            while (i30 < i28) {
                int iMax2 = Math.max(i29, i30 - 3);
                int iMin4 = Math.min(i28, i30 + 4);
                int i31 = iMin3 * 41;
                int i32 = i31 + iMin4;
                int i33 = iMax * 41;
                int i34 = i33 + iMin4;
                int i35 = i31 + iMax2;
                int i36 = i33 + iMax2;
                double d5 = (iMin3 - iMax) * (iMin4 - iMax2);
                double d6 = (((dArr[i32] - dArr[i34]) - dArr[i35]) + dArr[i36]) / d5;
                double dMax = Math.max(0.0d, ((((dArr2[i32] - dArr2[i34]) - dArr2[i35]) + dArr2[i36]) / d5) - (d6 * d6));
                int i37 = (i27 * GRID) + i30;
                float fMax2 = Math.max(-2.5f, Math.min(2.5f, (float) ((((double) fArr5[i37]) - d6) / Math.sqrt(dMax + 12.0d))));
                fArr6[i37] = fMax2;
                d4 += (double) (fMax2 * fMax2);
                i30++;
                dArr2 = dArr2;
                i28 = GRID;
                i29 = 0;
            }
            i27++;
        }
        if (d4 < 0.001d) {
            return null;
        }
        double d7 = 1.0d;
        float fSqrt = (float) (1.0d / Math.sqrt(d4));
        for (int i38 = 0; i38 < DIM; i38++) {
            fArr6[i38] = fArr6[i38] * fSqrt;
        }
        float[] fArr7 = new float[HOG_DIM];
        for (int i39 = 1; i39 < 39; i39++) {
            for (int i40 = 1; i40 < 39; i40++) {
                int i41 = (i39 * GRID) + i40;
                float f5 = fArr5[i41 + 1] - fArr5[i41 - 1];
                float f6 = fArr5[((i39 + 1) * GRID) + i40] - fArr5[((i39 - 1) * GRID) + i40];
                float fSqrt2 = (float) Math.sqrt((f5 * f5) + (f6 * f6));
                if (fSqrt2 >= 0.001f) {
                    float fAtan2 = (float) Math.atan2(f6, f5);
                    if (fAtan2 < 0.0f) {
                        fAtan2 += 3.1415927f;
                    }
                    int iMin5 = ((((i39 / 10) * 4) + (i40 / 10)) * 8) + Math.min(VERIFY_FRAMES, (int) ((fAtan2 / 3.1415927f) * 8.0f));
                    fArr7[iMin5] = fArr7[iMin5] + fSqrt2;
                }
            }
        }
        double d8 = 0.0d;
        for (int i42 = 0; i42 < HOG_DIM; i42++) {
            float f7 = fArr7[i42];
            d8 += (double) (f7 * f7);
        }
        if (d8 > 1.0E-4d) {
            float fSqrt3 = (float) (1.0d / Math.sqrt(d8));
            for (int i43 = 0; i43 < HOG_DIM; i43++) {
                fArr7[i43] = fArr7[i43] * fSqrt3;
            }
        }
        float[] fArr8 = new float[LBP_DIM];
        for (int i44 = 1; i44 < 39; i44++) {
            int i45 = 1;
            while (i45 < 39) {
                int i46 = (i44 * GRID) + i45;
                int i47 = (int) fArr5[i46];
                int i48 = ((i44 - 1) * GRID) + i45;
                double d9 = d7;
                int i49 = ((int) fArr5[i48 + (-1)]) >= i47 ? 1 : 0;
                if (((int) fArr5[i48]) >= i47) {
                    i49 |= 2;
                }
                if (((int) fArr5[i48 + 1]) >= i47) {
                    i49 |= 4;
                }
                if (((int) fArr5[i46 + 1]) >= i47) {
                    i49 |= 8;
                }
                int i50 = ((i44 + 1) * GRID) + i45;
                if (((int) fArr5[i50 + 1]) >= i47) {
                    i49 |= DET_SLOTS;
                }
                if (((int) fArr5[i50]) >= i47) {
                    i49 |= 32;
                }
                if (((int) fArr5[i50 - 1]) >= i47) {
                    i49 |= 64;
                }
                if (((int) fArr5[i46 - 1]) >= i47) {
                    i49 |= HOG_DIM;
                }
                int i51 = ((((i44 / 10) * 4) + (i45 / 10)) * LBP_BINS) + LBP_MAP[i49];
                fArr8[i51] = fArr8[i51] + 1.0f;
                i45++;
                d7 = d9;
            }
        }
        double d10 = d7;
        double d11 = 0.0d;
        for (int i52 = 0; i52 < LBP_DIM; i52++) {
            float f8 = fArr8[i52];
            d11 += (double) (f8 * f8);
        }
        if (d11 > 1.0E-4d) {
            float fSqrt4 = (float) (d10 / Math.sqrt(d11));
            for (int i53 = 0; i53 < LBP_DIM; i53++) {
                fArr8[i53] = fArr8[i53] * fSqrt4;
            }
        }
        float[] fArr9 = new float[VEC];
        System.arraycopy(fArr6, 0, fArr9, 0, DIM);
        System.arraycopy(fArr7, 0, fArr9, DIM, HOG_DIM);
        System.arraycopy(fArr8, 0, fArr9, 1728, LBP_DIM);
        return fArr9;
    }

    private static int bin64(float f) {
        return Math.max(0, Math.min(63, (int) ((f * 63.0f) / 255.0f)));
    }

    private static void normalizeParts(float[] fArr) {
        normalize(fArr, 0, DIM);
        normalize(fArr, DIM, HOG_DIM);
        normalize(fArr, 1728, LBP_DIM);
    }

    private static void normalize(float[] fArr, int i, int i2) {
        double d = 0.0d;
        for (int i3 = 0; i3 < i2; i3++) {
            int i4 = i + i3;
            d += (double) (fArr[i4] * fArr[i4]);
        }
        if (d < 1.0E-8d) {
            return;
        }
        float fSqrt = (float) (1.0d / Math.sqrt(d));
        for (int i5 = 0; i5 < i2; i5++) {
            int i6 = i + i5;
            fArr[i6] = fArr[i6] * fSqrt;
        }
    }

    private static float similarity(float[] fArr, float[] fArr2) {
        int i;
        float fMaxCorr = maxCorr(fArr, fArr2, 2);
        int i2 = DIM;
        float f = 0.0f;
        while (true) {
            if (i2 >= 1728) {
                break;
            }
            f += fArr[i2] * fArr2[i2];
            i2++;
        }
        float fMax = Math.max(0.0f, Math.min(1.0f, f));
        float f2 = 0.0f;
        for (i = 1728; i < VEC; i++) {
            f2 += fArr[i] * fArr2[i];
        }
        return Math.max(0.0f, Math.min(1.0f, (fMaxCorr * 0.5f) + (fMax * 0.18f) + (Math.max(0.0f, Math.min(1.0f, f2)) * 0.32f)));
    }

    private static float maxCorr(float[] fArr, float[] fArr2, int i) {
        int i2 = -i;
        float f = -1.0f;
        for (int i3 = i2; i3 <= i; i3++) {
            int i4 = 0;
            int iMax = Math.max(0, -i3);
            int iMin = Math.min(GRID, 40 - i3);
            int i5 = i2;
            while (i5 <= i) {
                int iMax2 = Math.max(i4, -i5);
                int iMin2 = Math.min(GRID, 40 - i5);
                float f2 = 0.0f;
                float f3 = 0.0f;
                float f4 = 0.0f;
                for (int i6 = iMax; i6 < iMin; i6++) {
                    int i7 = i6 * GRID;
                    int i8 = (i6 + i3) * GRID;
                    for (int i9 = iMax2; i9 < iMin2; i9++) {
                        float f5 = fArr[i7 + i9];
                        float f6 = fArr2[i8 + i9 + i5];
                        f4 += f5 * f6;
                        f2 += f5 * f5;
                        f3 += f6 * f6;
                    }
                }
                if (f2 > 1.0E-4f && f3 > 1.0E-4f) {
                    float fSqrt = f4 / ((float) Math.sqrt(f2 * f3));
                    if (fSqrt > f) {
                        f = fSqrt;
                    }
                }
                i5++;
                i4 = 0;
            }
        }
        return Math.max(0.0f, f);
    }

    private static float clamp(float f, float f2, float f3) {
        return Math.max(f2, Math.min(f3, f));
    }
}
