// libidroid_phone.dylib - iDroid Ultra iOS telephony -> host Android SIM bridge (v2).
// Covers: dial-out (any dial entry point, class scan), SMS send (ChatKit), carrier / radio
// presence (CoreTelephony + status bar), incoming call / SMS banners (UserNotifications).
// Built with clang -target arm64-apple-ios16.0 -dynamiclib -nostdlib against guest/lock/stubs.

typedef void *id;
typedef void *SEL;
typedef void *IMP;
typedef void *Method;
typedef void *Class;

extern void *dlsym(void *handle, const char *name);
extern void *dlopen(const char *path, int mode);
extern int open(const char *path, int flags, ...);
extern long write(int fd, const void *buf, unsigned long len);
extern long read(int fd, void *buf, unsigned long len);
extern int close(int fd);
extern int rename(const char *from, const char *to);
extern int unlink(const char *path);
extern int mkdir(const char *path, unsigned int mode);
extern unsigned int getpid(void);
extern unsigned int sleep(unsigned int sec);
extern int usleep(unsigned int usec);
extern unsigned long pthread_create(unsigned long *thread, const void *attr, void *(*start)(void *), void *arg);
extern int pthread_detach(unsigned long thread);
extern void *malloc(unsigned long n);
extern void free(void *p);

#define RTLD_DEFAULT ((void *)-2)
#define RTLD_NOW 2
#define O_WRONLY 1
#define O_CREAT 0x200
#define O_TRUNC 0x400
#define O_APPEND 0x8
#define DIR "/private/var/idroid"

static void *(*p_objc_getClass)(const char *) = 0;
static int (*p_objc_getClassList)(Class *, int) = 0;
static SEL (*p_sel_registerName)(const char *) = 0;
static const char *(*p_sel_getName)(SEL) = 0;
static const char *(*p_class_getName)(Class) = 0;
static Method (*p_class_getInstanceMethod)(void *, SEL) = 0;
static Method (*p_class_getClassMethod)(void *, SEL) = 0;
static IMP (*p_method_setImplementation)(Method, IMP) = 0;
static IMP (*p_method_getImplementation)(Method) = 0;
static Method *(*p_class_copyMethodList)(Class, unsigned int *) = 0;
static SEL (*p_method_getName)(Method) = 0;
static Class (*p_class_getSuperclass)(Class) = 0;
static Class (*p_object_getClass)(id) = 0;
static int (*p_class_respondsToSelector)(Class, SEL) = 0;
static int (*p_class_addMethod)(Class, SEL, IMP, const char *) = 0;
static const char *(*p_method_getTypeEncoding)(Method) = 0;
static void *(*p_objc_msgSend)(void *, SEL, ...) = 0;

static void resolve_runtime(void) {
  if (p_objc_getClass) return;
  p_objc_getClass = (void *(*)(const char *))dlsym(RTLD_DEFAULT, "objc_getClass");
  p_objc_getClassList = (int (*)(Class *, int))dlsym(RTLD_DEFAULT, "objc_getClassList");
  p_sel_registerName = (SEL (*)(const char *))dlsym(RTLD_DEFAULT, "sel_registerName");
  p_sel_getName = (const char *(*)(SEL))dlsym(RTLD_DEFAULT, "sel_getName");
  p_class_getName = (const char *(*)(Class))dlsym(RTLD_DEFAULT, "class_getName");
  p_class_getInstanceMethod = (Method (*)(void *, SEL))dlsym(RTLD_DEFAULT, "class_getInstanceMethod");
  p_class_getClassMethod = (Method (*)(void *, SEL))dlsym(RTLD_DEFAULT, "class_getClassMethod");
  p_method_setImplementation = (IMP (*)(Method, IMP))dlsym(RTLD_DEFAULT, "method_setImplementation");
  p_method_getImplementation = (IMP (*)(Method))dlsym(RTLD_DEFAULT, "method_getImplementation");
  p_class_copyMethodList = (Method *(*)(Class, unsigned int *))dlsym(RTLD_DEFAULT, "class_copyMethodList");
  p_method_getName = (SEL (*)(Method))dlsym(RTLD_DEFAULT, "method_getName");
  p_class_getSuperclass = (Class (*)(Class))dlsym(RTLD_DEFAULT, "class_getSuperclass");
  p_object_getClass = (Class (*)(id))dlsym(RTLD_DEFAULT, "object_getClass");
  p_class_respondsToSelector = (int (*)(Class, SEL))dlsym(RTLD_DEFAULT, "class_respondsToSelector");
  p_class_addMethod = (int (*)(Class, SEL, IMP, const char *))dlsym(RTLD_DEFAULT, "class_addMethod");
  p_method_getTypeEncoding = (const char *(*)(Method))dlsym(RTLD_DEFAULT, "method_getTypeEncoding");
  p_objc_msgSend = (void *(*)(void *, SEL, ...))dlsym(RTLD_DEFAULT, "objc_msgSend");
}

