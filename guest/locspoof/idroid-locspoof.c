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
  log_line(cls ? "class found\n" : "class NOT found\n");
  if (!cls) return;
  Method sim = class_getInstanceMethod(cls, sel_registerName("isSimulatedBySoftware"));
  if (sim != (Method)0) method_setImplementation(sim, (IMP)locspoof_no);
  Method acc = class_getInstanceMethod(cls, sel_registerName("isProducedByAccessory"));
  if (acc != (Method)0) method_setImplementation(acc, (IMP)locspoof_no);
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
}
