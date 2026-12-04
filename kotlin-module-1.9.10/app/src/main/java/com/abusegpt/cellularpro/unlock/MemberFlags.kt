package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/**
 * Forces every no-argument boolean on the licence holder to `true`.
 *
 * `A0B0.m3` exposes a family of `()Z` accessors (`C`, `D`, `E`, `F`, `d0`, `e0`, …).
 * Their bodies are native and unnamed, so which one means "senior member" is not
 * readable statically — but they all live on the member holder, so they are all
 * positive entitlement flags rather than "is expired" style questions (the expiry
 * test is the separate `isExpire()` on the fragment base class).
 *
 * Forcing them true is the cheapest way to find out which flag the locked screens
 * actually consult: if 工参管理 starts opening, the flag is in this set and can be
 * narrowed down afterwards by re-enabling them one at a time.
 *
 * Only `()Z` is touched; accessors with parameters and non-boolean returns are
 * left alone, and the original body is still executed first so any side effects
 * it performs keep happening.
 */
object MemberFlags {

    private const val HOLDER = "A0B0.m3"

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(HOLDER, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=flags_holder_missing reason=$t")
            return
        }
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.parameterCount != 0) continue
            if (m.returnType != Boolean::class.javaPrimitiveType) continue
            try {
                api.hook(m).setId("cvip_flag_${m.name}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val real = try {
                            chain.proceed() as? Boolean
                        } catch (_: Throwable) {
                            null
                        }
                        if (real != true) {
                            MLog.i("event=flag_forced ${HOLDER}#${m.name} was=$real")
                        }
                        true
                    }
                n++
            } catch (_: Throwable) {
            }
        }
        MLog.i("event=flags_ready booleans=$n")
    }
}