static unsigned long cstrlen(const char *s) {
  unsigned long n = 0;
  if (!s) return 0;
  while (s[n]) n++;
  return n;
}
static int seq(const char *a, const char *b) {
  if (!a || !b) return 0;
  while (*a && *b && *a == *b) { a++; b++; }
  return *a == 0 && *b == 0;
}
static int contains(const char *h, const char *n) {
  if (!h || !n) return 0;
  for (unsigned long i = 0; h[i]; i++) {
    unsigned long j = 0;
    while (n[j] && h[i + j] == n[j]) j++;
    if (!n[j]) return 1;
  }
  return 0;
}
static int starts(const char *h, const char *n) {
  if (!h || !n) return 0;
  while (*n) { if (*h != *n) return 0; h++; n++; }
  return 1;
}
static void append(char *dst, unsigned long cap, unsigned long *len, const char *s) {
  if (!s) return;
  while (*s && *len + 2 < cap) dst[(*len)++] = *s++;
  dst[*len] = 0;
}
static void append_uint(char *dst, unsigned long cap, unsigned long *len, unsigned long v) {
  char d[24]; int n = 0;
  do { d[n++] = (char)('0' + (v % 10)); v /= 10; } while (v && n < 23);
  while (n > 0 && *len + 2 < cap) dst[(*len)++] = d[--n];
  dst[*len] = 0;
}
static void log_line(const char *msg) {
  int fd = open(DIR "/phone-hook.log", O_WRONLY | O_CREAT | O_APPEND, 0644);
  if (fd < 0) return;
  write(fd, msg, (long)cstrlen(msg));
  write(fd, "\n", 1);
  close(fd);
}
static int read_file(const char *path, char *buf, unsigned long cap) {
  int fd = open(path, 0);
  if (fd < 0) return -1;
  long n = read(fd, buf, cap - 1);
  close(fd);
  if (n < 0) n = 0;
  buf[n] = 0;
  return (int)n;
}
static int file_exists(const char *p) {
  int fd = open(p, 0);
  if (fd < 0) return 0;
  close(fd);
  return 1;
}
static void write_atomic(const char *path, const char *data) {
  char tmp[160]; unsigned long l = 0;
  append(tmp, sizeof tmp, &l, path);
  append(tmp, sizeof tmp, &l, ".tmp");
  int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC, 0644);
  if (fd < 0) return;
  write(fd, data, (long)cstrlen(data));
  close(fd);
  rename(tmp, path);
}

// ---- objc string helpers ----
static id ns_string(const char *s) {
  if (!s || !p_objc_msgSend) return 0;
  Class c = p_objc_getClass("NSString");
  if (!c) return 0;
  return ((id (*)(Class, SEL, const char *))p_objc_msgSend)(c, p_sel_registerName("stringWithUTF8String:"), s);
}
static const char *ns_utf8(id obj) {
  if (!obj || !p_objc_msgSend) return 0;
  if (!p_class_respondsToSelector(p_object_getClass(obj), p_sel_registerName("UTF8String"))) return 0;
  return (const char *)p_objc_msgSend(obj, p_sel_registerName("UTF8String"));
}
static int responds(id obj, const char *selname) {
  if (!obj) return 0;
  return p_class_respondsToSelector(p_object_getClass(obj), p_sel_registerName(selname));
}
static id msg0(id o, const char *s) { return ((id (*)(id, SEL))p_objc_msgSend)(o, p_sel_registerName(s)); }
static id msg1(id o, const char *s, id a) { return ((id (*)(id, SEL, id))p_objc_msgSend)(o, p_sel_registerName(s), a); }

// ---- orig IMP table (per class+selector, for hooks shared by many classes) ----
typedef struct { Class cls; SEL sel; IMP orig; } OrigEntry;
static OrigEntry g_orig[96];
static int g_orig_n = 0;
static void orig_save(Class cls, SEL sel, IMP old) {
  if (!old || g_orig_n >= 96) return;
  for (int i = 0; i < g_orig_n; i++) if (g_orig[i].cls == cls && g_orig[i].sel == sel) { g_orig[i].orig = old; return; }
  g_orig[g_orig_n].cls = cls; g_orig[g_orig_n].sel = sel; g_orig[g_orig_n].orig = old; g_orig_n++;
}
static IMP orig_find(id self, SEL cmd) {
  Class c = p_object_getClass(self);
  while (c) {
    for (int i = 0; i < g_orig_n; i++) if (g_orig[i].cls == c && g_orig[i].sel == cmd) return g_orig[i].orig;
    c = p_class_getSuperclass(c);
  }
  return 0;
}

static int swizzle(const char *clsName, const char *selName, IMP replacement, int save_orig) {
  if (!p_objc_getClass) return 0;
  Class cls = p_objc_getClass(clsName);
  if (!cls) return 0;
  SEL sel = p_sel_registerName(selName);
  Method m = p_class_getInstanceMethod(cls, sel);
  if (!m) return 0;
  IMP old = p_method_getImplementation(m);
  if (old == replacement) return 1;
  if (save_orig) orig_save(cls, sel, old);
  Class sup = p_class_getSuperclass(cls);
  if (sup && p_class_getInstanceMethod(sup, sel) == m) {
    const char *types = p_method_getTypeEncoding(m);
    if (types && p_class_addMethod(cls, sel, replacement, types)) return 1;
  }
  p_method_setImplementation(m, replacement);
  return 1;
}
static int swizzle_class(const char *clsName, const char *selName, IMP replacement) {
  Class cls = p_objc_getClass(clsName);
  if (!cls) return 0;
  SEL sel = p_sel_registerName(selName);
  Method m = p_class_getClassMethod(cls, sel);
  if (!m) return 0;
  IMP old = p_method_getImplementation(m);
  if (old == replacement) return 1;
  p_method_setImplementation(m, replacement);
  return 1;
}

// ---- carrier / radio presence ----
static char g_carrier_name[64] = "iDroid SIM";
static id g_carrier = 0;
static void refresh_carrier_name(void) {
  char b[128];
  if (read_file(DIR "/carrier-info", b, sizeof b) > 0) {
    unsigned long i = 0;
    while (b[i] && b[i] != '\n' && i < sizeof g_carrier_name - 1) { g_carrier_name[i] = b[i]; i++; }
    g_carrier_name[i] = 0;
  }
}
static id carrier_obj(void) {
  refresh_carrier_name();
  if (g_carrier && responds(g_carrier, "carrierName")) {
    const char *cur = ns_utf8(msg0(g_carrier, "carrierName"));
    if (cur && seq(cur, g_carrier_name)) return g_carrier;
  }
  Class c = p_objc_getClass("CTCarrier");
  if (!c) return 0;
  id car = ((id (*)(Class, SEL))p_objc_msgSend)(c, p_sel_registerName("alloc"));
  car = msg0(car, "init");
  if (!car) return 0;
  ((void (*)(id, SEL, id))p_objc_msgSend)(car, p_sel_registerName("setCarrierName:"), ns_string(g_carrier_name));
  ((void (*)(id, SEL, id))p_objc_msgSend)(car, p_sel_registerName("setMobileCountryCode:"), ns_string("460"));
  ((void (*)(id, SEL, id))p_objc_msgSend)(car, p_sel_registerName("setMobileNetworkCode:"), ns_string("00"));
  ((void (*)(id, SEL, id))p_objc_msgSend)(car, p_sel_registerName("setIsoCountryCode:"), ns_string("cn"));
  ((void (*)(id, SEL, int))p_objc_msgSend)(car, p_sel_registerName("setAllowsVOIP:"), 1);
  g_carrier = car;
  return car;
}
static id service_dict(id value) {
  Class d = p_objc_getClass("NSDictionary");
  if (!d || !value) return 0;
  return ((id (*)(Class, SEL, id, id))p_objc_msgSend)(d, p_sel_registerName("dictionaryWithObject:forKey:"),
      value, ns_string("0000000100000001"));
}
static id hook_ct_provider(id self, SEL cmd) { (void)self; (void)cmd; return carrier_obj(); }
static id hook_ct_providers(id self, SEL cmd) { (void)self; (void)cmd; return service_dict(carrier_obj()); }
static id hook_ct_rat(id self, SEL cmd) { (void)self; (void)cmd; return ns_string("CTRadioAccessTechnologyLTE"); }
static id hook_ct_rats(id self, SEL cmd) { (void)self; (void)cmd; return service_dict(ns_string("CTRadioAccessTechnologyLTE")); }

