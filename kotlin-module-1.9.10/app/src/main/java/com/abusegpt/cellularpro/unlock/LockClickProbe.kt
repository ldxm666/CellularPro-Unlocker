package com.abusegpt.cellularpro.unlock

import android.view.View
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Reports which view id actually reaches the lock screen's click handler.
 *
 * The cell lock does not apply and nothing in the paywall path is even invoked, so the
 * open question is whether the padlock tap arrives at all. Tapping coordinates and hoping
 * already produced one wrong conclusion; this records the id the app itself receives, so
 * the mapping from control to action is observed rather than assumed.
 *
 * Ids are printed in decimal and hex because the app's own `R.id` constants and the
 * resource table are easier to match against hex (`0x7f...`).
 */
object LockClickProbe {

    private const val PKG = "make.more.r2d2.cellular_pro"
    private const val LOCK_FRAGMENT = "$PKG.fragment.FragmentLock"

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(LOCK_FRAGMENT, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=clickprobe_missing reason=$t")
            return
        }
        var n = 0
        // Every one-arg click-ish entry point on the lock fragment.
        for (m in cls.declaredMethods) {
            val ok = m.parameterCount == 1 &&
                m.parameterTypes[0] == View::class.java &&
                (m.name == "onClick" || m.name.startsWith("doAction"))
            if (!ok) continue
            try {
                api.hook(m).setId("cvip_click_${m.name}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val v = chain.getArg(0) as? View
                        val cls2 = v?.javaClass?.name ?: "-"
                        val id = v?.id ?: -1
                        MLog.i(
                            "event=click_hit m=${m.name} id=$id hex=0x${Integer.toHexString(id)} view=$cls2"
                        )
                        chain.proceed()
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=clickprobe_hook_fail m=${m.name} reason=$t")
            }
        }
        MLog.i("event=clickprobe_ready hooks=$n")
    }
}
