package com.abusegpt.cellularpro.unlock

import android.content.Context
import io.github.libxposed.api.XposedModule

/**
 * Startup compatibility report.
 *
 * The module identifies everything by obfuscated names (`A0B0.m3`, `FragmentLock`,
 * `cbox_lock_nr_pci`). Those names belong to one build of the app: a different version,
 * a re-signed APK or a different channel produces a different set, and every hook then
 * fails quietly — the app looks untouched and the user reports "installed it, still does
 * nothing".
 *
 * This writes one line per target saying whether it resolved, so that report is the first
 * thing to look at instead of guessing. Nothing is changed here; it only observes.
 */
object Compat {

    private const val PKG = "make.more.r2d2.cellular_pro"

    private val CLASSES = listOf(
        "android.widget.CompoundButton" to "framework: checkbox guard",
        "android.view.View" to "framework: export/visibility hooks",
        "$PKG.fragment.ViewPagerFragment" to "isExpire predicate (absent in 1.9.10)",
        "$PKG.fragment.FragmentLock" to "band/cell/ARFCN lock screen",
        "$PKG.fragment.FragmentSignal" to "signalling list + detail",
        "$PKG.activity.CsvMgrActivity" to "cell-params manager (menu target)",
        "$PKG.activity.FileSelectActivity" to "LOG replay (menu target)",
        "$PKG.test.activity.TestPlanActivity" to "business test (menu target)",
        "$PKG.activity.FileManageActivity" to "file manager (menu target)",
        "A0B0.m3" to "licence holder (cell-lock predicates)",
        "A0B0.cq0" to "lock request sink",
        "A0B0.xy" to "lock progress toast",
    )

    private val RESOURCES = listOf(
        "cbox_lock_nr_pci" to "cell-lock padlock",
        "cbox_lock_nr_bands" to "band-lock padlock",
        "edit_nr_pci_arfcn" to "cell-lock ARFCN field",
        "edit_nr_pci" to "cell-lock PCI field",
        "btn_export" to "signal export button",
        "tv_reset" to "clear-lock button",
    )

    fun report(api: XposedModule, cl: ClassLoader, ctx: Context) {
        val pkgMgr = ctx.packageManager
        var code = -1L
        var name = "?"
        try {
            val info = pkgMgr.getPackageInfo(PKG, 0)
            @Suppress("DEPRECATION")
            code = if (info.versionCode != 0) info.versionCode.toLong() else info.longVersionCode
            name = info.versionName ?: "?"
        } catch (t: Throwable) {
            MLog.w("event=compat_pkg_fail reason=$t")
        }
        MLog.i(
            "event=compat app=$name($code) sdk=${android.os.Build.VERSION.SDK_INT} " +
                "api=${safe { "${api.getApiVersion()}" }}" +
                " framework=${safe { "${api.getFrameworkName()} ${api.getFrameworkVersion()}" }}"
        )

        var classOk = 0
        val classes = if (SelfTest.FORCE_COMPAT_MISMATCH) {
            CLASSES + ("A0B0.does_not_exist" to "self-test: forced mismatch")
        } else {
            CLASSES
        }
        for ((cls, role) in classes) {
            val present = try {
                Class.forName(cls, false, cl)
                true
            } catch (_: Throwable) {
                false
            }
            if (present) classOk++
            MLog.i("event=compat_class present=$present name=$cls role=\"$role\"")
        }

        var resOk = 0
        for ((res, role) in RESOURCES) {
            val id = try {
                ctx.resources.getIdentifier(res, "id", PKG)
            } catch (_: Throwable) {
                0
            }
            val present = id != 0
            if (present) resOk++
            MLog.i("event=compat_res present=$present name=$res id=$id role=\"$role\"")
        }

        MLog.i("event=compat_summary classes=$classOk/${classes.size} res=$resOk/${RESOURCES.size}")
        if (classOk < classes.size || resOk < RESOURCES.size) {
            // Loud on purpose: a partial match is why a user sees "installed, no effect"
            // and has nothing to report. The counts point at the version mismatch.
            MLog.w(
                "event=compat_incomplete classes=$classOk/${classes.size} " +
                    "res=$resOk/${RESOURCES.size} app=$name($code) — " +
                    "this build was made for 1.9.10; targets above with present=false " +
                    "are the ones that will not work on this app version"
            )
            // A user who never opens the log would otherwise just see "nothing happens".
            // One toast, only on mismatch, names the cause instead of leaving it silent.
            showMismatchToast(ctx, classOk, classes.size, resOk)
        }
    }

    /** Older libxposed builds may not expose every getter; never let that abort a report. */
    private inline fun safe(block: () -> String): String =
        try {
            block()
        } catch (_: Throwable) {
            "?"
        }

    private fun showMismatchToast(ctx: Context, classOk: Int, classTotal: Int, resOk: Int) {        try {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    android.widget.Toast.makeText(
                        ctx,
                        "CellularVip: 目标不匹配 (${classOk}/${classTotal} 类, " +
                            "${resOk}/${RESOURCES.size} 资源)，功能可能无效；详见 LSPosed 日志",
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                } catch (_: Throwable) {
                }
            }
        } catch (t: Throwable) {
            MLog.w("event=compat_toast_fail reason=$t")
        }
    }
}
