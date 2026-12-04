// Native side of the Cellular Pro unlock module.
//
// The app converts its method bodies to native code and registers them through
// JNI RegisterNatives, so the DEX gives us names and signatures but no bodies.
// The registration table still holds {name, signature, fnPtr} triples inside the
// loaded library, which gives a reliable name -> implementation mapping without
// any disassembly.
//
// With that mapping we can replace a predicate with a constant-return stub. For
// a `bool f()` gate that is two ARM64 instructions (mov w0,#imm ; ret) written
// over the entry point. Because the original is never called, no prologue
// relocation or trampoline is needed, which removes the usual crash risk of
// inline hooking.

#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <link.h>
#include <cstring>
#include <cstdio>
#include <cstdint>
#include <string>
#include <vector>
#include <unistd.h>

#define TAG "CellularVipNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

namespace {

struct Range {
    uintptr_t start;
    uintptr_t end;
    bool readable;
    bool writable;
    bool executable;
};

std::vector<Range> g_ranges;

void loadMaps() {
    g_ranges.clear();
    FILE* f = fopen("/proc/self/maps", "re");
    if (f == nullptr) return;
    char line[512];
    while (fgets(line, sizeof(line), f) != nullptr) {
        uintptr_t start = 0;
        uintptr_t end = 0;
        char perms[8] = {0};
        if (sscanf(line, "%lx-%lx %7s", &start, &end, perms) != 3) continue;
        Range r{};
        r.start = start;
        r.end = end;
        r.readable = perms[0] == 'r';
        r.writable = perms[1] == 'w';
        r.executable = perms[2] == 'x';
        g_ranges.push_back(r);
    }
    fclose(f);
}

bool inRange(uintptr_t p, size_t len, bool needWrite, bool needExec) {
    for (const auto& r : g_ranges) {
        if (p >= r.start && p + len <= r.end) {
            if (needWrite && !r.writable) return false;
            if (needExec && !r.executable) return false;
            return r.readable;
        }
    }
    return false;
}

bool safeReadString(uintptr_t p, std::string& out, size_t maxLen = 128) {
    if (!inRange(p, 1, false, false)) return false;
    out.clear();
    for (size_t i = 0; i < maxLen; ++i) {
        if (!inRange(p + i, 1, false, false)) return false;
        char c = *reinterpret_cast<const char*>(p + i);
        if (c == '\0') return true;
        out.push_back(c);
    }
    return false;
}

uintptr_t findLibrary(const char* name, uintptr_t* imageSize) {
    struct Ctx {
        const char* want;
        uintptr_t base;
        uintptr_t size;
    } ctx{name, 0, 0};

    dl_iterate_phdr([](struct dl_phdr_info* info, size_t, void* data) -> int {
        auto* c = static_cast<Ctx*>(data);
        if (info->dlpi_name == nullptr) return 0;
        const char* slash = strrchr(info->dlpi_name, '/');
        const char* base = slash ? slash + 1 : info->dlpi_name;
        if (strcmp(base, c->want) != 0) return 0;
        uintptr_t lo = UINTPTR_MAX;
        uintptr_t hi = 0;
        for (int i = 0; i < info->dlpi_phnum; ++i) {
            const auto& ph = info->dlpi_phdr[i];
            if (ph.p_type != PT_LOAD) continue;
            uintptr_t s = info->dlpi_addr + ph.p_vaddr;
            uintptr_t e = s + ph.p_memsz;
            if (s < lo) lo = s;
            if (e > hi) hi = e;
        }
        c->base = lo;
        c->size = hi > lo ? hi - lo : 0;
        return 1;
    }, &ctx);

    if (imageSize != nullptr) *imageSize = ctx.size;
    return ctx.base;
}

struct RegEntry {
    std::string name;
    std::string signature;
    uintptr_t fn;
    uintptr_t nameAddr;
};

// Walks the loaded image looking for {char* name, char* sig, void* fn} triples.
void scanRegisterNatives(uintptr_t base, uintptr_t size, std::vector<RegEntry>& out) {
    out.clear();
    const uintptr_t step = sizeof(uintptr_t);
    for (uintptr_t p = base; p + 3 * step <= base + size; p += step) {
        if (!inRange(p, 3 * step, false, false)) continue;
        uintptr_t namePtr = *reinterpret_cast<const uintptr_t*>(p);
        if (!inRange(namePtr, 1, false, false)) continue;
        std::string name;
        if (!safeReadString(namePtr, name, 96) || name.empty()) continue;
        // Method names are identifiers; this cheaply rejects most noise.
        bool ident = true;
        for (char c : name) {
            if (!(isalnum(static_cast<unsigned char>(c)) || c == '_' || c == '$' ||
                  c == '<' || c == '>')) {
                ident = false;
                break;
            }
        }
        if (!ident) continue;

        uintptr_t sigPtr = *reinterpret_cast<const uintptr_t*>(p + step);
        if (!inRange(sigPtr, 1, false, false)) continue;
        std::string sig;
        if (!safeReadString(sigPtr, sig, 160) || sig.empty() || sig[0] != '(') continue;

        uintptr_t fnPtr = *reinterpret_cast<const uintptr_t*>(p + 2 * step);
        if (!inRange(fnPtr, 4, false, true)) continue;

        RegEntry e;
        e.name = name;
        e.signature = sig;
        e.fn = fnPtr;
        e.nameAddr = namePtr;
        out.push_back(e);
    }
}

bool protect(uintptr_t addr, size_t len, int prot) {
    long page = sysconf(_SC_PAGESIZE);
    uintptr_t start = addr & ~(static_cast<uintptr_t>(page) - 1);
    uintptr_t end = (addr + len + page - 1) & ~(static_cast<uintptr_t>(page) - 1);
    return mprotect(reinterpret_cast<void*>(start), end - start, prot) == 0;
}

// ARM64: mov w0, #imm ; ret
bool patchReturnBool(uintptr_t fn, bool value) {
    uint32_t insn[2];
    insn[0] = 0x52800000u | ((value ? 1u : 0u) << 5);  // MOV W0, #imm
    insn[1] = 0xD65F03C0u;                              // RET
    if (!protect(fn, sizeof(insn), PROT_READ | PROT_WRITE | PROT_EXEC)) {
        LOGW("mprotect failed for %p", reinterpret_cast<void*>(fn));
        return false;
    }
    memcpy(reinterpret_cast<void*>(fn), insn, sizeof(insn));
    __builtin___clear_cache(reinterpret_cast<char*>(fn), reinterpret_cast<char*>(fn) + sizeof(insn));
    protect(fn, sizeof(insn), PROT_READ | PROT_EXEC);
    return true;
}

uintptr_t g_libBase = 0;
uintptr_t g_libSize = 0;
std::vector<RegEntry> g_entries;

}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_abusegpt_cellularpro_unlock_NativeBridge_probe(JNIEnv* env, jclass, jstring libName) {
    const char* name = env->GetStringUTFChars(libName, nullptr);
    loadMaps();
    g_libBase = findLibrary(name, &g_libSize);
    env->ReleaseStringUTFChars(libName, name);
    if (g_libBase == 0) {
        LOGW("library not loaded");
        return -1;
    }
    LOGI("lib base=%p size=0x%zx", reinterpret_cast<void*>(g_libBase), g_libSize);
    scanRegisterNatives(g_libBase, g_libSize, g_entries);
    LOGI("register natives entries=%zu", g_entries.size());
    for (const auto& e : g_entries) {
        LOGI("JNI %s%s @ +0x%zx", e.name.c_str(), e.signature.c_str(),
             static_cast<size_t>(e.fn - g_libBase));
    }
    return static_cast<jint>(g_entries.size());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_abusegpt_cellularpro_unlock_NativeBridge_patchBool(
        JNIEnv* env, jclass, jstring methodName, jstring signature, jboolean value) {
    const char* name = env->GetStringUTFChars(methodName, nullptr);
    const char* sig = env->GetStringUTFChars(signature, nullptr);
    bool done = false;
    for (const auto& e : g_entries) {
        if (e.name == name && e.signature == sig) {
            LOGI("patching %s%s at +0x%zx -> %d", name, sig,
                 static_cast<size_t>(e.fn - g_libBase), value ? 1 : 0);
            done = patchReturnBool(e.fn, value);
            break;
        }
    }
    env->ReleaseStringUTFChars(methodName, name);
    env->ReleaseStringUTFChars(signature, sig);
    return done ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_abusegpt_cellularpro_unlock_NativeBridge_entryCount(JNIEnv*, jclass) {
    return static_cast<jint>(g_entries.size());
}
