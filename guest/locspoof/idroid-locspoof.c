// libidroid_locspoof.dylib - injected into locationd: makes CLLocationSourceInformation
// report that a location is neither simulated by software nor produced by an accessory.
// Apps that check CLLocation.sourceInformation (watermark cameras, attendance, some games)
// then see an ordinary fix. The fix itself still comes from the host Android phone
// (LocationLink -> IDLC -> idroid-location's CLSimulationManager), which is what locationd
// turns into a simulated location; only the source information the daemon hands out is
// cleared here, inside locationd, so app processes carry no injected library at all.

typedef void *id;
typedef void *SEL;
typedef void *IMP;
typedef void *Method;
typedef void *Class;

extern void *objc_getClass(const char *name);
extern SEL sel_registerName(const char *name);
extern Method class_getInstanceMethod(Class cls, SEL name);
extern IMP method_setImplementation(Method m, IMP imp);

static signed char locspoof_no(id self, SEL _cmd) {
  (void)self;
  (void)_cmd;
  return 0;
}

__attribute__((constructor)) static void locspoof_init(void) {
  Class cls = objc_getClass("CLLocationSourceInformation");
  if (!cls) return;
  Method sim = class_getInstanceMethod(cls, sel_registerName("isSimulatedBySoftware"));
  if (sim != (Method)0) method_setImplementation(sim, (IMP)locspoof_no);
  Method acc = class_getInstanceMethod(cls, sel_registerName("isProducedByAccessory"));
  if (acc != (Method)0) method_setImplementation(acc, (IMP)locspoof_no);
}
