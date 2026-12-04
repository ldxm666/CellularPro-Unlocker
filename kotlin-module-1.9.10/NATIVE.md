# NATIVE.md — native hooking infrastructure

Single library: `lib/arm64-v8a/libcellularvip_native.so`, built by CMake from
`app/src/main/cpp/native_patch.cpp`. Pure libc/JNI — no Dobby, no ShadowHook.

- NDK `26.3.11579264`, CMake `3.22.1`, `ANDROID_STL=c++_static` (verified `NEEDED`:
  `liblog.so libm.so libdl.so libc.so` only — no `libc++_shared.so`, so the load
  cannot fail on a missing runtime in the *host* app's library path).
- ABI filter: `arm64-v8a` only.
- Kotlin surface: `com.abusegpt.cellularpro.unlock.NativeBridge`.
- Log tags: `CellularVipNative` (logcat, from C++) and `CellularVipUnlock`
  (LSPosed module log, from `MLog`).

---

## 1. Exported JNI functions

All exported with `JNIEXPORT` + default visibility (the target is compiled with
`-fvisibility=hidden`), and named
`Java_com_abusegpt_cellularpro_unlock_NativeBridge_<method>`.

| JNI symbol | Kotlin declaration | Returns |
|---|---|---|
| `..._nativeFindModule` | `external fun nativeFindModule(soname: String): Long` | load base, `0` when not loaded |
| `..._nativeFindSymbol` | `external fun nativeFindSymbol(soname: String, symbol: String): Long` | symbol address, `0` when absent |
| `..._nativePatch` | `external fun nativePatch(moduleBase: Long, fileOffset: Long, expectedPrefix: ByteArray?, patch: ByteArray): Boolean` | `true` only if bytes changed **and** read back identical |
| `..._nativeRead` | `external fun nativeRead(moduleBase: Long, fileOffset: Long, len: Int): ByteArray?` | `len` bytes, `null` on bad input |
| `..._nativeScan` | `external fun nativeScan(moduleBase: Long, pattern: ByteArray, mask: ByteArray, maxHits: Int): LongArray?` | match offsets relative to base, up to `maxHits` |

### Semantics

**`nativeFindModule(soname)`** — walks `dl_iterate_phdr` and matches `dlpi_name`
with `strstr`, so a full path such as
`/data/app/~~…/lib/arm64/libQualcommAdapter.so` is found from the bare soname.
The returned base is `dlpi_addr + min(p_vaddr)` over `PT_LOAD` — equal to
`dlpi_addr` for every image whose first segment starts at vaddr 0.

**`nativeFindSymbol(soname, symbol)`** — resolves an exported dynamic symbol via
`dlopen(RTLD_NOLOAD) + dlsym` (the refcount is dropped immediately). If the
handle cannot be obtained it falls back to a bounded linear walk of
`DT_SYMTAB`/`DT_STRTAB` from `PT_DYNAMIC`. `libQualcommAdapter.so` exports
nothing useful, so `0` is the expected result and is not an error.

**`nativePatch(base, fileOffset, expectedPrefix, patch)`** — the reusable
patcher. Order of operations:

1. Reject `patch == null`, empty patch, patch longer than 4096 bytes, negative
   offset, or an address that wraps.
2. Re-resolve the module from `base` (by comparing computed load bases) and
   reject any target outside that module's own `PT_LOAD` ranges. An arbitrary
   base can therefore never be written to.
3. If `expectedPrefix != null`: require equal lengths and an exact `memcmp`
   match against current memory, otherwise write nothing and return `false`.
4. If the bytes already equal `patch`, return `false` (`patch noop
   reason=already_patched`) — no write, no cache flush.
5. `mprotect` the page-aligned range to `PROT_READ|PROT_WRITE|PROT_EXEC`.
6. `memcpy`, then `__builtin___clear_cache(dst, dst + len)`.
7. Restore the protection the kernel had before the call (read from
   `/proc/self/maps`; `PROT_READ|PROT_EXEC` if that cannot be determined).
8. `memcmp` the destination against `patch`; return `true` only on exact match.

**`nativeRead(base, fileOffset, len)`** — same address validation, `len` capped
at 65536, returns a fresh `byte[]`. Every successful read is hex-logged.

**`nativeScan(base, pattern, mask, maxHits)`** — scans **only** `PT_LOAD`
segments with `p_flags & PF_X`, reading from `dlpi_addr + p_vaddr`; `p_memsz` is
fully mapped by the loader, so no unmapped memory is touched. Per-segment span is
clamped to 64 MiB, hits to 4096. A non-zero mask byte means "compare", zero is a
wildcard; the first compared byte is used as a `memchr` anchor. Returned offsets
are `address - moduleBase` (virtual/file offset relative to the image base).

### Failure behaviour

Every path returns `0` / `false` / `null` / empty array instead of throwing or
crashing; the reason is logged at `W` or `E`. There is no `abort()`, no unchecked
pointer dereference, and no allocation inside a callback.

---

## 2. Calling it from Kotlin

```kotlin
val loaded = NativeBridge.ensureLoadedAndProbe(context)   // context may be null

if (loaded) {
    val base = NativeBridge.nativeFindModule("libQualcommAdapter.so")
    if (base != 0L) {
        val head = NativeBridge.nativeRead(base, 0L, 16)          // ByteArray?
        val hits = NativeBridge.nativeScan(                        // LongArray?
            base,
            byteArrayOf(0xC0.toByte(), 0x03, 0x5F.toByte(), 0xD6.toByte()), // ret
            byteArrayOf(1, 1, 1, 1),
            8,
        )
        // Guarded write: only applies when the current bytes match `expect`.
        val expect = NativeBridge.nativeRead(base, 0x3ECECL, 4)
        val ok = NativeBridge.nativePatch(base, 0x3ECECL, expect, byteArrayOf(0x1F, 0x20, 0x03, 0xD5.toByte()))
    }
}
```

`NativeBridge` also exposes `isLoaded(): Boolean`, `loadedVia(): String`, and
`hex(ByteArray): String`.

### Loading strategy (`ensureLoaded` / `ensureLoadedAndProbe`)

Tried in order; each failure is logged as `event=native_load_miss via=…`:

1. `System.loadLibrary("cellularvip_native")` — **this is the path that actually
   works** on LSPosed 2.2.1; see the log line below.
2. The module APK's own `nativeLibraryDir` + `/libcellularvip_native.so`.
3. `System.load("<moduleApk>!/lib/arm64-v8a/libcellularvip_native.so")` — the
   `.so` is stored uncompressed in the APK, so the linker can map it in place.
4. Extract `lib/arm64-v8a/libcellularvip_native.so` from the module APK to a
   writable cache dir, then `System.load(path)`. The APK path comes from the
   module's own class-loader dex element (correct even inside the host process);
   the cache dir is `context.codeCacheDir`, else the host app's
   `code_cache/cvip_native` derived from `/proc/self/cmdline`.

`ensureLoaded` never throws: a total failure sets the state to failed, logs
`event=native_load_failed` and returns `false`. `ensureLoadedAndProbe` then
starts a daemon thread that retries `nativeFindModule` every 500 ms for 60 s
(the target `.so` loads after the hook runs — the observed find happened on
attempt 2), logs the base, a 16-byte read at offset 0 and a 4-byte `RET` scan,
then runs the patch self-test.

The Java/kotlin hook code is unaffected by any of this: `CellularVipModule`
calls one thing inside its own `try/catch`.

---

## 3. Proof from the device (serial 975aaf17)

Built with

```powershell
$env:JAVA_HOME="D:\JDK"
& "$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.9-bin\*\gradle-8.9\bin\gradle.bat" --no-daemon assembleRelease
```

`app/build/outputs/apk/release/app-release.apk` (1 009 109 bytes) contains:

```
lib/arm64-v8a/libcellularvip_native.so   332168 bytes, stored (uncompressed)
```

Exported symbols (`llvm-nm -D --defined-only`):

```
T Java_com_abusegpt_cellularpro_unlock_NativeBridge_nativeFindModule
T Java_com_abusegpt_cellularpro_unlock_NativeBridge_nativeFindSymbol
T Java_com_abusegpt_cellularpro_unlock_NativeBridge_nativePatch
T Java_com_abusegpt_cellularpro_unlock_NativeBridge_nativeRead
T Java_com_abusegpt_cellularpro_unlock_NativeBridge_nativeScan
```

Installed with `pm install -r -d`, app restarted with
`am force-stop … && am start -n make.more.r2d2.cellular_pro/.activity.SplashGuideActivity`.
Top activity afterwards: `make.more.r2d2.cellular_pro/.activity.MonitorActivity`.

### Exact log lines (module log, tag `CellularVipUnlock`)

```
event=install_complete pkg=make.more.r2d2.cellular_pro
event=native_load_ok lib=cellularvip_native via=System.loadLibrary
event=native_bridge pkg=make.more.r2d2.cellular_pro loaded=true via=System.loadLibrary
event=native_probe_module module=libQualcommAdapter.so base=0x7240229000 attempt=2
event=native_read16 module=libQualcommAdapter.so offset=0x0 len=16 hex=7f 45 4c 46 02 01 01 00 00 00 00 00 00 00 00 00
event=native_scan_ret module=libQualcommAdapter.so hits=4 offsets=0x3ecec,0x3ecfc,0x3ed5c,0x3ef68
event=native_patchtest base=0x724cd5e000 offset=0x8 before=00 00 00 00 wrote=true after=aa bb cc dd restored=true final=00 00 00 00
```

### Same events from logcat (tag `CellularVipNative`)

```
find_module soname=libQualcommAdapter.so base=0x7240229000 bias=0x7240229000 segments=2
read ok base=0x7240229000 off=0x0 len=16 bytes=[7f 45 4c 46 02 01 01 00 00 00 00 00 00 00 00 00]
scan done base=0x7240229000 pattern=4 hits=4
find_module soname=libcellularvip_native.so base=0x724cd5e000 bias=0x724cd5e000 segments=3
read ok base=0x724cd5e000 off=0x8 len=4 bytes=[00 00 00 00]
patch ok base=0x724cd5e000 off=0x8 len=4 bytes=[aa bb cc dd]
patch ok base=0x724cd5e000 off=0x8 len=4 bytes=[00 00 00 00]
```

### The test byte offset

**`moduleBase + 0x0`, 16 bytes** — the ELF header of `libQualcommAdapter.so`.
Expected and observed content:

```
7f 45 4c 46 02 01 01 00 00 00 00 00 00 00 00 00
 |  |  |  |
 |  |  |  +-- EI_CLASS    = 2  (ELFCLASS64)
 |  |  +----- EI_DATA     = 1  (ELFDATA2LSB)
 |  +-------- EI_VERSION  = 1
 +----------- EI_MAG      = 0x7F 'E' 'L' 'F'
```

Observed base on the verification run: **`0x7240229000`** (ASLR-randomised per
process — `0x7240c37000` on the preceding run of the same build). The image
reports `segments=2` (two `PT_LOAD` segments).

The patch self-test used **`moduleBase + 0x8`, 4 bytes** of *our own* image — the
inert `e_ident[EI_ABIVERSION]` + `EI_PAD[0..2]` bytes, which the loader reads once
at map time and never again. It proves the whole write path (page-align,
mprotect RWX over a read-only mapping, write, cache flush, read-back verify,
protection restore) and the bytes are written back in the same call. It ended at
`final=00 00 00 00`, i.e. the image was left exactly as found.

---

## 4. Notes / limitations

- `app/src/main/cpp/cvip.cpp` is a leftover from an earlier round and is **not**
  part of this build (the CMake target compiles `native_patch.cpp` only). It is
  left on disk untouched; rename or delete it if it gets in the way.
- `nativePatch` is not atomic: it widens one page to RWX for the duration of the
  copy. Fine for one-shot patches on a quiescent image; a live hot-patch of an
  executing function still needs the usual trampoline/instruction-ordering care,
  and a 4-byte write can tear a 32-bit ARM64 instruction in principle — patching
  whole instructions from an aligned offset avoids that.
- `nativeScan` is linear over executable segments (a few MB on this image); it is
  a discovery tool, not a hot-path API.
- No instruction-cache coherence beyond `__builtin___clear_cache`, no trampoline
  allocation, no symbol resolution for non-exported (local) functions — use
  `nativeScan` for those.
