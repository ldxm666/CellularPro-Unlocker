// Native side of the Cellular Pro unlock module.
//
// Provides the primitives a Java/Kotlin hook layer needs before it can reason
// about a target .so: locate a loaded module, resolve an exported symbol, read
// and patch bytes at a known file offset, and scan an executable segment for a
// masked byte pattern.
//
// Everything here is defensive. A wrong base, a wrong offset or an offset that
// falls outside the module's own PT_LOAD segments is rejected before any memory
// is touched, and every failure path returns null/false/empty rather than
// letting the target process crash.

#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <elf.h>
#include <link.h>
#include <sys/mman.h>
#include <unistd.h>

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#define TAG "CellularVipNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

// One PT_LOAD segment of a loaded image, already rebased to runtime addresses.
struct Segment {
    uintptr_t start;      // dlpi_addr + p_vaddr
    uintptr_t end;        // start + p_memsz (fully mapped by the loader)
    uintptr_t fileStart;  // dlpi_addr + p_offset (file mapping of the loader)
    int prot;             // PROT_* derived from p_flags
    bool exec;
};

struct ModuleInfo {
    std::string name;     // dlpi_name as reported by the loader
    uintptr_t base;       // lowest PT_LOAD vaddr + dlpi_addr (== dlpi_addr for most libs)
    uintptr_t bias;       // dlpi_addr
    std::vector<Segment> segments;
    bool valid;

    ModuleInfo() : base(0), bias(0), valid(false) {}
};

int protFor(uint32_t p_flags) {
    int prot = 0;
    if (p_flags & PF_R) prot |= PROT_READ;
    if (p_flags & PF_W) prot |= PROT_WRITE;
    if (p_flags & PF_X) prot |= PROT_EXEC;
    return prot;
}

// Fills a ModuleInfo from a dl_iterate_phdr hit.
void fillInfo(const dl_phdr_info* info, ModuleInfo& out) {
    out.name = info->dlpi_name ? info->dlpi_name : "";
    out.bias = static_cast<uintptr_t>(info->dlpi_addr);
    out.segments.clear();
    uintptr_t lo = UINTPTR_MAX;
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        const ElfW(Phdr)& ph = info->dlpi_phdr[i];
        if (ph.p_type != PT_LOAD) continue;
        Segment s{};
        s.start = out.bias + static_cast<uintptr_t>(ph.p_vaddr);
        s.end = s.start + static_cast<uintptr_t>(ph.p_memsz);
        s.fileStart = out.bias + static_cast<uintptr_t>(ph.p_offset);
        s.prot = protFor(ph.p_flags);
        s.exec = (ph.p_flags & PF_X) != 0;
        if (s.start < lo) lo = s.start;
        out.segments.push_back(s);
    }
    out.base = (lo == UINTPTR_MAX) ? out.bias : lo;
    out.valid = !out.segments.empty();
}

// dlpi_name holds a full path such as
// /data/app/.../lib/arm64/libQualcommAdapter.so, so the requested soname is
// matched as a substring and the last path component is matched exactly too:
// "libfoo.so" never matches "libfoobar.so".
bool nameMatches(const char* dlpi_name, const char* want) {
    if (dlpi_name == nullptr || want == nullptr || want[0] == '\0') return false;
    const char* slash = strrchr(dlpi_name, '/');
    const char* leaf = slash ? slash + 1 : dlpi_name;
    if (strcmp(leaf, want) == 0) return true;
    return strstr(dlpi_name, want) != nullptr;
}

struct FindByNameCtx {
    const char* want;
    ModuleInfo* out;
};

int findByCallback(dl_phdr_info* info, size_t, void* data) {
    auto* ctx = static_cast<FindByNameCtx*>(data);
    if (info->dlpi_name == nullptr) return 0;
    if (!nameMatches(info->dlpi_name, ctx->want)) return 0;
    // Skip the main executable's empty name and anything without PT_LOAD.
    if (info->dlpi_phdr == nullptr || info->dlpi_phnum <= 0) return 0;
    uintptr_t probe = 0;
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type == PT_LOAD) {
            probe = 1;
            break;
        }
    }
    if (probe == 0) return 0;
    fillInfo(info, *ctx->out);
    return 1;  // stop at the first match
}

