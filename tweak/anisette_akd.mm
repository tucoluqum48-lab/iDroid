// anisette_akd —— 注入 akd 的 tweak：把 anisette 供给改成从本机 127.0.0.1:6969 取
// 该服务由 apple-auth（本地 provision）提供 JSON（X-Apple-I-MD / -MD-M / -MD-RINFO …）

#import <Foundation/Foundation.h>
#import <objc/runtime.h>
#import <objc/message.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <stdarg.h>

static void akd_log(const char *fmt, ...) {
    FILE *f = fopen("/private/var/tmp/anisette_akd.log", "a");
    if (!f) return;
    va_list ap;
    va_start(ap, fmt);
    vfprintf(f, fmt, ap);
    va_end(ap);
    fputc('\n', f);
    fclose(f);
}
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
    if (!json) { akd_log("http_get failed"); return nil; }
    akd_log("http_get ok %zu bytes", len);
    char *md = json_get(json, "X-Apple-I-MD");
    char *mdm = json_get(json, "X-Apple-I-MD-M");
    char *rinfo = json_get(json, "X-Apple-I-MD-RINFO");
    free(json);
    if (!md || !mdm) { akd_log("json missing md/mdm"); free(md); free(mdm); free(rinfo); return nil; }

    Class cls = objc_getClass("AKAnisetteData");
    if (!cls) { akd_log("no AKAnisetteData class"); free(md); free(mdm); free(rinfo); return nil; }
    id obj = ((id (*)(id, SEL))objc_msgSend)((id)cls, sel_registerName("alloc"));
    obj = ((id (*)(id, SEL))objc_msgSend)(obj, sel_registerName("init"));
    if (!obj) { akd_log("AKAnisetteData init failed"); free(md); free(mdm); free(rinfo); return nil; }

    NSString *n_md = [NSString stringWithUTF8String:md];
    NSString *n_mdm = [NSString stringWithUTF8String:mdm];
    uint64_t rv = rinfo ? strtoull(rinfo, NULL, 10) : 0;
    ((void (*)(id, SEL, id))objc_msgSend)(obj, sel_registerName("setMachineID:"), n_mdm);
    ((void (*)(id, SEL, id))objc_msgSend)(obj, sel_registerName("setOneTimePassword:"), n_md);
    ((void (*)(id, SEL, unsigned long long))objc_msgSend)(obj, sel_registerName("setRoutingInfo:"), rv);

    akd_log("built AKAnisetteData rinfo=%llu", (unsigned long long)rv);
    free(md); free(mdm); free(rinfo);
    return obj;
}

static void (*orig_svc_fetch)(id, SEL, id, BOOL, void (^)(id, NSError *));
static void hook_svc_fetch(id self, SEL _cmd, id ctx, BOOL prov, void (^completion)(id, NSError *)) {
    akd_log("hook_svc_fetch called completion=%p", completion);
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
    akd_log("hook_svc_prov called completion=%p", completion);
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


static void (*orig_svc_fetch_dev)(id, SEL, BOOL, id, void (^)(id, NSError *));
static void hook_svc_fetch_dev(id self, SEL _cmd, BOOL prov, id device, void (^completion)(id, NSError *)) {
    akd_log("hook_svc_fetch_dev called completion=%p", completion);
    if (completion) {
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id data = anisette_from_local();
            if (data) { completion(data, nil); return; }
            if (orig_svc_fetch_dev) orig_svc_fetch_dev(self, _cmd, prov, device, completion);
            else completion(nil, nil);
        });
        return;
    }
    if (orig_svc_fetch_dev) orig_svc_fetch_dev(self, _cmd, prov, device, completion);
}

static void (*orig_svc_prov_dev)(id, SEL, id, void (^)(BOOL, NSError *));
static void hook_svc_prov_dev(id self, SEL _cmd, id device, void (^completion)(BOOL, NSError *)) {
    akd_log("hook_svc_prov_dev called completion=%p", completion);
    if (completion) {
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id data = anisette_from_local();
            if (data) { completion(YES, nil); return; }
            if (orig_svc_prov_dev) orig_svc_prov_dev(self, _cmd, device, completion);
            else completion(NO, nil);
        });
        return;
    }
    if (orig_svc_prov_dev) orig_svc_prov_dev(self, _cmd, device, completion);
}

static void dump_methods(const char *cname) {
    Class c = objc_getClass(cname);
    if (!c) { akd_log("dump %s: nil", cname); return; }
    unsigned int count = 0;
    Method *ms = class_copyMethodList(c, &count);
    akd_log("dump %s: %u methods", cname, count);
    for (unsigned i = 0; i < count; i++) {
        akd_log("  %s", sel_getName(method_getName(ms[i])));
    }
    if (ms) free(ms);
}

static void hook_method(Class cls, const char *selname, IMP repl, IMP *orig) {
    SEL sel = sel_registerName(selname);
    Method m = class_getInstanceMethod(cls, sel);
    if (m) {
        IMP prev = method_setImplementation(m, repl);
        if (orig && !*orig) *orig = prev;
        akd_log("hooked %s", selname);
    } else {
        akd_log("MISS %s", selname);
    }
}





static void (*orig_native_fetch)(id, SEL, BOOL, void (^)(id, NSError *));
static void hook_native_fetch(id self, SEL _cmd, BOOL prov, void (^completion)(id, NSError *)) {
    akd_log("hook_native_fetch called prov=%d completion=%p", (int)prov, completion);
    if (completion) {
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id data = anisette_from_local();
            if (data) { completion(data, nil); return; }
            if (orig_native_fetch) orig_native_fetch(self, _cmd, prov, completion);
            else completion(nil, nil);
        });
        return;
    }
    if (orig_native_fetch) orig_native_fetch(self, _cmd, prov, completion);
}

static void (*orig_native_prov)(id, SEL, void (^)(NSError *));
static void hook_native_prov(id self, SEL _cmd, void (^completion)(NSError *)) {
    akd_log("hook_native_prov called completion=%p", completion);
    if (completion) {
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id data = anisette_from_local();
            if (data) { completion(nil); return; }
            if (orig_native_prov) orig_native_prov(self, _cmd, completion);
            else completion(nil);
        });
        return;
    }
    if (orig_native_prov) orig_native_prov(self, _cmd, completion);
}

static void hook_anisette_service_class(const char *nm) {
    Class ac = objc_getClass(nm);
    if (!ac) return;
    akd_log("hook %s", nm);
    hook_method(ac, "fetchAnisetteDataAndProvisionIfNecessary:withCompletion:",
                (IMP)hook_native_fetch, (IMP *)&orig_native_fetch);
    hook_method(ac, "provisionAnisetteWithCompletion:",
                (IMP)hook_native_prov, (IMP *)&orig_native_prov);
}



