package ai.delta.linux

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile

/**
 * Resumable downloader for the rootfs archive.
 *
 * - Writes to `<target>.part` and only the caller renames it after SHA-256
 *   verification, so an interrupted download never looks complete.
 * - Restarts with an HTTP Range header when a partial file exists.
 * - Reports progress (bytes, total, bytes/second) at most every 250 ms.
 * - Cooperatively cancellable: cancelling the coroutine keeps the partial
 *   file on disk for the next resume.
 */
class RootfsDownloader(
    private val client: OkHttpClient,
    private val spec: RootfsSpec = RootfsSpec
) {

    data class Progress(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Double,
        val resumedFromBytes: Long
    ) {
        val fraction: Float
            get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }

    /** Remote archive size via HEAD; -1 when the server does not report it. */
    suspend fun remoteSize(): Long = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(spec.DOWNLOAD_URL).head().build()
            client.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) resp.header("Content-Length")?.toLongOrNull() ?: -1L else -1L
            }
        } catch (t: Throwable) {
            -1L
        }
    }

    /**
     * Downloads [spec.FILE_NAME] into [partFile]. Returns the finished part
     * file; throws [DownloadException] on permanent failure. Cancellation
     * propagates as [CancellationException] and preserves the partial file.
     */
    suspend fun download(partFile: File, onProgress: (Progress) -> Unit): File =
        withContext(Dispatchers.IO) {
            partFile.parentFile?.mkdirs()
            var existing = if (partFile.exists()) partFile.length() else 0L

            val request = Request.Builder().url(spec.DOWNLOAD_URL).apply {
                if (existing > 0) header("Range", "bytes=$existing-")
            }.build()

            try {
                client.newCall(request).execute().use { resp ->
                    when {
                        resp.code == 416 && existing > 0 -> {
                            // Range beyond end: partial file is already complete.
                            onProgress(Progress(existing, existing, 0.0, existing))
                            return@withContext partFile
                        }
                        resp.code == 200 && existing > 0 -> {
                            // Server ignored Range: start over.
                            existing = 0L
                            RandomAccessFile(partFile, "rw").use { it.setLength(0) }
                        }
                        !resp.isSuccessful -> {
                            throw DownloadException("HTTP ${resp.code} from ${spec.DOWNLOAD_URL}")
                        }
                    }

                    val body = resp.body ?: throw DownloadException("Empty response body")
                    val remoteTotal = body.contentLength()
                    val total = if (resp.code == 206) existing + remoteTotal else remoteTotal

                    val raf = RandomAccessFile(partFile, "rw")
                    raf.seek(existing)
                    var downloaded = existing
                    var lastEmitAt = System.currentTimeMillis()
                    var lastEmitBytes = downloaded

                    try {
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read <= 0) break
                                raf.write(buffer, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmitAt >= 250) {
                                    val speed = (downloaded - lastEmitBytes) * 1000.0 / (now - lastEmitAt)
                                    onProgress(Progress(downloaded, total, speed, existing))
                                    lastEmitAt = now
                                    lastEmitBytes = downloaded
                                }
                            }
                        }
                    } finally {
                        raf.close()
                    }

                    onProgress(Progress(downloaded, total, 0.0, existing))
                    partFile
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (t is DownloadException) throw t
                throw DownloadException("Download failed: ${t.message}", t)
            }
        }
}

class DownloadException(message: String, cause: Throwable? = null) : Exception(message, cause)