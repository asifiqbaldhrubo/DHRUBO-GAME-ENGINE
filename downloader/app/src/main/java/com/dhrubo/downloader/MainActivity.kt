package com.dhrubo.downloader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhrubo.downloader.glass.*
import com.dhrubo.downloader.theme.MaterialGlassTheme
import com.dhrubo.downloader.update.Release
import com.dhrubo.downloader.update.Updater
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private var link by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
        // Unpack the engine now so the first download starts quickly.
        thread { runCatching { Engine.prepare(applicationContext) } }
        setContent {
            MaterialGlassTheme(dark = true) {
                Surface(color = Color(0xFF05070D), contentColor = Color.White) { Home(link, { link = it }, ::start) }
            }
        }
        if (savedInstanceState == null) shared(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared(intent)
    }

    /** A link shared from another app starts downloading at once. */
    private fun shared(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        link = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        start()
    }

    /** Looks up what the link holds, then shows a button for each choice. */
    private fun start() {
        val found = Regex("https?://\\S+").find(link)?.value
        if (found == null) {
            Toast.makeText(this, "Paste a link first", Toast.LENGTH_SHORT).show()
            return
        }
        if (Job.busy || Job.finding) {
            Toast.makeText(this, "Wait for this one to finish", Toast.LENGTH_SHORT).show()
            return
        }
        Job.finding = true
        Job.found = emptyList()
        Job.error = ""
        Job.saved = null
        Job.status = "Looking for video and photos"
        val app = applicationContext
        thread {
            val media = runCatching { Finder.find(app, found) }.getOrDefault(emptyList())
            Job.found = media
            // The engine's last error line, without its internal tags.
            val reason = Job.error.lineSequence().lastOrNull { it.startsWith("ERROR") }.orEmpty()
                .replace(Regex("^ERROR:\\s*(\\[[^\\]]+\\]\\s*)?([\\w-]+:\\s*)?"), "").substringBefore(". ").take(160)
            Job.status = when {
                media.isNotEmpty() -> ""
                reason.isNotEmpty() -> "Couldn't read it: $reason"
                else -> "Couldn't find anything. Check the link is public and try again."
            }
            Job.finding = false
        }
    }
}

private fun save(context: Context, choices: List<Choice>) {
    if (Job.busy) {
        Toast.makeText(context, "Wait for this download to finish", Toast.LENGTH_SHORT).show()
        return
    }
    Job.busy = true
    Job.saved = null
    Job.progress = 0f
    Job.status = "Getting ready"
    Job.queue = choices
    context.startForegroundService(Intent(context, DownloadService::class.java))
}

@Composable
private fun Home(link: String, change: (String) -> Unit, start: () -> Unit) {
    val context = LocalContext.current
    val backdrop = rememberGlassBackdrop()
    val keyboard = LocalFocusManager.current
    var checks by remember { mutableIntStateOf(0) }
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Job.finding) {
        seconds = 0
        while (Job.finding) { delay(1000); seconds++ }
    }
    val shape = RoundedCornerShape(26.dp)

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().glassBackdrop(backdrop, Color(0xFF05070D)).drawBehind {
                fun light(color: Color, x: Float, y: Float) {
                    val at = Offset(size.width * x, size.height * y)
                    drawCircle(Brush.radialGradient(listOf(color, Color.Transparent), at, size.width), size.width, at)
                }
                light(Color(0x775B4BFF), 0f, 0.1f)
                light(Color(0x5546E6FF), 1f, 0.45f)
                light(Color(0x44FF5CA8), 0.2f, 0.95f)
            }
        )
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(48.dp))
            Text("Downloader", fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
            Text("Video and photo, best quality", color = Color.White.copy(alpha = 0.65f))
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                link, change, Modifier.fillMaxWidth(), shape = shape, singleLine = true,
                placeholder = { Text("Paste a link") },
                trailingIcon = {
                    TextButton(onClick = {
                        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                        change(clip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty())
                    }) { Text("Paste") }
                },
            )
            GlassButton(
                backdrop, { keyboard.clearFocus(); start() }, Modifier.fillMaxWidth(),
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(if (Job.finding) "Looking" else "Get video and photos", fontWeight = FontWeight.Bold)
                }
            }
            if (Job.status.isNotEmpty()) Column(
                Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.07f), shape)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), shape).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(Job.status, fontWeight = FontWeight.SemiBold)
                if (Job.finding && seconds >= 3) {
                    Text("$seconds s. Some videos take up to a minute the first time.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { YoutubeDL.getInstance().destroyProcessById("find") }) { Text("Stop") }
                }
                if (!Job.finding && Job.error.isNotEmpty() && Job.found.isEmpty()) TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Error", Job.error))
                }) { Text("Copy error details") }
                if (Job.busy || Job.finding) {
                    if (Job.progress > 0f) LinearProgressIndicator(progress = { Job.progress }, Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Job.saved?.takeIf { !Job.busy }?.let { uri ->
                    Button(onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, Job.mime)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }
                    }) { Text("Open") }
                }
            }
            if (Job.found.size > 1) Button(onClick = { save(context, Job.found.map { it.choices.first() }) }, Modifier.fillMaxWidth()) {
                Text("Download all ${Job.found.size}")
            }
            Job.found.forEach { media ->
                Column(
                    Modifier.fillMaxWidth().background(Color.White.copy(alpha = 0.07f), shape)
                        .border(1.dp, Color.White.copy(alpha = 0.14f), shape).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(media.title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    media.thumb?.let {
                        Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(16.dp)), contentScale = ContentScale.Fit)
                    }
                    media.choices.forEach { choice ->
                        OutlinedButton(onClick = { save(context, listOf(choice)) }, Modifier.fillMaxWidth()) { Text(choice.label) }
                    }
                }
            }
            Text(
                "Or tap Share in any app and choose Downloader.\nPublic links only. Save only what you have the right to.",
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.55f),
            )
            TextButton(onClick = { checks++ }) { Text("Version ${BuildConfig.VERSION_NAME} · Check for update") }
        }
        UpdatePrompt(checks)
    }
}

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
