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
 * Reliability features (added after the first on-device failure on the
 * perl5.38.2 → perl hard link):
 *  - Every entry is processed inside its own try/catch; a failure aborts
 *    with a message naming the exact entry, typeflag and cause, and the
 *    optional [onLog] callback receives a line per entry for the install
 *    log shown in the app's error details.
 *  - Hard links are resolved in two passes: entries are processed in
 *    archive order, unresolved hard links are retried against the full
 *    target map at the end; anything still unresolved becomes a symlink
 *    (functionally equivalent) instead of an empty placeholder.
 *  - Link names are normalized (leading "./" and "/" stripped) so GNU
 *    tar's absolute/prefixed link targets still match.
 *  - typeflag-based dispatch; device nodes/FIFOs are skipped (the guest
 *    gets Android's /dev, /proc, /sys via PRoot bind mounts); symlink
 *    entries never receive chmod (it would follow the link and re-
 *    permission the target directory).
 *  - Regular files keep their Unix permission bits.
 *
 * Progress is reported by bytes consumed from the archive stream.
 */
object RootfsExtractor {

    private const val CHUNK = 64 * 1024

    class ExtractionException(
        message: String,
        val failedEntry: String? = null,
        cause: Throwable? = null
    ) : Exception(message, cause)

    /**
     * Extracts [archive] into [destRoot]. [destRoot] must exist and should be
     * empty (the caller stages into a fresh directory). Returns the number
     * of entries written.
     */
    suspend fun extract(
        archive: File,
        destRoot: File,
        onProgress: (bytesDone: Long, bytesTotal: Long) -> Unit = { _, _ -> },
        onLog: ((String) -> Unit)? = null
    ): Int = withContext(Dispatchers.IO) {
        if (!destRoot.exists()) destRoot.mkdirs()
        if (!destRoot.isDirectory) throw ExtractionException("Destination is not a directory: $destRoot")

        val totalBytes = archive.length()
        var consumed = 0L
        var entries = 0
        val hardLinkTargets = HashMap<String, Path>()
        val unresolvedHardLinks = mutableListOf<Pair<String, String>>() // (name, linkName)

        val log: (String) -> Unit = { line -> onLog?.invoke(line) }

        try {
            FileInputStream(archive).use { fileIn ->
                GzipCompressorInputStream(fileIn).use { gzipIn ->
                    TarArchiveInputStream(gzipIn).use { tar ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val entry = try {
                                tar.nextTarEntry ?: break
                            } catch (t: Throwable) {
                                throw ExtractionException(
                                    "Corrupt archive while reading entry #${entries + 1}: ${t.message}",
                                    cause = t
                                )
                            }
                            val rawName = normalize(entry.name)
                            if (rawName.isEmpty() || rawName == ".") continue

                            val outPath = File(destRoot, rawName).toPath()
                            consumed += entry.size.coerceAtLeast(0)

                            try {
                                when (entry.linkFlag) {
                                    DIR_FLAG -> Files.createDirectories(outPath)

                                    SYMLINK_FLAG -> {
                                        Files.deleteIfExists(outPath)
                                        outPath.parent?.let { Files.createDirectories(it) }
                                        Files.createSymbolicLink(outPath, Paths.get(normalize(entry.linkName)))
                                        log("symlink $rawName -> ${entry.linkName}")
                                    }

                                    HARDLINK_FLAG -> {
                                        val target = normalize(entry.linkName)
                                        val known = hardLinkTargets[target]
                                        if (known != null && Files.exists(known)) {
                                            createHardLink(outPath, known, log)
                                            log("hardlink $rawName -> $target")
                                        } else {
                                            // Defer: target may appear later in the archive.
                                            unresolvedHardLinks.add(rawName to target)
                                            log("hardlink deferred $rawName -> $target")
                                        }
                                    }

                                    CHARDEV_FLAG, BLOCKDEV_FLAG, FIFO_FLAG -> {
                                        discard(tar, entry.size)
                                        log("skipped device/fifo $rawName (typeflag ${entry.linkFlag})")
                                    }

                                    else -> {
                                        writeRegularFile(tar, outPath, entry)
                                        hardLinkTargets[rawName] = outPath
                                        log("file $rawName (${entry.size} bytes, mode ${Integer.toOctalString(entry.mode)})")
                                    }
                                }
                                applyPermissions(outPath, entry)
                            } catch (t: Throwable) {
                                throw ExtractionException(
                                    "Failed extracting '${entry.name}' (typeflag '${entry.linkFlag.toChar()}', " +
                                        "size ${entry.size}, mode ${Integer.toOctalString(entry.mode)}): ${t.message}",
                                    failedEntry = entry.name,
                                    cause = t
                                )
                            }
                            entries++

                            if (entries % 200 == 0) onProgress(consumed.coerceAtMost(totalBytes), totalBytes)
                        }
                    }
                }
            }

            // Second pass: resolve deferred hard links now that every regular
            // file is in the map. Still-unresolved ones become symlinks.
            for ((name, target) in unresolvedHardLinks) {
                val outPath = File(destRoot, name).toPath()
                val known = hardLinkTargets[target]
                try {
                    if (known != null && Files.exists(known)) {
                        createHardLink(outPath, known, log)
                        log("hardlink resolved (pass 2) $name -> $target")
                    } else {
                        Files.deleteIfExists(outPath)
                        outPath.parent?.let { Files.createDirectories(it) }
                        Files.createSymbolicLink(outPath, Paths.get(target))
                        log("hardlink $name -> $target fell back to symlink (target not in archive)")
                    }
                } catch (t: Throwable) {
                    throw ExtractionException(
                        "Failed resolving deferred hard link '$name' -> '$target': ${t.message}",
                        failedEntry = name,
                        cause = t
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (t is ExtractionException) throw t
            throw ExtractionException("Extraction failed: ${t.message}", cause = t)
        }

        onProgress(totalBytes, totalBytes)
        log("extraction complete: $entries entries into $destRoot")
        entries
    }

    /**
     * Creates the hard link; **falls back to a symlink when the platform
     * denies linkat()** — Android's untrusted_app SELinux domain blocks
     * hard links for all third-party apps (verified on-device 2026-12-10:
     * EACCES from linkat in every directory). A symlink is functionally
     * equivalent for every use inside a Linux rootfs (execution, reading,
     * package scripts); only inode identity differs, which nothing in
     * Ubuntu's base system depends on for /usr/bin/perl5.38.2 etc.
     */
    private fun createHardLink(outPath: Path, target: Path, log: ((String) -> Unit)?) {
        outPath.parent?.let { Files.createDirectories(it) }
        try {
            Files.createLink(outPath, target)
        } catch (e: java.nio.file.FileAlreadyExistsException) {
            Files.deleteIfExists(outPath)
            try {
                Files.createLink(outPath, target)
            } catch (e2: Throwable) {
                symlinkFallback(outPath, target, log, e2)
            }
        } catch (e: Throwable) {
            symlinkFallback(outPath, target, log, e)
        }
    }

    private fun symlinkFallback(outPath: Path, target: Path, log: ((String) -> Unit)?, cause: Throwable) {
        // Only degrade on permission/feature denials; surface real corruption.
        val degradeable = cause is java.nio.file.AccessDeniedException ||
            cause is UnsupportedOperationException ||
            (cause is java.nio.file.FileSystemException &&
                (cause.reason?.contains("Permission") == true || cause.reason?.contains("not supported") == true ||
                    cause.message?.contains("Permission denied") == true ||
                    cause.message?.contains("Operation not supported") == true))
        if (!degradeable) throw cause
        Files.deleteIfExists(outPath)
        Files.createSymbolicLink(outPath, target)
        log?.invoke("hard link denied by platform (${cause.javaClass.simpleName}); created symlink instead for $outPath")
    }

    /** Strip leading "./" and "/" so map lookups match GNU tar link targets. */
    private fun normalize(name: String): String {
        var n = name
        while (n.startsWith("./")) n = n.substring(2)
        while (n.startsWith("/")) n = n.substring(1)
        return n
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
        // "bin -> usr/bin" link entry carries mode 0644).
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