// 其余 service 方法的 log-only hook
static void (*orig_svc_legacy_dev)(id, SEL, id, id, id);
static void hook_svc_legacy_dev(id self, SEL _cmd, id dsid, id device, id completion) {
    akd_log("svc legacyAnisetteDataForDSID:device:completion: called");
    if (orig_svc_legacy_dev) orig_svc_legacy_dev(self, _cmd, dsid, device, completion);
}
static void (*orig_svc_sync_dev)(id, SEL, id, id, id);
static void hook_svc_sync_dev(id self, SEL _cmd, id sim, id device, id completion) {
    akd_log("svc syncAnisetteWithSIMData:device:completion: called");
    if (orig_svc_sync_dev) orig_svc_sync_dev(self, _cmd, sim, device, completion);
}
static void (*orig_svc_erase_dev)(id, SEL, id, id);
static void hook_svc_erase_dev(id self, SEL _cmd, id device, id completion) {
    akd_log("svc eraseAnisetteForDevice:completion: called");
    if (orig_svc_erase_dev) orig_svc_erase_dev(self, _cmd, device, completion);
}
static id build_baa_attestation(void) {
    id ani = anisette_from_local();
    if (!ani) return nil;
    Class baa = objc_getClass("AKBAAAttestationData");
    akd_log("build_baa: AKBAAAttestationData=%p", baa);
    if (!baa) {
        akd_log("build_baa: AKAttestationData=%p", objc_getClass("AKAttestationData"));
        return nil;
    }
    {
        unsigned int cnt = 0;
        Method *ms = class_copyMethodList(baa, &cnt);
        akd_log("AKBAAAttestationData methods: %u", cnt);
        for (unsigned i = 0; i < cnt; i++) akd_log("  %s", sel_getName(method_getName(ms[i])));
        free(ms);
    }
    id obj = ((id (*)(id, SEL))objc_msgSend)((id)baa, sel_registerName("alloc"));
    obj = ((id (*)(id, SEL))objc_msgSend)(obj, sel_registerName("init"));
    if (!obj) return nil;
    SEL upd = sel_registerName("updateFromAnisetteData:");
    BOOL hasUpd = ((BOOL (*)(id, SEL, SEL))objc_msgSend)(obj, sel_registerName("respondsToSelector:"), upd);
    akd_log("build_baa: updateFromAnisetteData responded=%d", (int)hasUpd);
    if (hasUpd) {
        ((void (*)(id, SEL, id))objc_msgSend)(obj, upd, ani);
    } else {
        ((void (*)(id, SEL, id))objc_msgSend)(obj, sel_registerName("setMachineID:"), ((id (*)(id, SEL))objc_msgSend)(ani, sel_registerName("machineID")));
        ((void (*)(id, SEL, id))objc_msgSend)(obj, sel_registerName("setOneTimePassword:"), ((id (*)(id, SEL))objc_msgSend)(ani, sel_registerName("oneTimePassword")));
        ((void (*)(id, SEL, unsigned long long))objc_msgSend)(obj, sel_registerName("setRoutingInfo:"), ((unsigned long long (*)(id, SEL))objc_msgSend)(ani, sel_registerName("routingInfo")));
    }
    SEL ex = sel_registerName("setClientOrHostExcludesBAA:");
    if (((BOOL (*)(id, SEL, SEL))objc_msgSend)(obj, sel_registerName("respondsToSelector:"), ex))
        ((void (*)(id, SEL, BOOL))objc_msgSend)(obj, ex, YES);
    NSString *d = [obj description];
    akd_log("build_baa: built %p desc=%s", obj, d ? [d UTF8String] : "(nil)");
    return obj;
}

static void (*orig_svc_att_data)(id, SEL, id, id);
static void hook_svc_att_data(id self, SEL _cmd, id data, id completion) {
    akd_log("svc attestationDataForRequestData:completion: called completion=%p", completion);
    if (completion) {
        void (^cb)(id, NSError *) = (void (^)(id, NSError *))completion;
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id baa = build_baa_attestation();
            if (baa) { cb(baa, nil); return; }
            if (orig_svc_att_data) orig_svc_att_data(self, _cmd, data, cb);
            else cb(nil, nil);
        });
        return;
    }
    if (orig_svc_att_data) orig_svc_att_data(self, _cmd, data, completion);
}
static void (*orig_svc_signed_headers)(id, SEL, id);
static void hook_svc_signed_headers(id self, SEL _cmd, id completion) {
    akd_log("svc fetchSignedDeviceInfoHeadersWithCompletion: called");
    if (orig_svc_signed_headers) orig_svc_signed_headers(self, _cmd, completion);
}
static void (*orig_svc_reset_id)(id, SEL, id);
static void hook_svc_reset_id(id self, SEL _cmd, id completion) {
    akd_log("svc resetDeviceIdentityWithCompletion: called");
    if (orig_svc_reset_id) orig_svc_reset_id(self, _cmd, completion);
}
static void (*orig_svc_set_time)(id, SEL, id, id);
static void hook_svc_set_time(id self, SEL _cmd, id t, id completion) {
    akd_log("svc setTimeAdjustmentWithServerTime:completion: called");
    if (orig_svc_set_time) orig_svc_set_time(self, _cmd, t, completion);
}


// controller 的私有带下划线版本 + 其余 log-only
static void (*orig_apc_fetch_comp_u)(id, SEL, BOOL, void (^)(id, NSError *));
static void hook_apc_fetch_comp_u(id self, SEL _cmd, BOOL prov, void (^completion)(id, NSError *)) {
    akd_log("hook_apc_fetch_comp_u called");
    if (completion) {
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id data = anisette_from_local();
            if (data) { completion(data, nil); return; }
            if (orig_apc_fetch_comp_u) orig_apc_fetch_comp_u(self, _cmd, prov, completion);
            else completion(nil, nil);
        });
        return;
    }
    if (orig_apc_fetch_comp_u) orig_apc_fetch_comp_u(self, _cmd, prov, completion);
}
static id (*orig_apc_fetch_err_u)(id, SEL, BOOL, NSError **);
static id hook_apc_fetch_err_u(id self, SEL _cmd, BOOL prov, NSError **error) {
    akd_log("hook_apc_fetch_err_u called");
    id data = anisette_from_local();
    if (data) return data;
    if (orig_apc_fetch_err_u) return orig_apc_fetch_err_u(self, _cmd, prov, error);
    return nil;
}
static void (*orig_apc_prov_comp)(id, SEL, id);
static void hook_apc_prov_comp(id self, SEL _cmd, id completion) {
    akd_log("apc provisionWithCompletion called");
    if (orig_apc_prov_comp) orig_apc_prov_comp(self, _cmd, completion);
}
static void (*orig_apc_sync_comp)(id, SEL, id, id);
static void hook_apc_sync_comp(id self, SEL _cmd, id sim, id completion) {
    akd_log("apc syncWithSIMData called");
    if (orig_apc_sync_comp) orig_apc_sync_comp(self, _cmd, sim, completion);
}
static void (*orig_apc_erase_comp)(id, SEL, id);
static void hook_apc_erase_comp(id self, SEL _cmd, id completion) {
    akd_log("apc eraseWithCompletion called");
    if (orig_apc_erase_comp) orig_apc_erase_comp(self, _cmd, completion);
}
static void (*orig_apc_att_data)(id, SEL, id, id);
static void hook_apc_att_data(id self, SEL _cmd, id data, id completion) {
    akd_log("apc attestationDataForRequestData:completion: called");
    if (orig_apc_att_data) orig_apc_att_data(self, _cmd, data, completion);
}
static void (*orig_apc_reset_id)(id, SEL, id);
static void hook_apc_reset_id(id self, SEL _cmd, id completion) {
    akd_log("apc resetDeviceIdentityWithCompletion called");
    if (orig_apc_reset_id) orig_apc_reset_id(self, _cmd, completion);
}
static void (*orig_apc_signed_hdr)(id, SEL, id);
static void hook_apc_signed_hdr(id self, SEL _cmd, id completion) {
    akd_log("apc fetchSignedDeviceInfoHeadersWithCompletion called");
    if (orig_apc_signed_hdr) orig_apc_signed_hdr(self, _cmd, completion);
}


static void (*orig_svc_att_dev)(id, SEL, id, id, id);
static void hook_svc_att_dev(id self, SEL _cmd, id device, id req, id completion) {
    akd_log("svc attestationDataForDevice:withRequest:completion: called");
    if (completion) {
        void (^cb)(id, NSError *) = (void (^)(id, NSError *))completion;
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id baa = build_baa_attestation();
            if (baa) { cb(baa, nil); return; }
            if (orig_svc_att_dev) orig_svc_att_dev(self, _cmd, device, req, cb);
            else cb(nil, nil);
        });
        return;
    }
    if (orig_svc_att_dev) orig_svc_att_dev(self, _cmd, device, req, completion);
}
static void (*orig_svc_att_data_u)(id, SEL, id, id);
static void hook_svc_att_data_u(id self, SEL _cmd, id data, id completion) {
    akd_log("svc _attestationDataForRequestData:completion: called");
    if (completion) {
        void (^cb)(id, NSError *) = (void (^)(id, NSError *))completion;
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id baa = build_baa_attestation();
            if (baa) { cb(baa, nil); return; }
            if (orig_svc_att_data_u) orig_svc_att_data_u(self, _cmd, data, cb);
            else cb(nil, nil);
        });
        return;
    }
    if (orig_svc_att_data_u) orig_svc_att_data_u(self, _cmd, data, completion);
}
static void (*orig_svc_refresh_baa)(id, SEL, id);
static void hook_svc_refresh_baa(id self, SEL _cmd, id completion) {
    akd_log("svc refreshBAADeviceTokenWithCompletion called");
    if (orig_svc_refresh_baa) orig_svc_refresh_baa(self, _cmd, completion);
}


