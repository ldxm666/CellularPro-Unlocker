package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field

/**
 * Keeps the signal-detail quota from ever running out.
 *
 * The 信令 (signaling) screen lets a free user open a decoded message popup a few
 * times and then shows 「抱歉，该功能是需要高级会员资格」. Reproduced exactly: three
 * popups open, the fourth raises the paywall.
 *
 * The quota is not in native memory — it is two ordinary fields on
 * `FragmentSignal`: the instance counter `signalTryTimes` and the static
 * `tryTimes`. Every row tap goes through `ViewPagerFragment.openMember(Z)`, so
 * zeroing both counters around that call means the check always sees a fresh
 * allowance. The ad-reward flags on the same class (`rewardValid`, `noAD`) are
 * set too, so the popup never takes the "watch an ad" branch either.
 */
object QuotaReset {

    private const val FRAGMENT_SIGNAL = "make.more.r2d2.cellular_pro.fragment.FragmentSignal"
    private const val BASE_FRAGMENT = "make.more.r2d2.cellular_pro.fragment.ViewPagerFragment"

    fun install(api: XposedModule, cl: ClassLoader) {
        val signal = try {
            Class.forName(FRAGMENT_SIGNAL, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=quota_class_missing reason=$t")
            return
        }
        val base = try {
            Class.forName(BASE_FRAGMENT, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=quota_base_missing reason=$t")
            return
        }

        val staticTry = field(signal, "tryTimes")
        val instanceTry = field(signal, "signalTryTimes")
        val rewardValid = field(signal, "rewardValid")
        val noAd = field(signal, "noAD")
        val clickCount = field(signal, "clickCount")
        // The screen keeps a singleton reference; the counter may live on that
        // instance rather than on the fragment the click arrived through.
        val singleton = field(signal, "fragmentSignal")

        val targets = base.declaredMethods.filter { it.name == "openMember" }
        if (targets.isEmpty()) {
            MLog.w("event=quota_openmember_missing")
            return
        }
        var hooked = 0
        for (m in targets) {
            try {
                api.hook(m).setId("cvip_quota_${m.parameterCount}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val self = chain.getThisObject()
                        val targets = ArrayList<Any?>()
                        targets.add(self)
                        try {
                            targets.add(singleton?.get(null))
                        } catch (_: Throwable) {
                        }
                        for (t in targets) {
                            reset(staticTry, instanceTry, clickCount, rewardValid, noAd, t, signal)
                        }
                        val r = chain.proceed()
                        // The counter may be bumped inside the call; clear it again
                        // so the next tap starts from zero.
                        for (t in targets) {
                            reset(staticTry, instanceTry, clickCount, rewardValid, noAd, t, signal)
                        }
                        r
                    }
                hooked++
            } catch (t: Throwable) {
                MLog.w("event=quota_hook_fail reason=$t")
            }
        }
        MLog.i("event=quota_ready hooks=$hooked")
    }

    private fun reset(
        staticTry: Field?,
        instanceTry: Field?,
        clickCount: Field?,
        rewardValid: Field?,
        noAd: Field?,
        self: Any?,
        signal: Class<*>,
    ) {
        try {
            staticTry?.setInt(null, 0)
        } catch (_: Throwable) {
        }
        if (self == null || !signal.isInstance(self)) return
        try {
            val before = instanceTry?.getInt(self)
            instanceTry?.setInt(self, 0)
            if (before != null && before != 0) MLog.i("event=quota_reset signalTryTimes=$before->0")
        } catch (_: Throwable) {
        }
        try {
            clickCount?.setInt(self, 0)
        } catch (_: Throwable) {
        }
        try {
            rewardValid?.setBoolean(self, true)
        } catch (_: Throwable) {
        }
        try {
            noAd?.setBoolean(self, true)
        } catch (_: Throwable) {
        }
    }

    private fun field(cls: Class<*>, name: String): Field? = try {
        cls.getDeclaredField(name).also { it.isAccessible = true }
    } catch (_: Throwable) {
        null
    }
}
