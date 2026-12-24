// libidroid_lock.dylib - native iOS lock screen passcode / Face ID integration for iDroid Ultra.
// Built for arm64 iOS with clang -target arm64-apple-ios16.0 -dynamiclib -nostdlib.
// Hooks SpringBoardFoundation's SBFMobileKeyBag (+ state) and MobileKeyBag's MKBKeyStoreDevice
// through the Objective-C runtime, so SpringBoard's own Lock Screen / passcode keypad are used.
// The host app talks through tiny files in /private/var/idroid (2D face match, PIN config).

typedef void *id;
typedef void *SEL;
typedef void *IMP;
typedef void *Method;
typedef void *Class;

extern void *objc_getClass(const char *name);
extern SEL sel_registerName(const char *name);
extern Method class_getInstanceMethod(Class cls, SEL name);
extern Method class_getClassMethod(Class cls, SEL name);
extern IMP method_setImplementation(Method m, IMP imp);
extern IMP method_getImplementation(Method m);
extern int class_addMethod(Class cls, SEL name, IMP imp, const char *types);
extern int class_respondsToSelector(Class cls, SEL name);
extern const char *method_getTypeEncoding(Method m);
extern Class object_getClass(id obj);
extern Class class_getSuperclass(Class cls);
extern const char *class_getName(Class cls);
extern void *class_getInstanceVariable(Class cls, const char *name);
extern long ivar_getOffset(void *ivar);
extern int objc_getClassList(Class *buffer, int bufferCount);
extern void *dlopen(const char *path, int mode);
extern void *dlsym(void *handle, const char *symbol);
extern char *sel_getName(SEL sel);
extern unsigned int method_getNumberOfArguments(Method m);
extern void method_getReturnType(Method m, char *dst, unsigned long dst_len);
extern SEL method_getName(Method m);
extern Method *class_copyMethodList(Class cls, unsigned int *outCount);
extern void free(void *p);
extern void *malloc(unsigned long n);
extern id objc_retain(id obj);
extern void objc_release(id obj);

extern int open(const char *path, int flags, ...);
extern long read(int fd, void *buf, unsigned long len);
extern long write(int fd, const void *buf, unsigned long len);
extern int close(int fd);
extern int unlink(const char *path);
extern int rename(const char *from, const char *to);
extern int mkdir(const char *path, unsigned int mode);
extern int usleep(unsigned int usec);
extern unsigned int sleep(unsigned int sec);
extern int getpid(void);
extern void arc4random_buf(void *buf, unsigned long n);

extern unsigned long pthread_create(unsigned long *thread, const void *attr, void *(*start)(void *), void *arg);
extern int pthread_detach(unsigned long thread);
extern char _dispatch_main_q; /* IMAIN_QUEUE is a header macro to &_dispatch_main_q */
#define IMAIN_QUEUE ((void *)&_dispatch_main_q)
extern void dispatch_async_f(void *queue, void *context, void (*work)(void *));

#define RTLD_DEFAULT ((void *)-2)
#define O_RDONLY 0
#define O_WRONLY 1
#define O_CREAT 0x200
#define O_TRUNC 0x400
#define O_APPEND 0x8

#define LOCK_DIR "/private/var/idroid"
#define LOCK_CONF LOCK_DIR "/lock.conf"
#define LOCK_STATE LOCK_DIR "/lock-state"
#define FACE_REQ LOCK_DIR "/lock-face-request"
#define FACE_RES LOCK_DIR "/lock-face-result"
#define ENROLL_REQ LOCK_DIR "/lock-enroll-request"
#define ENROLL_RES LOCK_DIR "/lock-enroll-result"
#define FACE_CLEAR_REQ LOCK_DIR "/lock-face-clear-request"
#define FACE_CLEAR_RES LOCK_DIR "/lock-face-clear-result"
#define HOST_LOCK_REQ LOCK_DIR "/lock-host-request"
#define HOST_LOCK_ACTIVE LOCK_DIR "/lock-host-locked"
#define REFRESH_REQ LOCK_DIR "/lock-refresh-request"
#define FAIL_COUNT LOCK_DIR "/lock-fail-count"
#define HOOK_LOG LOCK_DIR "/lock-hook.log"
#define CLIP_ANDROID LOCK_DIR "/clip-android"
#define CLIP_ANDROID_ACK LOCK_DIR "/clip-android.ack"
#define CLIP_IOS LOCK_DIR "/clip-ios"

static void *p_objc_msgSend = 0;
static void resolve_runtime(void) {
  if (p_objc_msgSend) return;
  p_objc_msgSend = dlsym(RTLD_DEFAULT, "objc_msgSend");
}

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
static void bcopy_(void *d, const void *s, unsigned long n) {
  unsigned char *dd = (unsigned char *)d;
  const unsigned char *ss = (const unsigned char *)s;
  while (n--) *dd++ = *ss++;
}
static void bzero_(void *d, unsigned long n) {
  unsigned char *dd = (unsigned char *)d;
  while (n--) *dd++ = 0;
}
static int starts(const char *s, const char *p) {
  if (!s || !p) return 0;
  while (*p) { if (*s != *p) return 0; s++; p++; }
  return 1;
}
static int contains(const char *s, const char *needle) {
  if (!s || !needle) return 0;
  if (!*needle) return 1;
  for (; *s; s++) if (starts(s, needle)) return 1;
  return 0;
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

static void log_msg(const char *msg) {
  mkdir(LOCK_DIR, 0755);
  int fd = open(HOOK_LOG, O_WRONLY | O_CREAT | O_APPEND, 0644);
  if (fd < 0) return;
  write(fd, msg, (long)slen(msg));
  write(fd, "\n", 1);
  close(fd);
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
  mkdir(LOCK_DIR, 0755);
  char tmp[160];
  unsigned long l = 0;
  append(tmp, sizeof tmp, &l, path);
  append(tmp, sizeof tmp, &l, ".tmp.");
  append_uint(tmp, sizeof tmp, &l, (unsigned long)getpid());
  int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC, 0644);
  if (fd < 0) return;
  write(fd, data, (long)slen(data));
  close(fd);
  rename(tmp, path);
}

// ---------- tiny SHA-256 ----------
static const unsigned int K256[64] = {
  0x428a2f98u,0x71374491u,0xb5c0fbcfu,0xe9b5dba5u,0x3956c25bu,0x59f111f1u,0x923f82a4u,0xab1c5ed5u,
  0xd807aa98u,0x12835b01u,0x243185beu,0x550c7dc3u,0x72be5d74u,0x80deb1feu,0x9bdc06a7u,0xc19bf174u,
  0xe49b69c1u,0xefbe4786u,0x0fc19dc6u,0x240ca1ccu,0x2de92c6fu,0x4a7484aau,0x5cb0a9dcu,0x76f988dau,
  0x983e5152u,0xa831c66du,0xb00327c8u,0xbf597fc7u,0xc6e00bf3u,0xd5a79147u,0x06ca6351u,0x14292967u,
  0x27b70a85u,0x2e1b2138u,0x4d2c6dfcu,0x53380d13u,0x650a7354u,0x766a0abbu,0x81c2c92eu,0x92722c85u,
  0xa2bfe8a1u,0xa81a664bu,0xc24b8b70u,0xc76c51a3u,0xd192e819u,0xd6990624u,0xf40e3585u,0x106aa070u,
  0x19a4c116u,0x1e376c08u,0x2748774cu,0x34b0bcb5u,0x391c0cb3u,0x4ed8aa4au,0x5b9cca4fu,0x682e6ff3u,
  0x748f82eeu,0x78a5636fu,0x84c87814u,0x8cc70208u,0x90befffau,0xa4506cebu,0xbef9a3f7u,0xc67178f2u
};
static unsigned int ror32(unsigned int x, int n) { return (x >> n) | (x << (32 - n)); }
static void sha256_block(unsigned int h[8], const unsigned char *p) {
  unsigned int w[64], a,b,c,d,e,f,g,hh;
  int i;
  for (i = 0; i < 16; i++)
    w[i] = ((unsigned int)p[i*4] << 24) | ((unsigned int)p[i*4+1] << 16) |
           ((unsigned int)p[i*4+2] << 8) | (unsigned int)p[i*4+3];
  for (i = 16; i < 64; i++) {
    unsigned int s0 = ror32(w[i-15],7) ^ ror32(w[i-15],18) ^ (w[i-15] >> 3);
    unsigned int s1 = ror32(w[i-2],17) ^ ror32(w[i-2],19) ^ (w[i-2] >> 10);
    w[i] = w[i-16] + s0 + w[i-7] + s1;
  }
  a=h[0]; b=h[1]; c=h[2]; d=h[3]; e=h[4]; f=h[5]; g=h[6]; hh=h[7];
  for (i = 0; i < 64; i++) {
    unsigned int S1 = ror32(e,6) ^ ror32(e,11) ^ ror32(e,25);
    unsigned int ch = (e & f) ^ ((~e) & g);
    unsigned int t1 = hh + S1 + ch + K256[i] + w[i];
    unsigned int S0 = ror32(a,2) ^ ror32(a,13) ^ ror32(a,22);
    unsigned int maj = (a & b) ^ (a & c) ^ (b & c);
    unsigned int t2 = S0 + maj;
    hh=g; g=f; f=e; e=d+t1; d=c; c=b; b=a; a=t1+t2;
  }
  h[0]+=a; h[1]+=b; h[2]+=c; h[3]+=d; h[4]+=e; h[5]+=f; h[6]+=g; h[7]+=hh;
}
static void sha256(const unsigned char *data, unsigned long len, unsigned char out[32]) {
  unsigned int h[8] = {0x6a09e667u,0xbb67ae85u,0x3c6ef372u,0xa54ff53au,
                       0x510e527fu,0x9b05688cu,0x1f83d9abu,0x5be0cd19u};
  unsigned char block[64];
  unsigned long i = 0, rem = 0;
  unsigned long long bits = (unsigned long long)len * 8ULL;
  while (i + 64 <= len) { sha256_block(h, data + i); i += 64; }
  rem = len - i;
  bzero_(block, 64);
  if (rem) bcopy_(block, data + i, rem);
  block[rem] = 0x80;
  if (rem >= 56) { sha256_block(h, block); bzero_(block, 64); }
  for (int j = 0; j < 8; j++) block[63 - j] = (unsigned char)(bits >> (8 * j));
  sha256_block(h, block);
  for (int j = 0; j < 8; j++) {
    out[j*4] = (unsigned char)(h[j] >> 24);
    out[j*4+1] = (unsigned char)(h[j] >> 16);
    out[j*4+2] = (unsigned char)(h[j] >> 8);
    out[j*4+3] = (unsigned char)h[j];
  }
}
static void hex_encode(const unsigned char *in, unsigned long n, char *out) {
  static const char hx[] = "0123456789abcdef";
  for (unsigned long i = 0; i < n; i++) { out[i*2] = hx[in[i] >> 4]; out[i*2+1] = hx[in[i] & 15]; }
  out[n*2] = 0;
}
static void random_hex(char *out, int nbytes) {
  unsigned char b[32];
  if (nbytes > 32) nbytes = 32;
  arc4random_buf(b, (unsigned long)nbytes);
  hex_encode(b, (unsigned long)nbytes, out);
}

static id g_keybag_self = 0;
static void keybag_notify_work(void *ctx);
static void queue_keybag_notify(void);
static void schedule_finish_unlock(void);

// ---------- config ----------
static char g_salt[96];
static char g_hash[96];
static int g_enabled;
static int g_face_enabled;
static int g_face_ready;

static void load_conf(void) {
  char buf[2048];
  g_salt[0] = 0; g_hash[0] = 0; g_enabled = 1; g_face_enabled = 0; g_face_ready = 0;
  int n = read_file(LOCK_CONF, buf, sizeof buf);
  if (n <= 0) return;
  char *p = buf;
  while (*p) {
    char *line = p;
    while (*p && *p != '\n') p++;
    if (*p == '\n') *p++ = 0;
    char *eq = line;
    while (*eq && *eq != '=') eq++;
    if (!*eq) continue;
    *eq++ = 0;
    if (seq(line, "enabled")) g_enabled = (eq[0] == '1' || eq[0] == 'y' || eq[0] == 't');
    else if (seq(line, "pin_salt")) { unsigned long l = slen(eq); if (l >= sizeof g_salt) l = sizeof g_salt - 1; bcopy_(g_salt, eq, l); g_salt[l] = 0; }
    else if (seq(line, "pin_hash")) { unsigned long l = slen(eq); if (l >= sizeof g_hash) l = sizeof g_hash - 1; bcopy_(g_hash, eq, l); g_hash[l] = 0; }
    else if (seq(line, "face_enabled")) g_face_enabled = (eq[0] == '1');
    else if (seq(line, "face_ready")) g_face_ready = (eq[0] == '1');
  }
}