static void set_ci(NSMutableDictionary *m, NSString *key, id val) {
    NSString *found = nil;
    for (id k in m) {
        if ([k isKindOfClass:[NSString class]] && [(NSString *)k caseInsensitiveCompare:key] == NSOrderedSame) { found = (NSString *)k; break; }
    }
    if (found) m[found] = val; else m[key] = val;
}

static id (*orig_aia_req)(id, SEL, id, id, id, id, id, id, id, id);
static id hook_aia_req(id self, SEL _cmd, id url, id data, id ci, id pci, id cci, id team, id cid, id hdrs) {
    NSString *us = nil;
    if (url) {
        if ([url isKindOfClass:[NSURL class]]) us = [(NSURL *)url absoluteString];
        else us = [url description];
    }
    NSString *ds = data ? [data description] : nil;
    NSString *hs = hdrs ? [hdrs description] : nil;
    akd_log("AIASSession req url=%s\n  data=%s\n  hdrs=%s\n  clientInfo=%s", us ? [us UTF8String] : "(nil)", ds ? [ds UTF8String] : "(nil)", hs ? [hs UTF8String] : "(nil)", ci ? [[ci description] UTF8String] : "(nil)");

    id effData = data, effCi = ci, effHdrs = hdrs;
    const char *us_c = us ? [us UTF8String] : NULL;
    if (us_c && strstr(us_c, "gsa.apple.com")) {
        size_t jlen = 0;
        char *json = http_get("/", &jlen);
        if (json) {
            char *ci_c = json_get(json, "X-MMe-Client-Info");
            char *did_c = json_get(json, "X-Mme-Device-Id");
            if (ci_c && did_c) {
                NSString *ci_s = [NSString stringWithUTF8String:ci_c];
                NSString *did_s = [NSString stringWithUTF8String:did_c];
                char *md_c = json_get(json, "X-Apple-I-MD");
                char *mdm_c = json_get(json, "X-Apple-I-MD-M");
                char *lu_c = json_get(json, "X-Apple-I-MD-LU");
                char *ri_c = json_get(json, "X-Apple-I-MD-RINFO");
                NSString *md_s = md_c ? [NSString stringWithUTF8String:md_c] : nil;
                NSString *mdm_s = mdm_c ? [NSString stringWithUTF8String:mdm_c] : nil;
                NSString *lu_s = lu_c ? [NSString stringWithUTF8String:lu_c] : nil;
                NSNumber *ri_n = [NSNumber numberWithUnsignedLongLong:(ri_c ? strtoull(ri_c, NULL, 10) : 0ULL)];
                effCi = ci_s;
                NSString *k_ci = [NSString stringWithUTF8String:"X-MMe-Client-Info"];
                NSString *k_did = [NSString stringWithUTF8String:"X-Mme-Device-Id"];
                NSString *k_cpd = [NSString stringWithUTF8String:"cpd"];
                NSMutableDictionary *mh = hdrs && [hdrs isKindOfClass:[NSDictionary class]]
                    ? [hdrs mutableCopy] : [NSMutableDictionary dictionary];
                set_ci(mh, k_ci, ci_s);
                set_ci(mh, k_did, did_s);
                if (md_s) set_ci(mh, [NSString stringWithUTF8String:"X-Apple-I-MD"], md_s);
                if (mdm_s) set_ci(mh, [NSString stringWithUTF8String:"X-Apple-I-MD-M"], mdm_s);
                if (lu_s) set_ci(mh, [NSString stringWithUTF8String:"X-Apple-I-MD-LU"], lu_s);
                if (ri_c) set_ci(mh, [NSString stringWithUTF8String:"X-Apple-I-MD-RINFO"], ri_n);
                effHdrs = mh;
                if (data && [data isKindOfClass:[NSDictionary class]]) {
                    NSDictionary *dd = (NSDictionary *)data;
                    id cpd = [dd objectForKey:k_cpd];
                    if (cpd && [cpd isKindOfClass:[NSDictionary class]]) {
                        NSMutableDictionary *md = [dd mutableCopy];
                        NSMutableDictionary *mc = [(NSDictionary *)cpd mutableCopy];
                        set_ci(mc, k_did, did_s);
                        set_ci(mc, k_ci, ci_s);
                        if (md_s) set_ci(mc, [NSString stringWithUTF8String:"X-Apple-I-MD"], md_s);
                        if (mdm_s) set_ci(mc, [NSString stringWithUTF8String:"X-Apple-I-MD-M"], mdm_s);
                        if (lu_s) set_ci(mc, [NSString stringWithUTF8String:"X-Apple-I-MD-LU"], lu_s);
                        if (ri_c) set_ci(mc, [NSString stringWithUTF8String:"X-Apple-I-MD-RINFO"], ri_n);
                        [md setObject:mc forKey:k_cpd];
                        effData = md;
                    }
                }
                akd_log("AIA aligned gsa identity ci=%s did=%s", ci_c, did_c);
                free(md_c); free(mdm_c); free(lu_c); free(ri_c);
            }
            free(ci_c); free(did_c); free(json);
        }
    }
    if (orig_aia_req) return orig_aia_req(self, _cmd, url, effData, effCi, pci, cci, team, cid, effHdrs);
    return nil;
}

static void (*orig_aia_didrecv)(id, SEL, id, id, id);
static void hook_aia_didrecv(id self, SEL _cmd, id session, id task, id data) {
    NSUInteger len = [data respondsToSelector:@selector(length)] ? [data length] : 0;
    const char *bytes = [data respondsToSelector:@selector(bytes)] ? (const char *)[data bytes] : NULL;
    akd_log("AIA recv data len=%lu str=%.*s", (unsigned long)len, bytes ? (int)(len > 1500 ? 1500 : len) : 0, bytes ? bytes : "");
    if (orig_aia_didrecv) orig_aia_didrecv(self, _cmd, session, task, data);
}

static void (*orig_auth_ctx)(id, SEL, id, id);
static void hook_auth_ctx(id self, SEL _cmd, id ctx, id completion) {
    NSString *desc = ctx ? [ctx description] : nil;
    akd_log("hook_auth_ctx called ctx=%s", desc ? [desc UTF8String] : "?");
    if (completion && orig_auth_ctx) {
        void (^cb)(id, NSError *) = (void (^)(id, NSError *))completion;
        void (^wrapped)(id, NSError *) = ^(id result, NSError *err) {
            NSString *ui = err ? [err.userInfo description] : nil;
            akd_log("auth completion result=%p err=%p domain=%s code=%ld desc=%s userInfo=%s", result, err,
                    err && err.domain ? [err.domain UTF8String] : "(nil)",
                    err ? (long)err.code : 0,
                    err && err.localizedDescription ? [err.localizedDescription UTF8String] : "(nil)",
                    ui ? [ui UTF8String] : "(nil)");
            cb(result, err);
        };
        orig_auth_ctx(self, _cmd, ctx, wrapped);
        return;
    }
    if (orig_auth_ctx) orig_auth_ctx(self, _cmd, ctx, completion);
}
static void (*orig_auth_ctx_u)(id, SEL, id, id);
static void hook_auth_ctx_u(id self, SEL _cmd, id ctx, id completion) {
    NSString *desc = ctx ? [ctx description] : nil;
    akd_log("hook_auth_ctx_u called ctx=%s", desc ? [desc UTF8String] : "?");
    if (completion && orig_auth_ctx_u) {
        void (^cb)(id, NSError *) = (void (^)(id, NSError *))completion;
        void (^wrapped)(id, NSError *) = ^(id result, NSError *err) {
            akd_log("auth_u completion result=%p err=%p domain=%s code=%ld desc=%s", result, err,
                    err && err.domain ? [err.domain UTF8String] : "(nil)",
                    err ? (long)err.code : 0,
                    err && err.localizedDescription ? [err.localizedDescription UTF8String] : "(nil)");
            cb(result, err);
        };
        orig_auth_ctx_u(self, _cmd, ctx, wrapped);
        return;
    }
    if (orig_auth_ctx_u) orig_auth_ctx_u(self, _cmd, ctx, completion);
}

