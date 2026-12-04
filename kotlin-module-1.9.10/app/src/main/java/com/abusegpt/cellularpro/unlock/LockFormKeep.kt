package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Stops the live refresh from wiping the cell-lock form.
 *
 * Measured trace when the user taps the padlock:
 *
 *   value=true   <- FragmentLock#onCreateView
 *   value=false  <- FragmentLock$e#afterTextChanged <- FragmentLock#onAutoRefresh
 *                   <- MonitorActivity$a#handleMessage
 *   value=true   <- the user's tap
 *
 * So every ~20 s the refresh path re-enters the text watcher, which clears the ARFCN/PCI
 * fields and unchecks the padlock — the lock never survives long enough to take effect.
 * That is the actual reason 锁小区 has never worked, not a missing paywall bypass.
 *
 * The fix is surgical: drop only the writes that originate from `onAutoRefresh`, keeping
 * the user's own edits and the rest of the refresh intact.
 */
object LockFormKeep {

    private const val PKG = "make.more.r2d2.cellular_pro"
    private const val LOCK_FRAGMENT = "$PKG.fragment.FragmentLock"
    private const val REFRESH_MARK = "onAutoRefresh"

    /** `cbox_lock_nr_pci` — the cell-lock padlock this class exists to protect. */
    private const val CELL_LOCK_ID = 2131296425
    private const val CELL_LOCK_NAME = "cbox_lock_nr_pci"

    /**
     * Matches the padlock by resource entry name first.
     *
     * The numeric id is build-specific: a re-signed or re-built APK gets new ids, and the
     * hardcoded value then silently protects nothing. The name is stable across builds of
     * the same version, so it is tried first with the old constant kept as a fallback.
     */
    private fun isCellLock(v: android.view.View): Boolean {
        return try {
            v.resources.getResourceEntryName(v.id) == CELL_LOCK_NAME
        } catch (_: Throwable) {
            v.id == CELL_LOCK_ID
        }
    }

    fun install(api: XposedModule, cl: ClassLoader) {
        var n = 0
        val outer = try {
            Class.forName(LOCK_FRAGMENT, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=lockkeep_missing reason=$t")
            return
        }

        // 1. The nested TextWatcher that rewrites the fields.
        for (inner in outer.declaredClasses) {
            val m = inner.declaredMethods.firstOrNull {
                it.name == "afterTextChanged" && it.parameterCount == 1
            } ?: continue
            try {
                api.hook(m).setId("cvip_lockkeep_${inner.simpleName}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        if (fromRefresh()) {
                            MLog.i("event=lockkeep_text_blocked")
                            return@intercept null
                        }
                        chain.proceed()
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=lockkeep_text_fail c=${inner.simpleName} reason=$t")
            }
        }

        // 2. The checkbox clear that follows it.
        //
        // Scoped to the cell-lock padlock only. A blanket block here also caught the
        // network-lock padlocks, which left them stuck checked and impossible to uncheck
        // (measured: 291 blocked calls). The refresh may only be prevented from undoing
        // the cell-lock control.
        val cb = try {
            Class.forName("android.widget.CompoundButton", false, cl)
        } catch (_: Throwable) {
            null
        }
        val setChecked = cb?.declaredMethods?.firstOrNull {
            it.name == "setChecked" && it.parameterCount == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }
        if (setChecked != null) {
            try {
                api.hook(setChecked).setId("cvip_lockkeep_check")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val value = chain.getArg(0) as? Boolean ?: false
                        val self = chain.getThisObject() as? android.view.View
                        if (!value && self != null && isCellLock(self) && fromRefresh()) {
                            MLog.i("event=lockkeep_check_blocked")
                            return@intercept null
                        }
                        chain.proceed()
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=lockkeep_check_fail reason=$t")
            }
        }

        MLog.i("event=lockkeep_ready hooks=$n")
    }

    /** True when the current call stack passes through the periodic refresh. */
    private fun fromRefresh(): Boolean {
        for (f in Throwable().stackTrace) {
            if (f.methodName == REFRESH_MARK) return true
        }
        return false
    }
}
