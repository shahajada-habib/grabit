package com.grabit.grabit

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel

/**
 * Bridge between Flutter and the download engine.
 *
 * MethodChannel  "grabit/engine"   : init, getInfo, download, cancel, updateEngine, autoUpdate,
 *                                    dataDir, activeDownloads, takeResults
 * EventChannel   "grabit/progress" : progress / done / error events for downloads
 *
 * Downloads themselves run in [DownloadEngine], kept alive by [DownloadService].
 */
class MainActivity : FlutterActivity() {
    private val ui = Handler(Looper.getMainLooper())
    private var sink: EventChannel.EventSink? = null

    private val engineListener: (Map<String, Any?>) -> Unit = { event ->
        ui.post { sink?.success(event) }
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger

        DownloadEngine.addListener(engineListener)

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
                    DownloadEngine.ensureReady(applicationContext)
                    true
                }

                "getInfo" -> runAsync(result) {
                    DownloadEngine.ensureReady(applicationContext)
                    DownloadEngine.awaitUpdate()
                    val url = call.argument<String>("url") ?: error("url missing")
                    val info = YoutubeDL.getInstance().getInfo(url)
                    mapOf(
                        "title" to info.title,
                        "uploader" to info.uploader,
                        "thumbnail" to info.thumbnail,
                        "duration" to info.duration,
                        // 2 when video and audio come as separate streams that get merged
                        "streams" to (info.requestedFormats?.size ?: 1).coerceIn(1, 2),
                    )
                }

                "dataDir" -> result.success(filesDir.absolutePath)

                "activeDownloads" -> result.success(DownloadEngine.activeDownloads())

                "takeResults" -> runAsync(result) { DownloadEngine.takeResults(applicationContext) }

                "download" -> {
                    askForNotificationPermission()
                    val url = call.argument<String>("url") ?: ""
                    DownloadService.start(
                        context = this,
                        id = call.argument<String>("id") ?: "",
                        url = url,
                        title = call.argument<String>("title") ?: url,
                        audioOnly = call.argument<Boolean>("audioOnly") ?: false,
                        maxHeight = call.argument<Int>("maxHeight") ?: 1080,
                        streams = call.argument<Int>("streams") ?: 1,
                    )
                    result.success(true)
                }

                "cancel" -> {
                    DownloadEngine.cancel(call.argument<String>("id") ?: "")
                    result.success(true)
                }

                "updateEngine" -> runAsync(result) {
                    DownloadEngine.updateNow(applicationContext)
                }

                "autoUpdate" -> runAsync(result) {
                    DownloadEngine.autoUpdateIfDue(applicationContext)
                }

                else -> result.notImplemented()
            }
        }
    }

    override fun onDestroy() {
        DownloadEngine.removeListener(engineListener)
        super.onDestroy()
    }

    /** Android 13+: without this, the progress notification is hidden (downloads still run). */
    private fun askForNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun <T> runAsync(result: MethodChannel.Result, block: () -> T) {
        DownloadEngine.submit {
            try {
                val value = block()
                ui.post { result.success(value) }
            } catch (e: Throwable) {
                Log.e("GrabitEngine", "engine call failed", e)
                val message = DownloadEngine.friendlyError(e.message ?: e.toString())
                ui.post { result.error("ENGINE_ERROR", message, null) }
            }
        }
    }
}
