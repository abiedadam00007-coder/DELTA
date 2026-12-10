package ai.delta.linux

import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFileAttributes

class RootfsExtractorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun buildArchive(target: File, block: TarArchiveOutputStream.() -> Unit) {
        target.outputStream().use { out ->
            GzipCompressorOutputStream(out).use { gzip ->
                TarArchiveOutputStream(gzip).use { tar ->
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    block(tar)
                }
            }
        }
    }

    private fun TarArchiveOutputStream.fileEntry(name: String, content: String, mode: Int = 0b110_100_100) {
        val bytes = content.toByteArray()
        val entry = TarArchiveEntry(name)
        entry.size = bytes.size.toLong()
        entry.mode = mode
        putArchiveEntry(entry)
        write(bytes)
        closeArchiveEntry()
    }

    private fun TarArchiveOutputStream.dirEntry(name: String, mode: Int = 0b111_101_101) {
        val entry = TarArchiveEntry(name)
        entry.mode = mode
        putArchiveEntry(entry)
        closeArchiveEntry()
    }

    private fun TarArchiveOutputStream.symlinkEntry(name: String, target: String) {
        val entry = TarArchiveEntry(name, '2'.code.toByte()) // LF_SYMLINK
        entry.linkName = target
        putArchiveEntry(entry)
        closeArchiveEntry()
    }

    @Test
    fun `extracts files directories and symlinks with permissions`() = runBlocking {
        val archive = tmp.newFile("rootfs.tar.gz")
        buildArchive(archive) {
            dirEntry("usr/")
            dirEntry("usr/bin/")
            fileEntry("usr/bin/hello", "#!/bin/sh\necho hi\n", 0b111_101_101)
            fileEntry("usr/share/readme", "DELTA test rootfs", 0b110_100_100)
            symlinkEntry("bin", "usr/bin")
        }

        val dest = tmp.newFolder("out")
        val entries = RootfsExtractor.extract(archive, dest, onProgress = { _, _ -> })

        // usr/ + usr/bin/ + hello + readme + bin symlink = 5
        assertEquals(5, entries)
        val hello = File(dest, "usr/bin/hello")
        assertTrue(hello.exists())
        assertEquals("#!/bin/sh\necho hi\n", hello.readText())
        val attrs = Files.readAttributes(hello.toPath(), PosixFileAttributes::class.java)
        assertTrue(attrs.permissions().toString().contains("OWNER_EXECUTE"))
        assertTrue(attrs.permissions().toString().contains("OTHERS_EXECUTE"))

        val binLink = Files.readSymbolicLink(dest.toPath().resolve("bin"))
        assertEquals("usr/bin", binLink.toString())
    }

    @Test
    fun `skips device nodes gracefully`() = runBlocking {
        val archive = tmp.newFile("withdev.tar.gz")
        buildArchive(archive) {
            dirEntry("dev/")
            val dev = TarArchiveEntry("dev/null", '3'.code.toByte()) // LF_CHARDEV
            dev.mode = 0b110_101_101
            dev.devMajor = 1
            dev.devMinor = 3
            putArchiveEntry(dev)
            closeArchiveEntry()
            fileEntry("etc/hostname", "delta\n")
        }

        val dest = tmp.newFolder("out2")
        RootfsExtractor.extract(archive, dest, onProgress = { _, _ -> })
        assertTrue(File(dest, "etc/hostname").exists())
        // No device node was created (extraction runs without root).
        assertTrue(!File(dest, "dev/null").exists())
    }
}