package com.abusegpt.cellularpro.unlock

import android.app.Activity
import android.content.Intent
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Stops the app from opening the member-status screen.
 *
 * That screen's native `onCreate` raises SIGSEGV on a non-member account, which takes the
 * whole process with it (the user sees the app restart). The page also has nothing to
 * show without server-side member data, so opening it is pure loss.
 *
 * Intercepting `startActivity` rather than the menu row is deliberate: the row's click
 * handler is not the one `MenuRedirect` hooks, and another listener can appear the same
 * way. Any path that targets `AssistActivity` gets caught here.
 */
object AssistGuard {

    private const val TARGET = "AssistActivity"

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName("android.app.Activity", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=assistguard_missing reason=$t")
            return
        }
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.name != "startActivity" || m.parameterCount != 1) continue
            if (m.parameterTypes[0] != Intent::class.java) continue
            try {
                api.hook(m).setId("cvip_assistguard")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val intent = chain.getArg(0) as? Intent
                        val target = intent?.component?.className ?: ""
                        if (target.endsWith(TARGET)) {
                            MLog.i("event=assist_blocked target=$target")
                            val self = chain.getThisObject() as? Activity
                            try {
                                android.widget.Toast.makeText(
                                    self ?: return@intercept null,
                                    "会员状态需要服务端会员数据，当前账号为非会员；已跳过该页以免应用重启",
                                    android.widget.Toast.LENGTH_LONG,
                                ).show()
                            } catch (_: Throwable) {
                            }
                            return@intercept null
                        }
                        chain.proceed()
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=assistguard_hook_fail reason=$t")
            }
        }
        MLog.i("event=assistguard_ready hooks=$n")
    }
}
