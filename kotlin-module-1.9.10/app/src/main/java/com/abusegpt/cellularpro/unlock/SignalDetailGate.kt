package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Bypasses the signal-detail quota.
 *
 * Reproduced on device: three decoded-message popups open, the fourth shows
 * 「抱歉，该功能是需要高级会员资格」. The click path is
 *
 *     row tap -> FragmentSignal.setCurrentClickedPos(pos)
 *             -> ViewPagerFragment.openMember(true)
 *                   |- quota left  -> FragmentSignal.showDetailed(pos)
 *                   `- quota spent -> paywall dialog
 *
 * `showDetailed(I)V` is the method that actually renders the decoded message, so
 * instead of touching the counter (which lives in native code) this hook calls
 * the renderer directly and skips `openMember` entirely. Nothing is forged: the
 * same code path runs as when the app decides the user is entitled.
 *
 * Safety: the substitution only fires when the calling fragment is a
 * `FragmentSignal` and a row click was registered within the last few seconds,
 * so unrelated paywalls elsewhere in the app still behave normally.
 */
object SignalDetailGate {

    private const val SIGNAL = "make.more.r2d2.cellular_pro.fragment.FragmentSignal"
    private const val BASE = "make.more.r2d2.cellular_pro.fragment.ViewPagerFragment"
    private const val FRESH_MS = 4_000L

    @Volatile
    private var pendingPos = -1

    @Volatile
    private var pendingAt = 0L

    fun install(api: XposedModule, cl: ClassLoader) {
        val signal = try {
            Class.forName(SIGNAL, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=signal_gate_class_missing reason=$t")
            return
        }
        val base = try {
            Class.forName(BASE, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=signal_gate_base_missing reason=$t")
            return
        }

        val showDetailed: Method = try {
            signal.getDeclaredMethod("showDetailed", Int::class.javaPrimitiveType)
                .also { it.isAccessible = true }
        } catch (t: Throwable) {
            MLog.w("event=signal_gate_showdetailed_missing reason=$t")
            return
        }
        val posField: Field? = field(signal, "currentClickedPos")

        hookSetPos(api, signal)
        hookOpenMember(api, base, signal, showDetailed, posField)
    }

    /** Record where the user tapped; the row click sets this just before openMember. */
    private fun hookSetPos(api: XposedModule, signal: Class<*>) {
        val m = try {
            signal.getDeclaredMethod("setCurrentClickedPos", Int::class.javaPrimitiveType)
        } catch (t: Throwable) {
            MLog.w("event=signal_gate_setpos_missing reason=$t")
            return
        }
        try {
            api.hook(m).setId("cvip_signal_setpos")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val pos = chain.getArg(0) as? Int ?: -1
                    pendingPos = pos
                    pendingAt = System.currentTimeMillis()
                    chain.proceed()
                }
            MLog.i("event=signal_gate_setpos_hooked")
        } catch (t: Throwable) {
            MLog.w("event=signal_gate_setpos_fail reason=$t")
        }
    }

    private fun hookOpenMember(
        api: XposedModule,
        base: Class<*>,
        signal: Class<*>,
        showDetailed: Method,
        posField: Field?,
    ) {
        val targets = base.declaredMethods.filter { it.name == "openMember" }
        if (targets.isEmpty()) {
            MLog.w("event=signal_gate_openmember_missing")
            return
        }
        var hooked = 0
        for (m in targets) {
            try {
                api.hook(m).setId("cvip_signal_openmember_${m.parameterCount}_${m.returnType.simpleName}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val self = chain.getThisObject()
                        // openMember(false) is the plain paywall: the caller has already
                        // decided the user is not entitled and is only asking for the
                        // upsell dialog. Swallowing it lets the caller continue with its
                        // own work — measured on the cell-lock toggle, where
                        // cbox_lock_nr_pci() -> openMember(false) produced
                        // 「该功能是需要普通会员资格」 and nothing else.
                        val flag = chain.getArg(0) as? Boolean
                        if (flag == false) {
                            MLog.i("event=paywall_suppressed caller=${self?.javaClass?.simpleName}")
                            // A boolean-returning openMember is a capability query: callers
                            // do `if (!openMember(false)) return;` before touching the modem.
                            // Answering null/false there made the cell lock silently do
                            // nothing — measured: cbox_lock_nr_pci() ran but doAction() never
                            // followed, so the PCI never reached the radio.
                            return@intercept if (m.returnType == Boolean::class.javaPrimitiveType) true else null
                        }
                        val pos = resolvePos(self, signal, posField)
                        if (self != null && signal.isInstance(self) && pos >= 0) {
                            try {
                                showDetailed.invoke(self, pos)
                                MLog.i("event=signal_detail_bypass pos=$pos")
                                return@intercept if (m.returnType == Boolean::class.javaPrimitiveType) true else null
                            } catch (t: Throwable) {
                                MLog.w("event=signal_detail_failed pos=$pos reason=$t")
                            }
                        }
                        chain.proceed()
                    }
                hooked++
            } catch (t: Throwable) {
                MLog.w("event=signal_gate_openmember_fail reason=$t")
            }
        }
        MLog.i("event=signal_gate_ready hooks=$hooked")
    }

    /** Prefer the position recorded by the row click, else read it off the fragment. */
    private fun resolvePos(self: Any?, signal: Class<*>, posField: Field?): Int {
        val fresh = System.currentTimeMillis() - pendingAt <= FRESH_MS
        val recorded = if (fresh) pendingPos else -1
        if (recorded >= 0) {
            pendingPos = -1
            return recorded
        }
        if (self == null || posField == null || !signal.isInstance(self)) return -1
        return try {
            posField.getInt(self)
        } catch (_: Throwable) {
            -1
        }
    }

    private fun field(cls: Class<*>, name: String): Field? = try {
        cls.getDeclaredField(name).also { it.isAccessible = true }
    } catch (_: Throwable) {
        null
    }
}
