#include <android/log.h>
#include <cstring>
#include <cstdlib>
#include <cstdarg>
#include <link.h>
#include <sys/auxv.h>
#include "zygisk_next_api.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "zn-auditpatch", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "zn-auditpatch", __VA_ARGS__)

static ZygiskNextAPI api_table;

static int (*old_vasprintf)(char **strp, const char *fmt, va_list ap) = nullptr;

static bool is_ctx_delimiter(char c) {
    return c == '\0' || c == ' ' || c == '\t' || c == '\n' || c == '\r';
}

static bool append_segment(char **buf, size_t *len, size_t *cap, const char *src, size_t n) {
    if (*len + n + 1 > *cap) {
        size_t ncap = (*cap) * 2 + n + 64;
        char *nb = static_cast<char *>(realloc(*buf, ncap));
        if (!nb) return false;
        *buf = nb;
        *cap = ncap;
    }
    memcpy(*buf + *len, src, n);
    *len += n;
    return true;
}

static char *rewrite_contexts(const char *line, size_t *out_len) {
    static const char *const kPrefixes[] = {"scontext=", "tcontext="};
    static const char *const kRootTypes[] = {
            "u:r:su:s0",
            "u:r:magisk:s0",
            "u:r:ksu:s0",
            "u:r:apatch:s0"};
    static const char kTarget[] = "u:r:priv_app:s0:c512,c768";
    const size_t target_len = strlen(kTarget);

    if (!strstr(line, "scontext=") && !strstr(line, "tcontext=")) return nullptr;

    size_t cap = strlen(line) + 64;
    size_t len = 0;
    char *out = static_cast<char *>(malloc(cap));
    if (!out) return nullptr;
    out[0] = '\0';

    bool any = false;
    const char *p = line;
    while (*p) {
        bool replaced = false;
        for (const char *prefix: kPrefixes) {
            size_t plen = strlen(prefix);
            if (strncmp(p, prefix, plen) != 0) continue;
            const char *ctx = p + plen;
            for (const char *type: kRootTypes) {
                size_t tlen = strlen(type);
                if (strncmp(ctx, type, tlen) != 0) continue;
                char next = ctx[tlen];
                if (!is_ctx_delimiter(next) && next != ':') continue;
                const char *end = ctx + tlen;
                if (next == ':') {
                    while (*end && !is_ctx_delimiter(*end)) end++;
                }
                if (!append_segment(&out, &len, &cap, p, plen) ||
                    !append_segment(&out, &len, &cap, kTarget, target_len)) {
                    free(out);
                    return nullptr;
                }
                p = end;
                replaced = true;
                any = true;
                break;
            }
            if (replaced) break;
        }
        if (!replaced) {
            if (!append_segment(&out, &len, &cap, p, 1)) {
                free(out);
                return nullptr;
            }
            p++;
        }
    }

    if (!any) {
        free(out);
        return nullptr;
    }
    out[len] = '\0';
    *out_len = len;
    return out;
}

static int my_vasprintf(char **strp, const char *fmt, va_list ap) {
    // https://cs.android.com/android/platform/superproject/main/+/main:system/logging/logd/LogAudit.cpp;l=210
    int result = old_vasprintf(strp, fmt, ap);

    if (result > 0 && *strp) {
        // Drop AVC denials that still reveal root paths even after context rewriting.
        if (strstr(*strp, "avc:") && strstr(*strp, "denied")) {
            static const char *const kSensitivePaths[] = {
                    "/data/adb",
                    "/data/misc/keystore/omk"};
            for (const char *path: kSensitivePaths) {
                if (strstr(*strp, path)) {
                    (*strp)[0] = '\0';
                    return 0;
                }
            }
        }

        // https://cs.android.com/android/platform/superproject/main/+/main:external/selinux/libselinux/src/android/android_seapp.c;l=694
        size_t new_len = 0;
        char *rewritten = rewrite_contexts(*strp, &new_len);
        if (rewritten) {
            free(*strp);
            *strp = rewritten;
            return static_cast<int>(new_len);
        }
    }

    return result;
}

void onModuleLoaded(void *self_handle, const struct ZygiskNextAPI *api) {
    if (api == nullptr) {
        LOGE("Zygisk Next passed a null API table");
        return;
    }
    memcpy(&api_table, api, sizeof(ZygiskNextAPI));

    void* base = nullptr;
    dl_iterate_phdr([](struct dl_phdr_info* info, size_t sz, void* data) -> int {
        auto linker_base = (uintptr_t) getauxval(AT_BASE);
        if (linker_base == info->dlpi_addr)
            return 0;
        *reinterpret_cast<void**>(data) = (void*) info->dlpi_addr;
        return 1;
    }, &base);

    auto ret = api_table.pltHook(base, "vasprintf", (void *) my_vasprintf, (void **) &old_vasprintf);
    if (ret == ZN_SUCCESS) {
        LOGI("logd PLT hook success");
    } else {
        LOGE("logd PLT hook failure, code: %d", ret);
    }
}

__attribute__((visibility("default"), unused))
struct ZygiskNextModule zn_module = {
        .target_api_version = ZYGISK_NEXT_API_VERSION,
        .onModuleLoaded = onModuleLoaded,
};
