package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Maps what the cell-lock path actually executes.
 *
 * With `M0()` forced to true inside the lock fragment the entitlement check passes
 * (`celllock_allow` is logged), yet `doAction()` still never runs and the serving PCI
 * never changes. So something between the padlock's handler and `doAction()` stops the
 * flow, and the previous probes could not see it: `LockTrace` targets a fixed list of
 * names and arities, and a method whose real signature differs is silently skipped.
 *
 * This hooks every no-argument method of the fragment plus every `checkLock*` overload
 * with its real arity, and records the argument values. The log then shows the literal
 * sequence and where it ends, instead of an assumed one.
 */
object LockPathProbe {

    private const val PKG = "make.more.r2d2.cellular_pro"
    private const val LOCK_FRAGMENT = "$PKG.fragment.FragmentLock"

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(LOCK_FRAGMENT, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=pathprobe_missing reason=$t")
            return
        }
        var n = 0
        for (m in cls.declaredMethods) {
            val noArg = m.parameterCount == 0
            val check = m.name.startsWith("checkLock") || m.name == "showAD"
            if (!noArg && !check) continue
            if (m.name == "onClick" || m.name == "onCreateView") continue
            try {
                api.hook(m).setId("cvip_path_${m.name}_${m.parameterCount}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val args = (0 until chain.args.size).joinToString(",") {
                            val a = chain.getArg(it)
                            when (a) {
                                null -> "null"
                                is IntArray -> a.joinToString(":") { v -> v.toString() }
                                else -> a.toString()
                            }
                        }
                        MLog.i("event=path ${m.name}/${m.parameterCount}($args)")
                        chain.proceed()
                    }
                n++
            } catch (_: Throwable) {
            }
        }
        MLog.i("event=pathprobe_ready hooks=$n")
    }
}
