package com.abusegpt.cellularpro.unlock

import android.content.Context
import io.github.libxposed.api.XposedModule

/**
 * Applies native instruction patches listed in a file inside the target's own
 * data directory.
 *
 * Why a file: the remaining premium gates are native bodies that never cross back
 * into Java. The native layer dispatches these methods through function pointers,
 * so a Java-level hook on the method is bypassed entirely — the instruction at the
 * stub has to change. Discovering an offset and then rebuilding the APK for every
 * attempt is far too slow, so the patch list is a plain text file the test harness
 * can rewrite from the shell:
 *
 *     /data/data/make.more.r2d2.cellular_pro/files/cvip_patch.txt
 *
 * One patch per line, `#` comments ignored:
 *
 *     <offsetHex>|<expectedHex|->|<newHex>
 *
 * `expectedHex` guards against a stale list: the write only happens when the
 * bytes at the offset still match, so a wrong offset can never corrupt an
 * unrelated function. Every write is read back and logged.
 */
object NativePatcher {

    private const val PATCH_FILE = "cvip_patch.txt"
    private const val SONAME = "libQualcommAdapter.so"

    fun install(api: XposedModule, context: Context?) {
        if (context == null) {
            MLog.w("event=patch_no_context")
            return
        }
        if (!NativeBridge.ensureLoaded(context)) {
            MLog.w("event=patch_native_unavailable")
            return
        }
        val specs = try {
            readSpecs(context)
        } catch (t: Throwable) {
            MLog.w("event=patch_read_failed reason=$t")
            return
        }
        if (specs.isEmpty()) {
            MLog.i("event=patch_none")
            return
        }
        Thread { run(specs) }.apply { isDaemon = true }.start()
    }

    private fun readSpecs(context: Context): List<String> {
        val f = java.io.File(context.filesDir, PATCH_FILE)
        if (!f.isFile) return emptyList()
        return f.readLines()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
    }

    private fun run(specs: List<String>) {
        var base = 0L
        var attempt = 0
        while (base == 0L && attempt < 60) {
            base = NativeBridge.nativeFindModule(SONAME)
            if (base == 0L) {
                attempt++
                try {
                    Thread.sleep(500)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
        if (base == 0L) {
            MLog.w("event=patch_no_module_timeout")
            return
        }
        MLog.i("event=patch_module_ready base=0x${java.lang.Long.toHexString(base)} attempts=$attempt")
        for (spec in specs) apply(spec, base)
    }

    private fun apply(spec: String, base: Long) {
        val parts = spec.split('|')
        if (parts.size != 3) {
            MLog.w("event=patch_bad_spec spec=$spec")
            return
        }
        val offset = parts[0].trim().removePrefix("0x").toLongOrNull(16)
        val expected = if (parts[1].trim() == "-") null else hex(parts[1])
        val patch = hex(parts[2])
        if (offset == null || patch.isEmpty()) {
            MLog.w("event=patch_bad_spec spec=$spec")
            return
        }
        val before = NativeBridge.nativeRead(base, offset, patch.size)?.let { toHex(it) }
        val ok = NativeBridge.nativePatch(base, offset, expected, patch)
        val after = NativeBridge.nativeRead(base, offset, patch.size)?.let { toHex(it) }
        MLog.i(
            "event=patch off=0x${java.lang.Long.toHexString(offset)} " +
                "before=$before wrote=$ok after=$after"
        )
    }

    private fun hex(s: String): ByteArray {
        val clean = s.trim().replace(" ", "").replace(":", "")
        if (clean.isEmpty() || clean.length % 2 != 0) return ByteArray(0)
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return ByteArray(0)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun toHex(b: ByteArray): String = b.joinToString(" ") { String.format("%02x", it) }
}
