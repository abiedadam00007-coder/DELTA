package ai.delta.memory

/**
 * Phase 7 core: real per-agent long/short-term memory.
 *
 * Storage: encrypted local database (Keystore-backed key), one namespace
 * per agent, optional user-approved sharing between agents. Memories are
 * searchable, editable and deletable from the UI, and injected into agent
 * sessions through each agent's native memory mechanism (CLAUDE.md,
 * AGENTS.md, opencode rules) — not just an in-app list.
 *
 * Phase 0 skeleton — implementation lands in Phase 7.
 */
object MemoryEngine {

    data class Memory(
        val id: String,
        val agentId: String,
        val kind: Kind,
        val content: String,
        val createdAt: Long
    ) {
        enum class Kind { SHORT_TERM, LONG_TERM, PREFERENCE, DECISION }
    }

    suspend fun remember(memory: Memory) { TODO("Phase 7") }
    suspend fun search(query: String): List<Memory> { TODO("Phase 7") }
    suspend fun forget(id: String) { TODO("Phase 7") }
}