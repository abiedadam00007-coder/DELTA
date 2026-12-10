package ai.delta.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelListParserTest {

    @Test
    fun `parses openai style model list`() {
        val json = """
            {"object":"list","data":[
              {"id":"gpt-4o","object":"model","owned_by":"system"},
              {"id":"gpt-4o-mini","object":"model","owned_by":"system"},
              {"id":"o3","object":"model","owned_by":"system"}
            ]}
        """.trimIndent()
        val models = ModelListParser.parseOpenAi(json)
        assertEquals(listOf("gpt-4o", "gpt-4o-mini", "o3"), models)
    }

    @Test
    fun `openai parser ignores ids outside data array`() {
        val json = """{"error":{"id":"bad"},"data":[{"id":"good"}]}"""
        assertEquals(listOf("good"), ModelListParser.parseOpenAi(json))
    }

    @Test
    fun `parses anthropic style (openai-compatible shape)`() {
        val json = """{"data":[{"type":"model","id":"claude-sonnet-4-5"},{"id":"claude-opus-4-1"}]}"""
        assertEquals(listOf("claude-sonnet-4-5", "claude-opus-4-1"), ModelListParser.parseOpenAi(json))
    }

    @Test
    fun `parses gemini style and strips models prefix`() {
        val json = """
            {"models":[
              {"name":"models/gemini-1.5-flash","version":"001"},
              {"name":"models/gemini-1.5-pro","version":"001"}
            ]}
        """.trimIndent()
        assertEquals(listOf("gemini-1.5-flash", "gemini-1.5-pro"), ModelListParser.parseGemini(json))
    }

    @Test
    fun `parses ollama style`() {
        val json = """{"models":[{"name":"llama3:latest","size":1234},{"name":"mistral:7b"}]}"""
        assertEquals(listOf("llama3:latest", "mistral:7b"), ModelListParser.parseOllama(json))
    }

    @Test
    fun `empty and malformed inputs return empty lists`() {
        assertTrue(ModelListParser.parseOpenAi("").isEmpty())
        assertTrue(ModelListParser.parseOpenAi("{}").isEmpty())
        assertTrue(ModelListParser.parseGemini("not json at all").isEmpty())
    }

    @Test
    fun `effective base url prefers custom when allowed`() {
        val def = ProviderCatalog.byId("ollama")!!
        assertTrue(def.allowsCustomBaseUrl)
        assertEquals("http://192.168.1.5:11434", ProviderCatalog.effectiveBaseUrl(def, "http://192.168.1.5:11434/"))
        assertEquals("http://127.0.0.1:11434", ProviderCatalog.effectiveBaseUrl(def, null))
        val openai = ProviderCatalog.byId("openai")!!
        assertEquals("https://api.openai.com/v1", ProviderCatalog.effectiveBaseUrl(openai, "http://evil.example"))
    }

    @Test
    fun `catalog covers all required providers`() {
        val ids = ProviderCatalog.ALL.map { it.id }
        for (required in listOf("openai", "anthropic", "openrouter", "gemini", "groq", "mistral", "deepseek", "together", "fireworks", "ollama", "custom_openai", "custom_anthropic")) {
            assertTrue("missing provider $required", ids.contains(required))
        }
    }
}