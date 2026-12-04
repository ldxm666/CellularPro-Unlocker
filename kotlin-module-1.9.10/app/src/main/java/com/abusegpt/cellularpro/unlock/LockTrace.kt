package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/**
 * Traces the cell-lock (PCI) path on the lock screen.
 *
 * The user reports that locking to a specific cell does nothing, while locking to a
 * band works. Both start from the same fragment, so the difference has to be in the
 * PCI-specific branch:
 *
 *     cbox_lock_nr_pci()  / cbox_lock_pci()      checkbox handler
 *     checkLockNrPci(Integer, Integer)           NR cell lock
 *     checkLockPci(Integer, Integer)             LTE cell lock
 *     doActionPrepare() -> doAction()            the actions that actually apply it
 *
 * Every one of these is dispatched from Java (click listener or the checkbox
 * handler), so unlike the deeper native calls these can be observed. Recording
 * which entry points are reached and which are not pins the failure to a single
 * step instead of guessing.
 */
object LockTrace {

    private const val LOCK = "make.more.r2d2.cellular_pro.fragment.FragmentLock"

    private val TRACED = listOf(
        "cbox_lock_nr_pci" to 0,
        "cbox_lock_pci" to 0,
        "checkLockNrPci" to 2,
        "checkLockPci" to 2,
        "checkLockBand" to 1,
        "checkLockEarfcn" to 2,
        "checkLockNRBand" to 1,
        "doActionPrepare" to 0,
        "doAction" to 0,
        "showAD" to 0,
    )

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(LOCK, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=locktrace_class_missing reason=$t")
            return
        }
        var n = 0
        for ((name, params) in TRACED) {
            val candidates = cls.declaredMethods.filter {
                it.name == name && it.parameterCount == params
            }
            for (m in candidates) {
                try {
                    api.hook(m).setId("cvip_locktrace_$name")
                        .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                        .intercept { chain ->
                            val args = (0 until chain.args.size).joinToString(",") {
                                chain.getArg(it).toString()
                            }
                            MLog.i("event=lock_step $name($args)")
                            val r = chain.proceed()
                            if (m.returnType != Void.TYPE) {
                                MLog.i("event=lock_step_ret $name -> $r")
                            }
                            r
                        }
                    n++
                } catch (_: Throwable) {
                }
            }
        }
        MLog.i("event=locktrace_ready hooks=$n")
    }

    /** Unused helper kept for symmetry with the other tracers. */
    private fun describe(m: Method): String = "${m.name}/${m.parameterCount}"
}
