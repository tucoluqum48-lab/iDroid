// libidroid_photo.dylib - Photos framework import for iDroid Ultra.
// Injected into the Photos app (idroid-inject.conf): watches
// /private/var/idroid/photo-import-request (line 1: job id, then guest file paths),
// imports each file with PHPhotoLibrary/PHAssetCreationRequest (one performChangesAndWait per
// file), then writes /private/var/idroid/photo-import-result: "<job> <imported> <failed> <skipped>".
// Built for arm64 iOS with clang -target arm64-apple-ios16.0 -dynamiclib -nostdlib.

typedef void *id;
typedef void *SEL;
typedef void *Class;

extern void *objc_getClass(const char *name);
extern SEL sel_registerName(const char *name);
extern void *dlsym(void *handle, const char *symbol);
typedef void *Method;
extern Method *class_copyMethodList(Class cls, unsigned int *outCount);
extern SEL method_getName(Method m);
extern const char *sel_getName(SEL sel);
extern Class object_getClass(id obj);
extern void free(void *p);
extern int open(const char *path, int flags, ...);
extern long read(int fd, void *buf, unsigned long len);
extern long write(int fd, const void *buf, unsigned long len);
extern int close(int fd);
extern int rename(const char *from, const char *to);
extern int mkdir(const char *path, unsigned int mode);
extern int usleep(unsigned int usec);
extern unsigned int sleep(unsigned int sec);
extern unsigned long pthread_create(unsigned long *thread, const void *attr, void *(*start)(void *), void *arg);
extern int pthread_detach(unsigned long thread);

#define RTLD_DEFAULT ((void *)-2)
#define O_RDONLY 0
#define O_WRONLY 1
#define O_CREAT 0x200
#define O_TRUNC 0x400
#define O_APPEND 0x8

#define PDIR "/private/var/idroid"
#define PREQ PDIR "/photo-import-request"
#define PRES PDIR "/photo-import-result"
#define PLOG PDIR "/photo-import.log"

static unsigned long slen(const char *s) {
  unsigned long n = 0;
  if (!s) return 0;
  while (s[n]) n++;
  return n;
}
static int seq(const char *a, const char *b) {
  if (!a || !b) return 0;
  while (*a && *b && *a == *b) { a++; b++; }
  return *a == *b;
}
static void append(char *dst, unsigned long cap, unsigned long *len, const char *s) {
  if (!s) return;
  while (*s && *len + 2 < cap) dst[(*len)++] = *s++;
  dst[*len] = 0;
}
static void append_uint(char *dst, unsigned long cap, unsigned long *len, unsigned long v) {
  char tmp[32]; int n = 0;
  do { tmp[n++] = (char)('0' + (v % 10)); v /= 10; } while (v && n < 30);
  while (n > 0 && *len + 2 < cap) dst[(*len)++] = tmp[--n];
  dst[*len] = 0;
}

static int read_file(const char *path, char *buf, unsigned long cap) {
  if (cap < 2) return -1;
  int fd = open(path, O_RDONLY, 0);
  if (fd < 0) return -1;
  long n = read(fd, buf, cap - 1);
  close(fd);
  if (n < 0) n = 0;
  buf[n] = 0;
  return (int)n;
}

static void write_atomic(const char *path, const char *data) {
  mkdir(PDIR, 0755);
  char tmp[200];
  unsigned long l = 0;
  append(tmp, sizeof tmp, &l, path);
  append(tmp, sizeof tmp, &l, ".tmp");
  int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC, 0644);
  if (fd < 0) return;
  write(fd, data, (long)slen(data));
  close(fd);
  rename(tmp, path);
}

static void log_line(const char *msg) {
  mkdir(PDIR, 0755);
  int fd = open(PLOG, O_WRONLY | O_CREAT | O_APPEND, 0644);
  if (fd < 0) return;
  write(fd, msg, (long)slen(msg));
  write(fd, "\n", 1);
  close(fd);
}

