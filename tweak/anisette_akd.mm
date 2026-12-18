// 最小探针：只写一行日志，验证 akd 里 dylib 的构造器到底跑没跑
#import <Foundation/Foundation.h>
#include <stdio.h>
#include <stdlib.h>

static void akd_log(const char *fmt, ...) {
    FILE *f = fopen("/private/var/tmp/anisette_akd.log", "a");
    if (!f) return;
    va_list ap; va_start(ap, fmt); vfprintf(f, fmt, ap); va_end(ap);
    fputc('\n', f); fclose(f);
}

__attribute__((constructor)) static void mini_init(void) {
    akd_log("mini ctor prog=%s", getprogname() ? getprogname() : "?");
}
