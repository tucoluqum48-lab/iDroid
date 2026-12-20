// SPDX-License-Identifier: GPL-3.0-or-later
// iohide (Zygisk) - hide /proc/self/io accounting and init's TracerPid from
// detector processes. seccomp-BPF traps openat/read on the main thread; the
// SIGSYS handler re-issues them through non-trapped syscalls (openat2/readv)
// and rewrites the text for /proc/self/io and /proc/1/.../status.

#include <sys/types.h>
#include <zygisk.hpp>
#include <android/log.h>
#include <cstdint>
#include <cstring>
#include <cstdio>
#include <cerrno>
#include <unistd.h>
#include <fcntl.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <sys/prctl.h>
#include <sys/signal.h>
#include <ucontext.h>
#include <linux/seccomp.h>
#include <linux/filter.h>
#include <linux/openat2.h>

#define LOG(...) __android_log_print(ANDROID_LOG_DEBUG, "iohide_z", __VA_ARGS__)

extern "C" int __cxa_atexit(void (*)(void *), void *, void *);

static inline bool has_sub(const char *s, const char *sub) { return s && strstr(s, sub) != nullptr; }

/* ---- state (per process) ---- */
static int g_armed = 0;
static const int MAXFD = 32;
static int g_fds[MAXFD];
static int g_kinds[MAXFD];   /* 1 = proc io, 2 = proc status */
static int g_nfd = 0;

static uint64_t g_base[7] = {4096, 0, 8, 0, 0, 0, 0};
static uint64_t g_baseline[7];
static int g_have_baseline = 0;

static const char *const k_keys[7] = {
    "rchar: ", "wchar: ", "syscr: ", "syscw: ",
    "read_bytes: ", "write_bytes: ", "cancelled_write_bytes: ",
};

static bool ends_with(const char *s, const char *suf) {
    size_t n = strlen(s), m = strlen(suf);
    return n >= m && memcmp(s + n - m, suf, m) == 0;
}

static bool path_is_status1(const char *p) {
    /* /proc/1/status, /proc/1/task/<tid>/status */
    if (strncmp(p, "/proc/1/", 8) != 0) return false;
    return ends_with(p, "status");
}

static int fd_find(int fd) {
    for (int i = 0; i < g_nfd; i++)
        if (g_fds[i] == fd) return i;
    return -1;
}

static void fd_add(int fd, int kind) {
    if (fd < 0) return;
    int i = fd_find(fd);
    if (i >= 0) { g_kinds[i] = kind; return; }
    if (g_nfd < MAXFD) { g_fds[g_nfd] = fd; g_kinds[g_nfd] = kind; g_nfd++; }
}

static void fd_del(int fd) {
    int i = fd_find(fd);
    if (i < 0) return;
    g_fds[i] = g_fds[g_nfd - 1];
    g_kinds[i] = g_kinds[g_nfd - 1];
    g_nfd--;
}

static int kind_of_path(const char *p) {
    if (!p) return 0;
    if (ends_with(p, "/io") && strncmp(p, "/proc/", 6) == 0) return 1;
    if (path_is_status1(p)) return 2;
    return 0;
}

/* verify a remembered fd still points at the same proc file */
static int fd_still_valid(int fd, int kind, char *tmp, size_t tmpsz) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/self/fd/%d", fd);
    long n = syscall(__NR_readlinkat, AT_FDCWD, path, tmp, tmpsz - 1);
    if (n <= 0) return 0;
    tmp[n] = 0;
    if (kind == 1) return kind_of_path(tmp) == 1;
    return kind_of_path(tmp) == 2;
}

/* ---- /proc/self/io text rewrite ---- */
static uint64_t parse_field(const char *buf, size_t len, const char *key) {
    size_t kl = strlen(key);
    for (size_t i = 0; i + kl <= len; i++) {
        if (memcmp(buf + i, key, kl) != 0) continue;
        size_t k = i + kl;
        uint64_t v = 0;
        while (k < len && (buf[k] < '0' || buf[k] > '9')) k++;
        while (k < len && buf[k] >= '0' && buf[k] <= '9') { v = v * 10 + (uint64_t)(buf[k] - '0'); k++; }
        return v;
    }
    return 0;
}

static int put_u64(char *dst, int pos, uint64_t v) {
    char t[24]; int n = 0;
    if (!v) t[n++] = '0';
    while (v) { t[n++] = (char)('0' + (v % 10)); v /= 10; }
    while (n) dst[pos++] = t[--n];
    return pos;
}

