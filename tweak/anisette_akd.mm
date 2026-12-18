// anisette_akd —— 注入 akd 的 tweak：把 anisette 供给改成从本机 127.0.0.1:6969 取
// 该服务由 apple-auth（本地 provision）提供 JSON（X-Apple-I-MD / -MD-M / -MD-RINFO …）

#import <Foundation/Foundation.h>
#import <objc/runtime.h>
#import <objc/message.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <string.h>
#include <stdlib.h>
#include <stdio.h>

static char *http_get(const char *path, size_t *outlen) {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return NULL;
    struct sockaddr_in a;
    memset(&a, 0, sizeof a);
    a.sin_family = AF_INET;
    a.sin_port = htons(6969);
    a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (connect(fd, (struct sockaddr *)&a, sizeof a) != 0) { close(fd); return NULL; }
    char req[256];
    int n = snprintf(req, sizeof req, "GET %s HTTP/1.0\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n", path);
    if (write(fd, req, n) <= 0) { close(fd); return NULL; }
    size_t cap = 8192, len = 0;
    char *buf = (char *)malloc(cap);
    if (!buf) { close(fd); return NULL; }
    ssize_t r;
    while ((r = read(fd, buf + len, cap - len - 1)) > 0) {
        len += (size_t)r;
        if (len + 1 >= cap) {
            if (cap > 65536) break;
            cap *= 2;
            char *nb = (char *)realloc(buf, cap);
            if (!nb) break;
            buf = nb;
        }
    }
    close(fd);
    buf[len] = 0;
    char *body = strstr(buf, "\r\n\r\n");
    if (body) {
        body += 4;
        size_t blen = len - (size_t)(body - buf);
        memmove(buf, body, blen + 1);
        len = blen;
    }
    if (outlen) *outlen = len;
    return buf;
}

static char *json_get(const char *json, const char *key) {
    char pat[128];
    snprintf(pat, sizeof pat, "\"%s\":\"", key);
    const char *p = strstr(json, pat);
    if (!p) return NULL;
    p += strlen(pat);
    const char *q = strchr(p, '"');
    if (!q) return NULL;
    size_t n = (size_t)(q - p);
    char *out = (char *)malloc(n + 1);
    if (!out) return NULL;
    memcpy(out, p, n);
    out[n] = 0;
    return out;
}

static id anisette_from_local(void) {
    size_t len = 0;
    char *json = http_get("/", &len);
    if (!json) return nil;
    char *md = json_get(json, "X-Apple-I-MD");
    char *mdm = json_get(json, "X-Apple-I-MD-M");
    char *rinfo = json_get(json, "X-Apple-I-MD-RINFO");
    free(json);
    if (!md || !mdm) { free(md); free(mdm); free(rinfo); return nil; }

    Class cls = objc_getClass("AKAnisetteData");
    if (!cls) { free(md); free(mdm); free(rinfo); return nil; }
    id obj = ((id (*)(id, SEL))objc_msgSend)((id)cls, sel_registerName("alloc"));
    obj = ((id (*)(id, SEL))objc_msgSend)(obj, sel_registerName("init"));
    if (!obj) { free(md); free(mdm); free(rinfo); return nil; }

    NSString *n_md = [NSString stringWithUTF8String:md];
    NSString *n_mdm = [NSString stringWithUTF8String:mdm];
    uint64_t rv = rinfo ? strtoull(rinfo, NULL, 10) : 0;
    ((void (*)(id, SEL, id))objc_msgSend)(obj, sel_registerName("setMachineID:"), n_mdm);
    ((void (*)(id, SEL, id))objc_msgSend)(obj, sel_registerName("setOneTimePassword:"), n_md);
    ((void (*)(id, SEL, unsigned long long))objc_msgSend)(obj, sel_registerName("setRoutingInfo:"), rv);

    free(md); free(mdm); free(rinfo);
    return obj;
}

static void (*orig_svc_fetch)(id, SEL, id, BOOL, void (^)(id, NSError *));
static void hook_svc_fetch(id self, SEL _cmd, id ctx, BOOL prov, void (^completion)(id, NSError *)) {
    if (completion) {
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id data = anisette_from_local();
            if (data) { completion(data, nil); return; }
            if (orig_svc_fetch) orig_svc_fetch(self, _cmd, ctx, prov, completion);
            else completion(nil, nil);
        });
        return;
    }
    if (orig_svc_fetch) orig_svc_fetch(self, _cmd, ctx, prov, completion);
}

static void (*orig_svc_prov)(id, SEL, id, void (^)(BOOL, NSError *));
static void hook_svc_prov(id self, SEL _cmd, id ctx, void (^completion)(BOOL, NSError *)) {
    if (completion) {
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id data = anisette_from_local();
            if (data) { completion(YES, nil); return; }
            if (orig_svc_prov) orig_svc_prov(self, _cmd, ctx, completion);
            else completion(NO, nil);
        });
        return;
    }
    if (orig_svc_prov) orig_svc_prov(self, _cmd, ctx, completion);
}

static void hook_method(Class cls, const char *selname, IMP repl, IMP *orig) {
    SEL sel = sel_registerName(selname);
    Method m = class_getInstanceMethod(cls, sel);
    if (m) {
        IMP prev = method_setImplementation(m, repl);
        if (orig && !*orig) *orig = prev;
        fprintf(stderr, "anisette_akd: hooked %s\n", selname);
    } else {
        fprintf(stderr, "anisette_akd: MISS %s\n", selname);
    }
}

__attribute__((constructor)) static void anisette_akd_init(void) {
    Class cls = objc_getClass("AKAnisetteProvisioningService");
    if (!cls) { fprintf(stderr, "anisette_akd: no AKAnisetteProvisioningService\n"); return; }
    hook_method(cls, "fetchAnisetteDataForContext:provisionIfNecessary:withCompletion:",
                (IMP)hook_svc_fetch, (IMP *)&orig_svc_fetch);
    hook_method(cls, "provisionAnisetteForContext:withCompletion:",
                (IMP)hook_svc_prov, (IMP *)&orig_svc_prov);
    fprintf(stderr, "anisette_akd: ready\n");
}
