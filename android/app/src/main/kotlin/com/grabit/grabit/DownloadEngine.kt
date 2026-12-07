package com.grabit.grabit

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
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
    private const val TAG = "GrabitEngine"
    private const val PREFS = "grabit_engine"
    private const val KEY_LAST_UPDATE = "ytdlp_last_update"
    private const val UPDATE_INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val KEY_RESULTS = "results"
    private const val MAX_RESULTS = 50
    private val resultsLock = Any()

    /**
     * yt-dlp reports 0..100% per stream. Video and audio are usually fetched as two
     * streams, so progress would jump back to ~0 when the second one starts. This maps
     * the streams onto one rising 0..100% bar (the big video stream gets most of it).
     */
    class ProgressTracker(streams: Int) {
        private val weights = if (streams >= 2) doubleArrayOf(0.9, 0.1) else doubleArrayOf(1.0)
        private var index = 0
        private var last = -1f
        private var overall = 0f

        /** Returns the new overall percent, or null when there is nothing to show yet. */
        fun update(percent: Float): Float? {
            if (percent < 0f) return null // library reports -1 before the first real value
            if (last >= 0f && percent < last - 30f && index < weights.size - 1) index++
            last = percent
            val before = weights.take(index).sum()
            val value = ((before + weights[index] * percent / 100.0) * 100.0).toFloat()
            overall = maxOf(overall, value.coerceIn(0f, 100f))
            return overall
        }
    }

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

    private val updateLock = Any()

    /** Blocks while yt-dlp is being replaced, so nothing runs against a half-written binary. */
    fun awaitUpdate() {
        synchronized(updateLock) { }
    }

    /** Downloads the latest yt-dlp. Returns the library's status name (DONE / ALREADY_UP_TO_DATE). */
    fun updateNow(context: Context): String = synchronized(updateLock) {
        val app = context.applicationContext
        ensureReady(app)
        val status = YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
        Log.i(TAG, "yt-dlp update: $status")
        status?.name ?: "UNKNOWN"
    }

    /**
     * Updates yt-dlp at most once a day. Skipped while downloads are running.
     * Returns SKIPPED, DONE or ALREADY_UP_TO_DATE. Throws if the update itself fails (e.g. offline).
     */
    fun autoUpdateIfDue(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong(KEY_LAST_UPDATE, 0L)
        if (System.currentTimeMillis() - last < UPDATE_INTERVAL_MS) {
            Log.i(TAG, "yt-dlp update skipped: checked recently")
            return "SKIPPED"
        }
        if (activeCount > 0) {
            Log.i(TAG, "yt-dlp update skipped: downloads running")
            return "SKIPPED"
        }
        return updateNow(context)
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
        streams: Int,
    ) {
        val app = context.applicationContext
        active[id] = Active(title)
        val tracker = ProgressTracker(if (audioOnly) 1 else streams)
        worker.execute {
            val workDir = File(app.getExternalFilesDir(null), "work/$id")
            var terminal: Map<String, Any?>
            try {
                ensureReady(app)
                awaitUpdate()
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
                    val overall = tracker.update(progress)
                    if (overall != null) {
                        active[id]?.progress = overall
                        emit(mapOf("id" to id, "type" to "progress", "progress" to overall.toDouble(), "eta" to eta))
                    }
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
                Log.e(TAG, "download $id failed", e)
            } finally {
                workDir.deleteRecursively()
            }
            // Remove first, so listeners that check activeCount see the final state.
            active.remove(id)
            cancelled.remove(id)
            // Remember the result: the UI may be gone, and picks it up on next start.
            storeResult(app, terminal)
            emit(terminal)
        }
    }

    /** Ids and overall progress of downloads that are running right now. */
    fun activeDownloads(): List<Map<String, Any?>> =
        active.map { (id, a) -> mapOf("id" to id, "progress" to a.progress.toDouble()) }

    private fun storeResult(context: Context, event: Map<String, Any?>) {
        synchronized(resultsLock) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val list = JSONArray(prefs.getString(KEY_RESULTS, "[]"))
            val obj = JSONObject()
            for ((k, v) in event) if (v != null) obj.put(k, v)
            list.put(obj)
            // keep only the newest results
            val start = (list.length() - MAX_RESULTS).coerceAtLeast(0)
            val trimmed = JSONArray()
            for (i in start until list.length()) trimmed.put(list.get(i))
            prefs.edit().putString(KEY_RESULTS, trimmed.toString()).apply()
        }
    }

    /** Returns the finished/failed results recorded since the last call, and forgets them. */
    fun takeResults(context: Context): List<Map<String, Any?>> = synchronized(resultsLock) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val list = JSONArray(prefs.getString(KEY_RESULTS, "[]"))
        prefs.edit().remove(KEY_RESULTS).apply()
        (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            o.keys().asSequence().associateWith { k -> o.get(k) }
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
