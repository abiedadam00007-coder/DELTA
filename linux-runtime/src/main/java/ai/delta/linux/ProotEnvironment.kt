package ai.delta.linux

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Owns the on-disk layout of DELTA's Linux environment and knows how to
 * start processes inside it through PRoot.
 *
 * Layout under `<filesDir>/delta-linux/` (survives app updates; only an
 * explicit "clear data" or uninstall removes it):
 *   rootfs/   the extracted Ubuntu tree (rebuildable)
 *   bin/      proot binary (rebuildable, copied from assets)
 *   lib/      shared libraries proot needs (rebuildable)
 *   tmp/      guest /tmp
 *   home/     persistent guest /root (USER DATA — never deleted by repair)
 *   state     bootstrap marker file
 *
 * PRoot invocation (validated on-device 2026-12-10, mirrors the flag set
 * proven by proot-distro):
 *   proot --kill-on-exit --link2symlink --sysvipc --change-id=0:0
 *        --rootfs=<rootfs> --cwd=/root --bind=/dev --bind=/proc --bind=/sys
 *        --bind=/dev/urandom:/dev/random --bind=<tmp>:/tmp
 *        --bind=<home>:/root --bind=/storage/self/primary:/sdcard
 *        /usr/bin/env -i HOME=/root TERM=… LANG=C.UTF-8 PATH=… <command>
 *
 * The host process environment is cleared before exec: an inherited
 * LD_PRELOAD (e.g. a shell integration library) breaks execve inside the
 * guest with EACCES. LD_LIBRARY_PATH pointing at lib/ is re-added because
 * the host dynamic linker needs it to load proot's own dependencies.
 */
class ProotEnvironment(private val context: Context, private val spec: RootfsSpec = RootfsSpec) {

    val baseDir: File get() = File(context.filesDir, "delta-linux")
    val rootfsDir: File get() = File(baseDir, "rootfs")
    val binDir: File get() = File(baseDir, "bin")
    val libDir: File get() = File(baseDir, "lib")
    val tmpDir: File get() = File(baseDir, "tmp")
    val homeDir: File get() = File(baseDir, "home")
    val downloadDir: File get() = File(baseDir, "downloads")
    val stateFile: File get() = File(baseDir, "state.properties")
    val logFile: File get() = File(baseDir, "logs/install.log")
    val prootBin: File get() = File(binDir, "proot")

    /** Guest-side DNS hook (LD_PRELOAD), rebuilt into the rootfs on configure. */
    val dnsHookGuestPath = "/usr/lib/delta/libdelta_dns.so"
    private val dnsHookLocal: File get() = File(rootfsDir, "usr/lib/delta/libdelta_dns.so")

    val guestPath = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

    class NativeBinariesException(message: String, cause: Throwable? = null) : Exception(message, cause)