// ---- status bar: force 4 bars + carrier string ----
static int hook_sb_bars(id self, SEL cmd, int raw, int bars, int rssi, int fail, int small) {
  (void)raw; (void)bars; (void)rssi;
  IMP o = orig_find(self, cmd);
  if (o) return ((int (*)(id, SEL, int, int, int, int, int))o)(self, cmd, 4, 4, 0, 0, small);
  return 1;
}
static void hook_sb_service(id self, SEL cmd, id str) {
  (void)str;
  refresh_carrier_name();
  IMP o = orig_find(self, cmd);
  if (o) ((void (*)(id, SEL, id))o)(self, cmd, ns_string(g_carrier_name));
}

static unsigned char hook_sb_update(id self, SEL cmd, int contentType, id service, id crossfade,
    double maxWidth, int actions) {
  (void)service; (void)crossfade;
  refresh_carrier_name();
  IMP o = orig_find(self, cmd);
  if (o) return ((unsigned char (*)(id, SEL, int, id, id, double, int))o)(
      self, cmd, contentType, ns_string(g_carrier_name), ns_string(g_carrier_name), maxWidth, actions);
  return 0;
}

// ---- dial out ----
static void send_number(const char *raw) {
  if (!raw || !*raw) return;
  while (*raw == ' ' || *raw == '\t') raw++;
  char number[64];
  unsigned long n = 0;
  const char *p = raw;
  if ((p[0]=='t'||p[0]=='T') && (p[1]=='e'||p[1]=='E') && (p[2]=='l'||p[2]=='L')) {
    p += 3;
    if (p[0] == 'p' || p[0] == 'P') { while (*p && *p != ':') p++; }
    if (*p == ':') p++;
  }
  while (*p && n + 1 < sizeof(number)) {
    char c = *p++;
    if (c == '%' && p[0] && p[1]) {
      char h = p[0], l = p[1];
      int hv = (h >= '0' && h <= '9') ? h - '0' : (h >= 'A' && h <= 'F') ? h - 'A' + 10 : (h >= 'a' && h <= 'f') ? h - 'a' + 10 : -1;
      int lv = (l >= '0' && l <= '9') ? l - '0' : (l >= 'A' && l <= 'F') ? l - 'A' + 10 : (l >= 'a' && l <= 'f') ? l - 'a' + 10 : -1;
      if (hv >= 0 && lv >= 0) { c = (char)((hv << 4) | lv); p += 2; }
    }
    if ((c >= '0' && c <= '9') || c == '+' || c == '*' || c == '#' || c == ',' || c == ';') number[n++] = c;
    else if (c == ' ' || c == '-' || c == '(' || c == ')') { }
    else break;
  }
  number[n] = 0;
  if (n < 2 || n >= sizeof(number)) return;
  mkdir(DIR, 0755);
  char tmp[128]; unsigned long l = 0;
  append(tmp, sizeof tmp, &l, DIR "/phone-request.tmp.");
  unsigned int pid = getpid();
  char digits[16]; int dn = 0;
  do { digits[dn++] = (char)('0' + (pid % 10)); pid /= 10; } while (pid && dn < 15);
  while (dn > 0 && l + 2 < sizeof tmp) tmp[l++] = digits[--dn];
  tmp[l] = 0;
  int fd = open(tmp, O_WRONLY | O_CREAT | O_TRUNC, 0644);
  if (fd >= 0) {
    write(fd, number, (long)n);
    write(fd, "\n", 1);
    close(fd);
    rename(tmp, DIR "/phone-request");
  }
  char msg[160]; unsigned long ml = 0;
  append(msg, sizeof msg, &ml, "dial ");
  append(msg, sizeof msg, &ml, number);
  append(msg, sizeof msg, &ml, " from ios hook");
  log_line(msg);
}
static const char *url_string(id obj) {
  if (!obj || !responds(obj, "absoluteString")) return 0;
  id str = msg0(obj, "absoluteString");
  return ns_utf8(str);
}
static const char *extract_request(id request) {
  if (!request) return 0;
  if (responds(request, "UTF8String")) return ns_utf8(request);
  static const char *selectors[] = { "dialString", "destinationID", "destinationId",
      "phoneNumber", "displayName", "stringValue", 0 };
  for (int i = 0; selectors[i]; i++) {
    if (!responds(request, selectors[i])) continue;
    const char *u = ns_utf8(msg0(request, selectors[i]));
    if (u && *u) return u;
  }
  if (responds(request, "URL")) return url_string(msg0(request, "URL"));
  return 0;
}
static int is_tel_url(const char *u) {
  if (!u) return 0;
  return (u[0]=='t'||u[0]=='T') && (u[1]=='e'||u[1]=='E') && (u[2]=='l'||u[2]=='L');
}
static void call_block1(void *block, void *arg) {
  if (!block) return;
  void **words = (void **)block;
  void *invoke = words[2];
  if (invoke) ((void (*)(void *, void *))invoke)(block, arg);
}
static int hook_openURL(id self, SEL sel, id url) {
  const char *s = url_string(url);
  if (is_tel_url(s)) { send_number(s); return 1; }
  IMP o = orig_find(self, sel);
  return o ? ((int (*)(id, SEL, id))o)(self, sel, url) : 0;
}
static void hook_openURL_opts(id self, SEL sel, id url, id options, void *completion) {
  const char *s = url_string(url);
  if (is_tel_url(s)) { send_number(s); call_block1(completion, (void *)1); return; }
  IMP o = orig_find(self, sel);
  if (o) ((void (*)(id, SEL, id, id, void *))o)(self, sel, url, options, completion);
  else call_block1(completion, 0);
}
static int hook_ws_openURL(id self, SEL sel, id url, id options) {
  const char *s = url_string(url);
  if (is_tel_url(s)) { send_number(s); return 1; }
  IMP o = orig_find(self, sel);
  return o ? ((int (*)(id, SEL, id, id))o)(self, sel, url, options) : 0;
}
static void hook_dial_one(id self, SEL sel, id request) {
  const char *n = extract_request(request);
  char l[200]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "dial entry ");
  append(l, sizeof l, &u, p_sel_getName(sel));
  append(l, sizeof l, &u, " -> ");
  append(l, sizeof l, &u, n ? n : "(no number)");
  log_line(l);
  if (n && *n) send_number(n);
}
static void hook_dial_completion(id self, SEL sel, id request, void *completion) {
  hook_dial_one(self, sel, request);
  call_block1(completion, 0);
}

