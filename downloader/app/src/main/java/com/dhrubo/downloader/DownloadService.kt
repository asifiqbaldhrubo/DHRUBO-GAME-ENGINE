package com.dhrubo.downloader

import android.app.*
import android.content.ContentValues
import android.content.Context
import android.content.Intent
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

/** What the screen shows. */
object Job {
    var busy by mutableStateOf(false)
    var progress by mutableStateOf(0f)
    var status by mutableStateOf("")
    var saved by mutableStateOf<Uri?>(null)
    var mime by mutableStateOf("*/*")
}

object Engine {
    private var ready = false

    /** Blocking. Unpacks the engine once, then fetches its newest version at most once a day. */
    @Synchronized
    fun prepare(c: Context) {
        if (!ready) {
            YoutubeDL.getInstance().init(c)
            FFmpeg.getInstance().init(c)
            ready = true
        }
        val prefs = c.getSharedPreferences("engine", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong("checked", 0) > 86_400_000L) {
            runCatching { YoutubeDL.getInstance().updateYoutubeDL(c, YoutubeDL.UpdateChannel.STABLE) }
                .onSuccess { prefs.edit().putLong("checked", System.currentTimeMillis()).apply() }
                .onFailure { Log.w("Downloader", "Engine update failed", it) }
        }
    }
}

private const val AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"
/** Says plainly what this is, so sites answer with the page they give to link previews. */
private const val PREVIEW_AGENT = "Downloader/1.0 (link preview)"
private val TYPES = mapOf(
    "mp4" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm", "mov" to "video/quicktime",
    "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp", "gif" to "image/gif",
    "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "opus" to "audio/ogg",
)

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
        val link = intent?.getStringExtra("link")
        if (link != null) thread { run(link); stopSelf() } else stopSelf()
        return START_NOT_STICKY
    }

    private fun run(link: String) {
        val dir = File(cacheDir, "job")
        dir.deleteRecursively()
        dir.mkdirs()
        try {
            Job.status = "Getting ready"
            // A link that is already a file needs no engine.
            var files = direct(link, dir)
            if (files.isEmpty()) files = post(link, dir)
            if (files.isEmpty()) files = engine(link, dir).ifEmpty { preview(link, dir) }
            check(files.isNotEmpty()) { "Nothing to download at that link" }
            Job.status = "Saving"
            files.forEach(::publish)
            Job.status = if (files.size == 1) "Saved to your gallery" else "Saved ${files.size} files to your gallery"
        } catch (e: Exception) {
            Log.w("Downloader", "Failed", e)
            Job.status = "Couldn't download it. Check the link is public and try again."
        } finally {
            dir.deleteRecursively()
            Job.busy = false
        }
    }

    private fun engine(link: String, dir: File): List<File> {
        runCatching {
            Engine.prepare(applicationContext)
            val request = YoutubeDLRequest(link).apply {
                // Best picture and best sound, joined on the phone.
                addOption("-f", "bv*+ba/b")
                addOption("--merge-output-format", "mp4/mkv")
                addOption("--concurrent-fragments", "8")
                addOption("--no-playlist")
                addOption("--playlist-items", "1:20")
                addOption("--no-mtime")
                addOption("-o", "${dir.absolutePath}/%(title).60B-%(id).20B.%(ext)s")
            }
            YoutubeDL.getInstance().execute(request, "job") { percent, _, _ ->
                if (percent >= 0) { Job.progress = percent / 100f; Job.status = "Downloading ${percent.toInt()}%" }
            }
        }.onFailure { Log.w("Downloader", "Engine could not read the link", it) }
        return dir.listFiles().orEmpty().filter { it.extension.lowercase() in TYPES }
    }

    private fun open(link: String, agent: String = AGENT) = (URL(link).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", agent)
    }

    /** A page's final address and its text. */
    private fun read(link: String): Pair<String, String> {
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

    /** Posts the engine cannot read: every video and photo on the post's public embed page. */
    private fun post(link: String, dir: File): List<File> = runCatching {
        val host = Uri.parse(link).host.orEmpty().removePrefix("www.")
        if (host != "threads.com" && host != "threads.net") return emptyList()
        val address = read(link).first.substringBefore('?').trimEnd('/').removeSuffix("/embed")
        if (!address.contains("/post/")) return emptyList()
        val page = read("$address/embed").second
        val videos = Regex("<source[^>]*src=\"([^\"]+)\"").findAll(page).map { it.groupValues[1] to "mp4" }
        // Post pictures only: not the profile picture (type -19) or small icons.
        val photos = Regex("<img[^>]*src=\"([^\"]+)\"").findAll(page).map { it.groupValues[1] }
            .filter { Regex("/t51\\.\\d+-15/").containsMatchIn(it) }.map { it to "jpg" }
        val media = (videos + photos).map { it.first.replace("&amp;", "&") to it.second }.distinct().take(20).toList()
        media.mapNotNull { (address, type) -> fetch(address, dir, type) }
    }.getOrElse { Log.w("Downloader", "Could not read the post", it); emptyList() }

    private fun direct(link: String, dir: File): List<File> {
        val ext = Uri.parse(link).lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return if (ext in TYPES) listOfNotNull(runCatching { fetch(link, dir, ext) }.getOrNull()) else emptyList()
    }

    /** For photo posts: the picture or video a public page offers as its preview. */
    private fun preview(link: String, dir: File): List<File> {
        val page = read(link).second
        val tags = Regex("<meta[^>]+>").findAll(page).map { it.value }.toList()
        fun meta(name: String) = tags.firstOrNull { it.contains("\"$name\"") }
            ?.let { Regex("content=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            ?.replace("&amp;", "&")?.takeIf { it.startsWith("http") }
        val video = meta("og:video")
        val media = video ?: meta("og:image") ?: return emptyList()
        return listOfNotNull(fetch(media, dir, if (video != null) "mp4" else "jpg"))
    }

    private fun fetch(link: String, dir: File, fallback: String): File? {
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