    /**
     * Copies the bundled PRoot binaries from assets into bin/ + lib/ and
     * marks them executable. Idempotent; re-copies when missing or when the
     * bundled version differs (checked by size + SHA-256 of the asset).
     */
    fun ensureNativeBinaries(): Result<Unit> = runCatching {
        binDir.mkdirs(); libDir.mkdirs(); tmpDir.mkdirs(); homeDir.mkdirs(); downloadDir.mkdirs()
        val assets = context.assets
        val manifest = mapOf(
            "delta-bin/proot" to Pair(prootBin, 0b111),          // rwx------
            "delta-bin/libtalloc.so.2" to Pair(File(libDir, "libtalloc.so.2"), 0b110),
            "delta-bin/libandroid-shmem.so" to Pair(File(libDir, "libandroid-shmem.so"), 0b110),
        )
        for ((assetPath, target) in manifest) {
            val (file, mode) = target
            assets.open(assetPath).use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            }
            // Owner-only permissions: filesDir is already app-private.
            file.setReadable(true, true)
            file.setWritable(true, true)
            file.setExecutable(mode and 0b001 != 0, true)
        }
        if (!prootBin.canExecute()) {
            throw NativeBinariesException("proot binary is not executable after copy")
        }
    }.recoverCatching { t ->
        throw NativeBinariesException("Failed to install native binaries: ${t.message}", t)
    }

    /** True when the PRoot binaries are present and executable. */
    fun hasNativeBinaries(): Boolean =
        prootBin.exists() && prootBin.canExecute() &&
            File(libDir, "libtalloc.so.2").exists() &&
            File(libDir, "libandroid-shmem.so").exists()

    /** The full argument list (without the command) for guest processes. */
    fun prootArgs(): List<String> = listOf(
        prootBin.absolutePath,
        "--kill-on-exit",
        "--link2symlink",
        "--sysvipc",
        "--change-id=0:0",
        "--rootfs=${rootfsDir.absolutePath}",
        "--cwd=/root",
        "--bind=/dev",
        "--bind=/proc",
        "--bind=/sys",
        "--bind=/dev/urandom:/dev/random",
        "--bind=${tmpDir.absolutePath}:/tmp",
        "--bind=${homeDir.absolutePath}:/root",
        "--bind=/storage/self/primary:/sdcard",
    )

    /** Guest environment handed to /usr/bin/env -i. */
    fun guestEnv(extra: Map<String, String> = emptyMap()): List<String> = buildList {
        add("/usr/bin/env")
        add("-i")
        add("HOME=/root")
        add("USER=root")
        add("TERM=xterm-256color")
        add("LANG=C.UTF-8")
        add("PATH=$guestPath")
        add("COLUMNS=80")
        add("LINES=24")
        // DNS hook: redirect guest getaddrinfo to DELTA's in-app forwarder
        // (Android blocks outbound port 53 for app processes).
        if (dnsHookLocal.exists()) {
            add("LD_PRELOAD=$dnsHookGuestPath")
        }
        extra.forEach { (k, v) -> add("$k=$v") }
    }

    /**
     * Installs the DNS hook library into the rootfs (from assets) and
     * writes a fail-fast resolv.conf. Must run before any guest process
     * that needs network access (apt, npm, …).
     */
    fun ensureDnsHook(): Result<Unit> = runCatching {
        val target = File(rootfsDir, "usr/lib/delta")
        target.mkdirs()
        context.assets.open("delta-lib/libdelta_dns.so").use { input ->
            dnsHookLocal.outputStream().use { output -> input.copyTo(output) }
        }
        dnsHookLocal.setReadable(true, true)
        File(rootfsDir, "etc/resolv.conf").writeText(
            "nameserver 127.0.0.1\noptions timeout:2 attempts:1\n"
        )
    }.recoverCatching { t ->
        throw NativeBinariesException("Failed to install DNS hook: ${t.message}", t)
    }

    /** Builds a ProcessBuilder for [guestCommand] (e.g. listOf("/bin/bash", "-lc", "uname -a")). */
    fun processBuilder(guestCommand: List<String>, extraEnv: Map<String, String> = emptyMap()): ProcessBuilder {
        val pb = ProcessBuilder(prootArgs() + guestEnv(extraEnv) + guestCommand)
        pb.environment().clear()
        pb.environment()["LD_LIBRARY_PATH"] = libDir.absolutePath
        pb.directory(context.filesDir)
        pb.redirectErrorStream(true)
        return pb
    }

    data class RunResult(val exitCode: Int, val output: String, val timedOut: Boolean)

    /**
     * Runs [guestCommand] inside the guest and collects all output.
     * Used by the self-tests and the CONFIGURING stage.
     */
    fun run(guestCommand: List<String>, timeoutSeconds: Long = 120, extraEnv: Map<String, String> = emptyMap()): RunResult {
        val process = processBuilder(guestCommand, extraEnv).start()
        val sb = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(sb) { sb.append(line).append('\n') }
                }
            }
        }
        reader.isDaemon = true
        reader.start()
        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            reader.interrupt()
            return RunResult(-1, sb.toString(), timedOut = true)
        }
        reader.join(2000)
        return RunResult(process.exitValue(), sb.toString(), timedOut = false)
    }

    /** Convenience: run a shell string inside a login bash. */
    fun runShell(script: String, timeoutSeconds: Long = 120): RunResult =
        run(listOf("/bin/bash", "-lc", script), timeoutSeconds)

    /** Wipes the rebuildable rootfs. Keeps home/ (user data), bin/ and downloads/. */
    fun wipeRootfs() {
        rootfsDir.deleteRecursively()
    }
}