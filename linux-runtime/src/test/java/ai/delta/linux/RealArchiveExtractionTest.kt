package ai.delta.linux

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/**
 * Extracts the REAL official Ubuntu 24.04.5 arm64 archive (not a synthetic
 * one) and verifies every tricky entry — especially the perl/perl5.38.2 and
 * uncompress/gunzip hard-link pairs that broke the first on-device run.
 *
 * Skipped unless DELTA_TEST_ARCHIVE points at the tarball, so CI stays
 * lightweight; run locally with:
 *   DELTA_TEST_ARCHIVE=/path/to/ubuntu-base-24.04.5-base-arm64.tar.gz \
 *     ./gradlew :linux-runtime:testDebugUnitTest
 */
class RealArchiveExtractionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `extracts official ubuntu archive completely`() = runBlocking {
        val archivePath = System.getenv("DELTA_TEST_ARCHIVE")
        assumeTrue("set DELTA_TEST_ARCHIVE to run", archivePath != null && File(archivePath).exists())
        val archive = File(archivePath!!)
        assumeTrue(archive.length() > 1_000_000)

        val dest = tmp.newFolder("real-out")
        val entries = RootfsExtractor.extract(archive, dest, onProgress = { _, _ -> })

        // The official archive has 3413 entries (verified 2026-12-10).
        assertEquals(3413, entries)

        // --- the perl hard-link pair (the on-device failure) ---
        val perl = File(dest, "usr/bin/perl")
        val perl5382 = File(dest, "usr/bin/perl5.38.2")
        assertTrue("usr/bin/perl must exist", perl.exists())
        assertTrue("usr/bin/perl5.38.2 must exist", perl5382.exists())
        assertSameFile(perl, perl5382)

        // --- the uncompress/gunzip hard-link pair ---
        val uncompress = File(dest, "usr/bin/uncompress")
        val gunzip = File(dest, "usr/bin/gunzip")
        assertTrue(uncompress.exists())
        assertTrue(gunzip.exists())
        assertSameFile(uncompress, gunzip)

        // --- merged-/usr symlink ---
        val binLink = Files.readSymbolicLink(dest.toPath().resolve("bin"))
        assertEquals("usr/bin", binLink.toString())

        // --- permissions & readability spot checks ---
        val bash = File(dest, "usr/bin/bash")
        assertTrue("bash must be executable", bash.canExecute())
        val osRelease = File(dest, "etc/os-release")
        assertTrue(osRelease.readText().contains("Ubuntu 24.04"))
        val etcPasswd = File(dest, "etc/passwd")
        assertTrue(etcPasswd.readText().contains("root:"))

        // --- no empty placeholder where a real binary belongs ---
        assertTrue("perl binary must not be an empty placeholder", perl.length() > 100_000)
    }

    /**
     * True hard link (same inode) when the platform allows linkat(), or the
     * Android-mandated symlink fallback pointing at the same target.
     */
    private fun assertSameFile(a: File, b: File) {
        val inoA = Files.getAttribute(a.toPath(), "unix:ino") as Long
        val inoB = Files.getAttribute(b.toPath(), "unix:ino") as Long
        if (inoA == inoB) return
        val target = Files.readSymbolicLink(b.toPath()).toString()
        assertEquals("symlink fallback must point at the same file", a.name, File(target).name)
    }
}