// ---- SMS send (ChatKit / IMCore) ----
static const char *message_text(id msg) {
  if (!msg) return 0;
  static const char *sels[] = { "text", "body", "plainTextBody", "messageText", "subject", 0 };
  for (int i = 0; sels[i]; i++) {
    if (!responds(msg, sels[i])) continue;
    id v = msg0(msg, sels[i]);
    if (!v) continue;
    if (responds(v, "string")) v = msg0(v, "string");
    const char *s = ns_utf8(v);
    if (s && *s) return s;
  }
  return 0;
}
static void append_handle(char *dst, unsigned long cap, unsigned long *len, id h) {
  if (!h) return;
  static const char *sels[] = { "id", "address", "stringValue", "destinationID", 0 };
  for (int i = 0; sels[i]; i++) {
    if (!responds(h, sels[i])) continue;
    const char *s = ns_utf8(msg0(h, sels[i]));
    if (s && *s) {
      if (*len) append(dst, cap, len, ",");
      append(dst, cap, len, s);
      return;
    }
  }
}
static void message_dests(char *dst, unsigned long cap, unsigned long *len, id msg, id conv) {
  id handles = 0;
  if (msg && responds(msg, "handles")) handles = msg0(msg, "handles");
  if (!handles && conv && responds(conv, "handles")) handles = msg0(conv, "handles");
  if (!handles && conv && responds(conv, "recipientHandles")) handles = msg0(conv, "recipientHandles");
  if (!handles && msg && responds(msg, "recipients")) handles = msg0(msg, "recipients");
  if (handles && responds(handles, "count")) {
    long n = ((long (*)(id, SEL))p_objc_msgSend)(handles, p_sel_registerName("count"));
    for (long i = 0; i < n && i < 8; i++) {
      id h = ((id (*)(id, SEL, long))p_objc_msgSend)(handles, p_sel_registerName("objectAtIndex:"), i);
      append_handle(dst, cap, len, h);
    }
  }
}
static void send_sms_file(const char *dests, const char *text) {
  if (!dests || !*dests || !text || !*text) return;
  char buf[2048]; unsigned long l = 0;
  append(buf, sizeof buf, &l, dests);
  append(buf, sizeof buf, &l, "\n");
  append(buf, sizeof buf, &l, text);
  append(buf, sizeof buf, &l, "\n");
  write_atomic(DIR "/sms-request", buf);
  char lg[240]; unsigned long u = 0; lg[0] = 0;
  append(lg, sizeof lg, &u, "sms -> ");
  append(lg, sizeof lg, &u, dests);
  append(lg, sizeof lg, &u, " len=");
  append_uint(lg, sizeof lg, &u, cstrlen(text));
  log_line(lg);
}
static void hook_send1(id self, SEL sel, id msg) {
  char dests[256]; unsigned long dl = 0; dests[0] = 0;
  message_dests(dests, sizeof dests, &dl, msg, self);
  const char *t = message_text(msg);
  char l[200]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "sendMessage hit dests=");
  append(l, sizeof l, &u, dests[0] ? dests : "(none)");
  append(l, sizeof l, &u, " text=");
  append(l, sizeof l, &u, t ? "yes" : "no");
  log_line(l);
  send_sms_file(dests, t);
  IMP o = orig_find(self, sel);
  if (o) ((void (*)(id, SEL, id))o)(self, sel, msg);
}
static void hook_send2(id self, SEL sel, id msg, int newComp) {
  char dests[256]; unsigned long dl = 0; dests[0] = 0;
  message_dests(dests, sizeof dests, &dl, msg, self);
  send_sms_file(dests, message_text(msg));
  IMP o = orig_find(self, sel);
  if (o) ((void (*)(id, SEL, id, int))o)(self, sel, msg, newComp);
}
static void hook_send3(id self, SEL sel, id msg, id service, int newComp) {
  char dests[256]; unsigned long dl = 0; dests[0] = 0;
  message_dests(dests, sizeof dests, &dl, msg, self);
  send_sms_file(dests, message_text(msg));
  IMP o = orig_find(self, sel);
  if (o) ((void (*)(id, SEL, id, id, int))o)(self, sel, msg, service, newComp);
}

