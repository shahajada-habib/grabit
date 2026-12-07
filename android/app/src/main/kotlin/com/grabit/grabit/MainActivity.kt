package com.grabit.grabit

import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.util.concurrent.Executors

/**
 * Bridge between Flutter and the yt-dlp engine (youtubedl-android).
 *
 * MethodChannel  "grabit/engine"   : init, getInfo, download, cancel, updateEngine
 * EventChannel   "grabit/progress" : progress / done / error events for downloads
 */
class MainActivity : FlutterActivity() {
    private val worker = Executors.newCachedThreadPool()
    private val ui = Handler(Looper.getMainLooper())
    private var sink: EventChannel.EventSink? = null

    @Volatile
    private var engineReady = false

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger

        EventChannel(messenger, "grabit/progress").setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                sink = events
            }

            override fun onCancel(arguments: Any?) {
                sink = null
            }
        })

        MethodChannel(messenger, "grabit/engine").setMethodCallHandler { call, result ->
            when (call.method) {
                "init" -> runAsync(result) {
                    ensureEngine()
                    true
                }

                "getInfo" -> runAsync(result) {
                    ensureEngine()
                    val url = call.argument<String>("url") ?: error("url missing")
                    val info = YoutubeDL.getInstance().getInfo(url)
                    mapOf(
                        "title" to info.title,
                        "uploader" to info.uploader,
                        "thumbnail" to info.thumbnail,
                        "duration" to info.duration,
                    )
                }

                "download" -> {
                    val id = call.argument<String>("id") ?: ""
                    val url = call.argument<String>("url") ?: ""
                    val audioOnly = call.argument<Boolean>("audioOnly") ?: false
                    val maxHeight = call.argument<Int>("maxHeight") ?: 1080
                    startDownload(id, url, audioOnly, maxHeight)
                    result.success(true)
                }

                "cancel" -> {
                    val id = call.argument<String>("id") ?: ""
                    YoutubeDL.getInstance().destroyProcessById(id)
                    result.success(true)
                }

                "updateEngine" -> runAsync(result) {
                    ensureEngine()
                    val status = YoutubeDL.getInstance()
                        .updateYoutubeDL(applicationContext, YoutubeDL.UpdateChannel.STABLE)
                    status?.name ?: "UNKNOWN"
                }

                else -> result.notImplemented()
            }
        }
    }

    @Synchronized
    private fun ensureEngine() {
        if (engineReady) return
        YoutubeDL.getInstance().init(applicationContext)
        FFmpeg.getInstance().init(applicationContext)
        engineReady = true
    }

    private fun <T> runAsync(result: MethodChannel.Result, block: () -> T) {
        worker.execute {
            try {
                val value = block()
                ui.post { result.success(value) }
            } catch (e: Throwable) {
                ui.post { result.error("ENGINE_ERROR", e.message ?: e.toString(), null) }
            }
        }
    }

    private fun emit(event: Map<String, Any?>) {
        ui.post { sink?.success(event) }
    }

    private fun startDownload(id: String, url: String, audioOnly: Boolean, maxHeight: Int) {
        worker.execute {
            try {
                ensureEngine()
                val workDir = File(getExternalFilesDir(null), "work/$id").apply { mkdirs() }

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
                    request.addOption(
                        "-f",
                        "bv*[height<=$maxHeight]+ba/b[height<=$maxHeight]/b",
                    )
                    request.addOption("--merge-output-format", "mp4")
                }

                YoutubeDL.getInstance().execute(request, id) { progress, etaSeconds, line ->
                    emit(
                        mapOf(
                            "id" to id,
                            "type" to "progress",
                            "progress" to progress.toDouble(),
                            "eta" to etaSeconds,
                            "line" to line,
                        ),
                    )
                }

                val produced = workDir.listFiles()
                    ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
                    ?.maxByOrNull { it.length() }
                    ?: error("Download finished but no file was produced")

                val savedAs = saveToDownloads(produced)
                workDir.deleteRecursively()
                emit(mapOf("id" to id, "type" to "done", "file" to savedAs))
            } catch (e: Throwable) {
                emit(mapOf("id" to id, "type" to "error", "message" to (e.message ?: e.toString())))
            }
        }
    }

    /** Copies the finished file into the public Downloads/Grabit folder (Android 10+). */
    private fun saveToDownloads(file: File): String {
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Grabit")
            }
        }
        val resolver = applicationContext.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create a file in Downloads")
        resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        return "Downloads/Grabit/${file.name}"
    }
}
