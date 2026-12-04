package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/**
 * Watches the two methods that actually open a signalling row's detail.
 *
 * `SignalDetailGate` has been hooking `ViewPagerFragment.openMember(boolean)` and never
 * fired once. Static analysis explains why: a row's click listener goes
 * `$a.b(View)` → `$f.b(pos)` → `FragmentSignal.f(int)` (native), and `openMember` is only
 * reached from `FragmentSignal$f.c(...)`, whose Java accessor has no callers at all —
 * the licence branch lives in native code that calls back by name.
 *
 * So the question "does the detail actually open" has to be answered on
 * `FragmentSignal.f(int)` and `FragmentSignal.showDetailed(int)`, not on `openMember`.
 */
object SignalRowProbe {

    private const val PKG = "make.more.r2d2.cellular_pro"
    private const val SIGNAL_FRAGMENT = "$PKG.fragment.FragmentSignal"

    fun install(api: XposedModule, cl: ClassLoader) {
        // `f(int)` lives on the adapter, not on the fragment.
        val adapter = try {
            Class.forName("$SIGNAL_FRAGMENT\$f", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=rowprobe_adapter_missing reason=$t")
            null
        }
        adapter?.declaredMethods
            ?.filter { it.name == "f" && it.parameterCount == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType }
            ?.forEach { m ->
                try {
                    api.hook(m).setId("cvip_row_f")
                        .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                        .intercept { chain ->
                            MLog.i("event=row_f pos=${chain.getArg(0)}")
                            chain.proceed()
                        }
                } catch (t: Throwable) {
                    MLog.w("event=rowprobe_f_fail reason=$t")
                }
            }

        // The click handler: returns early when the adapter position is -1, which would
        // explain a tapped row doing nothing at all.
        adapter?.declaredClasses?.forEach { inner ->
            inner.declaredMethods
                .filter { it.name == "b" && it.parameterCount == 1 }
                .forEach { m ->
                    try {
                        api.hook(m).setId("cvip_row_click")
                            .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                            .intercept { chain ->
                                MLog.i("event=row_click ${inner.simpleName}.b")
                                chain.proceed()
                            }
                    } catch (_: Throwable) {
                    }
                }
        }

        val cls = try {
            Class.forName(SIGNAL_FRAGMENT, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=rowprobe_missing reason=$t")
            return
        }
        var n = 0
        for (name in listOf("f", "showDetailed")) {
            val m: Method? = cls.declaredMethods.firstOrNull {
                it.name == name && it.parameterCount == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
            if (m == null) {
                MLog.w("event=rowprobe_nomethod name=$name")
                continue
            }
            try {
                api.hook(m).setId("cvip_row_$name")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        MLog.i("event=row_call $name(${chain.getArg(0)})")
                        chain.proceed()
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=rowprobe_hook_fail name=$name reason=$t")
            }
        }
        MLog.i("event=rowprobe_ready hooks=$n")
    }
}
