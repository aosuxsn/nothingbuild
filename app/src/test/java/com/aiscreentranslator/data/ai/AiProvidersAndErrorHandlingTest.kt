package com.aiscreentranslator.data.ai

import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.AiProviderType
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.domain.translation.ContextMemoryManager
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Integration tests verifying AI Providers + Bug Fixes:
 * - Gemini thinking-part filtering (`thought: true`), URL normalization, unlimited MaxTokens (`null` / `128000`)
 * - Truncated JSON recovery when hitting `MAX_TOKENS`
 * - OpenAI HTTP 400 fallback for `response_format` and `max_completion_tokens` + `/v1` auto-normalization
 * - Multi-target-language cache isolation (`THAI` vs `JAPANESE`)
 * - Quota 429, Unauthorized 401, Missing API Key, Demo Mode isolation, and Secret Redaction
 */
class AiProvidersAndErrorHandlingTest {

    private lateinit var mockServer: MockWebServer
    private val httpClient = OkHttpClient()

    @Before
    fun setUp() {
        mockServer = MockWebServer()
        mockServer.start()
    }

    @After
    fun tearDown() {
        mockServer.shutdown()
    }

    @Test
    fun geminiProvider_filtersThinkingParts_supportsUnlimitedMaxTokens_andNormalizesModelPrefix() = runTest {
        val geminiJson = """
            {
              "candidates": [
                {
                  "finishReason": "STOP",
                  "content": {
                    "parts": [
                      {"thought": true, "text": "Internal chain of thought that must NOT leak into translation."},
                      {"text": "{\"translation\":\"ฉันไม่มีทางเลือกเลย\",\"alternatives\":[\"ผมไม่มีทางเลือกจริง ๆ\"],\"detected_language\":\"en\",\"tone_note\":\"จำใจ\",\"preserved_terms\":[],\"uncertain_meaning\":false}"}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        mockServer.enqueue(MockResponse().setResponseCode(200).setBody(geminiJson))

        val engine = TranslationEngine(ContextMemoryManager(), httpClient)
        val config = AiConfig(
            providerType = AiProviderType.GEMINI,
            endpoint = mockServer.url("/v1beta").toString(),
            modelName = "models/gemini-2.5-flash", // accidental prefix should be normalized!
            maxTokens = null // Unlimited / Auto -> must NOT send maxOutputTokens
        )
        val outcome = engine.translate(
            rawRequest = TranslationRequest(text = "I had no choice.", style = TranslationStyle.NATURAL),
            config = config,
            apiKey = "test-secret-gemini-key-12345"
        )

        assertTrue(outcome is TranslationOutcome.Success)
        val res = (outcome as TranslationOutcome.Success).result
        assertEquals("ฉันไม่มีทางเลือกเลย", res.translatedText)
        assertFalse(res.translatedText.contains("chain of thought"))

        val recorded = mockServer.takeRequest()
        assertEquals("test-secret-gemini-key-12345", recorded.getHeader("x-goog-api-key"))
        assertTrue(recorded.path.orEmpty().endsWith("/v1beta/models/gemini-2.5-flash:generateContent"))
        val sentBody = recorded.body.readUtf8()
        assertFalse(sentBody.contains("maxOutputTokens"))
    }

    @Test
    fun geminiProvider_acceptsArbitraryLargeMaxTokensAndRecoversTruncatedJson() = runTest {
        // Simulate truncated JSON when model hits MAX_TOKENS mid-JSON
        val truncatedResponse = """
            {
              "candidates": [
                {
                  "finishReason": "MAX_TOKENS",
                  "content": {
                    "parts": [
                      {"text": "{\"translation\":\"นี่คือคำแปลที่ยาวมากและถูกตัดกลางทาง\",\"alternatives\":[\"ทางเลือก"}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        mockServer.enqueue(MockResponse().setResponseCode(200).setBody(truncatedResponse))

        val engine = TranslationEngine(ContextMemoryManager(), httpClient)
        val config = AiConfig(
            providerType = AiProviderType.GEMINI,
            endpoint = mockServer.url("/v1beta").toString(),
            modelName = "gemini-2.5-flash",
            maxTokens = 128000 // Any large positive integer must be sent faithfully!
        )
        val outcome = engine.translate(
            rawRequest = TranslationRequest(text = "A very long paragraph..."),
            config = config,
            apiKey = "test-key"
        )

        assertTrue(outcome is TranslationOutcome.Success)
        val res = (outcome as TranslationOutcome.Success).result
        assertEquals("นี่คือคำแปลที่ยาวมากและถูกตัดกลางทาง", res.translatedText)
        assertNotNull(res.confidenceWarning)

        val sentBody = mockServer.takeRequest().body.readUtf8()
        assertTrue(sentBody.contains("\"maxOutputTokens\":128000"))
    }

    @Test
    fun openAiProvider_normalizesV1Endpoint_andAutoFallsBackOn400ResponseFormatAndMaxCompletionTokens() = runTest {
        // 1st call fails with HTTP 400 rejecting response_format
        mockServer.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"response_format is not supported for this model"}}"""))
        // 2nd call fails with HTTP 400 requiring max_completion_tokens
        mockServer.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Unsupported parameter: 'max_tokens'. Use 'max_completion_tokens' instead."}}"""))
        // 3rd call succeeds!
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"finish_reason":"stop","message":{"content":"{\"translation\":\"ไม่ต้องคิดมากหรอก\",\"alternatives\":[],\"detected_language\":\"zh-Hans\"}"}}]}"""
            )
        )

        val engine = TranslationEngine(ContextMemoryManager(), httpClient)
        val config = AiConfig(
            providerType = AiProviderType.OPENAI_COMPATIBLE,
            endpoint = mockServer.url("/v1").toString(), // base /v1 without /chat/completions
            modelName = "o3-mini",
            maxTokens = 32768
        )
        val outcome = engine.translate(
            rawRequest = TranslationRequest(text = "别想太多", style = TranslationStyle.CASUAL),
            config = config,
            apiKey = "sk-test-openai-99999"
        )

        assertTrue(outcome is TranslationOutcome.Success)
        assertEquals("ไม่ต้องคิดมากหรอก", (outcome as TranslationOutcome.Success).result.translatedText)
        assertEquals(3, mockServer.requestCount)

        val req1 = mockServer.takeRequest()
        assertTrue(req1.path.orEmpty().endsWith("/v1/chat/completions"))
        mockServer.takeRequest()
        val req3Body = mockServer.takeRequest().body.readUtf8()
        assertFalse(req3Body.contains("response_format"))
        assertTrue(req3Body.contains("\"max_completion_tokens\":32768"))
    }

    @Test
    fun targetLanguageCacheIsolation_translatesSeparatelyForThaiVsJapanese() = runTest {
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"translatedText":"สวัสดีโลก","detected_language":"en"}""")
        )
        mockServer.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"translatedText":"こんにちは世界","detected_language":"en"}""")
        )

        val engine = TranslationEngine(ContextMemoryManager(), httpClient)
        val config = AiConfig(
            providerType = AiProviderType.CUSTOM_ENDPOINT,
            endpoint = mockServer.url("/v1/translate").toString(),
            useBackendProxy = true
        )

        val thOutcome = engine.translate(TranslationRequest("Hello world", targetLanguage = TargetLanguage.THAI), config, "")
        val jaOutcome = engine.translate(TranslationRequest("Hello world", targetLanguage = TargetLanguage.JAPANESE), config, "")

        assertEquals("สวัสดีโลก", (thOutcome as TranslationOutcome.Success).result.translatedText)
        assertEquals("こんにちは世界", (jaOutcome as TranslationOutcome.Success).result.translatedText)
        assertEquals(2, mockServer.requestCount)
    }

    @Test
    fun missingApiKey_inApiMode_returnsSetupErrorNeverFakeResult() = runTest {
        val engine = TranslationEngine(ContextMemoryManager(), httpClient)
        val config = AiConfig(providerType = AiProviderType.GEMINI, demoModeEnabled = false, useBackendProxy = false)
        val outcome = engine.translate(TranslationRequest(text = "Hello world"), config, "")
        assertTrue(outcome is TranslationOutcome.Failure)
        assertEquals(TranslationError.ApiKeyMissing, (outcome as TranslationOutcome.Failure).error)
    }

    @Test
    fun quotaExceeded429_unauthorized401_demoMode_andSecretRedaction() = runTest {
        mockServer.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "30").setBody("Quota exceeded"))
        val engine = TranslationEngine(ContextMemoryManager(), httpClient)
        val config = AiConfig(
            providerType = AiProviderType.OPENAI_COMPATIBLE,
            endpoint = mockServer.url("/v1/chat/completions").toString()
        )

        val quotaOut = engine.translate(TranslationRequest("Test quota"), config, "sk-supersecret-abc123")
        assertTrue(quotaOut is TranslationOutcome.Failure)
        val quotaErr = (quotaOut as TranslationOutcome.Failure).error as TranslationError.QuotaExceeded
        assertEquals(30, quotaErr.retryAfterSeconds)

        mockServer.enqueue(MockResponse().setResponseCode(401).setBody("Invalid key"))
        val unauthOut = engine.translate(TranslationRequest("Test auth"), config, "sk-supersecret-abc123")
        assertEquals(TranslationError.Unauthorized, (unauthOut as TranslationOutcome.Failure).error)

        val redacted = AiProviderSupport.redactSecrets("Bearer sk-supersecret-abc123 ?key=sk-supersecret-abc123", "sk-supersecret-abc123")
        assertFalse(redacted.contains("sk-supersecret-abc123"))

        val demoOut = engine.translate(TranslationRequest("Why did you leave?"), AiConfig(demoModeEnabled = true), "")
        assertTrue((demoOut as TranslationOutcome.Success).result.isDemoResult)
    }
}
