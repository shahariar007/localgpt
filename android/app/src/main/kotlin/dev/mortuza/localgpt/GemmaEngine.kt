package dev.mortuza.localgpt

import android.content.Context
import android.util.Log
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device Gemma 3n engine for `.task` models via Google AI Edge
 * MediaPipe GenAI (LiteRT runtime under the hood).
 *
 * Loads the model once, reuses an [LlmInferenceSession] for multi-turn chat,
 * and generates real local responses.
 */
class GemmaEngine(private val context: Context) {

    companion object {
        private const val TAG = "GemmaEngine"
        private const val MODEL_FILE_NAME = "gemma-3n-E2B-it-int4.task"
        private const val FLUTTER_ASSET_PATH =
            "flutter_assets/assets/models/$MODEL_FILE_NAME"
        private const val MAX_TOKENS = 2048
        private const val MAX_TOP_K = 64
        private const val TOP_K = 40
        private const val TOP_P = 0.95f
        private const val TEMPERATURE = 0.8f
    }

    private val lock = Any()
    private val initialized = AtomicBoolean(false)

    @Volatile
    private var llmInference: LlmInference? = null

    @Volatile
    private var session: LlmInferenceSession? = null

    @Volatile
    private var loadedModelPath: String? = null

    @Volatile
    private var activeBackend: LlmInference.Backend? = null

    val isReady: Boolean
        get() = initialized.get() && llmInference != null && session != null

    /**
     * Resolves the model on disk (streaming-copy from Flutter assets if needed),
     * then initializes the inference engine once.
     */
    fun initialize(
        modelPath: String? = null,
        onProgress: ((Double) -> Unit)? = null,
    ): String {
        synchronized(lock) {
            val resolvedPath = resolveModelPath(modelPath, onProgress)

            if (initialized.get() && loadedModelPath == resolvedPath && session != null) {
                Log.i(TAG, "Engine already initialized for $resolvedPath")
                onProgress?.invoke(1.0)
                return resolvedPath
            }

            closeInternal()

            val modelFile = File(resolvedPath)
            require(modelFile.exists()) {
                "Model file not found at $resolvedPath."
            }
            require(modelFile.length() > 1_000_000L) {
                "Model file at $resolvedPath is too small (${modelFile.length()} bytes)."
            }

            Log.i(
                TAG,
                "Initializing GenAI engine from $resolvedPath (${modelFile.length()} bytes)",
            )

            // CPU first: GPU often loads OK then fails on invoke with Status 13
            // ("Failed to invoke the compiled model") on many devices.
            val backends = listOf(
                LlmInference.Backend.CPU to "CPU",
                LlmInference.Backend.GPU to "GPU",
            )

            var lastError: Throwable? = null
            for ((backend, label) in backends) {
                try {
                    Log.i(TAG, "Trying $label backend")
                    val inference = createInference(resolvedPath, backend)
                    val newSession = createSession(inference)
                    llmInference = inference
                    session = newSession
                    activeBackend = backend
                    loadedModelPath = resolvedPath
                    initialized.set(true)
                    onProgress?.invoke(1.0)
                    Log.i(TAG, "GenAI engine ready on $label")
                    return resolvedPath
                } catch (error: Throwable) {
                    Log.w(TAG, "$label backend failed: ${error.message}", error)
                    lastError = error
                    closeInternal()
                }
            }

            throw IllegalStateException(
                "Unable to initialize Gemma on CPU or GPU: ${lastError?.message}",
                lastError,
            )
        }
    }

    /**
     * Sends [prompt] in the current multi-turn session and returns the model text.
     */
    fun generate(prompt: String): String {
        val trimmed = prompt.trim()
        require(trimmed.isNotEmpty()) { "Prompt must not be empty." }

        synchronized(lock) {
            check(isReady) { "Gemma engine is not initialized. Call initialize first." }

            return try {
                generateOnCurrentSession(trimmed)
            } catch (error: Throwable) {
                // Recover from GPU invoke failures by recreating on CPU once.
                if (activeBackend == LlmInference.Backend.GPU && isInvokeFailure(error)) {
                    Log.w(TAG, "GPU invoke failed; recreating engine on CPU", error)
                    val path = loadedModelPath
                        ?: throw IllegalStateException("Model path missing during GPU→CPU fallback.")
                    closeInternal()
                    val inference = createInference(path, LlmInference.Backend.CPU)
                    llmInference = inference
                    session = createSession(inference)
                    activeBackend = LlmInference.Backend.CPU
                    loadedModelPath = path
                    initialized.set(true)
                    generateOnCurrentSession(trimmed)
                } else {
                    throw error
                }
            }
        }
    }

