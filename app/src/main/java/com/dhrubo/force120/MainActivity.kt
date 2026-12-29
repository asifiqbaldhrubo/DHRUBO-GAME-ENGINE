package com.dhrubo.force120

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhrubo.force120.engine.Rate
import com.dhrubo.force120.engine.Shell
import com.dhrubo.force120.glass.*
import com.dhrubo.force120.theme.MaterialGlassTheme
import com.dhrubo.force120.update.Release
import com.dhrubo.force120.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    /** Bumped whenever permissions or connections may have changed. */
    private var version by mutableIntStateOf(0)
    private val arrived = Shizuku.OnBinderReceivedListener { runOnUiThread { version++ } }
    private val died = Shizuku.OnBinderDeadListener { runOnUiThread { version++ } }
    private val answered = Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { version++ } }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        Shizuku.addBinderReceivedListenerSticky(arrived)
        Shizuku.addBinderDeadListener(died)
        Shizuku.addRequestPermissionResultListener(answered)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
        setContent {
            // Surface gives plain text its light colour on the dark background.
            MaterialGlassTheme(dark = true) { Surface(color = MaterialTheme.colorScheme.background) { Home(version) } }
        }
    }

    override fun onResume() {
        super.onResume()
        RateService.sync(this)
        version++
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(arrived)
        Shizuku.removeBinderDeadListener(died)
        Shizuku.removeRequestPermissionResultListener(answered)
        super.onDestroy()
    }
}

private val rates = listOf(120, 90, 60)

@Composable
private fun Home(version: Int) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val backdrop = rememberGlassBackdrop()
    val background = MaterialTheme.colorScheme.background

    var changed by remember { mutableIntStateOf(0) }
    val state = version + changed
    val locked = remember(state) { Rate.locked(app) }
    val hud = remember(state) { Rate.hud(app) }
    val boost = remember(state) { Rate.boosted(app) }
    val shizuku = remember(state) { Shell.ready() }
    val overlay = remember(state) { Settings.canDrawOverlays(app) }
    var choice by remember { mutableIntStateOf(rates.indexOf(locked).coerceAtLeast(0)) }
    var busy by remember { mutableStateOf(false) }
    var live by remember { mutableIntStateOf(Rate.display(app).refreshRate.roundToInt()) }
    var checks by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) { live = Rate.display(app).refreshRate.roundToInt(); delay(500) }
    }

    fun say(text: String) = Toast.makeText(app, text, Toast.LENGTH_LONG).show()
    fun askOverlay() {
        say("Allow 'Display over other apps' for Force 120Hz")
        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${app.packageName}")))
    }
    fun work(block: () -> String?) {
        busy = true
        scope.launch {
            val message = withContext(Dispatchers.IO) { block() }
            busy = false
            changed++
            RateService.sync(app)
            message?.let(::say)
        }
    }

    fun turnOn(hz: Int) = work {
        val got = Rate.lock(app, hz)
        when {
            got == 0 -> "Asked for $hz Hz. Connect Shizuku to force it."
            Math.abs(got - hz) <= 1 -> "On at $hz Hz. Restart your game to apply it there."
            else -> "Your phone stayed at $got Hz. Tap Copy phone report and send it to me."
        }
    }
    fun turnOff() = work {
        val restored = Rate.unlock(app)
        if (Rate.boosted(app)) Rate.boost(app, false)
        Rate.prefs(app).edit().putBoolean("hud", false).commit()
        if (restored) "Off. Your old settings are back."
        else "Connect Shizuku, then turn on and off once to restore settings."
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize()
                .glassBackdrop(backdrop, background)
                .drawBehind {
                    fun light(color: Color, x: Float, y: Float) = drawRect(
                        Brush.radialGradient(listOf(color, Color.Transparent), Offset(size.width * x, size.height * y), size.width))
                    light(Color(0x553D7BFF), 0.1f, 0.15f)
                    light(Color(0x3326D9C7), 1f, 0.85f)
                }
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(top = 24.dp, bottom = 220.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("FORCE 120HZ", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
            Spacer(Modifier.height(32.dp))
            Text("$live", fontSize = 104.sp, fontWeight = FontWeight.Bold)
            Text(
                if (locked > 0) "Hz now · ON at $locked Hz" else "Hz now · OFF",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(32.dp))
            Panel {
                Option("FPS overlay", if (shizuku) "Game FPS and refresh rate on top" else "Refresh rate on top. Game FPS needs Shizuku", hud, !busy) { on ->
                    if (on && !overlay) askOverlay() else {
                        Rate.prefs(app).edit().putBoolean("hud", on).commit()
                        changed++
                        RateService.sync(app)
                    }
                }
                HorizontalDivider()
                Option("Game boost", "Performance mode for games, clears background apps, faster animations", boost, !busy) { on ->
                    if (!shizuku) say("Game boost needs Shizuku. Tap Connect Shizuku below.")
                    else work {
                        val n = Rate.boost(app, on)
                        if (on) "Boost on. $n games set to performance mode." else "Boost off"
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Panel {
                Column(Modifier.padding(16.dp)) {
                    Text(if (shizuku) "Shizuku connected" else "For a stronger lock, connect Shizuku", fontWeight = FontWeight.SemiBold)
                    Text(
                        if (shizuku) "The lock writes your phone's refresh-rate settings."
                        else "Without it the app can only ask for a rate, and some phones ignore that.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!shizuku) TextButton(onClick = { say(connect(context)) }) { Text("Connect Shizuku") }
                }
            }
            TextButton(enabled = !busy, onClick = {
                work {
                    val text = Rate.report(app)
                    app.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Force 120Hz", text))
                    "Phone report copied"
                }
            }) { Text("Copy phone report") }
            TextButton(onClick = { checks++ }) { Text("Version ${BuildConfig.VERSION_NAME} · Check for update") }
        }

        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LiquidSwitcher(rates.size, choice, { i ->
                // While on, picking a rate applies it at once.
                if (!busy) {
                    choice = i
                    if (locked > 0 && locked != rates[i]) turnOn(rates[i])
                }
            }, backdrop, Modifier.fillMaxWidth()) { i, selected ->
                Text(
                    "${rates[i]} Hz", fontWeight = FontWeight.Bold,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                )
            }
            val on = locked > 0
            GlassButton(
                backdrop,
                onClick = {
                    if (busy) return@GlassButton
                    if (on) turnOff()
                    else if (!overlay && !shizuku) askOverlay()
                    else turnOn(rates[choice])
                },
                modifier = Modifier.fillMaxWidth(),
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(if (on) "Turn off" else "Turn on ${rates[choice]} Hz", fontWeight = FontWeight.Bold)
                }
            }
        }
        UpdatePrompt(checks)
    }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Column(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.72f), shape)
            .border(1.dp, Color.White.copy(alpha = 0.12f), shape),
        content = content,
    )
}

