package dev.idroid.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Handler;
import android.os.Looper;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/* JADX INFO: loaded from: /tmp/ff120x/classes.dex */
final class FaceLite {
    private static final int BASE_SCALE = 2;
    private static final float CROP = 0.9f;
    private static final float DEFAULT_THRESHOLD = 0.62f;
    private static final int DIM = 576;
    private static final int ENROLL_FRAMES = 3;
    private static final String FILE_TEMPLATES = "face_templates_v2.bin";
    private static final int GRID = 24;
    private static final String KEY_TEMPLATE = "face_template";
    static final String KEY_THRESHOLD = "face_threshold";
    static final String LEGACY_FILE = "face_templates_v2.bin";
    private static final int MAGIC = 1178818098;
    static final String PREFS = "ultra";
    private static final int VERIFY_FRAMES = 3;
    private static final float[] SCALES = {0.86f, 0.93f, 1.0f, 1.07f};
    private static final AtomicBoolean busy = new AtomicBoolean(false);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    interface Callback {
        void done(boolean z, String str, float f);
    }

    private interface FramesCb {
        void done(List<float[][]> list, String str);
    }

    private FaceLite() {
    }

    static void migrate(Context context) {
        SharedPreferences sharedPreferences = context.getSharedPreferences(PREFS, 0);
        if (sharedPreferences.contains(KEY_TEMPLATE)) {
            sharedPreferences.edit().remove(KEY_TEMPLATE).apply();
        }
        File fileTemplateFile = templateFile(context);
        if (!fileTemplateFile.exists() || isValidTemplateFile(fileTemplateFile)) {
            return;
        }
        fileTemplateFile.delete();
    }

