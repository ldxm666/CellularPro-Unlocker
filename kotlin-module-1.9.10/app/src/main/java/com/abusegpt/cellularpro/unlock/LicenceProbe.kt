package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Identifies the exact entitlement predicate used by the cell-lock path.
 *
 * `cbox_lock_nr_pci()` runs, decides against the user, and returns before
 * `doAction()` — so the lock never reaches the radio. Calling `doAction()` directly is
 * not enough either: it was measured to run without dispatching anything, because the
 * values it needs are prepared after the entitlement test.
 *
 * The remaining question is *which* predicate rejects it. Band locking passes through the
 * same licence holder and is allowed, so the answer must be one specific method, not the
 * whole licence object. Hooking every boolean accessor and recording only the ones called
 * from the lock fragment names that method without guessing.
 */
object LicenceProbe {

    private const val PKG = "make.more.r2d2.cellular_pro"
    private const val HOLDER = "A0B0.m3"
    private const val CALLER_MARK = "FragmentLock"

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(HOLDER, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=licprobe_missing reason=$t")
            return
        }
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.parameterCount != 0) continue
            if (m.returnType != Boolean::class.javaPrimitiveType) continue
            try {
                api.hook(m).setId("cvip_lic_${m.name}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val fromLock = fromLock()
                        val result = chain.proceed()
                        if (fromLock) {
                            MLog.i("event=lic_call ${m.name} -> $result")
                        }
                        result
                    }
                n++
            } catch (_: Throwable) {
            }
        }
        MLog.i("event=licprobe_ready hooks=$n")
    }

    private fun fromLock(): Boolean {
        for (f in Throwable().stackTrace) {
            if (f.className.endsWith(CALLER_MARK)) return true
        }
        return false
    }
}