bool findModuleByName(const char* soname, ModuleInfo& out) {
    if (soname == nullptr || soname[0] == '\0') return false;
    FindByNameCtx ctx{soname, &out};
    dl_iterate_phdr(findByCallback, &ctx);
    return out.valid;
}

struct FindByBaseCtx {
    uintptr_t target;
    ModuleInfo* out;
};

int findByBaseCallback(dl_phdr_info* info, size_t, void* data) {
    auto* ctx = static_cast<FindByBaseCtx*>(data);
    if (info->dlpi_phdr == nullptr || info->dlpi_phnum <= 0) return 0;
    ModuleInfo tmp;
    fillInfo(info, tmp);
    if (!tmp.valid) return 0;
    if (tmp.base != ctx->target) return 0;
    *ctx->out = tmp;
    return 1;
}

// Re-resolves the module a caller-supplied base belongs to. Patching or reading
// is refused unless the address falls inside that module's own PT_LOAD range.
bool findModuleByBase(uintptr_t base, ModuleInfo& out) {
    if (base == 0) return false;
    FindByBaseCtx ctx{base, &out};
    dl_iterate_phdr(findByBaseCallback, &ctx);
    return out.valid;
}

bool containsAddress(const ModuleInfo& m, uintptr_t addr, size_t len) {
    if (len == 0) return false;
    for (const auto& s : m.segments) {
        if (addr >= s.start && addr + len <= s.end) return true;
    }
    return false;
}

// Reads the protection flags the kernel currently has for `addr`.
// Returns -1 when the mapping cannot be determined.
int currentProt(uintptr_t addr) {
    FILE* f = fopen("/proc/self/maps", "re");
    if (f == nullptr) return -1;
    char line[512];
    int result = -1;
    while (fgets(line, sizeof(line), f) != nullptr) {
        unsigned long start = 0;
        unsigned long end = 0;
        char perms[8] = {0};
        if (sscanf(line, "%lx-%lx %7s", &start, &end, perms) != 3) continue;
        if (addr >= start && addr < end) {
            int prot = 0;
            if (perms[0] == 'r') prot |= PROT_READ;
            if (perms[1] == 'w') prot |= PROT_WRITE;
            if (perms[2] == 'x') prot |= PROT_EXEC;
            result = prot;
            break;
        }
    }
    fclose(f);
    return result;
}

bool protectRange(uintptr_t addr, size_t len, int prot) {
    if (len == 0) return false;
    long page = sysconf(_SC_PAGESIZE);
    if (page <= 0) page = 4096;
    const uintptr_t mask = static_cast<uintptr_t>(page) - 1;
    uintptr_t start = addr & ~mask;
    uintptr_t end = (addr + len + mask) & ~mask;
    return mprotect(reinterpret_cast<void*>(start), end - start, prot) == 0;
}

std::string hexOf(const uint8_t* p, size_t n) {
    static const char* kDigits = "0123456789abcdef";
    std::string out;
    out.reserve(n * 3);
    for (size_t i = 0; i < n; ++i) {
        if (i != 0) out.push_back(' ');
        out.push_back(kDigits[(p[i] >> 4) & 0xf]);
        out.push_back(kDigits[p[i] & 0xf]);
    }
    return out;
}

// Copies a jbyteArray into a std::vector. Returns false for null input.
bool toBytes(JNIEnv* env, jbyteArray arr, std::vector<uint8_t>& out) {
    out.clear();
    if (arr == nullptr) return false;
    const jsize len = env->GetArrayLength(arr);
    if (len <= 0) return false;
    out.resize(static_cast<size_t>(len));
    env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte*>(out.data()));
    return env->ExceptionCheck() == JNI_FALSE;
}

}  // namespace

