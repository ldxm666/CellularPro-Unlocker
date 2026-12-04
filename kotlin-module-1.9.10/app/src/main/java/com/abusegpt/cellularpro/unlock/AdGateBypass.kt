package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/**
 * Turns the "watch an ad to use this" branch into the real action.
 *
 * Cellular Pro gates the network-lock screen on a paid tier, but its free path is
 * not a hard denial — it is an ad wall. The click handler
 * `FragmentLock.cbox_lock_nr_bands()` reaches `FragmentLock.showAD()` for
 * non-members and `FragmentLock.doAction()` for members; the runtime stack proves
 * it:
 *
 *     at FragmentLock.showAD
 *     at FragmentLock.cbox_lock_nr_bands
 *     at A0B0.w40.onClick
 *
 * Suppressing the ad therefore stalls the flow, which is why an ad blocker alone
 * leaves the feature locked. Instead of suppressing, this hook substitutes the
 * member branch: `showAD()` runs `doAction()` and returns. The user gets the
 * feature, and no ad is ever requested.
 *
 * Every other gate in this fragment (LTE/GSM/WCDMA bands, PCI, EARFCN, ARFCN)
 * shares the same showAD/doAction pair, so one hook covers the whole screen.
 */
object AdGateBypass {

    private const val FRAGMENT_LOCK = "make.more.r2d2.cellular_pro.fragment.FragmentLock"

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(FRAGMENT_LOCK, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=adgate_class_missing reason=$t")
            return
        }
        val showAd = try {
            cls.getDeclaredMethod("showAD")
        } catch (t: Throwable) {
            MLog.w("event=adgate_showad_missing reason=$t")
            return
        }
        val doAction = try {
            cls.getDeclaredMethod("doAction")
        } catch (t: Throwable) {
            MLog.w("event=adgate_doaction_missing reason=$t")
            return
        }
        doAction.isAccessible = true
        val prepare = try {
            cls.getDeclaredMethod("doActionPrepare").also { it.isAccessible = true }
        } catch (_: Throwable) {
            null
        }

        api.hook(showAd).setId("cvip_adgate_showad")
            .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
            .intercept { chain ->
                val self = chain.getThisObject()
                MLog.i("event=adgate_bypass -> doAction")
                runAction(self, prepare, doAction)
                null
            }
        MLog.i("event=adgate_ready hook=FragmentLock#showAD->doAction")
    }

    private fun runAction(self: Any?, prepare: Method?, doAction: Method) {
        if (self == null) return
        try {
            if (prepare != null) prepare.invoke(self)
        } catch (t: Throwable) {
            MLog.w("event=adgate_prepare_failed reason=$t")
        }
        try {
            doAction.invoke(self)
            MLog.i("event=adgate_action_done")
        } catch (t: Throwable) {
            MLog.w("event=adgate_action_failed reason=$t")
        }
    }
}
