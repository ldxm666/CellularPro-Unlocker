package com.abusegpt.cellularpro.unlock

import android.content.Context
import java.io.File
import java.util.zip.ZipFile

/**
 * Thin Kotlin surface over `libcellularvip_native.so`.
 *
 * LSPosed modules live in a different class-loader and native-library search
 * path than the host app, so a plain `System.loadLibrary` is not guaranteed to
 * resolve the shipped `.so`. [ensureLoaded] therefore walks a short ladder of
 * strategies and returns false instead of throwing when every one of them
 * fails: a missing native layer must never take the Java hooks down with it.
 */
object NativeBridge {

    private const val LIB_NAME = "cellularvip_native"
    private const val LIB_ENTRY = "lib/arm64-v8a/lib$LIB_NAME.so"
    private const val MODULE_PACKAGE = "com.abusegpt.cellularpro.unlock"

    /** The library the native layer is validated against on this build. */
    const val PROBE_MODULE = "libQualcommAdapter.so"

    @Volatile
    private var loadState = 0  // 0 = untried, 1 = loaded, -1 = failed

    @Volatile
    private var loadVia = "none"

    // ---------------------------------------------------------------- externals

    external fun nativeFindModule(soname: String): Long

    external fun nativeFindSymbol(soname: String, symbol: String): Long

    external fun nativePatch(
        moduleBase: Long,
        fileOffset: Long,
        expectedPrefix: ByteArray?,
        patch: ByteArray,
    ): Boolean

    external fun nativeRead(moduleBase: Long, fileOffset: Long, len: Int): ByteArray?

    external fun nativeScan(
        moduleBase: Long,
        pattern: ByteArray,
        mask: ByteArray,
        maxHits: Int,
    ): LongArray?

    // ---------------------------------------------------------------- loading

    /** True once the library is mapped into this process. */
    fun isLoaded(): Boolean = loadState == 1

    fun loadedVia(): String = loadVia

    /**
     * Loads the native library exactly once. Returns false (and logs why) when
     * every strategy failed; never throws.
     *
     * @param context host-app context when one is available. May be null on the
     *   first attempt, in which case the module APK and a writable cache dir are
     *   resolved without it.
     */
    @Synchronized
    fun ensureLoaded(context: Context?): Boolean {
        if (loadState == 1) return true
        if (loadState == -1) return false

        // 1. Normal library search path. Works when the module's native library
        //    directory is reachable from the host namespace.
        try {
            System.loadLibrary(LIB_NAME)
            return onLoaded("System.loadLibrary")
        } catch (e: UnsatisfiedLinkError) {
            MLog.w("event=native_load_miss via=loadLibrary reason=${e.message}")
        } catch (t: Throwable) {
            MLog.w("event=native_load_miss via=loadLibrary reason=$t")
        }

        val apkPath = resolveModuleApkPath(context)
        MLog.i("event=native_module_apk path=${apkPath ?: "unresolved"}")

        // 2. Extracted native-library directory of the module APK, if Android
        //    unpacked the .so at install time.
        val nativeDir = resolveOwnNativeDir(context)
        if (nativeDir != null) {
            val candidate = File(nativeDir, "lib$LIB_NAME.so")
            if (candidate.isFile && candidate.canRead()) {
                try {
                    System.load(candidate.absolutePath)
                    return onLoaded("nativeLibraryDir:${candidate.absolutePath}")
                } catch (t: Throwable) {
                    MLog.w("event=native_load_miss via=nativeLibraryDir path=${candidate.absolutePath} reason=$t")
                }
            }
        }

        // 3. Load straight out of the module APK. The linker understands
        //    "<apk>!/lib/<abi>/<name>.so" when the entry is stored uncompressed.
        if (apkPath != null) {
            try {
                System.load("$apkPath!/$LIB_ENTRY")
                return onLoaded("apk-zip:$apkPath!/$LIB_ENTRY")
            } catch (t: Throwable) {
                MLog.w("event=native_load_miss via=apk_zip reason=$t")
            }
        }

        // 4. Extract to a writable cache dir and load the file. This is the
        //    conventional fallback for LSPosed modules.
        if (apkPath != null) {
            val dir = resolveCacheDir(context)
            if (dir == null) {
                MLog.w("event=native_load_miss via=apk_extract reason=no_writable_dir")
            } else {
                try {
                    val target = File(dir, "lib$LIB_NAME.so")
                    extractFromApk(apkPath, target)
                    if (target.isFile && target.length() > 0) {
                        System.load(target.absolutePath)
                        return onLoaded("apk-extract:${target.absolutePath}")
                    }
                    MLog.w("event=native_load_miss via=apk_extract reason=empty_file")
                } catch (t: Throwable) {
                    MLog.w("event=native_load_miss via=apk_extract reason=$t")
                }
            }
        }

        loadState = -1
        MLog.e("event=native_load_failed lib=$LIB_NAME apk=${apkPath ?: "unresolved"}")
        return false
    }

