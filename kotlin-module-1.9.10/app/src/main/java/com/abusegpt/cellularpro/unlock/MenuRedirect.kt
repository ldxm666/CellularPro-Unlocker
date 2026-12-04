package com.abusegpt.cellularpro.unlock

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Restores About-screen menu rows that do nothing when tapped.
 *
 * Every row on the About screen routes through one listener, `A0B0.w40#onClick`. For
 * several rows the native handler decides the user is not entitled and returns without
 * navigating, without a dialog and without a log — the row simply does nothing. The
 * destination screens are not gated themselves: they open and work when started
 * directly, so the missing piece is navigation, not entitlement.
 *
 * Measured on device (row tapped → activity actually reached):
 *
 *     工参管理  -> nothing   (CsvMgrActivity opens fine directly)  "基站工参管理"
 *     LOG回放   -> nothing
 *     业务测试  -> nothing   (TestPlanActivity opens fine directly)
 *     文件管理  -> nothing   (FileManageActivity opens fine directly)
 *     离线地图  -> BaiduOfflineActivity    (not gated)
 *     更多设置  -> MoreSettingsActivity    (not gated)
 *
 * Rows are matched by their label because these menu entries carry no stable view id;
 * the label is read from the clicked view, its children, or its sibling nodes, which
 * covers both "click landed on the row container" and "click landed on the text".
 */
object MenuRedirect {

    private const val LISTENER = "A0B0.w40"
    private const val PKG = "make.more.r2d2.cellular_pro"

    /** Row label -> activity that the row is supposed to open. */
    private val ROUTES = mapOf(
        "工参管理" to "$PKG.activity.CsvMgrActivity",
        "业务测试" to "$PKG.test.activity.TestPlanActivity",
        "文件管理" to "$PKG.activity.FileManageActivity",
        "LOG回放" to "$PKG.activity.FileSelectActivity",
    )

    /**
     * Stable view ids -> activity.
     *
     * Label matching alone breaks the moment the app runs in another language, and these
     * two rows carry real ids (`task_test`, `file_management`), so they are matched first
     * and the text is only consulted for the rows that have no id.
     */
    private val BY_ID = mapOf(
        "task_test" to "$PKG.test.activity.TestPlanActivity",
        "file_management" to "$PKG.activity.FileManageActivity",
    )

    fun install(api: XposedModule, cl: ClassLoader) {
        val cls = try {
            Class.forName(LISTENER, false, cl)
        } catch (t: Throwable) {
            MLog.w("event=menu_class_missing reason=$t")
            return
        }
        var n = 0
        for (m in cls.declaredMethods) {
            if (m.name != "onClick" || m.parameterCount != 1) continue
            try {
                api.hook(m).setId("cvip_menu_redirect")
                    .setExceptionMode(XposedInterface.ExceptionMode.DEFAULT)
                    .intercept { chain ->
                        val v = chain.getArg(0) as? View
                        val idTarget = idOf(v)?.let { BY_ID[it] }
                        val label = if (idTarget == null) labelOf(v) else null
                        val target = if (idTarget != null) {
                            idTarget
                        } else {
                            label?.let { l -> ROUTES.entries.firstOrNull { l.contains(it.key) }?.value }
                        }
                        if (target != null) {
                            val ctx = v?.context
                            if (ctx != null) {
                                MLog.i("event=menu_redirect via=${if (idTarget != null) "id" else "label"} -> $target")
                                try {
                                    ctx.startActivity(
                                        android.content.Intent()
                                            .setClassName(ctx, target)
                                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                } catch (t: Throwable) {
                                    MLog.w("event=menu_redirect_failed target=$target reason=$t")
                                }
                                return@intercept null
                            }
                        }
                        // 会员状态页在非会员账号下没有内容可渲染，且其 native onCreate
                        // 会触发 SIGSEGV（MEMBER_FIX 只能延后不能消除）。打开它等于把
                        // 整个进程搭进去，所以在入口处截住，给用户一句明确的话。
                        if (label != null && label.contains("会员状态")) {
                            MLog.i("event=member_page_blocked")
                            try {
                                android.widget.Toast.makeText(
                                    v!!.context,
                                    "会员状态需要服务端会员数据，当前账号非会员；已跳过该页以免应用重启",
                                    android.widget.Toast.LENGTH_LONG,
                                ).show()
                            } catch (_: Throwable) {
                            }
                            return@intercept null
                        }

                        if (label != null) MLog.i("event=menu_click label=$label")
                        chain.proceed()
                    }
                n++
            } catch (t: Throwable) {
                MLog.w("event=menu_hook_fail reason=$t")
            }
        }
        MLog.i("event=menu_ready hooks=$n routes=${ROUTES.size}")
    }

    /** Resource entry name of the clicked view, its children or its parent row. */
    private fun idOf(v: View?): String? {
        if (v == null) return null
        entryName(v)?.let { return it }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                entryName(v.getChildAt(i))?.let { return it }
            }
        }
        val parent = v.parent
        if (parent is View) entryName(parent)?.let { return it }
        return null
    }

    private fun entryName(v: View?): String? {
        if (v == null || v.id == View.NO_ID) return null
        return try {
            v.resources.getResourceEntryName(v.id)
        } catch (_: Throwable) {
            null
        }
    }

    private fun labelOf(v: View?): String? {
        if (v == null) return null
        textOf(v)?.let { if (it.isNotBlank()) return it }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                textOf(v.getChildAt(i))?.let { if (it.isNotBlank()) return it }
            }
        }
        val parent = v.parent
        if (parent is ViewGroup) {
            for (i in 0 until parent.childCount) {
                val c = parent.getChildAt(i)
                if (c === v) continue
                textOf(c)?.let { if (it.isNotBlank()) return it }
            }
        }
        return null
    }

    private fun textOf(v: View): String? = when (v) {
        is TextView -> v.text?.toString()
        else -> v.contentDescription?.toString()
    }
}