// ---------- diagnostics: list a class's methods in the import log ----------
static void log_methods(Class cls, const char *label) {
  if (!cls) return;
  unsigned int n = 0;
  Method *ms = class_copyMethodList(cls, &n);
  char hdr[240]; unsigned long hl = 0;
  hdr[0] = 0;
  append(hdr, sizeof hdr, &hl, "photo: dump ");
  append(hdr, sizeof hdr, &hl, label);
  append(hdr, sizeof hdr, &hl, " methods=");
  append_uint(hdr, sizeof hdr, &hl, (unsigned long)n);
  log_line(hdr);
  for (unsigned int i = 0; i < n && ms; i++) {
    const char *nm = sel_getName(method_getName(ms[i]));
    if (nm) log_line(nm);
  }
  if (ms) free(ms);
}

// ---------- blocks (hand-built global block for the changes closure) ----------
struct BlockDescriptor { unsigned long reserved; unsigned long size; };
struct Block { void *isa; int flags; int reserved; void *invoke; struct BlockDescriptor *descriptor; };

static struct Block g_block;
static struct BlockDescriptor g_desc = {0, sizeof(struct Block)};
static void *p_msg = 0;

static id g_cur_url = 0;
static id g_cur_name = 0;
static long g_cur_type = 1;

static void changes_invoke(void *blk) {
  (void)blk;
  Class rq = (Class)objc_getClass("PHAssetCreationRequest");
  if (!rq || !p_msg) return;
  id req = ((id (*)(id, SEL))p_msg)((id)rq, sel_registerName("creationRequestForAsset"));
  if (!req) return;
  id opts = 0;
  Class oc = (Class)objc_getClass("PHAssetResourceCreationOptions");
  if (oc) {
    id alloc = ((id (*)(id, SEL))p_msg)((id)oc, sel_registerName("alloc"));
    if (alloc) opts = ((id (*)(id, SEL))p_msg)(alloc, sel_registerName("init"));
    if (opts && g_cur_name)
      ((void (*)(id, SEL, id))p_msg)(opts, sel_registerName("setOriginalFilename:"), g_cur_name);
  }
  ((void (*)(id, SEL, long, id, id))p_msg)(req, sel_registerName("addResourceWithType:fileURL:options:"),
                                            g_cur_type, g_cur_url, opts);
}

static int setup_block(void) {
  if (g_block.invoke) return 1;
  void *isa = dlsym(RTLD_DEFAULT, "_NSConcreteGlobalBlock");
  if (!isa) isa = dlsym(RTLD_DEFAULT, "_NSConcreteStackBlock");
  if (!isa) return 0;
  g_block.isa = isa;
  g_block.flags = 1 << 28;  /* BLOCK_IS_GLOBAL */
  g_block.reserved = 0;
  g_block.invoke = (void *)changes_invoke;
  g_block.descriptor = &g_desc;
  return 1;
}

static int ends_with(const char *s, const char *suf) {
  unsigned long a = slen(s), b = slen(suf);
  if (b > a) return 0;
  return seq(s + a - b, suf);
}

static int is_video(const char *p) {
  return ends_with(p, ".mp4") || ends_with(p, ".mov") || ends_with(p, ".m4v")
      || ends_with(p, ".3gp") || ends_with(p, ".webm") || ends_with(p, ".MP4")
      || ends_with(p, ".MOV") || ends_with(p, ".M4V") || ends_with(p, ".3GP");
}

static int import_one(id lib, const char *path) {
  int fd = open(path, O_RDONLY, 0);
  if (fd < 0) return -1;  /* missing -> skipped */
  close(fd);
  Class nsstr = (Class)objc_getClass("NSString");
  Class nsurl = (Class)objc_getClass("NSURL");
  if (!nsstr || !nsurl) return 0;
  id s = ((id (*)(id, SEL, const char *))p_msg)((id)nsstr, sel_registerName("stringWithUTF8String:"), path);
  id u = ((id (*)(id, SEL, id))p_msg)((id)nsurl, sel_registerName("fileURLWithPath:"), s);
  if (!s || !u) return 0;
  g_cur_url = u;
  g_cur_name = s;
  g_cur_type = is_video(path) ? 2 : 1;
  void *err = 0;
  int ok = (int)((long (*)(id, SEL, void *, void **))p_msg)(lib,
      sel_registerName("performChangesAndWait:error:"), (void *)&g_block, &err);
  if (ok) return 1;
  if (err) {
    const char *d = 0;
    id ds = ((id (*)(id, SEL))p_msg)((id)err, sel_registerName("localizedDescription"));
    if (ds) {
      SEL u8 = sel_registerName("UTF8String");
      d = ((const char *(*)(id, SEL))p_msg)(ds, u8);
    }
    if (d) {
      char m[400]; unsigned long l = 0;
      append(m, sizeof m, &l, "photo: import error: ");
      append(m, sizeof m, &l, d);
      log_line(m);
    }
  }
  return 0;
}