    /**
     * Loads the library and then, on a background thread, waits for the target
     * library to appear and logs the native proof-of-life: load base, a 16-byte
     * read at offset 0 (the ELF header) and a small masked scan of an
     * executable segment.
     */
    fun ensureLoadedAndProbe(context: Context?): Boolean {
        if (!ensureLoaded(context)) return false
        startProbeOnce()
        return true
    }

    private fun onLoaded(via: String): Boolean {
        loadState = 1
        loadVia = via
        MLog.i("event=native_load_ok lib=$LIB_NAME via=$via")
        return true
    }

    // ---------------------------------------------------------------- probing

    @Volatile
    private var probeStarted = false

    private fun startProbeOnce() {
        if (probeStarted) return
        probeStarted = true
        val t = Thread({ runProbe() }, "cvip-native-probe")
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        try {
            t.start()
        } catch (e: Throwable) {
            MLog.w("event=native_probe_not_started reason=$e")
        }
    }

    /**
     * `libQualcommAdapter.so` is loaded by the app during its own start-up, which
     * can land after this hook runs, so the probe retries for a bounded window
     * instead of reporting a one-shot miss.
     */
    private fun runProbe() {
        try {
            var base = 0L
            val deadline = System.currentTimeMillis() + 60_000L
            var attempt = 0
            while (System.currentTimeMillis() < deadline) {
                attempt++
                try {
                    base = nativeFindModule(PROBE_MODULE)
                } catch (t: Throwable) {
                    MLog.w("event=native_probe_error attempt=$attempt reason=$t")
                    return
                }
                if (base != 0L) break
                try {
                    Thread.sleep(500L)
                } catch (_: InterruptedException) {
                    return
                }
            }

            if (base == 0L) {
                MLog.w("event=native_probe_miss module=$PROBE_MODULE attempts=$attempt")
                return
            }

            MLog.i(
                "event=native_probe_module module=$PROBE_MODULE " +
                    "base=0x${java.lang.Long.toHexString(base)} attempt=$attempt"
            )

            // Read the first 16 bytes of the image: the ELF header.
            val head = try {
                nativeRead(base, 0L, 16)
            } catch (t: Throwable) {
                MLog.w("event=native_probe_read_failed reason=$t")
                null
            }
            if (head != null) {
                MLog.i(
                    "event=native_read16 module=$PROBE_MODULE offset=0x0 len=${head.size} " +
                        "hex=${hex(head)}"
                )
            } else {
                MLog.w("event=native_read16_null module=$PROBE_MODULE offset=0x0")
            }

            // Masked scan of the executable segments for a RET instruction.
            val hits = try {
                nativeScan(base, byteArrayOf(0xC0.toByte(), 0x03, 0x5F.toByte(), 0xD6.toByte()),
                    byteArrayOf(1, 1, 1, 1), 4)
            } catch (t: Throwable) {
                MLog.w("event=native_probe_scan_failed reason=$t")
                null
            }
            if (hits != null) {
                val pretty = hits.take(4).joinToString(",") { "0x" + java.lang.Long.toHexString(it) }
                MLog.i("event=native_scan_ret module=$PROBE_MODULE hits=${hits.size} offsets=$pretty")
            }

            patchSelfTest()
        } catch (t: Throwable) {
            MLog.w("event=native_probe_failed reason=$t")
        }
    }

    /**
     * Exercises nativePatch end-to-end without touching the target library.
     *
     * The bytes at offset 8 of an ELF64 header are `e_ident[EI_ABIVERSION]` plus
     * three `EI_PAD` bytes: the loader reads them once at map time and never
     * again, so rewriting them in place is inert. The first PT_LOAD of our own
     * image is mapped read-only, which also proves the mprotect step really runs.
     * The original bytes are written back before returning.
     */
    private fun patchSelfTest() {
        val self = try {
            nativeFindModule("lib$LIB_NAME.so")
        } catch (t: Throwable) {
            MLog.w("event=native_patchtest_skip reason=$t")
            return
        }
        if (self == 0L) {
            MLog.w("event=native_patchtest_skip reason=own_module_not_found")
            return
        }

        val offset = 8L
        val before = nativeRead(self, offset, 4) ?: run {
            MLog.w("event=native_patchtest_skip reason=read_back_failed")
            return
        }
        val scratch = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte())

        val wrote = nativePatch(self, offset, before, scratch)
        val after = nativeRead(self, offset, 4)
        val restored = if (after != null) nativePatch(self, offset, after, before) else false
        val finalBytes = nativeRead(self, offset, 4)