static id (*orig_svc_data_dev)(id, SEL, id, BOOL);
static id hook_svc_data_dev(id self, SEL _cmd, id device, BOOL prov) {
    akd_log("hook_svc_data_dev called prov=%d", (int)prov);
    id data = anisette_from_local();
    if (data) return data;
    if (orig_svc_data_dev) return orig_svc_data_dev(self, _cmd, device, prov);
    return nil;
}

static void (*orig_svc_fetch_dev_u)(id, SEL, BOOL, id, void (^)(id, NSError *));
static void hook_svc_fetch_dev_u(id self, SEL _cmd, BOOL prov, id device, void (^completion)(id, NSError *)) {
    akd_log("hook_svc_fetch_dev_u called completion=%p", completion);
    if (completion) {
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id data = anisette_from_local();
            if (data) { completion(data, nil); return; }
            if (orig_svc_fetch_dev_u) orig_svc_fetch_dev_u(self, _cmd, prov, device, completion);
            else completion(nil, nil);
        });
        return;
    }
    if (orig_svc_fetch_dev_u) orig_svc_fetch_dev_u(self, _cmd, prov, device, completion);
}

static void (*orig_svc_gen_headers)(id, SEL, id, id, id);
static void hook_svc_gen_headers(id self, SEL _cmd, id req, id ctx, id completion) {
    akd_log("hook_svc_gen_headers called");
    if (orig_svc_gen_headers) orig_svc_gen_headers(self, _cmd, req, ctx, completion);
}

static void (*orig_svc_absinthe)(id, SEL, id, id);
static void hook_svc_absinthe(id self, SEL _cmd, id data, id completion) {
    akd_log("hook_svc_absinthe called");
    if (orig_svc_absinthe) orig_svc_absinthe(self, _cmd, data, completion);
}

static id (*orig_apc_data_err)(id, SEL, NSError **);
static id hook_apc_data_err(id self, SEL _cmd, NSError **error) {
    akd_log("hook_apc_data_err called");
    id data = anisette_from_local();
    if (data) return data;
    if (orig_apc_data_err) return orig_apc_data_err(self, _cmd, error);
    return nil;
}

static void (*orig_apc_data_comp)(id, SEL, void (^)(id, NSError *));
static void hook_apc_data_comp(id self, SEL _cmd, void (^completion)(id, NSError *)) {
    akd_log("hook_apc_data_comp called");
    if (completion) {
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id data = anisette_from_local();
            if (data) { completion(data, nil); return; }
            if (orig_apc_data_comp) orig_apc_data_comp(self, _cmd, completion);
            else completion(nil, nil);
        });
        return;
    }
    if (orig_apc_data_comp) orig_apc_data_comp(self, _cmd, completion);
}

static id (*orig_apc_fetch_err)(id, SEL, BOOL, NSError **);
static id hook_apc_fetch_err(id self, SEL _cmd, BOOL prov, NSError **error) {
    akd_log("hook_apc_fetch_err called");
    id data = anisette_from_local();
    if (data) return data;
    if (orig_apc_fetch_err) return orig_apc_fetch_err(self, _cmd, prov, error);
    return nil;
}

static void (*orig_apc_fetch_comp)(id, SEL, BOOL, void (^)(id, NSError *));
static void hook_apc_fetch_comp(id self, SEL _cmd, BOOL prov, void (^completion)(id, NSError *)) {
    akd_log("hook_apc_fetch_comp called");
    if (completion) {
        dispatch_async(dispatch_get_global_queue(0, 0), ^{
            id data = anisette_from_local();
            if (data) { completion(data, nil); return; }
            if (orig_apc_fetch_comp) orig_apc_fetch_comp(self, _cmd, prov, completion);
            else completion(nil, nil);
        });
        return;
    }
    if (orig_apc_fetch_comp) orig_apc_fetch_comp(self, _cmd, prov, completion);
}

static void dump_types(const char *cname) {
    Class c = objc_getClass(cname);
    if (!c) { akd_log("dump_types %s: nil", cname); return; }
    unsigned int count = 0;
    Method *ms = class_copyMethodList(c, &count);
    akd_log("dump_types %s: %u", cname, count);
    for (unsigned i = 0; i < count; i++) {
        akd_log("  T %s %s", sel_getName(method_getName(ms[i])), method_getTypeEncoding(ms[i]));
    }
    if (ms) free(ms);
}


static void list_anisette_classes(void) {
    int n = objc_getClassList(NULL, 0);
    if (n <= 0) { akd_log("objc_getClassList 0"); return; }
    Class *buf = (Class *)malloc(sizeof(Class) * (size_t)n);
    if (!buf) return;
    int m = objc_getClassList(buf, n);
    akd_log("class list: %d classes", m);
    for (int i = 0; i < m; i++) {
        const char *nm = class_getName(buf[i]);
        if (nm && (strstr(nm, "Anisette") || strstr(nm, "anisette"))) akd_log("class: %s", nm);
        if (nm && (strstr(nm, "AIA") || strstr(nm, "AuthSupport"))) akd_log("aiaclass: %s", nm);
    }
    free(buf);
}




static id gsa_align_request(id req, NSData *bd) {
    if (!req) return nil;
    NSString *us = [(NSURLRequest *)req URL].absoluteString;
    const char *us_c = us ? [us UTF8String] : NULL;
    if (!us_c || !strstr(us_c, "gsa.apple.com")) return nil;
    size_t jlen = 0;
    char *json = http_get("/", &jlen);
    if (!json) return nil;
    char *ci_c = json_get(json, "X-MMe-Client-Info");
    char *did_c = json_get(json, "X-Mme-Device-Id");
    char *md_c = json_get(json, "X-Apple-I-MD");
    char *mdm_c = json_get(json, "X-Apple-I-MD-M");
    char *lu_c = json_get(json, "X-Apple-I-MD-LU");
    char *ri_c = json_get(json, "X-Apple-I-MD-RINFO");
    if (!ci_c || !did_c) { free(ci_c); free(did_c); free(md_c); free(mdm_c); free(lu_c); free(ri_c); free(json); return nil; }
    NSMutableURLRequest *mr = [(NSURLRequest *)req mutableCopy];
    if (bd) {
        [bd writeToFile:[NSString stringWithUTF8String:"/private/var/tmp/gsa_req.bin"] atomically:YES];
    }
    [mr setValue:[NSString stringWithUTF8String:ci_c] forHTTPHeaderField:[NSString stringWithUTF8String:"X-MMe-Client-Info"]];
    [mr setValue:[NSString stringWithUTF8String:did_c] forHTTPHeaderField:[NSString stringWithUTF8String:"X-Mme-Device-Id"]];
    if (md_c) [mr setValue:[NSString stringWithUTF8String:md_c] forHTTPHeaderField:[NSString stringWithUTF8String:"X-Apple-I-MD"]];
    if (mdm_c) [mr setValue:[NSString stringWithUTF8String:mdm_c] forHTTPHeaderField:[NSString stringWithUTF8String:"X-Apple-I-MD-M"]];
    if (lu_c) [mr setValue:[NSString stringWithUTF8String:lu_c] forHTTPHeaderField:[NSString stringWithUTF8String:"X-Apple-I-MD-LU"]];
    if (ri_c) [mr setValue:[NSString stringWithUTF8String:ri_c] forHTTPHeaderField:[NSString stringWithUTF8String:"X-Apple-I-MD-RINFO"]];
    if (bd) {
        NSError *err = nil;
        id pl = [NSPropertyListSerialization propertyListWithData:bd options:NSPropertyListMutableContainersAndLeaves format:NULL error:&err];
        if (pl && [pl isKindOfClass:[NSDictionary class]]) {
            NSMutableDictionary *root = (NSMutableDictionary *)pl;
            NSString *kreq = [NSString stringWithUTF8String:"Request"];
            NSMutableDictionary *rqm = [root objectForKey:kreq];
            if (rqm && [rqm isKindOfClass:[NSDictionary class]]) {
                NSString *kcpd = [NSString stringWithUTF8String:"cpd"];
                NSMutableDictionary *mc = [rqm objectForKey:kcpd];
                if (mc && [mc isKindOfClass:[NSDictionary class]]) {
                    NSMutableDictionary *mc2 = [mc mutableCopy];
                    NSString *kci = [NSString stringWithUTF8String:"X-MMe-Client-Info"];
                    NSString *kdid = [NSString stringWithUTF8String:"X-Mme-Device-Id"];
                    set_ci(mc2, kci, [NSString stringWithUTF8String:ci_c]);
                    set_ci(mc2, kdid, [NSString stringWithUTF8String:did_c]);
                    if (md_c) set_ci(mc2, [NSString stringWithUTF8String:"X-Apple-I-MD"], [NSString stringWithUTF8String:md_c]);
                    if (mdm_c) set_ci(mc2, [NSString stringWithUTF8String:"X-Apple-I-MD-M"], [NSString stringWithUTF8String:mdm_c]);
                    if (lu_c) set_ci(mc2, [NSString stringWithUTF8String:"X-Apple-I-MD-LU"], [NSString stringWithUTF8String:lu_c]);
                    if (ri_c) set_ci(mc2, [NSString stringWithUTF8String:"X-Apple-I-MD-RINFO"], [NSNumber numberWithUnsignedLongLong:strtoull(ri_c, NULL, 10)]);
                    [rqm setObject:mc2 forKey:kcpd];
                    NSData *nd = [NSPropertyListSerialization dataWithPropertyList:root format:NSPropertyListXMLFormat_v1_0 options:0 error:NULL];
                    if (nd) [mr setHTTPBody:nd];
                }
            }
        }
    }
    free(ci_c); free(did_c); free(md_c); free(mdm_c); free(lu_c); free(ri_c); free(json);
    akd_log("NSURLSession aligned gsa request");
    return mr;
}