    /**
     * Clears multi-turn history while keeping the loaded model in memory.
     */
    fun resetChat() {
        synchronized(lock) {
            check(initialized.get() && llmInference != null) {
                "Gemma engine is not initialized. Call initialize first."
            }

            session?.closeQuietly()
            session = createSession(llmInference!!)
            Log.i(TAG, "Conversation session reset")
        }
    }

    fun close() {
        synchronized(lock) {
            closeInternal()
        }
    }

    private fun generateOnCurrentSession(prompt: String): String {
        val activeSession = session
            ?: throw IllegalStateException("Session is not available.")

        Log.i(TAG, "Generating response (${prompt.length} chars) on $activeBackend")
        activeSession.addQueryChunk(prompt)
        val text = activeSession.generateResponse().trim()

        if (text.isBlank()) {
            throw IllegalStateException("Model returned an empty response.")
        }

        Log.i(TAG, "Generated ${text.length} characters")
        return text
    }

    private fun createInference(
        modelPath: String,
        backend: LlmInference.Backend,
    ): LlmInference {
        val options = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(modelPath)
            .setMaxTokens(MAX_TOKENS)
            .setMaxTopK(MAX_TOP_K)
            .setPreferredBackend(backend)
            .build()
        return LlmInference.createFromOptions(context, options)
    }

    private fun createSession(inference: LlmInference): LlmInferenceSession {
        val sessionOptions = LlmInferenceSession.LlmInferenceSessionOptions.builder()
            .setTemperature(TEMPERATURE)
            .setTopK(TOP_K)
            .setTopP(TOP_P)
            .build()
        return LlmInferenceSession.createFromOptions(inference, sessionOptions)
    }

    private fun isInvokeFailure(error: Throwable): Boolean {
        val message = buildString {
            append(error.message.orEmpty())
            append(' ')
            append(error.cause?.message.orEmpty())
        }.lowercase()
        return message.contains("failed to invoke the compiled model") ||
            message.contains("nativesendmessage") ||
            message.contains("status code: 13") ||
            message.contains("status_code: 13")
    }

    private fun resolveModelPath(
        explicitPath: String?,
        onProgress: ((Double) -> Unit)?,
    ): String {
        if (!explicitPath.isNullOrBlank()) {
            val explicit = File(explicitPath)
            if (explicit.exists() && explicit.length() > 1_000_000L) {
                onProgress?.invoke(1.0)
                return explicit.absolutePath
            }
        }

        val destination = File(context.filesDir, "models/$MODEL_FILE_NAME")
        if (destination.exists() && destination.length() > 1_000_000L) {
            onProgress?.invoke(1.0)
            return destination.absolutePath
        }

        destination.parentFile?.mkdirs()
        copyAssetStreaming(FLUTTER_ASSET_PATH, destination, onProgress)
        return destination.absolutePath
    }

    private fun copyAssetStreaming(
        assetPath: String,
        destination: File,
        onProgress: ((Double) -> Unit)?,
    ) {
        Log.i(TAG, "Streaming model asset `$assetPath` -> ${destination.absolutePath}")

        val temp = File(destination.absolutePath + ".tmp")
        if (temp.exists()) {
            temp.delete()
        }

        try {
            context.assets.open(assetPath).use { input ->
                val total = try {
                    context.assets.openFd(assetPath).use { it.length }
                } catch (_: Throwable) {
                    -1L
                }

                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var copied = 0L
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        copied += read
                        if (total > 0L) {
                            onProgress?.invoke(
                                (copied.toDouble() / total.toDouble()).coerceIn(0.0, 0.99),
                            )
                        }
                    }
                    output.flush()
                }
            }

            if (destination.exists()) {
                destination.delete()
            }
            if (!temp.renameTo(destination)) {
                temp.copyTo(destination, overwrite = true)
                temp.delete()
            }

            require(destination.length() > 1_000_000L) {
                "Copied model is too small (${destination.length()} bytes). " +
                    "Confirm assets/models/$MODEL_FILE_NAME is the full Gemma 3n file."
            }
        } catch (error: Throwable) {
            temp.delete()
            throw IllegalStateException(
                "Failed to copy model from Flutter assets ($assetPath). " +
                    "Ensure assets/models/$MODEL_FILE_NAME is bundled. Cause: ${error.message}",
                error,
            )
        }
    }

    private fun closeInternal() {
        session?.closeQuietly()
        session = null

        llmInference?.closeQuietly()
        llmInference = null

        loadedModelPath = null
        activeBackend = null
        initialized.set(false)
    }

    private fun AutoCloseable.closeQuietly() {
        try {
            close()
        } catch (error: Throwable) {
            Log.w(TAG, "Error while closing resource", error)
        }
    }
}
