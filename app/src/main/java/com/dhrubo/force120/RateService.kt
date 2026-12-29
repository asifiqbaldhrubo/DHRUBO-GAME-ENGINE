package com.dhrubo.force120

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.*
import android.widget.TextView
import com.dhrubo.force120.engine.Rate
import com.dhrubo.force120.engine.Shell
import kotlin.math.roundToInt

/** Holds the screen at the chosen rate with a 1 px window, and draws the FPS / Hz pill. */
class RateService : Service() {
    private lateinit var windows: WindowManager
    private var pin: View? = null
    private var hud: TextView? = null
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var fps = 0
    @Volatile private var sampling = false

    private val tick = object : Runnable {
        override fun run() {
            val view = hud ?: return
            val hz = Rate.display(this@RateService).refreshRate.roundToInt()
            view.text = "${if (fps > 0) fps else "--"} FPS\n$hz Hz"
            if (Shell.ready() && !sampling) {
                sampling = true
                Shell.BG.execute { try { fps = gameFps() } finally { sampling = false } }
            }
            ui.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windows = getSystemService(WindowManager::class.java)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("run", "Lock and overlay", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val hz = Rate.locked(this)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, "run")
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (hz > 0) "Holding $hz Hz" else "FPS overlay on")
            .setContentText("Tap to change")
            .setContentIntent(open)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, note)
        if (!Settings.canDrawOverlays(this) || (hz == 0 && !Rate.hud(this))) {
            stopSelf()
            return START_NOT_STICKY
        }
        showPin(hz)
        showHud(Rate.hud(this))
        return START_STICKY
    }

    private fun params(w: Int, h: Int, extra: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or extra, PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun showPin(hz: Int) {
        pin?.let { windows.removeView(it) }
        pin = null
        if (hz == 0) return
        val p = params(1, 1, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        p.preferredRefreshRate = hz.toFloat()
        Rate.mode(this, hz)?.let { p.preferredDisplayModeId = it.modeId }
        pin = View(this).also { windows.addView(it, p) }
    }

    private fun showHud(on: Boolean) {
        ui.removeCallbacks(tick)
        if (!on) {
            hud?.let { windows.removeView(it) }
            hud = null
            return
        }
        if (hud == null) {
            val d = resources.displayMetrics.density
            val view = TextView(this).apply {
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 13f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding((14 * d).toInt(), (7 * d).toInt(), (14 * d).toInt(), (7 * d).toInt())
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0xB3384258.toInt(), 0xB3101420.toInt()),
                ).apply { cornerRadius = 18 * d; setStroke(d.toInt().coerceAtLeast(1), 0x66FFFFFF) }
            }
            val p = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, 0)
            p.x = (16 * d).toInt()
            p.y = (48 * d).toInt()
            var fromX = 0f
            var fromY = 0f
            view.setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_DOWN) { fromX = e.rawX - p.x; fromY = e.rawY - p.y }
                if (e.action == MotionEvent.ACTION_MOVE) {
                    p.x = (e.rawX - fromX).toInt()
                    p.y = (e.rawY - fromY).toInt()
                    windows.updateViewLayout(view, p)
                }
                true
            }
            windows.addView(view, p)
            hud = view
        }
        ui.post(tick)
    }

    /** Frames the app in front presented in the last second, read with shell permission. */
    private fun gameFps(): Int {
        val top = Shell.run("dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'")
        val pkg = Regex(" u\\d+ ([A-Za-z0-9._]+)/").find(top)?.groupValues?.get(1) ?: return 0
        val out = Shell.run(
            "L=$(dumpsys SurfaceFlinger --list | grep -F '$pkg' | grep -F BLAST | sort -r | grep -m1 -F SurfaceView" +
                " || dumpsys SurfaceFlinger --list | grep -F '$pkg' | grep -m1 -F BLAST);" +
                " L=$(echo \"\$L\" | sed 's/^RequestedLayerState{//; s/ parentId=.*//');" +
                " dumpsys SurfaceFlinger --latency \"\$L\""
        )
        val times = out.lines().drop(1).mapNotNull { it.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull() }
            .filter { it > 0 && it < Long.MAX_VALUE }
        val newest = times.maxOrNull() ?: return 0
        // A layer that stopped drawing keeps old frames; show nothing for it.
        if (System.nanoTime() - newest > 2_000_000_000L) return 0
        return times.count { newest - it < 1_000_000_000L }
    }

    override fun onDestroy() {
        showHud(false)
        showPin(0)
    }

    companion object {
        /** Starts, refreshes or stops the service to match the saved choices. */
        fun sync(c: Context) {
            val wanted = Settings.canDrawOverlays(c) && (Rate.locked(c) > 0 || Rate.hud(c))
            val intent = Intent(c, RateService::class.java)
            if (wanted) c.startForegroundService(intent) else c.stopService(intent)
        }
    }
}
