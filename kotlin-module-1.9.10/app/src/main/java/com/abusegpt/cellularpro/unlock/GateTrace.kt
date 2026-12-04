package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Passive tracer for gate prompts.
 *
 * Whenever the app raises a Toast or an AlertDialog the stack is logged with the
 * app frames only. On this build the membership decision happens inside native
 * code, but the *prompt* it raises is always Java-visible, and the stack names the
 * JNI boundary method that made the decision — which is what makes a gate
 * actionable. This is how the network-lock wall was located
 * (`FragmentLock.cbox_lock_nr_bands -> showAD`).
 *
 * Changes nothing; safe to leave enabled.
 */
object GateTrace {

    fun install(api: XposedModule, cl: ClassLoader) {
        hookToast(api, cl)
        hookDialog(api, cl)
        hookNamed(api, cl)
        // Crash guard for the member-status page. Installed here so a single
        // entry point covers it; MemberPageFix is the implementation.
        MemberPageFix.install(api, cl)
    }

    /**
     * Specific methods worth recording verbatim. `openMember` is the paywall
     * opener on the fragment base class, and `getNrSignalPrompt` is the signal
     * screen's own prompt — together they say which screen asked for money and
     * when.
     */
    private val NAMED = listOf(
        "make.more.r2d2.cellular_pro.fragment.ViewPagerFragment" to "openMember",
        "make.more.r2d2.cellular_pro.fragment.FragmentSignal" to "getNrSignalPrompt",
        "make.more.r2d2.cellular_pro.fragment.FragmentSignal" to "OnFreezeItemClick",
        "make.more.r2d2.cellular_pro.fragment.FragmentSignal" to "exportSignal",
        // Gate sites for the features still locked: map/export and cell params.
        "make.more.r2d2.cellular_pro.fragment.FragmentMap" to "showAD",
        "make.more.r2d2.cellular_pro.fragment.FragmentMap" to "exportCsv",
        "make.more.r2d2.cellular_pro.fragment.FragmentMap" to "exportKML",
        "make.more.r2d2.cellular_pro.fragment.FragmentCellParams" to "onClick",
        "make.more.r2d2.cellular_pro.fragment.FragmentIndoorMap" to "exportImp",
        "make.more.r2d2.cellular_pro.fragment.FragmentIndoorMap" to "exportCsv",
    )

    private fun hookNamed(api: XposedModule, cl: ClassLoader) {
        for ((clsName, methodName) in NAMED) {
            val cls = try {
                Class.forName(clsName, false, cl)
            } catch (_: Throwable) {
                continue
            }
            for (m in cls.declaredMethods) {
                if (m.name != methodName) continue
                try {
                    api.hook(m).setId("cvip_named_${clsName.substringAfterLast('.')}_$methodName")
                        .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                        .intercept { chain ->
                            val args = chain.args.joinToString(",") { it?.toString()?.take(30) ?: "null" }
                            val r = chain.proceed()
                            MLog.i("event=trace_call ${clsName.substringAfterLast('.')}#$methodName($args) -> $r")
                            r
                        }
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun hookToast(api: XposedModule, cl: ClassLoader) {
        val toast = try {
            Class.forName("android.widget.Toast", false, cl)
        } catch (_: Throwable) {
            return
        }
        for (m in toast.declaredMethods) {
            if (m.name != "show" && m.name != "makeText") continue
            try {
                api.hook(m).setId("cvip_trace_toast_${m.name}_${m.parameterCount}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val text = chain.args.filterIsInstance<CharSequence>().joinToString(" | ")
                        val r = chain.proceed()
                        MLog.i("event=trace_toast '${text.take(80)}'${frames()}")
                        r
                    }
            } catch (_: Throwable) {
            }
        }
    }

    private fun hookDialog(api: XposedModule, cl: ClassLoader) {
        val builder = try {
            Class.forName("android.app.AlertDialog\$Builder", false, cl)
        } catch (_: Throwable) {
            return
        }
        for (name in listOf("setTitle", "setMessage")) {
            val m = builder.declaredMethods.firstOrNull { it.name == name && it.parameterCount == 1 } ?: continue
            try {
                api.hook(m).setId("cvip_trace_dlg_$name")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val text = chain.getArg(0)?.toString() ?: ""
                        MLog.i("event=trace_dialog $name='${text.take(80)}'${frames()}")
                        chain.proceed()
                    }
            } catch (_: Throwable) {
            }
        }
    }

    private fun frames(): String {
        val st = Throwable().stackTrace
        val sb = StringBuilder()
        var n = 0
        for (f in st) {
            val cn = f.className
            if (cn.startsWith("com.abusegpt.") || cn.startsWith("io.github.libxposed.")) continue
            if (!cn.startsWith("make.more.r2d2.") && !cn.startsWith("A0B0.")) continue
            sb.append("\n    at ").append(cn).append('.').append(f.methodName)
            n++
            if (n >= 6) break
        }
        return sb.toString()
    }
}
