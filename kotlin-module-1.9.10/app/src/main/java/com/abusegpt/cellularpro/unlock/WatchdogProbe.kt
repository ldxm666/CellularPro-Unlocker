package com.abusegpt.cellularpro.unlock

import android.os.Message
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Records which handler message triggers the app's self-termination.
 *
 * `MonitorActivity$a#handleMessage` does two unrelated jobs: it refreshes the live
 * signal panel, and it decides that the process must die. Neutering the whole method
 * at the native level (`ret` at 0xd779c) stopped the kill but also froze the panel —
 * `tv_signal`/`tv_network` stayed "-" — so the two jobs are interleaved inside one
 * dispatch on `Message.what`.
 *
 * This probe therefore lets every message run unchanged and only records the `what`
 * values in order. The last value logged before the process dies is the killer; once
 * it is known, that single value can be skipped while everything else (including the
 * refresh) keeps working.
 */
object WatchdogProbe {

    private const val HANDLER = "make.more.r2d2.cellular_pro.activity.MonitorActivity\$a"

    @Volatile
    private var skipWhat: Int? = null

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(HANDLER, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=wdprobe_class_missing reason=$t")
            return
        }
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.name != "handleMessage" || m.parameterCount != 1) continue
            try {
                api.hook(m).setId("cvip_wdprobe")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val msg = chain.getArg(0) as? Message
                        val what = msg?.what ?: -1
                        MLog.i("event=wd_msg what=$what")
                        val skip = skipWhat
                        if (skip != null && what == skip) {
                            MLog.i("event=wd_skipped what=$what")
                            null
                        } else {
                            chain.proceed()
                        }
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=wdprobe_hook_fail reason=$t")
            }
        }
        MLog.i("event=wdprobe_ready hooks=$n")
    }
}
