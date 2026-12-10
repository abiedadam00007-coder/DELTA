package ai.delta.linux

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * DELTA's local Linux environment: download → verify → extract (staged) →
 * configure → test, executed once on first launch and resumable at every
 * step.
 *
 * Reliability (reworked after the first on-device extraction failure):
 *  - Extraction runs into a STAGING directory and the environment is only
 *    promoted to rootfs/ after structural verification passes.
 *  - A timestamped install log (files/delta-linux/logs/install.log) records
 *    every stage transition and every extracted entry class; the UI shows
 *    a friendly error plus a "details" view backed by this log.
 *  - Stage markers (.delta-extracted, .delta-configured) make retries
 *    resume instead of restarting from zero.
 *  - The archive is kept after success so repairs don't re-download.
 */
class LinuxRuntime private constructor(private val context: Context) {

    enum class Stage { IDLE, CHECKING, DOWNLOADING, VERIFYING, EXTRACTING, CONFIGURING, TESTING, READY, FAILED }

    data class State(
        val stage: Stage = Stage.IDLE,
        /** Overall progress 0..1 across the whole bootstrap. */
        val progress: Float = 0f,
        /** Human-readable detail (downloaded/total, speed, current action). */
        val detail: String = "",
        /** Technical error (for the details dialog / log). */
        val error: String? = null,
        /** Short user-facing explanation (shown on the error card). */
        val friendlyError: String? = null,
        val paused: Boolean = false,
    )

    data class SelfTestResult(val name: String, val passed: Boolean, val detail: String)

