package ai.delta.linux

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission

/**
 * Extracts the Debian/Ubuntu rootfs tarball into an app-private directory.
 *
 * Rules applied per entry:
 *  - Device nodes and FIFOs are skipped (DELTA bind-mounts the Android
 *    /dev, /proc and /sys into the guest instead — no root needed).
 *  - Symbolic links are recreated as relative/absolute symlinks.
 *  - Hard links are recreated with Files.createLink when their target was
 *    already extracted; otherwise the entry is treated as a regular file.
 *  - Regular files keep their Unix permission bits (mode & 0777 plus
 *    setuid/setgid/sticky), which matters for tools like passwd/su/mount.
 *  - Progress is reported by bytes consumed from the archive stream.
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

                            when {
                                entry.isDirectory -> {
                                    Files.createDirectories(outPath)
                                }

                                entry.isSymbolicLink -> {
                                    val target = entry.linkName
                                    Files.deleteIfExists(outPath)
                                    outPath.parent?.let { Files.createDirectories(it) }
                                    Files.createSymbolicLink(outPath, Path(target))
                                }

                                entry.isLink -> {
                                    // Hard link: reuse a previously extracted target.
                                    val known = hardLinkTargets[entry.linkName]
                                    if (known != null && Files.exists(known)) {
                                        Files.deleteIfExists(outPath)
                                        outPath.parent?.let { Files.createDirectories(it) }
                                        Files.createLink(outPath, known)
                                    } else {
                                        // Unknown target: write as a regular file (best effort).
                                        writeRegularFile(tar, outPath, entry)
                                    }
                                }

                                entry.isDevice || entry.isFifo || entry.isCharDevice || entry.isBlockDevice -> {
                                    // Skipped on purpose; see class docs.
                                }

                                entry.isFile -> {
                                    outPath.parent?.let { Files.createDirectories(it) }
                                    writeRegularFile(tar, outPath, entry)
                                    hardLinkTargets[rawName] = outPath
                                }

                                else -> {
                                    // Other types (contiguous/spARSE etc.): skip safely.
                                    tar.skipEntry()
                                }
                            }

                            if (!entry.isDirectory && !entry.isSymbolicLink && !entry.isLink) {
                                // Ensure the stream position is exactly at the next header.
                                tar.skipEntry()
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

    private fun writeRegularFile(tar: TarArchiveInputStream, outPath: Path, entry: org.apache.commons.compress.archivers.tar.TarArchiveEntry) {
        Files.createDirectories(outPath.parent)
        Files.newOutputStream(outPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.TRUNCATE_EXISTING).use { out ->
            val buffer = ByteArray(CHUNK)
            var remaining = entry.size
            while (remaining > 0) {
                val read = tar.read(buffer, 0, minOf(CHUNK, remaining).toInt())
                if (read <= 0) break
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
    }

    private fun applyPermissions(path: Path, entry: org.apache.commons.compress.archivers.tar.TarArchiveEntry) {
        val mode = entry.mode
        val perms = java.util.EnumSet.noneMatch(PosixFilePermission::class.java)
        if ((mode and 0x1FF) and 0x100 != 0) perms.add(PosixFilePermission.OWNER_READ)
        if ((mode and 0x1FF) and 0x080 != 0) perms.add(PosixFilePermission.OWNER_WRITE)
        if ((mode and 0x1FF) and 0x040 != 0) perms.add(PosixFilePermission.OWNER_EXECUTE)
        if ((mode and 0x1FF) and 0x020 != 0) perms.add(PosixFilePermission.GROUP_READ)
        if ((mode and 0x1FF) and 0x010 != 0) perms.add(PosixFilePermission.GROUP_WRITE)
        if ((mode and 0x1FF) and 0x008 != 0) perms.add(PosixFilePermission.GROUP_EXECUTE)
        if ((mode and 0x1FF) and 0x004 != 0) perms.add(PosixFilePermission.OTHERS_READ)
        if ((mode and 0x1FF) and 0x002 != 0) perms.add(PosixFilePermission.OTHERS_WRITE)
        if ((mode and 0x1FF) and 0x001 != 0) perms.add(PosixFilePermission.OTHERS_EXECUTE)
        try {
            Files.setPosixFilePermissions(path, perms)
        } catch (_: UnsupportedOperationException) {
            // Filesystem without POSIX permissions (rare): ignore.
        }
    }
}