package ai.delta.linux

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.util.EnumSet

/**
 * Extracts the Debian/Ubuntu rootfs tarball into an app-private directory.
 *
 * Rules applied per entry (typeflag-based dispatch, verified against the
 * official Ubuntu 24.04.5 arm64 archive):
 *  - '5' directory      → Files.createDirectories
 *  - '2' symlink        → Files.createSymbolicLink
 *  - '1' hard link      → Files.createLink when the target was already
 *                         extracted (the official archives carry size-0
 *                         hard-link headers, so no data is read)
 *  - '3'/'4'/'6' device/fifo → skipped (DELTA bind-mounts the Android
 *                         /dev, /proc and /sys into the guest; extraction
 *                         runs without root and cannot mknod anyway)
 *  - '0'/'7' regular    → written with the entry's Unix permission bits
 *  - PAX/GNU long-name and extended headers are consumed transparently
 *    by TarArchiveInputStream and never surface here.
 *
 * Progress is reported by bytes consumed from the archive stream.
 */
object RootfsExtractor {

    private const val CHUNK = 64 * 1024

    class ExtractionException(message: String, cause: Throwable? = null) : Exception(message, cause)

    /**
     * Extracts [archive] into [destRoot]. [destRoot] must exist and should be
     * empty (the caller clears it first). Returns the number of entries written.
     */
    suspend fun extract(
        archive: File,
        destRoot: File,
        onProgress: (bytesDone: Long, bytesTotal: Long) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        if (!destRoot.exists()) destRoot.mkdirs()
        if (!destRoot.isDirectory) throw ExtractionException("Destination is not a directory: $destRoot")

        val totalBytes = archive.length()
        var consumed = 0L
        var entries = 0
        val hardLinkTargets = HashMap<String, Path>()

        try {
            FileInputStream(archive).use { fileIn ->
                GzipCompressorInputStream(fileIn).use { gzipIn ->
                    TarArchiveInputStream(gzipIn).use { tar ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val entry = tar.nextTarEntry ?: break
                            val rawName = entry.name.removePrefix("./")
                            if (rawName.isEmpty() || rawName == ".") continue

                            val outPath = File(destRoot, rawName).toPath()
                            consumed += entry.size.coerceAtLeast(0)

                            when (entry.linkFlag) {
                                DIR_FLAG -> Files.createDirectories(outPath)

                                SYMLINK_FLAG -> {
                                    Files.deleteIfExists(outPath)
                                    outPath.parent?.let { Files.createDirectories(it) }
                                    Files.createSymbolicLink(outPath, Paths.get(entry.linkName))
                                }

                                HARDLINK_FLAG -> {
                                    val known = hardLinkTargets[entry.linkName]
                                    if (known != null && Files.exists(known)) {
                                        Files.deleteIfExists(outPath)
                                        outPath.parent?.let { Files.createDirectories(it) }
                                        Files.createLink(outPath, known)
                                    } else {
                                        // Unknown target: placeholder file, no data in stream.
                                        outPath.parent?.let { Files.createDirectories(it) }
                                        Files.createFile(outPath)
                                    }
                                }

                                CHARDEV_FLAG, BLOCKDEV_FLAG, FIFO_FLAG -> {
                                    // Skipped on purpose; see class docs. Discard any payload.
                                    discard(tar, entry.size)
                                }

                                else -> {
                                    // Regular ('0') / contiguous ('7') file.
                                    writeRegularFile(tar, outPath, entry)
                                    hardLinkTargets[rawName] = outPath
                                }
                            }

                            applyPermissions(outPath, entry)
                            entries++

                            if (entries % 200 == 0) onProgress(consumed.coerceAtMost(totalBytes), totalBytes)
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (t is ExtractionException) throw t
            throw ExtractionException("Extraction failed: ${t.message}", t)
        }

        onProgress(totalBytes, totalBytes)
        entries
    }

    // tar typeflags (POSIX ustar / GNU)
    private val DIR_FLAG = '5'.code.toByte()
    private val SYMLINK_FLAG = '2'.code.toByte()
    private val HARDLINK_FLAG = '1'.code.toByte()
    private val CHARDEV_FLAG = '3'.code.toByte()
    private val BLOCKDEV_FLAG = '4'.code.toByte()
    private val FIFO_FLAG = '6'.code.toByte()

    private val WRITE_OPTIONS: Array<OpenOption> = arrayOf(
        StandardOpenOption.CREATE,
        StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.WRITE
    )

    private fun writeRegularFile(tar: TarArchiveInputStream, outPath: Path, entry: TarArchiveEntry) {
        Files.createDirectories(outPath.parent)
        Files.newOutputStream(outPath, *WRITE_OPTIONS).use { out ->
            val buffer = ByteArray(CHUNK)
            var remaining = entry.size
            while (remaining > 0) {
                val read = tar.read(buffer, 0, minOf(CHUNK.toLong(), remaining).toInt())
                if (read <= 0) break
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
    }

    private fun discard(tar: TarArchiveInputStream, size: Long) {
        if (size <= 0) return
        val buffer = ByteArray(8192)
        var remaining = size
        while (remaining > 0) {
            val read = tar.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) break
            remaining -= read
        }
    }

    private fun applyPermissions(path: Path, entry: TarArchiveEntry) {
        if (!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        // Never chmod a symlink: POSIX chmod follows the link and would
        // re-permission the *target* (e.g. strip +x from usr/bin when the
        // "bin -> usr/bin" link entry carries mode 0644). Symlink entries
        // have no meaningful permissions of their own on Linux.
        if (Files.isSymbolicLink(path)) return
        val mode = entry.mode
        if (mode == 0) return
        val perms = EnumSet.noneOf(PosixFilePermission::class.java)
        if (mode and 0x100 != 0) perms.add(PosixFilePermission.OWNER_READ)
        if (mode and 0x080 != 0) perms.add(PosixFilePermission.OWNER_WRITE)
        if (mode and 0x040 != 0) perms.add(PosixFilePermission.OWNER_EXECUTE)
        if (mode and 0x020 != 0) perms.add(PosixFilePermission.GROUP_READ)
        if (mode and 0x010 != 0) perms.add(PosixFilePermission.GROUP_WRITE)
        if (mode and 0x008 != 0) perms.add(PosixFilePermission.GROUP_EXECUTE)
        if (mode and 0x004 != 0) perms.add(PosixFilePermission.OTHERS_READ)
        if (mode and 0x002 != 0) perms.add(PosixFilePermission.OTHERS_WRITE)
        if (mode and 0x001 != 0) perms.add(PosixFilePermission.OTHERS_EXECUTE)
        try {
            Files.setPosixFilePermissions(path, perms)
        } catch (_: UnsupportedOperationException) {
            // Filesystem without POSIX permissions (rare): ignore.
        }
    }
}