static id (*orig_nsurl_dt_req_comp)(id, SEL, id, id);
static id hook_nsurl_dt_req_comp(id self, SEL _cmd, id req, id completion) {
    NSString *us = nil; NSData *bd = nil;
    if (req) {
        us = [(NSURLRequest *)req URL].absoluteString;
        bd = [(NSURLRequest *)req HTTPBody];
    }
    id sendReq = req;
    if (req && !bd) {
        NSInputStream *st = [(NSURLRequest *)req HTTPBodyStream];
        if (st) {
            [st open];
            NSMutableData *md = [NSMutableData data];
            uint8_t buf[2048];
            NSInteger nn;
            while ((nn = [st read:buf maxLength:sizeof buf]) > 0) [md appendBytes:buf length:(NSUInteger)nn];
            [st close];
            bd = md;
            NSMutableURLRequest *m2 = [(NSURLRequest *)req mutableCopy];
            [m2 setHTTPBody:md];
            sendReq = m2;
        }
    }
    const char *body = bd ? (const char *)[bd bytes] : NULL;
    NSUInteger blen = bd ? [bd length] : 0;
    NSString *hs = req ? [[(NSURLRequest *)req allHTTPHeaderFields] description] : nil;
    akd_log("NSURLSession req url=%s blen=%lu body=%.*s\n  hdrs=%s", us ? [us UTF8String] : "(nil)",
            (unsigned long)blen, (int)(blen > 600 ? 600 : blen), body ? body : "", hs ? [hs UTF8String] : "(nil)");
    { id al = gsa_align_request(sendReq, bd); if (al) sendReq = al; }
    id wrapped = completion;
    if (completion) {
        void (^cb)(id, id, id) = (void (^)(id, id, id))completion;
        NSString *us2 = us;
        void (^w)(id, id, id) = ^(id data, id resp, id err) {
            NSData *d = data ? (NSData *)data : nil;
            NSUInteger dl = d ? [d length] : 0;
            const char *db = d ? (const char *)[d bytes] : NULL;
            NSInteger st = 0;
            if (resp) { st = [(NSHTTPURLResponse *)resp statusCode]; }
            akd_log("NSURLSession resp url=%s status=%ld len=%lu", us2 ? [us2 UTF8String] : "(nil)",
                    (long)st, (unsigned long)dl);
            if (d && us2) {
                NSString *needle = [NSString stringWithUTF8String:"appleid/account"];
                if ([us2 rangeOfString:needle].location != NSNotFound || [us2 rangeOfString:[NSString stringWithUTF8String:"gsa.apple.com"]].location != NSNotFound) {
                    NSString *path = [NSString stringWithUTF8String:"/private/var/tmp/gsa_resp.bin"];
                    [d writeToFile:path atomically:YES];
                    akd_log("NSURLSession saved gsa resp to %s", [path UTF8String]);
                }
            }
            cb(data, resp, err);
        };
        wrapped = w;
    }
    if (orig_nsurl_dt_req_comp) return orig_nsurl_dt_req_comp(self, _cmd, sendReq, wrapped);
    return nil;
}

static id (*orig_nsurl_dt_req)(id, SEL, id);
static id hook_nsurl_dt_req(id self, SEL _cmd, id req) {
    NSString *us = nil; NSData *bd = nil;
    if (req) {
        us = [(NSURLRequest *)req URL].absoluteString;
        bd = [(NSURLRequest *)req HTTPBody];
    }
    id sendReq = req;
    if (req && !bd) {
        NSInputStream *st = [(NSURLRequest *)req HTTPBodyStream];
        if (st) {
            [st open];
            NSMutableData *md = [NSMutableData data];
            uint8_t buf[2048];
            NSInteger nn;
            while ((nn = [st read:buf maxLength:sizeof buf]) > 0) [md appendBytes:buf length:(NSUInteger)nn];
            [st close];
            bd = md;
            NSMutableURLRequest *m2 = [(NSURLRequest *)req mutableCopy];
            [m2 setHTTPBody:md];
            sendReq = m2;
        }
    }
    const char *body = bd ? (const char *)[bd bytes] : NULL;
    NSUInteger blen = bd ? [bd length] : 0;
    NSString *hs = req ? [[(NSURLRequest *)req allHTTPHeaderFields] description] : nil;
    akd_log("NSURLSession req(2) url=%s blen=%lu body=%.*s\n  hdrs=%s", us ? [us UTF8String] : "(nil)",
            (unsigned long)blen, (int)(blen > 600 ? 600 : blen), body ? body : "", hs ? [hs UTF8String] : "(nil)");
    { id al = gsa_align_request(sendReq, bd); if (al) sendReq = al; }
    if (orig_nsurl_dt_req) return orig_nsurl_dt_req(self, _cmd, sendReq);
    return nil;
}

static void scan_age_classes(void) {
    int n = objc_getClassList(NULL, 0);
    if (n <= 0) return;
    Class *buf = (Class *)malloc(sizeof(Class) * (size_t)n);
    if (!buf) return;
    int m = objc_getClassList(buf, n);
    int dumped = 0;
    for (int i = 0; i < m; i++) {
        const char *nm = class_getName(buf[i]);
        if (nm && strstr(nm, "AgeRange")) {
            akd_log("ageclass: %s", nm);
            if (dumped < 4) { dump_types(nm); dumped++; }
        }
    }
    free(buf);
}



static void (*orig_fetch_ci)(id, SEL, unsigned long long, BOOL, id);
static void hook_fetch_ci(id self, SEL _cmd, unsigned long long reason, BOOL hasEx, id completion) {
    const char *cn = object_getClassName(self);
    akd_log("fetchClientIdentity called %s reason=%llu hasExisting=%d completion=%p", cn ? cn : "?", reason, (int)hasEx, completion);
    if (orig_fetch_ci) orig_fetch_ci(self, _cmd, reason, hasEx, completion);
}