static int conf_enabled(void) { load_conf(); return g_enabled; }
static int conf_face_ready(void) { load_conf(); return g_face_enabled && g_face_ready; }

static void request_refresh(void) {
  write_atomic(REFRESH_REQ, "1\n");
}

static void save_conf(void) {
  char buf[1024]; unsigned long l = 0; buf[0] = 0;
  append(buf, sizeof buf, &l, "enabled="); append(buf, sizeof buf, &l, g_enabled ? "1" : "0"); append(buf, sizeof buf, &l, "\n");
  append(buf, sizeof buf, &l, "pin_salt="); append(buf, sizeof buf, &l, g_salt); append(buf, sizeof buf, &l, "\n");
  append(buf, sizeof buf, &l, "pin_hash="); append(buf, sizeof buf, &l, g_hash); append(buf, sizeof buf, &l, "\n");
  append(buf, sizeof buf, &l, "face_enabled="); append(buf, sizeof buf, &l, g_face_enabled ? "1" : "0"); append(buf, sizeof buf, &l, "\n");
  append(buf, sizeof buf, &l, "face_ready="); append(buf, sizeof buf, &l, g_face_ready ? "1" : "0"); append(buf, sizeof buf, &l, "\n");
  write_atomic(LOCK_CONF, buf);
  request_refresh();
}

static void set_conf_enabled(int enabled) {
  load_conf();
  g_enabled = enabled ? 1 : 0;
  save_conf();
  // Turning a passcode on/off in Settings happens while the phone is in use; keep the
  // current unlocked state. The next host lock (or reboot) locks the native lock screen.
  if (!enabled) write_atomic(LOCK_STATE, "unlocked\n");
  queue_keybag_notify();
}

static int is_unlocked_state(void) {
  if (!conf_enabled()) return 1;
  char buf[64];
  int n = read_file(LOCK_STATE, buf, sizeof buf);
  if (n <= 0) return 0;
  return starts(buf, "unlocked");
}
static void set_lock_state(int unlocked) {
  write_atomic(LOCK_STATE, unlocked ? "unlocked\n" : "locked\n");
  if (g_keybag_self) queue_keybag_notify();
  else request_refresh();
}

static unsigned long long load_fail_count(void) {
  char buf[64];
  if (read_file(FAIL_COUNT, buf, sizeof buf) <= 0) return 0;
  unsigned long long v = 0;
  for (int i = 0; buf[i] >= '0' && buf[i] <= '9'; i++) v = v * 10 + (unsigned long long)(buf[i] - '0');
  return v;
}
static void bump_fail_count(int reset) {
  char buf[64]; unsigned long l = 0; buf[0] = 0;
  unsigned long long v = reset ? 0 : load_fail_count() + 1;
  append_uint(buf, sizeof buf, &l, (unsigned long)v);
  append(buf, sizeof buf, &l, "\n");
  write_atomic(FAIL_COUNT, buf);
}

static int pin_matches_fmt(const char *pin, int colon) {
  unsigned char msg[256];
  unsigned long ml = 0;
  const char *s = g_salt[0] ? g_salt : "idroid";
  while (*s && ml + 2 < sizeof msg) msg[ml++] = (unsigned char)*s++;
  if (colon) msg[ml++] = ':';
  const char *p = pin;
  while (*p && ml + 2 < sizeof msg) msg[ml++] = (unsigned char)*p++;
  unsigned char dig[32]; char hex[65];
  sha256(msg, ml, dig); hex_encode(dig, 32, hex);
  return seq(hex, g_hash);
}
static int pin_matches(const char *pin) {
  if (!pin || !*pin) return 0;
  load_conf();
  if (!g_hash[0]) return seq(pin, "123456"); // safe initial PIN until changed
  return pin_matches_fmt(pin, 1) || pin_matches_fmt(pin, 0); // new + v3 migration format
}

static void set_new_pin(const char *newpin) {
  load_conf();
  if (!newpin || !*newpin) return;
  random_hex(g_salt, 16);
  unsigned char msg[256]; unsigned long ml = 0;
  const char *s = g_salt;
  while (*s && ml + 2 < sizeof msg) msg[ml++] = (unsigned char)*s++;
  msg[ml++] = ':';
  const char *p = newpin;
  while (*p && ml + 2 < sizeof msg) msg[ml++] = (unsigned char)*p++;
  unsigned char dig[32];
  sha256(msg, ml, dig);
  hex_encode(dig, 32, g_hash);
  g_enabled = 1;
  save_conf();
}

static void set_face_flags(int enabled, int ready) {
  load_conf();
  g_face_enabled = enabled ? 1 : 0;
  g_face_ready = ready ? 1 : 0;
  save_conf();
}

static const char *ns_utf8(id obj) {
  if (!obj) return 0;
  resolve_runtime();
  SEL s = sel_registerName("UTF8String");
  if (!class_respondsToSelector(object_getClass(obj), s)) return 0;
  return (const char *)((id (*)(id, SEL))p_objc_msgSend)(obj, s);
}

static id ns_string(const char *c) {
  resolve_runtime();
  Class cls = objc_getClass("NSString");
  if (!cls) return 0;
  return ((id (*)(Class, SEL, const char *))p_objc_msgSend)(cls, sel_registerName("stringWithUTF8String:"), c);
}
static id make_nserror(const char *domain, long code) {
  resolve_runtime();
  Class cls = objc_getClass("NSError");
  if (!cls) return 0;
  id dom = ns_string(domain);
  return ((id (*)(Class, SEL, id, long, id))p_objc_msgSend)(cls, sel_registerName("errorWithDomain:code:userInfo:"), dom, code, (id)0);
}

// ---------- original IMPs ----------
static int (*orig_hasPasscodeSet)(id, SEL);
static int (*orig_hasBeenUnlockedSinceBoot)(id, SEL);
static int (*orig_unlockWithPasscode)(id, SEL, id, id *);
static void (*orig_lockSkippingGrace)(id, SEL, int);
static long long (*orig_state_lockState)(id, SEL);
static unsigned long long (*orig_state_failed)(id, SEL);
static double (*orig_state_backoff)(id, SEL);
static int (*orig_state_effectivelyLocked)(id, SEL);
static int (*orig_state_permBlocked)(id, SEL);
static int (*orig_state_recoveryEnabled)(id, SEL);
static int (*orig_state_recoveryPossible)(id, SEL);
static int (*orig_state_recoveryRequired)(id, SEL);
static int (*orig_state_shouldWipe)(id, SEL);
static int (*orig_isLocked)(id, SEL);
static int (*orig_isUnlocked)(id, SEL);

static int hook_hasPasscodeSet(id self, SEL cmd) {
  (void)self; (void)cmd;
  return conf_enabled() ? 1 : 0;
}
static int hook_hasBeenUnlockedSinceBoot(id self, SEL cmd) {
  (void)self; (void)cmd;
  return is_unlocked_state() ? 1 : 0;
}
static volatile int g_face_ok_once = 0;

// SBFMobileKeyBag._queue_handleKeybagStatusChanged MUST run on its own private serial queue
// (_queue, "com.apple.springboard.keybag"). Calling it on the main queue trips libdispatch's
// queue assertion ("Block was expected to execute on queue [com.apple.springboard.keybag]").
static void keybag_notify_work(void *ctx) {
  (void)ctx; resolve_runtime();
  if (!g_keybag_self) return;
  SEL s = sel_registerName("_queue_handleKeybagStatusChanged");
  if (class_respondsToSelector(object_getClass(g_keybag_self), s))
    ((void (*)(id, SEL))p_objc_msgSend)(g_keybag_self, s);
}
static void *keybag_queue(void) {
  if (!g_keybag_self) return 0;
  Class kc = objc_getClass("SBFMobileKeyBag");
  if (!kc) return 0;
  void *iv = class_getInstanceVariable(kc, "_queue");
  if (!iv) return 0;
  long off = ivar_getOffset(iv);
  if (off <= 0 || off > 512) return 0;
  return *(void **)((char *)g_keybag_self + off);
}
static void queue_keybag_notify(void) {
  resolve_runtime();
  if (!p_objc_msgSend) return;
  if (!g_keybag_self) {
    Class kc = objc_getClass("SBFMobileKeyBag");
    if (kc) {
      SEL si = sel_registerName("sharedInstance");
      if (class_respondsToSelector(object_getClass((id)kc), si))
        g_keybag_self = ((id (*)(Class, SEL))p_objc_msgSend)(kc, si);
    }
  }
  if (!g_keybag_self) return;
  void *q = keybag_queue();
  if (q) dispatch_async_f(q, 0, keybag_notify_work);
  else log_msg("keybag notify: SBFMobileKeyBag _queue unavailable");
}

static int hook_unlockWithPasscode(id self, SEL cmd, id passcode, id *error) {
  g_keybag_self = self;
  const char *s = ns_utf8(passcode);
  int ok = 0;
  if (s && seq(s, "__faceid__")) {
    ok = g_face_ok_once;
    g_face_ok_once = 0;
  } else if (s) {
    ok = pin_matches(s);
  }
  char log[160]; unsigned long l = 0; log[0] = 0;
  append(log, sizeof log, &l, "unlockWithPasscode: ");
  append(log, sizeof log, &l, ok ? "OK" : "FAIL");
  append(log, sizeof log, &l, " passcode_len=");
  append_uint(log, sizeof log, &l, (unsigned long)slen(s));
  log_msg(log);
  if (ok) {
    if (error) *error = 0;
    set_lock_state(1);
    bump_fail_count(1);
    return 1;
  }
  bump_fail_count(0);
  if (error) *error = make_nserror("MKBErrorDomain", 1);
  return 0;
}
static void hook_lockSkippingGrace(id self, SEL cmd, int skipping) {
  (void)self; (void)cmd; (void)skipping;
  set_lock_state(0);
}
static long long hook_lockState(id self, SEL cmd) {
  (void)self; (void)cmd;
  if (!conf_enabled()) return 3; // passcode disabled
  return is_unlocked_state() ? 0 : 1; // 0 unlocked, 1 locked
}
static unsigned long long hook_failedCount(id self, SEL cmd) {
  (void)self; (void)cmd;
  return load_fail_count();
}
static double hook_backoff(id self, SEL cmd) { (void)self; (void)cmd; return 0.0; }
static int hook_effectivelyLocked(id self, SEL cmd) {
  (void)self; (void)cmd;
  return conf_enabled() && !is_unlocked_state();
}
static int hook_zero(id self, SEL cmd) { (void)self; (void)cmd; return 0; }
static long long hook_maxAttempts(id self, SEL cmd) { (void)self; (void)cmd; return 10; }
static int hook_isLocked(id self, SEL cmd) {
  (void)self; (void)cmd;
  return conf_enabled() && !is_unlocked_state();
}
static int hook_isUnlocked(id self, SEL cmd) {
  (void)self; (void)cmd;
  return !conf_enabled() || is_unlocked_state();
}
static void call_block1(id block, id arg);
static int passcode_ok(const char *s);
static volatile int g_unlock_grant = 0;
static int grant_for_passcode(id passcode) {
  const char *s = ns_utf8(passcode);
  int ok = passcode_ok(s);
  char log[160]; unsigned long l = 0; log[0] = 0;
  append(log, sizeof log, &l, "passcode entry: ");
  append(log, sizeof log, &l, ok ? "OK" : "FAIL");
  append(log, sizeof log, &l, " len=");
  append_uint(log, sizeof log, &l, (unsigned long)slen(s));
  log_msg(log);
  if (ok) { g_unlock_grant = 1; set_lock_state(1); bump_fail_count(1); }
  else bump_fail_count(0);
  return ok;
}
static const char *extract_passcode(id opts) {
  if (!opts) return 0;
  resolve_runtime();
  SEL sp = sel_registerName("passcode");
  if (class_respondsToSelector(object_getClass(opts), sp)) {
    id v = ((id (*)(id, SEL))p_objc_msgSend)(opts, sp);
    const char *c = ns_utf8(v);
    if (c) return c;
  }
  SEL ok = sel_registerName("objectForKey:");
  if (class_respondsToSelector(object_getClass(opts), ok)) {
    const char *keys[] = {"passcode", "Passcode", "password", "kMKBPasscodeKey"};
    for (int i = 0; i < 4; i++) {
      id k = ns_string(keys[i]);
      if (!k) continue;
      id v = ((id (*)(id, SEL, id))p_objc_msgSend)(opts, ok, k);
      const char *c = ns_utf8(v);
      if (c) return c;
    }
  }
  return ns_utf8(opts);
}
static int passcode_ok(const char *s) {
  if (!s) return 0;
  if (seq(s, "__faceid__")) { int ok = g_face_ok_once; g_face_ok_once = 0; return ok; }
  return pin_matches(s);
}
static int hook_unlockWithOptions(id self, SEL cmd, id opts, id *error) {
  g_keybag_self = self;
  const char *s = extract_passcode(opts);
  int ok;
  if (g_unlock_grant) { g_unlock_grant = 0; ok = 1; }
  else ok = passcode_ok(s);
  char log[160]; unsigned long l = 0; log[0] = 0;
  append(log, sizeof log, &l, "SBFMobileKeyBag unlockWithOptions: ");
  append(log, sizeof log, &l, ok ? "OK" : "FAIL");
  append(log, sizeof log, &l, " len=");
  append_uint(log, sizeof log, &l, (unsigned long)slen(s));
  log_msg(log);
  if (ok) {
    if (error) *error = 0;
    set_lock_state(1);
    bump_fail_count(1);
    return 1;
  }
  bump_fail_count(0);
  if (error) *error = make_nserror("MKBErrorDomain", 1);
  return 0;
}
static int hook_authenticatePasscode(id self, SEL cmd, id vc, id passcode) {
  (void)self; (void)cmd; (void)vc;
  const char *s = ns_utf8(passcode);
  int ok = passcode_ok(s);
  char log[160]; unsigned long l = 0; log[0] = 0;
  append(log, sizeof log, &l, "authenticatePasscode: ");
  append(log, sizeof log, &l, ok ? "OK" : "FAIL");
  append(log, sizeof log, &l, " len=");
  append_uint(log, sizeof log, &l, (unsigned long)slen(s));
  log_msg(log);
  if (ok) { set_lock_state(1); bump_fail_count(1); return 1; }
  bump_fail_count(0);
  return 0;
}
static void (*orig_attemptUnlock)(id, SEL, id);
static int (*orig_au2)(id, SEL, id, int);
static int (*orig_au3)(id, SEL, id, int, int);
static int (*orig_au4)(id, SEL, id, int, int, id);
static void (*orig_au5)(id, SEL, id, int, id);
static void hook_attemptUnlock(id self, SEL cmd, id passcode) {
  int ok = grant_for_passcode(passcode);
  if (orig_attemptUnlock) { orig_attemptUnlock(self, cmd, passcode); return; }
  if (ok) schedule_finish_unlock();
}
static int hook_attemptUnlock2(id self, SEL cmd, id passcode, int finish) {
  int ok = grant_for_passcode(passcode);
  if (orig_au2) return orig_au2(self, cmd, passcode, finish);
  if (ok && finish) schedule_finish_unlock();
  return ok;
}
static int hook_attemptUnlock3(id self, SEL cmd, id passcode, int mesa, int finish) {
  (void)mesa;
  int ok = grant_for_passcode(passcode);
  if (orig_au3) return orig_au3(self, cmd, passcode, mesa, finish);
  if (ok && finish) schedule_finish_unlock();
  return ok;
}
static int hook_attemptUnlock4(id self, SEL cmd, id passcode, int mesa, int finish, id comp) {
  (void)mesa;
  int ok = grant_for_passcode(passcode);
  if (orig_au4) return orig_au4(self, cmd, passcode, mesa, finish, comp);
  if (ok && finish) schedule_finish_unlock();
  if (comp) call_block1(comp, ok ? (id)(long)1 : 0);
  return ok;
}
static void hook_attemptUnlock5(id self, SEL cmd, id passcode, int finish, id comp) {
  int ok = grant_for_passcode(passcode);
  if (orig_au5) { orig_au5(self, cmd, passcode, finish, comp); return; }
  if (ok && finish) schedule_finish_unlock();
  if (comp) call_block1(comp, ok ? (id)(long)1 : 0);
}

