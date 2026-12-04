package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.io.File

/**
 * Records every file the app opens for writing.
 *
 * Export runs and reports 「导出结束」 but produces no file anywhere on disk, so the
 * question is whether the writer is never reached or reached and failing. Guessing at
 * native writers is expensive; watching the Java file layer answers it directly.
 *
 * Only write-side constructors are hooked, and only paths that look like app output are
 * logged, so the trace stays readable on a chatty app.
 */
object WriteTrace {

    private val INTERESTING = listOf(
        "Cellul", "cellular", ".csv", ".kml", ".txt", ".pcap", ".log", "signal", "SIGNAL",
    )

    fun install(api: XposedModule, cl: ClassLoader) {
        hook(api, cl, "java.io.FileOutputStream", "(Ljava/io/File;)V")
        hook(api, cl, "java.io.FileOutputStream", "(Ljava/io/File;Z)V")
        hook(api, cl, "java.io.FileOutputStream", "(Ljava/lang/String;)V")
        hook(api, cl, "java.io.FileOutputStream", "(Ljava/lang/String;Z)V")
        hook(api, cl, "java.io.FileWriter", "(Ljava/io/File;)V")
        hook(api, cl, "java.io.FileWriter", "(Ljava/lang/String;)V")
    }

    private fun hook(api: XposedModule, cl: ClassLoader, cls: String, sig: String) {
        val c = try {
            Class.forName(cls, false, cl)
        } catch (_: Throwable) {
            return
        }
        val method = c.declaredConstructors.firstOrNull { con ->
            val types = con.parameterTypes
            val want = if (sig.contains("File;")) File::class.java else String::class.java
            types.isNotEmpty() && types[0] == want
        } ?: return
        try {
            api.hook(method).setId("cvip_wt_${cls.substringAfterLast('.')}_${method.parameterCount}")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val arg = chain.getArg(0)
                    val path = when (arg) {
                        is File -> arg.absolutePath
                        is String -> arg
                        else -> null
                    }
                    if (path != null && INTERESTING.any { path.contains(it) }) {
                        MLog.i("event=write_open path=$path")
                    }
                    try {
                        chain.proceed()
                    } catch (t: Throwable) {
                        if (path != null && INTERESTING.any { path.contains(it) }) {
                            MLog.w("event=write_failed path=$path reason=$t")
                        }
                        throw t
                    }
                }
        } catch (t: Throwable) {
            MLog.w("event=wt_hook_fail cls=$cls reason=$t")
        }
    }
}
