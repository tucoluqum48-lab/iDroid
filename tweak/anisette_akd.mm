// 探针：在 akd 中若 ctor 跑到，就主动触发 crash 以在 ikernel.log 留证
#import <Foundation/Foundation.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void akd_log(const char *fmt, ...) {
    FILE *f = fopen("/private/var/tmp/anisette_akd.log", "a");
    if (!f) return;
    va_list ap; va_start(ap, fmt); vfprintf(f, fmt, ap); va_end(ap);
    fputc('\n', f); fclose(f);
}

__attribute__((constructor)) static void probe_init(void) {
    const char *p = getprogname() ? getprogname() : "?";
    akd_log("mini ctor prog=%s", p);
    if (strcmp(p, "akd") == 0) {
        volatile int *z = (volatile int *)0;
        *z = 1;  // 故意崩溃，让 ikernel.log 记录 "guest fault ... akd ... loaded tweaks: anisette_akd.dylib"
    }
}
