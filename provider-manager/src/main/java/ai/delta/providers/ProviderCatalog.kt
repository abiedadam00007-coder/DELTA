package ai.delta.providers

/**
 * The provider catalog DELTA ships with, plus pure parsing helpers for
 * each provider's model-list response (unit-testable without Android).
 */

enum class AuthStyle {
    /** Authorization: Bearer <key> (OpenAI-compatible). */
    BEARER,

    /** x-api-key: <key> + anthropic-version header. */
    ANTHROPIC,

    /** x-goog-api-key: <key> (Gemini). */
    GOOGLE,

    /** No authentication (local Ollama). */
    NONE
}

data class ProviderDef(
    val id: String,
    val name: String,
    val baseUrl: String,
    val authStyle: AuthStyle,
    /** Path (relative to baseUrl) that lists models. */
    val modelsPath: String,
    val modelsStyle: ModelsStyle,
    val requiresKey: Boolean = true,
    val allowsCustomBaseUrl: Boolean = false,
    val hint: String = ""
)

enum class ModelsStyle { OPENAI, GEMINI, OLLAMA }

object ProviderCatalog {

    val ALL: List<ProviderDef> = listOf(
        ProviderDef("openai", "OpenAI", "https://api.openai.com/v1", AuthStyle.BEARER, "/models", ModelsStyle.OPENAI,
            hint = "GPT models + embeddings. Key from platform.openai.com."),
        ProviderDef("anthropic", "Anthropic", "https://api.anthropic.com/v1", AuthStyle.ANTHROPIC, "/models", ModelsStyle.OPENAI,
            hint = "Claude models. Key from console.anthropic.com."),
        ProviderDef("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", AuthStyle.BEARER, "/models", ModelsStyle.OPENAI,
            hint = "One key, hundreds of models. Key from openrouter.ai."),
        ProviderDef("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta", AuthStyle.GOOGLE, "/models", ModelsStyle.GEMINI,
            hint = "Gemini models. Key from aistudio.google.com."),
        ProviderDef("groq", "Groq", "https://api.groq.com/openai/v1", AuthStyle.BEARER, "/models", ModelsStyle.OPENAI,
            hint = "Fast open-model inference. Key from console.groq.com."),
        ProviderDef("mistral", "Mistral AI", "https://api.mistral.ai/v1", AuthStyle.BEARER, "/models", ModelsStyle.OPENAI,
            hint = "Mistral models. Key from console.mistral.ai."),
        ProviderDef("deepseek", "DeepSeek", "https://api.deepseek.com/v1", AuthStyle.BEARER, "/models", ModelsStyle.OPENAI,
            hint = "DeepSeek models. Key from platform.deepseek.com."),
        ProviderDef("together", "Together AI", "https://api.together.xyz/v1", AuthStyle.BEARER, "/models", ModelsStyle.OPENAI,
            hint = "Open models hosting. Key from api.together.xyz."),
        ProviderDef("fireworks", "Fireworks AI", "https://api.fireworks.ai/inference/v1", AuthStyle.BEARER, "/models", ModelsStyle.OPENAI,
            hint = "Fast open-model inference. Key from fireworks.ai."),
        ProviderDef("ollama", "Ollama (local)", "http://127.0.0.1:11434", AuthStyle.NONE, "/api/tags", ModelsStyle.OLLAMA,
            requiresKey = false, allowsCustomBaseUrl = true,
            hint = "Run models on-device/LAN. No key needed."),
        ProviderDef("custom_openai", "Custom OpenAI-compatible", "", AuthStyle.BEARER, "/models", ModelsStyle.OPENAI,
            allowsCustomBaseUrl = true,
            hint = "Any server speaking the OpenAI API (vLLM, LocalAI, LM Studio, …)."),
        ProviderDef("custom_anthropic", "Custom Anthropic-compatible", "", AuthStyle.ANTHROPIC, "/v1/models", ModelsStyle.OPENAI,
            allowsCustomBaseUrl = true,
            hint = "Any server speaking the Anthropic API."),
    )

    fun byId(id: String): ProviderDef? = ALL.firstOrNull { it.id == id }

    /** Effective base URL: custom override wins when present. */
    fun effectiveBaseUrl(def: ProviderDef, customBaseUrl: String?): String {
        if (!customBaseUrl.isNullOrBlank() && def.allowsCustomBaseUrl) return customBaseUrl.trimEnd('/')
        return def.baseUrl.trimEnd('/')
    }
}

/**
 * Pure parsers for model-list JSON. Uses a minimal tokenizer so the logic
 * is unit-testable on the JVM without Android's org.json stubs.
 */
object ModelListParser {

    /** OpenAI-style: {"data":[{"id":"gpt-4o",...},…]} */
    fun parseOpenAi(json: String): List<String> {
        val ids = mutableListOf<String>()
        val dataIdx = json.indexOf("\"data\"")
        if (dataIdx < 0) return ids
        val arrayStart = json.indexOf('[', dataIdx)
        if (arrayStart < 0) return ids
        var depth = 0
        var i = arrayStart
        while (i < json.length) {
            when (json[i]) {
                '[' -> depth++
                ']' -> { depth--; if (depth == 0) break }
            }
            i++
        }
        val array = json.substring(arrayStart, minOf(i + 1, json.length))
        regexFindScoped(array, "\"id\"\\s*:\\s*\"([^\"]+)\"").forEach { ids.add(it) }
        return ids.distinct()
    }

    /** Gemini-style: {"models":[{"name":"models/gemini-1.5-flash",...},…]} */
    fun parseGemini(json: String): List<String> {
        val ids = mutableListOf<String>()
        regexFindScoped(json, "\"name\"\\s*:\\s*\"([^\"]+)\"").forEach { raw ->
            ids.add(raw.removePrefix("models/"))
        }
        return ids.distinct()
    }

    /** Ollama-style: {"models":[{"name":"llama3:latest",...},…]} */
    fun parseOllama(json: String): List<String> = parseGemini(json)

    private fun regexFindScoped(text: String, pattern: String): List<String> =
        Regex(pattern).findAll(text).map { it.groupValues[1] }.toList()
}