// ---- incoming call / SMS banners inside iOS ----
static void post_banner(const char *title, const char *body) {
  Class nc = p_objc_getClass("UNUserNotificationCenter");
  Class cc = p_objc_getClass("UNMutableNotificationContent");
  Class rc = p_objc_getClass("UNNotificationRequest");
  if (!nc || !cc || !rc) { log_line("banner: UserNotifications classes missing"); return; }
  id center = ((id (*)(Class, SEL))p_objc_msgSend)(nc, p_sel_registerName("currentNotificationCenter"));
  if (!center) return;
  ((void (*)(id, SEL, unsigned long, void *))p_objc_msgSend)(center,
      p_sel_registerName("requestAuthorizationWithOptions:completionHandler:"), 7UL, 0);
  id content = ((id (*)(Class, SEL))p_objc_msgSend)(cc, p_sel_registerName("alloc"));
  content = msg0(content, "init");
  if (!content) return;
  ((void (*)(id, SEL, id))p_objc_msgSend)(content, p_sel_registerName("setTitle:"), ns_string(title));
  ((void (*)(id, SEL, id))p_objc_msgSend)(content, p_sel_registerName("setBody:"), ns_string(body));
  Class sc = p_objc_getClass("UNNotificationSound");
  if (sc) {
    id snd = ((id (*)(Class, SEL))p_objc_msgSend)(sc, p_sel_registerName("defaultSound"));
    if (snd) ((void (*)(id, SEL, id))p_objc_msgSend)(content, p_sel_registerName("setSound:"), snd);
  }
  char ident[64]; unsigned long il = 0;
  append(ident, sizeof ident, &il, "idroid-");
  append_uint(ident, sizeof ident, &il, (unsigned long)getpid());
  append(ident, sizeof ident, &il, "-");
  append_uint(ident, sizeof ident, &il, (unsigned long)cstrlen(title) * 31 + cstrlen(body));
  id req = ((id (*)(Class, SEL, id, id, id))p_objc_msgSend)(rc,
      p_sel_registerName("requestWithIdentifier:content:trigger:"), ns_string(ident), content, 0);
  if (!req) return;
  ((void (*)(id, SEL, id, void *))p_objc_msgSend)(center,
      p_sel_registerName("addNotificationRequest:withCompletionHandler:"), req, 0);
  log_line("banner posted");
}
static void *banner_thread(void *arg) {
  (void)arg;
  sleep(4);
  dlopen("/System/Library/Frameworks/UserNotifications.framework/UserNotifications", RTLD_NOW);
  while (1) {
    usleep(400000);
    char b[1024];
    if (read_file(DIR "/call-incoming", b, sizeof b) > 0) {
      unlink(DIR "/call-incoming");
      char body[1100]; unsigned long l = 0;
      append(body, sizeof body, &l, "Incoming call: ");
      append(body, sizeof body, &l, b);
      append(body, sizeof body, &l, " (answer on host call screen)");
      post_banner("Phone", body);
    }
    if (read_file(DIR "/sms-incoming", b, sizeof b) > 0) {
      unlink(DIR "/sms-incoming");
      char *nl = b;
      while (*nl && *nl != '\n') nl++;
      char num[64]; unsigned long n = 0;
      for (char *p = b; p < nl && n + 1 < sizeof num; p++) num[n++] = *p;
      num[n] = 0;
      char body[1100]; unsigned long l = 0;
      append(body, sizeof body, &l, num);
      append(body, sizeof body, &l, ": ");
      append(body, sizeof body, &l, (*nl ? nl + 1 : ""));
      post_banner("Messages", body);
    }
  }
  return 0;
}

// ---- arm everything ----
static int hook_true(id self, SEL cmd) { (void)self; (void)cmd; return 1; }

static int swz_logged(const char *cls, const char *sel, IMP imp) {
  int r = swizzle(cls, sel, imp, 1);
  char lb[200]; unsigned long lu = 0; lb[0] = 0;
  append(lb, sizeof lb, &lu, "hook "); append(lb, sizeof lb, &lu, cls);
  append(lb, sizeof lb, &lu, " "); append(lb, sizeof lb, &lu, sel);
  append(lb, sizeof lb, &lu, " -> "); append_uint(lb, sizeof lb, &lu, (unsigned long)r);
  log_line(lb);
  return r;
}

static void probe_ct(void) {
  int count = p_objc_getClassList(0, 0);
  if (count <= 0) return;
  Class *all = (Class *)malloc((unsigned long)count * sizeof(Class));
  if (!all) return;
  int got = p_objc_getClassList(all, count);
  int budget = 120;
  for (int i = 0; i < got && budget > 0; i++) {
    const char *cn = p_class_getName(all[i]);
    if (!cn) continue;
    if (!(starts(cn, "CT") || starts(cn, "CoreTelephony"))) continue;
    if (!(contains(cn, "Subscription") || contains(cn, "Sim") || contains(cn, "SIM") ||
          contains(cn, "Cellular") || contains(cn, "Service"))) continue;
    unsigned int mc = 0;
    Method *ms = p_class_copyMethodList(all[i], &mc);
    char hb[200]; unsigned long hu = 0; hb[0] = 0;
    append(hb, sizeof hb, &hu, "probeCT: "); append(hb, sizeof hb, &hu, cn);
    append(hb, sizeof hb, &hu, " n="); append_uint(hb, sizeof hb, &hu, (unsigned long)mc);
    log_line(hb); budget--;
    if (ms) {
      for (unsigned int j = 0; j < mc && budget > 0; j++) {
        const char *mn = p_sel_getName(p_method_getName(ms[j]));
        if (!mn) continue;
        if (!(contains(mn, "Sim") || contains(mn, "SIM") || contains(mn, "Subscri") ||
              contains(mn, "Cellular") || contains(mn, "Service") || contains(mn, "Status"))) continue;
        char lb[240]; unsigned long lu = 0; lb[0] = 0;
        append(lb, sizeof lb, &lu, "probeCT:   "); append(lb, sizeof lb, &lu, mn);
        append(lb, sizeof lb, &lu, " ["); 
        const char *te = p_method_getTypeEncoding(ms[j]);
        append(lb, sizeof lb, &lu, te ? te : "?");
        append(lb, sizeof lb, &lu, "]");
        log_line(lb); budget--;
      }
      free(ms);
    }
  }
  free(all);
}

