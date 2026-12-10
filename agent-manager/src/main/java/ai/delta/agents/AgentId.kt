package ai.delta.agents

/**
 * The three CLI coding agents DELTA manages, with their official
 * distribution channels. All three are installed via npm inside the
 * local Ubuntu rootfs (Node.js bootstrapped from NodeSource), which is
 * the officially documented install path for each:
 *
 *  - Claude Code: https://docs.anthropic.com/en/docs/claude-code (npm)
 *  - Codex CLI:   https://github.com/openai/codex (npm @openai/codex)
 *  - OpenCode:    https://opencode.ai/docs (npm opencode-ai)
 *
 * Each agent keeps its own native config directory under the persistent
 * /root home (~/.claude, ~/.codex, ~/.config/opencode), giving fully
 * independent settings per agent as required.
 */
enum class AgentId(
    val displayName: String,
    val npmPackage: String,
    /** Command whose stdout reports the installed version. */
    val versionCommand: String,
    /** Command that starts the interactive agent (PTY session). */
    val interactiveCommand: String,
    /** Non-interactive one-shot mode used by the chat engine (Phase 3). */
    val headlessCommandTemplate: String,
    val description: String,
    val docsUrl: String
) {
    CLAUDE_CODE(
        displayName = "Claude Code",
        npmPackage = "@anthropic-ai/claude-code",
        versionCommand = "claude --version",
        interactiveCommand = "claude",
        headlessCommandTemplate = "claude -p %s --output-format stream-json",
        description = "Anthropic's agentic coding tool. Terminal-first, deep repo understanding, MCP support.",
        docsUrl = "https://docs.anthropic.com/en/docs/claude-code"
    ),
    CODEX(
        displayName = "Codex",
        npmPackage = "@openai/codex",
        versionCommand = "codex --version",
        interactiveCommand = "codex",
        headlessCommandTemplate = "codex exec %s",
        description = "OpenAI's coding agent. Runs tasks in a sandboxed workspace with review flows.",
        docsUrl = "https://github.com/openai/codex"
    ),
    OPENCODE(
        displayName = "OpenCode",
        npmPackage = "opencode-ai",
        versionCommand = "opencode --version",
        interactiveCommand = "opencode",
        headlessCommandTemplate = "opencode run %s",
        description = "Open-source multi-provider coding agent. Bring your own model or local Ollama.",
        docsUrl = "https://opencode.ai/docs"
    );

    companion object {
        /** Node.js major version installed from NodeSource when missing. */
        const val NODE_MAJOR = 22
        const val NODE_SOURCE_SETUP = "https://deb.nodesource.com/setup_${NODE_MAJOR}.x"
    }
}