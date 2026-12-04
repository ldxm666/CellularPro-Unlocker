package com.abusegpt.cellularpro.unlock

import android.content.Context
import android.content.SharedPreferences

/**
 * Rewrites the persisted membership state inside the target process so the first
 * screen after a cold start already reads as unlocked, without waiting for the
 * hooked getters to be called.
 *
 * Only keys that name a membership concept are touched; everything else is left
 * byte-for-byte alone.
 */
object PrefsSweeper {

    private val VIP_KEY = Regex(
        "(?i)(vip|member|premium|pro_|_pro$|paid|purchase|subscri|licen[cs]e|forever|unlock|lifetime)"
    )
    private val EXPIRY_KEY = Regex("(?i)(expire|expiry|end_?time|valid_?until|deadline|overdue)")

    /**
     * Off by default: the membership cache (`MemberState`) is AES-GCM encrypted
     * with a key held inside the native library, so rewriting prefs cannot forge
     * an entitlement, and a generic sweep only perturbs unrelated SDK state.
     */
    const val ENABLED = false

    fun install(pkg: String) {
        if (!ENABLED) return
        AppContext.whenReady { ctx ->
            try {
                sweep(pkg, ctx)
            } catch (t: Throwable) {
                MLog.w("event=prefs_sweep_failed pkg=$pkg reason=$t")
            }
        }
    }

    private fun sweep(pkg: String, ctx: Context) {
        val names = sharedPrefNames(ctx)
        if (names.isEmpty()) {
            MLog.w("event=prefs_sweep no_files pkg=$pkg")
            return
        }
        var touchedKeys = 0
        var touchedFiles = 0
        for (name in names) {
            val sp: SharedPreferences = try {
                ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
            } catch (_: Throwable) {
                continue
            }
            val all = try {
                sp.all
            } catch (_: Throwable) {
                continue
            }
            if (all.isEmpty()) continue
            val edit = sp.edit()
            var changed = false
            for ((k, v) in all) {
                val forced = forcedValue(k, v) ?: continue
                when (forced) {
                    is Boolean -> edit.putBoolean(k, forced)
                    is Int -> edit.putInt(k, forced)
                    is Long -> edit.putLong(k, forced)
                    is String -> edit.putString(k, forced)
                    else -> continue
                }
                changed = true
                touchedKeys++
                MLog.i("event=prefs_force file=$name key=$k from=${v} to=$forced")
            }
            if (changed) {
                try {
                    edit.commit()
                    touchedFiles++
                } catch (t: Throwable) {
                    MLog.w("event=prefs_commit_failed file=$name reason=$t")
                }
            }
        }
        MLog.i("event=prefs_sweep_done pkg=$pkg files=$touchedFiles keys=$touchedKeys")
    }

    /** Membership-shaped value for a key, or null to leave it untouched. */
    private fun forcedValue(key: String, current: Any?): Any? {
        if (EXPIRY_KEY.containsMatchIn(key)) {
            return when (current) {
                is Long -> System.currentTimeMillis() + TEN_YEARS_MS
                is Int -> Int.MAX_VALUE
                is String -> "2099-12-31"
                else -> null
            }
        }
        if (!VIP_KEY.containsMatchIn(key)) return null
        return when (current) {
            is Boolean -> true
            is Int -> 1
            is Long -> System.currentTimeMillis() + TEN_YEARS_MS
            is String -> when {
                current.isEmpty() -> "1"
                current == "false" -> "true"
                else -> null
            }
            else -> null
        }
    }

    private fun sharedPrefNames(ctx: Context): List<String> {
        val dir = java.io.File(ctx.applicationInfo.dataDir, "shared_prefs")
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".xml") } ?: return emptyList()
        return files.map { it.name.removeSuffix(".xml") }
    }

    private const val TEN_YEARS_MS = 10L * 365L * 24L * 60L * 60L * 1000L
}
