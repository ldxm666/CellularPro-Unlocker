package com.abusegpt.cellularpro.unlock

import android.app.Activity
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Shows whether a screen ever builds its layout.
 *
 * `AssistActivity` (会员状态) renders nothing: a UI dump contains only system bars, with
 * no view belonging to the app. That leaves two very different causes — the native
 * `onCreate` bails before inflating anything, or it inflates a layout that draws nothing.
 * Hooking `setContentView` separates them, and it costs one line of log.
 */
object LayoutProbe {

    private const val TAG = "AssistActivity"

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName("android.app.Activity", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=layout_probe_missing reason=$t")
            return
        }
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.name != "setContentView") continue
            try {
                api.hook(m).setId("cvip_layout_${m.parameterCount}_${m.parameterTypes[0].simpleName}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val self = chain.getThisObject() as? Activity
                        val name = self?.javaClass?.name ?: ""
                        if (name.contains(TAG)) {
                            val arg = chain.getArg(0)
                            val what = when (arg) {
                                is Int -> "res=0x${Integer.toHexString(arg)}"
                                null -> "null"
                                else -> arg.javaClass.name
                            }
                            MLog.i("event=layout_set activity=${name.substringAfterLast('.')} $what")
                        }
                        chain.proceed()
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=layout_probe_hook_fail reason=$t")
            }
        }
        MLog.i("event=layout_probe_ready hooks=$n")
    }
}