static void (*orig_rcin)(id, SEL);
static void hook_rcin(id self, SEL _cmd) {
    akd_log("aps requestConnectionIfNeeded called");
    if (orig_rcin) orig_rcin(self, _cmd);
}
static BOOL (*orig_connstream)(id, SEL, long long);
static BOOL hook_connstream(id self, SEL _cmd, long long pref) {
    BOOL r = orig_connstream ? orig_connstream(self, _cmd, pref) : NO;
    akd_log("aps _connectStreamWithInterfacePreference pref=%lld orig=%d -> force YES", pref, (int)r);
    return YES;
}
static BOOL (*orig_shouldconn)(id, SEL, long long);
static BOOL hook_shouldconn(id self, SEL _cmd, long long iface) {
    BOOL r = orig_shouldconn ? orig_shouldconn(self, _cmd, iface) : NO;
    akd_log("APSCourierConnection shouldConnectOnInterface iface=%lld -> %d", iface, (int)r);
    return r;
}
static void (*orig_connfail)(id, SEL, long long, BOOL, unsigned int, id);
static void hook_connfail(id self, SEL _cmd, long long iface, BOOL force, unsigned int reason, id err) {
    NSString *es = err ? [err description] : nil;
    akd_log("aps conn failure iface=%lld force=%d reason=%u err=%s", iface, (int)force, reason, es ? [es UTF8String] : "(nil)");
    SEL jd = sel_registerName("JSONDebugState");
    if (((BOOL (*)(id, SEL, SEL))objc_msgSend)(self, sel_registerName("respondsToSelector:"), jd)) {
        id js = ((id (*)(id, SEL))objc_msgSend)(self, jd);
        NSString *jss = js ? [js description] : nil;
        akd_log("connfail JSONDebugState=%s", jss ? [jss UTF8String] : "(nil)");
    }
    SEL ch = sel_registerName("connectionHistory");
    if (((BOOL (*)(id, SEL, SEL))objc_msgSend)(self, sel_registerName("respondsToSelector:"), ch)) {
        id hv = ((id (*)(id, SEL))objc_msgSend)(self, ch);
        NSString *hvs = hv ? [hv description] : nil;
        akd_log("connfail connectionHistory=%s", hvs ? [hvs UTF8String] : "(nil)");
    }
    if (orig_connfail) orig_connfail(self, _cmd, iface, force, reason, err);
}
static void (*orig_connected)(id, SEL, id, id, BOOL, BOOL, long long);
static void hook_connected(id self, SEL _cmd, id conn, id ctx, BOOL packed, BOOL sec, long long iface) {
    akd_log("aps courierConnectionHasConnected conn=%p iface=%lld", conn, iface);
    if (orig_connected) orig_connected(self, _cmd, conn, ctx, packed, sec, iface);
}


static id (*orig_public_token)(id, SEL);
static id hook_public_token(id self, SEL _cmd) {
    id r = orig_public_token ? orig_public_token(self, _cmd) : nil;
    NSUInteger len = (r && [r respondsToSelector:@selector(length)]) ? [(NSData *)r length] : 0;
    BOOL conn = NO, hasid = NO;
    SEL s1 = sel_registerName("isConnected");
    if (((BOOL (*)(id, SEL, SEL))objc_msgSend)(self, sel_registerName("respondsToSelector:"), s1))
        conn = ((BOOL (*)(id, SEL))objc_msgSend)(self, s1);
    SEL s2 = sel_registerName("hasIdentity");
    if (((BOOL (*)(id, SEL, SEL))objc_msgSend)(self, sel_registerName("respondsToSelector:"), s2))
        hasid = ((BOOL (*)(id, SEL))objc_msgSend)(self, s2);
    akd_log("APSConnection publicToken -> %p len=%lu isConnected=%d hasIdentity=%d", r, (unsigned long)len, (int)conn, (int)hasid);
    if (!r) {
        unsigned char buf[32];
        for (int i = 0; i < 32; i++) buf[i] = (unsigned char)(0x41 + (i % 26));
        r = [NSData dataWithBytes:buf length:32];
        akd_log("APSConnection publicToken -> FAKE len=32 %p", r);
    }
    return r;
}

static void list_aps_class_names(void) {
    int n = objc_getClassList(NULL, 0);
    if (n <= 0) return;
    Class *buf = (Class *)malloc(sizeof(Class) * (size_t)n);
    if (!buf) return;
    int m = objc_getClassList(buf, n);
    int hits = 0;
    for (int i = 0; i < m; i++) {
        const char *cn = class_getName(buf[i]);
        if (cn && strstr(cn, "APS") && hits < 120) { akd_log("apscn %s", cn); hits++; }
    }
    free(buf);
    akd_log("apscn hits=%d", hits);
}



static BOOL (*orig_sysready)(id, SEL);
static BOOL hook_sysready(id self, SEL _cmd) { BOOL r = orig_sysready ? orig_sysready(self, _cmd) : NO; akd_log("APSDaemon _systemIsReady orig=%d -> force YES", (int)r); return YES; }
static void (*orig_received_client)(id, SEL);
static void hook_received_client(id self, SEL _cmd) { akd_log("APSDaemon receivedClientConnection called"); if (orig_received_client) orig_received_client(self, _cmd); }
static void (*orig_enable_all)(id, SEL);
static void hook_enable_all(id self, SEL _cmd) { akd_log("APSDaemon _enableAllCouriers called"); if (orig_enable_all) orig_enable_all(self, _cmd); }
static void (*orig_req_conns)(id, SEL);
static void hook_req_conns(id self, SEL _cmd) { akd_log("APSDaemon requestCourierConnections called"); if (orig_req_conns) orig_req_conns(self, _cmd); }
static id (*orig_create_courier)(id, SEL, id);
static id hook_create_courier(id self, SEL _cmd, id env) {
    id r = orig_create_courier ? orig_create_courier(self, _cmd, env) : nil;
    akd_log("APSDaemon createCourierForEnvironment %s -> %p", env ? [[env description] UTF8String] : "?", r);
    return r;
}
static void (*orig_courier_setenabled)(id, SEL, BOOL);
static void hook_courier_setenabled(id self, SEL _cmd, BOOL en) { akd_log("APSCourier setEnabled %d", (int)en); if (orig_courier_setenabled) orig_courier_setenabled(self, _cmd, en); }
static void (*orig_addconn)(id, SEL, id, id, id);
static void hook_addconn(id self, SEL _cmd, id conn, id user, id dep) { akd_log("APSCourier addConnection:forUser:dependencies: called conn=%p", conn); if (orig_addconn) orig_addconn(self, _cmd, conn, user, dep); }


static void (*orig_shouldconnect)(id, SEL, id, id);
static void hook_shouldconnect(id self, SEL _cmd, id mgr, id block) {
    akd_log("APSCourier courierConnectionManager:shouldConnectBlock: called");
    if (orig_shouldconnect) orig_shouldconnect(self, _cmd, mgr, block);
}
static void (*orig_hasreason)(id, SEL, id, BOOL);
static void hook_hasreason(id self, SEL _cmd, id uc, BOOL reason) {
    akd_log("APSCourier userCourier:hasReasonToConnectChangedTo: %d", (int)reason);
    if (orig_hasreason) orig_hasreason(self, _cmd, uc, reason);
}
static BOOL (*orig_canconnect)(id, SEL);
static BOOL hook_canconnect(id self, SEL _cmd) {
    BOOL r = orig_canconnect ? orig_canconnect(self, _cmd) : NO;
    akd_log("APSCourier courierConnectionManagerClientsCanConnectRightNow orig=%d -> force YES", (int)r);
    return YES;
}
static BOOL (*orig_isidle)(id, SEL);
static BOOL hook_isidle(id self, SEL _cmd) {
    BOOL r = orig_isidle ? orig_isidle(self, _cmd) : NO;
    akd_log("APSCourier isIdle -> %d", (int)r);
    return r;
}
static void (*orig_setupforuser)(id, SEL, id, id);
static void hook_setupforuser(id self, SEL _cmd, id user, id dep) {
    akd_log("APSCourier setupForUser:dependencies: called");
    if (orig_setupforuser) orig_setupforuser(self, _cmd, user, dep);
}


