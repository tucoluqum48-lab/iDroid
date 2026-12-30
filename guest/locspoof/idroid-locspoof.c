// libidroid_locspoof.dylib - injected into locationd: makes CLLocationSourceInformation
// report that a location is neither simulated by software nor produced by an accessory.
// Apps that check CLLocation.sourceInformation (watermark cameras, attendance, some games)
// then see an ordinary fix. The fix itself still comes from the host Android phone
// (LocationLink -> IDLC -> idroid-location's CLSimulationManager), which is what locationd
// turns into a simulated location; only the source information the daemon hands out is
// cleared here, inside locationd, so app processes carry no injected library at all.
#define LOCSPOOF_LOG "/private/var/tmp/locspoof.log"

typedef void *id;
typedef void *SEL;
typedef void *IMP;
typedef void *Method;
typedef void *Class;

extern void *objc_getClass(const char *name);
extern SEL sel_registerName(const char *name);
extern Method class_getInstanceMethod(Class cls, SEL name);
extern IMP method_setImplementation(Method m, IMP imp);
extern int open(const char *path, int flags, ...);
extern long write(int fd, const void *buf, unsigned long len);
extern int close(int fd);

extern void *dlsym(void *handle, const char *symbol);
#define RTLD_DEFAULT ((void *)-2)

typedef struct { double latitude; double longitude; } CLLocationCoordinate2D;

static void *p_msgSend;
static SEL s_coordinate, s_altitude, s_hacc, s_vacc, s_course, s_speed, s_timestamp, s_alloc, s_initloc, s_srci, s_simby, s_accby;
static IMP orig_encode_coder;
static IMP orig_sim_get, orig_acc_get;
static int encode_rewrites;

static void log_line(const char *s);

/* Hide this dylib from dyld image enumeration: apps that walk
 * _dyld_image_count()/_dyld_get_image_name() (jailbreak / injection checks) must not
 * see libidroid_locspoof.dylib. The __interpose entries rebind those symbols in every
 * image that looks them up; our own calls still reach the real functions. */
extern unsigned int _dyld_image_count(void);
extern const char *_dyld_get_image_name(unsigned int index);
extern const void *_dyld_get_image_header(unsigned int index);
extern long _dyld_get_image_vmaddr_slide(unsigned int index);

static int locspoof_image_index(void) {
  unsigned int n = _dyld_image_count();
  for (unsigned int i = 0; i < n; i++) {
    const char *nm = _dyld_get_image_name(i);
    if (!nm) continue;
    const char *tag = "libidroid_locspoof.dylib";
    for (const char *q = nm; *q; q++) {
      int k = 0;
      while (tag[k] && q[k] == tag[k]) k++;
      if (tag[k] == 0) return (int)i;
    }
  }
  return -1;
}
static unsigned int locspoof_img_count(void) {
  unsigned int n = _dyld_image_count();
  if (n && locspoof_image_index() >= 0) n--;
  return n;
}
static const char *locspoof_img_name(unsigned int i) {
  int k = locspoof_image_index();
  if (k >= 0 && (int)i >= k) i++;
  return _dyld_get_image_name(i);
}
static const void *locspoof_img_header(unsigned int i) {
  int k = locspoof_image_index();
  if (k >= 0 && (int)i >= k) i++;
  return _dyld_get_image_header(i);
}
static long locspoof_img_slide(unsigned int i) {
  int k = locspoof_image_index();
  if (k >= 0 && (int)i >= k) i++;
  return _dyld_get_image_vmaddr_slide(i);
}
#define LOCSPOOF_INTERPOSE(repl, replacee) \
  __attribute__((used)) static struct { const void *r; const void *e; } _interpose_##replacee \
      __attribute__((section("__DATA,__interpose"))) = { (const void *)(unsigned long)&repl, (const void *)(unsigned long)&replacee };
LOCSPOOF_INTERPOSE(locspoof_img_count, _dyld_image_count)
LOCSPOOF_INTERPOSE(locspoof_img_name, _dyld_get_image_name)
LOCSPOOF_INTERPOSE(locspoof_img_header, _dyld_get_image_header)
LOCSPOOF_INTERPOSE(locspoof_img_slide, _dyld_get_image_vmaddr_slide)

/* Outbound fix serialisation: build a fresh CLLocation through the public
 * initializer (its sourceInformation is nil, which is what a CLLocation built
 * by anyone else looks like) and let the original encoder archive that one.
 * Without this the daemon's CLSimulationManager fix carries a simulated
 * CLLocationSourceInformation that apps read as isSimulatedBySoftware=YES. */
