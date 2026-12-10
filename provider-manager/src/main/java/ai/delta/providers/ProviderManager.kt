package ai.delta.providers

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Phase 5 core: manage AI providers (OpenAI, Anthropic, OpenRouter, Gemini,
 * Groq, Mistral, DeepSeek, Together, Fireworks, Ollama, and custom
 * OpenAI/Anthropic-compatible endpoints).
 *
 * Security: API keys are encrypted with the Android Keystore-backed
 * [SecureVault] and only decrypted in memory to authenticate against the
 * provider's own API. Keys never appear in logs or state snapshots.
 */
class ProviderManager private constructor(private val context: Context) {

    data class ProviderState(
        val id: String,
        val name: String,
        val baseUrl: String,
        val requiresKey: Boolean,
        val hasKey: Boolean = false,
        val defaultModel: String? = null,
        val availableModels: List<String> = emptyList(),
        val lastCheckOk: Boolean? = null,
        val lastCheckLatencyMs: Long? = null,
        val lastError: String? = null,
        val checking: Boolean = false
    )

    data class CheckResult(val ok: Boolean, val latencyMs: Long, val error: String?)

    class ProviderException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private val vault = SecureVault.getInstance(context)
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val _states = MutableStateFlow(
        ProviderCatalog.ALL.associate { def ->
            def.id to ProviderState(
                id = def.id,
                name = def.name,
                baseUrl = def.baseUrl,
                requiresKey = def.requiresKey,
                hasKey = vault.hasSecret(secretName(def.id))
            )
        }
    )
    val states: StateFlow<Map<String, ProviderState>> = _states.asStateFlow()

    private fun secretName(providerId: String) = "provider_key_$providerId"
    private fun modelsCacheName(providerId: String) = "provider_models_$providerId"
    private fun defaultModelName(providerId: String) = "provider_default_model_$providerId"
    private fun customBaseUrlName(providerId: String) = "provider_custom_base_$providerId"

    /** Loads cached model lists / defaults from storage (call at startup). */
    fun loadCaches() {
        _states.update { map ->
            map.mapValues { (id, state) ->
                val models = vault.getSecret(modelsCacheName(id))
                    ?.split("\n")?.filter { it.isNotBlank() } ?: state.availableModels
                state.copy(
                    availableModels = models,
                    defaultModel = vault.getSecret(defaultModelName(id)) ?: state.defaultModel,
                    baseUrl = ProviderCatalog.effectiveBaseUrl(
                        ProviderCatalog.byId(id)!!,
                        vault.getSecret(customBaseUrlName(id))
                    )
                )
            }
        }
    }

    suspend fun addKey(providerId: String, key: String): Result<Unit> = withContext(Dispatchers.IO) {
        val def = ProviderCatalog.byId(providerId)
            ?: return@withContext Result.failure(ProviderException("Unknown provider: $providerId"))
        if (key.isBlank()) return@withContext Result.failure(ProviderException("Key is empty"))
        vault.putSecret(secretName(providerId), key.trim())
        mutate(providerId) { it.copy(hasKey = true, lastError = null) }
        Result.success(Unit)
    }

    suspend fun removeKey(providerId: String): Result<Unit> = withContext(Dispatchers.IO) {
        vault.deleteSecret(secretName(providerId))
        vault.deleteSecret(modelsCacheName(providerId))
        vault.deleteSecret(defaultModelName(providerId))
        mutate(providerId) { it.copy(hasKey = false, availableModels = emptyList(), defaultModel = null, lastCheckOk = null, lastError = null) }
        Result.success(Unit)
    }

