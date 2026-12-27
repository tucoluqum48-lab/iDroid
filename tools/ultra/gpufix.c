// SPDX-License-Identifier: GPL-3.0-or-later
// libidroid_gpufix.dylib - injected into apps (*). The reims-graphics Metal bundle
// shipped with iDroid's kept ios build has no -[RgfxTexture canGenerateMipmapLevels];
// the source has it under #if defined(__arm64__) but the built bundle predates it.
// QQ calls the selector in its camera / record / video-call paths and aborts with an
// unrecognized selector. Add the method (NO, as the source returns) when the bundle loads.

typedef void *id;
typedef void *SEL;
typedef void *Class;
typedef void *IMP;

extern Class objc_getClass(const char *name);
extern SEL sel_registerName(const char *name);
extern Class class_getInstanceMethod(Class cls, SEL name);
extern int class_addMethod(Class cls, SEL name, IMP imp, const char *types);
extern void _dyld_register_func_for_add_image(void (*func)(const void *header, long slide));

static int done;

static unsigned char canGenerateMipmapLevels(id self, SEL _cmd) {
  (void)self;
  (void)_cmd;
  return 0;
}

static void imageAdded(const void *header, long slide) {
  (void)header;
  (void)slide;
  if (done) return;
  Class cls = objc_getClass("RgfxTexture");
  if (!cls) return;
  SEL sel = sel_registerName("canGenerateMipmapLevels");
  if (!class_getInstanceMethod(cls, sel))
    class_addMethod(cls, sel, (IMP)canGenerateMipmapLevels, "B@:");
  done = 1;
}

__attribute__((constructor)) static void install(void) {
  _dyld_register_func_for_add_image(imageAdded);
  imageAdded(0, 0);
}
