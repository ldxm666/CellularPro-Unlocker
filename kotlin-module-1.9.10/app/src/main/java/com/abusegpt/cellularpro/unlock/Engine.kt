package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/** What a hooked method is forced to return. */
enum class Force {
    TRUE,
    FALSE,
    ZERO,
    ONE,
    MAX_INT,
    MAX_LONG,
    EMPTY_STRING,
    NULL,
}

/**
 * One declarative hook. [classes] is an ordered candidate list so a rename in a
 * future build degrades to "spec not applied" instead of a hard failure.
 */
data class HookSpec(
    val id: String,
    val classes: List<String>,
    val method: String,
    val paramCount: Int? = null,
    val returnType: Class<*>? = null,
    val force: Force,
    val reason: String = "",
    val logResult: Boolean = false,
    /**
     * When true the original body is never invoked. Required for the native
     * membership predicate: LSPosed replaces the ArtMethod entry so the JNI
     * implementation is not reached at all, which is both faster and avoids
     * letting the original verdict run.
     */
    val skipOriginal: Boolean = false,
)

/**
 * Installs the declared specs against the target process and patches the
 * persisted membership state so the UI agrees with the hooked model on a fresh
 * install.
 */
class Engine(
    private val api: XposedModule,
    private val cl: ClassLoader,
    private val pkg: String,
) {

    private val applied = ArrayList<String>()
    private val missing = ArrayList<String>()

    fun install() {
        captureAppContext()
        for (spec in Specs.HOOKS) {
            val n = installSpec(spec)
            if (n > 0) applied.add(spec.id) else missing.add(spec.id)
        }
        MLog.i(
            "event=install_done pkg=$pkg specs=${Specs.HOOKS.size} " +
                "applied=${applied.size} missing=${missing.size}"
        )
        if (missing.isNotEmpty()) MLog.w("event=spec_missing ids=$missing")
    }

    // ---------------------------------------------------------------- context

    /**
     * The module needs the target's own Context to reach its SharedPreferences.
     * Application#attach fires exactly once per process and is the earliest
     * reliable point; Instrumentation#callApplicationOnCreate is the fallback.
     */
    private fun captureAppContext() {
        var hooked = 0
        val appCls = ReflectX.loadClass(cl, listOf("android.app.Application"))
        if (appCls != null) {
            val attach = appCls.declaredMethods.firstOrNull {
                it.name == "attach" && it.parameterCount == 1 &&
                    it.parameterTypes[0] == android.content.Context::class.java
            }
            if (attach != null) {
                try {
                    api.hook(attach).setId("cvip_ctx_attach")
                        .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                        .intercept { chain ->
                            val r = chain.proceed()
                            (chain.getArg(0) as? android.content.Context)?.let { AppContext.publish(it) }
                            r
                        }
                    hooked++
                } catch (t: Throwable) {
                    MLog.w("event=hook_failed id=cvip_ctx_attach reason=$t")
                }
            }
        }
        val instrCls = ReflectX.loadClass(cl, listOf("android.app.Instrumentation"))
        if (instrCls != null) {
            val cb = instrCls.declaredMethods.firstOrNull {
                it.name == "callApplicationOnCreate" && it.parameterCount == 1
            }
            if (cb != null) {
                try {
                    api.hook(cb).setId("cvip_ctx_apponcreate")
                        .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                        .intercept { chain ->
                            val r = chain.proceed()
                            (chain.getArg(0) as? android.app.Application)?.let {
                                AppContext.publish(it.applicationContext)
                            }
                            r
                        }
                    hooked++
                } catch (t: Throwable) {
                    MLog.w("event=hook_failed id=cvip_ctx_apponcreate reason=$t")
                }
            }
        }
        MLog.i("event=context_capture hooked=$hooked")
    }

    // ------------------------------------------------------------------ specs

    private fun installSpec(spec: HookSpec): Int {
        val cls = ReflectX.loadClass(cl, spec.classes)
        if (cls == null) {
            MLog.w("event=class_missing id=${spec.id} candidates=${spec.classes}")
            return 0
        }
        val methods = ReflectX.collect(cls, spec.method, spec.paramCount, spec.returnType)
            .filter { ReflectX.isConcrete(it) }
        if (methods.isEmpty()) {
            MLog.w(
                "event=method_missing id=${spec.id} cls=${cls.name} method=${spec.method} " +
                    "paramCount=${spec.paramCount} ret=${spec.returnType?.simpleName}"
            )
            return 0
        }
        var n = 0
        for (m in methods) {
            try {
                installOne(spec, m)
                n++
            } catch (t: Throwable) {
                MLog.w("event=hook_failed id=${spec.id} target=${ReflectX.describe(m)} reason=$t")
            }
        }
        if (n > 0) {
            MLog.i(
                "event=hook_installed id=${spec.id} n=$n force=${spec.force} " +
                    "targets=${methods.joinToString(";") { ReflectX.describe(it) }}"
            )
        }
        return n
    }

    private fun installOne(spec: HookSpec, m: Method) {
        val forced = forcedValue(spec.force, m.returnType)
        val id = "cvip_${spec.id}"
        api.hook(m).setId(id)
            .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
            .intercept { chain ->
                if (spec.skipOriginal) {
                    // forced is null for void methods, which is exactly what a
                    // skipped void body must return.
                    if (spec.logResult) MLog.i("event=gate id=${spec.id} skipped ret=${brief(forced)}")
                    return@intercept forced
                }
                val original: Any?
                val result: Any? = try {
                    original = chain.proceed()
                    forced ?: original
                } catch (t: Throwable) {
                    // A throwing gate is treated as a denial; forcing the value
                    // keeps the feature reachable instead of crashing the screen.
                    if (forced != null) {
                        MLog.w("event=gate_threw id=${spec.id} target=${ReflectX.describe(m)} err=$t")
                        forced
                    } else {
                        throw t
                    }
                }
                if (spec.logResult) {
                    MLog.i("event=gate id=${spec.id} ret=${brief(result)}")
                }
                result
            }
    }

    private fun forcedValue(force: Force, ret: Class<*>): Any? = when (force) {
        Force.TRUE -> if (ret == Boolean::class.javaPrimitiveType || ret == java.lang.Boolean::class.java) true else null
        Force.FALSE -> if (ret == Boolean::class.javaPrimitiveType || ret == java.lang.Boolean::class.java) false else null
        Force.ZERO -> when (ret) {
            Int::class.javaPrimitiveType, java.lang.Integer::class.java -> 0
            Long::class.javaPrimitiveType, java.lang.Long::class.java -> 0L
            else -> null
        }
        Force.ONE -> when (ret) {
            Int::class.javaPrimitiveType, java.lang.Integer::class.java -> 1
            Long::class.javaPrimitiveType, java.lang.Long::class.java -> 1L
            else -> null
        }
        Force.MAX_INT -> if (ret == Int::class.javaPrimitiveType || ret == java.lang.Integer::class.java) Int.MAX_VALUE else null
        Force.MAX_LONG -> if (ret == Long::class.javaPrimitiveType || ret == java.lang.Long::class.java) Long.MAX_VALUE else null
        Force.EMPTY_STRING -> if (ret == String::class.java) "" else null
        Force.NULL -> null
    }

    private fun brief(v: Any?): String {
        if (v == null) return "null"
        val s = v.toString()
        return if (s.length > 120) s.take(120) + "…" else s
    }
}

/**
 * Holds the target's Context once the framework hands it over, and replays
 * registrations that arrived before it.
 */
object AppContext {

    @Volatile
    var value: android.content.Context? = null
        private set

    private val pending = ArrayList<(android.content.Context) -> Unit>()

    @Synchronized
    fun publish(ctx: android.content.Context) {
        if (value == null) {
            value = ctx
            MLog.i("event=app_context pkg=${ctx.packageName}")
            for (b in pending.toList()) runCatching { b(ctx) }
            pending.clear()
        }
    }

    @Synchronized
    fun whenReady(block: (android.content.Context) -> Unit) {
        val v = value
        if (v != null) block(v) else pending.add(block)
    }
}
