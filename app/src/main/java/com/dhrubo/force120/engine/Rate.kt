package com.dhrubo.force120.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import kotlin.math.roundToInt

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

    private fun now(c: Context) = display(c).refreshRate.roundToInt()

    /** Gives the screen a moment to change, then says whether it is at [hz]. */
    private fun reached(c: Context, hz: Int): Boolean {
        repeat(6) {
            if (Math.abs(now(c) - hz) <= 1) return true
            Thread.sleep(150)
        }
        return false
    }

    /** Blocking. Returns the rate the screen is at afterwards, or 0 without Shizuku. */
    fun lock(c: Context, hz: Int): Int {
        prefs(c).edit().putInt("locked", hz).commit()
        if (!Shell.ready()) return 0
        release()
        put(c, "rate", "system", "min_refresh_rate", "$hz.0")
        put(c, "rate", "system", "peak_refresh_rate", "$hz.0")
        // Phone makers keep their own key too. Only touch one the phone already has.
        fun own(ns: String, key: String, value: String) {
            if (read(ns, key).matches(Regex("[0-9]+"))) put(c, "rate", ns, key, value)
        }
        own("global", "vivo_screen_refresh_rate_mode", "$hz")
        own("secure", "miui_refresh_rate", "$hz")
        own("system", "user_refresh_rate", "$hz")
        own("secure", "refresh_rate_mode", if (hz == 60) "0" else "2")
        gameRate(c, hz)
        if (!reached(c, hz)) force(c, hz)
        return now(c)
    }

    /** For phones that ignore their settings: ask Android's display services directly. */
    private fun force(c: Context, hz: Int) {
        val target = mode(c, hz) ?: return
        Shell.run("cmd display set-user-preferred-display-mode ${target.physicalWidth} ${target.physicalHeight} ${target.refreshRate}")
        if (reached(c, hz)) return
        // SurfaceFlinger numbers the modes its own way, so try the likely one first and check the screen.
        val count = display(c).supportedModes.size
        for (index in (listOf(target.modeId - 1) + (0 until count)).distinct()) {
            Shell.run("service call SurfaceFlinger 1035 i32 $index")
            if (reached(c, hz)) return
        }
        Shell.run("service call SurfaceFlinger 1035 i32 -1")
    }

    private fun release() {
        Shell.run("service call SurfaceFlinger 1035 i32 -1")
        Shell.run("cmd display clear-user-preferred-display-mode")
    }

    private const val CAP = "debug.graphics.game_default_frame_rate.disabled"

    /** Lifts Android's 60 FPS default for games and asks each game to run at [hz]. */
    private fun gameRate(c: Context, hz: Int) {
        if (!prefs(c).contains("cap")) prefs(c).edit().putString("cap", Shell.run("getprop $CAP")).commit()
        Shell.run("setprop $CAP true")
        // vivo's own target for games. Only touched when the phone already has it, and restored on unlock.
        if (read("system", "gamewatch_game_target_fps").matches(Regex("-?[0-9]+"))) {
            put(c, "rate", "system", "gamewatch_game_target_fps", "$hz")
        }
        val log = games(c).joinToString("\n") {
            // Not every game has a performance mode. Every game takes an FPS value in custom mode.
            val set = Shell.run("cmd game set --fps $hz $it 2>&1")
            val mode = Shell.run("cmd game mode custom $it 2>&1")
            "$it: $set | $mode"
        }
        prefs(c).edit().putString("gamelog", log).commit()
    }

    private fun resetGameRate(c: Context) {
        val old = prefs(c).getString("cap", null) ?: return
        Shell.run("setprop $CAP ${if (old == "true") "true" else "false"}")
        games(c).forEach {
            Shell.run("cmd game reset $it")
            Shell.run("cmd game mode ${if (boosted(c)) "performance" else "standard"} $it")
        }
        prefs(c).edit().remove("cap").commit()
    }

    /** Blocking. False when settings still need Shizuku to be put back. */
    fun unlock(c: Context): Boolean {
        prefs(c).edit().putInt("locked", 0).commit()
        val changed = prefs(c).all.keys.any { it == "cap" || it.startsWith("rate|") }
        if (!Shell.ready()) return !changed
        release()
        restore(c, "rate")
        resetGameRate(c)
        return true
    }

    /** Blocking. The one button: 120 Hz, game FPS limit lifted, boost and overlay. */
    fun turnOn(c: Context): Int {
        prefs(c).edit().putBoolean("hud", true).commit()
        boost(c, true)
        return lock(c, 120)
    }

    /** Blocking. False when settings still need Shizuku to be put back. */
    fun turnOff(c: Context): Boolean {
        if (boosted(c)) boost(c, false)
        prefs(c).edit().putBoolean("hud", false).commit()
        return unlock(c)
    }

    /** Blocking. What this phone says about its screen, for fixing a lock that does not hold. */
    fun report(c: Context): String = buildString {
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        appendLine("Now ${now(c)} Hz, lock ${locked(c)}, Shizuku ${Shell.ready()}")
        appendLine("Modes: " + display(c).supportedModes.joinToString { "${it.modeId}:${it.physicalWidth}@${it.refreshRate.roundToInt()}" })
        for (ns in listOf("system", "global", "secure")) {
            appendLine("[$ns]")
            appendLine(Shell.run("settings list $ns | grep -i -E 'refresh|fps|frame|game'"))
        }
        appendLine("Cap lifted: " + Shell.run("getprop $CAP"))
        appendLine("Last turn on:")
        appendLine(prefs(c).getString("gamelog", "never"))
        games(c).forEach {
            appendLine("[$it]")
            appendLine(Shell.run("cmd game list-modes $it"))
            appendLine(Shell.run("cmd game list-configs $it"))
        }
    }

    private fun games(c: Context) = c.packageManager.getInstalledApplications(0).filter {
        @Suppress("DEPRECATION")
        val flagged = it.flags and ApplicationInfo.FLAG_IS_GAME != 0
        it.category == ApplicationInfo.CATEGORY_GAME || flagged || it.packageName in FREE_FIRE
    }.map { it.packageName }

    private val FREE_FIRE = listOf("com.dts.freefireth", "com.dts.freefiremax")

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