static void (*orig_cce)(id, SEL, id, long long, long long, BOOL, unsigned long long, id);
static void hook_cce(id self, SEL _cmd, id env, long long iface, long long constraint, BOOL alt, unsigned long long kap, id off) {
    NSString *es = env ? [env description] : nil;
    akd_log("APSCourierConnection connectToEnvironment env=%s iface=%lld constraint=%lld alt=%d kap=%llu off=%p", es ? [es UTF8String] : "?", iface, constraint, (int)alt, kap, off);
    if (orig_cce) orig_cce(self, _cmd, env, iface, constraint, alt, kap, off);
}
static void (*orig_openoff)(id, SEL, id);
static void hook_openoff(id self, SEL _cmd, id off) {
    akd_log("APSNWTCPStream openWithOffloadInfo called");
    if (orig_openoff) orig_openoff(self, _cmd, off);
}
static void (*orig_hstate)(id, SEL, int, id);
static void hook_hstate(id self, SEL _cmd, int state, id err) {
    NSString *es = err ? [err description] : nil;
    akd_log("APSNWTCPStream handleState state=%d err=%s", state, es ? [es UTF8String] : "(nil)");
    if (orig_hstate) orig_hstate(self, _cmd, state, err);
}
static void (*orig_connectpeer)(id, SEL, id);
static void hook_connectpeer(id self, SEL _cmd, id peer) {
    NSString *ps = peer ? [peer description] : nil;
    akd_log("APSNWTCPStream _connectToServerWithPeerName %s", ps ? [ps UTF8String] : "?");
    if (orig_connectpeer) orig_connectpeer(self, _cmd, peer);
}


static BOOL (*orig_reachable)(id, SEL, long long);
static BOOL hook_reachable(id self, SEL _cmd, long long iface) {
    BOOL r = orig_reachable ? orig_reachable(self, _cmd, iface) : NO;
    akd_log("APSCourierConnectionManager _isInternetReachableOnInterface iface=%lld -> %d", iface, (int)r);
    return r;
}
static BOOL (*orig_shoulduse)(id, SEL);
static BOOL hook_shoulduse(id self, SEL _cmd) {
    BOOL r = orig_shoulduse ? orig_shoulduse(self, _cmd) : NO;
    akd_log("APSCourierConnectionManager shouldUseInternet -> %d", (int)r);
    return r;
}
static long long (*orig_prefiface)(id, SEL);
static long long hook_prefiface(id self, SEL _cmd) {
    long long r = orig_prefiface ? orig_prefiface(self, _cmd) : -1;
    akd_log("APSCourierConnectionManager preferredInterface -> %lld", r);
    return r;
}
static BOOL (*orig_adjust)(id, SEL, long long);
static BOOL hook_adjust(id self, SEL _cmd, long long pref) {
    BOOL r = orig_adjust ? orig_adjust(self, _cmd, pref) : NO;
    akd_log("APSCourierConnectionManager _adjustConnectionWithInterfacePreference pref=%lld orig=%d -> force YES", pref, (int)r);
    return YES;
}

static void scan_aps_token_methods(void) {
    int n = objc_getClassList(NULL, 0);
    if (n <= 0) return;
    Class *buf = (Class *)malloc(sizeof(Class) * (size_t)n);
    if (!buf) return;
    int m = objc_getClassList(buf, n);
    int hits = 0;
    for (int i = 0; i < m; i++) {
        const char *cn = class_getName(buf[i]);
        if (!cn) continue;
        if (!(strstr(cn, "APS") || strstr(cn, "Push") || strstr(cn, "Courier"))) continue;
        unsigned int cnt = 0;
        Method *ms = class_copyMethodList(buf[i], &cnt);
        for (unsigned int j = 0; j < cnt; j++) {
            const char *sn = sel_getName(method_getName(ms[j]));
            if (sn && (strstr(sn, "oken") || strstr(sn, "Token") || strstr(sn, "onnect"))) {
                akd_log("apsmeth %s %s %s", cn, sn, method_getTypeEncoding(ms[j]));
                hits++;
            }
        }
        if (ms) free(ms);
        if (hits > 200) break;
    }
    free(buf);
    akd_log("aps scan hits=%d", hits);
}

