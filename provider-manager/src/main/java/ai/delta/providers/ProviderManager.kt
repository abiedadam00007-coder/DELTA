package ai.delta.providers

/**
 * Phase 5 core: manage AI providers (OpenRouter, OpenAI, Anthropic, Gemini,
 * Groq, Mistral, DeepSeek, Together, Fireworks, Ollama, and custom
 * OpenAI/Anthropic-compatible endpoints).
 *
 * Security: API keys are encrypted with Android Keystore-backed keys
 * (AES-256-GCM) and never leave the device except to the provider itself.
 *
 * Phase 0 skeleton — implementation lands in Phase 5.
 */
object ProviderManager {

    data class Provider(
        val id: String,
        val name: String,
        val baseUrl: String,
        val hasKey: Boolean = false,
        val lastCheckOk: Boolean? = null
    )

    suspend fun addKey(providerId: String, key: String) { TODO("Phase 5") }
    suspend fun testConnection(providerId: String): Boolean { TODO("Phase 5") }
    suspend fun fetchModels(providerId: String): List<String> { TODO("Phase 5") }
}