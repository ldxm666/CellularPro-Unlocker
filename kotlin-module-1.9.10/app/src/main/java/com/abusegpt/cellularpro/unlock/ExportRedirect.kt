package com.abusegpt.cellularpro.unlock

import android.view.View
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Method

/**
 * Makes the toolbar export button work.
 *
 * `btn_export` (top bar, right of the record button) does nothing when tapped: no
 * dialog, no file written under `/sdcard/CellularPro`, no crash, no log. Same shape as
 * the menu rows that silently return when the native handler decides the user is not
 * entitled. The export implementation itself is reachable — it is a native method on
 * the visible fragment (`FragmentSignal.exportSignal(Z,Z,Z)V`), so calling it directly
 * is what the button was supposed to do.
 *
 * Strategy: intercept `View#performClick()` for that one view id, invoke the fragment's
 * export method, and skip the original handler. The fragment instance is captured when
 * a signal fragment resumes, because the export method is an instance method.
 *
 * Everything is logged, including failures, so a silent button can never again be
 * mistaken for a working one.
 */
object ExportRedirect {

    private const val PKG = "make.more.r2d2.cellular_pro"
    private const val SIGNAL_FRAGMENT = "$PKG.fragment.FragmentSignal"
    private const val EXPORT_ID_NAME = "btn_export"

    @Volatile
    private var exportId = -1

    @Volatile
    private var signalFrag: WeakReference<Any>? = null

    @Volatile
    private var exportMethod: Method? = null

    @Volatile
    private var contextRef: WeakReference<android.content.Context>? = null

    private const val ARG_FILE = "cvip_export.txt"

    /**
     * Argument triple for exportSignal.
     *
     * (true, true, true) is the combination measured to produce both the CSV and the
     * pcap. The file override exists only for experiments; the default must be the
     * working one so the module behaves identically on a fresh device with no setup.
     */
    private fun readArgs(v: View): BooleanArray {
        val working = booleanArrayOf(true, true, true)
        return try {
            val f = java.io.File(v.context.filesDir, ARG_FILE)
            if (!f.isFile) return working
            val parts = f.readText().trim().split(',').map { it.trim().toBoolean() }
            if (parts.size != 3) working else booleanArrayOf(parts[0], parts[1], parts[2])
        } catch (_: Throwable) {
            working
        }
    }

    fun install(api: XposedModule, cl: ClassLoader) {
        captureFragment(api, cl)
        hookPerformClick(api, cl)
    }

    /** Keeps a handle on the live signal fragment so its export method can be called. */
    private fun captureFragment(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(SIGNAL_FRAGMENT, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=export_fragment_missing reason=$t")
            return
        }
        exportMethod = try {
            cls.getDeclaredMethod(
                "exportSignal",
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            ).also { it.isAccessible = true }
        } catch (t: Throwable) {
            MLog.w("event=export_method_missing reason=$t")
            null
        }
        var n = 0
        for (name in listOf("onResume", "onPageShow", "onCreateView")) {
            val m = cls.declaredMethods.firstOrNull { it.name == name } ?: continue
            try {
                api.hook(m).setId("cvip_export_frag_$name")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val self = chain.getThisObject()
                        if (self != null) signalFrag = WeakReference(self)
                        chain.proceed()
                    }
                n++
            } catch (_: Throwable) {
            }
        }
        MLog.i("event=export_capture_ready hooks=$n method=${exportMethod != null}")
    }

    private fun hookPerformClick(api: XposedModule, cl: ClassLoader) {
        val viewCls = try {
            Class.forName("android.view.View", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=export_view_missing reason=$t")
            return
        }
        val m = try {
            viewCls.getDeclaredMethod("performClick")
        } catch (t: Throwable) {
            MLog.w("event=export_performclick_missing reason=$t")
            return
        }
        try {
            api.hook(m).setId("cvip_export_click")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val v = chain.getThisObject() as? View
                    if (v != null && isExportButton(v)) {
                        MLog.i("event=export_click id=${v.id}")
                        val frag = signalFrag?.get()
                        val meth = exportMethod
                        if (frag != null && meth != null) {
                            val a = readArgs(v)
                            try {
                                meth.invoke(frag, a[0], a[1], a[2])
                                MLog.i("event=export_invoked args=${a.joinToString(",")}")
                            } catch (t: Throwable) {
                                MLog.w("event=export_invoke_failed reason=$t")
                            }
                        } else {
                            MLog.w("event=export_no_target frag=${frag != null} method=${meth != null}")
                        }
                        return@intercept false
                    }
                    chain.proceed()
                }
            MLog.i("event=export_click_ready")
        } catch (t: Throwable) {
            MLog.w("event=export_hook_fail reason=$t")
        }
    }

    private fun isExportButton(v: View): Boolean {
        if (exportId == -1) {
            exportId = try {
                v.resources.getIdentifier(EXPORT_ID_NAME, "id", PKG)
            } catch (_: Throwable) {
                -1
            }
            MLog.i("event=export_id_resolved id=$exportId")
        }
        return exportId != -1 && v.id == exportId
    }
}
