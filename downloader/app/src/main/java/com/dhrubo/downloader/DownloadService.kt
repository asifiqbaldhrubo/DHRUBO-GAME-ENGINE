package com.dhrubo.downloader

import android.app.*
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** What the screen shows. */
object Job {
    var busy by mutableStateOf(false)
    var progress by mutableStateOf(0f)
    var status by mutableStateOf("")
    var saved by mutableStateOf<Uri?>(null)
    var mime by mutableStateOf("*/*")
    var finding by mutableStateOf(false)
    /** The engine's own words when a link could not be read. */
    var error by mutableStateOf("")
    var found by mutableStateOf<List<Media>>(emptyList())
    /** What the service is to download next. */
    @Volatile var queue: List<Choice> = emptyList()
}

object Engine {
    private var ready = false

    /** Blocking. Unpacks the engine once, then fetches its newest version at most once a day. */
    @Synchronized
    fun prepare(c: Context) {
        if (!ready) {
            // The engine is copied out only when missing, so clear the old copy after an app update.
            val installed = c.getSharedPreferences("engine", Context.MODE_PRIVATE)
            if (installed.getInt("app", 0) != BuildConfig.VERSION_CODE) {
                File(c.noBackupFilesDir, "youtubedl-android/yt-dlp").deleteRecursively()
                c.getSharedPreferences("youtubedl-android", Context.MODE_PRIVATE).edit().clear().apply()
                installed.edit().putInt("app", BuildConfig.VERSION_CODE).apply()
            }
            YoutubeDL.getInstance().init(c)
            FFmpeg.getInstance().init(c)
            ready = true
        }
        val prefs = c.getSharedPreferences("engine", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("nightly", 0) > 86_400_000L) update(c)
    }

    /** Sites change often, so take the engine's newest nightly build. */
    fun update(c: Context) {
        runCatching { YoutubeDL.getInstance().updateYoutubeDL(c, YoutubeDL.UpdateChannel.NIGHTLY) }
            .onSuccess { c.getSharedPreferences("engine", Context.MODE_PRIVATE).edit().putLong("nightly", System.currentTimeMillis()).apply() }
            .onFailure { Log.w("Downloader", "Engine update failed", it) }
    }

    /** A request that keeps what the engine works out, so the next one is much quicker. */
    fun request(c: Context, links: List<String>) = YoutubeDLRequest(links).apply {
        addOption("--cache-dir", File(c.cacheDir, "engine").absolutePath)
        addOption("--socket-timeout", "20")
        addOption("--no-playlist")
    }
}

internal const val AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"
/** Says plainly what this is, so sites answer with the page they give to link previews. */
internal const val PREVIEW_AGENT = "Downloader/1.0 (link preview)"
internal val TYPES = mapOf(
    "mp4" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm", "mov" to "video/quicktime",
    "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp", "gif" to "image/gif",
    "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "opus" to "audio/ogg",
)

internal fun open(link: String, agent: String = AGENT) = (URL(link).openConnection() as HttpURLConnection).apply {
    connectTimeout = 15_000
    readTimeout = 30_000
    setRequestProperty("User-Agent", agent)
}

/** A page's final address and its text. */
internal fun read(link: String): Pair<String, String> {
    val c = open(link, PREVIEW_AGENT)
    try {
        val text = c.inputStream.bufferedReader().use { r ->
            val buffer = CharArray(1_000_000)
            var length = 0
            while (length < buffer.size) {
                val n = r.read(buffer, length, buffer.size - length)
                if (n < 0) break
                length += n
            }
            String(buffer, 0, length)
        }
        return c.url.toString() to text
    } finally {
        c.disconnect()
    }
}

