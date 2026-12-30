package com.dhrubo.downloader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** One download button. Exactly one of [file], [url] or [format] says where the bytes come from. */
data class Choice(
    val label: String,
    val file: File? = null,
    val maxSide: Int = 0,
    val url: String? = null,
    val ext: String = "mp4",
    val link: String = "",
    val format: String? = null,
    val entry: Int = 0,
    val info: File? = null,
)

/** One video or photo found at a link. The first choice is the best one. */
data class Media(val title: String, val thumb: Bitmap?, val choices: List<Choice>)

/** Reads a link and lists what can be saved from it. All calls block. */
object Finder {
    fun find(c: Context, link: String): List<Media> {
        val dir = File(c.cacheDir, "found")
        dir.deleteRecursively()
        dir.mkdirs()
        val ext = Uri.parse(link).lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (ext in TYPES) return listOfNotNull(remote(link, ext, dir, 1))
        val posted = post(link, dir)
        if (posted.isNotEmpty()) return posted
        var found = engine(c, link, dir)
        // An old engine is the usual reason a site stops working, so update and try once more.
        if (found.isEmpty() && Job.error.isNotEmpty() && !noVideo() && !Job.error.contains("Canceled", true)) {
            Engine.update(c)
            found = engine(c, link, dir)
        }
        // A preview picture only stands in for posts that have no video.
        if (found.isEmpty() && noVideo()) found = preview(link, dir)
        return found
    }

    /** A video or photo that is a plain file on a server. */
    private fun remote(url: String, ext: String, dir: File, number: Int): Media? = runCatching {
        if (TYPES[ext]?.startsWith("image") == true) photo(url, ext, dir, number)
        else if (TYPES[ext]?.startsWith("video") == true) video(url, ext, number)
        else Media("Audio $number", null, listOf(Choice("Download ${ext.uppercase()}", url = url, ext = ext)))
    }.getOrElse { Log.w("Downloader", "Could not read a file", it); null }

    private fun video(url: String, ext: String, number: Int): Media {
        var size = ""
        var thumb: Bitmap? = null
        val reader = MediaMetadataRetriever()
        runCatching {
            reader.setDataSource(url, mapOf("User-Agent" to AGENT))
            fun value(key: Int) = reader.extractMetadata(key)?.toIntOrNull() ?: 0
            var w = value(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            var h = value(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (value(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0) w = h.also { h = w }
            if (w > 0 && h > 0) size = " · $w×$h"
            thumb = reader.getFrameAtTime(0)?.let(::small)
        }
        runCatching { reader.release() }
        return Media("Video $number", thumb, listOf(Choice("Download ${ext.uppercase()}$size", url = url, ext = ext)))
    }

    private fun photo(url: String, ext: String, dir: File, number: Int): Media? {
        val file = fetch(url, dir, ext) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0) return null
        val type = if (file.extension == "jpg") "JPEG" else file.extension.uppercase()
        val choices = mutableListOf(Choice("Download $type · $w×$h", file = file))
        val long = maxOf(w, h)
        // Smaller copies are made on the phone from the full one.
        for (side in listOf(1920, 1080)) if (long > side) {
            val scale = side.toFloat() / long
            choices += Choice("Download JPEG · ${(w * scale).roundToInt()}×${(h * scale).roundToInt()}", file = file, maxSide = side)
        }
        val thumb = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = maxOf(1, long / 600) })
        return Media("Image $number", thumb, choices)
    }

