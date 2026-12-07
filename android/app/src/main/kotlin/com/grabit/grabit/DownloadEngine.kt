package com.grabit.grabit

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Process-wide download engine. It outlives the Activity, so downloads keep running
 * while [DownloadService] holds the process in the foreground.
 *
 * Events (maps) are pushed to listeners:
 *   {id, type: "progress", progress, eta}
 *   {id, type: "done", file, title}
 *   {id, type: "error", message, cancelled, title}
 */
object DownloadEngine {
    class Active(val title: String) {
        @Volatile
        var progress = 0f
    }

    private val worker = Executors.newCachedThreadPool()
    private val listeners = CopyOnWriteArrayList<(Map<String, Any?>) -> Unit>()
    private val active = ConcurrentHashMap<String, Active>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var ready = false

    val activeCount: Int get() = active.size

    fun activeSnapshot(): List<Active> = active.values.toList()

    fun addListener(l: (Map<String, Any?>) -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: (Map<String, Any?>) -> Unit) {
        listeners.remove(l)
    }

    fun submit(block: () -> Unit) {
        worker.execute(block)
    }

    @Synchronized
    fun ensureReady(context: Context) {
        if (ready) return
        val app = context.applicationContext
        YoutubeDL.getInstance().init(app)
        FFmpeg.getInstance().init(app)
        ready = true
    }

    /** yt-dlp prints WARNING lines before the real "ERROR:" line; show the part that matters. */
    fun friendlyError(raw: String?): String {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return "Unknown error"
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val errors = lines.filter { it.startsWith("ERROR:") }.map { it.removePrefix("ERROR:").trim() }
        if (errors.isNotEmpty()) return errors.joinToString("\n")
        val rest = lines.filterNot { it.startsWith("WARNING:") }
        return (if (rest.isNotEmpty()) rest else lines).joinToString("\n")
    }

    private fun emit(event: Map<String, Any?>) {
        for (l in listeners) l(event)
    }

    /** Registers the download immediately (so callers can count it) and runs it in the background. */
    fun start(
        context: Context,
        id: String,
        url: String,
        title: String,
        audioOnly: Boolean,
        maxHeight: Int,
    ) {
        val app = context.applicationContext
        active[id] = Active(title)
        worker.execute {
            val workDir = File(app.getExternalFilesDir(null), "work/$id")
            var terminal: Map<String, Any?>
            try {
                ensureReady(app)
                workDir.mkdirs()

                val request = YoutubeDLRequest(url)
                request.addOption("--no-playlist")
                request.addOption("--no-mtime")
                request.addOption("-o", "${workDir.absolutePath}/%(title).120B [%(id)s].%(ext)s")
                if (audioOnly) {
                    request.addOption("-x")
                    request.addOption("--audio-format", "mp3")
                    request.addOption("--audio-quality", "0")
                    request.addOption("--embed-thumbnail")
                    request.addOption("--add-metadata")
                } else {
                    request.addOption("-f", "bv*[height<=$maxHeight]+ba/b[height<=$maxHeight]/b")
                    request.addOption("--merge-output-format", "mp4")
                }

                YoutubeDL.getInstance().execute(request, id) { progress, eta, _ ->
                    active[id]?.progress = progress
                    emit(mapOf("id" to id, "type" to "progress", "progress" to progress.toDouble(), "eta" to eta))
                }

                val produced = workDir.listFiles()
                    ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                    ?.maxByOrNull { it.length() }
                    ?: error("Download finished but no file was produced")

                terminal = mapOf(
                    "id" to id,
                    "type" to "done",
                    "title" to title,
                    "file" to saveToDownloads(app, produced),
                )
            } catch (e: Throwable) {
                terminal = mapOf(
                    "id" to id,
                    "type" to "error",
                    "title" to title,
                    "cancelled" to cancelled.contains(id),
                    "message" to friendlyError(e.message ?: e.toString()),
                )
                Log.e("GrabitEngine", "download $id failed", e)
            } finally {
                workDir.deleteRecursively()
            }
            // Remove first, so listeners that check activeCount see the final state.
            active.remove(id)
            cancelled.remove(id)
            emit(terminal)
        }
    }

    fun cancel(id: String) {
        cancelled.add(id)
        YoutubeDL.getInstance().destroyProcessById(id)
    }

    fun cancelAll() {
        for (id in active.keys.toList()) cancel(id)
    }

    /** Copies the finished file into the public Downloads/Grabit folder (Android 10+). */
    private fun saveToDownloads(context: Context, file: File): String {
        val mime = when (file.extension.lowercase()) {
            "mp4" -> "video/mp4"
            "mp3" -> "audio/mpeg"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "m4a" -> "audio/mp4"
            else -> "application/octet-stream"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Grabit")
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create a file in Downloads")
        resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        return "Downloads/Grabit/${file.name}"
    }
}
