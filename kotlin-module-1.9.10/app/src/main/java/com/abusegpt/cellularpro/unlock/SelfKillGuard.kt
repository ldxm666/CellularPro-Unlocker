package com.abusegpt.cellularpro.unlock

import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Stops the app from terminating its own process.
 *
 * Every earlier round treated "the screen went blank / the app disappeared" as a
 * crash or as missing data. It is neither. About 16 seconds after the monitor screen
 * appears, a Handler inside it kills the process:
 *
 *     I Process : Process is going to kill itself!
 *     java.lang.Exception
 *         at android.os.Process.killProcess(Process.java:1457)
 *         at make.more.r2d2.cellular_pro.activity.MonitorActivity$a.handleMessage(Native Method)
 *         at android.os.Handler.dispatchMessage(Handler.java:114)
 *         ...
 *     I libc : kill: send 9 to pid <self>
 *
 * `MonitorActivity$a` is a Handler whose native `handleMessage` decides the app must
 * die — an anti-tamper watchdog. Because it runs from the looper, nothing above it
 * ever sees an exception, and the death looks like a silent exit.
 *
 * The guard intercepts the two process-killing entry points and returns without
 * performing the kill. The stack is logged once so the caller stays identifiable, and
 * other arguments are untouched, so nothing else about process handling changes.
 */
object SelfKillGuard {

    private const val MONITOR_HANDLER = "make.more.r2d2.cellular_pro.activity.MonitorActivity\$a"

    fun install(api: XposedModule, cl: ClassLoader) {
        // Primary defence: the watchdog itself. Skipping its handler means the kill is
        // never decided, so it does not matter which mechanism it would have used.
        // Blocking killProcess alone was not enough: the process still died a few
        // seconds later, i.e. the native side has a second way out.
        skipMonitorWatchdog(api, cl)
        blockProcessKills(api, cl)
    }

    private fun skipMonitorWatchdog(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(MONITOR_HANDLER, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=watchdog_class_missing reason=$t")
            return
        }
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.name != "handleMessage") continue
            if (m.parameterCount != 1) continue
            try {
                api.hook(m).setId("cvip_watchdog_skip")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val what = try {
                            (chain.getArg(0) as? android.os.Message)?.what
                        } catch (_: Throwable) {
                            null
                        }
                        MLog.i("event=watchdog_skipped what=$what")
                        null
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=watchdog_hook_fail reason=$t")
            }
        }
        MLog.i("event=watchdog_ready hooks=$n")
    }

    private fun blockProcessKills(api: XposedModule, cl: ClassLoader) {
        val proc = try {
            Class.forName("android.os.Process", false, cl)
        } catch (t: Throwable) {
            MLog.w("event=selfkill_class_missing reason=$t")
            return
        }
        var n = 0
        val wanted = setOf("killProcess", "killProcessQuiet", "sendSignal")
        for (m in proc.declaredMethods) {
            if (m.name !in wanted) continue
            // Only the all-int overloads: killProcess(int), sendSignal(int,int).
            if (m.parameterTypes.any { it != Int::class.javaPrimitiveType }) continue
            try {
                api.hook(m).setId("cvip_selfkill_${m.name}")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val pid = chain.getArg(0)
                        val caller = callerFrame()
                        MLog.i("event=selfkill_blocked pid=$pid caller=$caller")
                        null
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=selfkill_hook_fail name=${m.name} reason=$t")
            }
        }
        MLog.i("event=selfkill_ready hooks=$n")
    }

    /** First app-owned frame above the kill call, for attribution. */
    private fun callerFrame(): String {
        val frames = Throwable().stackTrace
        for (f in frames) {
            val c = f.className
            if (c.startsWith("make.more.r2d2.") || c.startsWith("A0B0.")) {
                return "$c#${f.methodName}"
            }
        }
        return frames.getOrNull(1)?.let { "${it.className}#${it.methodName}" } ?: "unknown"
    }
}
