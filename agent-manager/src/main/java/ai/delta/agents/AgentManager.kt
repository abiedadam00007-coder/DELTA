package ai.delta.agents

import android.content.Context
import ai.delta.linux.LinuxRuntime
import ai.delta.linux.ProotEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/**
 * Phase 2 core: install, run, update and remove real CLI coding agents
 * (Claude Code, Codex, OpenCode) inside the local Linux runtime.
 *
 * Rules enforced here:
 *  - An agent is only reported INSTALLED after its binary actually executes
 *    inside the rootfs and prints a version (`<agent> --version`).
 *  - Node.js is bootstrapped from NodeSource when the rootfs lacks it.
 *  - Each agent keeps isolated native config (~/.claude, ~/.codex,
 *    ~/.config/opencode) inside the persistent home.
 *  - Multiple agents may run concurrently; every launch is a tracked
 *    process with CPU/RAM sampling for the UI.
 *  - Installed versions are persisted for fast startup but always
 *    re-verified by execution on refresh.
 */
class AgentManager private constructor(private val context: Context) {

    enum class InstallState { NOT_INSTALLED, INSTALLING, INSTALLED, UPDATING, FAILED }

    data class AgentStatus(
        val id: AgentId,
        val installState: InstallState = InstallState.NOT_INSTALLED,
        val version: String? = null,
        /** Human-readable progress/result detail for the UI. */
        val detail: String = "",
        val error: String? = null,
        val running: Boolean = false,
        val cpuPercent: Double? = null,
        val rssMb: Double? = null
    )

    class AgentException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val env = ProotEnvironment(context)
    private val installMutex = Mutex()

    private val _statuses = MutableStateFlow(
        AgentId.entries.associateWith { AgentStatus(it) }
    )
    val statuses: StateFlow<Map<AgentId, AgentStatus>> = _statuses.asStateFlow()

    private val runningProcesses = ConcurrentHashMap<AgentId, Process>()
    private val stateFile = File(context.filesDir, "delta-agents/installed.properties").apply {
        parentFile?.mkdirs()
    }

    // ---- lifecycle ------------------------------------------------------------

