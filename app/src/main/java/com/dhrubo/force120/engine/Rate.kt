package com.dhrubo.force120.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.hardware.display.DisplayManager
import android.view.Display

/** Refresh-rate lock and game boost. Every setting changed is saved first and put back on unlock. */
object Rate {
    fun prefs(c: Context) = c.getSharedPreferences("force", Context.MODE_PRIVATE)
    fun locked(c: Context) = prefs(c).getInt("locked", 0)
    fun hud(c: Context) = prefs(c).getBoolean("hud", false)
    fun boosted(c: Context) = prefs(c).getBoolean("boost", false)

    fun display(c: Context): Display =
        c.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

    /** The screen mode for [hz] at the current resolution, or null if Android does not list one. */
    fun mode(c: Context, hz: Int): Display.Mode? {
        val d = display(c)
        val now = d.mode
        return d.supportedModes.firstOrNull {
            it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight &&
                Math.abs(it.refreshRate - hz) < 1.5f
        }
    }

    private fun read(ns: String, key: String) = Shell.run("settings get $ns $key")

    /** Writes a setting, remembering what was there before the first change. */
    private fun put(c: Context, tag: String, ns: String, key: String, value: String) {
        val saved = "$tag|$ns|$key"
        if (!prefs(c).contains(saved)) prefs(c).edit().putString(saved, read(ns, key)).commit()
        Shell.run("settings put $ns $key $value")
    }

    private fun restore(c: Context, tag: String) {
        val p = prefs(c)
        p.all.keys.filter { it.startsWith("$tag|") }.forEach { saved ->
            val (_, ns, key) = saved.split("|")
            val old = p.getString(saved, "") ?: ""
            if (old == "null") Shell.run("settings delete $ns $key")
            else if (old.matches(Regex("[0-9A-Za-z._-]+"))) Shell.run("settings put $ns $key $old")
            p.edit().remove(saved).commit()
        }
    }

    /** Blocking. Returns true when the system setting was written through Shizuku. */
    fun lock(c: Context, hz: Int): Boolean {
        prefs(c).edit().putInt("locked", hz).commit()
        if (!Shell.ready()) return false
        put(c, "rate", "system", "peak_refresh_rate", "$hz.0")
        put(c, "rate", "system", "min_refresh_rate", "$hz.0")
        // Phone makers keep their own key too. Only touch one the phone already has.
        fun own(ns: String, key: String, value: String) {
            if (read(ns, key).matches(Regex("[0-9]+"))) put(c, "rate", ns, key, value)
        }
        own("global", "vivo_screen_refresh_rate_mode", "$hz")
        own("secure", "miui_refresh_rate", "$hz")
        own("system", "user_refresh_rate", "$hz")
        own("secure", "refresh_rate_mode", if (hz == 60) "0" else "2")
        return read("system", "peak_refresh_rate").startsWith("$hz")
    }

    /** Blocking. False when settings still need Shizuku to be put back. */
    fun unlock(c: Context): Boolean {
        prefs(c).edit().putInt("locked", 0).commit()
        val changed = prefs(c).all.keys.any { it.startsWith("rate|") }
        if (!Shell.ready()) return !changed
        restore(c, "rate")
        return true
    }

    private fun games(c: Context) = c.packageManager.getInstalledApplications(0).filter {
        @Suppress("DEPRECATION")
        val flagged = it.flags and ApplicationInfo.FLAG_IS_GAME != 0
        it.category == ApplicationInfo.CATEGORY_GAME || flagged
    }.map { it.packageName }

    /** Blocking. Returns the number of games set to performance mode. */
    fun boost(c: Context, on: Boolean): Int {
        if (!Shell.ready()) return 0
        val games = games(c)
        if (on) {
            for (key in listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")) {
                put(c, "boost", "global", key, "0.5")
            }
            Shell.run("am kill-all")
        } else restore(c, "boost")
        val mode = if (on) "performance" else "standard"
        games.forEach { Shell.run("cmd game mode $mode $it") }
        prefs(c).edit().putBoolean("boost", on).commit()
        return games.size
    }
}