static void probe_tclient(void) {
  int count = p_objc_getClassList(0, 0);
  if (count <= 0) return;
  Class *all = (Class *)malloc((unsigned long)count * sizeof(Class));
  if (!all) return;
  int got = p_objc_getClassList(all, count);
  int budget = 160;
  for (int i = 0; i < got && budget > 0; i++) {
    const char *cn = p_class_getName(all[i]);
    if (!cn) continue;
    if (!(contains(cn, "TelephonyClient") || contains(cn, "CTXPCServiceSubscription"))) continue;
    unsigned int mc = 0;
    Method *ms = p_class_copyMethodList(all[i], &mc);
    char hb[220]; unsigned long hu = 0; hb[0] = 0;
    append(hb, sizeof hb, &hu, "probeTC: "); append(hb, sizeof hb, &hu, cn);
    append(hb, sizeof hb, &hu, " n="); append_uint(hb, sizeof hb, &hu, (unsigned long)mc);
    log_line(hb); budget--;
    if (ms) {
      for (unsigned int j = 0; j < mc && budget > 0; j++) {
        const char *mn = p_sel_getName(p_method_getName(ms[j]));
        if (!mn) continue;
        char lb[300]; unsigned long lu = 0; lb[0] = 0;
        append(lb, sizeof lb, &lu, "probeTC:   "); append(lb, sizeof lb, &lu, mn);
        append(lb, sizeof lb, &lu, " [");
        const char *te = p_method_getTypeEncoding(ms[j]);
        append(lb, sizeof lb, &lu, te ? te : "?");
        append(lb, sizeof lb, &lu, "]");
        log_line(lb); budget--;
      }
      free(ms);
    }
  }
  free(all);
}

static unsigned char hook_ct_supportscell(id self, SEL cmd) {
  (void)self; (void)cmd;
  log_line("ctc supportsCellular called");
  return 1;
}
static id ct_array_one(id v) {
  Class a = p_objc_getClass("NSArray");
  if (!a || !v) return 0;
  return ((id (*)(Class, SEL, id))p_objc_msgSend)(a, p_sel_registerName("arrayWithObject:"), v);
}
static id ct_make_ctx(void) {
  Class c = p_objc_getClass("CTXPCServiceSubscriptionContext");
  if (!c) return 0;
  id o = ((id (*)(Class, SEL))p_objc_msgSend)(c, p_sel_registerName("alloc"));
  if (!o) return 0;
  SEL s = p_sel_registerName("initWithSlot:");
  if (p_class_getInstanceMethod(c, s)) return ((id (*)(id, SEL, long))p_objc_msgSend)(o, s, 1);
  return msg0(o, "init");
}
static id ct_make_subinfo(void) {
  Class c = p_objc_getClass("CTXPCServiceSubscriptionInfo");
  if (!c) return 0;
  id ctx = ct_make_ctx();
  if (!ctx) return 0;
  id arr = ct_array_one(ctx);
  id o = ((id (*)(Class, SEL))p_objc_msgSend)(c, p_sel_registerName("alloc"));
  o = msg0(o, "init");
  if (!o) return 0;
  ((void (*)(id, SEL, id))p_objc_msgSend)(o, p_sel_registerName("setSubscriptions:"), arr);
  ((void (*)(id, SEL, id))p_objc_msgSend)(o, p_sel_registerName("setSubscriptionsInUse:"), arr);
  ((void (*)(id, SEL, id))p_objc_msgSend)(o, p_sel_registerName("setSubscriptionsValid:"), arr);
  return o;
}
static void ct_invoke_blk2(id blk, id a, id b) {
  if (!blk) return;
  typedef struct { void *isa; int flags; int reserved; void *invoke; } B;
  void *inv = ((B *)blk)->invoke;
  if (inv) ((void (*)(void *, id, id))inv)(blk, a, b);
}
static id hook_ct_getsub_err(id self, SEL cmd, id *err) {
  id info = ct_make_subinfo();
  log_line(info ? "ctc getSubscriptionInfoWithError fake dispatched" : "ctc getSubscriptionInfoWithError fake build failed");
  if (info) { if (err) *err = 0; return info; }
  IMP o = orig_find(self, cmd);
  if (o) return ((id (*)(id, SEL, id *))o)(self, cmd, err);
  return 0;
}
static void hook_ct_getsub_blk(id self, SEL cmd, id blk) {
  id info = ct_make_subinfo();
  log_line(info ? "ctc getSubscriptionInfo: fake dispatched" : "ctc getSubscriptionInfo: fake build failed");
  if (info) { ct_invoke_blk2(blk, info, 0); return; }
  IMP o = orig_find(self, cmd);
  if (o) ((void (*)(id, SEL, id))o)(self, cmd, blk);
}
static id hook_ct_getactive(id self, SEL cmd, id *err) {
  id ctx = ct_make_ctx();
  log_line(ctx ? "ctc getActiveContexts fake array" : "ctc getActiveContexts fake build failed");
  if (ctx) { if (err) *err = 0; return ct_array_one(ctx); }
  IMP o = orig_find(self, cmd);
  if (o) return ((id (*)(id, SEL, id *))o)(self, cmd, err);
  return 0;
}
static void hook_ct_curdata(id self, SEL cmd, id blk) {
  id ctx = ct_make_ctx();
  log_line(ctx ? "ctc getCurrentDataSubscriptionContext fake ctx" : "ctc getCurrentDataSubscriptionContext fake build failed");
  if (ctx) { ct_invoke_blk2(blk, ctx, 0); return; }
  IMP o = orig_find(self, cmd);
  if (o) ((void (*)(id, SEL, id))o)(self, cmd, blk);
}

static void arm_ctclient(void) {
  swz_logged("CoreTelephonyClient", "supportsCellular", (IMP)hook_ct_supportscell);
  swz_logged("CoreTelephonyClient", "getSubscriptionInfoWithError:", (IMP)hook_ct_getsub_err);
  swz_logged("CoreTelephonyClient", "getSubscriptionInfo:", (IMP)hook_ct_getsub_blk);
  swz_logged("CoreTelephonyClient", "getActiveContexts:", (IMP)hook_ct_getactive);
  swz_logged("CoreTelephonyClient", "getCurrentDataSubscriptionContext:", (IMP)hook_ct_curdata);
}

