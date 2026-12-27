// SPDX-License-Identifier: GPL-3.0-or-later
// libidroid_camview.dylib - injected into WeChat (scripts/build-ultra-guest.sh).
//
// The camera provider (ISP.mediacapture) hands the guest NV12 frames. In cameracaptured the
// preview-layer hook converts them to BGRA at BWImageQueueSinkNode; WeChat's scan preview
// does not go through that sink: it enqueues the NV12 sample buffer on an
// AVSampleBufferDisplayLayer itself, which the guest compositor draws black (the scanner
// still decodes QR codes from the video-data output). Convert NV12 to BGRA before
// enqueueSampleBuffer:.

typedef void *id;
typedef void *SEL;
typedef void *IMP;
typedef void *Method;
typedef void *Class;
typedef const void *CFTypeRef;
typedef const void *CFDictionaryRef;
typedef void *CVPixelBufferRef;
typedef void *CMSampleBufferRef;

typedef struct {
  long long value;
  int timescale;
  unsigned int flags;
  long long epoch;
} CMTime;

typedef struct {
  CMTime duration;
  CMTime presentationTimeStamp;
  CMTime decodeTimeStamp;
} CMSampleTimingInfo;

extern id objc_getClass(const char *name);
extern SEL sel_registerName(const char *name);
extern Method class_getInstanceMethod(Class cls, SEL name);
extern IMP method_setImplementation(Method m, IMP imp);
extern void *dlopen(const char *path, int mode);

extern int open(const char *path, int flags, ...);
extern long write(int fd, const void *buf, unsigned long len);
extern int snprintf(char *buf, unsigned long n, const char *fmt, ...);
extern void *memset(void *dst, int c, unsigned long n);

extern unsigned int CVPixelBufferGetPixelFormatType(CVPixelBufferRef pb);
extern unsigned long CVPixelBufferGetWidth(CVPixelBufferRef pb);
extern unsigned long CVPixelBufferGetHeight(CVPixelBufferRef pb);
extern unsigned long CVPixelBufferGetBytesPerRow(CVPixelBufferRef pb);
extern unsigned long CVPixelBufferGetBytesPerRowOfPlane(CVPixelBufferRef pb, unsigned long plane);
extern void *CVPixelBufferGetBaseAddress(CVPixelBufferRef pb);
extern void *CVPixelBufferGetBaseAddressOfPlane(CVPixelBufferRef pb, unsigned long plane);
extern int CVPixelBufferLockBaseAddress(CVPixelBufferRef pb, unsigned long flags);
extern int CVPixelBufferUnlockBaseAddress(CVPixelBufferRef pb, unsigned long flags);
extern int CVPixelBufferCreate(const void *allocator, unsigned long width, unsigned long height,
                               unsigned int pixelFormat, CFDictionaryRef attributes,
                               CVPixelBufferRef *out);
extern int CVPixelBufferPoolCreatePixelBuffer(const void *allocator, void *pool,
                                              CVPixelBufferRef *out);
extern void CVPixelBufferRelease(CVPixelBufferRef pb);

extern CFDictionaryRef CFDictionaryCreate(const void *allocator, const void **keys,
                                          const void **values, long numValues,
                                          const void *keyCallBacks, const void *valueCallBacks);
extern void CFRelease(CFTypeRef cf);

extern const void *kCVPixelBufferIOSurfacePropertiesKey;
extern char kCFTypeDictionaryKeyCallBacks[];
extern char kCFTypeDictionaryValueCallBacks[];

extern CVPixelBufferRef CMSampleBufferGetImageBuffer(CMSampleBufferRef sb);
extern int CMSampleBufferGetSampleTimingInfo(CMSampleBufferRef sb, unsigned long index,
                                             CMSampleTimingInfo *out);
extern CMTime CMSampleBufferGetOutputPresentationTimeStamp(CMSampleBufferRef sb);
extern int CMVideoFormatDescriptionCreateForImageBuffer(const void *allocator,
                                                         CVPixelBufferRef image,
                                                         void **formatOut);
extern int CMSampleBufferCreateReadyWithImageBuffer(const void *allocator, CVPixelBufferRef image,
                                                    const void *format,
                                                    const CMSampleTimingInfo *timing,
                                                    CMSampleBufferRef *out);

#define FMT_420V 0x34323076u  // kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
#define FMT_420F 0x34323066u  // kCVPixelFormatType_420YpCbCr8BiPlanarFullRange
#define FMT_BGRA 0x42475241u  // kCVPixelFormatType_32BGRA

static int logFd = -1;
static int logCount;

static void note(const char *msg, unsigned long a, unsigned long b) {
  char buf[160];
  int n = snprintf(buf, sizeof buf, "camview: %s %lx %lx\n", msg, a, b);
  if (n > 0) {
    if (logFd < 0) logFd = open("/private/var/tmp/camview.log", 0x209, 0644);
    if (logFd >= 0) write(logFd, buf, (unsigned long)n);
  }
}

static CVPixelBufferRef makeBgra(unsigned long w, unsigned long h) {
  CFDictionaryRef empty =
      CFDictionaryCreate(0, 0, 0, 0, kCFTypeDictionaryKeyCallBacks, kCFTypeDictionaryValueCallBacks);
  const void *keys[1];
  const void *vals[1];
  keys[0] = kCVPixelBufferIOSurfacePropertiesKey;
  vals[0] = empty;
  CFDictionaryRef attrs = CFDictionaryCreate(0, keys, vals, 1, kCFTypeDictionaryKeyCallBacks,
                                             kCFTypeDictionaryValueCallBacks);
  if (empty) CFRelease(empty);
  CVPixelBufferRef dst = 0;
  int rc = CVPixelBufferCreate(0, w, h, FMT_BGRA, attrs, &dst);
  if (attrs) CFRelease(attrs);
  if (rc || !dst) return 0;
  return dst;
}