    /**
     * Re-checks every agent by executing its version command inside the
     * guest. Called on app start; marks INSTALLED only on real success.
     */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        val persisted = loadPersisted()
        for (agent in AgentId.entries) {
            val result = runCatching { env.runShell(agent.versionCommand, timeoutSeconds = 60) }
            val output = result.getOrNull()
            val installed = output != null && output.exitCode == 0 &&
                output.output.isNotBlank() && !output.output.contains("not found")
            _statuses.update { map ->
                map + (agent to AgentStatus(
                    id = agent,
                    installState = if (installed) InstallState.INSTALLED else InstallState.NOT_INSTALLED,
                    version = if (installed) extractVersion(output!!.output) else persisted[agent.name],
                    detail = if (installed) "verified by execution" else ""
                ))
            }
        }
    }

    /**
     * Installs [agent] via npm inside the rootfs and verifies it executes.
     * Serialized per whole manager (npm global installs must not overlap).
     */
    suspend fun install(agent: AgentId): Result<String> {
        return installMutex.withLock {
            withContext(Dispatchers.IO) {
                mutate(agent) { it.copy(installState = InstallState.INSTALLING, detail = "Preparing Node.js…", error = null) }
                try {
                    if (!LinuxRuntime.getInstance(context).isReady()) {
                        throw AgentException("Linux environment is not ready")
                    }
                    ensureNode()
                    mutate(agent) { it.copy(detail = "npm install -g ${agent.npmPackage}…") }
                    var install = env.runShell(
                        "npm install -g ${agent.npmPackage} --no-fund --no-audit",
                        timeoutSeconds = 1800
                    )
                    if (install.exitCode != 0) {
                        throw AgentException("npm install failed (${install.exitCode}): ${install.output.takeLast(400)}")
                    }
                    var version = verifyInstalled(agent)
                    // Some npm versions (supply-chain hardening) skip package
                    // install scripts unless explicitly allowed; retry once.
                    if (version.isBlank() || install.output.contains("allow-scripts")) {
                        val retry = env.runShell(
                            "npm install -g --allow-scripts=${agent.npmPackage} ${agent.npmPackage} --no-fund --no-audit" +
                                " || npm config set allow-scripts=${agent.npmPackage} --location=user" +
                                " && npm install -g ${agent.npmPackage} --no-fund --no-audit",
                            timeoutSeconds = 1800
                        )
                        if (retry.exitCode == 0) version = verifyInstalled(agent)
                    }
                    persist(agent, version)
                    mutate(agent) {
                        it.copy(installState = InstallState.INSTALLED, version = version, detail = "Installed and verified")
                    }
                    Result.success(version)
                } catch (t: Throwable) {
                    mutate(agent) { it.copy(installState = InstallState.FAILED, error = t.message ?: "install failed") }
                    Result.failure(t)
                }
            }
        }
    }

    /** Updates [agent] to the latest npm version and re-verifies. */
    suspend fun update(agent: AgentId): Result<String> {
        return installMutex.withLock {
            withContext(Dispatchers.IO) {
                mutate(agent) { it.copy(installState = InstallState.UPDATING, detail = "Updating…", error = null) }
                try {
                    ensureNode()
                    val result = env.runShell(
                        "npm install -g ${agent.npmPackage}@latest --no-fund --no-audit",
                        timeoutSeconds = 1800
                    )
                    if (result.exitCode != 0) {
                        throw AgentException("npm update failed (${result.exitCode}): ${result.output.takeLast(400)}")
                    }
                    val version = verifyInstalled(agent)
                    persist(agent, version)
                    mutate(agent) {
                        it.copy(installState = InstallState.INSTALLED, version = version, detail = "Updated and verified")
                    }
                    Result.success(version)
                } catch (t: Throwable) {
                    mutate(agent) { it.copy(installState = InstallState.FAILED, error = t.message ?: "update failed") }
                    Result.failure(t)
                }
            }
        }
    }

    /** Removes [agent] globally and clears its recorded state (config kept in home/). */
    suspend fun uninstall(agent: AgentId): Result<Unit> = withContext(Dispatchers.IO) {
        stop(agent)
        val result = env.runShell("npm uninstall -g ${agent.npmPackage} --no-fund --no-audit", timeoutSeconds = 600)
        if (result.exitCode != 0) {
            return@withContext Result.failure(AgentException("npm uninstall failed: ${result.output.takeLast(300)}"))
        }
        // Verify removal by execution.
        val check = env.runShell(agent.versionCommand, timeoutSeconds = 60)
        val stillThere = check.exitCode == 0 && check.output.contains(Regex("""\d+\.\d+"""))
        if (stillThere) {
            return@withContext Result.failure(AgentException("Binary still present after uninstall"))
        }
        unpersist(agent)
        mutate(agent) { AgentStatus(agent) }
        Result.success(Unit)
    }

    // ---- running ----------------------------------------------------------------

    /**
     * Starts an interactive PTY session for [agent] and tracks the process.
     * Returns the guest command line so the UI can attach a terminal view.
     */
    fun interactiveProcess(agent: AgentId): Result<Process> {
        val status = _statuses.value[agent] ?: return Result.failure(AgentException("No status"))
        if (status.installState != InstallState.INSTALLED) {
            return Result.failure(AgentException("${agent.displayName} is not installed"))
        }
        return runCatching {
            val process = env.processBuilder(listOf("/bin/bash", "-lc", "exec ${agent.interactiveCommand}")).start()
            runningProcesses[agent] = process
            mutate(agent) { it.copy(running = true) }
            process
        }
    }

    /** Stops a running agent session, if any. */
    fun stop(agent: AgentId) {
        runningProcesses.remove(agent)?.destroy()
        mutate(agent) { it.copy(running = false, cpuPercent = null, rssMb = null) }
    }

    /**
     * Samples CPU/RAM of every running agent from the host side of the
     * tracked PRoot processes. Called periodically by the UI. CPU% is a
     * delta between successive samples (jiffies over wall time).
     */
    fun sampleResources() {
        val now = System.currentTimeMillis()
        for ((agent, process) in runningProcesses) {
            if (!process.isAlive) {
                runningProcesses.remove(agent)
                lastJiffies.remove(agent)
                mutate(agent) { it.copy(running = false, cpuPercent = null, rssMb = null) }
                continue
            }
            val statFile = File("/proc/${pidCompat(process)}/stat")
            val stat = runCatching { statFile.readText() }.getOrNull() ?: continue
            // Fields after comm: state(3) ... utime(14) stime(15) ... rss(24, pages)
            val f = stat.substringAfter(')').split(" ").filter { it.isNotBlank() }
            val utime = f.getOrNull(11)?.toLongOrNull() ?: 0
            val stime = f.getOrNull(12)?.toLongOrNull() ?: 0
            val rssPages = f.getOrNull(21)?.toLongOrNull() ?: 0
            val rssMb = rssPages * 4096.0 / (1024 * 1024)
            val totalJiffies = utime + stime
            val cpu = lastJiffies[agent]?.let { (prevJiffies, prevTime) ->
                val dt = (now - prevTime).coerceAtLeast(1)
                val clockTicks = 100.0 // Android/HZ=100 typical
                (((totalJiffies - prevJiffies) * 1000.0) / (dt * clockTicks)).coerceIn(0.0, 999.0)
            }
            lastJiffies[agent] = totalJiffies to now
            mutate(agent) { it.copy(cpuPercent = cpu, rssMb = rssMb) }
        }
    }

    private val lastJiffies = ConcurrentHashMap<AgentId, Pair<Long, Long>>()

    /**
     * Android's java.lang.Process has no public pid() accessor on most API
     * levels; the underlying libcore UnixProcess keeps the pid in a field.
     * Reflection is the standard way to read it. Returns -1 when unavailable.
     */
    private fun pidCompat(process: Process): Int = runCatching {
        val field = process.javaClass.getDeclaredField("pid")
        field.isAccessible = true
        field.getInt(process)
    }.getOrDefault(-1)

    // ---- internals ---------------------------------------------------------------

    private suspend fun ensureNode() {
        val check = env.runShell("node --version", timeoutSeconds = 60)
        if (check.exitCode == 0 && check.output.contains(Regex("""v\d+"""))) return
        val install = env.runShell(
            "export DEBIAN_FRONTEND=noninteractive; " +
                "curl -fsSL ${AgentId.NODE_SOURCE_SETUP} | bash - && " +
                "apt-get install -y -qq nodejs",
            timeoutSeconds = 1800
        )
        if (install.exitCode != 0) {
            throw AgentException("Node.js bootstrap failed: ${install.output.takeLast(400)}")
        }
        val verify = env.runShell("node --version && npm --version", timeoutSeconds = 120)
        if (verify.exitCode != 0) throw AgentException("Node.js verification failed")
    }

    private suspend fun verifyInstalled(agent: AgentId): String {
        val result = env.runShell(agent.versionCommand, timeoutSeconds = 120)
        if (result.exitCode != 0 || result.output.isBlank()) {
            throw AgentException("${agent.displayName} did not execute after install: ${result.output.takeLast(300)}")
        }
        return extractVersion(result.output).orEmpty().ifBlank { result.output.trim().take(60) }
    }

    private fun extractVersion(output: String): String? {
        // Accept the first semver-ish token in the output.
        val match = Regex("""(\d+\.\d+[\w.\-]*)""").find(output)
        return match?.groupValues?.get(1)
    }

    private fun mutate(agent: AgentId, transform: (AgentStatus) -> AgentStatus) {
        _statuses.update { map -> map + (agent to transform(map.getValue(agent))) }
    }

    private fun loadPersisted(): Map<String, String> {
        val props = Properties()
        if (stateFile.exists()) stateFile.inputStream().use { props.load(it) }
        return props.entries.associate { it.key.toString() to it.value.toString() }
    }

    private fun persist(agent: AgentId, version: String) {
        val props = Properties()
        if (stateFile.exists()) stateFile.inputStream().use { props.load(it) }
        props.setProperty(agent.name, version)
        stateFile.outputStream().use { props.store(it, "DELTA installed agents") }
    }

    private fun unpersist(agent: AgentId) {
        val props = Properties()
        if (stateFile.exists()) stateFile.inputStream().use { props.load(it) }
        props.remove(agent.name)
        stateFile.outputStream().use { props.store(it, "DELTA installed agents") }
    }

    companion object {
        @Volatile
        private var instance: AgentManager? = null

        fun getInstance(context: Context): AgentManager =
            instance ?: synchronized(this) {
                instance ?: AgentManager(context.applicationContext).also { instance = it }
            }
    }
}