package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/**
 * Observes the call that looks like the actual lock request.
 *
 * Static analysis of `doAction`'s 3192-byte VM blob found 158 calls and no field reads, no
 * licence calls — the method is itself a coroutine continuation and hands work onward.
 * The most frequent candidate for "apply this lock" is `A0B0.cq0.S(Integer[], boolean)`,
 * called 31 times from that body.
 *
 * Arguments decide the next move:
 *  - array holds the ARFCN/PCI values we typed  → the request reached the vendor layer and
 *    the radio side is what refuses;
 *  - array empty or null                        → the values are lost before this point.
 *
 * `xy.o(I)` / `xy.n(I)` are recorded too: they line up with the 「指令正在处理中」 toast, so
 * they bracket the moment the user sees feedback.
 */
object CellLockRequestProbe {

    /**
     * Obfuscated classes sit in the default package: `A0B0.cq0`, exactly like `A0B0.m3`.
     * Prefixing them with the app package is what made the first two attempts miss.
     */
    private const val CQ0 = "A0B0.cq0"
    private const val XY = "A0B0.xy"

    fun install(api: XposedModule, cl: ClassLoader) {
        hookOne(api, cl, CQ0, "S") { api2, m ->
            api2.hook(m).setId("cvip_req_s")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val args = (0 until chain.args.size).joinToString("|") {
                        describe(chain.getArg(it))
                    }
                    MLog.i("event=req_S/${m.parameterCount}($args)")
                    chain.proceed()
                }
        }
        // `S` may be overloaded and the analysis only gives the name; hook every one so a
        // miss on arity cannot hide the call again.
        val cq0 = try {
            Class.forName(CQ0, false, cl)
        } catch (t: Throwable) {
            null
        }
        cq0?.declaredMethods?.filter { it.name == "S" }?.forEachIndexed { i, m ->
            if (m.parameterCount == 2) return@forEachIndexed
            try {
                api.hook(m).setId("cvip_req_s_alt_$i")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val args = (0 until chain.args.size).joinToString("|") {
                            describe(chain.getArg(it))
                        }
                        MLog.i("event=req_S_alt/${m.parameterCount}($args)")
                        chain.proceed()
                    }
            } catch (_: Throwable) {
            }
        }
        for (name in listOf("o", "n")) {
            hookOne(api, cl, XY, name) { api2, m ->
                api2.hook(m).setId("cvip_req_$name")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        MLog.i("event=req_$name arg=${chain.getArg(0)}")
                        chain.proceed()
                    }
            }
        }
        MLog.i("event=cellreq_ready")
    }

    private fun describe(a: Any?): String {
        if (a == null) return "null"
        if (a is Array<*>) return a.joinToString(",") { it?.toString() ?: "null" }
        return a.toString()
    }

    private inline fun hookOne(
        api: XposedModule,
        cl: ClassLoader,
        className: String,
        methodName: String,
        body: (XposedModule, Method) -> Unit,
    ) {
        val cls = try {
            Class.forName(className, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=cellreq_missing cls=$className reason=$t")
            return
        }
        val m = cls.declaredMethods.firstOrNull { it.name == methodName } ?: run {
            MLog.w("event=cellreq_missing m=$className#$methodName")
            return
        }
        try {
            body(api, m)
        } catch (t: Throwable) {
            MLog.w("event=cellreq_hook_fail m=$className#$methodName reason=$t")
        }
    }
}
