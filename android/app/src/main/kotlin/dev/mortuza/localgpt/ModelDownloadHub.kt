package dev.mortuza.localgpt

/**
 * In-process hub so [ModelDownloadService] can push progress to Flutter
 * even while the app is in the background.
 */
object ModelDownloadHub {

    enum class Status {
        IDLE,
        DOWNLOADING,
        COMPLETED,
        FAILED,
        CANCELLED,
    }

    @Volatile
    var status: Status = Status.IDLE
        private set

    @Volatile
    var progress: Double? = null
        private set

    @Volatile
    var receivedBytes: Long = 0L
        private set

    @Volatile
    var totalBytes: Long? = null
        private set

    @Volatile
    var modelPath: String? = null
        private set

    @Volatile
    var errorMessage: String? = null
        private set

    @Volatile
    private var listener: ((Map<String, Any?>) -> Unit)? = null

    fun setListener(callback: ((Map<String, Any?>) -> Unit)?) {
        listener = callback
        if (callback != null && status != Status.IDLE) {
            callback(snapshot())
        }
    }

    fun markDownloading() {
        status = Status.DOWNLOADING
        errorMessage = null
        emit()
    }

    fun updateProgress(received: Long, total: Long?) {
        receivedBytes = received
        totalBytes = total
        progress = if (total != null && total > 0L) {
            (received.toDouble() / total.toDouble()).coerceIn(0.0, 1.0)
        } else {
            null
        }
        status = Status.DOWNLOADING
        emit()
    }

    fun markCompleted(path: String) {
        modelPath = path
        status = Status.COMPLETED
        progress = 1.0
        errorMessage = null
        emit()
    }

    fun markFailed(message: String) {
        status = Status.FAILED
        errorMessage = message
        emit()
    }

    fun markCancelled() {
        status = Status.CANCELLED
        errorMessage = "Download cancelled."
        emit()
    }

    fun resetIdle() {
        status = Status.IDLE
        progress = null
        receivedBytes = 0L
        totalBytes = null
        errorMessage = null
        emit()
    }

    fun snapshot(): Map<String, Any?> {
        return mapOf(
            "status" to status.name.lowercase(),
            "progress" to progress,
            "received" to receivedBytes,
            "total" to totalBytes,
            "path" to modelPath,
            "error" to errorMessage,
        )
    }

    private fun emit() {
        listener?.invoke(snapshot())
    }
}