static void probe_cellular(void) {
  int count = p_objc_getClassList(0, 0);
  if (count <= 0) return;
  Class *all = (Class *)malloc((unsigned long)count * sizeof(Class));
  if (!all) return;
  int got = p_objc_getClassList(all, count);
  int budget = 200;
  for (int i = 0; i < got && budget > 0; i++) {
    const char *cn = p_class_getName(all[i]);
    if (!cn) continue;
    if (!(contains(cn, "Cellular") || contains(cn, "CellularSettings") || contains(cn, "SIM"))) continue;
    if (contains(cn, "CT")) continue;
    unsigned int mc = 0;
    Method *ms = p_class_copyMethodList(all[i], &mc);
    char hb[220]; unsigned long hu = 0; hb[0] = 0;
    append(hb, sizeof hb, &hu, "probeCellular: "); append(hb, sizeof hb, &hu, cn);
    append(hb, sizeof hb, &hu, " n="); append_uint(hb, sizeof hb, &hu, (unsigned long)mc);
    log_line(hb); budget--;
    if (ms) {
      for (unsigned int j = 0; j < mc && budget > 0; j++) {
        const char *mn = p_sel_getName(p_method_getName(ms[j]));
        if (!mn) continue;
        if (!(contains(mn, "Should") || contains(mn, "Show") || contains(mn, "cell") || contains(mn, "Cell") ||
              contains(mn, "Sim") || contains(mn, "SIM") || contains(mn, "supported") || contains(mn, "Supported"))) continue;
        char lb[300]; unsigned long lu = 0; lb[0] = 0;
        append(lb, sizeof lb, &lu, "probeCellular:   "); append(lb, sizeof lb, &lu, mn);
        append(lb, sizeof lb, &lu, " [");
        const char *te = p_method_getTypeEncoding(ms[j]);
        append(lb, sizeof lb, &lu, te ? te : "?");
        append(lb, sizeof lb, &lu, "]");
        log_line(lb); budget--;
      }
      free(ms);
    }
  }
  free(all);
}

static void probe_statusbar(void) {
  int count = p_objc_getClassList(0, 0);
  if (count <= 0) return;
  Class *all = (Class *)malloc((unsigned long)count * sizeof(Class));
  if (!all) return;
  int got = p_objc_getClassList(all, count);
  const char *sels[] = { "setServiceString:", "serviceString", "serviceString:", 0 };
  for (int i = 0; i < got; i++) {
    const char *cn = p_class_getName(all[i]);
    if (!cn) continue;
    if (!(contains(cn, "StatusBar") || contains(cn, "ServiceItem"))) continue;
    for (int j = 0; sels[j]; j++) {
      SEL s = p_sel_registerName(sels[j]);
      Method m = p_class_getInstanceMethod(all[i], s);
      if (!m) continue;
      char lb[220]; unsigned long lu = 0; lb[0] = 0;
      append(lb, sizeof lb, &lu, "probe: "); append(lb, sizeof lb, &lu, cn);
      append(lb, sizeof lb, &lu, " "); append(lb, sizeof lb, &lu, sels[j]);
      append(lb, sizeof lb, &lu, " OK");
      log_line(lb);
    }
  }
  Class c = p_objc_getClass("UIStatusBarServiceItemView");
  char hb[160]; unsigned long hu = 0; hb[0] = 0;
  append(hb, sizeof hb, &hu, "probe: UIStatusBarServiceItemView ");
  append(hb, sizeof hb, &hu, c ? "present" : "absent");
  log_line(hb);
  if (c) {
    unsigned int mc = 0;
    Method *ms = p_class_copyMethodList(c, &mc);
    if (ms) {
      for (unsigned int i = 0; i < mc; i++) {
        const char *mn = p_sel_getName(p_method_getName(ms[i]));
        if (!mn) continue;
        if (!(contains(mn, "ervice") || contains(mn, "tring") || contains(mn, "arrier") || contains(mn, "ignal"))) continue;
        char lb[400]; unsigned long lu = 0; lb[0] = 0;
        append(lb, sizeof lb, &lu, "probe:   "); append(lb, sizeof lb, &lu, mn);
        append(lb, sizeof lb, &lu, "  [");
        const char *te = p_method_getTypeEncoding(ms[i]);
        append(lb, sizeof lb, &lu, te ? te : "?");
        append(lb, sizeof lb, &lu, "]");
        log_line(lb);
      }
      free(ms);
    }
  }
  free(all);
}

static void arm_telephony(void) {
  int n = 0;
  n += swz_logged("CTTelephonyNetworkInfo", "subscriberCellularProvider", (IMP)hook_ct_provider);
  n += swz_logged("CTTelephonyNetworkInfo", "serviceSubscriberCellularProviders", (IMP)hook_ct_providers);
  n += swz_logged("CTTelephonyNetworkInfo", "currentRadioAccessTechnology", (IMP)hook_ct_rat);
  n += swz_logged("CTTelephonyNetworkInfo", "currentServiceRadioAccessTechnology", (IMP)hook_ct_rat);
  n += swz_logged("CTTelephonyNetworkInfo", "serviceCurrentRadioAccessTechnology", (IMP)hook_ct_rats);
  static const char *caps[] = {
    "supportsTelephonyCalls", "supportsBasebandCalling", "supportsPrimaryCalling",
    "supportsDisplayingTelephonyCalls", "supportsHostingTelephonyCalls", 0 };
  for (int i = 0; caps[i]; i++) n += swizzle_class("TUCallCapabilities", caps[i], (IMP)hook_true);
  n += swz_logged("UIStatusBarSignalStrengthItemView", "_updateWithRaw:bars:enableRSSI:showFailure:useSmallBars:", (IMP)hook_sb_bars);
  n += swz_logged("UIStatusBarServiceItemView", "setServiceString:", (IMP)hook_sb_service);
  n += swz_logged("UIStatusBarServiceItemView", "updateForContentType:serviceString:serviceCrossfadeString:maxWidth:actions:", (IMP)hook_sb_update);
  char l[96]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "telephony presence hooks: ");
  append_uint(l, sizeof l, &u, (unsigned long)n);
  log_line(l);
  probe_statusbar();
  probe_ct();
  probe_tclient();
  arm_ctclient();
  probe_cellular();
}