// Settings / MobileKeyBag.framework: native "Change Passcode" / "Turn Passcode On/Off" funnels through these.
static char g_pending_pin[32];
static int hook_ret0(id self, SEL cmd) { (void)self; (void)cmd; return 0; }

static int hook_beginRecovery(id self, SEL cmd, id pin, id *error) {
  (void)self; (void)cmd;
  const char *p = ns_utf8(pin);
  int ok = p && pin_matches(p);
  if (error) *error = ok ? 0 : make_nserror("MKBErrorDomain", 1);
  log_msg(ok ? "SBFMobileKeyBag beginRecovery OK" : "SBFMobileKeyBag beginRecovery FAIL");
  return ok;
}
static int hook_beginRecovery1(id self, SEL cmd, id pin) {
  (void)self; (void)cmd;
  const char *p = ns_utf8(pin);
  int ok = p && pin_matches(p);
  log_msg(ok ? "SBFMobileKeyBag beginRecovery1 OK" : "SBFMobileKeyBag beginRecovery1 FAIL");
  return ok;
}
static int hook_validatePasscode(id self, SEL cmd, id pin) {
  (void)self; (void)cmd;
  const char *p = ns_utf8(pin);
  int ok = p && pin_matches(p);
  log_msg(ok ? "SBFMobileKeyBag validatePasscode OK" : "SBFMobileKeyBag validatePasscode FAIL");
  return ok;
}
static int hook_validatePasscodeErr(id self, SEL cmd, id pin, id *error) {
  (void)self; (void)cmd;
  const char *p = ns_utf8(pin);
  int ok = p && pin_matches(p);
  if (error) *error = ok ? 0 : make_nserror("MKBErrorDomain", 1);
  return ok;
}
static void hook_lockSkippingGraceBool(id self, SEL cmd, int skipping) { (void)self; (void)cmd; (void)skipping; set_lock_state(0); }

struct idroid_block_hdr { void *isa; int flags; int reserved; void *invoke; };
static void call_block1(id block, id arg) {
  if (!block) return;
  struct idroid_block_hdr *h = (struct idroid_block_hdr *)block;
  if (!h->invoke) return;
  ((void (*)(id, id))h->invoke)(block, arg);
}
// SBFMobileKeyBag createStashBag completions have used both BOOL success (iOS 12-15) and
// NSError *error (later releases). Read the block signature so each caller gets the right thing.
static void call_stash_completion(id block) {
  if (!block) return;
  resolve_runtime();
  const char *(*sigfn)(id) = (const char *(*)(id))dlsym(RTLD_DEFAULT, "_Block_signature");
  const char *sig = sigfn ? sigfn(block) : 0;
  int scalar = 0;
  if (sig) {
    const char *p = sig;
    while (*p && *p != '@') p++;
    if (p[0] == '@' && p[1] == '?') {
      p += 2;
      while (*p >= '0' && *p <= '9') p++;
      while (*p == 'r' || *p == 'n' || *p == 'N' || *p == 'o' || *p == 'O' || *p == 'R' || *p == 'V') p++;
      if (*p && *p != '@' && *p != '^' && *p != '*') scalar = 1;
    }
  }
  call_block1(block, scalar ? (id)(long)1 : 0);
}
static void hook_createStashBagComp(id self, SEL cmd, id bag, id comp) {
  (void)self; (void)cmd; (void)bag;
  call_stash_completion(comp);
}
static void hook_createStashBagCompQ(id self, SEL cmd, id bag, id comp, id q) {
  (void)self; (void)cmd; (void)bag; (void)q;
  call_stash_completion(comp);
}
static int hook_queueVerifyStash(id self, SEL cmd, long long expected) { (void)self; (void)cmd; (void)expected; return 1; }

static int hook_stashCreate(id self, SEL cmd, id secret, int mode) {
  (void)self; (void)cmd; (void)mode;
  const char *p = ns_utf8(secret);
  g_pending_pin[0] = 0;
  if (p && *p) {
    unsigned long n = slen(p);
    if (n >= sizeof g_pending_pin) n = sizeof g_pending_pin - 1;
    bcopy_(g_pending_pin, p, n);
    g_pending_pin[n] = 0;
  }
  log_msg("MKBKeyStoreDevice stashCreateWithSecret");
  return 0;
}
static int hook_stashCommit(id self, SEL cmd) {
  (void)self; (void)cmd;
  if (g_pending_pin[0]) {
    set_new_pin(g_pending_pin);
    g_pending_pin[0] = 0;
    log_msg("MKBKeyStoreDevice stashCommit: new passcode saved");
  } else {
    log_msg("MKBKeyStoreDevice stashCommit: no pending passcode");
  }
  return 0;
}
static int hook_stashDestroy(id self, SEL cmd) {
  (void)self; (void)cmd;
  g_pending_pin[0] = 0;
  return 0;
}
static int hook_stashVerify(id self, SEL cmd, int *validity) {
  (void)self; (void)cmd;
  if (validity) *validity = 1;
  log_msg("MKBKeyStoreDevice stashVerify -> valid");
  return 0;
}
static id hook_ret_nil(id self, SEL cmd) { (void)self; (void)cmd; return 0; }

static int hook_changeSecret1(id self, SEL cmd, id escrow, id oldp, id newp, id opaque, int keep) {
  (void)self; (void)cmd; (void)escrow; (void)opaque; (void)keep;
  const char *o = ns_utf8(oldp), *n = ns_utf8(newp);
  int old_ok = (o && pin_matches(o)) || (!conf_enabled() && (!o || !*o));
  if (!old_ok) { log_msg("MKBKeyStoreDevice changeSecret1: wrong old passcode"); return 11; }
  if (!n || !*n) {
    set_conf_enabled(0);
    log_msg("MKBKeyStoreDevice changeSecret1: passcode removed");
    return 0;
  }
  set_new_pin(n);
  log_msg("MKBKeyStoreDevice changeSecret1: passcode changed");
  return 0;
}
static int hook_changeSecret2(id self, SEL cmd, id oldp, id newp, id opaque) {
  (void)self; (void)cmd; (void)opaque;
  const char *o = ns_utf8(oldp), *n = ns_utf8(newp);
  int old_ok = (o && pin_matches(o)) || (!conf_enabled() && (!o || !*o));
  if (!old_ok) { log_msg("MKBKeyStoreDevice changeSecret2: wrong old passcode"); return 11; }
  if (!n || !*n) {
    set_conf_enabled(0);
    log_msg("MKBKeyStoreDevice changeSecret2: passcode removed");
    return 0;
  }
  set_new_pin(n);
  log_msg("MKBKeyStoreDevice changeSecret2: passcode changed");
  return 0;
}
static int hook_getLockStateUser(id self, SEL cmd, int user, int extended, int *info) {
  (void)self; (void)cmd; (void)user; (void)extended;
  if (info) *info = (int)hook_lockState(0, 0);
  return 1;
}
static int hook_classKeysGen(id self, SEL cmd, id secret, int option) {
  (void)self; (void)cmd; (void)secret; (void)option;
  return 0;
}

// ---------- Preferences / Settings native passcode + Face ID UI integration ----------
static id obj_retain_(id obj) {
  resolve_runtime();
  if (!obj) return 0;
  return ((id (*)(id, SEL))p_objc_msgSend)(obj, sel_registerName("retain"));
}
static void obj_release_(id obj) {
  resolve_runtime();
  if (!obj) return;
  ((void (*)(id, SEL))p_objc_msgSend)(obj, sel_registerName("release"));
}
static id g_enroll_vc = 0;
static volatile int g_enroll_running = 0;
static volatile int g_enroll_result_ok = 0;

