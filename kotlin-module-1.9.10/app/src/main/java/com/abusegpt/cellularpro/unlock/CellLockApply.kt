package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/**
 * Lets the NR cell lock pass its entitlement test.
 *
 * Measured chain when the padlock is tapped with the licence probe installed:
 *
 *   cbox_lock_nr_pci()  →  A0B0.m3.M0()  →  false   (repeatedly)
 *   paywall_suppressed caller=FragmentLock
 *   <nothing: no doAction, no modem command, serving PCI unchanged>
 *
 * So `M0()` is the predicate that rejects it, and it is consulted *inside* the entry
 * method — suppressing the dialog cannot help, which is what was observed. Band locking
 * never asks, which is why 锁网 works and 锁小区 does not.
 *
 * An earlier attempt skipped the entry method and called `doAction()` directly. That
 * reached `doAction()` but dispatched nothing: the values it needs are prepared after the
 * test, so skipping the entry discarded them.
 *
 * Here the answer is changed only while the call stack is inside the lock fragment. The
 * licence state itself is never written, so nothing persists for the app's integrity
 * watchdog to notice, and every other feature still sees the real value.
 */
object CellLockApply {

    private const val PKG = "make.more.r2d2.cellular_pro"
    private const val HOLDER = "A0B0.m3"
    private const val LOCK_FRAGMENT = "$PKG.fragment.FragmentLock"
    private const val CALLER_MARK = "FragmentLock"

    /**
     * The predicates actually consulted, measured with `LockPathProbe`:
     * `x0 -> false`, `C0 -> false`, `Y0 -> false`, then the paywall. An earlier attempt
     * targeted `M0` because it appeared repeatedly in the log, but `M0` is not on this
     * path — forcing it changed nothing, which is why the lock still failed.
     */
    private val PREDICATES = listOf("x0", "C0", "Y0")

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(HOLDER, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=celllock_holder_missing reason=$t")
            return
        }
        val lockCls = try {
            Class.forName(LOCK_FRAGMENT, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=celllock_fragment_missing reason=$t")
            null
        }
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.parameterCount != 0) continue
            if (m.returnType != Boolean::class.javaPrimitiveType) continue
            if (m.name !in PREDICATES) continue
            try {
                api.hook(m).setId("cvip_celllock_${m.name}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        if (inLock()) {
                            MLog.i("event=celllock_allow ${m.name}")
                            true
                        } else {
                            chain.proceed()
                        }
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=celllock_hook_fail m=${m.name} reason=$t")
            }
        }
        if (n == 0) MLog.w("event=celllock_none_hooked")
        MLog.i("event=celllock_ready hooks=$n")

        // Open the permission window as the padlock handler starts, so the predicates it
        // consults internally — and any worker thread it later hops to — see the answer.
        val entry = lockCls?.declaredMethods?.firstOrNull {
            it.name == "cbox_lock_nr_pci" && it.parameterCount == 0
        }
        if (entry != null) {
            try {
                api.hook(entry).setId("cvip_celllock_window")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        allowUntil = System.currentTimeMillis() + 5000L
                        MLog.i("event=celllock_window_open")
                        chain.proceed()
                    }
                MLog.i("event=celllock_window_hooked")
            } catch (t: Throwable) {
                MLog.w("event=celllock_window_fail reason=$t")
            }
        }

        // 3. The steps after the entitlement test.
        //
        // Measured with the path probe once the predicates were forced:
        //   cbox_lock_nr_pci → showWarningDialog → doAction
        // `doActionPrepare()` is missing from that sequence — band locking always runs
        // prepare first — and `doAction()` alone dispatches nothing, so the serving PCI
        // never moves. Replace the warning dialog with the two steps it was standing in
        // front of.
        val dialog = if (SelfTest.CELL_LOCK_DIALOG) lockCls?.declaredMethods?.firstOrNull {
            it.name == "showWarningDialog" && it.parameterCount == 0
        } else null
        if (dialog != null) {
            try {
                api.hook(dialog).setId("cvip_celllock_dialog")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val self = chain.getThisObject()
                        MLog.i("event=celllock_apply")
                        if (self != null) {
                            // Resolved on the instance: `doActionPrepare` is not declared on
                            // the fragment itself, so a lookup on the class silently found
                            // nothing and the whole branch never installed.
                            val prep = methodOf(self.javaClass, "doActionPrepare")
                            val act = methodOf(self.javaClass, "doAction")
                            MLog.i("event=celllock_steps prep=${prep != null} act=${act != null}")
                            try {
                                prep?.invoke(self)
                                act?.invoke(self)
                                MLog.i("event=celllock_applied")
                            } catch (t: Throwable) {
                                MLog.w("event=celllock_apply_failed reason=$t")
                            }
                        }
                        null
                    }
                MLog.i("event=celllock_dialog_hooked")
            } catch (t: Throwable) {
                MLog.w("event=celllock_dialog_fail reason=$t")
            }
        } else {
            MLog.w("event=celllock_dialog_missing")
        }
    }

    /** Zero-argument no-return method by name, walking up the class chain. */
    private fun methodOf(c: Class<*>, name: String): Method? {
        var k: Class<*>? = c
        while (k != null && k != Any::class.java) {
            k.declaredMethods.firstOrNull { it.name == name && it.parameterCount == 0 }
                ?.let { it.isAccessible = true; return it }
            k = k.superclass
        }
        return null
    }

    /**
     * True while the lock action is in progress.
     *
     * A plain stack test is not enough: the app hands the command to a worker thread
     * before it reaches the radio, and that thread has no lock fragment in its stack, so
     * the predicate went back to false and the command was dropped without any error.
     * Measured: the full chain ran (`cbox_lock_nr_pci → showWarningDialog → doAction`)
     * and the radio still received nothing.
     *
     * So the permission is granted for a short window opened by the lock entry point,
     * which covers whatever thread the app continues on.
     */
    @Volatile
    private var allowUntil = 0L

    /**
     * True only inside the window opened by the cell-lock padlock itself.
     *
     * This used to also allow anything whose stack contained the lock fragment. That was
     * too broad: 锁NR频点 runs in the same fragment, so its predicates got overridden too,
     * the app took a branch it was never meant to take and aborted hard —
     * measured: `FORTIFY: pthread_mutex_lock called on a destroyed mutex`, process dead.
     * Only the cell-lock entry opens the window now.
     */
    private fun inLock(): Boolean = System.currentTimeMillis() < allowUntil

    /** True only while the lock screen is the caller. */
    private fun fromLock(): Boolean {
        for (f in Throwable().stackTrace) {
            if (f.className.endsWith(CALLER_MARK)) return true
        }
        return false
    }
}
