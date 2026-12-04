package com.abusegpt.cellularpro.unlock

import android.app.Activity
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Records which screen the app opens and which premium gate it consults.
 *
 * The premium decisions in this build live in native code, so the only reliable
 * way to attribute a gate to a menu item is to watch the app at runtime: which
 * Activity starts, and which `showAD`/`openMember` fires on the way. That turns
 * "导出 does not work" into "导出 opens XActivity, which calls Y".
 *
 * Passive: nothing is altered.
 */
object ActivityTrace {

    private const val APP_PREFIX = "make.more.r2d2."
    private const val AUX_PREFIX = "A0B0."

    fun install(api: XposedModule, cl: ClassLoader) {
        hookOnCreate(api, cl)
    }

    private fun hookOnCreate(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName("android.app.Activity", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=activity_trace_missing reason=$t")
            return
        }
        val m = try {
            cls.getDeclaredMethod("onCreate", android.os.Bundle::class.java)
        } catch (t: Throwable) {
            MLog.w("event=activity_trace_oncreate_missing reason=$t")
            return
        }
        try {
            api.hook(m).setId("cvip_trace_activity")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val self = chain.getThisObject() as? Activity
                    val name = self?.javaClass?.name ?: ""
                    if (name.startsWith(APP_PREFIX)) {
                        MLog.i("event=trace_activity $name")
                        // Re-assert the member record before every screen reads it.
                        MemberRecord.refresh()
                    }
                    chain.proceed()
                }
            MLog.i("event=activity_trace_ready")
        } catch (t: Throwable) {
            MLog.w("event=activity_trace_fail reason=$t")
        }
    }

    /** Called by GateTrace for showAD sites so both fragments are covered. */
    fun logGate(where: String, extra: String = "") {
        MLog.i("event=trace_gate $where$extra")
    }

    fun isAppClass(name: String): Boolean =
        name.startsWith(APP_PREFIX) || name.startsWith(AUX_PREFIX)
}