static int ui_responds(id obj, const char *selname) {
  if (!obj) return 0;
  resolve_runtime();
  return class_respondsToSelector(object_getClass(obj), sel_registerName(selname));
}
static void ui_reload(id vc) {
  if (!vc) return;
  resolve_runtime();
  SEL s = sel_registerName("reloadSpecifiers");
  if (class_respondsToSelector(object_getClass(vc), s))
    ((void (*)(id, SEL))p_objc_msgSend)(vc, s);
}
static void ui_show_alert(id vc, const char *title, const char *msg) {
  resolve_runtime();
  if (!vc || !p_objc_msgSend) return;
  Class ac = objc_getClass("UIAlertController");
  Class aa = objc_getClass("UIAlertAction");
  if (!ac || !aa) { log_msg("Preferences: UIAlertController unavailable"); return; }
  id alert = ((id (*)(Class, SEL, id, id, long))p_objc_msgSend)(ac,
      sel_registerName("alertControllerWithTitle:message:preferredStyle:"),
      ns_string(title), ns_string(msg), 1);
  if (!alert) return;
  id action = ((id (*)(Class, SEL, id, long, id))p_objc_msgSend)(aa,
      sel_registerName("actionWithTitle:style:handler:"), ns_string("\xe5\xa5\xbd"), 0, 0);
  if (action)
    ((void (*)(id, SEL, id))p_objc_msgSend)(alert, sel_registerName("addAction:"), action);
  ((void (*)(id, SEL, id, int, id))p_objc_msgSend)(vc,
      sel_registerName("presentViewController:animated:completion:"), alert, 1, 0);
}
static void ui_show_progress(id vc) {
  resolve_runtime();
  if (!vc || !p_objc_msgSend) return;
  Class ac = objc_getClass("UIAlertController");
  if (!ac) return;
  id alert = ((id (*)(Class, SEL, id, id, long))p_objc_msgSend)(ac,
      sel_registerName("alertControllerWithTitle:message:preferredStyle:"),
      ns_string("\xe8\xae\xbe\xe7\xbd\xae Face ID"),
      ns_string("\xe8\xaf\xb7\xe6\xad\xa3\xe5\xaf\xb9\xe6\x89\x8b\xe6\x9c\xba\xe5\x89\x8d\xe7\xbd\xae\xe6\x91\x84\xe5\x83\x8f\xe5\xa4\xb4\xe5\xb9\xb6\xe4\xbf\x9d\xe6\x8c\x81\xe4\xb8\x8d\xe5\x8a\xa8\xef\xbc\x8c\xe6\xad\xa3\xe5\x9c\xa8\xe5\xbd\x95\xe5\x85\xa5 2D \xe9\x9d\xa2\xe5\xae\xb9\xe2\x80\xa6"), 1);
  if (!alert) return;
  ((void (*)(id, SEL, id, int, id))p_objc_msgSend)(vc,
      sel_registerName("presentViewController:animated:completion:"), alert, 1, 0);
}
static void ui_dismiss_presented(id vc) {
  if (!ui_responds(vc, "presentedViewController")) return;
  id p = ((id (*)(id, SEL))p_objc_msgSend)(vc, sel_registerName("presentedViewController"));
  if (p && ui_responds(vc, "dismissViewControllerAnimated:completion:"))
    ((void (*)(id, SEL, int, id))p_objc_msgSend)(vc, sel_registerName("dismissViewControllerAnimated:completion:"), 0, 0);
}
static void enroll_show_result_work(void *ctx) {
  (void)ctx;
  id vc = g_enroll_vc;
  if (!vc) return;
  if (g_enroll_result_ok) {
    ui_show_alert(vc, "Face ID \xe5\xb7\xb2\xe8\xae\xbe\xe7\xbd\xae",
        "2D \xe9\x9d\xa2\xe5\xae\xb9\xe5\xb7\xb2\xe4\xbf\x9d\xe5\xad\x98\xef\xbc\x8c\xe5\x8f\xaf\xe7\x94\xa8\xe4\xba\x8e\xe8\xa7\xa3\xe9\x94\x81 iOS \xe9\x94\x81\xe5\xb1\x8f\xe3\x80\x82");
  } else {
    ui_show_alert(vc, "Face ID \xe8\xae\xbe\xe7\xbd\xae\xe5\xa4\xb1\xe8\xb4\xa5",
        "\xe6\x9c\xaa\xe8\x83\xbd\xe5\xae\x8c\xe6\x88\x90\xe5\xbd\x95\xe5\x85\xa5\xe3\x80\x82\xe8\xaf\xb7\xe5\x85\x88\xe7\xbb\x99 iDroid \xe6\x8e\x88\xe4\xba\x88\xe7\x9b\xb8\xe6\x9c\xba\xe6\x9d\x83\xe9\x99\x90\xef\xbc\x8c\xe5\xb9\xb6\xe6\xad\xa3\xe5\xaf\xb9\xe5\x89\x8d\xe7\xbd\xae\xe6\x91\x84\xe5\x83\x8f\xe5\xa4\xb4\xe5\x90\x8e\xe9\x87\x8d\xe8\xaf\x95\xe3\x80\x82");
  }
  obj_release_(vc);
  g_enroll_vc = 0;
  g_enroll_running = 0;
}
static void *enroll_show_result_thread(void *arg) {
  (void)arg;
  usleep(350000);
  dispatch_async_f(IMAIN_QUEUE, 0, enroll_show_result_work);
  return 0;
}
static void enroll_finish_work(void *ctx) {
  (void)ctx;
  id vc = g_enroll_vc;
  if (!vc) { g_enroll_running = 0; return; }
  log_msg(g_enroll_result_ok ? "Settings Face ID enrollment OK" : "Settings Face ID enrollment FAILED");
  ui_dismiss_presented(vc);
  ui_reload(vc);
  unsigned long th = 0;
  if (pthread_create(&th, 0, enroll_show_result_thread, 0) == 0) pthread_detach(th);
}
static void *enroll_wait_thread(void *arg) {
  (void)arg;
  int ok = 0;
  for (int i = 0; i < 72; i++) {
    usleep(100000);
    char b[32];
    int n = read_file(ENROLL_RES, b, sizeof b);
    if (n > 0) { ok = b[0] == '1'; break; }
  }
  unlink(ENROLL_REQ);
  unlink(ENROLL_RES);
  g_enroll_result_ok = ok;
  dispatch_async_f(IMAIN_QUEUE, 0, enroll_finish_work);
  return 0;
}
static void start_face_enroll(id vc) {
  if (!vc || g_enroll_running) return;
  g_enroll_running = 1;
  if (!g_enroll_vc) g_enroll_vc = obj_retain_(vc);
  unlink(ENROLL_RES);
  unlink(ENROLL_REQ);
  write_atomic(ENROLL_REQ, "1\n");
  ui_show_progress(vc);
  unsigned long th = 0;
  if (pthread_create(&th, 0, enroll_wait_thread, 0) == 0) pthread_detach(th);
  else { g_enroll_running = 0; }
}
static void hook_enrollBiometric(id self, SEL cmd) { (void)cmd; start_face_enroll(self); }
static void hook_enrollSpecifier(id self, SEL cmd, id specifier) { (void)cmd; (void)specifier; start_face_enroll(self); }
static int hook_isEnrolled(id self, SEL cmd) { (void)self; (void)cmd; return conf_face_ready() ? 1 : 0; }
static int hook_isEnrollmentAvailable(id self, SEL cmd) { (void)self; (void)cmd; return conf_enabled() ? 1 : 0; }
static int hook_isPasscodeSetPref(id self, SEL cmd) { (void)self; (void)cmd; return conf_enabled() ? 1 : 0; }
static int hook_isBiometricEditingAllowed(id self, SEL cmd) { (void)self; (void)cmd; return 1; }
static int hook_hasPasscodeAndBiometric(id self, SEL cmd) { (void)self; (void)cmd; return (conf_enabled() && conf_face_ready()) ? 1 : 0; }
static void hook_deleteAllIdentities(id self, SEL cmd) {
  (void)cmd;
  unlink(FACE_CLEAR_RES);
  unlink(FACE_CLEAR_REQ);
  write_atomic(FACE_CLEAR_REQ, "1\n");
  set_face_flags(0, 0);
  log_msg("Settings: Face ID identities deleted");
  ui_reload(self);
}
static void hook_setBiometricUnlockEnabled(id self, SEL cmd, id value, id specifier) {
  (void)cmd; (void)specifier;
  int on = 0;
  resolve_runtime();
  if (value) {
    if (ui_responds(value, "boolValue"))
      on = ((int (*)(id, SEL))p_objc_msgSend)(value, sel_registerName("boolValue")) != 0;
    else {
      const char *s = ns_utf8(value);
      on = s && (s[0] == '1' || s[0] == 'Y' || s[0] == 'y' || s[0] == 'T' || s[0] == 't');
    }
  }
  load_conf();
  g_face_enabled = on ? 1 : 0;
  save_conf();
  log_msg(on ? "Settings: Face ID unlock enabled" : "Settings: Face ID unlock disabled");
  ui_reload(self);
}

// DevicePINController is the native PIN keypad used by Settings for Turn On / Change / Turn Off Passcode.
static int hook_attemptValidationWithPIN(id self, SEL cmd, id pin) {
  (void)self; (void)cmd;
  const char *p = ns_utf8(pin);
  int ok = p && pin_matches(p);
  log_msg(ok ? "DevicePINController validate old passcode OK" : "DevicePINController validate old passcode FAIL");
  return ok;
}
static int hook_validatePIN(id self, SEL cmd, id pin) {
  (void)self; (void)cmd;
  const char *p = ns_utf8(pin);
  return p && pin_matches(p);
}
static int hook_pinIsAcceptable(id self, SEL cmd, id pin, id *error) {
  (void)self; (void)cmd;
  const char *p = ns_utf8(pin);
  if (error) *error = 0;
  if (!p) return 0;
  unsigned long n = slen(p);
  if (n < 4 || n > 8) return 0;
  for (unsigned long i = 0; i < n; i++) if (p[i] < '0' || p[i] > '9') return 0;
  return 1;
}
static void hook_removePinWithOldPassword(id self, SEL cmd, id oldp) {
  (void)cmd; (void)oldp;
  set_conf_enabled(0);
  log_msg("DevicePINController: passcode turned off in Settings");
  resolve_runtime();
  SEL s = sel_registerName("performActionAfterPINRemove");
  if (class_respondsToSelector(object_getClass(self), s))
    ((void (*)(id, SEL))p_objc_msgSend)(self, s);
}

static void call_pin_completion(id block, int ok) {
  if (!block) return;
  resolve_runtime();
  const char *(*sigfn)(id) = (const char *(*)(id))dlsym(RTLD_DEFAULT, "_Block_signature");
  const char *sig = sigfn ? sigfn(block) : 0;
  int wants_object = 0;
  if (sig) {
    const char *p = sig;
    while (*p && *p != '@') p++;
    if (p[0] == '@' && p[1] == '?') {
      p += 2;
      while (*p >= '0' && *p <= '9') p++;
      if (*p == '@') wants_object = 1;
    }
  }
  call_block1(block, wants_object ? 0 : (id)(long)(ok ? 1 : 0));
}
static void pin_set_done(id self) {
  resolve_runtime();
  SEL s = sel_registerName("performActionAfterPINSet");
  if (class_respondsToSelector(object_getClass(self), s))
    ((void (*)(id, SEL))p_objc_msgSend)(self, s);
}
static void hook_setPINCompletion(id self, SEL cmd, id pin, id completion) {
  (void)cmd;
  const char *p = ns_utf8(pin);
  if (!p || !*p) { call_pin_completion(completion, 0); return; }
  set_new_pin(p);
  log_msg("DevicePINController: setPIN completion -> saved");
  call_pin_completion(completion, 1);
  pin_set_done(self);
}
static void hook_setPINSingle(id self, SEL cmd, id pin) {
  (void)cmd;
  const char *p = ns_utf8(pin);
  if (!p || !*p) return;
  set_new_pin(p);
  log_msg("DevicePINController: setPIN -> saved");
  pin_set_done(self);
}

