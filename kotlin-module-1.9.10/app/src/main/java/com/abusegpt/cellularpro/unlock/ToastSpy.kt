package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Records every toast the app shows.
 *
 * The indoor test is supposed to be capped at two minutes for non-members, but the cap
 * cannot be observed by watching the screen: the app keeps raising its own About overlay,
 * which covers the test surface. A limit that is enforced usually announces itself in a
 * toast, and a toast is pure text — readable from the log no matter what is drawn on top.
 *
 * Text is read from the live Toast instance rather than from `makeText`, so toasts that
 * are built and shown later are still captured.
 */
object ToastSpy {

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName("android.widget.Toast", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=toastspy_missing reason=$t")
            return
        }
        val m = try {
            cls.getDeclaredMethod("show")
        } catch (t: Throwable) {
            MLog.w("event=toastspy_method_missing reason=$t")
            return
        }
        val textField = try {
            cls.getDeclaredField("mText").also { it.isAccessible = true }
        } catch (_: Throwable) {
            null
        }
        try {
            api.hook(m).setId("cvip_toastspy")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    try {
                        val t = chain.getThisObject()
                        val text = textField?.get(t)?.toString() ?: "?"
                        MLog.i("event=toast text=$text")
                    } catch (_: Throwable) {
                    }
                    chain.proceed()
                }
            MLog.i("event=toastspy_ready")
        } catch (t: Throwable) {
            MLog.w("event=toastspy_hook_fail reason=$t")
        }
    }
}
