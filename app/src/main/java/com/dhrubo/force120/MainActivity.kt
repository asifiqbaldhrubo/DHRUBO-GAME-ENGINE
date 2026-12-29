package com.dhrubo.force120

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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

private val Lime = Color(0xFFB8FF5C)
private val Cyan = Color(0xFF46E6FF)
private val Ink = Color(0xFF05070D)

@Composable
private fun Home(version: Int) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val backdrop = rememberGlassBackdrop()

    var changed by remember { mutableIntStateOf(0) }
    val state = version + changed
    val on = remember(state) { Rate.locked(app) == 120 }
    val shizuku = remember(state) { Shell.ready() }
    var busy by remember { mutableStateOf(false) }
    var live by remember { mutableIntStateOf(Rate.display(app).refreshRate.roundToInt()) }
    var checks by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) { live = Rate.display(app).refreshRate.roundToInt(); delay(500) }
    }
    val accent by animateColorAsState(if (on) Lime else Cyan, label = "accent")

    fun say(text: String) = Toast.makeText(app, text, Toast.LENGTH_LONG).show()
    fun work(block: () -> String) {
        busy = true
        scope.launch {
            val message = withContext(Dispatchers.IO) { block() }
            busy = false
            changed++
            RateService.sync(app)
            say(message)
        }
    }
    fun press() {
        if (busy) return
        if (!on && !Settings.canDrawOverlays(app)) {
            say("Allow 'Display over other apps', then press again")
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${app.packageName}")))
        } else if (on) work {
            if (Rate.turnOff(app)) "Off. Your old settings are back."
            else "Connect Shizuku, then turn on and off once to restore settings."
        } else work {
            val got = Rate.turnOn(app)
            when {
                got == 0 -> "Partly on. Connect Shizuku to unlock game FPS."
                Math.abs(got - 120) <= 1 -> "All on. Close your game fully and open it again."
                else -> "Your screen stayed at $got Hz. Copy the phone report and send it."
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        // The light behind the glass.
        Box(
            Modifier.fillMaxSize().glassBackdrop(backdrop, Ink).drawBehind {
                fun light(color: Color, x: Float, y: Float, r: Float) = drawCircle(
                    Brush.radialGradient(listOf(color, Color.Transparent), Offset(size.width * x, size.height * y), size.width * r),
                    size.width * r, Offset(size.width * x, size.height * y))
                light(accent.copy(alpha = 0.34f), 0.5f, 0.3f, 0.85f)
                light(Color(0x665B4BFF), 0f, 0.05f, 0.8f)
                light(Color(0x4400C2A8), 1f, 0.8f, 0.9f)
            }
        )
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("FORCE 120HZ", fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 6.sp)
            Spacer(Modifier.height(36.dp))
            val glow by animateFloatAsState(if (on) 1f else 0.35f, label = "glow")
            Box(
                Modifier.size(264.dp).drawBehind {
                    val stroke = 3.dp.toPx()
                    drawCircle(Brush.sweepGradient(listOf(Cyan, Lime, Cyan)), size.minDimension / 2 - stroke, alpha = glow, style = Stroke(stroke))
                }.padding(16.dp)
                    .liquidGlass(backdrop, 116.dp, Color.White.copy(alpha = 0.06f))
                    .clip(CircleShape)
                    .clickable(enabled = !busy, role = Role.Button) { press() },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$live", fontSize = 76.sp, fontWeight = FontWeight.ExtraBold)
                    Text("Hz now", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                    if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = accent, strokeWidth = 2.dp)
                    else Text(if (on) "Turn off" else "Turn on", color = accent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(32.dp))
            Panel {
                Feature("120 Hz screen lock", if (!on) "Off" else if (shizuku) "On" else "Asked", on && shizuku)
                Feature("Game FPS limit lifted", if (on && shizuku) "On" else "Off", on && shizuku)
                Feature("Game boost", if (on && shizuku) "On" else "Off", on && shizuku)
                Feature("FPS overlay", if (on) "On" else "Off", on)
            }
            Spacer(Modifier.height(12.dp))
            if (!shizuku) Panel {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
                    Text("Game FPS unlock needs Shizuku", fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { say(connect(context)) }) { Text("Connect Shizuku", color = Cyan) }
                }
            }
            Text(
                "A game can still set its own FPS limit. Pick the highest FPS in its graphics settings.",
                Modifier.padding(vertical = 14.dp), textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.55f),
            )
            TextButton(enabled = !busy, onClick = {
                work {
                    val text = Rate.report(app)
                    app.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Force 120Hz", text))
                    "Phone report copied"
                }
            }) { Text("Copy phone report", color = Cyan) }
            TextButton(onClick = { checks++ }) { Text("Version ${BuildConfig.VERSION_NAME} · Check for update", color = Cyan) }
        }
        UpdatePrompt(checks)
    }
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    Column(
        Modifier.fillMaxWidth()
            .background(Color.White.copy(alpha = 0.06f), shape)
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.05f))), shape)
            .padding(vertical = 6.dp),
        content = content,
    )
}

@Composable
private fun Feature(title: String, status: String, active: Boolean) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(if (active) Lime else Color.White.copy(alpha = 0.25f), CircleShape))
        Text(title, Modifier.weight(1f).padding(horizontal = 12.dp), fontWeight = FontWeight.Medium)
        Text(status, color = if (active) Lime else Color.White.copy(alpha = 0.55f), fontWeight = FontWeight.SemiBold)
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