static int install_class_method(Class cls, const char *name, IMP imp, IMP *orig) {
  if (!cls) return 0;
  Class meta = object_getClass((id)cls);
  if (!meta) return 0;
  SEL sel = sel_registerName(name);
  Method m = class_getInstanceMethod(meta, sel);
  if (!m) return 0;
  IMP old = method_getImplementation(m);
  if (old == imp) return 1;
  if (orig) *orig = old;
  Class sup = class_getSuperclass(meta);
  if (sup && class_getInstanceMethod(sup, sel) == m) {
    const char *types = method_getTypeEncoding(m);
    if (types && class_addMethod(meta, sel, imp, types)) return 1;
  }
  method_setImplementation(m, imp);
  return 1;
}
static id hook_passcodeViewUsersCurrent(id self_cls, SEL cmd) {
  resolve_runtime();
  SEL s = sel_registerName("passcodeLockViewForStyle:");
  if (p_objc_msgSend && class_respondsToSelector(object_getClass((id)self_cls), s)) {
    id v = ((id (*)(id, SEL, int))p_objc_msgSend)(self_cls, s, 1);
    if (v) {
      const char *vn = class_getName(object_getClass(v));
      char l[160]; unsigned long n = 0; l[0] = 0;
      append(l, sizeof l, &n, "Passcode UI: forced numeric keypad class=");
      append(l, sizeof l, &n, vn ? vn : "unknown");
      log_msg(l);
      return v;
    }
  }
  return 0;
}
static id hook_passcodeLightViewUsersCurrent(id self_cls, SEL cmd) {
  resolve_runtime();
  SEL s = sel_registerName("lightPasscodeLockViewForStyle:");
  if (p_objc_msgSend && class_respondsToSelector(object_getClass((id)self_cls), s)) {
    id v = ((id (*)(id, SEL, int))p_objc_msgSend)(self_cls, s, 1);
    if (v) {
      log_msg("Passcode UI: forced light numeric keypad style=1");
      return v;
    }
  }
  return 0;
}
static id hook_passcodeViewForStyle(id self_cls, SEL cmd, int style) {
  (void)style; resolve_runtime();
  SEL s = sel_registerName("_passcodeLockViewForStyle:withLightStyle:");
  if (p_objc_msgSend && class_respondsToSelector(object_getClass((id)self_cls), s))
    return ((id (*)(id, SEL, int, int))p_objc_msgSend)(self_cls, s, 1, 0);
  return 0;
}
static id hook_passcodeLightViewForStyle(id self_cls, SEL cmd, int style) {
  (void)style; resolve_runtime();
  SEL s = sel_registerName("_passcodeLockViewForStyle:withLightStyle:");
  if (p_objc_msgSend && class_respondsToSelector(object_getClass((id)self_cls), s))
    return ((id (*)(id, SEL, int, int))p_objc_msgSend)(self_cls, s, 1, 1);
  return 0;
}
static int install_method(Class cls, const char *name, IMP imp, IMP *orig);
static int install_class_method(Class cls, const char *name, IMP imp, IMP *orig);
static int hook_mc_screen_type(id self, SEL cmd) { (void)self; (void)cmd; return 1; }
static int hook_mc_screen_type_out(id self, SEL cmd, int *out) { (void)self; (void)cmd; if (out) *out = 2; return 1; }
static int hook_mc_chars_type(id cls, SEL cmd, id chars) { (void)cls; (void)cmd; (void)chars; return 1; }
static int hook_mc_chars_type_out(id cls, SEL cmd, id chars, int *out) { (void)cls; (void)cmd; (void)chars; if (out) *out = 2; return 1; }
static id (*orig_withKeyboard_init)(id, SEL, int);
static id hook_withKeyboard_init(id self, SEL cmd, int light) {
  resolve_runtime();
  Class f = objc_getClass("SBUIPasscodeLockViewFactory");
  SEL priv = sel_registerName("_passcodeLockViewForStyle:withLightStyle:");
  if (f && p_objc_msgSend && class_respondsToSelector(object_getClass((id)f), priv)) {
    id v = ((id (*)(id, SEL, int, int))p_objc_msgSend)(f, priv, 1, light);
    if (v) {
      log_msg("Passcode UI: swapped keyboard view for numeric keypad");
      obj_release_(self);
      return v;
    }
  }
  if (orig_withKeyboard_init) return orig_withKeyboard_init(self, cmd, light);
  return self;
}
static void hook_passcode_policy(void) {
  int n = 0;
  Class mc = objc_getClass("MCPasscodeManager");
  if (mc) {
    n += install_method(mc, "currentUnlockScreenType", (IMP)hook_mc_screen_type, 0);
    n += install_method(mc, "currentUnlockSimplePasscodeType", (IMP)hook_mc_screen_type, 0);
    n += install_class_method(mc, "unlockScreenTypeForPasscodeCharacteristics:", (IMP)hook_mc_chars_type, 0);
    n += install_class_method(mc, "unlockScreenTypeForPasscodeCharacteristics:outSimplePasscodeType:", (IMP)hook_mc_chars_type_out, 0);
    n += install_class_method(mc, "unlockScreenTypeForRestrictions:", (IMP)hook_mc_chars_type, 0);
    n += install_class_method(mc, "unlockScreenTypeForRestrictions:outSimplePasscodeType:", (IMP)hook_mc_chars_type_out, 0);
  }
  Class pc = objc_getClass("MCProfileConnection");
  if (pc) {
    n += install_method(pc, "unlockScreenTypeWithOutSimplePasscodeType:", (IMP)hook_mc_screen_type_out, 0);
    n += install_method(pc, "currentUnlockScreenType", (IMP)hook_mc_screen_type, 0);
  }
  Class kb = objc_getClass("SBUIPasscodeLockViewWithKeyboard");
  if (kb) n += install_method(kb, "initWithLightStyle:", (IMP)hook_withKeyboard_init, (IMP *)&orig_withKeyboard_init);
  Class pin = objc_getClass("DevicePINController");
  if (pin) n += install_method(pin, "requiresKeyboard", (IMP)hook_zero, 0);
  char l[96]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "Passcode policy hooks armed: ");
  append_uint(l, sizeof l, &u, (unsigned long)n);
  log_msg(l);
}
static void hook_passcode_ui(void) {
  Class f = objc_getClass("SBUIPasscodeLockViewFactory");
  if (!f) { log_msg("Passcode UI: factory class missing"); return; }
  int a = install_class_method(f, "passcodeLockViewForUsersCurrentStyle", (IMP)hook_passcodeViewUsersCurrent, 0);
  int b = install_class_method(f, "lightPasscodeLockViewForUsersCurrentStyle", (IMP)hook_passcodeLightViewUsersCurrent, 0);
  install_class_method(f, "passcodeLockViewForStyle:", (IMP)hook_passcodeViewForStyle, 0);
  install_class_method(f, "lightPasscodeLockViewForStyle:", (IMP)hook_passcodeLightViewForStyle, 0);
  char l[128]; unsigned long n = 0; l[0] = 0;
  append(l, sizeof l, &n, "Passcode UI: factory hooks=");
  append_uint(l, sizeof l, &n, (unsigned long)a);
  append(l, sizeof l, &n, ",");
  append_uint(l, sizeof l, &n, (unsigned long)b);
  log_msg(l);
}

static int install_method(Class cls, const char *name, IMP imp, IMP *orig) {
  if (!cls) return 0;
  SEL sel = sel_registerName(name);
  Method m = class_getInstanceMethod(cls, sel);
  if (!m) return 0;
  IMP old = method_getImplementation(m);
  if (old == imp) return 1;
  if (orig) *orig = old;
  Class sup = class_getSuperclass(cls);
  if (sup && class_getInstanceMethod(sup, sel) == m) {
    const char *types = method_getTypeEncoding(m);
    if (types && class_addMethod(cls, sel, imp, types)) return 1;
  }
  method_setImplementation(m, imp);
  return 1;
}

static id (*orig_pin_specifiers)(id, SEL);
static int g_face_rows_logged = 0;
static id hook_faceGet(id self, SEL cmd) {
  (void)self; (void)cmd;
  resolve_runtime();
  Class n = objc_getClass("NSNumber");
  if (!n) return 0;
  return ((id (*)(Class, SEL, int))p_objc_msgSend)(n, sel_registerName("numberWithBool:"), conf_face_ready() ? 1 : 0);
}
static void hook_faceSet(id self, SEL cmd, id value) {
  (void)cmd;
  resolve_runtime();
  int on = value && ui_responds(value, "boolValue") &&
           ((int (*)(id, SEL))p_objc_msgSend)(value, sel_registerName("boolValue")) != 0;
  if (on) {
    if (!conf_face_ready()) start_face_enroll(self);
    else set_face_flags(1, 1);
  } else set_face_flags(0, 0);
  log_msg(on ? "Settings: Face ID switch ON" : "Settings: Face ID switch OFF");
  ui_reload(self);
}
static int face_rows_present(id arr) {
  if (!arr || !ui_responds(arr, "count")) return 0;
  long n = ((long (*)(id, SEL))p_objc_msgSend)(arr, sel_registerName("count"));
  for (long i = 0; i < n && i < 64; i++) {
    id row = ((id (*)(id, SEL, long))p_objc_msgSend)(arr, sel_registerName("objectAtIndex:"), i);
    if (!ui_responds(row, "name")) continue;
    const char *nm = ns_utf8(((id (*)(id, SEL))p_objc_msgSend)(row, sel_registerName("name")));
    if (nm && contains(nm, "Face ID") && contains(nm, "\xe8\xa7\xa3\xe9\x94\x81")) return 1;
  }
  return 0;
}
static id face_rows_array(id arr, id target) {
  resolve_runtime();
  Class ma = objc_getClass("NSMutableArray");
  Class ps = objc_getClass("PSSpecifier");
  if (!ma || !ps || !arr) return 0;
  id m = ((id (*)(Class, SEL, id))p_objc_msgSend)(ma, sel_registerName("arrayWithArray:"), arr);
  if (!m) return 0;
  SEL bsel = sel_registerName("buttonSpecifierWithTitle:target:action:confirmationInfo:");
  SEL ssel = sel_registerName("preferenceSpecifierNamed:target:set:get:detail:cell:edit:");
  id grp = ((id (*)(Class, SEL, id, id, SEL, SEL, Class, long long, Class))p_objc_msgSend)(
      ps, ssel, ns_string("Face ID\xef\xbc\x88" "2D \xe9\x9d\xa2\xe5\xae\xb9\xef\xbc\x89"), target, 0, 0, 0, 0LL, 0);
  id enroll = ((id (*)(Class, SEL, id, id, SEL, id))p_objc_msgSend)(
      ps, bsel, ns_string("\xe8\xae\xbe\xe7\xbd\xae Face ID"), target, sel_registerName("idroidFaceEnroll"), 0);
  id sw = ((id (*)(Class, SEL, id, id, SEL, SEL, Class, long long, Class))p_objc_msgSend)(
      ps, ssel, ns_string("Face ID \xe8\xa7\xa3\xe9\x94\x81"), target,
      sel_registerName("idroidFaceSet:"), sel_registerName("idroidFaceGet"), 0, 6LL, 0);
  id clr = ((id (*)(Class, SEL, id, id, SEL, id))p_objc_msgSend)(
      ps, bsel, ns_string("\xe6\xb8\x85\xe9\x99\xa4 Face ID \xe6\x95\xb0\xe6\x8d\xae"), target, sel_registerName("idroidFaceClear"), 0);
  id rows[4] = { grp, enroll, sw, clr };
  for (int i = 0; i < 4; i++)
    if (rows[i]) ((void (*)(id, SEL, id))p_objc_msgSend)(m, sel_registerName("addObject:"), rows[i]);
  if (!g_face_rows_logged) { g_face_rows_logged = 1; log_msg("Settings: Face ID rows injected into DevicePINController"); }
  return m;
}
static id hook_pin_specifiers(id self, SEL cmd) {
  resolve_runtime();
  id arr = orig_pin_specifiers ? orig_pin_specifiers(self, cmd) : 0;
  if (!arr || face_rows_present(arr)) return arr;
  id m = face_rows_array(arr, self);
  return m ? m : arr;
}
static void (*orig_pin_setSpecifiers)(id, SEL, id);
static void hook_pin_setSpecifiers(id self, SEL cmd, id arr) {
  resolve_runtime();
  id use = arr;
  if (arr && !face_rows_present(arr)) {
    id m = face_rows_array(arr, self);
    if (m) use = m;
  }
  if (orig_pin_setSpecifiers) orig_pin_setSpecifiers(self, cmd, use);
}
static int hook_cap_one(id self, SEL cmd) { (void)self; (void)cmd; return 1; }
static int hook_cap_two(id self, SEL cmd) { (void)self; (void)cmd; return 2; }
// ---- Native "Set Up Face ID" entry: pretend enrollment succeeds ----
static void hook_faceid_enroll_spec(id self, SEL cmd, id specifier) {
  (void)cmd; (void)specifier;
  set_face_flags(1, 1);
  log_msg("Settings: native Face ID enrollment simulated -> enrolled");
  ui_reload(self);
}
static void hook_faceid_enroll_entry(void) {
  resolve_runtime();
  static const char *sels[] = {
      "startFaceIDEnrollmentWithSpecifier:", "startEnrollmentWithSpecifier:", 0};
  int count = objc_getClassList(0, 0);
  if (count <= 0) return;
  Class *all = (Class *)malloc((unsigned long)count * sizeof(Class));
  if (!all) return;
  int got = objc_getClassList(all, count);
  int n = 0;
  for (int i = 0; i < got; i++) {
    const char *cn = class_getName(all[i]);
    if (!cn) continue;
    if (!(contains(cn, "Pearl") || contains(cn, "Passcode") || contains(cn, "PSUI") ||
          contains(cn, "Biometric"))) continue;
    for (int j = 0; sels[j]; j++) {
      SEL sel = sel_registerName(sels[j]);
      if (class_getInstanceMethod(all[i], sel)) {
        n += install_method(all[i], sels[j], (IMP)hook_faceid_enroll_spec, 0);
        if (n > 0) {
          char l[160]; unsigned long u = 0; l[0] = 0;
          append(l, sizeof l, &u, "faceid enroll entry: hooked ");
          append(l, sizeof l, &u, cn);
          append(l, sizeof l, &u, " ");
          append(l, sizeof l, &u, sels[j]);
          log_msg(l);
        }
      }
    }
  }
  free(all);
  char l[96]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "faceid enroll entry hooks ");
  append_uint(l, sizeof l, &u, (unsigned long)n);
  log_msg(l);
}

