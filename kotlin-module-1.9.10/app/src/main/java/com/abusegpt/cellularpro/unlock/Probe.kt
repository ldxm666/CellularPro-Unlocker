package com.abusegpt.cellularpro.unlock

import android.view.View
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger

/**
 * Discovery probe.
 *
 * The target converts most of its own method bodies to native code, so the
 * membership predicate cannot be read statically. This probe installs passive
 * observers that record what the running app actually decides:
 *
 *  - every native no-argument boolean method in the app's own packages, so the
 *    gate that flips to `false` on a premium feature shows up by name;
 *  - View#setEnabled, so locked controls identify themselves by resource name;
 *  - TextView#setText, so membership copy ("会员"/"VIP") points at its screen.
 *
 * Nothing is altered; this only logs. [ENABLED] is switched off for the final
 * forcing build.
 */
object Probe {

    const val ENABLED = true

    private const val MAX_LOG_PER_METHOD = 6

    private val PACKAGE_ROOTS = listOf("A0B0.", "make.more.r2d2.cellular_pro.")

    fun install(api: XposedModule, cl: ClassLoader) {
        if (!ENABLED) return
        hookSetEnabled(api, cl)
        hookSetText(api, cl)
        hookNativeBooleans(api, cl)
        hookLogOnly(api, cl)
        hookToast(api, cl)
    }

    /**
     * The paywall announces itself with a Toast. The stack at that moment names
     * the JNI boundary method whose native body made the decision — that is the
     * one frame a Java-level hook can still reach.
     */
    private fun hookToast(api: XposedModule, cl: ClassLoader) {
        try {
            val toast = Class.forName("android.widget.Toast", false, cl)
            for (m in toast.declaredMethods) {
                if (m.name != "show" && m.name != "makeText") continue
                try {
                    api.hook(m).setId("cvip_probe_toast_${m.name}_${m.parameterCount}")
                        .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                        .intercept { chain ->
                            val r = chain.proceed()
                            MLog.i("event=probe_toast ${m.name}/${m.parameterCount}${appFrames()}")
                            r
                        }
                } catch (_: Throwable) {
                }
            }
            MLog.i("event=probe_ready kind=toast")
        } catch (t: Throwable) {
            MLog.w("event=probe_fail kind=toast reason=$t")
        }
    }

    /** Stack frames belonging to the target app, innermost first. */
    private fun appFrames(): String {
        val st = Throwable().stackTrace
        val sb = StringBuilder()
        var n = 0
        for (f in st) {
            val cn = f.className
            if (cn.startsWith("com.abusegpt.") || cn.startsWith("io.github.libxposed.")) continue
            if (!cn.startsWith("make.more.r2d2.") && !cn.startsWith("A0B0.") &&
                !cn.startsWith("android.widget.Toast")
            ) continue
            sb.append("\n    at ").append(cn).append('.').append(f.methodName)
            n++
            if (n >= 8) break
        }
        return sb.toString()
    }

    /**
     * Members whose return value is recorded without being changed. Used for
     * predicate-shaped natives whose meaning is not yet known — notably
     * `A0B0.n1.l(String)Z`, the ad manager's only boolean, which is the closest
     * thing to a "may this user use the feature" check outside the model class.
     */
    private val LOG_ONLY = listOf(
        "A0B0.n1" to "l",
        "A0B0.m3" to "f0",
    )

    private fun hookLogOnly(api: XposedModule, cl: ClassLoader) {
        for ((clsName, methodName) in LOG_ONLY) {
            val cls = try {
                Class.forName(clsName, false, cl)
            } catch (_: Throwable) {
                continue
            }
            for (m in cls.declaredMethods) {
                if (m.name != methodName) continue
                try {
                    api.hook(m).setId("cvip_log_${clsName.substringAfterLast('.')}_$methodName")
                        .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                        .intercept { chain ->
                            val r = chain.proceed()
                            MLog.i(
                                "event=probe_call ${clsName}#${m.name}/" +
                                    "${m.parameterCount} -> $r"
                            )
                            r
                        }
                } catch (t: Throwable) {
                    MLog.w("event=probe_log_fail ${clsName}#$methodName reason=$t")
                }
            }
        }
    }

