package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Constructor
import java.lang.reflect.Field

/**
 * Forces the parsed membership record to "senior member, never expires".
 *
 * `A0B0.lg0` is the app's membership model. Its fields are public and are filled
 * by the plain-Java `lg0(String json)` constructor from the server's Bmob row:
 *
 *     p = member_type   ("s" = senior / 高级会员)
 *     w = nrForce       (cleared unless member_type == "s")
 *     f = expireDate
 *
 * Every later check is native code reading those same fields, so rewriting them
 * once at parse time makes the whole app see a valid senior licence. The no-arg
 * constructor is deliberately not touched: it is a caller whitelist that throws
 * unless it is invoked from A0B0.m3, so the module never instantiates the model
 * itself — it only adjusts instances the app already created.
 */
object MemberForcer {

    private const val MODEL = "A0B0.lg0"
    private const val FAR_FUTURE = "2099-12-31 23:59:59"

    /** Senior tier with a far-future expiry and nrForce already set. */
    private const val SENIOR_JSON =
        "{\"member_type\":\"s\",\"nrForce\":true,\"expireDate\":\"2099-12-31 23:59:59\"," +
            "\"uuid\":\"cvip-local\",\"order\":\"cvip-local\",\"info\":\"senior\"}"

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(MODEL, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=member_model_missing cls=$MODEL reason=$t")
            return
        }
        hookJsonCtor(api, cls)
        blockSetter(api, cls, "P", String::class.java)
        blockSetter(api, cls, "T", Boolean::class.javaPrimitiveType!!)
        hookAccessor(api, cl, cls)
        MLog.i("event=member_forcer_ready cls=$MODEL")
    }

    /**
     * `A0B0.m3#f0()` is the only accessor returning the membership record. On a
     * device that never completed a purchase it returns null, and every gate
     * then treats the user as free — which is why a fresh install shows the
     * "watch an ad to use this" path. Returning a forged senior record here
     * makes the app take its paid branch without touching any ad flow.
     */
    private fun hookAccessor(api: XposedModule, cl: ClassLoader, model: Class<*>) {
        val holder = try {
            Class.forName("A0B0.m3", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=member_holder_missing reason=$t")
            return
        }
        val getter = try {
            holder.getDeclaredMethod("f0")
        } catch (t: Throwable) {
            MLog.w("event=member_accessor_missing reason=$t")
            return
        }
        val jsonCtor = model.getDeclaredConstructor(String::class.java)
        jsonCtor.isAccessible = true
        api.hook(getter).setId("cvip_member_get")
            .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
            .intercept { chain ->
                var r = chain.proceed()
                if (r == null) {
                    r = try {
                        jsonCtor.newInstance(SENIOR_JSON)
                    } catch (t: Throwable) {
                        MLog.w("event=member_forge_failed reason=$t")
                        null
                    }
                    if (r != null) MLog.i("event=member_forged")
                } else {
                    force(r)
                }
                r
            }
        MLog.i("event=member_accessor_hooked")
    }

    private fun hookJsonCtor(api: XposedModule, cls: Class<*>) {
        val ctor: Constructor<*> = try {
            cls.getDeclaredConstructor(String::class.java)
        } catch (t: Throwable) {
            MLog.w("event=member_ctor_missing reason=$t")
            return
        }
        api.hook(ctor).setId("cvip_member_ctor")
            .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
            .intercept { chain ->
                val r = chain.proceed()
                try {
                    force(chain.getThisObject())
                } catch (t: Throwable) {
                    MLog.w("event=member_force_failed reason=$t")
                }
                r
            }
        MLog.i("event=member_ctor_hooked")
    }

    /** Setters could overwrite the forced values later; let them do nothing. */
    private fun blockSetter(api: XposedModule, cls: Class<*>, name: String, param: Class<*>) {
        val m = try {
            cls.getDeclaredMethod(name, param)
        } catch (_: Throwable) {
            MLog.i("event=member_setter_absent name=$name")
            return
        }
        try {
            api.hook(m).setId("cvip_member_setter_$name")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { _ -> null }
            MLog.i("event=member_setter_blocked name=$name")
        } catch (t: Throwable) {
            MLog.w("event=member_setter_fail name=$name reason=$t")
        }
    }

    private fun force(obj: Any?) {
        if (obj == null) return
        val cls = obj.javaClass
        val type = setField(cls, obj, "p", "s")
        val nrForce = setField(cls, obj, "w", true)
        val expiry = setField(cls, obj, "f", FAR_FUTURE)
        MLog.i("event=member_forced type=$type nrForce=$nrForce expiry=$expiry")
    }

    private fun setField(cls: Class<*>, obj: Any, name: String, value: Any): Boolean = try {
        val f: Field = cls.getDeclaredField(name)
        f.isAccessible = true
        f.set(obj, value)
        true
    } catch (_: Throwable) {
        false
    }
}