static void log_methods_of_class(const char *name) {
  Class c = objc_getClass(name);
  if (!c) {
    char b[128]; unsigned long u = 0; b[0] = 0;
    append(b, sizeof b, &u, "dump: class missing "); append(b, sizeof b, &u, name);
    log_msg(b);
    return;
  }
  unsigned int n = 0;
  Method *ms = class_copyMethodList(c, &n);
  char hdr[128]; unsigned long u = 0; hdr[0] = 0;
  append(hdr, sizeof hdr, &u, "dump: class "); append(hdr, sizeof hdr, &u, name);
  append(hdr, sizeof hdr, &u, " methods="); append_uint(hdr, sizeof hdr, &u, (unsigned long)n);
  log_msg(hdr);
  for (unsigned int i = 0; i < n; i++) {
    const char *sn = sel_getName(method_getName(ms[i]));
    if (!sn) continue;
    char b[256]; unsigned long l = 0; b[0] = 0;
    append(b, sizeof b, &l, "dump "); append(b, sizeof b, &l, name);
    append(b, sizeof b, &l, " -["); append(b, sizeof b, &l, sn); append(b, sizeof b, &l, "]");
    log_msg(b);
  }
  if (ms) free(ms);
}
static void hook_pearl_startEnroll(id self, SEL cmd) {
  (void)cmd;
  set_face_flags(1, 1);
  log_msg("pearl enroll: startEnroll -> simulated success");
  resolve_runtime();
  SEL dsel = sel_registerName("delegate");
  id dlg = p_objc_msgSend ? ((id (*)(id, SEL))p_objc_msgSend)(self, dsel) : 0;
  SEL fsel = sel_registerName("pearlEnrollViewController:finishedEnrollWithError:");
  if (dlg && object_getClass(dlg) && class_respondsToSelector(object_getClass(dlg), fsel)) {
    log_msg("pearl enroll: calling delegate pearlEnrollViewController:finishedEnrollWithError:nil");
    ((void (*)(id, SEL, id, id))p_objc_msgSend)(dlg, fsel, self, 0);
    return;
  }
  log_msg("pearl enroll: delegate sel missing, endEnrollFlowWithError fallback");
  SEL s = sel_registerName("endEnrollFlowWithError:");
  if (p_objc_msgSend && object_getClass(self) && class_respondsToSelector(object_getClass(self), s)) {
    ((void (*)(id, SEL, id))p_objc_msgSend)(self, s, 0);
  }
}
static void arm_pearl_enroll(void) {
  Class pe = objc_getClass("BKUIPearlEnrollViewController");
  if (!pe) { log_msg("pearl enroll: class missing"); return; }
  int n = install_method(pe, "startEnroll", (IMP)hook_pearl_startEnroll, 0);
  char l[96]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "pearl enroll: hooked startEnroll ");
  append_uint(l, sizeof l, &u, (unsigned long)n);
  log_msg(l);
}
static void set_obj_prop(id obj, const char *sel, id val) {
  if (!obj || !val) return;
  SEL s = sel_registerName(sel);
  if (class_respondsToSelector(object_getClass(obj), s))
    ((void (*)(id, SEL, id))p_objc_msgSend)(obj, s, val);
}
static id make_fake_identity(id device) {
  resolve_runtime();
  Class c = objc_getClass("BKIdentity");
  if (!c) c = objc_getClass("BiometricKitIdentity");
  if (!c) return 0;
  id obj = ((id (*)(id, SEL))p_objc_msgSend)((id)c, sel_registerName("alloc"));
  if (obj) obj = ((id (*)(id, SEL))p_objc_msgSend)(obj, sel_registerName("init"));
  if (!obj) return 0;
  Class nuuid = objc_getClass("NSUUID");
  if (nuuid) {
    id u = ((id (*)(id, SEL))p_objc_msgSend)((id)nuuid, sel_registerName("UUID"));
    set_obj_prop(obj, "setUuid:", u);
  }
  id name = ns_string("Face ID");
  if (name) set_obj_prop(obj, "setName:", name);
  Class nsdate = objc_getClass("NSDate");
  if (nsdate) {
    id d = ((id (*)(id, SEL))p_objc_msgSend)((id)nsdate, sel_registerName("date"));
    set_obj_prop(obj, "setCreationTime:", d);
  }
  if (device) set_obj_prop(obj, "setDevice:", device);
  SEL su = sel_registerName("setUserID:");
  if (class_respondsToSelector(object_getClass(obj), su))
    ((void (*)(id, SEL, long))p_objc_msgSend)(obj, su, 0);
  return obj;
}
static id fake_identity_array(id device) {
  id ident = make_fake_identity(device);
  if (!ident) return 0;
  Class arr = objc_getClass("NSArray");
  if (!arr) return 0;
  return ((id (*)(id, SEL, id))p_objc_msgSend)((id)arr, sel_registerName("arrayWithObject:"), ident);
}
static id hook_bk_identities_with_error(id self, SEL cmd, id *err) {
  (void)self; (void)cmd;
  if (err) *err = 0;
  id ident = make_fake_identity(self);
  log_msg(ident ? "BKDevice: identitiesWithError -> [fake identity with props]" : "BKDevice: identitiesWithError -> fake identity failed");
  if (!ident) return 0;
  Class arr = objc_getClass("NSArray");
  if (!arr) return 0;
  return ((id (*)(id, SEL, id))p_objc_msgSend)((id)arr, sel_registerName("arrayWithObject:"), ident);
}
static id hook_bk_identities_user_error(id self, SEL cmd, int user, id *err) {
  (void)self; (void)cmd; (void)user;
  if (err) *err = 0;
  id ident = make_fake_identity(self);
  log_msg(ident ? "BKDevice: identitiesForUser:error -> [fake identity with props]" : "BKDevice: identitiesForUser:error -> fake identity failed");
  if (!ident) return 0;
  Class arr = objc_getClass("NSArray");
  if (!arr) return 0;
  return ((id (*)(id, SEL, id))p_objc_msgSend)((id)arr, sel_registerName("arrayWithObject:"), ident);
}
static int hook_bk_max_identity(id self, SEL cmd, id *err) {
  (void)self; (void)cmd;
  if (err) *err = 0;
  return 5;
}
static int hook_bk_free_identity(id self, SEL cmd, int user, id *err) {
  (void)self; (void)cmd; (void)user;
  if (err) *err = 0;
  return 4;
}
static void arm_bk_identity_hooks(void) {
  Class bk = objc_getClass("BKDevice");
  if (!bk) { log_msg("bk identity: BKDevice class missing"); return; }
  int n = 0;
  n += install_method(bk, "identitiesWithError:", (IMP)hook_bk_identities_with_error, 0);
  n += install_method(bk, "identitiesForUser:error:", (IMP)hook_bk_identities_user_error, 0);
  n += install_method(bk, "maxIdentityCountWithError:", (IMP)hook_bk_max_identity, 0);
  n += install_method(bk, "freeIdentityCountForUser:error:", (IMP)hook_bk_free_identity, 0);
  char l[96]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "bk identity: hooks installed ");
  append_uint(l, sizeof l, &u, (unsigned long)n);
  log_msg(l);
}
static void dump_pearl_classes(void) {
  static const char *names[] = {"BKUIPearlEnrollViewController", "BKUIPearlEnrollController",
      "BKUIPearlEnrollView", "BiometricKitUIEnrollViewController", "BFFFaceIDViewController",
      "BFFFinishSetupFaceIDController", "BKDevice", "BKDeviceManager", "BKDevicePearl",
      "BiometricKit", "BiometricKitXPCClient", "BKIdentity", "BiometricKitIdentity", 0};
  for (int i = 0; names[i]; i++) log_methods_of_class(names[i]);
}

static void hook_biometric_capability(void) {
  static const char *sels[] = { "biometricType", "supportedBiometricType", "isFaceIDSupported",
      "supportsFaceID", "deviceSupportsFaceID", "isPearlSupported", "hasPearl", "pearlSupported", 0 };
  int n = 0;
  int count = objc_getClassList(0, 0);
  if (count <= 0) return;
  Class *all = (Class *)malloc((unsigned long)count * sizeof(Class));
  if (!all) return;
  int got = objc_getClassList(all, count);
  for (int i = 0; i < got; i++) {
    const char *cn = class_getName(all[i]);
    if (!cn) continue;
    if (!(starts(cn, "PSUI") || contains(cn, "Biometric") || contains(cn, "Pearl"))) continue;
    for (int j = 0; sels[j]; j++) {
      IMP imp = contains(sels[j], "Type") ? (IMP)hook_cap_two : (IMP)hook_cap_one;
      n += install_method(all[i], sels[j], imp, 0);
      n += install_class_method(all[i], sels[j], imp, 0);
    }
  }
  free(all);
  char l[96]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "Settings: biometric capability hooks ");
  append_uint(l, sizeof l, &u, (unsigned long)n);
  log_msg(l);
}
static void hook_settings_classes(void) {
  resolve_runtime();
  Class c;
  c = objc_getClass("DevicePINController");
  if (c) {
    install_method(c, "attemptValidationWithPIN:", (IMP)hook_attemptValidationWithPIN, 0);
    install_method(c, "validatePIN:", (IMP)hook_validatePIN, 0);
    install_method(c, "pinIsAcceptable:outError:", (IMP)hook_pinIsAcceptable, 0);
    install_method(c, "_removePinWithOldPassword:", (IMP)hook_removePinWithOldPassword, 0);
    install_method(c, "setPIN:completion:", (IMP)hook_setPINCompletion, 0);
    install_method(c, "setPIN:", (IMP)hook_setPINSingle, 0);
    class_addMethod(c, sel_registerName("idroidFaceEnroll"), (IMP)hook_enrollBiometric, "v@:");
    class_addMethod(c, sel_registerName("idroidFaceClear"), (IMP)hook_deleteAllIdentities, "v@:");
    class_addMethod(c, sel_registerName("idroidFaceGet"), (IMP)hook_faceGet, "@@:");
    class_addMethod(c, sel_registerName("idroidFaceSet:"), (IMP)hook_faceSet, "v@:@");
    install_method(c, "specifiers", (IMP)hook_pin_specifiers, (IMP *)&orig_pin_specifiers);
    install_method(c, "setSpecifiers:", (IMP)hook_pin_setSpecifiers, (IMP *)&orig_pin_setSpecifiers);
    log_msg("hooks: DevicePINController armed");
  }
  hook_biometric_capability();
  hook_faceid_enroll_entry();
  dump_pearl_classes();
  arm_pearl_enroll();
  // BKDevice fake-identity hooks removed: returning a fake BKIdentity crashed Settings.
  c = objc_getClass("PSUIPasscodeLockController");
  if (c) {
    install_method(c, "isPasscodeSet", (IMP)hook_isPasscodeSetPref, 0);
    log_msg("hooks: PSUIPasscodeLockController armed");
  }
  c = objc_getClass("PSUIBiometricController");
  if (c) {
    install_method(c, "isEnrollmentAvailable", (IMP)hook_isEnrollmentAvailable, 0);
    install_method(c, "isPasscodeSet", (IMP)hook_isPasscodeSetPref, 0);
    install_method(c, "isBiometricEditingAllowed", (IMP)hook_isBiometricEditingAllowed, 0);
    install_method(c, "hasPasscodeAndBiometric", (IMP)hook_hasPasscodeAndBiometric, 0);
    install_method(c, "setBiometricUnlockEnabled:specifier:", (IMP)hook_setBiometricUnlockEnabled, 0);
    install_method(c, "deleteAllIdentities", (IMP)hook_deleteAllIdentities, 0);
    log_msg("hooks: PSUIBiometricController armed");
  }
  c = objc_getClass("PSUIPearlPasscodeController");
  if (c) {
    install_method(c, "isEnrolled", (IMP)hook_isEnrolled, 0);
    install_method(c, "isEnrollmentAvailable", (IMP)hook_isEnrollmentAvailable, 0);
    install_method(c, "isPasscodeSet", (IMP)hook_isPasscodeSetPref, 0);
    install_method(c, "enrollBiometric", (IMP)hook_enrollBiometric, 0);
    install_method(c, "enroll:", (IMP)hook_enrollSpecifier, 0);
    install_method(c, "enrollFace", (IMP)hook_enrollBiometric, 0);
    install_method(c, "enrollFaceID", (IMP)hook_enrollBiometric, 0);
    install_method(c, "startEnrollment", (IMP)hook_enrollBiometric, 0);
    install_method(c, "presentEnrollment", (IMP)hook_enrollBiometric, 0);
    install_method(c, "setUpFaceID", (IMP)hook_enrollBiometric, 0);
    install_method(c, "deleteAllIdentities", (IMP)hook_deleteAllIdentities, 0);
    install_method(c, "setBiometricUnlockEnabled:specifier:", (IMP)hook_setBiometricUnlockEnabled, 0);
    install_method(c, "hasPasscodeAndBiometric", (IMP)hook_hasPasscodeAndBiometric, 0);
    log_msg("hooks: PSUIPearlPasscodeController armed");
  }
  // Some iOS releases rename the Face ID controller; pick up any Face ID/Pearl settings VC class.
  int count = objc_getClassList(0, 0);
  if (count > 0) {
    Class *all = (Class *)malloc((unsigned long)count * sizeof(Class));
    if (all) {
      int n = objc_getClassList(all, count);
      for (int i = 0; i < n; i++) {
        const char *cn = class_getName(all[i]);
        if (!cn) continue;
        int is_face = contains(cn, "Pearl") || contains(cn, "FaceID") || contains(cn, "Biometric") ||
                      (contains(cn, "Passcode") && starts(cn, "PSUI"));
        if (!is_face) continue;
        install_method(all[i], "isEnrolled", (IMP)hook_isEnrolled, 0);
        install_method(all[i], "isEnrollmentAvailable", (IMP)hook_isEnrollmentAvailable, 0);
        install_method(all[i], "isPasscodeSet", (IMP)hook_isPasscodeSetPref, 0);
        install_method(all[i], "enrollBiometric", (IMP)hook_enrollBiometric, 0);
        install_method(all[i], "enroll:", (IMP)hook_enrollSpecifier, 0);
        install_method(all[i], "enrollFace", (IMP)hook_enrollBiometric, 0);
        install_method(all[i], "enrollFaceID", (IMP)hook_enrollBiometric, 0);
        install_method(all[i], "startEnrollment", (IMP)hook_enrollBiometric, 0);
        install_method(all[i], "presentEnrollment", (IMP)hook_enrollBiometric, 0);
        install_method(all[i], "setUpFaceID", (IMP)hook_enrollBiometric, 0);
        install_method(all[i], "deleteAllIdentities", (IMP)hook_deleteAllIdentities, 0);
        install_method(all[i], "setBiometricUnlockEnabled:specifier:", (IMP)hook_setBiometricUnlockEnabled, 0);
        char l[200]; unsigned long ll = 0; l[0] = 0;
        append(l, sizeof l, &ll, "hooks: face class "); append(l, sizeof l, &ll, cn);
        log_msg(l);
      }
      free(all);
    }
  }
}