    private static boolean isValidTemplateFile(File file) {
        if (!file.isFile() || (file.length() != 6924 && file.length() < 2316)) {
            return false;
        }
        try {
            loadTemplates(file);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static boolean hasTemplate(Context context) {
        return FaceV4.hasTemplate(context) || FaceV3.hasTemplate(context) || isValidTemplateFile(templateFile(context));
    }

    static String summary(Context context) {
        if (FaceV4.hasTemplate(context)) {
            return "已录入高精度面容模板";
        }
        if (FaceV3.hasTemplate(context) || isValidTemplateFile(templateFile(context))) {
            return "已录入旧版面容模板（建议重新录入）";
        }
        return "尚未录入面容";
    }

    static void clearTemplate(Context context) {
        FaceV4.clear(context);
        FaceV3.clear(context);
        templateFile(context).delete();
        context.getSharedPreferences(PREFS, 0).edit().remove(KEY_TEMPLATE).apply();
    }

    private static File templateFile(Context context) {
        return new File(context.getFilesDir(), "face_templates_v2.bin");
    }

    static void enroll(Context context, Callback callback) {
        FaceV4.enroll(context, callback);
    }

    static void verify(final Context context, final Callback callback) {
        if (FaceV4.hasTemplate(context)) {
            FaceV4.verify(context, callback);
            return;
        }
        if (FaceV3.hasTemplate(context)) {
            FaceV3.verify(context, callback);
            return;
        }
        List<float[]> loaded;
        try {
            loaded = loadTemplates(templateFile(context));
        } catch (IOException e) {
            loaded = null;
        }
        final List<float[]> listLoadTemplates = loaded;
        if (listLoadTemplates == null || listLoadTemplates.isEmpty()) {
            post(callback, false, "未录入 v2 模板", 0.0f);
        } else {
            capture(context, 3, new FramesCb() { // from class: dev.idroid.panel.FaceLite.4
                @Override // dev.idroid.panel.FaceLite.FramesCb
                public final void done(List list, String str) {
                    FaceLite.lambda$verify$0(callback, listLoadTemplates, context, list, str);
                }
            });
        }
    }

    static /* synthetic */ void lambda$verify$0(Callback callback, List list, Context context, List list2, String str) {
        float f = 0.0f;
        if (list2 == null || list2.isEmpty()) {
            post(callback, false, str, 0.0f);
            return;
        }
        Iterator it = list2.iterator();
        while (it.hasNext()) {
            for (float[] fArr : (float[][]) it.next()) {
                if (fArr != null) {
                    Iterator it2 = list.iterator();
                    while (it2.hasNext()) {
                        float fMaxCorr = maxCorr((float[]) it2.next(), fArr);
                        if (fMaxCorr > f) {
                            f = fMaxCorr;
                        }
                    }
                }
            }
        }
        float f2 = context.getSharedPreferences(PREFS, 0).getFloat(KEY_THRESHOLD, DEFAULT_THRESHOLD);
        post(callback, f >= f2, String.format(Locale.US, "相似度 %.3f（阈值 %.2f）", Float.valueOf(f), Float.valueOf(f2)), f);
    }

    private static void post(final Callback callback, final boolean z, final String str, final float f) {
        if (callback != null) {
            MAIN.post(new Runnable() { // from class: dev.idroid.panel.FaceLite.0
                @Override // java.lang.Runnable
                public final void run() {
                    callback.done(z, str, f);
                }
            });
        }
    }

    private static void saveTemplates(Context context, List<float[][]> list) throws IOException {
        ArrayList<float[]> arrayList = new ArrayList();
        Iterator<float[][]> it = list.iterator();
        while (it.hasNext()) {
            float[] fArr = it.next()[2];
            if (fArr != null && arrayList.size() < 3) {
                arrayList.add(fArr);
            }
        }
        if (arrayList.isEmpty()) {
            throw new IOException("no feature");
        }
        File fileTemplateFile = templateFile(context);
        File file = new File(context.getFilesDir(), "face_templates_v2.bin.tmp");
        DataOutputStream dataOutputStream = new DataOutputStream(new FileOutputStream(file));
        try {
            dataOutputStream.writeInt(MAGIC);
            dataOutputStream.writeInt(GRID);
            dataOutputStream.writeInt(arrayList.size());
            for (float[] fArr2 : arrayList) {
                for (int i = 0; i < DIM; i++) {
                    dataOutputStream.writeFloat(fArr2[i]);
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
            if (i < 1 || i > 3) {
                throw new IOException("bad count");
            }
            for (int i2 = 0; i2 < i; i2++) {
                float[] fArr = new float[DIM];
                for (int i3 = 0; i3 < DIM; i3++) {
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
            final Handler handler = new Handler(Looper.getMainLooper());
            final boolean[] zArr = new boolean[1];
            final Camera[] cameraArr = new Camera[1];
            final ArrayList arrayList = new ArrayList();
            final Runnable runnable = new Runnable() { // from class: dev.idroid.panel.FaceLite.1
                @Override // java.lang.Runnable
                public final void run() {
                    FaceLite.finish(framesCb, zArr, cameraArr, arrayList, "相机超时");
                }
            };
            handler.post(new Runnable() { // from class: dev.idroid.panel.FaceLite.2
                @Override // java.lang.Runnable
                public final void run() {
                    FaceLite.lambda$capture$4(cameraArr, zArr, arrayList, i, framesCb, handler, runnable);
                }
            });
        }
    }

    static /* synthetic */ void lambda$capture$4(final Camera[] cameraArr, final boolean[] zArr, final List list, final int i, final FramesCb framesCb, Handler handler, Runnable runnable) {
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
                cameraOpen.setParameters(parameters);
            } catch (Throwable th3) {
            }
            if (previewSize == null) {
                previewSize = cameraOpen.getParameters().getPreviewSize();
            }
            final int i3 = previewSize.width;
            final int i4 = previewSize.height;
            try {
                cameraOpen.setPreviewTexture(new SurfaceTexture(0));
            } catch (Throwable th4) {
            }
            cameraOpen.setPreviewCallback(new Camera.PreviewCallback() { // from class: dev.idroid.panel.FaceLite.3
                @Override // android.hardware.Camera.PreviewCallback
                public final void onPreviewFrame(byte[] bArr, Camera camera) {
                    FaceLite.lambda$capture$3(zArr, i3, i4, list, i, framesCb, cameraArr, bArr, camera);
                }
            });
            cameraOpen.startPreview();
            handler.postDelayed(runnable, 3000L);
        } catch (Throwable th5) {
            finish(framesCb, zArr, cameraArr, list, "相机不可用：" + th5.getClass().getSimpleName());
        }
    }

    static /* synthetic */ void lambda$capture$3(boolean[] zArr, int i, int i2, List list, int i3, FramesCb framesCb, Camera[] cameraArr, byte[] bArr, Camera camera) {
        if (zArr[0]) {
            return;
        }
        try {
            float[][] fArr = new float[SCALES.length][];
            for (int i4 = 0; i4 < SCALES.length; i4++) {
                fArr[i4] = feature(bArr, i, i2, SCALES[i4] * CROP);
            }
            if (fArr[2] != null) {
                synchronized (list) {
                    list.add(fArr);
                }
                if (list.size() >= i3) {
                    finish(framesCb, zArr, cameraArr, list, null);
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
                    cameraArr[0].setPreviewCallback(null);
                    try {
                        cameraArr[0].stopPreview();
                    } catch (Throwable th) {
                    }
                    cameraArr[0].release();
                    cameraArr[0] = null;
                }
            } catch (Throwable th2) {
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

    static float[] feature(byte[] bArr, int i, int i2, float f) {
        int i3 = i;
        int i4 = i2;
        if (bArr == null || i3 <= 0 || i4 <= 0 || bArr.length < i3 * i4) {
            return null;
        }
        int iMin = Math.min(i, i2);
        int iRound = Math.round(iMin * f);
        int i5 = GRID;
        int iMax = Math.max(GRID, iRound);
        if (iMax <= iMin) {
            iMin = iMax;
        }
        int i6 = (i3 - iMin) / 2;
        int i7 = (i4 - iMin) / 2;
        int i8 = i3 + 1;
        long[] jArr = new long[(i4 + 1) * i8];
        for (int i9 = 0; i9 < i4; i9++) {
            int i10 = i9 * i3;
            int i11 = 0;
            long j = 0;
            while (i11 < i3) {
                j += (long) (bArr[i10 + i11] & 255);
                jArr[((i9 + 1) * i8) + i11 + 1] = jArr[(i9 * i8) + i11 + 1] + j;
                i11++;
                i7 = i7;
            }
        }
        int i12 = i7;
        float[] fArr = new float[DIM];
        int i13 = 0;
        double d = 0.0d;
        double d2 = 0.0d;
        while (i13 < i5) {
            long j2 = iMin;
            int i14 = i12 + ((int) ((((long) i13) * j2) / 24));
            int i15 = i13 + 1;
            int iMin2 = i12 + ((int) ((((long) i15) * j2) / 24));
            if (iMin2 <= i14) {
                iMin2 = Math.min(i4, i14 + 1);
            }
            int i16 = 0;
            while (i16 < i5) {
                int i17 = ((int) ((((long) i16) * j2) / 24)) + i6;
                int i18 = i16 + 1;
                int i19 = i15;
                int iMin3 = ((int) ((((long) i18) * j2) / 24)) + i6;
                if (iMin3 <= i17) {
                    iMin3 = Math.min(i3, i17 + 1);
                }
                int i20 = iMin2 * i8;
                int i21 = i14 * i8;
                long j3 = ((jArr[i20 + iMin3] - jArr[i21 + iMin3]) - jArr[i20 + i17]) + jArr[i21 + i17];
                int i22 = iMin3 - i17;
                int i23 = i14;
                float[] fArr2 = fArr;
                long j4 = ((long) i22) * ((long) (iMin2 - i23));
                float f2 = j4 > 0 ? j3 / j4 : 0.0f;
                fArr2[(i13 * GRID) + i16] = f2;
                d += (double) f2;
                d2 += (double) (f2 * f2);
                i3 = i;
                i14 = i23;
                i16 = i18;
                i15 = i19;
                fArr = fArr2;
                i5 = GRID;
            }
            i3 = i;
            i4 = i2;
            i13 = i15;
            i5 = GRID;
        }
        float[] fArr3 = fArr;
        double d3 = d / 576.0d;
        double d4 = (d2 / 576.0d) - (d3 * d3);
        if (d3 < 16.0d || d4 < 16.0d) {
            return null;
        }
        float[] fArr4 = new float[DIM];
        int i24 = 0;
        double d5 = 0.0d;
        while (true) {
            if (i24 >= GRID) {
                break;
            }
            int i25 = 0;
            for (int i26 = GRID; i25 < i26; i26 = GRID) {
                float f3 = 0.0f;
                int i27 = 0;
                float f4 = 0.0f;
                for (int i28 = -2; i28 <= 2; i28++) {
                    int iMax2 = Math.max(0, Math.min(23, i24 + i28));
                    for (int i29 = -2; i29 <= 2; i29++) {
                        float f5 = fArr3[(iMax2 * GRID) + Math.max(0, Math.min(23, i25 + i29))];
                        f3 += f5;
                        f4 += f5 * f5;
                        i27++;
                    }
                }
                float f6 = i27;
                float f7 = f3 / f6;
                float fMax = Math.max(0.0f, (f4 / f6) - (f7 * f7));
                int i30 = (i24 * GRID) + i25;
                float fSqrt = (fArr3[i30] - f7) / ((float) Math.sqrt(fMax + 16.0f));
                fArr4[i30] = fSqrt;
                d5 += (double) (fSqrt * fSqrt);
                i25++;
            }
            i24++;
        }
        if (d5 < 0.001d) {
            return null;
        }
        float fSqrt2 = (float) (1.0d / Math.sqrt(d5));
        for (int i31 = 0; i31 < DIM; i31++) {
            fArr4[i31] = fArr4[i31] * fSqrt2;
        }
        return fArr4;
    }

    static float maxCorr(float[] fArr, float[] fArr2) {
        float f = -1.0f;
        for (int i = -1; i <= 1; i++) {
            for (int i2 = -1; i2 <= 1; i2++) {
                int iMin = Math.min(GRID, 24 - i);
                int iMax = Math.max(0, -i2);
                int iMin2 = Math.min(GRID, 24 - i2);
                float f2 = 0.0f;
                float f3 = 0.0f;
                float f4 = 0.0f;
                for (int iMax2 = Math.max(0, -i); iMax2 < iMin; iMax2++) {
                    int i3 = iMax2 * GRID;
                    int i4 = (iMax2 + i) * GRID;
                    for (int i5 = iMax; i5 < iMin2; i5++) {
                        float f5 = fArr[i3 + i5];
                        float f6 = fArr2[i4 + i5 + i2];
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
            }
        }
        return Math.max(0.0f, f);
    }
}
