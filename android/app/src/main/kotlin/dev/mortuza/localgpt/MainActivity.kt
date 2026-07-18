package dev.mortuza.localgpt

import android.os.Handler
import android.os.Looper
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.util.concurrent.Executors

/**
 * Flutter ↔ Kotlin bridge for Gemma inference and background model download.
 */
class MainActivity : FlutterActivity() {

    companion object {
        private const val GEMMA_CHANNEL = "dev.mortuza.localgpt/gemma"
        private const val GEMMA_PROGRESS_CHANNEL = "dev.mortuza.localgpt/gemma_progress"
        private const val DOWNLOAD_CHANNEL = "dev.mortuza.localgpt/download"
        private const val DOWNLOAD_PROGRESS_CHANNEL = "dev.mortuza.localgpt/download_progress"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var gemmaEngine: GemmaEngine
    private var gemmaProgressEvents: EventChannel.EventSink? = null
    private var downloadProgressEvents: EventChannel.EventSink? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        gemmaEngine = GemmaEngine(applicationContext)

        EventChannel(flutterEngine.dartExecutor.binaryMessenger, GEMMA_PROGRESS_CHANNEL)
            .setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    gemmaProgressEvents = events
                }

                override fun onCancel(arguments: Any?) {
                    gemmaProgressEvents = null
                }
            })

        EventChannel(flutterEngine.dartExecutor.binaryMessenger, DOWNLOAD_PROGRESS_CHANNEL)
            .setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    downloadProgressEvents = events
                    ModelDownloadHub.setListener { payload ->
                        mainHandler.post {
                            downloadProgressEvents?.success(payload)
                        }
                    }
                }

                override fun onCancel(arguments: Any?) {
                    downloadProgressEvents = null
                    ModelDownloadHub.setListener(null)
                }
            })

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, GEMMA_CHANNEL)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "initialize" -> handleInitialize(call, result)
                    "generate" -> handleGenerate(call, result)
                    "resetChat" -> handleResetChat(result)
                    "isReady" -> result.success(gemmaEngine.isReady)
                    "close" -> handleClose(result)
                    else -> result.notImplemented()
                }
            }

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, DOWNLOAD_CHANNEL)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "startDownload" -> handleStartDownload(call, result)
                    "cancelDownload" -> handleCancelDownload(result)
                    "getStatus" -> result.success(ModelDownloadHub.snapshot())
                    "isModelReady" -> handleIsModelReady(call, result)
                    else -> result.notImplemented()
                }
            }
    }

    private fun handleStartDownload(call: MethodCall, result: MethodChannel.Result) {
        val url = call.argument<String>("url") ?: ModelDownloadService.DEFAULT_URL
        val destPath = call.argument<String>("destPath") ?: defaultModelPath()

        try {
            File(destPath).parentFile?.mkdirs()
            ModelDownloadService.start(
                context = applicationContext,
                url = url,
                destPath = destPath,
            )
            result.success(true)
        } catch (error: Throwable) {
            result.error(
                "download_start_failed",
                error.message ?: "Unable to start download service",
                error.stackTraceToString(),
            )
        }
    }

    private fun handleCancelDownload(result: MethodChannel.Result) {
        try {
            ModelDownloadService.cancel(applicationContext)
            result.success(true)
        } catch (error: Throwable) {
            result.error(
                "download_cancel_failed",
                error.message ?: "Unable to cancel download",
                error.stackTraceToString(),
            )
        }
    }

    private fun handleIsModelReady(call: MethodCall, result: MethodChannel.Result) {
        val destPath = call.argument<String>("destPath") ?: defaultModelPath()
        val file = File(destPath)
        result.success(file.exists() && file.length() > 1_000_000L)
    }

    private fun defaultModelPath(): String {
        return File(filesDir, "models/gemma.task").absolutePath
    }

    private fun handleInitialize(call: MethodCall, result: MethodChannel.Result) {
        val modelPath = call.argument<String>("modelPath")

        worker.execute {
            try {
                val resolved = gemmaEngine.initialize(modelPath) { progress ->
                    mainHandler.post {
                        gemmaProgressEvents?.success(progress)
                    }
                }
                postSuccess(result, resolved)
            } catch (error: Throwable) {
                postError(
                    result,
                    "init_failed",
                    error.message ?: "Failed to initialize Gemma engine",
                    error.stackTraceToString(),
                )
            }
        }
    }

    private fun handleGenerate(call: MethodCall, result: MethodChannel.Result) {
        val prompt = call.argument<String>("prompt").orEmpty()
        val imagePath = call.argument<String>("imagePath")

        if (prompt.isBlank() && imagePath.isNullOrBlank()) {
            result.error("invalid_args", "prompt or imagePath is required", null)
            return
        }

        worker.execute {
            try {
                val response = gemmaEngine.generate(
                    prompt = prompt,
                    imagePath = imagePath,
                )
                postSuccess(result, response)
            } catch (error: Throwable) {
                postError(
                    result,
                    "generate_failed",
                    error.message ?: "Failed to generate response",
                    error.stackTraceToString(),
                )
            }
        }
    }

    private fun handleResetChat(result: MethodChannel.Result) {
        worker.execute {
            try {
                gemmaEngine.resetChat()
                postSuccess(result, true)
            } catch (error: Throwable) {
                postError(
                    result,
                    "reset_failed",
                    error.message ?: "Failed to reset chat",
                    error.stackTraceToString(),
                )
            }
        }
    }

    private fun handleClose(result: MethodChannel.Result) {
        worker.execute {
            try {
                gemmaEngine.close()
                postSuccess(result, true)
            } catch (error: Throwable) {
                postError(
                    result,
                    "close_failed",
                    error.message ?: "Failed to close engine",
                    error.stackTraceToString(),
                )
            }
        }
    }

    private fun postSuccess(result: MethodChannel.Result, value: Any?) {
        mainHandler.post { result.success(value) }
    }

    private fun postError(
        result: MethodChannel.Result,
        code: String,
        message: String,
        details: Any?,
    ) {
        mainHandler.post { result.error(code, message, details) }
    }

    override fun onDestroy() {
        ModelDownloadHub.setListener(null)
        try {
            if (::gemmaEngine.isInitialized) {
                gemmaEngine.close()
            }
        } catch (_: Throwable) {
            // Best-effort cleanup.
        }
        worker.shutdownNow()
        super.onDestroy()
    }
}