static void hook_class(const char *clsname) {
  Class cls = objc_getClass(clsname);
  if (!cls) return;
  if (seq(clsname, "SBFMobileKeyBag")) {
    install_method(cls, "hasPasscodeSet", (IMP)hook_hasPasscodeSet, (IMP *)&orig_hasPasscodeSet);
    install_method(cls, "hasBeenUnlockedSinceBoot", (IMP)hook_hasBeenUnlockedSinceBoot, (IMP *)&orig_hasBeenUnlockedSinceBoot);
    install_method(cls, "unlockWithPasscode:error:", (IMP)hook_unlockWithPasscode, (IMP *)&orig_unlockWithPasscode);
    install_method(cls, "unlockWithOptions:error:", (IMP)hook_unlockWithOptions, 0);
    install_method(cls, "createStashBagWithOptions:completion:", (IMP)hook_createStashBagComp, 0);
    install_method(cls, "createStashBagWithOptions:completion:completionQueue:", (IMP)hook_createStashBagCompQ, 0);
    install_method(cls, "lockSkippingGracePeriod:", (IMP)hook_lockSkippingGrace, (IMP *)&orig_lockSkippingGrace);
    install_method(cls, "beginRecovery:error:", (IMP)hook_beginRecovery, 0);
    install_method(cls, "beginRecovery:", (IMP)hook_beginRecovery1, 0);
    install_method(cls, "validatePasscode:", (IMP)hook_validatePasscode, 0);
    install_method(cls, "validatePasscode:error:", (IMP)hook_validatePasscodeErr, 0);
    install_method(cls, "createStashBag:completion:", (IMP)hook_createStashBagComp, 0);
    install_method(cls, "createStashBag:completion:completionQueue:", (IMP)hook_createStashBagCompQ, 0);
    install_method(cls, "_queue_verifyExpectedStashState:", (IMP)hook_queueVerifyStash, 0);
    install_method(cls, "isLocked", (IMP)hook_isLocked, (IMP *)&orig_isLocked);
    install_method(cls, "isUnlocked", (IMP)hook_isUnlocked, (IMP *)&orig_isUnlocked);
    install_method(cls, "maxUnlockAttempts", (IMP)hook_maxAttempts, 0);
    log_msg("hooks: SBFMobileKeyBag armed");
  } else if (seq(clsname, "SBFMobileKeyBagState")) {
    install_method(cls, "lockState", (IMP)hook_lockState, (IMP *)&orig_state_lockState);
    install_method(cls, "failedAttemptCount", (IMP)hook_failedCount, (IMP *)&orig_state_failed);
    install_method(cls, "backOffTime", (IMP)hook_backoff, (IMP *)&orig_state_backoff);
    install_method(cls, "isEffectivelyLocked", (IMP)hook_effectivelyLocked, (IMP *)&orig_state_effectivelyLocked);
    install_method(cls, "permanentlyBlocked", (IMP)hook_zero, (IMP *)&orig_state_permBlocked);
    install_method(cls, "recoveryEnabled", (IMP)hook_zero, (IMP *)&orig_state_recoveryEnabled);
    install_method(cls, "recoveryPossible", (IMP)hook_zero, (IMP *)&orig_state_recoveryPossible);
    install_method(cls, "recoveryRequired", (IMP)hook_zero, (IMP *)&orig_state_recoveryRequired);
    install_method(cls, "shouldWipe", (IMP)hook_zero, (IMP *)&orig_state_shouldWipe);
    install_method(cls, "isLocked", (IMP)hook_isLocked, 0);
    install_method(cls, "isUnlocked", (IMP)hook_isUnlocked, 0);
    log_msg("hooks: SBFMobileKeyBagState armed");
  } else if (seq(clsname, "SBLockScreenManager")) {
    install_method(cls, "attemptUnlockWithPasscode:", (IMP)hook_attemptUnlock, (IMP *)&orig_attemptUnlock);
    install_method(cls, "_attemptUnlockWithPasscode:finishUIUnlock:", (IMP)hook_attemptUnlock2, (IMP *)&orig_au2);
    install_method(cls, "_attemptUnlockWithPasscode:mesa:finishUIUnlock:", (IMP)hook_attemptUnlock3, (IMP *)&orig_au3);
    install_method(cls, "_attemptUnlockWithPasscode:mesa:finishUIUnlock:completion:", (IMP)hook_attemptUnlock4, (IMP *)&orig_au4);
    install_method(cls, "attemptUnlockWithPasscode:finishUIUnlock:completion:", (IMP)hook_attemptUnlock5, (IMP *)&orig_au5);
    install_method(cls, "passcodeEntryTransientOverlayViewController:authenticatePasscode:", (IMP)hook_authenticatePasscode, 0);
    log_msg("hooks: SBLockScreenManager armed");
  } else if (seq(clsname, "MKBKeyStoreDevice")) {
    install_method(cls, "ChangeSystemSecretWithEscrow:FromOldPasscode:ToNew:withOpaqueDats:withKeepState:",
                   (IMP)hook_changeSecret1, 0);
    install_method(cls, "changeSystemSecretFromOldPasscode:ToNew:withOpaqueData:",
                   (IMP)hook_changeSecret2, 0);
    install_method(cls, "Event:", (IMP)hook_ret0, 0);
    install_method(cls, "passcodeUnlockStart", (IMP)hook_ret0, 0);
    install_method(cls, "passcodeUnlockSuccess", (IMP)hook_ret0, 0);
    install_method(cls, "passcodeUnlockFailed", (IMP)hook_ret0, 0);
    install_method(cls, "stashDestroy", (IMP)hook_stashDestroy, 0);
    install_method(cls, "stashCreateWithSecret:withMode:", (IMP)hook_stashCreate, 0);
    install_method(cls, "stashCommit", (IMP)hook_stashCommit, 0);
    install_method(cls, "stashVerifywithValidity:", (IMP)hook_stashVerify, 0);
    install_method(cls, "stashLoad", (IMP)hook_ret_nil, 0);
    install_method(cls, "changeClassKeysGenerationWithSecret:withGenerationOption:", (IMP)hook_classKeysGen, 0);
    install_method(cls, "getDeviceLockStateForUser:extendedState:withLockStateInfo:",
                   (IMP)hook_getLockStateUser, 0);
    log_msg("hooks: MKBKeyStoreDevice armed");
  }
}

static void log_methods(const char *clsname) {
  Class cls = objc_getClass(clsname);
  if (!cls) return;
  unsigned int n = 0;
  Method *ms = class_copyMethodList(cls, &n);
  char line[256];
  for (unsigned int i = 0; i < n; i++) {
    const char *sn = sel_getName(method_getName(ms[i]));
    if (sn && (starts(sn, "passcode") || starts(sn, "unlock") || starts(sn, "lock") ||
               starts(sn, "change") || starts(sn, "Change") || starts(sn, "hasPass") ||
               starts(sn, "stash") || starts(sn, "state"))) {
      unsigned long l = 0; line[0] = 0;
      append(line, sizeof line, &l, clsname); append(line, sizeof line, &l, " method: "); append(line, sizeof line, &l, sn);
      log_msg(line);
    }
  }
  if (ms) free(ms);
}

// ---------- native lock screen control (host screen off / power button / Settings refresh) ----------
static volatile int g_lock_ui_scheduled = 0;
static volatile int g_unlock_scheduled = 0;
static volatile int g_face_inflight = 0;

static int file_exists(const char *path) {
  int fd = open(path, O_RDONLY, 0);
  if (fd >= 0) { close(fd); return 1; }
  return 0;
}

static id sb_lock_manager(void) {
  resolve_runtime();
  Class mgrCls = objc_getClass("SBLockScreenManager");
  if (!mgrCls) return 0;
  id mgr = 0;
  SEL s1 = sel_registerName("sharedInstanceIfExists");
  if (class_getClassMethod(mgrCls, s1))
    mgr = ((id (*)(Class, SEL))p_objc_msgSend)(mgrCls, s1);
  if (!mgr) {
    SEL s2 = sel_registerName("sharedInstance");
    if (class_getClassMethod(mgrCls, s2))
      mgr = ((id (*)(Class, SEL))p_objc_msgSend)(mgrCls, s2);
  }
  return mgr;
}

static int lock_screen_visible(void);
static void main_lock_ui_work(void *ctx) {
  (void)ctx;
  g_lock_ui_scheduled = 0;
  id mgr = sb_lock_manager();
  if (!mgr) { log_msg("host lock: SBLockScreenManager unavailable"); return; }
  SEL s = sel_registerName("lockUIFromSource:withOptions:");
  if (class_respondsToSelector(object_getClass(mgr), s)) {
    ((void (*)(id, SEL, int, id))p_objc_msgSend)(mgr, s, 1, 0);
    log_msg("host lock: lockUIFromSource:1 issued");
    return;
  }
  SEL s1 = sel_registerName("lockUIFromSource:");
  if (class_respondsToSelector(object_getClass(mgr), s1)) {
    ((void (*)(id, SEL, int))p_objc_msgSend)(mgr, s1, 1);
    log_msg("host lock: lockUIFromSource:1 issued (fallback)");
    return;
  }
  log_msg("host lock: no lockUIFromSource selector on SBLockScreenManager");
}
static void schedule_lock_ui(void) {
  if (g_lock_ui_scheduled) return;
  g_lock_ui_scheduled = 1;
  dispatch_async_f(IMAIN_QUEUE, 0, main_lock_ui_work);
}

static void main_refresh_work(void *ctx) {
  (void)ctx;
  resolve_runtime();
  Class kc = objc_getClass("SBFMobileKeyBag");
  if (kc) {
    SEL si = sel_registerName("sharedInstance");
    if (class_respondsToSelector(object_getClass((id)kc), si)) {
      id inst = ((id (*)(Class, SEL))p_objc_msgSend)(kc, si);
      if (inst) {
        g_keybag_self = inst;
        queue_keybag_notify();
      }
    }
  }
  if (!conf_enabled() && lock_screen_visible()) {
    id mgr = sb_lock_manager();
    if (mgr) {
      SEL s = sel_registerName("unlockUIFromSource:withOptions:");
      if (class_respondsToSelector(object_getClass(mgr), s))
        ((void (*)(id, SEL, int, id))p_objc_msgSend)(mgr, s, 0, 0);
    }
  }
  log_msg("settings refresh: keybag state re-notified");
}

static void main_unlock_work(void *ctx) {
  (void)ctx;
  resolve_runtime();
  g_unlock_scheduled = 0;
  id mgr = sb_lock_manager();
  if (!mgr) return;
  SEL s = sel_registerName("attemptUnlockWithPasscode:");
  if (!class_respondsToSelector(object_getClass(mgr), s)) { log_msg("face unlock: attemptUnlockWithPasscode missing"); return; }
  id tok = ns_string("__faceid__");
  ((void (*)(id, SEL, id))p_objc_msgSend)(mgr, s, tok);
}

static int lock_screen_visible(void) {
  resolve_runtime();
  id mgr = sb_lock_manager();
  if (!mgr) return 0;
  Class cls = object_getClass(mgr);
  SEL s1 = sel_registerName("isLockScreenActive");
  SEL s2 = sel_registerName("isUILocked");
  if (class_respondsToSelector(cls, s1))
    return ((int (*)(id, SEL))p_objc_msgSend)(mgr, s1);
  if (class_respondsToSelector(cls, s2))
    return ((int (*)(id, SEL))p_objc_msgSend)(mgr, s2);
  return 0;
}