static int convertNv12(CVPixelBufferRef src, CVPixelBufferRef dst) {
  int full = CVPixelBufferGetPixelFormatType(src) == FMT_420F;
  if (CVPixelBufferLockBaseAddress(src, 1)) return 0;
  if (CVPixelBufferLockBaseAddress(dst, 0)) {
    CVPixelBufferUnlockBaseAddress(src, 1);
    return 0;
  }
  const unsigned char *yp = CVPixelBufferGetBaseAddressOfPlane(src, 0);
  const unsigned char *uv = CVPixelBufferGetBaseAddressOfPlane(src, 1);
  unsigned char *dp = CVPixelBufferGetBaseAddress(dst);
  unsigned long w = CVPixelBufferGetWidth(dst), h = CVPixelBufferGetHeight(dst);
  unsigned long ys = CVPixelBufferGetBytesPerRowOfPlane(src, 0);
  unsigned long us = CVPixelBufferGetBytesPerRowOfPlane(src, 1);
  unsigned long ds = CVPixelBufferGetBytesPerRow(dst);
  if (!yp || !uv || !dp) {
    CVPixelBufferUnlockBaseAddress(dst, 0);
    CVPixelBufferUnlockBaseAddress(src, 1);
    return 0;
  }
  for (unsigned long r = 0; r < h; r++) {
    const unsigned char *yr = yp + r * ys;
    const unsigned char *ur = uv + (r >> 1) * us;
    unsigned char *dr = dp + r * ds;
    for (unsigned long c = 0; c < w; c++) {
      int y = yr[c];
      if (!full) {
        y = (y - 16) * 255 / 219;
        if (y < 0) y = 0;
        if (y > 255) y = 255;
      }
      int cb = (int)ur[(c >> 1) * 2] - 128;
      int cr = (int)ur[(c >> 1) * 2 + 1] - 128;
      int rr = y + ((359 * cr) >> 8);
      int gg = y - ((88 * cb + 183 * cr) >> 8);
      int bb = y + ((454 * cb) >> 8);
      if (rr < 0) rr = 0;
      if (rr > 255) rr = 255;
      if (gg < 0) gg = 0;
      if (gg > 255) gg = 255;
      if (bb < 0) bb = 0;
      if (bb > 255) bb = 255;
      dr[c * 4 + 0] = (unsigned char)bb;
      dr[c * 4 + 1] = (unsigned char)gg;
      dr[c * 4 + 2] = (unsigned char)rr;
      dr[c * 4 + 3] = 255;
    }
  }
  CVPixelBufferUnlockBaseAddress(dst, 0);
  CVPixelBufferUnlockBaseAddress(src, 1);
  return 1;
}

static void (*origEnqueue)(id, SEL, CMSampleBufferRef);

static void hookEnqueue(id self, SEL _cmd, CMSampleBufferRef sample) {
  CMSampleBufferRef out = 0;
  if (sample) {
    CVPixelBufferRef src = CMSampleBufferGetImageBuffer(sample);
    if (src) {
      unsigned int fmt = CVPixelBufferGetPixelFormatType(src);
      if (fmt == FMT_420V || fmt == FMT_420F) {
        unsigned long w = CVPixelBufferGetWidth(src), h = CVPixelBufferGetHeight(src);
        CVPixelBufferRef dst = makeBgra(w, h);
        if (dst) {
          if (convertNv12(src, dst)) {
            CMSampleTimingInfo timing;
            memset(&timing, 0, sizeof timing);
            int ok = CMSampleBufferGetSampleTimingInfo(sample, 0, &timing) == 0;
            if (!ok) {
              timing.duration.value = 1;
              timing.duration.timescale = 30;
              timing.duration.flags = 1;
              timing.presentationTimeStamp = CMSampleBufferGetOutputPresentationTimeStamp(sample);
            }
            void *fd = 0;
            if (CMVideoFormatDescriptionCreateForImageBuffer(0, dst, &fd) == 0 && fd) {
              if (CMSampleBufferCreateReadyWithImageBuffer(0, dst, fd, &timing, &out) != 0) out = 0;
              CFRelease(fd);
            }
          }
          CVPixelBufferRelease(dst);
        }
      }
      if (logCount < 40) {
        logCount++;
        note("enqueue", (unsigned long)fmt, out ? 1UL : 0UL);
      }
    }
  }
  origEnqueue(self, _cmd, out ? out : sample);
  if (out) CFRelease(out);
}

__attribute__((constructor)) static void install(void) {
  Class cls = objc_getClass("AVSampleBufferDisplayLayer");
  if (!cls) {
    dlopen("/System/Library/Frameworks/AVFoundation.framework/AVFoundation", 2);
    cls = objc_getClass("AVSampleBufferDisplayLayer");
  }
  if (!cls) {
    note("noclass", 0, 0);
    return;
  }
  Method m = class_getInstanceMethod(cls, sel_registerName("enqueueSampleBuffer:"));
  if (!m) {
    note("nosel", 0, 0);
    return;
  }
  origEnqueue = (void (*)(id, SEL, CMSampleBufferRef))method_setImplementation(m, (IMP)hookEnqueue);
  note("hooked", 0, 0);
}
