package com.abusegpt.cellularpro.unlock

import android.util.Log
import io.github.libxposed.api.XposedModule

/**
 * Logging shim. Routes through the libxposed interface when the module is
 * attached to a framework, and falls back to plain logcat otherwise so the same
 * code can be exercised outside a hooked process.
 */
object MLog {

    const val TAG = "CellularVipUnlock"

    @Volatile
    private var module: XposedModule? = null

    fun bind(m: XposedModule) {
        module = m
    }

    fun i(msg: String) = emit(Log.INFO, msg, null)

    fun w(msg: String, t: Throwable? = null) = emit(Log.WARN, msg, t)

    fun e(msg: String, t: Throwable? = null) = emit(Log.ERROR, msg, t)

    private fun emit(priority: Int, msg: String, t: Throwable?) {
        val m = module
        if (m != null) {
            try {
                if (t != null) m.log(priority, TAG, msg, t) else m.log(priority, TAG, msg)
                return
            } catch (_: Throwable) {
                // framework detached mid-write; fall through to logcat
            }
        }
        try {
            if (t != null) Log.println(priority, TAG, "$msg\n${Log.getStackTraceString(t)}")
            else Log.println(priority, TAG, msg)
        } catch (_: Throwable) {
            // nothing sensible left to do
        }
    }
}