__attribute__((constructor)) static void anisette_akd_init(void) {
    const char *pn = getprogname();
    akd_log("ctor: enter prog=%s", pn ? pn : "?");
    if (pn && strcmp(pn, "akd") == 0) {
        Class apsc = objc_getClass("APSConnection");
        akd_log("akd APSConnection=%p", apsc);
        if (apsc) {
            dump_types("APSConnection");
            hook_method(apsc, "publicToken", (IMP)hook_public_token, (IMP *)&orig_public_token);
        }
    }
    if (pn && strcmp(pn, "apsd") == 0) {
        scan_aps_token_methods();
        list_aps_class_names();
        dump_types("APSCourierConnectionManager");
        dump_types("APSDaemon");
        dump_types("APSCourier");
        dump_types("APSConnectionServer");
        dump_types("APSCourierConnection");
        dump_types("APSCourierConnectionProtocolConnection");
        dump_types("APSNWTCPStream");
        {
            Class cd = objc_getClass("APSDaemon");
            if (cd) {
                hook_method(cd, "_systemIsReady", (IMP)hook_sysready, (IMP *)&orig_sysready);
                hook_method(cd, "receivedClientConnection", (IMP)hook_received_client, (IMP *)&orig_received_client);
                hook_method(cd, "_enableAllCouriers", (IMP)hook_enable_all, (IMP *)&orig_enable_all);
                hook_method(cd, "requestCourierConnections", (IMP)hook_req_conns, (IMP *)&orig_req_conns);
                hook_method(cd, "createCourierForEnvironment:", (IMP)hook_create_courier, (IMP *)&orig_create_courier);
            }
            Class ac = objc_getClass("APSCourierConnection");
            if (ac) {
                hook_method(ac, "connectToEnvironment:onInterface:allowedInterfaceConstraint:useAlternatePort:keepAliveProxyMode:offloadInfo:",
                            (IMP)hook_cce, (IMP *)&orig_cce);
                hook_method(ac, "shouldConnectOnInterface:", (IMP)hook_shouldconn, (IMP *)&orig_shouldconn);
            }
            Class cm = objc_getClass("APSCourierConnectionManager");
            if (cm) {
                hook_method(cm, "_isInternetReachableOnInterface:", (IMP)hook_reachable, (IMP *)&orig_reachable);
                hook_method(cm, "shouldUseInternet", (IMP)hook_shoulduse, (IMP *)&orig_shoulduse);
                hook_method(cm, "preferredInterface", (IMP)hook_prefiface, (IMP *)&orig_prefiface);
                hook_method(cm, "_adjustConnectionWithInterfacePreference:", (IMP)hook_adjust, (IMP *)&orig_adjust);
            }
            Class nw = objc_getClass("APSNWTCPStream");
            if (nw) {
                hook_method(nw, "openWithOffloadInfo:", (IMP)hook_openoff, (IMP *)&orig_openoff);
                hook_method(nw, "handleState:error:", (IMP)hook_hstate, (IMP *)&orig_hstate);
                hook_method(nw, "_connectToServerWithPeerName:", (IMP)hook_connectpeer, (IMP *)&orig_connectpeer);
            }
            Class cc = objc_getClass("APSCourier");
            if (cc) {
                hook_method(cc, "setEnabled:", (IMP)hook_courier_setenabled, (IMP *)&orig_courier_setenabled);
                hook_method(cc, "addConnection:forUser:dependencies:", (IMP)hook_addconn, (IMP *)&orig_addconn);
                hook_method(cc, "courierConnectionManager:shouldConnectBlock:", (IMP)hook_shouldconnect, (IMP *)&orig_shouldconnect);
                hook_method(cc, "userCourier:hasReasonToConnectChangedTo:", (IMP)hook_hasreason, (IMP *)&orig_hasreason);
                hook_method(cc, "courierConnectionManagerClientsCanConnectRightNow", (IMP)hook_canconnect, (IMP *)&orig_canconnect);
                hook_method(cc, "isIdle", (IMP)hook_isidle, (IMP *)&orig_isidle);
                hook_method(cc, "setupForUser:dependencies:", (IMP)hook_setupforuser, (IMP *)&orig_setupforuser);
            }
        }
        Class c1 = objc_getClass("APSMultiClientIdentityProvider");
        if (c1) hook_method(c1, "fetchClientIdentityWithReason:hasExistingToken:completionHandler:",
                            (IMP)hook_fetch_ci, (IMP *)&orig_fetch_ci);
        Class c2 = objc_getClass("APSCourierConnectionManager");
        if (c2) {
            akd_log("APSCourierConnectionManager found: %p", c2);
            hook_method(c2, "requestConnectionIfNeeded", (IMP)hook_rcin, (IMP *)&orig_rcin);
            hook_method(c2, "_connectStreamWithInterfacePreference:", (IMP)hook_connstream, (IMP *)&orig_connstream);
            hook_method(c2, "_handleConnectionFailureOnInterface:forceDelayedReconnect:withReason:error:", (IMP)hook_connfail, (IMP *)&orig_connfail);
            hook_method(c2, "courierConnectionHasConnected:context:enabledPackedFormat:secureHandshakeEnabled:onInterface:", (IMP)hook_connected, (IMP *)&orig_connected);
        }
    }
    list_anisette_classes();
    scan_age_classes();
    Class aias = objc_getClass("AIASSession");
    if (aias) {
        dump_types("AIASSession");
        hook_method(aias, "requestWithURL:data:clientInfo:proxiedClientInfo:companionClientInfo:appleITeamId:appleIClientId:additionalHeaders:",
                    (IMP)hook_aia_req, (IMP *)&orig_aia_req);
        hook_method(aias, "URLSession:dataTask:didReceiveData:", (IMP)hook_aia_didrecv, (IMP *)&orig_aia_didrecv);
    }
    if (objc_getClass("AIASRequest")) dump_types("AIASRequest");
    Class nsu = objc_getClass("NSURLSession");
    if (nsu) {
        hook_method(nsu, "dataTaskWithRequest:completionHandler:", (IMP)hook_nsurl_dt_req_comp, (IMP *)&orig_nsurl_dt_req_comp);
        hook_method(nsu, "dataTaskWithRequest:", (IMP)hook_nsurl_dt_req, (IMP *)&orig_nsurl_dt_req);
    }
    dump_types("AKNativeAnisetteService");
    dump_types("AKClientAnisetteService");
    dump_types("AKPeerIDSAnisetteService");
    dump_types("AKActiveAnisetteDSIDFetcher");
    Class authc = objc_getClass("AKAppleIDAuthenticationController");
    if (authc) {
        akd_log("hook AKAppleIDAuthenticationController");
        hook_method(authc, "authenticateWithContext:completion:", (IMP)hook_auth_ctx, (IMP *)&orig_auth_ctx);
        hook_method(authc, "_authenticateWithContext:completion:", (IMP)hook_auth_ctx_u, (IMP *)&orig_auth_ctx_u);
    }
    Class cls = objc_getClass("AKAnisetteProvisioningService");
    akd_log("cls AKAnisetteProvisioningService=%p", cls);
    if (cls) {
        dump_types("AKAnisetteProvisioningService");
        hook_method(cls, "fetchAnisetteDataForContext:provisionIfNecessary:withCompletion:",
                    (IMP)hook_svc_fetch, (IMP *)&orig_svc_fetch);
        hook_method(cls, "provisionAnisetteForContext:withCompletion:",
                    (IMP)hook_svc_prov, (IMP *)&orig_svc_prov);
        hook_method(cls, "fetchAnisetteDataAndProvisionIfNecessary:device:completion:",
                    (IMP)hook_svc_fetch_dev, (IMP *)&orig_svc_fetch_dev);
        hook_method(cls, "provisionAnisetteForDevice:completion:",
                    (IMP)hook_svc_prov_dev, (IMP *)&orig_svc_prov_dev);
        hook_method(cls, "anisetteDataForDevice:provisionIfNecessary:",
                    (IMP)hook_svc_data_dev, (IMP *)&orig_svc_data_dev);
        hook_method(cls, "_fetchAnisetteDataAndProvisionIfNecessary:device:completion:",
                    (IMP)hook_svc_fetch_dev_u, (IMP *)&orig_svc_fetch_dev_u);
        hook_method(cls, "generateHeadersForRequest:withContext:completion:",
                    (IMP)hook_svc_gen_headers, (IMP *)&orig_svc_gen_headers);
        hook_method(cls, "absintheSignatureForData:completion:",
                    (IMP)hook_svc_absinthe, (IMP *)&orig_svc_absinthe);
        hook_method(cls, "legacyAnisetteDataForDSID:device:completion:",
                    (IMP)hook_svc_legacy_dev, (IMP *)&orig_svc_legacy_dev);
        hook_method(cls, "syncAnisetteWithSIMData:device:completion:",
                    (IMP)hook_svc_sync_dev, (IMP *)&orig_svc_sync_dev);
        hook_method(cls, "eraseAnisetteForDevice:completion:",
                    (IMP)hook_svc_erase_dev, (IMP *)&orig_svc_erase_dev);
        hook_method(cls, "attestationDataForRequestData:completion:",
                    (IMP)hook_svc_att_data, (IMP *)&orig_svc_att_data);
        hook_method(cls, "attestationDataForDevice:withRequest:completion:",
                    (IMP)hook_svc_att_dev, (IMP *)&orig_svc_att_dev);
        hook_method(cls, "_attestationDataForRequestData:completion:",
                    (IMP)hook_svc_att_data_u, (IMP *)&orig_svc_att_data_u);
        hook_method(cls, "refreshBAADeviceTokenWithCompletion:",
                    (IMP)hook_svc_refresh_baa, (IMP *)&orig_svc_refresh_baa);
        hook_method(cls, "fetchSignedDeviceInfoHeadersWithCompletion:",
                    (IMP)hook_svc_signed_headers, (IMP *)&orig_svc_signed_headers);
        hook_method(cls, "resetDeviceIdentityWithCompletion:",
                    (IMP)hook_svc_reset_id, (IMP *)&orig_svc_reset_id);
        hook_method(cls, "setTimeAdjustmentWithServerTime:completion:",
                    (IMP)hook_svc_set_time, (IMP *)&orig_svc_set_time);
    } else {
        akd_log("no AKAnisetteProvisioningService");
    }
    hook_anisette_service_class("AKNativeAnisetteService");
    hook_anisette_service_class("AKClientAnisetteService");
    hook_anisette_service_class("AKPeerIDSAnisetteService");
    Class ctl = objc_getClass("AKAnisetteProvisioningController");
    if (ctl) {
        akd_log("controller class found, hooking");
        hook_method(ctl, "anisetteDataWithError:", (IMP)hook_apc_data_err, (IMP *)&orig_apc_data_err);
        hook_method(ctl, "anisetteDataWithCompletion:", (IMP)hook_apc_data_comp, (IMP *)&orig_apc_data_comp);
        hook_method(ctl, "fetchAnisetteDataAndProvisionIfNecessary:error:", (IMP)hook_apc_fetch_err, (IMP *)&orig_apc_fetch_err);
        hook_method(ctl, "fetchAnisetteDataAndProvisionIfNecessary:withCompletion:", (IMP)hook_apc_fetch_comp, (IMP *)&orig_apc_fetch_comp);
        hook_method(ctl, "_fetchAnisetteDataAndProvisionIfNecessary:withCompletion:", (IMP)hook_apc_fetch_comp_u, (IMP *)&orig_apc_fetch_comp_u);
        hook_method(ctl, "_fetchAnisetteDataAndProvisionIfNecessary:error:", (IMP)hook_apc_fetch_err_u, (IMP *)&orig_apc_fetch_err_u);
        hook_method(ctl, "provisionWithCompletion:", (IMP)hook_apc_prov_comp, (IMP *)&orig_apc_prov_comp);
        hook_method(ctl, "syncWithSIMData:completion:", (IMP)hook_apc_sync_comp, (IMP *)&orig_apc_sync_comp);
        hook_method(ctl, "eraseWithCompletion:", (IMP)hook_apc_erase_comp, (IMP *)&orig_apc_erase_comp);
        hook_method(ctl, "attestationDataForRequestData:completion:", (IMP)hook_apc_att_data, (IMP *)&orig_apc_att_data);
        hook_method(ctl, "resetDeviceIdentityWithCompletion:", (IMP)hook_apc_reset_id, (IMP *)&orig_apc_reset_id);
        hook_method(ctl, "fetchSignedDeviceInfoHeadersWithCompletion:", (IMP)hook_apc_signed_hdr, (IMP *)&orig_apc_signed_hdr);
    } else {
        akd_log("no AKAnisetteProvisioningController");
    }
    akd_log("ready");
}