    // --------------------------------------------------------------- views

    private fun hookSetEnabled(api: XposedModule, cl: ClassLoader) {
        try {
            val v = Class.forName("android.view.View", false, cl)
            val m = v.getDeclaredMethod("setEnabled", Boolean::class.javaPrimitiveType)
            api.hook(m).setId("cvip_probe_enabled")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val self = chain.getThisObject() as? View
                    val enabled = chain.getArg(0) as? Boolean
                    if (self != null && enabled == false) {
                        MLog.i("event=probe_disabled view=${resName(self)} cls=${self.javaClass.name}")
                    }
                    chain.proceed()
                }
            MLog.i("event=probe_ready kind=setEnabled")
        } catch (t: Throwable) {
            MLog.w("event=probe_fail kind=setEnabled reason=$t")
        }
    }

    private fun hookSetText(api: XposedModule, cl: ClassLoader) {
        try {
            val tv = Class.forName("android.widget.TextView", false, cl)
            val m = tv.getDeclaredMethod("setText", CharSequence::class.java)
            api.hook(m).setId("cvip_probe_settext")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val s = (chain.getArg(0) as? CharSequence)?.toString()
                    if (s != null && VIP_WORDS.any { s.contains(it) } && s.length < 200) {
                        MLog.i("event=probe_text '${s.replace('\n', ' ')}'")
                    }
                    chain.proceed()
                }
            MLog.i("event=probe_ready kind=setText")
        } catch (t: Throwable) {
            MLog.w("event=probe_fail kind=setText reason=$t")
        }
    }

    // ------------------------------------------------------------- natives

    private fun hookNativeBooleans(api: XposedModule, cl: ClassLoader) {
        var hooked = 0
        var skipped = 0
        for (clsName in enumerateCandidateClasses(cl)) {
            val cls = try {
                Class.forName(clsName, false, cl)
            } catch (_: Throwable) {
                continue
            }
            val methods: Array<Method> = try {
                cls.declaredMethods
            } catch (_: Throwable) {
                continue
            }
            for (m in methods) {
                if (m.parameterCount != 0) continue
                if (m.returnType != Boolean::class.javaPrimitiveType) continue
                if (!java.lang.reflect.Modifier.isNative(m.modifiers)) continue
                if (installBooleanProbe(api, m)) hooked++ else skipped++
            }
        }
        MLog.i("event=probe_native_booleans hooked=$hooked skipped=$skipped")
    }

    private fun installBooleanProbe(api: XposedModule, m: Method): Boolean {
        val tag = "${m.declaringClass.simpleName}.${m.name}"
        val count = AtomicInteger(0)
        return try {
            api.hook(m).setId("cvip_probe_b_$tag")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val r = chain.proceed()
                    val n = count.incrementAndGet()
                    if (n <= MAX_LOG_PER_METHOD || r == false) {
                        MLog.i("event=probe_bool $tag=$r n=$n")
                    }
                    r
                }
            true
        } catch (t: Throwable) {
            MLog.w("event=probe_bool_fail target=$tag reason=$t")
            false
        }
    }

    private fun enumerateCandidateClasses(cl: ClassLoader): List<String> {
        // DEX class names are not enumerable through the class loader; the probe
        // therefore derives its work list from the static inventory produced by
        // the analysis step (see Specs.PROBE_CLASSES).
        return Specs.PROBE_CLASSES
    }

    private fun resName(v: View): String = try {
        v.resources.getResourceEntryName(v.id)
    } catch (_: Throwable) {
        "0x" + Integer.toHexString(v.id)
    }

    private val VIP_WORDS = listOf("会员", "VIP", "高级", "购买", "解锁", "订阅", "永久", "特权")
}