extern "C" {

// long nativeFindModule(String soname)
// Returns the load base of the named module, or 0 when it is not loaded.
JNIEXPORT jlong JNICALL
Java_com_abusegpt_cellularpro_unlock_NativeBridge_nativeFindModule(
        JNIEnv* env, jobject /*thiz*/, jstring soname) {
    if (soname == nullptr) return 0;
    const char* name = env->GetStringUTFChars(soname, nullptr);
    if (name == nullptr) return 0;
    ModuleInfo info;
    const bool found = findModuleByName(name, info);
    if (found) {
        LOGI("find_module soname=%s base=0x%zx bias=0x%zx segments=%zu", name,
             static_cast<size_t>(info.base), static_cast<size_t>(info.bias),
             info.segments.size());
    } else {
        LOGW("find_module miss soname=%s", name);
    }
    env->ReleaseStringUTFChars(soname, name);
    return found ? static_cast<jlong>(info.base) : 0;
}

// long nativeFindSymbol(String soname, String symbol)
// Resolves an exported dynamic symbol. The target library exports nothing, so a
// 0 result here is the expected answer; the function exists for completeness.
JNIEXPORT jlong JNICALL
Java_com_abusegpt_cellularpro_unlock_NativeBridge_nativeFindSymbol(
        JNIEnv* env, jobject /*thiz*/, jstring soname, jstring symbol) {
    if (soname == nullptr || symbol == nullptr) return 0;
    const char* name = env->GetStringUTFChars(soname, nullptr);
    const char* want = env->GetStringUTFChars(symbol, nullptr);
    jlong result = 0;
    if (name != nullptr && want != nullptr) {
        ModuleInfo info;
        if (!findModuleByName(name, info)) {
            LOGW("find_symbol module_not_loaded soname=%s symbol=%s", name, want);
        } else {
            // RTLD_NOLOAD only bumps the refcount of an already-loaded image, so
            // dlsym can search it without pulling anything new into the process.
            void* handle = dlopen(name, RTLD_NOW | RTLD_NOLOAD);
            if (handle == nullptr) {
                // The soname may be a leaf while the image was opened by path.
                handle = dlopen(info.name.c_str(), RTLD_NOW | RTLD_NOLOAD);
            }
            if (handle != nullptr) {
                dlerror();
                void* sym = dlsym(handle, want);
                const char* err = dlerror();
                if (err == nullptr && sym != nullptr) {
                    result = static_cast<jlong>(reinterpret_cast<uintptr_t>(sym));
                    LOGI("find_symbol ok soname=%s symbol=%s addr=0x%zx", name, want,
                         static_cast<size_t>(result));
                } else {
                    LOGW("find_symbol absent soname=%s symbol=%s", name, want);
                }
                dlclose(handle);
            } else {
                // Fall back to a bounded walk of the image's own dynamic symbol
                // table (DT_SYMTAB / DT_STRTAB); this needs no dlopen handle.
                struct DynCtx {
                    uintptr_t base;
                    ElfW(Dyn)* dyn;
                } ctx{info.base, nullptr};
                dl_iterate_phdr([](dl_phdr_info* ph, size_t, void* data) -> int {
                    auto* c = static_cast<DynCtx*>(data);
                    if (ph->dlpi_phdr == nullptr) return 0;
                    ModuleInfo tmp;
                    fillInfo(ph, tmp);
                    if (!tmp.valid || tmp.base != c->base) return 0;
                    for (int i = 0; i < ph->dlpi_phnum; ++i) {
                        if (ph->dlpi_phdr[i].p_type != PT_DYNAMIC) continue;
                        c->dyn = reinterpret_cast<ElfW(Dyn)*>(
                                ph->dlpi_addr + ph->dlpi_phdr[i].p_vaddr);
                        return 1;
                    }
                    return 0;
                }, &ctx);
                ElfW(Dyn)* dyn = ctx.dyn;
                if (dyn != nullptr) {
                    uintptr_t symtab = 0;
                    uintptr_t strtab = 0;
                    uintptr_t syment = sizeof(ElfW(Sym));
                    for (ElfW(Dyn)* d = dyn; d->d_tag != DT_NULL; ++d) {
                        if (d->d_tag == DT_SYMTAB) symtab = static_cast<uintptr_t>(d->d_un.d_ptr);
                        else if (d->d_tag == DT_STRTAB) strtab = static_cast<uintptr_t>(d->d_un.d_ptr);
                        else if (d->d_tag == DT_SYMENT) syment = static_cast<uintptr_t>(d->d_un.d_val);
                    }
                    if (symtab != 0 && strtab != 0 && syment >= sizeof(ElfW(Sym)) &&
                        containsAddress(info, symtab, sizeof(ElfW(Sym))) &&
                        containsAddress(info, strtab, 1)) {
                        // Bounded linear walk: dynamic symbol tables of Android
                        // libs are far below this cap.
                        const size_t kMaxSyms = 200000;
                        for (size_t i = 0; i < kMaxSyms; ++i) {
                            uintptr_t entry = symtab + i * syment;
                            if (!containsAddress(info, entry, sizeof(ElfW(Sym)))) break;
                            const ElfW(Sym)* s = reinterpret_cast<const ElfW(Sym)*>(entry);
                            if (s->st_name == 0) continue;
                            uintptr_t nameAddr = strtab + s->st_name;
                            if (!containsAddress(info, nameAddr, 1)) continue;
                            if (std::strcmp(reinterpret_cast<const char*>(nameAddr), want) != 0) {
                                continue;
                            }
                            if (s->st_value == 0) continue;
                            result = static_cast<jlong>(info.base + s->st_value);
                            LOGI("find_symbol ok(elf) soname=%s symbol=%s addr=0x%zx", name, want,
                                 static_cast<size_t>(result));
                            break;
                        }
                    }
                }
                if (result == 0) {
                    LOGW("find_symbol absent soname=%s symbol=%s (no dlopen handle)", name, want);
                }
            }
        }
    }
    if (name != nullptr) env->ReleaseStringUTFChars(soname, name);
    if (want != nullptr) env->ReleaseStringUTFChars(symbol, want);
    return result;
}

// boolean nativePatch(long moduleBase, long fileOffset, byte[] expectedPrefix, byte[] patch)
// Overwrites patch.length bytes at moduleBase + fileOffset. When expectedPrefix
// is non-null the bytes currently in memory must match it exactly, otherwise
// nothing is written. Returns true only if the bytes changed and read back as
// the requested patch.
JNIEXPORT jboolean JNICALL
Java_com_abusegpt_cellularpro_unlock_NativeBridge_nativePatch(
        JNIEnv* env, jobject /*thiz*/, jlong moduleBase, jlong fileOffset,
        jbyteArray expectedPrefix, jbyteArray patch) {
    if (patch == nullptr) {
        LOGW("patch rejected reason=null_patch");
        return JNI_FALSE;
    }
    if (moduleBase <= 0 || fileOffset < 0) {
        LOGW("patch rejected reason=bad_args base=0x%llx off=0x%llx",
             static_cast<unsigned long long>(moduleBase),
             static_cast<unsigned long long>(fileOffset));
        return JNI_FALSE;
    }
    std::vector<uint8_t> want;
    if (!toBytes(env, patch, want)) {
        LOGW("patch rejected reason=empty_patch");
        return JNI_FALSE;
    }
    if (want.size() > 4096) {
        LOGW("patch rejected reason=patch_too_large len=%zu", want.size());
        return JNI_FALSE;
    }

    const uintptr_t base = static_cast<uintptr_t>(moduleBase);
    const uintptr_t off = static_cast<uintptr_t>(fileOffset);
    const uintptr_t target = base + off;
    if (target < base) {  // address-space wrap
        LOGW("patch rejected reason=overflow");
        return JNI_FALSE;
    }

    ModuleInfo info;
    if (!findModuleByBase(base, info)) {
        LOGW("patch rejected reason=base_not_a_module base=0x%zx", static_cast<size_t>(base));
        return JNI_FALSE;
    }
    if (!containsAddress(info, target, want.size())) {
        LOGW("patch rejected reason=outside_module base=0x%zx off=0x%zx len=%zu",
             static_cast<size_t>(base), static_cast<size_t>(off), want.size());
        return JNI_FALSE;
    }

    auto* dst = reinterpret_cast<uint8_t*>(target);

    if (expectedPrefix != nullptr) {
        std::vector<uint8_t> expect;
        if (!toBytes(env, expectedPrefix, expect)) {
            LOGW("patch rejected reason=empty_expected");
            return JNI_FALSE;
        }
        if (expect.size() != want.size()) {
            LOGW("patch rejected reason=length_mismatch expected=%zu patch=%zu", expect.size(),
                 want.size());
            return JNI_FALSE;
        }
        if (memcmp(dst, expect.data(), expect.size()) != 0) {
            LOGW("patch rejected reason=prefix_mismatch base=0x%zx off=0x%zx want=[%s] got=[%s]",
                 static_cast<size_t>(base), static_cast<size_t>(off),
                 hexOf(expect.data(), expect.size()).c_str(),
                 hexOf(dst, expect.size()).c_str());
            return JNI_FALSE;
        }
    }

    if (memcmp(dst, want.data(), want.size()) == 0) {
        LOGI("patch noop reason=already_patched base=0x%zx off=0x%zx",
             static_cast<size_t>(base), static_cast<size_t>(off));
        return JNI_FALSE;  // nothing changed
    }

    const int original = currentProt(target);
    const int rwx = PROT_READ | PROT_WRITE | PROT_EXEC;
    if (!protectRange(target, want.size(), rwx)) {
        LOGE("patch failed stage=mprotect_rwx base=0x%zx off=0x%zx", static_cast<size_t>(base),
             static_cast<size_t>(off));
        return JNI_FALSE;
    }

    memcpy(dst, want.data(), want.size());
    __builtin___clear_cache(reinterpret_cast<char*>(dst),
                            reinterpret_cast<char*>(dst) + want.size());

    // Restore what the loader originally had; RWX was only needed for the write.
    const int restore = (original < 0) ? (PROT_READ | PROT_EXEC) : original;
    if (!protectRange(target, want.size(), restore)) {
        LOGW("patch warn=mprotect_restore_failed prot=0x%x", restore);
    }

    if (memcmp(dst, want.data(), want.size()) != 0) {
        LOGE("patch failed stage=verify base=0x%zx off=0x%zx got=[%s] want=[%s]",
             static_cast<size_t>(base), static_cast<size_t>(off),
             hexOf(dst, want.size()).c_str(), hexOf(want.data(), want.size()).c_str());
        return JNI_FALSE;
    }

    LOGI("patch ok base=0x%zx off=0x%zx len=%zu bytes=[%s]", static_cast<size_t>(base),
         static_cast<size_t>(off), want.size(), hexOf(want.data(), want.size()).c_str());
    return JNI_TRUE;
}

// byte[] nativeRead(long moduleBase, long fileOffset, int len)
// Reads len bytes at moduleBase + fileOffset. Returns null when the range is not
// inside the module.
JNIEXPORT jbyteArray JNICALL
Java_com_abusegpt_cellularpro_unlock_NativeBridge_nativeRead(
        JNIEnv* env, jobject /*thiz*/, jlong moduleBase, jlong fileOffset, jint len) {
    if (moduleBase <= 0 || fileOffset < 0 || len <= 0) {
        LOGW("read rejected reason=bad_args base=0x%llx off=0x%llx len=%d",
             static_cast<unsigned long long>(moduleBase),
             static_cast<unsigned long long>(fileOffset), static_cast<int>(len));
        return nullptr;
    }
    if (len > 65536) {
        LOGW("read rejected reason=too_large len=%d", static_cast<int>(len));
        return nullptr;
    }
    const uintptr_t base = static_cast<uintptr_t>(moduleBase);
    const uintptr_t off = static_cast<uintptr_t>(fileOffset);
    const uintptr_t target = base + off;
    if (target < base) return nullptr;

    ModuleInfo info;
    if (!findModuleByBase(base, info)) {
        LOGW("read rejected reason=base_not_a_module base=0x%zx", static_cast<size_t>(base));
        return nullptr;
    }
    if (!containsAddress(info, target, static_cast<size_t>(len))) {
        LOGW("read rejected reason=outside_module base=0x%zx off=0x%zx len=%d",
             static_cast<size_t>(base), static_cast<size_t>(off), static_cast<int>(len));
        return nullptr;
    }

    jbyteArray out = env->NewByteArray(len);
    if (out == nullptr) return nullptr;
    env->SetByteArrayRegion(out, 0, len, reinterpret_cast<const jbyte*>(target));
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->DeleteLocalRef(out);
        return nullptr;
    }
    LOGI("read ok base=0x%zx off=0x%zx len=%d bytes=[%s]", static_cast<size_t>(base),
         static_cast<size_t>(off), static_cast<int>(len),
         hexOf(reinterpret_cast<const uint8_t*>(target), static_cast<size_t>(len)).c_str());
    return out;
}

