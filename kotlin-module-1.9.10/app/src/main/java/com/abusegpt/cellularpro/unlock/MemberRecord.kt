package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedModule
import java.lang.reflect.Constructor
import java.lang.reflect.Field

/**
 * Gives the app a real-looking member record instead of a null one.
 *
 * `A0B0.m3` is the licence holder and its shape is public in the DEX:
 *
 *     static  m3 L          <- the singleton
 *     instance lg0 a        <- the member record itself
 *     static  boolean k, B, y
 *
 * Every premium screen reads `a` from native code and dereferences it. Without a
 * purchase `a` is null, so each screen crashes at a different accessor
 * (`m3.c0`, `m3.N0`, `m3.R0`, `A0B0.ao0.a`, …). Null-guarding those one by one only
 * relocates the crash, and patching the boolean gates only gets the screen to open
 * before it dies on the missing data.
 *
 * Filling `a` once solves all of them at the source: the native accessors format a
 * real object and the screens render normally. The record is built through the
 * app's own `lg0(String)` JSON constructor — the no-argument constructor is a
 * caller whitelist that throws, so it is never used — and then its public fields
 * are overwritten with senior-tier values.
 *
 * The singleton may not exist yet when the module loads, and the app may clear the
 * record when it refreshes from the server, so the assignment is re-applied on a
 * timer and again before every screen opens.
 */
object MemberRecord {

    private const val HOLDER = "A0B0.m3"
    private const val MODEL = "A0B0.lg0"

    private const val FUTURE = "2099-12-31 23:59:59"

    /** Everything the JSON constructor understands, already in senior tier. */
    private const val PAYLOAD =
        "{\"objectId\":\"cvip-local\",\"createdAt\":\"" + FUTURE + "\",\"updatedAt\":\"" + FUTURE +
            "\",\"expireDate\":\"" + FUTURE + "\",\"uuid\":\"cvip-local\",\"order\":\"cvip-local\"," +
            "\"info\":\"senior\",\"member_type\":\"s\",\"nrForce\":true,\"extra_config\":0}"

    @Volatile
    private var ctor: Constructor<*>? = null

    @Volatile
    private var singletonField: Field? = null

    @Volatile
    private var memberField: Field? = null

    @Volatile
    private var modelClass: Class<*>? = null

    @Volatile
    private var installed = false

    fun install(api: XposedModule, cl: ClassLoader) {
        val holder = try {
            Class.forName(HOLDER, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=record_holder_missing reason=$t")
            return
        }
        modelClass = try {
            Class.forName(MODEL, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=record_model_missing reason=$t")
            return
        }
        ctor = try {
            modelClass!!.getDeclaredConstructor(String::class.java).also { it.isAccessible = true }
        } catch (t: Throwable) {
            MLog.w("event=record_ctor_missing reason=$t")
            return
        }
        singletonField = field(holder, "L")
        memberField = field(holder, "a")
        if (singletonField == null || memberField == null) {
            MLog.w("event=record_fields_missing singleton=${singletonField != null} member=${memberField != null}")
            return
        }
        installed = true
        forceFlags(holder)
        MLog.i("event=record_ready")

        // The singleton appears during startup and the record may be refreshed from
        // the server at any time, so keep re-asserting it in the background.
        Thread {
            repeat(1200) {
                try {
                    ensure()
                } catch (_: Throwable) {
                }
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** Called from the activity trace so every screen opens with the record in place. */
    fun refresh() {
        if (!installed) return
        try {
            ensure()
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    private fun ensure() {
        val inst = try {
            singletonField?.get(null)
        } catch (_: Throwable) {
            null
        } ?: return
        val current = try {
            memberField?.get(inst)
        } catch (_: Throwable) {
            null
        }
        if (current == null) {
            val fresh = create() ?: return
            try {
                memberField?.set(inst, fresh)
                MLog.i("event=record_injected")
            } catch (t: Throwable) {
                MLog.w("event=record_inject_failed reason=$t")
            }
        } else {
            forceFields(current)
        }
    }

    private fun create(): Any? = try {
        ctor?.newInstance(PAYLOAD)
    } catch (t: Throwable) {
        MLog.w("event=record_create_failed reason=$t")
        null
    }

    /**
     * Overwrites only the fields whose meaning is known.
     *
     * An earlier revision wrote every field of `lg0` by type (all strings to "1",
     * all ints to 1). That crashed the process with SIGSEGV/SEGV_ACCERR: several of
     * those fields are not free-form text — the native layer treats some as sizes or
     * handles, so a placeholder value makes it dereference garbage. Only the tier
     * marker and the two date fields are touched; everything else keeps whatever the
     * JSON constructor already set, which is a well-formed object.
     */
    private fun forceFields(obj: Any) {
        val cls = obj.javaClass
        setStr(cls, obj, "p", "s")
        setStr(cls, obj, "f", FUTURE)
        setStr(cls, obj, "g", FUTURE)
        setBool(cls, obj, "w", true)
    }

    private fun forceFlags(holder: Class<*>) {
        for (name in listOf("k", "B", "y")) {
            try {
                val f = holder.getDeclaredField(name)
                f.isAccessible = true
                if (f.type == Boolean::class.javaPrimitiveType) f.setBoolean(null, true)
            } catch (_: Throwable) {
            }
        }
        try {
            val v = holder.getDeclaredField("v")
            v.isAccessible = true
            if (v.type == java.lang.Boolean::class.java) v.set(null, java.lang.Boolean.TRUE)
        } catch (_: Throwable) {
        }
    }

    private fun setStr(cls: Class<*>, obj: Any, name: String, value: String) {
        try {
            val f = cls.getField(name)
            if (f.type == String::class.java) f.set(obj, value)
        } catch (_: Throwable) {
        }
    }

    private fun setBool(cls: Class<*>, obj: Any, name: String, value: Boolean) {
        try {
            val f = cls.getField(name)
            if (f.type == Boolean::class.javaPrimitiveType) f.setBoolean(obj, value)
        } catch (_: Throwable) {
        }
    }

    private fun field(cls: Class<*>, name: String): Field? = try {
        cls.getDeclaredField(name).also { it.isAccessible = true }
    } catch (_: Throwable) {
        null
    }
}
