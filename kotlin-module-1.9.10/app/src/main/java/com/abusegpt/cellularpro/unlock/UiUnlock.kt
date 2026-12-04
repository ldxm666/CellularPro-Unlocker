package com.abusegpt.cellularpro.unlock

import android.view.View
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Removes the membership wall at the view layer.
 *
 * Cellular Pro 1.9.10 decides membership inside its native library and expresses
 * the verdict purely as disabled views plus "locked" toggles
 * (`cbox_lock_nr_bands` arrives with enabled=false). Re-enabling those views is
 * enough for the feature to work, and it does not depend on knowing which native
 * accessor produced the verdict, so it survives rebuilds of the target.
 *
 * The original call is always allowed to run first and the correction is applied
 * afterwards. `proceedWith` is deliberately not used: during view inflation the
 * framework invokes these setters on partially constructed objects, and
 * substituting arguments there fails the chain's receiver check and aborts
 * layout inflation.
 */
object UiUnlock {

    private val ENABLE_PATTERNS = listOf(
        "cbox_lock", "checkbox_btn", "rbto_", "radio_btn", "edit_",
        "tv_lte_lock", "tv_reset", "tv_nr_band_config", "tv_nr_cell",
        "tv_freq_query", "tv_ask", "cbox_issele",
    )

    private val HIDE_PATTERNS = listOf("img_vip", "layout_vip_state", "vip_state")

    fun install(api: XposedModule, cl: ClassLoader) {
        hookSetEnabled(api, cl)
        hookSetVisibility(api, cl)
        hookSetClickable(api, cl)
    }

    private fun hookSetEnabled(api: XposedModule, cl: ClassLoader) {
        try {
            val m = Class.forName("android.view.View", false, cl)
                .getDeclaredMethod("setEnabled", Boolean::class.javaPrimitiveType)
            api.hook(m).setId("cvip_enable")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val r = chain.proceed()
                    val want = chain.getArg(0) as? Boolean
                    if (want == false) {
                        val v = chain.getThisObject() as? View
                        if (v != null) {
                            val name = resName(v)
                            if (ENABLE_PATTERNS.any { name.startsWith(it) }) {
                                try {
                                    v.isEnabled = true
                                    MLog.i("event=force_enable view=$name")
                                } catch (_: Throwable) {
                                }
                            }
                        }
                    }
                    r
                }
            MLog.i("event=ui_hook kind=setEnabled")
        } catch (t: Throwable) {
            MLog.w("event=ui_hook_fail kind=setEnabled reason=$t")
        }
    }

    /** Re-entrancy guard: setting visibility from inside this hook calls itself again. */
    private val hiding = ThreadLocal.withInitial { false }

    private fun hookSetVisibility(api: XposedModule, cl: ClassLoader) {
        try {
            val m = Class.forName("android.view.View", false, cl)
                .getDeclaredMethod("setVisibility", Int::class.javaPrimitiveType)
            api.hook(m).setId("cvip_visibility")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val r = chain.proceed()
                    val v = chain.getThisObject() as? View
                    if (v != null) {
                        val name = resName(v)
                        if (HIDE_PATTERNS.any { name.startsWith(it) } && !hiding.get()) {
                            // Assigning visibility re-enters this same hook. Without the
                            // guard it recursed until StackOverflowError, which the
                            // catch below swallowed — so the view was never reliably hidden.
                            hiding.set(true)
                            try {
                                v.visibility = View.GONE
                                MLog.i("event=hide_vip view=$name")
                            } catch (_: Throwable) {
                            } finally {
                                hiding.set(false)
                            }
                        }
                    }
                    r
                }
            MLog.i("event=ui_hook kind=setVisibility")
        } catch (t: Throwable) {
            MLog.w("event=ui_hook_fail kind=setVisibility reason=$t")
        }
    }

    private fun hookSetClickable(api: XposedModule, cl: ClassLoader) {
        try {
            val m = Class.forName("android.view.View", false, cl)
                .getDeclaredMethod("setClickable", Boolean::class.javaPrimitiveType)
            api.hook(m).setId("cvip_clickable")
                .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                .intercept { chain ->
                    val r = chain.proceed()
                    val want = chain.getArg(0) as? Boolean
                    if (want == false) {
                        val v = chain.getThisObject() as? View
                        if (v != null) {
                            val name = resName(v)
                            if (ENABLE_PATTERNS.any { name.startsWith(it) }) {
                                try {
                                    v.isClickable = true
                                } catch (_: Throwable) {
                                }
                            }
                        }
                    }
                    r
                }
            MLog.i("event=ui_hook kind=setClickable")
        } catch (t: Throwable) {
            MLog.w("event=ui_hook_fail kind=setClickable reason=$t")
        }
    }

    private fun resName(v: View): String = try {
        v.resources.getResourceEntryName(v.id)
    } catch (_: Throwable) {
        ""
    }
}
