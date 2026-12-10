package ai.delta.agents

/**
 * Phase 2 core: install, run, update and remove real CLI coding agents
 * (Claude Code, Codex, OpenCode) inside the local Linux runtime.
 *
 * Rules enforced by this module:
 *  - An agent is only reported as INSTALLED after its binary actually
 *    executes and reports a version inside the rootfs.
 *  - Each agent keeps an isolated config directory; resource usage
 *    (CPU/RAM) is sampled while running.
 *  - Multiple agents may run concurrently.
 *
 * Phase 0 skeleton — implementation lands in Phase 2 after the Linux
 * runtime passes its self-tests.
 */
object AgentManager {

    enum class AgentId { CLAUDE_CODE, CODEX, OPENCODE }

    enum class InstallState { NOT_INSTALLED, INSTALLING, INSTALLED, UPDATING, FAILED }

    data class AgentInfo(
        val id: AgentId,
        val displayName: String,
        val installState: InstallState = InstallState.NOT_INSTALLED,
        val installedVersion: String? = null,
        val running: Boolean = false
    )

    suspend fun install(agent: AgentId) {
        TODO("Phase 2: official install method per agent (npm -g inside rootfs / vendor scripts), verified by execution")
    }

    suspend fun uninstall(agent: AgentId) { TODO("Phase 2") }
    suspend fun launch(agent: AgentId) { TODO("Phase 2") }
    suspend fun stop(agent: AgentId) { TODO("Phase 2") }
}