    data class StorageInfo(val requiredBytes: Long, val availableBytes: Long)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val env = ProotEnvironment(context)
    private val dnsForwarder = DnsForwarder()
    private val downloader = RootfsDownloader(
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var job: Job? = null

    @Volatile
    private var paused = false

    // Progress weights: download 0.05–0.60, verify 0.60–0.68,
    // extract 0.68–0.88, configure 0.88–0.96, test 0.96–1.00

    /** Starts bootstrap if the environment is not ready yet. Returns false when already READY. */
    fun start(): Boolean {
        if (_state.value.stage == Stage.READY) return false
        if (job?.isActive == true) return true
        paused = false
        job = scope.launch { pipeline() }
        return true
    }

    /** Pauses the running bootstrap; the partial download is kept for resume. */
    fun pause() {
        paused = true
        job?.cancel()
        _state.value = _state.value.copy(paused = true, detail = "Paused")
        log("bootstrap paused by user")
    }

    fun resume() {
        if (!paused) return
        paused = false
        start()
    }

    fun storageInfo(): StorageInfo = StorageInfo(
        requiredBytes = RootfsSpec.REQUIRED_BYTES,
        availableBytes = context.filesDir.usableSpace
    )

    /**
     * Starts the in-app DNS forwarder (idempotent). Called automatically by
     * the bootstrap pipeline; also called at app start when the environment
     * is already ready, so agent sessions always have guest DNS.
     */
    fun ensureDnsForwarder(): Boolean = dnsForwarder.start()

    /** True when a previously completed environment passes the quick integrity check. */
    fun isReady(): Boolean {
        val props = Properties().apply {
            if (env.stateFile.exists()) env.stateFile.inputStream().use { load(it) }
        }
        return props.getProperty("ready.spec") == RootfsSpec.SPEC_ID &&
            env.hasNativeBinaries() &&
            File(env.rootfsDir, "usr/bin/bash").exists() &&
            File(env.rootfsDir, "etc/os-release").exists()
    }

    /** Tail of the install log for the UI's "error details" view. */
    fun recentLog(lines: Int = 200): String {
        val f = env.logFile
        if (!f.exists()) return "(no log yet)"
        return runCatching {
            f.readLines().takeLast(lines).joinToString("\n")
        }.getOrDefault("(log unreadable)")
    }

    private suspend fun pipeline() = withContext(Dispatchers.IO) {
        log("=== DELTA bootstrap start (spec=${RootfsSpec.SPEC_ID}) ===")
        try {
            update(Stage.CHECKING, 0.02f, "Checking existing environment")
            if (isReady()) {
                ensureDnsForwarder()
                log("environment already ready — skipping bootstrap")
                update(Stage.READY, 1f, "Environment ready")
                return@withContext
            }

            // DNS forwarder must be up before any guest network activity.
            ensureDnsForwarder()

            update(Stage.CHECKING, 0.04f, "Installing runtime binaries")
            env.ensureNativeBinaries().getOrThrow()
            log("native binaries installed")

            // ---- DOWNLOAD (resumable) ----
            val part = File(env.downloadDir, "${RootfsSpec.FILE_NAME}.part")
            val finalArchive = File(env.downloadDir, RootfsSpec.FILE_NAME)
            if (finalArchive.exists() && finalArchive.length() == RootfsSpec.ARCHIVE_SIZE_BYTES) {
                log("archive already present (${finalArchive.length()} bytes) — skipping download")
                verifyArchive(finalArchive)
            } else {
                update(Stage.DOWNLOADING, 0.05f, "Downloading ${RootfsSpec.DISPLAY_NAME} arm64")
                log("downloading ${RootfsSpec.DOWNLOAD_URL}")
                downloader.download(part) { p ->
                    val frac = 0.05f + 0.55f * p.fraction
                    val speed = if (p.bytesPerSecond > 0) formatSpeed(p.bytesPerSecond) else ""
                    update(
                        Stage.DOWNLOADING, frac,
                        "${formatBytes(p.downloadedBytes)} / ${formatBytes(p.totalBytes)}" +
                            if (speed.isNotEmpty()) "  •  $speed" else "",
                        paused = paused
                    )
                }
                if (part.length() < RootfsSpec.ARCHIVE_SIZE_BYTES) {
                    throw IllegalStateException("Incomplete archive: ${part.length()} bytes")
                }
                log("download complete (${part.length()} bytes)")

                // ---- VERIFY ----
                update(Stage.VERIFYING, 0.62f, "Verifying SHA-256 checksum")
                verifyArchive(part)
                part.renameTo(finalArchive)
                log("checksum verified; archive finalized")
            }

            // ---- EXTRACT (staged, resumable) ----
            extractStaged(finalArchive)

            // ---- CONFIGURE (resumable) ----
            configureStage()

            // ---- TEST ----
            update(Stage.TESTING, 0.96f, "Running environment self-tests")
            log("running self-tests")
            val tests = runSelfTests()
            tests.forEach { log("self-test ${it.name}: ${if (it.passed) "PASS" else "FAIL"} — ${it.detail}") }
            val failed = tests.filter { !it.passed }
            if (failed.isNotEmpty()) {
                throw StageAwareException(
                    Stage.TESTING,
                    "Self-tests failed: " + failed.joinToString { "${it.name}: ${it.detail}" }
                )
            }

            markReady()
            log("=== bootstrap complete: environment READY ===")
            update(Stage.READY, 1f, "Environment ready — ${RootfsSpec.DISPLAY_NAME}")
        } catch (ce: CancellationException) {
            if (paused) {
                _state.value = _state.value.copy(paused = true)
            }
            throw ce
        } catch (t: Throwable) {
            val stage = (t as? StageAwareException)?.stage ?: _state.value.stage
            log("BOOTSTRAP FAILED at ${stage}: ${t.message}")
            runCatching { t.printStackTrace().also { log(it.toString()) } }
            update(
                stage = Stage.FAILED,
                progress = _state.value.progress,
                detail = "Setup failed",
                error = "${t.javaClass.simpleName}: ${t.message}",
                friendlyError = friendlyMessageFor(stage, t)
            )
        }
    }

    /** SHA-256 verification against the pinned official checksum. */
    private fun verifyArchive(archive: File) {
        update(Stage.VERIFYING, 0.62f, "Verifying SHA-256 checksum")
        val verification = ChecksumVerifier.verify(archive, RootfsSpec.SHA256)
        log("sha256 expected=${verification.expected} actual=${verification.actual} match=${verification.matches}")
        if (!verification.matches) {
            archive.delete()
            throw StageAwareException(Stage.VERIFYING, "Checksum mismatch! expected ${verification.expected}, got ${verification.actual}")
        }
    }

    /**
     * Extracts into rootfs.staging, verifies structure, then promotes.
     * Skipped when a previously completed extraction marker exists.
     */
    private suspend fun extractStaged(archive: File) {
        val completeMarker = File(env.rootfsDir, ".delta-extracted")
        if (completeMarker.exists() && File(env.rootfsDir, "usr/bin/bash").exists()) {
            log("rootfs already extracted (marker present) — skipping")
            return
        }
        update(Stage.EXTRACTING, 0.70f, "Extracting rootfs")
        val staging = File(env.baseDir, "rootfs.staging")
        staging.deleteRecursively()
        staging.mkdirs()
        log("extracting to staging: $staging")

        val entries = try {
            RootfsExtractor.extract(archive, staging,
                onProgress = { done, total ->
                    val frac = if (total > 0) done.toFloat() / total else 0f
                    update(Stage.EXTRACTING, 0.70f + 0.18f * frac, "Extracting rootfs (${(frac * 100).toInt()}%)")
                },
                onLog = { log("extract: $it") }
            )
        } catch (e: RootfsExtractor.ExtractionException) {
            log("extraction error at entry '${e.failedEntry}': ${e.message}")
            staging.deleteRecursively()
            throw StageAwareException(Stage.EXTRACTING, e.message ?: "extraction failed", e)
        }
        log("staging extraction done: $entries entries")

        // Structural verification before promoting.
        verifyStaging(staging)

        // Atomic-ish promotion: old rootfs → .old, staging → rootfs.
        val old = File(env.baseDir, "rootfs.old")
        old.deleteRecursively()
        if (env.rootfsDir.exists()) {
            if (!env.rootfsDir.renameTo(old)) {
                throw StageAwareException(Stage.EXTRACTING, "Could not rotate the previous rootfs")
            }
        }
        if (!staging.renameTo(env.rootfsDir)) {
            // Rollback attempt.
            if (old.exists()) old.renameTo(env.rootfsDir)
            throw StageAwareException(Stage.EXTRACTING, "Could not promote the staged rootfs")
        }
        old.deleteRecursively()
        completeMarker.writeText("${RootfsSpec.SPEC_ID}\nentries=$entries\nat=${System.currentTimeMillis()}\n")
        log("rootfs promoted; marker written")
    }

    private fun verifyStaging(staging: File) {
        val bash = File(staging, "usr/bin/bash")
        if (!bash.exists()) throw StageAwareException(Stage.EXTRACTING, "Staged rootfs lacks /usr/bin/bash")
        val osRelease = File(staging, "etc/os-release")
        if (!osRelease.exists() || !osRelease.readText().contains("Ubuntu 24.04")) {
            throw StageAwareException(Stage.EXTRACTING, "Staged rootfs is not Ubuntu 24.04")
        }
        // The hard-link pairs that broke the first on-device run. On Android
        // the untrusted_app SELinux domain denies linkat(), so the extractor
        // falls back to symlinks — accept either representation.
        val perl = File(staging, "usr/bin/perl")
        val perlLink = File(staging, "usr/bin/perl5.38.2")
        if (!perl.exists() || !perlLink.exists()) {
            throw StageAwareException(Stage.EXTRACTING, "perl extraction incomplete")
        }
        val inoA = Files.getAttribute(perl.toPath(), "unix:ino")
        val inoB = Files.getAttribute(perlLink.toPath(), "unix:ino")
        if (inoA != inoB) {
            val target = runCatching { Files.readSymbolicLink(perlLink.toPath()).toString() }.getOrNull()
            if (target == null || !target.endsWith("perl")) {
                throw StageAwareException(Stage.EXTRACTING, "perl hard link/symlink not preserved")
            }
            log("perl5.38.2 is a symlink fallback (platform denies hard links) — OK")
        }
        log("staging verified: bash+os-release+perl-inode OK")
    }

    private fun configureStage() {
        val marker = File(env.rootfsDir, ".delta-configured")
        if (marker.exists()) {
            log("configuration already applied (marker present) — skipping apt stage")
            return
        }
        update(Stage.CONFIGURING, 0.89f, "Configuring environment")
        log("configuring: dns hook + resolv.conf + apt base packages")
        // DNS hook + fail-fast resolv.conf (guest getaddrinfo → in-app
        // forwarder → Android netd; outbound :53 is blocked on Android).
        env.ensureDnsHook().getOrThrow()
        // Many mobile networks have no IPv6 route; make apt prefer IPv4.
        File(env.rootfsDir, "etc/apt/apt.conf.d/99delta").apply {
            parentFile?.mkdirs()
            writeText("Acquire::ForceIPv4 \"true\";\n")
        }
        val pkgList = RootfsSpec.BASE_PACKAGES.joinToString(" ")
        val result = env.runShell(
            "export DEBIAN_FRONTEND=noninteractive; " +
                "apt-get update -qq && apt-get install -y -qq --no-install-recommends $pkgList",
            timeoutSeconds = 1800
        )
        log("apt stage exit=${result.exitCode}: ${result.output.takeLast(500)}")
        if (result.exitCode != 0) {
            // Non-fatal: the base system works; record a warning.
            _state.value = _state.value.copy(
                detail = "Configured with warnings (package install exit ${result.exitCode})"
            )
        } else {
            marker.writeText("at=${System.currentTimeMillis()}\n")
        }
    }

    /**
     * Real execution tests — these decide whether Phase 1 is complete.
     * Runs inside the actual PRoot guest, not a simulation.
     */
    suspend fun runSelfTests(): List<SelfTestResult> = withContext(Dispatchers.IO) {
        val results = mutableListOf<SelfTestResult>()
        fun test(name: String, block: () -> Pair<Boolean, String>) {
            val (ok, detail) = runCatching(block).getOrElse { false to (it.message ?: "error") }
            results.add(SelfTestResult(name, ok, detail))
        }

        test("kernel-arch") {
            val r = env.runShell("uname -m")
            ((r.output.trim() == "aarch64") to "uname -m → ${r.output.trim()}")
        }
        test("distribution") {
            val r = env.runShell("cat /etc/os-release")
            val pretty = r.output.lineSequence().firstOrNull { it.startsWith("PRETTY_NAME") } ?: "?"
            (r.output.contains("Ubuntu 24.04") to pretty)
        }
        test("shell-exec") {
            val r = env.runShell("echo DELTA_ENV_OK_\$((6*7))")
            (r.output.contains("DELTA_ENV_OK_42") to "bash executed arithmetic")
        }
        test("filesystem-rw") {
            val r = env.runShell("echo persistent > /root/.delta_test && cat /root/.delta_test && rm /root/.delta_test")
            (r.output.contains("persistent") to "write+read /root")
        }
        test("proc-mount") {
            val r = env.runShell("test -d /proc && echo PROC_OK")
            (r.output.contains("PROC_OK") to "/proc available")
        }
        test("package-manager") {
            val r = env.runShell("apt-get --version | head -1")
            (r.output.contains("apt") to r.output.trim())
        }
        test("network") {
            val r = env.runShell("curl -sI --max-time 20 https://cdimage.ubuntu.com/ | head -1")
            val ok = r.output.contains("HTTP")
            (ok to r.output.trim().ifEmpty { "no HTTP response" })
        }
        test("dns-resolution") {
            // getent would bypass the LD_PRELOAD hook (nss does raw DNS);
            // curl goes through getaddrinfo → hook → in-app forwarder.
            val r = env.runShell("curl -sI --max-time 20 https://registry.npmjs.org | head -1")
            val ok = r.output.contains("HTTP")
            (ok to "curl→npm registry: ${r.output.trim().ifEmpty { "no HTTP response" }}")
        }
        test("pty") {
            val r = env.runShell("script -qfc 'tty' /dev/null | tr -d '\\r'")
            val ok = r.output.contains("/dev/pts/")
            (ok to "script(1) allocated ${r.output.trim()}")
        }
        test("sdcard-bind") {
            val r = env.runShell("test -d /sdcard && echo SD_OK")
            (r.output.contains("SD_OK") to "shared storage visible")
        }
        results
    }

    /**
     * Full repair: rebuild rootfs + staging from the kept archive (or
     * re-download if missing), keep user home, re-verify everything.
     */
    fun repair(): Boolean {
        if (job?.isActive == true) return false
        log("repair requested: cleaning rootfs/staging/markers (home kept)")
        env.stateFile.delete()
        File(env.rootfsDir, ".delta-extracted").delete()
        File(env.rootfsDir, ".delta-configured").delete()
        File(env.baseDir, "rootfs.staging").deleteRecursively()
        env.wipeRootfs()
        _state.value = State()
        return start()
    }

    /**
     * Clean a failed install: removes staging/partial rootfs and markers but
     * keeps the downloaded archive and user home, so the next start()
     * resumes from the archive without re-downloading.
     */
    fun cleanFailedInstall() {
        log("clean failed install requested")
        File(env.baseDir, "rootfs.staging").deleteRecursively()
        File(env.baseDir, "rootfs.old").deleteRecursively()
        env.wipeRootfs()
        File(env.rootfsDir, ".delta-extracted").delete()
        File(env.rootfsDir, ".delta-configured").delete()
        env.stateFile.delete()
        _state.value = State()
    }

    private fun markReady() {
        val props = Properties()
        props.setProperty("ready.spec", RootfsSpec.SPEC_ID)
        props.setProperty("ready.at", "${System.currentTimeMillis()}")
        env.stateFile.outputStream().use { props.store(it, "DELTA environment state") }
    }

    private fun update(
        stage: Stage,
        progress: Float,
        detail: String,
        error: String? = null,
        friendlyError: String? = null,
        paused: Boolean = false
    ) {
        _state.value = State(stage, progress.coerceIn(0f, 1f), detail, error, friendlyError, paused)
    }

    private fun friendlyMessageFor(stage: Stage, t: Throwable): String {
        val res = when (stage) {
            Stage.DOWNLOADING -> "The Linux environment couldn't be downloaded. Check your internet connection, then retry — the download resumes where it stopped."
            Stage.VERIFYING -> "The downloaded package failed its integrity check and was discarded. Retry — DELTA will download a fresh copy."
            Stage.EXTRACTING -> "The installation package couldn't be unpacked. Auto-repair rebuilds the environment from the downloaded package."
            Stage.CONFIGURING -> "Part of the environment setup didn't finish. Retry, or run auto-repair for a clean rebuild."
            Stage.TESTING -> "The environment was installed but didn't pass all runtime checks. See details, then retry or run auto-repair."
            else -> "Setup didn't complete. See details, then retry or run auto-repair."
        }
        return res
    }

    private class StageAwareException(val stage: Stage, message: String, cause: Throwable? = null) : Exception(message, cause)

    private val logFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private fun log(line: String) {
        runCatching {
            env.logFile.parentFile?.mkdirs()
            env.logFile.appendText("${logFormat.format(Date())} $line\n")
        }
    }

    companion object {
        @Volatile
        private var instance: LinuxRuntime? = null

        fun getInstance(context: Context): LinuxRuntime =
            instance ?: synchronized(this) {
                instance ?: LinuxRuntime(context.applicationContext).also { instance = it }
            }

        fun formatBytes(bytes: Long): String = when {
            bytes >= 1_073_741_824 -> String.format("%.2f GB", bytes / 1_073_741_824.0)
            bytes >= 1_048_576 -> String.format("%.1f MB", bytes / 1_048_576.0)
            bytes >= 1024 -> String.format("%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }

        fun formatSpeed(bytesPerSecond: Double): String = "${formatBytes(bytesPerSecond.toLong())}/s"
    }
}