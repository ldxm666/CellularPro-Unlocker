package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * libxposed API 102 entry point.
 *
 * The module only acts inside the Cellular Pro process; every other package is left
 * untouched. Each hook group is behind a switch in [SelfTest] because the app's
 * anti-tamper watchdog reacts to some of them by killing its own process, and the
 * groups have to be attributed one at a time.
 */
class CellularVipModule : XposedModule() {

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        MLog.bind(this)
        // Framework introspection is optional: on an older libxposed the getters may be
        // absent, and letting that throw would abort module load entirely.
        val api = try {
            "${getApiVersion()}"
        } catch (_: Throwable) {
            "?"
        }
        val fw = try {
            "${getFrameworkName()} ${getFrameworkVersion()}"
        } catch (_: Throwable) {
            "?"
        }
        MLog.i("event=module_loaded process=${param.getProcessName()} api=$api framework=$fw")
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        val pkg = param.getPackageName()
        // Identity is decided by the app's own classes, not only by the package string.
        // A re-signed or channel build can ship under a different package; requiring an
        // exact match made the module skip such installs entirely and without a word,
        // which is exactly what "installed it, still does nothing" looks like.
        val cl0 = param.getClassLoader()
        val isTarget = pkg == Specs.TARGET_PACKAGE || looksLikeTarget(cl0)
        if (!isTarget) return
        if (pkg != Specs.TARGET_PACKAGE) {
            MLog.i("event=compat_package_mismatch expected=${Specs.TARGET_PACKAGE} actual=$pkg")
        }
        if (!SelfTest.ENABLED) {
            MLog.i("event=disabled pkg=$pkg")
            return
        }
        try {
            val cl = cl0
            MLog.i(
                "event=profile core=${SelfTest.CORE} signal=${SelfTest.SIGNAL} " +
                    "trace=${SelfTest.TRACE} selfkill=${SelfTest.SELF_KILL} " +
                    "patch=${SelfTest.PATCH} memberfix=${SelfTest.MEMBER_FIX} misc=${SelfTest.MISC}"
            )
            if (SelfTest.CORE) {
                UiUnlock.install(this, cl)
                AdBlocker.install(this, cl)
                if (SelfTest.AD_GATE) AdGateBypass.install(this, cl)
                AppContext.whenReady { ctx -> Compat.report(this, cl, ctx) }
            }
            if (SelfTest.SIGNAL) {
                SignalDetailGate.install(this, cl)
                LockFormKeep.install(this, cl)
                if (SelfTest.CELL_LOCK_APPLY) CellLockApply.install(this, cl)
                MenuRedirect.install(this, cl)
                AssistGuard.install(this, cl)
                if (SelfTest.EXPORT) ExportRedirect.install(this, cl)
            }
            if (SelfTest.TRACE) {
                ActivityTrace.install(this, cl)
            }
            if (SelfTest.SELF_KILL) SelfKillGuard.install(this, cl)
            if (SelfTest.PATCH) AppContext.whenReady { ctx -> NativePatcher.install(this, ctx) }
            if (SelfTest.MISC) {
                Engine(this, cl, pkg).install()
            }
            MLog.i("event=install_complete pkg=$pkg")
        } catch (t: Throwable) {
            MLog.e("event=install_failed pkg=$pkg", t)
        }
    }

    /**
     * True when the process carries the app's distinctive obfuscated classes.
     *
     * `A0B0.m3` plus the lock fragment is a fingerprint that survives a rename of the
     * package while still not matching unrelated software.
     */
    private fun looksLikeTarget(cl: ClassLoader): Boolean {
        val markers = listOf(
            "A0B0.m3",
            "make.more.r2d2.cellular_pro.fragment.FragmentLock",
        )
        return markers.all {
            try {
                Class.forName(it, false, cl)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
}