internal fun fetch(link: String, dir: File, fallback: String): File? {
    val c = open(link)
    try {
        val type = c.contentType.orEmpty().substringBefore(';')
        if (type.startsWith("text/html")) return null
        val ext = TYPES.entries.firstOrNull { it.value == type }?.key ?: fallback
        val file = File(dir, "download-${System.nanoTime()}.$ext")
        val total = c.contentLengthLong
        c.inputStream.use { input ->
            file.outputStream().use { out ->
                val buffer = ByteArray(128 * 1024)
                var done = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    done += n
                    if (total > 0) { Job.progress = done.toFloat() / total; Job.status = "Downloading ${(Job.progress * 100).toInt()}%" }
                }
                check(total <= 0 || done == total) { "Cut off" }
            }
        }
        return file
    } finally {
        c.disconnect()
    }
}

class DownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(
            1,
            Notification.Builder(this, "dl").setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Downloading").setContentIntent(open).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        val choices = Job.queue
        Job.queue = emptyList()
        if (choices.isNotEmpty()) thread { run(choices); stopSelf() } else stopSelf()
        return START_NOT_STICKY
    }

    private fun run(choices: List<Choice>) {
        val dir = File(cacheDir, "job")
        var saved = 0
        try {
            for ((index, choice) in choices.withIndex()) {
                dir.deleteRecursively()
                dir.mkdirs()
                Job.progress = 0f
                Job.status = if (choices.size > 1) "Saving ${index + 1} of ${choices.size}" else "Getting ready"
                runCatching { get(choice, dir).forEach { publish(it); saved++ } }
                    .onFailure { Log.w("Downloader", "Failed", it) }
            }
            Job.status = when {
                saved == 0 -> "Couldn't download it. Check your connection and try again."
                saved < choices.size -> "Saved $saved of ${choices.size} files. Try the others again."
                saved == 1 -> "Saved to your gallery"
                else -> "Saved $saved files to your gallery"
            }
        } finally {
            dir.deleteRecursively()
            Job.busy = false
        }
    }

    private fun get(choice: Choice, dir: File): List<File> {
        val cached = choice.file
        if (cached != null) {
            val file = File(dir, "download-${System.nanoTime()}.${if (choice.maxSide > 0) "jpg" else cached.extension}")
            if (choice.maxSide == 0) cached.copyTo(file) else {
                val full = BitmapFactory.decodeFile(cached.path)
                val scale = choice.maxSide.toFloat() / maxOf(full.width, full.height)
                val small = Bitmap.createScaledBitmap(full, (full.width * scale).roundToInt(), (full.height * scale).roundToInt(), true)
                file.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            }
            return listOf(file)
        }
        choice.url?.let { return listOfNotNull(fetch(it, dir, choice.ext)) }
        Engine.prepare(applicationContext)
        // Reusing what was read while looking skips reading the link a second time.
        fun load(info: File?) = Engine.request(applicationContext, if (info == null) listOf(choice.link) else emptyList()).apply {
            if (info != null) addOption("--load-info-json", info.absolutePath)
            addOption("-f", choice.format!!)
            addOption("--merge-output-format", "mp4/mkv")
            addOption("--concurrent-fragments", "8")
            addOption("--playlist-items", if (choice.entry > 0) "${choice.entry}" else "1")
            addOption("--no-mtime")
            addOption("-o", "${dir.absolutePath}/%(title).60B-%(id).20B.%(ext)s")
        }
        fun execute(info: File?) {
            YoutubeDL.getInstance().execute(load(info), "job") { percent, _, _ ->
                if (percent >= 0) { Job.progress = percent / 100f; Job.status = "Downloading ${percent.toInt()}%" }
            }
        }
        val info = choice.info?.takeIf { it.exists() }
        // The saved addresses expire after a while; then read the link again.
        if (info == null || runCatching { execute(info) }.isFailure) execute(null)
        return dir.listFiles().orEmpty().filter { it.extension.lowercase() in TYPES }
    }

    private fun publish(file: File) {
        val mime = TYPES[file.extension.lowercase()] ?: "application/octet-stream"
        val (collection, folder) = when {
            mime.startsWith("video") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
            mime.startsWith("image") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
            else -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MUSIC
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/Downloader")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(collection, values) ?: error("No room to save")
        contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out, 256 * 1024) } }
        contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        Job.saved = uri
        Job.mime = mime
    }
}
