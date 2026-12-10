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
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * DELTA's local Linux environment: download → verify → extract → configure
 * → test, executed once on first launch and resumable at every step.
 *
 * The environment is REAL: commands run through PRoot on an Ubuntu 24.04.5
 * arm64 rootfs verified against the official SHA-256, with a persistent
 * home that survives app updates, reinstalls and environment repairs.
 */
class LinuxRuntime private constructor(private val context: Context) {

    enum class Stage { IDLE, CHECKING, DOWNLOADING, VERIFYING, EXTRACTING, CONFIGURING, TESTING, READY, FAILED }

    data class State(
        val stage: Stage = Stage.IDLE,
        /** Overall progress 0..1 across the whole bootstrap. */
        val progress: Float = 0f,
        /** Human-readable detail (downloaded/total, speed, current action). */
        val detail: String = "",
        val error: String? = null,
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

    // ---- progress weights -------------------------------------------------
    // download 0.05–0.60, verify 0.60–0.68, extract 0.68–0.88,
    // configure 0.88–0.96, test 0.96–1.00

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

    private suspend fun pipeline() = withContext(Dispatchers.IO) {
        try {
            update(Stage.CHECKING, 0.02f, "Checking existing environment")
            if (isReady()) {
                ensureDnsForwarder()
                update(Stage.READY, 1f, "Environment ready")
                return@withContext
            }

            // DNS forwarder must be up before any guest network activity.
            ensureDnsForwarder()

            update(Stage.CHECKING, 0.04f, "Installing runtime binaries")
            env.ensureNativeBinaries().getOrThrow()

            // ---- DOWNLOAD ----
            val part = File(env.downloadDir, "${RootfsSpec.FILE_NAME}.part")
            update(Stage.DOWNLOADING, 0.05f, "Downloading ${RootfsSpec.DISPLAY_NAME} arm64")
            val archive = downloader.download(part) { p ->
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

            // ---- VERIFY ----
            update(Stage.VERIFYING, 0.62f, "Verifying SHA-256 checksum")
            val verification = withContext(Dispatchers.IO) { ChecksumVerifier.verify(archive, RootfsSpec.SHA256) }
            if (!verification.matches) {
                archive.delete()
                throw IllegalStateException("Checksum mismatch! expected ${verification.expected}, got ${verification.actual}")
            }

            // ---- EXTRACT ----
            update(Stage.EXTRACTING, 0.70f, "Extracting rootfs")
            env.wipeRootfs()
            val entries = RootfsExtractor.extract(archive, env.rootfsDir) { done, total ->
                val frac = if (total > 0) done.toFloat() / total else 0f
                update(Stage.EXTRACTING, 0.70f + 0.18f * frac, "Extracting rootfs (${(frac * 100).toInt()}%)")
            }
            archive.delete() // no longer needed; saves ~30 MB

            // ---- CONFIGURE ----
            update(Stage.CONFIGURING, 0.89f, "Configuring environment")
            configure()

            // ---- TEST ----
            update(Stage.TESTING, 0.96f, "Running environment self-tests")
            val tests = runSelfTests()
            val failed = tests.filter { !it.passed }
            if (failed.isNotEmpty()) {
                throw IllegalStateException("Self-tests failed: " + failed.joinToString { "${it.name}: ${it.detail}" })
            }

            markReady()
            update(Stage.READY, 1f, "Environment ready — ${RootfsSpec.DISPLAY_NAME}")
        } catch (ce: CancellationException) {
            // Pause(): keep the partial state; resume() restarts the pipeline.
            if (paused) {
                _state.value = _state.value.copy(paused = true)
            }
            throw ce
        } catch (t: Throwable) {
            update(Stage.FAILED, _state.value.progress, "Setup failed", error = t.message ?: t.toString())
        }
    }

    private fun configure() {
        // DNS hook + fail-fast resolv.conf (guest getaddrinfo → in-app
        // forwarder → Android netd; outbound :53 is blocked on Android).
        env.ensureDnsHook().getOrThrow()
        // Many mobile networks have no IPv6 route; make apt prefer IPv4 so
        // archive fetches don't stall on unreachable AAAA addresses.
        File(env.rootfsDir, "etc/apt/apt.conf.d/99delta").apply {
            parentFile?.mkdirs()
            writeText("Acquire::ForceIPv4 \"true\";\n")
        }
        // Base tooling incl. util-linux (script → real PTY for terminals).
        val pkgList = RootfsSpec.BASE_PACKAGES.joinToString(" ")
        val result = env.runShell(
            "export DEBIAN_FRONTEND=noninteractive; " +
                "apt-get update -qq && apt-get install -y -qq --no-install-recommends $pkgList",
            timeoutSeconds = 900
        )
        if (result.exitCode != 0) {
            // Not fatal: the base system works; agents can be installed later
            // once connectivity is confirmed. Record for the UI.
            _state.value = _state.value.copy(
                detail = "Configured with warnings (package install skipped: ${result.exitCode})"
            )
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

    /** Full repair: rebuild rootfs + binaries, keep user home and re-verify. */
    fun repair(): Boolean {
        if (job?.isActive == true) return false
        env.stateFile.delete()
        _state.value = State()
        return start()
    }

    private fun markReady() {
        val props = Properties()
        props.setProperty("ready.spec", RootfsSpec.SPEC_ID)
        props.setProperty("ready.at", "${System.currentTimeMillis()}")
        env.stateFile.outputStream().use { props.store(it, "DELTA environment state") }
    }

    private fun update(stage: Stage, progress: Float, detail: String, error: String? = null, paused: Boolean = false) {
        _state.value = State(stage, progress.coerceIn(0f, 1f), detail, error, paused)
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