static size_t rewrite_io_text(char *buf, size_t len) {
    uint64_t act[7], out[7];
    for (int i = 0; i < 7; i++) act[i] = parse_field(buf, len, k_keys[i]);
    if (!g_have_baseline) { for (int i = 0; i < 7; i++) g_baseline[i] = act[i]; g_have_baseline = 1; }
    for (int i = 0; i < 7; i++)
        out[i] = g_base[i] + (act[i] >= g_baseline[i] ? act[i] - g_baseline[i] : 0);
    char tmp[256]; int p = 0;
    for (int i = 0; i < 7; i++) {
        int kl = (int)strlen(k_keys[i]);
        memcpy(tmp + p, k_keys[i], kl); p += kl;
        p = put_u64(tmp, p, out[i]);
        tmp[p++] = '\n';
    }
    if ((size_t)p <= len) { memcpy(buf, tmp, p); return p; }
    return len;
}

static void rewrite_tracerpid(char *buf, size_t len) {
    const char key[] = "TracerPid:\t";
    size_t kl = sizeof(key) - 1;
    for (size_t i = 0; i + kl <= len; i++) {
        if (memcmp(buf + i, key, kl) != 0) continue;
        size_t k = i + kl; int first = 1;
        while (k < len && buf[k] >= '0' && buf[k] <= '9') { buf[k] = first ? '0' : ' '; first = 0; k++; }
        return;
    }
}

static void sigsys_handler(int sig, siginfo_t *info, void *ucv) {
    (void)sig;
    ucontext_t *uc = (ucontext_t *)ucv;
    __u64 *r = uc->uc_mcontext.regs;
    long nr = info->si_syscall;
    if (nr == __NR_openat) {
        int dirfd = (int)r[0];
        const char *path = (const char *)r[1];
        int flags = (int)r[2];
        mode_t mode = (mode_t)r[3];
        struct open_how how;
        memset(&how, 0, sizeof how);
        how.flags = (uint64_t)(unsigned)flags;
        if (flags & (O_CREAT | O_TMPFILE)) how.mode = mode & 07777;
        long fd = syscall(__NR_openat2, dirfd, path, &how, sizeof how);
        if (fd < 0 && errno == ENOSYS)
            fd = syscall(__NR_openat, dirfd, path, flags, mode);  /* fallback (may loop) */
        r[0] = (uint64_t)fd;
        if (fd >= 0) { int k = kind_of_path(path); if (k) fd_add((int)fd, k); }
        return;
    }
    if (nr == __NR_read) {
        int fd = (int)r[0];
        void *buf = (void *)r[1];
        size_t count = (size_t)r[2];
        int i = fd_find(fd);
        int kind = (i >= 0) ? g_kinds[i] : 0;
        if (kind) {
            char tmp[128];
            if (!fd_still_valid(fd, kind, tmp, sizeof tmp)) { fd_del(fd); kind = 0; }
        }
        struct iovec iov = {buf, count};
        long ret = syscall(__NR_readv, fd, &iov, 1);
        if (ret > 0 && kind == 1) ret = (long)rewrite_io_text((char *)buf, (size_t)ret);
        else if (ret > 0 && kind == 2) rewrite_tracerpid((char *)buf, (size_t)ret);
        r[0] = (uint64_t)ret;
        return;
    }
    /* anything else is not expected to be trapped */
    r[0] = (uint64_t)-ENOSYS;
}

static void install_filter(void) {
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_sigaction = sigsys_handler;
    sa.sa_flags = SA_SIGINFO | SA_NODEFER;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGSYS, &sa, nullptr);

    prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0);

    struct sock_filter insns[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_openat, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, __NR_read, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRAP),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog prog = {(unsigned short)(sizeof insns / sizeof insns[0]), insns};
    if (prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &prog) != 0)
        LOG("seccomp install failed errno=%d", errno);
    else
        g_armed = 1;
}

/* ---- Zygisk module ---- */
class IoHide : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api *api, JNIEnv *env) override {
        this->api = api; this->env = env;
        LOG("onLoad api=%p env=%p", (void *)api, (void *)env);
    }

    void preAppSpecialize(zygisk::AppSpecializeArgs *args) override {
        target = false;
        const char *name = env->GetStringUTFChars(args->nice_name, nullptr);
        if (name) {
            if (has_sub(name, "chunqiu") || has_sub(name, "duckdetector") || has_sub(name, "maple"))
                target = true;
            LOG("pre name=%s target=%d", name, (int)target);
            env->ReleaseStringUTFChars(args->nice_name, name);
        }
    }

    void postAppSpecialize(const zygisk::AppSpecializeArgs *args) override {
        (void)args;
        if (!target) return;
        if (!g_armed) install_filter();
        LOG("armed=%d", g_armed);
    }

private:
    zygisk::Api *api = nullptr;
    JNIEnv *env = nullptr;
    bool target = false;
};

REGISTER_ZYGISK_MODULE(IoHide)