    private fun small(b: Bitmap): Bitmap {
        val scale = minOf(1f, 600f / maxOf(b.width, b.height))
        return Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true)
    }

    /** Posts the engine cannot read: every video and photo on the post's public embed page. */
    private fun post(link: String, dir: File): List<Media> = runCatching {
        val host = Uri.parse(link).host.orEmpty().removePrefix("www.")
        if (host != "threads.com" && host != "threads.net") return emptyList()
        val address = read(link).first.substringBefore('?').trimEnd('/').removeSuffix("/embed")
        if (!address.contains("/post/")) return emptyList()
        val page = read("$address/embed").second
        fun sources(pattern: String) = Regex(pattern).findAll(page)
            .map { it.groupValues[1].replace("&amp;", "&") }.distinct().toList()
        val videos = sources("<source[^>]*src=\"([^\"]+)\"").take(20)
        // Post pictures only: not the profile picture (type -19) or small icons.
        val photos = sources("<img[^>]*src=\"([^\"]+)\"").filter { Regex("/t51\\.\\d+-15/").containsMatchIn(it) }.take(20)
        val jobs = videos.mapIndexed { i, url -> Callable { remote(url, "mp4", dir, i + 1) } } +
            photos.mapIndexed { i, url -> Callable { remote(url, "jpg", dir, i + 1) } }
        val pool = Executors.newFixedThreadPool(4)
        try {
            pool.invokeAll(jobs).mapNotNull { it.get() }
        } finally {
            pool.shutdown()
        }
    }.getOrElse { Log.w("Downloader", "Could not read the post", it); emptyList() }

    private fun noVideo() = listOf("Unsupported URL", "no video", "No video formats").any { Job.error.contains(it, true) }

    private fun engine(c: Context, link: String, dir: File): List<Media> = runCatching {
        Job.error = ""
        Engine.prepare(c)
        val request = Engine.request(c, listOf(link)).apply {
            addOption("--dump-single-json")
            addOption("--playlist-items", "1:20")
        }
        val text = YoutubeDL.getInstance().execute(request, "find").out
        val saved = File(dir, "info.json").apply { writeText(text) }
        val info = JSONObject(text)
        val list = info.optJSONArray("entries")
        val entries = if (list == null) listOf(info) else (0 until list.length()).mapNotNull { list.optJSONObject(it) }
        entries.mapIndexed { i, entry ->
            val media = media(entry, link, i + 1, if (list == null) 0 else i + 1)
            media.copy(choices = media.choices.map { it.copy(info = saved) })
        }
    }.getOrElse { Log.w("Downloader", "Engine could not read the link", it); Job.error = it.message.orEmpty().ifBlank { it.toString() }; emptyList() }

    private fun media(info: JSONObject, link: String, number: Int, entry: Int): Media {
        val array = info.optJSONArray("formats")
        val formats = if (array == null) emptyList() else (0 until array.length()).map { array.getJSONObject(it) }
        val sizes = formats.filter { it.optString("vcodec") != "none" && it.optInt("height") > 0 }
            .map { it.optInt("width") to it.optInt("height") }
            .sortedByDescending { it.second }.distinctBy { it.second }.take(6)
        val choices = sizes.map { (w, h) ->
            Choice(
                "Download MP4 · " + if (w > 0) "$w×$h" else "${h}p", link = link, entry = entry,
                format = "bv*[height=$h]+ba/b[height=$h]/bv*+ba/b",
            )
        }.toMutableList()
        if (choices.isEmpty()) choices += Choice("Download best quality", link = link, entry = entry, format = "bv*+ba/b")
        if (formats.any { it.optString("vcodec") == "none" && it.optString("ext") == "m4a" }) {
            choices += Choice("Download audio only", link = link, entry = entry, format = "ba[ext=m4a]")
        }
        val thumb = info.optString("thumbnail").takeIf { it.startsWith("http") }?.let { url ->
            runCatching { open(url).inputStream.use { BitmapFactory.decodeStream(it) }?.let(::small) }.getOrNull()
        }
        return Media("Video $number", thumb, choices)
    }

    /** For photo posts elsewhere: the picture or video a public page offers as its preview. */
    private fun preview(link: String, dir: File): List<Media> = runCatching {
        val tags = Regex("<meta[^>]+>").findAll(read(link).second).map { it.value }.toList()
        fun meta(name: String) = tags.firstOrNull { it.contains("\"$name\"") }
            ?.let { Regex("content=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            ?.replace("&amp;", "&")?.takeIf { it.startsWith("http") }
        val video = meta("og:video")
        val address = video ?: meta("og:image") ?: return emptyList()
        listOfNotNull(remote(address, if (video != null) "mp4" else "jpg", dir, 1))
    }.getOrElse { Log.w("Downloader", "No preview", it); emptyList() }
}