    suspend fun setCustomBaseUrl(providerId: String, url: String): Result<Unit> = withContext(Dispatchers.IO) {
        val def = ProviderCatalog.byId(providerId)
            ?: return@withContext Result.failure(ProviderException("Unknown provider"))
        if (!def.allowsCustomBaseUrl) return@withContext Result.failure(ProviderException("Provider does not allow custom base URLs"))
        if (url.isBlank()) {
            vault.deleteSecret(customBaseUrlName(providerId))
        } else {
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                return@withContext Result.failure(ProviderException("Base URL must start with http:// or https://"))
            }
            vault.putSecret(customBaseUrlName(providerId), url.trim())
        }
        mutate(providerId) {
            it.copy(baseUrl = ProviderCatalog.effectiveBaseUrl(def, url.ifBlank { null }))
        }
        Result.success(Unit)
    }

    fun setDefaultModel(providerId: String, model: String) {
        vault.putSecret(defaultModelName(providerId), model)
        mutate(providerId) { it.copy(defaultModel = model) }
    }

    /**
     * Tests connectivity by calling the provider's models endpoint with the
     * stored key. Returns latency + error detail for the UI.
     */
    suspend fun testConnection(providerId: String): CheckResult = withContext(Dispatchers.IO) {
        mutate(providerId) { it.copy(checking = true, lastError = null) }
        val started = System.currentTimeMillis()
        try {
            val models = fetchModelsRaw(providerId)
            val latency = System.currentTimeMillis() - started
            mutate(providerId) {
                it.copy(
                    checking = false,
                    lastCheckOk = true,
                    lastCheckLatencyMs = latency,
                    lastError = null,
                    availableModels = models,
                    hasKey = true
                )
            }
            CheckResult(true, latency, null)
        } catch (t: Throwable) {
            val latency = System.currentTimeMillis() - started
            val msg = t.message ?: "connection failed"
            mutate(providerId) { it.copy(checking = false, lastCheckOk = false, lastCheckLatencyMs = latency, lastError = msg) }
            CheckResult(false, latency, msg)
        }
    }

    suspend fun fetchModels(providerId: String): List<String> = withContext(Dispatchers.IO) {
        try {
            val models = fetchModelsRaw(providerId)
            vault.putSecret(modelsCacheName(providerId), models.joinToString("\n"))
            mutate(providerId) { it.copy(availableModels = models, lastCheckOk = true, lastError = null) }
            models
        } catch (t: Throwable) {
            mutate(providerId) { it.copy(lastCheckOk = false, lastError = t.message ?: "fetch failed") }
            emptyList()
        }
    }

    private fun fetchModelsRaw(providerId: String): List<String> {
        val def = ProviderCatalog.byId(providerId)
            ?: throw ProviderException("Unknown provider: $providerId")
        val baseUrl = ProviderCatalog.effectiveBaseUrl(def, vault.getSecret(customBaseUrlName(providerId)))
        val url = baseUrl + def.modelsPath

        val requestBuilder = Request.Builder().url(url)
        when (def.authStyle) {
            AuthStyle.NONE -> { /* local: no auth */ }
            else -> {
                val key = vault.getSecret(secretName(providerId))
                    ?: throw ProviderException("No API key stored for ${def.name}")
                when (def.authStyle) {
                    AuthStyle.BEARER -> requestBuilder.header("Authorization", "Bearer $key")
                    AuthStyle.ANTHROPIC -> requestBuilder
                        .header("x-api-key", key)
                        .header("anthropic-version", "2023-06-01")
                    AuthStyle.GOOGLE -> requestBuilder.header("x-goog-api-key", key)
                    AuthStyle.NONE -> Unit
                }
            }
        }

        http.newCall(requestBuilder.build()).execute().use { resp ->
            val body = resp.body?.string() ?: ""
            if (!resp.isSuccessful) {
                throw ProviderException("HTTP ${resp.code}: ${body.take(200)}")
            }
            return when (def.modelsStyle) {
                ModelsStyle.OPENAI -> ModelListParser.parseOpenAi(body)
                ModelsStyle.GEMINI -> ModelListParser.parseGemini(body)
                ModelsStyle.OLLAMA -> ModelListParser.parseOllama(body)
            }
        }
    }

    private fun mutate(providerId: String, transform: (ProviderState) -> ProviderState) {
        _states.update { map ->
            val current = map[providerId] ?: return@update map
            map + (providerId to transform(current))
        }
    }

    companion object {
        @Volatile
        private var instance: ProviderManager? = null

        fun getInstance(context: Context): ProviderManager =
            instance ?: synchronized(this) {
                instance ?: ProviderManager(context.applicationContext).also { instance = it }
            }
    }
}