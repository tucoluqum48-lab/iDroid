package dev.idroid.panel;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/* JADX INFO: loaded from: /tmp/ff120x/classes.dex */
final class FaceV3 {
    private static final int BASE_SCALE = 1;
    private static final float DEFAULT_THRESHOLD = 0.55f;
    private static final int DIM = 1024;
    private static final int ENROLL_FRAMES = 4;
    static final String FILE = "face_templates_v3.bin";
    private static final long FRAME_INTERVAL_MS = 140;
    private static final int GRID = 32;
    private static final int HOG_DIM = 128;
    private static final int MAGIC = 1178818099;
    private static final int MAX_TEMPLATES = 12;
    private static final long SETTLE_MS = 220;
    private static final int TIMEOUT_MS = 3300;
    private static final int VEC = 1152;
    private static final int VERIFY_FRAMES = 4;
    private static final float[] SCALES = {0.88f, 1.0f, 1.12f};
    private static final AtomicBoolean busy = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private interface FramesCb {
        void done(List<float[][]> list, String str);
    }

    private FaceV3() {
    }

    private static File templateFile(Context context) {
        return new File(context.getFilesDir(), FILE);
    }

    static boolean hasTemplate(Context context) {
        return isValid(templateFile(context));
    }

    private static boolean isValid(File file) {
        if (!file.isFile() || file.length() < 4620 || file.length() > 55308) {
            return false;
        }
        try {
            loadTemplates(file);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static void clear(Context context) {
        templateFile(context).delete();
    }

    static void enroll(final Context context, final FaceLite.Callback callback) {
        capture(context, 4, new FramesCb() { // from class: dev.idroid.panel.FaceV3.5
            @Override // dev.idroid.panel.FaceV3.FramesCb
            public final void done(List list, String str) {
                FaceV3.lambda$enroll$0(callback, context, list, str);
            }
        });
    }

    static /* synthetic */ void lambda$enroll$0(FaceLite.Callback callback, Context context, List list, String str) {
        if (list == null || list.isEmpty()) {
            if (str == null) {
                str = "未检测到可用画面";
            }
            post(callback, false, str, 0.0f);
            return;
        }
        ArrayList arrayList = new ArrayList();
        Iterator it = list.iterator();
        while (it.hasNext()) {
            float[][] fArr = (float[][]) it.next();
            if (fArr != null) {
                for (int i = 0; i < 3; i++) {
                    int length = (SCALES.length * i) + 1;
                    if (length < fArr.length && fArr[length] != null && arrayList.size() < MAX_TEMPLATES) {
                        arrayList.add(fArr[length]);
                    }
                }
            }
        }
        if (arrayList.size() < 2) {
            post(callback, false, "画面不够清晰，请正对手机再试", 0.0f);
            return;
        }
        try {
            saveTemplates(context, arrayList);
            new File(context.getFilesDir(), "face_templates_v2.bin").delete();
            context.getSharedPreferences("ultra", 0).edit().remove("face_threshold").putBoolean("face_enabled", true).apply();
            post(callback, true, "高精度面容已录入（" + arrayList.size() + " 个模板）", 1.0f);
        } catch (IOException e) {
            post(callback, false, "保存模板失败", 0.0f);
        }
    }

    static void verify(final Context context, final FaceLite.Callback callback) {
        try {
            final List<float[]> listLoadTemplates = loadTemplates(templateFile(context));
            if (listLoadTemplates == null || listLoadTemplates.isEmpty()) {
                post(callback, false, "未录入高精度面容模板", 0.0f);
            } else {
                capture(context, 4, new FramesCb() { // from class: dev.idroid.panel.FaceV3.0
                    @Override // dev.idroid.panel.FaceV3.FramesCb
                    public final void done(List list, String str) {
                        FaceV3.lambda$verify$1(callback, listLoadTemplates, context, list, str);
                    }
                });
            }
        } catch (IOException e) {
            post(callback, false, "未录入高精度面容模板", 0.0f);
        }
    }

    static /* synthetic */ void lambda$verify$1(FaceLite.Callback callback, List list, Context context, List list2, String str) {
        float fFloatValue;
        if (list2 == null || list2.isEmpty()) {
            if (str == null) {
                str = "未检测到人脸";
            }
            post(callback, false, str, 0.0f);
            return;
        }
        ArrayList arrayList = new ArrayList();
        Iterator it = list2.iterator();
        while (it.hasNext()) {
            float[][] fArr = (float[][]) it.next();
            if (fArr != null) {
                float f = 0.0f;
                for (float[] fArr2 : fArr) {
                    if (fArr2 != null) {
                        Iterator it2 = list.iterator();
                        while (it2.hasNext()) {
                            float fSimilarity = similarity((float[]) it2.next(), fArr2);
                            if (fSimilarity > f) {
                                f = fSimilarity;
                            }
                        }
                    }
                }
                if (f > 0.0f) {
                    arrayList.add(Float.valueOf(f));
                }
            }
        }
        if (arrayList.isEmpty()) {
            post(callback, false, "未检测到可用人脸", 0.0f);
            return;
        }
        Collections.sort(arrayList);
        int size = arrayList.size();
        if (size % 2 == 1) {
            fFloatValue = ((Float) arrayList.get(size / 2)).floatValue();
        } else {
            int i = size / 2;
            fFloatValue = 0.5f * (((Float) arrayList.get(i - 1)).floatValue() + ((Float) arrayList.get(i)).floatValue());
        }
        float fThreshold = threshold(context);
        post(callback, fFloatValue >= fThreshold, String.format(Locale.US, "相似度 %.3f（阈值 %.2f）", Float.valueOf(fFloatValue), Float.valueOf(fThreshold)), fFloatValue);
    }

    private static float threshold(Context context) {
        return context.getSharedPreferences("ultra", 0).getFloat("face_threshold", DEFAULT_THRESHOLD);
    }

    private static void post(final FaceLite.Callback callback, final boolean z, final String str, final float f) {
        if (callback != null) {
            MAIN.post(new Runnable() { // from class: dev.idroid.panel.FaceV3.6
                @Override // java.lang.Runnable
                public final void run() {
                    callback.done(z, str, f);
                }
            });
        }
    }

    private static void saveTemplates(Context context, List<float[]> list) throws IOException {
        File fileTemplateFile = templateFile(context);
        File file = new File(context.getFilesDir(), "face_templates_v3.bin.tmp");
        DataOutputStream dataOutputStream = new DataOutputStream(new FileOutputStream(file));
        try {
            dataOutputStream.writeInt(MAGIC);
            dataOutputStream.writeInt(GRID);
            dataOutputStream.writeInt(list.size());
            for (float[] fArr : list) {
                int i = 0;
                while (i < VEC) {
                    dataOutputStream.writeFloat(i < fArr.length ? fArr[i] : 0.0f);
                    i++;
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

    private static List<float[]> loadTemplates(File file) throws IOException {
        ArrayList arrayList = new ArrayList();
        DataInputStream dataInputStream = new DataInputStream(new FileInputStream(file));
        try {
            if (dataInputStream.readInt() != MAGIC) {
                throw new IOException("bad magic");
            }
            if (dataInputStream.readInt() != GRID) {
                throw new IOException("bad grid");
            }
            int i = dataInputStream.readInt();
            if (i < 1 || i > MAX_TEMPLATES) {
                throw new IOException("bad count");
            }
            for (int i2 = 0; i2 < i; i2++) {
                float[] fArr = new float[VEC];
                for (int i3 = 0; i3 < VEC; i3++) {
                    fArr[i3] = dataInputStream.readFloat();
                }
                arrayList.add(fArr);
            }
            if (dataInputStream.read() != -1) {
                throw new IOException("trailing bytes");
            }
            dataInputStream.close();
            return arrayList;
        } catch (Throwable th) {
            try {
                dataInputStream.close();
            } catch (Throwable th2) {
                th.addSuppressed(th2);
            }
            throw th;
        }
    }

    private static void capture(Context context, final int i, final FramesCb framesCb) {
        if (!busy.compareAndSet(false, true)) {
            if (framesCb != null) {
                framesCb.done(null, "相机忙，请稍后重试");
            }
        } else {
            final boolean[] zArr = new boolean[1];
            final Camera[] cameraArr = new Camera[1];
            final ArrayList arrayList = new ArrayList();
            final Runnable runnable = new Runnable() { // from class: dev.idroid.panel.FaceV3.1
                @Override // java.lang.Runnable
                public final void run() {
                    FaceV3.finish(framesCb, zArr, cameraArr, arrayList, "相机超时");
                }
            };
            MAIN.post(new Runnable() { // from class: dev.idroid.panel.FaceV3.2
                @Override // java.lang.Runnable
                public final void run() {
                    FaceV3.lambda$capture$6(cameraArr, zArr, arrayList, i, framesCb, runnable);
                }
            });
        }
    }

    static /* synthetic */ void lambda$capture$6(final Camera[] cameraArr, final boolean[] zArr, final List list, final int i, final FramesCb framesCb, Runnable runnable) {
        boolean z;
        try {
            Camera.CameraInfo cameraInfo = new Camera.CameraInfo();
            int i2 = 0;
            while (true) {
                if (i2 >= Camera.getNumberOfCameras()) {
                    i2 = -1;
                    break;
                }
                Camera.getCameraInfo(i2, cameraInfo);
                if (cameraInfo.facing == 1) {
                    break;
                } else {
                    i2++;
                }
            }
            if (i2 < 0) {
                i2 = 0;
            }
            Camera cameraOpen = Camera.open(i2);
            cameraArr[0] = cameraOpen;
            Camera.Parameters parameters = cameraOpen.getParameters();
            Camera.Size previewSize = null;
            try {
                for (Camera.Size size : parameters.getSupportedPreviewSizes()) {
                    int iAbs = Math.abs(size.width - 640) + Math.abs(size.height - 480);
                    if (previewSize == null || iAbs < Math.abs(previewSize.width - 640) + Math.abs(previewSize.height - 480)) {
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
                z = parameters.getMaxNumDetectedFaces() > 0;
            } catch (Throwable th5) {
                z = false;
            }
            try {
                cameraOpen.setParameters(parameters);
            } catch (Throwable th6) {
            }
            final float[] fArr = {-1.0f, -1.0f, 0.0f};
            if (z) {
                try {
                    cameraOpen.setFaceDetectionListener(new Camera.FaceDetectionListener() { // from class: dev.idroid.panel.FaceV3.3
                        @Override // android.hardware.Camera.FaceDetectionListener
                        public final void onFaceDetection(Camera.Face[] faceArr, Camera camera) {
                            FaceV3.lambda$capture$4(fArr, faceArr, camera);
                        }
                    });
                } catch (Throwable th7) {
                }
            }
            if (previewSize == null) {
                previewSize = cameraOpen.getParameters().getPreviewSize();
            }
            final int i3 = previewSize.width;
            final int i4 = previewSize.height;
            try {
                cameraOpen.setPreviewTexture(new SurfaceTexture(0));
            } catch (Throwable th8) {
            }
            final long jUptimeMillis = SystemClock.uptimeMillis();
            final long[] jArr = {0};
            cameraOpen.setPreviewCallback(new Camera.PreviewCallback() { // from class: dev.idroid.panel.FaceV3.4
                @Override // android.hardware.Camera.PreviewCallback
                public final void onPreviewFrame(byte[] bArr, Camera camera) {
                    FaceV3.lambda$capture$5(zArr, jUptimeMillis, jArr, i3, i4, fArr, list, i, framesCb, cameraArr, bArr, camera);
                }
            });
            cameraOpen.startPreview();
            if (z) {
                try {
                    cameraOpen.startFaceDetection();
                } catch (Throwable th9) {
                }
            }
            MAIN.postDelayed(runnable, 3300L);
        } catch (Throwable th10) {
            finish(framesCb, zArr, cameraArr, list, "相机不可用：" + th10.getClass().getSimpleName());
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
        if (f < 0.05f || f > 0.95f || f2 < 0.05f || f2 > 0.95f) {
            return;
        }
        fArr[0] = clamp(f, 0.05f, 0.95f);
        fArr[1] = clamp(f2, 0.05f, 0.95f);
        fArr[2] = clamp(fMax, 0.12f, 0.9f);
    }

    static /* synthetic */ void lambda$capture$5(boolean[] zArr, long j, long[] jArr, int i, int i2, float[] fArr, List list, int i3, FramesCb framesCb, Camera[] cameraArr, byte[] bArr, Camera camera) {
        boolean z;
        if (zArr[0]) {
            return;
        }
        try {
            long jUptimeMillis = SystemClock.uptimeMillis();
            if (jUptimeMillis - j >= SETTLE_MS && jUptimeMillis - jArr[0] >= FRAME_INTERVAL_MS) {
                float[][] fArrDescriptors = descriptors(bArr, i, i2, fArr);
                int length = fArrDescriptors.length;
                int i4 = 0;
                while (true) {
                    if (i4 >= length) {
                        z = false;
                        break;
                    } else {
                        if (fArrDescriptors[i4] != null) {
                            z = true;
                            break;
                        }
                        i4++;
                    }
                }
                if (z) {
                    jArr[0] = jUptimeMillis;
                    synchronized (list) {
                        list.add(fArrDescriptors);
                    }
                    if (list.size() >= i3) {
                        finish(framesCb, zArr, cameraArr, list, null);
                    }
                }
            }
        } catch (Throwable th) {
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void finish(FramesCb framesCb, boolean[] zArr, Camera[] cameraArr, List<float[][]> list, String str) {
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
        float fClamp;
        float f;
        float f2;
        float f3;
        float f4;
        int i3 = i;
        int i4 = i2;
        int i5 = i3 + 1;
        long[] jArr = new long[(i4 + 1) * i5];
        for (int i6 = 0; i6 < i4; i6++) {
            int i7 = i6 * i3;
            long j = 0;
            for (int i8 = 0; i8 < i3; i8++) {
                j += (long) (bArr[i7 + i8] & 255);
                jArr[((i6 + 1) * i5) + i8 + 1] = jArr[(i6 * i5) + i8 + 1] + j;
            }
        }
        if (!(fArr != null && fArr[2] > 0.01f)) {
            fClamp = 0.82f;
            f = 0.5f;
            f2 = 0.5f;
            f3 = 0.5f;
            f4 = 0.5f;
        } else {
            f = fArr[0];
            float f5 = fArr[1];
            f4 = 1.0f - f5;
            fClamp = clamp(fArr[2] * 1.38f, 0.56f, 0.92f);
            f3 = f5;
            f2 = f;
        }
        float[][] fArr2 = new float[SCALES.length * 3][];
        float[] fArr3 = {0.5f, f, f4};
        float[] fArr4 = {0.5f, f3, f2};
        float[] fArr5 = {0.82f, fClamp, fClamp};
        int i9 = 0;
        for (int i10 = 3; i9 < i10; i10 = 3) {
            int i11 = 0;
            while (i11 < SCALES.length) {
                int iMax = Math.max(64, Math.round(Math.min(i, i2) * fArr5[i9] * SCALES[i11]));
                if (iMax > Math.min(i, i2)) {
                    iMax = Math.min(i, i2);
                }
                int i12 = iMax;
                float f6 = i12 / 2.0f;
                fArr2[(SCALES.length * i9) + i11] = feature(jArr, i3, i4, i5, Math.max(0, Math.min(i3 - i12, Math.round((fArr3[i9] * i3) - f6))), Math.max(0, Math.min(i4 - i12, Math.round((fArr4[i9] * i4) - f6))), i12);
                i11++;
                i3 = i;
                i4 = i2;
            }
            i9++;
            i3 = i;
            i4 = i2;
        }
        return fArr2;
    }

    private static float[] feature(long[] jArr, int i, int i2, int i3, int i4, int i5, int i6) {
        int i7;
        float[] fArr = new float[DIM];
        float f = Float.MAX_VALUE;
        float f2 = -3.4028235E38f;
        int i8 = 0;
        double d = 0.0d;
        while (true) {
            if (i8 >= GRID) {
                break;
            }
            long j = i6;
            int i9 = i5 + ((int) ((((long) i8) * j) / 32));
            int i10 = i8 + 1;
            int i11 = i8;
            int iMin = i5 + ((int) ((((long) i10) * j) / 32));
            if (iMin <= i9) {
                iMin = Math.min(i2, i9 + 1);
            }
            int i12 = 0;
            for (int i13 = GRID; i12 < i13; i13 = GRID) {
                int i14 = i4 + ((int) ((((long) i12) * j) / 32));
                int i15 = i12 + 1;
                float[] fArr2 = fArr;
                int iMin2 = i4 + ((int) ((((long) i15) * j) / 32));
                if (iMin2 <= i14) {
                    iMin2 = Math.min(i, i14 + 1);
                }
                int i16 = iMin * i3;
                int i17 = i9 * i3;
                int i18 = iMin2;
                long j2 = ((jArr[i16 + iMin2] - jArr[i17 + iMin2]) - jArr[i16 + i14]) + jArr[i17 + i14];
                int i19 = i18 - i14;
                float f3 = f;
                float f4 = f2;
                long j3 = ((long) (iMin - i9)) * ((long) i19);
                float f5 = j3 > 0 ? j2 / j3 : 0.0f;
                fArr2[(i11 * GRID) + i12] = f5;
                d += (double) f5;
                f = f5 < f3 ? f5 : f3;
                f2 = f5 > f4 ? f5 : f4;
                i12 = i15;
                fArr = fArr2;
            }
            i8 = i10;
        }
        float[] fArr3 = fArr;
        if (d / 1024.0d < 10.0d) {
            return null;
        }
        float f6 = 8.0f;
        if (f2 - f < 8.0f) {
            return null;
        }
        int[] iArr = new int[64];
        int i20 = 0;
        while (true) {
            i7 = 1;
            if (i20 >= DIM) {
                break;
            }
            int iMax = Math.max(0, Math.min(63, (int) ((fArr3[i20] / 256.0f) * 64.0f)));
            iArr[iMax] = iArr[iMax] + 1;
            i20++;
        }
        float[] fArr4 = new float[64];
        int i21 = 0;
        for (int i22 = 0; i22 < 64; i22++) {
            i21 += iArr[i22];
            fArr4[i22] = (i21 / 1024.0f) * 255.0f;
        }
        float[] fArr5 = new float[DIM];
        int i23 = 0;
        for (int i24 = DIM; i23 < i24; i24 = DIM) {
            fArr5[i23] = fArr4[Math.max(0, Math.min(63, (int) ((fArr3[i23] / 256.0f) * 64.0f)))];
            i23++;
        }
        float[] fArr6 = new float[DIM];
        double d2 = 0.0d;
        int i25 = 0;
        while (true) {
            int i26 = GRID;
            if (i25 >= GRID) {
                break;
            }
            int i27 = 0;
            while (i27 < i26) {
                int i28 = 0;
                float f7 = 0.0f;
                float f8 = 0.0f;
                int i29 = -2;
                while (i29 <= 2) {
                    float f9 = f6;
                    int i30 = 0;
                    int iMax2 = Math.max(0, Math.min(31, i25 + i29));
                    int i31 = i7;
                    int i32 = -2;
                    while (i32 <= 2) {
                        float f10 = fArr5[(iMax2 * GRID) + Math.max(i30, Math.min(31, i27 + i32))];
                        f7 += f10;
                        f8 += f10 * f10;
                        i28++;
                        i32++;
                        i30 = 0;
                    }
                    i29++;
                    f6 = f9;
                    i7 = i31;
                }
                float f11 = f6;
                float f12 = i28;
                float f13 = f7 / f12;
                float fMax = Math.max(0.0f, (f8 / f12) - (f13 * f13));
                int i33 = (i25 * GRID) + i27;
                float fMax2 = Math.max(-2.6f, Math.min(2.6f, (fArr5[i33] - f13) / ((float) Math.sqrt(fMax + 10.0f))));
                fArr6[i33] = fMax2;
                d2 += (double) (fMax2 * fMax2);
                i27++;
                i26 = GRID;
                f6 = f11;
                i7 = i7;
            }
            i25++;
        }
        float f14 = f6;
        int i34 = i7;
        if (d2 < 0.001d) {
            return null;
        }
        float fSqrt = (float) (1.0d / Math.sqrt(d2));
        for (int i35 = 0; i35 < DIM; i35++) {
            fArr6[i35] = fArr6[i35] * fSqrt;
        }
        float[] fArr7 = new float[HOG_DIM];
        for (int i36 = i34; i36 < 31; i36++) {
            for (int i37 = i34; i37 < 31; i37++) {
                int i38 = (i36 * GRID) + i37;
                float f15 = fArr5[i38 + 1] - fArr5[i38 - 1];
                float f16 = fArr5[((i36 + 1) * GRID) + i37] - fArr5[((i36 - 1) * GRID) + i37];
                float fSqrt2 = (float) Math.sqrt((f15 * f15) + (f16 * f16));
                if (fSqrt2 >= 0.001f) {
                    float fAtan2 = (float) Math.atan2(f16, f15);
                    if (fAtan2 < 0.0f) {
                        fAtan2 += 3.1415927f;
                    }
                    int iMin3 = ((((i36 / 8) * 4) + (i37 / 8)) * 8) + Math.min(7, (int) ((fAtan2 / 3.1415927f) * f14));
                    fArr7[iMin3] = fArr7[iMin3] + fSqrt2;
                }
            }
        }
        double d3 = 0.0d;
        for (int i39 = 0; i39 < HOG_DIM; i39++) {
            float f17 = fArr7[i39];
            d3 += (double) (f17 * f17);
        }
        if (d3 > 1.0E-4d) {
            float fSqrt3 = (float) (1.0d / Math.sqrt(d3));
            for (int i40 = 0; i40 < HOG_DIM; i40++) {
                fArr7[i40] = fArr7[i40] * fSqrt3;
            }
        }
        float[] fArr8 = new float[VEC];
        System.arraycopy(fArr6, 0, fArr8, 0, DIM);
        System.arraycopy(fArr7, 0, fArr8, DIM, HOG_DIM);
        return fArr8;
    }

    static float similarity(float[] fArr, float[] fArr2) {
        float fMaxCorr = maxCorr(fArr, fArr2, 2);
        float f = 0.0f;
        for (int i = DIM; i < VEC; i++) {
            f += fArr[i] * fArr2[i];
        }
        return Math.max(0.0f, Math.min(1.0f, (fMaxCorr * 0.78f) + (Math.max(0.0f, Math.min(1.0f, f)) * 0.22f)));
    }

    private static float maxCorr(float[] fArr, float[] fArr2, int i) {
        int i2 = -i;
        float f = -1.0f;
        for (int i3 = i2; i3 <= i; i3++) {
            int i4 = 0;
            int iMax = Math.max(0, -i3);
            int iMin = Math.min(GRID, 32 - i3);
            int i5 = i2;
            while (i5 <= i) {
                int iMax2 = Math.max(i4, -i5);
                int iMin2 = Math.min(GRID, 32 - i5);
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
