package com.abusegpt.cellularpro.unlock

import android.view.View
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Traces who flips the cell-lock checkbox.
 *
 * Tapping the padlock reaches the control but it snaps back to unchecked and the lock
 * never runs, so the decision is made by whoever calls `setChecked(false)` right after.
 * Recording the value together with the calling frames names that code path instead of
 * inferring it from behaviour.
 *
 * Only the cell-lock control (id 2131296425 / `0x7f0900a9`) is traced, so the log stays
 * readable while every other checkbox in the app is ignored.
 */
object SetCheckedProbe {

    private const val PKG = "make.more.r2d2.cellular_pro"
    private const val TARGET_ID = 2131296425

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName("android.widget.CompoundButton", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=setchecked_missing reason=$t")
            return
        }
        val m = cls.declaredMethods.firstOrNull {
            it.name == "setChecked" && it.parameterCount == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }
        if (m == null) {
            MLog.w("event=setchecked_method_missing")
            return
        }
        try {
            api.hook(m).setId("cvip_setchecked")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val v = chain.getThisObject() as? View
                    if (v != null && v.id == TARGET_ID) {
                        val value = chain.getArg(0) as? Boolean ?: false
                        MLog.i("event=setchecked value=$value trace=${trace()}")
                    }
                    chain.proceed()
                }
            MLog.i("event=setchecked_ready target=$TARGET_ID")
        } catch (t: Throwable) {
            MLog.w("event=setchecked_hook_fail reason=$t")
        }
    }

    private fun trace(): String {
        val out = ArrayList<String>(4)
        for (f in Throwable().stackTrace) {
            if (f.className.startsWith(PKG) || f.className.startsWith("A0B0.")
                || f.className.startsWith("af0.") || f.className.startsWith("hf0.")
            ) {
                if (f.methodName == "setChecked") continue
                out.add("${f.className.substringAfterLast('.')}#${f.methodName}")
                if (out.size >= 4) break
            }
        }
        return if (out.isEmpty()) "unknown" else out.joinToString("<-")
    }
}
