package com.abusegpt.cellularpro.unlock

import android.view.View
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Records the id of every view that actually performs a click.
 *
 * The lock screen's apply button is a bare icon with no resource id, and the lock
 * fragment's own click handler never runs, so neither the element tree nor a
 * fragment-level hook can name the control. Sitting on `View.performClick()` catches the
 * click whoever handles it, which turns "tap here and hope" into a measured id.
 *
 * Left off by default: it fires for every touch anywhere in the app.
 */
object ClickSpy {

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName("android.view.View", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=clickspy_missing reason=$t")
            return
        }
        val m = try {
            cls.getDeclaredMethod("performClick")
        } catch (t: Throwable) {
            MLog.w("event=clickspy_method_missing reason=$t")
            return
        }
        try {
            api.hook(m).setId("cvip_clickspy")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val v = chain.getThisObject() as? View
                    if (v != null) {
                        val id = v.id
                        MLog.i(
                            "event=click id=$id hex=0x${Integer.toHexString(id)}" +
                                " view=${v.javaClass.name}"
                        )
                    }
                    chain.proceed()
                }
            MLog.i("event=clickspy_ready")
        } catch (t: Throwable) {
            MLog.w("event=clickspy_hook_fail reason=$t")
        }
    }
}