static void main_finish_unlock_work(void *ctx) {
  (void)ctx; resolve_runtime();
  id mgr = sb_lock_manager();
  if (!mgr) { log_msg("unlock: SBLockScreenManager unavailable"); return; }
  Class cls = object_getClass(mgr);
  SEL sf = sel_registerName("_finishUIUnlockFromSource:withOptions:");
  SEL su = sel_registerName("unlockUIFromSource:withOptions:");
  if (class_respondsToSelector(cls, sf)) {
    log_msg("unlock: calling _finishUIUnlockFromSource:withOptions:");
    ((void (*)(id, SEL, int, id))p_objc_msgSend)(mgr, sf, 0, 0);
    return;
  }
  if (class_respondsToSelector(cls, su)) {
    log_msg("unlock: calling unlockUIFromSource:withOptions:");
    ((void (*)(id, SEL, int, id))p_objc_msgSend)(mgr, su, 0, 0);
    return;
  }
  log_msg("unlock: no finish/unlockUI selector on SBLockScreenManager");
}
static void schedule_finish_unlock(void) {
  dispatch_async_f(IMAIN_QUEUE, 0, main_finish_unlock_work);
}

static void *control_thread(void *arg) {
  (void)arg;
  sleep(2);
  while (1) {
    usleep(120000);
    // Only SpringBoard owns the native lock screen UI. Settings only writes the command files.
    if (objc_getClass("SBLockScreenManager") != 0) {
      if (file_exists(HOST_LOCK_REQ)) {
        unlink(HOST_LOCK_REQ);
        write_atomic(LOCK_STATE, "locked\n");
        log_msg("control: host lock request -> locking native iOS lock screen");
        schedule_lock_ui();
      }
      if (file_exists(REFRESH_REQ)) {
        unlink(REFRESH_REQ);
        dispatch_async_f(IMAIN_QUEUE, 0, main_refresh_work);
      }
    }
  }
  return 0;
}

// ---------- face request thread ----------
static int file_flag(const char *path) {
  char b[16];
  if (read_file(path, b, sizeof b) <= 0) return 0;
  return b[0] == '1';
}

static void *face_thread(void *arg) {
  (void)arg;
  int cooldown = 0;
  sleep(6); // let the native lock screen paint before the first 2D face attempt
  while (1) {
    usleep(350000);
    if (!conf_enabled() || is_unlocked_state()) { g_face_inflight = 0; continue; }
    // Do not run Face ID while the host Android screen is off / locked; wait until it wakes.
    if (file_exists(HOST_LOCK_ACTIVE)) { g_face_inflight = 0; continue; }
    if (!conf_face_ready()) continue;
    if (cooldown > 0) { cooldown--; continue; }
    if (g_face_inflight) continue;
    g_face_inflight = 1;
    log_msg("face: 2D attempt requested");
    unlink(FACE_RES);
    write_atomic(FACE_REQ, "1\n");
    int ok = 0;
    for (int i = 0; i < 48; i++) { // up to ~4.8 s
      usleep(100000);
      if (file_flag(FACE_RES)) { ok = 1; break; }
      char b[16];
      if (read_file(FACE_RES, b, sizeof b) > 0 && b[0] == '0') break;
    }
    unlink(FACE_REQ);
    unlink(FACE_RES);
    g_face_inflight = 0;
    log_msg(ok ? "face: match OK" : "face: match FAIL");
    if (ok && conf_enabled() && !is_unlocked_state() && !file_exists(HOST_LOCK_ACTIVE)) {
      g_face_ok_once = 1;
      log_msg("face: unlocking native lock screen");
      if (!g_unlock_scheduled) {
        g_unlock_scheduled = 1;
        dispatch_async_f(IMAIN_QUEUE, 0, main_unlock_work);
      }
      usleep(600000);
      cooldown = 12; // ~4 s between attempts
    } else {
      cooldown = 10;
    }
  }
  return 0;
}

#ifndef RTLD_NOW
#define RTLD_NOW 2
#endif

// ---- LocalAuthentication: simulated Face ID success for apps' LAContext prompts ----
static int hook_la_can_eval(id self, SEL cmd, long policy, id err_out) {
  (void)self; (void)cmd; (void)policy; (void)err_out;
  log_msg("LAContext: canEvaluatePolicy -> YES (simulated)");
  return 1;
}
static void la_reply_ok(id reply) {
  if (!reply) return;
  struct idroid_block_hdr *h = (struct idroid_block_hdr *)reply;
  if (!h->invoke) return;
  ((void (*)(id, int, id))h->invoke)(reply, 1, 0);
}
static void hook_la_eval_policy(id self, SEL cmd, long policy, id reason, id reply) {
  (void)self; (void)cmd; (void)policy; (void)reason;
  log_msg("LAContext: evaluatePolicy -> success (simulated)");
  la_reply_ok(reply);
}
static void hook_la_eval_options(id self, SEL cmd, long policy, id options, id reply) {
  (void)self; (void)cmd; (void)policy; (void)options;
  log_msg("LAContext: evaluatePolicy:options -> success (simulated)");
  la_reply_ok(reply);
}
static void hook_la_context(void) {
  resolve_runtime();
  dlopen("/System/Library/Frameworks/LocalAuthentication.framework/LocalAuthentication", RTLD_NOW);
  Class la = objc_getClass("LAContext");
  if (!la) { log_msg("LAContext: class missing"); return; }
  int n = 0;
  n += install_method(la, "canEvaluatePolicy:error:", (IMP)hook_la_can_eval, 0);
  n += install_method(la, "evaluatePolicy:localizedReason:reply:", (IMP)hook_la_eval_policy, 0);
  n += install_method(la, "evaluatePolicy:options:reply:", (IMP)hook_la_eval_options, 0);
  char l[96]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "LAContext: hooks installed ");
  append_uint(l, sizeof l, &u, (unsigned long)n);
  log_msg(l);
}

static void hook_all_native(void) {
  log_msg("stage: resolve_runtime");
  resolve_runtime();
  log_msg("stage: dlopen SpringBoardFoundation");
  dlopen("/System/Library/PrivateFrameworks/SpringBoardFoundation.framework/SpringBoardFoundation", RTLD_NOW);
  log_msg("stage: dlopen MobileKeyBag");
  dlopen("/System/Library/PrivateFrameworks/MobileKeyBag.framework/MobileKeyBag", RTLD_NOW);
  log_msg("stage: probe classes");
  int is_prefs = ((objc_getClass("PSRootController") != 0) || (objc_getClass("PSListController") != 0)) &&
                 (objc_getClass("SBLockScreenManager") == 0);
  if (is_prefs) {
    log_msg("stage: dlopen PreferencesUI");
    dlopen("/System/Library/PrivateFrameworks/PreferencesUI.framework/PreferencesUI", RTLD_NOW);
  }
  if (objc_getClass("SBFMobileKeyBag")) log_msg("class present: SBFMobileKeyBag");
  else log_msg("class MISSING: SBFMobileKeyBag");
  if (objc_getClass("SBFMobileKeyBagState")) log_msg("class present: SBFMobileKeyBagState");
  else log_msg("class MISSING: SBFMobileKeyBagState");
  if (objc_getClass("MKBKeyStoreDevice")) log_msg("class present: MKBKeyStoreDevice");
  else log_msg("class MISSING: MKBKeyStoreDevice");
  log_msg("stage: hook SBFMobileKeyBag");
  hook_class("SBFMobileKeyBag");
  log_msg("stage: hook SBFMobileKeyBagState");
  hook_class("SBFMobileKeyBagState");
  log_msg("stage: hook SBLockScreenManager");
  hook_class("SBLockScreenManager");
  log_msg("stage: hook MKBKeyStoreDevice");
  hook_class("MKBKeyStoreDevice");
  if (is_prefs) { log_msg("stage: hook settings classes"); hook_settings_classes(); }
  log_msg("stage: hook LAContext");
  hook_la_context();
  log_msg("stage: hooks done");
}

static void log_method_types(const char *clsname) {
  Class cls = objc_getClass(clsname);
  if (!cls) return;
  unsigned int n = 0;
  Method *ms = class_copyMethodList(cls, &n);
  if (!ms) return;
  for (unsigned int i = 0; i < n; i++) {
    const char *sn = sel_getName(method_getName(ms[i]));
    const char *enc = method_getTypeEncoding(ms[i]);
    if (sn && (contains(sn, "unlock") || contains(sn, "Unlock") || contains(sn, "passcode") ||
               contains(sn, "Passcode") || contains(sn, "stash") || contains(sn, "Stash"))) {
      char line[320]; unsigned long l = 0; line[0] = 0;
      append(line, sizeof line, &l, clsname); append(line, sizeof line, &l, " [");
      append(line, sizeof line, &l, sn); append(line, sizeof line, &l, "] enc=");
      append(line, sizeof line, &l, enc ? enc : "");
      log_msg(line);
    }
  }
  free(ms);
}

// ---------- clipboard bridge (SpringBoard): Android <-> iOS pasteboard ----------
static void *clip_thread(void *arg) {
  (void)arg;
  if (!objc_getClass("SBLockScreenManager")) return 0;  // SpringBoard only
  resolve_runtime();
  Class pbcls = objc_getClass("UIPasteboard");
  if (!pbcls || !p_objc_msgSend) return 0;
  static char applied[8192];
  static char seen[8192];
  static char buf[8192];
  log_msg("clip: bridge started");
  for (;;) {
    usleep(300000);
    // Android -> iOS: clip-android file -> UIPasteboard
    if (read_file(CLIP_ANDROID, buf, sizeof buf) > 0 && buf[0] && !seq(buf, applied)) {
      id pb = ((id (*)(id, SEL))p_objc_msgSend)((id)pbcls, sel_registerName("generalPasteboard"));
      if (pb) {
        id s = ns_string(buf);
        if (s) ((void (*)(id, SEL, id))p_objc_msgSend)(pb, sel_registerName("setString:"), s);
        unsigned long l = slen(buf);
        if (l > sizeof applied - 1) l = sizeof applied - 1;
        bcopy_(applied, buf, l + 1);
        bcopy_(seen, buf, l + 1);
        write_atomic(CLIP_ANDROID_ACK, buf);
        log_msg("clip: android -> ios applied");
      }
    }
    // iOS -> Android: UIPasteboard -> clip-ios file
    id pb2 = ((id (*)(id, SEL))p_objc_msgSend)((id)pbcls, sel_registerName("generalPasteboard"));
    if (pb2) {
      id s2 = ((id (*)(id, SEL))p_objc_msgSend)(pb2, sel_registerName("string"));
      const char *u = s2 ? ns_utf8(s2) : 0;
      if (u && *u && !seq(u, seen) && slen(u) < sizeof seen) {
        unsigned long l = slen(u);
        bcopy_(seen, u, l + 1);
        write_atomic(CLIP_IOS, u);
        log_msg("clip: ios -> android written");
      }
    }
  }
  return 0;
}

static void *late_init_thread(void *arg) {
  (void)arg;
  sleep(2);
  log_msg("late init: begin");
  hook_all_native();
  hook_passcode_ui();
  hook_passcode_policy();
  log_msg("late init: log methods");
  log_methods("SBFMobileKeyBag");
  log_methods("MKBKeyStoreDevice");
  log_methods("SBFMobileKeyBagState");
  log_methods("SBLockScreenManager");
  log_method_types("SBFMobileKeyBag");
  log_method_types("SBLockScreenManager");
  {
    Class ls = objc_getClass("SBLockScreenManager");
    if (ls) {
      SEL sf = sel_registerName("_finishUIUnlockFromSource:withOptions:");
      Method mf = class_getInstanceMethod(ls, sf);
      log_msg(mf ? "SBLockScreenManager has _finishUIUnlockFromSource:withOptions:" : "SBLockScreenManager missing _finishUIUnlockFromSource:withOptions:");
    }
    log_msg(objc_getClass("SBUIPasscodeLockViewFactory") ? "Passcode UI: SBUIPasscodeLockViewFactory present" : "Passcode UI: SBUIPasscodeLockViewFactory missing");
    log_msg(objc_getClass("SBUIPasscodeLockViewLongNumericKeypad") ? "Passcode UI: LongNumericKeypad class present" : "Passcode UI: LongNumericKeypad class missing");
    log_msg(objc_getClass("SBUIPasscodeLockViewWithKeyboard") ? "Passcode UI: WithKeyboard class present" : "Passcode UI: WithKeyboard class missing");
  }
  unsigned long th = 0;
  if (pthread_create(&th, 0, control_thread, 0) == 0) pthread_detach(th);
  if (pthread_create(&th, 0, face_thread, 0) == 0) pthread_detach(th);
  if (pthread_create(&th, 0, clip_thread, 0) == 0) pthread_detach(th);
  log_msg("libidroid_lock armed");
  return 0;
}

__attribute__((constructor)) static void idroid_lock_init(void) {
  mkdir(LOCK_DIR, 0755);
  log_msg("libidroid_lock loaded (ctor minimal)");
  unsigned long th = 0;
  if (pthread_create(&th, 0, late_init_thread, 0) == 0) pthread_detach(th);
}