// long[] nativeScan(long moduleBase, byte[] pattern, byte[] mask, int maxHits)
// Searches only the module's executable PT_LOAD segments. A non-zero mask byte
// means "compare this byte"; zero is a wildcard. Returns virtual offsets
// (address - moduleBase) of every hit, up to maxHits.
JNIEXPORT jlongArray JNICALL
Java_com_abusegpt_cellularpro_unlock_NativeBridge_nativeScan(
        JNIEnv* env, jobject /*thiz*/, jlong moduleBase, jbyteArray pattern,
        jbyteArray mask, jint maxHits) {
    if (pattern == nullptr || mask == nullptr) {
        LOGW("scan rejected reason=null_pattern");
        return nullptr;
    }
    std::vector<uint8_t> pat;
    std::vector<uint8_t> msk;
    if (!toBytes(env, pattern, pat) || !toBytes(env, mask, msk)) {
        LOGW("scan rejected reason=empty_input");
        return nullptr;
    }
    if (pat.size() != msk.size()) {
        LOGW("scan rejected reason=length_mismatch pattern=%zu mask=%zu", pat.size(), msk.size());
        return nullptr;
    }
    if (pat.size() > 1024) {
        LOGW("scan rejected reason=pattern_too_long len=%zu", pat.size());
        return nullptr;
    }
    if (maxHits <= 0) return nullptr;
    const size_t hitCap = static_cast<size_t>(maxHits > 4096 ? 4096 : maxHits);

    const uintptr_t base = static_cast<uintptr_t>(moduleBase);
    ModuleInfo info;
    if (base == 0 || !findModuleByBase(base, info)) {
        LOGW("scan rejected reason=base_not_a_module base=0x%zx", static_cast<size_t>(base));
        return nullptr;
    }

    // A byte that is not a wildcard anywhere in the pattern gives a cheap
    // memchr pre-filter; pick the first such position.
    size_t anchor = 0;
    bool haveAnchor = false;
    for (size_t i = 0; i < pat.size(); ++i) {
        if (msk[i] != 0) {
            anchor = i;
            haveAnchor = true;
            break;
        }
    }
    if (!haveAnchor) {
        LOGW("scan rejected reason=all_wildcards");
        return nullptr;
    }

    std::vector<jlong> hits;
    const size_t kMaxBytesPerSegment = 64u * 1024u * 1024u;  // 64 MiB hard cap
    const size_t plen = pat.size();

    for (const auto& seg : info.segments) {
        if (!seg.exec) continue;
        if (seg.end <= seg.start) continue;
        size_t span = static_cast<size_t>(seg.end - seg.start);
        if (span > kMaxBytesPerSegment) {
            LOGW("scan clamp segment base=0x%zx span=0x%zx", static_cast<size_t>(seg.start), span);
            span = kMaxBytesPerSegment;
        }
        if (span < plen) continue;
        const auto* begin = reinterpret_cast<const uint8_t*>(seg.start);
        // last usable start position inside this segment
        const uint8_t* last = begin + (span - plen);
        const uint8_t* cur = begin;
        while (cur <= last && hits.size() < hitCap) {
            const void* found = memchr(cur + anchor, pat[anchor],
                                       static_cast<size_t>(last - cur) + 1);
            if (found == nullptr) break;
            const auto* cand = static_cast<const uint8_t*>(found) - anchor;
            if (cand < begin) {  // anchor early in segment; advance one byte
                cur = static_cast<const uint8_t*>(found) + 1;
                continue;
            }
            bool ok = true;
            for (size_t i = 0; i < plen; ++i) {
                if (msk[i] != 0 && cand[i] != pat[i]) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                hits.push_back(static_cast<jlong>(reinterpret_cast<uintptr_t>(cand) - base));
                cur = cand + 1;
            } else {
                cur = cand + 1;
            }
        }
        if (hits.size() >= hitCap) break;
    }

    LOGI("scan done base=0x%zx pattern=%zu hits=%zu", static_cast<size_t>(base), plen,
         hits.size());
    jlongArray out = env->NewLongArray(static_cast<jsize>(hits.size()));
    if (out == nullptr) return nullptr;
    if (!hits.empty()) {
        env->SetLongArrayRegion(out, 0, static_cast<jsize>(hits.size()), hits.data());
        if (env->ExceptionCheck() != JNI_FALSE) {
            env->DeleteLocalRef(out);
            return nullptr;
        }
    }
    return out;
}

}  // extern "C"