        MLog.i(
            "event=native_patchtest base=0x${java.lang.Long.toHexString(self)} " +
                "offset=0x${java.lang.Long.toHexString(offset)} " +
                "before=${hex(before)} wrote=$wrote after=${after?.let { hex(it) } ?: "null"} " +
                "restored=$restored final=${finalBytes?.let { hex(it) } ?: "null"}"
        )
    }

    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 3)
        for (i in bytes.indices) {
            if (i != 0) sb.append(' ')
            val v = bytes[i].toInt() and 0xFF
            sb.append(Character.forDigit(v ushr 4, 16))
            sb.append(Character.forDigit(v and 0x0F, 16))
        }
        return sb.toString()
    }

    // ------------------------------------------------- module APK / dir lookup

    /**
     * Path of the module's own APK. Read from the dex element that loaded this
     * class, which is the only source that is correct by construction when the
     * module runs inside another app's process.
     */
    private fun resolveModuleApkPath(context: Context?): String? {
        classLoaderApk()?.let { return it }

        try {
            if (context != null) {
                val ai = context.packageManager.getApplicationInfo(MODULE_PACKAGE, 0)
                if (ai.sourceDir != null) return ai.sourceDir
            }
        } catch (t: Throwable) {
            MLog.w("event=native_apk_lookup_miss via=pm reason=$t")
        }

        try {
            val app = currentApplication()
            if (app != null) {
                val ai = app.packageManager.getApplicationInfo(MODULE_PACKAGE, 0)
                if (ai.sourceDir != null) return ai.sourceDir
            }
        } catch (t: Throwable) {
            MLog.w("event=native_apk_lookup_miss via=activity_thread reason=$t")
        }
        return null
    }

    /** First dex path of the class-loader that owns this class: the module APK. */
    private fun classLoaderApk(): String? {
        try {
            val cl = NativeBridge::class.java.classLoader ?: return null
            var cur: ClassLoader? = cl
            while (cur != null) {
                if (cur is dalvik.system.BaseDexClassLoader) {
                    val pathList = field(cur, "pathList") ?: return null
                    val elements = field(pathList, "dexElements") as? Array<*> ?: return null
                    for (el in elements) {
                        if (el == null) continue
                        val p = field(el, "path")
                        if (p is File && p.isFile && p.name.endsWith(".apk")) return p.absolutePath
                        if (p is String && p.endsWith(".apk") && File(p).isFile) return p
                    }
                    return null
                }
                cur = cur.parent
            }
        } catch (t: Throwable) {
            MLog.w("event=native_apk_lookup_miss via=classloader reason=$t")
        }
        return null
    }

    private fun resolveOwnNativeDir(context: Context?): String? {
        try {
            if (context != null) {
                val ai = context.packageManager.getApplicationInfo(MODULE_PACKAGE, 0)
                if (!ai.nativeLibraryDir.isNullOrEmpty()) return ai.nativeLibraryDir
            }
        } catch (_: Throwable) {
            // fall through
        }
        try {
            val app = currentApplication()
            if (app != null) {
                val ai = app.packageManager.getApplicationInfo(MODULE_PACKAGE, 0)
                if (!ai.nativeLibraryDir.isNullOrEmpty()) return ai.nativeLibraryDir
            }
        } catch (_: Throwable) {
            // fall through
        }
        return null
    }

    /**
     * A writable directory for the extracted copy. When no Context is available
     * the host app's own code-cache directory is derived from
     * /proc/self/cmdline, which works because the code runs in that app's uid.
     */
    private fun resolveCacheDir(context: Context?): File? {
        context?.let { return usableDir(File(it.codeCacheDir, "cvip_native")) }

        try {
            val app = currentApplication()
            if (app != null) return usableDir(File(app.codeCacheDir, "cvip_native"))
        } catch (_: Throwable) {
            // fall through
        }

        val pkg = processPackageName()
        if (pkg != null) {
            usableDir(File("/data/data/$pkg/code_cache/cvip_native"))?.let { return it }
            usableDir(File("/data/data/$pkg/cache/cvip_native"))?.let { return it }
        }
        val tmp = System.getProperty("java.io.tmpdir")
        if (!tmp.isNullOrEmpty()) usableDir(File(tmp, "cvip_native"))?.let { return it }
        return null
    }

    private fun usableDir(dir: File): File? {
        try {
            if (!dir.isDirectory && !dir.mkdirs()) return null
            if (!dir.isDirectory || !dir.canWrite()) return null
            return dir
        } catch (_: Throwable) {
            return null
        }
    }

    private fun processPackageName(): String? {
        try {
            val cmdline = File("/proc/self/cmdline").readBytes()
            val end = cmdline.indexOf(0)
            val raw = if (end >= 0) cmdline.copyOfRange(0, end) else cmdline
            val name = String(raw, Charsets.UTF_8).trim()
            if (name.isEmpty()) return null
            // Drop a ":remote" style suffix so the data dir stays the base one.
            return name.substringBefore(':')
        } catch (_: Throwable) {
            return null
        }
    }

    private fun currentApplication(): Context? {
        try {
            val at = Class.forName("android.app.ActivityThread")
            val current = at.getMethod("currentApplication").invoke(null)
            return current as? Context
        } catch (_: Throwable) {
            return null
        }
    }

    private fun field(target: Any, name: String): Any? {
        var c: Class<*>? = target.javaClass
        while (c != null) {
            try {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                return f.get(target)
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            } catch (_: Throwable) {
                return null
            }
        }
        return null
    }

    private fun extractFromApk(apkPath: String, target: File) {
        ZipFile(apkPath).use { zip ->
            val entry = zip.getEntry(LIB_ENTRY)
                ?: throw IllegalStateException("entry $LIB_ENTRY not found in $apkPath")
            zip.getInputStream(entry).use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
        }
    }
}