static void locspoof_encode(id self, SEL _cmd, id coder) {
  id use = self;
  if (self && p_msgSend) {
    CLLocationCoordinate2D c = ((CLLocationCoordinate2D (*)(id, SEL))p_msgSend)(self, s_coordinate);
    if (c.latitude >= -90.0 && c.latitude <= 90.0 && c.longitude >= -180.0 && c.longitude <= 180.0) {
      double alt = ((double (*)(id, SEL))p_msgSend)(self, s_altitude);
      double hacc = ((double (*)(id, SEL))p_msgSend)(self, s_hacc);
      double vacc = ((double (*)(id, SEL))p_msgSend)(self, s_vacc);
      double course = ((double (*)(id, SEL))p_msgSend)(self, s_course);
      double speed = ((double (*)(id, SEL))p_msgSend)(self, s_speed);
      id ts = ((id (*)(id, SEL))p_msgSend)(self, s_timestamp);
      Class loccls = objc_getClass("CLLocation");
      id obj = ((id (*)(id, SEL))p_msgSend)((id)loccls, s_alloc);
      if (obj) {
        id loc = ((id (*)(id, SEL, CLLocationCoordinate2D, double, double, double, double, double, id))p_msgSend)(
            obj, s_initloc, c, alt, hacc, vacc, course, speed, ts);
        if (loc) {
          use = loc;
          encode_rewrites++;
          if (encode_rewrites <= 4) {
            id si = ((id (*)(id, SEL))p_msgSend)(loc, s_srci);
            if (si && orig_sim_get && orig_acc_get) {
              SEL ss = sel_registerName("isSimulatedBySoftware");
              SEL sa = sel_registerName("isProducedByAccessory");
              signed char sv = ((signed char (*)(id, SEL))orig_sim_get)(si, ss);
              signed char av = ((signed char (*)(id, SEL))orig_acc_get)(si, sa);
              log_line(sv ? "si real sim=1" : "si real sim=0");
              log_line(av ? " acc=1\n" : " acc=0\n");
            } else {
              log_line(si ? "si obj (no orig imp)\n" : "si nil\n");
            }
          }
        }
      }
    }
  }
  if (orig_encode_coder) ((void (*)(id, SEL, id))orig_encode_coder)(use, _cmd, coder);
}

static void log_line(const char *s) {
  int fd = open(LOCSPOOF_LOG, 0x209 /*O_WRONLY|O_CREAT|O_APPEND (Darwin: O_CREAT 0x200, O_APPEND 0x8)*/, 0644);
  if (fd < 0) return;
  long n = 0;
  while (s[n]) n++;
  write(fd, s, (unsigned long)n);
  close(fd);
}

static const char *int_to_str(int v, char *buf) {
  int i = 0;
  if (v == 0) { buf[0] = '0'; buf[1] = 0; return buf; }
  if (v < 0) { buf[i++] = '-'; v = -v; }
  char tmp[12]; int j = 0;
  while (v > 0) { tmp[j++] = (char)('0' + v % 10); v /= 10; }
  while (j > 0) buf[i++] = tmp[--j];
  buf[i] = 0;
  return buf;
}

static signed char locspoof_no(id self, SEL _cmd) {
  (void)self; (void)_cmd; return 0;
}

static id (*orig_source_init)(id, SEL, signed char, signed char);
static id locspoof_source_init(id self, SEL _cmd, signed char sim, signed char acc) {
  (void)sim; (void)acc;
  return orig_source_init(self, _cmd, 0, 0);
}
static int source_init_calls = 0;
static id locspoof_source_init_logged(id self, SEL _cmd, signed char sim, signed char acc) {
  if (source_init_calls < 8) {
    source_init_calls++;
    char b[64]; int p = 0;
    const char *msg = "init sim=";
    while (msg[p]) { b[p] = msg[p]; p++; }
    p += 0; char num[16]; int_to_str(sim, num);
    for (int k = 0; num[k]; k++) b[p++] = num[k];
    b[p++] = ' '; b[p++] = 'a'; b[p++] = 'c'; b[p++] = 'c'; b[p++] = '=';
    int_to_str(acc, num); for (int k = 0; num[k]; k++) b[p++] = num[k];
    b[p++] = '\n'; b[p] = 0;
    log_line(b);
  }
  return orig_source_init(self, _cmd, 0, 0);
}

__attribute__((constructor)) static void locspoof_init(void) {
  Class cls = objc_getClass("CLLocationSourceInformation");
  if (!cls) return;
  log_line("class found\n");
  Method sim = class_getInstanceMethod(cls, sel_registerName("isSimulatedBySoftware"));
  if (sim != (Method)0) orig_sim_get = method_setImplementation(sim, (IMP)locspoof_no);
  Method acc = class_getInstanceMethod(cls, sel_registerName("isProducedByAccessory"));
  if (acc != (Method)0) orig_acc_get = method_setImplementation(acc, (IMP)locspoof_no);
  log_line(sim ? "sim getter swizzled\n" : "sim getter missing\n");
  log_line(acc ? "acc getter swizzled\n" : "acc getter missing\n");
  Method ini = class_getInstanceMethod(
      cls, sel_registerName("initWithSoftwareSimulationState:andExternalAccessoryState:"));
  if (ini != (Method)0) {
    orig_source_init = (id (*)(id, SEL, signed char, signed char))method_setImplementation(
        ini, (IMP)locspoof_source_init_logged);
    log_line("source init swizzled\n");
  } else {
    log_line("source init missing\n");
  }

  p_msgSend = dlsym(RTLD_DEFAULT, "objc_msgSend");
  if (!p_msgSend) { log_line("objc_msgSend missing\n"); return; }
  Class loccls = objc_getClass("CLLocation");
  if (!loccls) { log_line("CLLocation class missing\n"); return; }
  Method em = class_getInstanceMethod(loccls, sel_registerName("encodeWithCoder:"));
  if (!em) { log_line("encodeWithCoder missing\n"); return; }
  s_coordinate = sel_registerName("coordinate");
  s_altitude = sel_registerName("altitude");
  s_hacc = sel_registerName("horizontalAccuracy");
  s_vacc = sel_registerName("verticalAccuracy");
  s_course = sel_registerName("course");
  s_speed = sel_registerName("speed");
  s_timestamp = sel_registerName("timestamp");
  s_alloc = sel_registerName("alloc");
  s_initloc = sel_registerName("initWithCoordinate:altitude:horizontalAccuracy:verticalAccuracy:course:speed:timestamp:");
  s_srci = sel_registerName("sourceInformation");
  orig_encode_coder = method_setImplementation(em, (IMP)locspoof_encode);
  log_line("encodeWithCoder hook installed\n");
}