static void arm_dial_scan(void) {
  static const char *one[] = { "dialWithRequest:", "launchAppForDialRequest:", "dialPhoneNumber:", 0 };
  static const char *comp[] = { "dialWithRequest:completion:", "dialWithRequest:completionHandler:",
      "launchAppForDialRequest:completion:", 0 };
  int n = 0;
  int count = p_objc_getClassList(0, 0);
  if (count <= 0) return;
  Class *all = (Class *)malloc((unsigned long)count * sizeof(Class));
  if (!all) return;
  int got = p_objc_getClassList(all, count);
  for (int i = 0; i < got; i++) {
    Class c = all[i];
    const char *cn = p_class_getName(c);
    if (!cn) continue;
    if (starts(cn, "_Tt") || starts(cn, "Swift") || contains(cn, "Swift")) continue;
    Class sup = p_class_getSuperclass(c);
    for (int j = 0; one[j]; j++) {
      SEL s = p_sel_registerName(one[j]);
      Method m = p_class_getInstanceMethod(c, s);
      if (!m) continue;
      if (sup && p_class_getInstanceMethod(sup, s) == m) continue;
      IMP old = p_method_getImplementation(m);
      if (old == (IMP)hook_dial_one) continue;
      orig_save(c, s, old);
      p_method_setImplementation(m, (IMP)hook_dial_one);
      n++;
    }
    for (int j = 0; comp[j]; j++) {
      SEL s = p_sel_registerName(comp[j]);
      Method m = p_class_getInstanceMethod(c, s);
      if (!m) continue;
      if (sup && p_class_getInstanceMethod(sup, s) == m) continue;
      IMP old = p_method_getImplementation(m);
      if (old == (IMP)hook_dial_completion) continue;
      orig_save(c, s, old);
      p_method_setImplementation(m, (IMP)hook_dial_completion);
      n++;
    }
  }
  free(all);
  char l[96]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "dial entry hooks (class scan): ");
  append_uint(l, sizeof l, &u, (unsigned long)n);
  log_line(l);
}

static void arm_sms(void) {
  int n = 0;
  int count = p_objc_getClassList(0, 0);
  if (count <= 0) return;
  Class *all = (Class *)malloc((unsigned long)count * sizeof(Class));
  if (!all) return;
  int got = p_objc_getClassList(all, count);
  for (int i = 0; i < got; i++) {
    const char *cn = p_class_getName(all[i]);
    if (!cn) continue;
    if (!(starts(cn, "CK") || starts(cn, "IM"))) continue;
    Class sup = p_class_getSuperclass(all[i]);
    SEL s1 = p_sel_registerName("sendMessage:");
    Method m1 = p_class_getInstanceMethod(all[i], s1);
    if (m1 && !(sup && p_class_getInstanceMethod(sup, s1) == m1)) {
      IMP old = p_method_getImplementation(m1);
      if (old != (IMP)hook_send1) { orig_save(all[i], s1, old); p_method_setImplementation(m1, (IMP)hook_send1); n++; }
    }
    SEL s2 = p_sel_registerName("sendMessage:newComposition:");
    Method m2 = p_class_getInstanceMethod(all[i], s2);
    if (m2 && !(sup && p_class_getInstanceMethod(sup, s2) == m2)) {
      IMP old = p_method_getImplementation(m2);
      if (old != (IMP)hook_send2) { orig_save(all[i], s2, old); p_method_setImplementation(m2, (IMP)hook_send2); n++; }
    }
    SEL s3 = p_sel_registerName("sendMessage:onService:newComposition:");
    Method m3 = p_class_getInstanceMethod(all[i], s3);
    if (m3 && !(sup && p_class_getInstanceMethod(sup, s3) == m3)) {
      IMP old = p_method_getImplementation(m3);
      if (old != (IMP)hook_send3) { orig_save(all[i], s3, old); p_method_setImplementation(m3, (IMP)hook_send3); n++; }
    }
  }
  free(all);
  char l[96]; unsigned long u = 0; l[0] = 0;
  append(l, sizeof l, &u, "sms send hooks: ");
  append_uint(l, sizeof l, &u, (unsigned long)n);
  log_line(l);
}

static void *idroid_phone_late(void *arg) {
  (void)arg;
  sleep(2);
  resolve_runtime();
  if (!p_objc_getClass || !p_sel_registerName || !p_class_getInstanceMethod ||
      !p_method_setImplementation || !p_objc_msgSend) return 0;
  swizzle("UIApplication", "openURL:options:completionHandler:", (IMP)hook_openURL_opts, 1);
  swizzle("UIApplication", "openURL:", (IMP)hook_openURL, 1);
  swizzle("LSApplicationWorkspace", "openSensitiveURL:withOptions:", (IMP)hook_ws_openURL, 1);
  swizzle("LSApplicationWorkspace", "openURL:withOptions:", (IMP)hook_ws_openURL, 1);
  arm_telephony();
  int is_sb = p_objc_getClass("SBLockScreenManager") != 0;
  log_line(is_sb ? "stage: SpringBoard - skip dial/sms class scan" : "stage: dial scan begin");
  if (!is_sb) {
    arm_dial_scan();
    log_line("stage: dial scan end");
    if (p_objc_getClass("CKConversation")) {
      log_line("stage: sms scan begin");
      arm_sms();
      log_line("stage: sms scan end");
    }
  }
  if (p_objc_getClass("SBLockScreenManager")) {
    unsigned long th = 0;
    if (pthread_create(&th, 0, banner_thread, 0) == 0) pthread_detach(th);
    log_line("banner thread started (SpringBoard)");
  }
  log_line("libidroid_phone armed v2");
  return 0;
}

__attribute__((constructor))
static void idroid_phone_init(void) {
  log_line("libidroid_phone loaded (ctor minimal v2)");
  unsigned long th = 0;
  if (pthread_create(&th, 0, idroid_phone_late, 0) == 0) pthread_detach(th);
}