@Composable
private fun Option(title: String, detail: String, on: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled, Role.Switch, onValueChange = change).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, null, enabled = enabled)
    }
}

/** Takes the next step towards a Shizuku connection and returns a hint. */
private fun connect(context: android.content.Context): String = runCatching {
    if (!Shizuku.pingBinder()) {
        val app = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        context.startActivity(app ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
        "Start Shizuku with Wireless debugging, then come back"
    } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
        Shizuku.requestPermission(1)
        "Allow the request from Shizuku"
    } else "Shizuku is connected"
}.getOrDefault("Open Shizuku and allow this app there")

/** Offers a newer GitHub release each time the app comes forward. */
@Composable
private fun UpdatePrompt(request: Int) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<Release?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(request) {
        val found = withContext(Dispatchers.IO) { runCatching { Updater.check() } }
        release = found.getOrNull()
        if (request > 0 && release == null) Toast.makeText(
            app, if (found.isFailure) "Couldn't reach GitHub" else "You have the latest version", Toast.LENGTH_SHORT).show()
    }
    val r = release ?: return
    AlertDialog(
        onDismissRequest = { if (progress == null) release = null },
        title = { Text("Update ${r.version} is ready") },
        text = {
            Column {
                Text(r.notes.ifBlank { "A new version is available." })
                progress?.let { LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth().padding(top = 12.dp)) }
            }
        },
        confirmButton = {
            Button(enabled = progress == null, onClick = {
                if (!Updater.allowed(app)) {
                    Toast.makeText(app, "Allow installs, come back and tap Update again", Toast.LENGTH_LONG).show()
                    Updater.askPermission(app)
                } else {
                    progress = 0f
                    scope.launch {
                        val done = withContext(Dispatchers.IO) {
                            runCatching { Updater.install(app, Updater.download(app, r) { progress = it }) }
                        }
                        progress = null
                        if (done.isFailure) Toast.makeText(app, "Update failed. Try again.", Toast.LENGTH_LONG).show()
                    }
                }
            }) { Text("Update") }
        },
        dismissButton = { TextButton(enabled = progress == null, onClick = { release = null }) { Text("Later") } },
    )
}
