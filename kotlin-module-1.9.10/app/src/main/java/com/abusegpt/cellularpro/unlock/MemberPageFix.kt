package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/**
 * Null-safety net for `A0B0.m3` — the app's licence/member holder.
 *
 * Every premium screen reads this holder from native code and dereferences the
 * result without a null check. On a device that never completed a purchase the
 * member record is absent, so each screen dies at a different accessor:
 *
 *     AssistActivity.onCreate       -> m3.c0() -> hf0.M(Object) -> NPE
 *     AssistActivity.onResume       -> m3.N0()                  -> NPE
 *     AboutActivity.layout_base_data-> m3.R0()                  -> NPE
 *
 * Fixing them one at a time only relocates the crash, so every no-argument method
 * on the holder is wrapped: the original body runs untouched and only a
 * NullPointerException is converted into a fallback. Non-null results and other
 * exception types pass through unchanged.
 *
 * Fallbacks matter as much as the guard. Returning "" made the About screen stop
 * crashing but also made its menu items do nothing, because the native handler
 * reads the value back and refuses to continue on an empty string. The date-like
 * accessors therefore return a far-future expiry, which is what the screens are
 * actually looking for.
 */
object MemberPageFix {

    private const val FORMATTER = "A0B0.hf0"
    private const val HOLDER = "A0B0.m3"
    private const val FAR_FUTURE = "2099-12-31 23:59:59"

    /** Accessors whose value is a licence date rather than a free-form string. */
    private val STRING_FALLBACK = mapOf(
        "c0" to FAR_FUTURE,
        "R0" to FAR_FUTURE,
        "N0" to FAR_FUTURE,
        "Q0" to FAR_FUTURE,
    )

    fun install(api: XposedModule, cl: ClassLoader) {
        hookFormatter(api, cl)
        guardHolder(api, cl)
    }

    private fun hookFormatter(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(FORMATTER, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=memberfix_formatter_missing reason=$t")
            return
        }
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.parameterCount != 1 || m.returnType != String::class.java) continue
            try {
                api.hook(m).setId("cvip_memberfix_fmt_${m.name}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        try {
                            chain.proceed()
                        } catch (t: Throwable) {
                            if (chain.getArg(0) == null) {
                                MLog.i("event=memberfix_fmt_null ${FORMATTER}#${m.name}")
                            } else {
                                MLog.i("event=memberfix_fmt_guard NPE at ${FORMATTER}#${m.name}")
                            }
                            ""
                        }
                    }
                n++
            } catch (_: Throwable) {
            }
        }
        MLog.i("event=memberfix_formatter_ready hooks=$n")
    }

    private fun guardHolder(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(HOLDER, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=memberfix_holder_missing reason=$t")
            return
        }
        var n = 0
        var skipped = 0
        for (m in cls.declaredMethods) {
            if (m.parameterCount != 0) continue
            val name = m.name
            val fallback = defaultValue(m, name)
            try {
                api.hook(m).setId("cvip_memberfix_guard_$name")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        try {
                            chain.proceed()
                        } catch (t: Throwable) {
                            if (t is NullPointerException) {
                                MLog.i("event=memberfix_guard NPE at ${HOLDER}#$name -> $fallback")
                                fallback
                            } else {
                                throw t
                            }
                        }
                    }
                n++
            } catch (_: Throwable) {
                skipped++
            }
        }
        MLog.i("event=memberfix_guard_ready methods=$n skipped=$skipped")
    }

    private fun defaultValue(m: Method, name: String): Any? = when (m.returnType) {
        String::class.java -> STRING_FALLBACK[name] ?: ""
        Int::class.javaPrimitiveType, Integer::class.java -> 0
        Long::class.javaPrimitiveType, Long::class.java -> 0L
        Boolean::class.javaPrimitiveType, java.lang.Boolean::class.java -> false
        else -> null
    }
}