static void *photo_thread(void *arg) {
  (void)arg;
  p_msg = dlsym(RTLD_DEFAULT, "objc_msgSend");
  if (!p_msg) return 0;
  {  // SpringBoard only: the Photos app is in multi-library mode and Settings must not load it
    Class nbc = (Class)objc_getClass("NSBundle");
    if (!nbc) return 0;
    id bdl = ((id (*)(id, SEL))p_msg)((id)nbc, sel_registerName("mainBundle"));
    id bid = bdl ? ((id (*)(id, SEL))p_msg)(bdl, sel_registerName("bundleIdentifier")) : 0;
    const char *s2 = bid ? ((const char *(*)(id, SEL))p_msg)(bid, sel_registerName("UTF8String")) : 0;
    if (!s2 || !seq(s2, "com.apple.springboard")) return 0;
  }
  if (!setup_block()) { log_line("photo: no blocks runtime"); return 0; }
  Class pb = (Class)objc_getClass("PHPhotoLibrary");
  if (!pb) { log_line("photo: no PHPhotoLibrary"); return 0; }
  log_line("photo: thread started (SpringBoard)");
  static char buf[65536];
  static char job[128];
  for (;;) {
    usleep(400000);
    int n = read_file(PREQ, buf, sizeof buf);
    if (n <= 0 || !buf[0]) continue;
    char *nlp = buf;
    while (*nlp && *nlp != '\n' && *nlp != '\r') nlp++;
    char saved = *nlp;
    *nlp = 0;
    if (seq(buf, job)) { *nlp = saved; continue; }
    { unsigned long l = 0; job[0] = 0; append(job, sizeof job, &l, buf); }
    *nlp = saved;
    char *p = nlp; if (*p) p++;
    id lib = ((id (*)(id, SEL))p_msg)((id)pb, sel_registerName("sharedPhotoLibrary"));
    unsigned long imported = 0, failed = 0, skipped = 0;
    if (lib) {
      while (*p) {
        char *line = p;
        while (*p && *p != '\n' && *p != '\r') p++;
        char sv = *p; *p = 0;
        while (*line == ' ' || *line == '\t') line++;
        if (*line == '/') {
          int r = import_one(lib, line);
          if (r > 0) imported++; else if (r < 0) skipped++; else failed++;
        }
        *p = sv;
        if (*p) p++;
      }
    }
    char res[256]; unsigned long rl = 0;
    res[0] = 0;
    append(res, sizeof res, &rl, job);
    append(res, sizeof res, &rl, " ");
    append_uint(res, sizeof res, &rl, imported);
    append(res, sizeof res, &rl, " ");
    append_uint(res, sizeof res, &rl, failed);
    append(res, sizeof res, &rl, " ");
    append_uint(res, sizeof res, &rl, skipped);
    append(res, sizeof res, &rl, "\n");
    write_atomic(PRES, res);
    char m[400]; unsigned long l = 0;
    append(m, sizeof m, &l, "photo: job ");
    append(m, sizeof m, &l, job);
    append(m, sizeof m, &l, " imported=");
    append_uint(m, sizeof m, &l, imported);
    append(m, sizeof m, &l, " failed=");
    append_uint(m, sizeof m, &l, failed);
    append(m, sizeof m, &l, " skipped=");
    append_uint(m, sizeof m, &l, skipped);
    log_line(m);
  }
  return 0;
}

__attribute__((constructor)) static void idroid_photo_init(void) {
  mkdir(PDIR, 0755);
  unsigned long th = 0;
  if (pthread_create(&th, 0, photo_thread, 0) == 0) pthread_detach(th);
}
