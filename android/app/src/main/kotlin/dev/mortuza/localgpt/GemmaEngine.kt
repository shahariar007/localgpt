package dev.mortuza.localgpt

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.genai.llminference.GraphOptions
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device Gemma 3n engine for `.task` models via Google AI Edge
 * MediaPipe GenAI (LiteRT runtime under the hood).
 *
 * Supports text and image multimodal prompts. Loads the model once and
 * reuses an [LlmInferenceSession] for multi-turn chat.
 */
class GemmaEngine(private val context: Context) {

    companion object {
        private const val TAG = "GemmaEngine"
        private const val MODEL_FILE_NAME = "gemma-3n-E2B-it-int4.task"
        private const val FLUTTER_ASSET_PATH =
            "flutter_assets/assets/models/$MODEL_FILE_NAME"
        private const val MAX_TOKENS = 2048
        private const val MAX_TOP_K = 64
        private const val MAX_NUM_IMAGES = 5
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

            // CPU first for text reliability; GPU is tried next (often needed for vision).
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
     * Generates a reply. When [imagePath] is set, the image is attached for
     * Gemma 3n vision multimodal inference.
     */
    fun generate(prompt: String, imagePath: String? = null): String {
        val trimmed = prompt.trim().ifEmpty {
            if (imagePath.isNullOrBlank()) {
                ""
            } else {
                "Describe this image in detail."
            }
        }
        require(trimmed.isNotEmpty() || !imagePath.isNullOrBlank()) {
            "Prompt or image is required."
        }

        synchronized(lock) {
            check(isReady) { "Gemma engine is not initialized. Call initialize first." }

            return try {
                generateOnCurrentSession(trimmed, imagePath)
            } catch (error: Throwable) {
                if (shouldFallbackToGpu(error, imagePath) ||
                    (activeBackend == LlmInference.Backend.GPU && isInvokeFailure(error))
                ) {
                    val targetBackend = when {
                        !imagePath.isNullOrBlank() &&
                            activeBackend != LlmInference.Backend.GPU -> LlmInference.Backend.GPU
                        else -> LlmInference.Backend.CPU
                    }
                    Log.w(
                        TAG,
                        "Retrying generation on $targetBackend after: ${error.message}",
                        error,
                    )
                    recreateEngine(targetBackend)
                    generateOnCurrentSession(trimmed, imagePath)
                } else {
                    throw error
                }
            }
        }
    }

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

    private fun generateOnCurrentSession(prompt: String, imagePath: String?): String {
        val activeSession = session
            ?: throw IllegalStateException("Session is not available.")

        Log.i(
            TAG,
            "Generating response (prompt=${prompt.length} chars, image=${imagePath != null}) on $activeBackend",
        )

        if (!imagePath.isNullOrBlank()) {
            val imageFile = File(imagePath)
            require(imageFile.exists()) { "Image file not found: $imagePath" }

            val bitmap = BitmapFactory.decodeFile(imagePath)
                ?: throw IllegalStateException("Unable to decode image at $imagePath")

            val mpImage = BitmapImageBuilder(bitmap).build()
            activeSession.addQueryChunk(prompt)
            activeSession.addImage(mpImage)
        } else {
            activeSession.addQueryChunk(prompt)
        }

        val text = activeSession.generateResponse().trim()
        if (text.isBlank()) {
            throw IllegalStateException("Model returned an empty response.")
        }

        Log.i(TAG, "Generated ${text.length} characters")
        return text
    }

    private fun recreateEngine(backend: LlmInference.Backend) {
        val path = loadedModelPath
            ?: throw IllegalStateException("Model path missing during backend switch.")
        closeInternal()
        val inference = createInference(path, backend)
        llmInference = inference
        session = createSession(inference)
        activeBackend = backend
        loadedModelPath = path
        initialized.set(true)
    }

    private fun shouldFallbackToGpu(error: Throwable, imagePath: String?): Boolean {
        if (imagePath.isNullOrBlank()) {
            return false
        }
        if (activeBackend == LlmInference.Backend.GPU) {
            return false
        }
        val message = (error.message.orEmpty() + " " + (error.cause?.message.orEmpty())).lowercase()
        return message.contains("vision") ||
            message.contains("image") ||
            message.contains("modality") ||
            message.contains("failed to invoke") ||
            message.contains("not enabled")
    }

    private fun createInference(
        modelPath: String,
        backend: LlmInference.Backend,
    ): LlmInference {
        val options = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(modelPath)
            .setMaxTokens(MAX_TOKENS)
            .setMaxTopK(MAX_TOP_K)
            .setMaxNumImages(MAX_NUM_IMAGES)
            .setPreferredBackend(backend)
            .build()
        return LlmInference.createFromOptions(context, options)
    }

    private fun createSession(inference: LlmInference): LlmInferenceSession {
        val sessionOptions = LlmInferenceSession.LlmInferenceSessionOptions.builder()
            .setTemperature(TEMPERATURE)
            .setTopK(TOP_K)
            .setTopP(TOP_P)
            .setGraphOptions(
                GraphOptions.builder()
                    .setEnableVisionModality(true)
                    .build(),
            )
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
