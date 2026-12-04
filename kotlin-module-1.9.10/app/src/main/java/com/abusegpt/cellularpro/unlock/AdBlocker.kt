package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

/**
 * Suppresses ad display.
 *
 * Cellular Pro bundles two networks and both are live:
 *   - Tencent GDT / 优量汇 (`com.qq.e.*`, engine loaded from assets/gdt_plugin)
 *   - Kuaishou kwad (`com.kwad.*`)
 *
 * Only the *display* entry points are neutralised. Loading is left intact on
 * purpose: both SDKs already deliver their own "no ad" callbacks, so the app's
 * existing success/failure paths keep running, the splash screen's 4 s fallback
 * timer stays armed, and nothing waits on a callback that will never arrive.
 *
 * Suppressing SDK init instead is deliberately avoided — the app drives both
 * SDKs from native code with no visible null guard, and an uninitialised SDK
 * turns into an uncatchable NPE inside libQualcommAdapter.so.
 */
object AdBlocker {

    /** Class -> methods that must never actually present an ad. */
    private val TARGETS: List<Pair<String, Set<String>>> = listOf(
        // ---- Tencent GDT ----
        "com.qq.e.ads.interstitial2.UnifiedInterstitialAD" to setOf("show", "showFullScreenAD"),
        "com.qq.e.ads.rewardvideo.RewardVideoAD" to setOf("show"),
        "com.qq.e.ads.splash.SplashAD" to setOf("showAd"),
        "com.qq.e.ads.banner2.UnifiedBannerView" to setOf("loadAD"),
        // ---- Kuaishou kwad ----
        "com.kwad.sdk.api.KsSplashScreenAd" to setOf("show"),
        "com.kwad.sdk.api.KsInterstitialAd" to setOf("show"),
        "com.kwad.sdk.api.KsRewardVideoAd" to setOf("show"),
        "com.kwad.sdk.api.KsFullScreenVideoAd" to setOf("show"),
        "com.kwad.sdk.api.KsDrawAd" to setOf("show"),
    )

    fun install(api: XposedModule, cl: ClassLoader) {
        var total = 0
        for ((clsName, methods) in TARGETS) {
            val cls = try {
                Class.forName(clsName, false, cl)
            } catch (_: Throwable) {
                MLog.i("event=ad_class_absent cls=$clsName")
                continue
            }
            total += blockMethods(api, cls, clsName, methods)
        }
        MLog.i("event=ad_block_done hooks=$total")
    }

    private fun blockMethods(
        api: XposedModule,
        cls: Class<*>,
        clsName: String,
        names: Set<String>,
    ): Int {
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.name !in names) continue
            if (java.lang.reflect.Modifier.isAbstract(m.modifiers)) continue
            try {
                block(api, m, clsName)
                n++
            } catch (t: Throwable) {
                MLog.w("event=ad_hook_fail target=${clsName}#${m.name} reason=$t")
            }
        }
        return n
    }

    private fun block(api: XposedModule, m: Method, clsName: String) {
        api.hook(m).setId("cvip_ad_${clsName.substringAfterLast('.')}_${m.name}")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                MLog.i("event=ad_suppressed target=${clsName}#${m.name}")
                null
            }
    }
}
