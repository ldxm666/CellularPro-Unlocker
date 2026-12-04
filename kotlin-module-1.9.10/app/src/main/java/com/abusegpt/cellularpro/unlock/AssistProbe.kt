package com.abusegpt.cellularpro.unlock

import android.app.Activity
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Explains why a screen closes itself.
 *
 * `AssistActivity` (会员状态) no longer crashes — the null-safety guards on `A0B0.m3`
 * fixed that — but it finishes immediately after creation, so nothing is shown. Which
 * code path decides that is not observable otherwise: the call comes from native code
 * and everything above it swallows the result.
 *
 * Hooking `Activity.finish()` and recording the first app-owned frame names the exact
 * caller, which is the difference between guessing and knowing where to intervene.
 */
object AssistProbe {

    private const val APP_PREFIX = "make.more.r2d2."

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName("android.app.Activity", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=assist_probe_missing reason=$t")
            return
        }
        for (m in cls.declaredMethods) {
            if (m.name != "finish" || m.parameterCount != 0) continue
            try {
                api.hook(m).setId("cvip_assist_finish")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val self = chain.getThisObject() as? Activity
                        val name = self?.javaClass?.name ?: ""
                        if (name.startsWith(APP_PREFIX)) {
                            MLog.i("event=finish_called activity=$name caller=${caller()}")
                        }
                        chain.proceed()
                    }
            } catch (t: Throwable) {
                MLog.w("event=assist_probe_hook_fail reason=$t")
            }
        }
        MLog.i("event=assist_probe_ready")
    }

    /** First three app-owned frames, so the deciding layer is identifiable. */
    private fun caller(): String {
        val out = ArrayList<String>(3)
        for (f in Throwable().stackTrace) {
            if (f.className.startsWith(APP_PREFIX) || f.className.startsWith("A0B0.")) {
                out.add("${f.className.substringAfterLast('.')}#${f.methodName}")
                if (out.size >= 3) break
            }
        }
        return if (out.isEmpty()) "unknown" else out.joinToString("<-")
    }
}
