package dev.mortuza.localgpt

import android.os.Handler
import android.os.Looper
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

/**
 * Flutter ↔ Kotlin bridge for on-device Gemma inference via [GemmaEngine].
 */
class MainActivity : FlutterActivity() {

    companion object {
        private const val METHOD_CHANNEL = "dev.mortuza.localgpt/gemma"
        private const val EVENT_CHANNEL = "dev.mortuza.localgpt/gemma_progress"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var gemmaEngine: GemmaEngine
    private var progressEvents: EventChannel.EventSink? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        gemmaEngine = GemmaEngine(applicationContext)

        EventChannel(flutterEngine.dartExecutor.binaryMessenger, EVENT_CHANNEL)
            .setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    progressEvents = events
                }

                override fun onCancel(arguments: Any?) {
                    progressEvents = null
                }
            })

        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, METHOD_CHANNEL)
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
    }

    private fun handleInitialize(call: MethodCall, result: MethodChannel.Result) {
        val modelPath = call.argument<String>("modelPath")

        worker.execute {
            try {
                val resolved = gemmaEngine.initialize(modelPath) { progress ->
                    mainHandler.post {
                        progressEvents?.success(progress)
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
