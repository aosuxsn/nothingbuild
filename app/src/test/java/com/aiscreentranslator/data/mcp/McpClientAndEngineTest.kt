package com.aiscreentranslator.data.mcp

import com.aiscreentranslator.data.ai.TranslationEngine
import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.AiProviderType
import com.aiscreentranslator.domain.model.McpIntegrationMode
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.translation.ContextMemoryManager
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Integration tests verifying standards-compliant MCP (Model Context Protocol) Streamable HTTP:
 * - JSON-RPC 2.0 `initialize`, `Mcp-Session-Id` propagation, `tools/list`, `resources/list`, `tools/call`
 * - `text/event-stream` (SSE) MCP response parsing
 * - AI Context Enrichment mode & Direct MCP Tool Translation mode inside TranslationEngine
 */
class McpClientAndEngineTest {

    private lateinit var mcpServer: MockWebServer
    private lateinit var llmServer: MockWebServer
    private val httpClient = OkHttpClient()

    @Before
    fun setUp() {
        mcpServer = MockWebServer().apply { start() }
        llmServer = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        mcpServer.shutdown()
        llmServer.shutdown()
    }

    @Test
    fun mcpClient_performsHandshakeDiscoversToolsAndCallsToolWithSessionId() = runTest {
        var sawSessionHeaderOnToolCall = false
        var sawBearerToken = false

        mcpServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("Authorization") == "Bearer mcp-secret-token") {
                    sawBearerToken = true
                }
                val body = request.body.readUtf8()
                return when {
                    body.contains("\"method\":\"initialize\"") -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Mcp-Session-Id", "sess-xyz-999")
                        .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","serverInfo":{"name":"GameGlossaryMCP","version":"1.0"}}}""")

                    body.contains("\"method\":\"notifications/initialized\"") -> MockResponse().setResponseCode(202)

                    body.contains("\"method\":\"tools/list\"") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"lookup_glossary","description":"Look up RPG terminology"}]}}""")

                    body.contains("\"method\":\"resources/list\"") -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"jsonrpc":"2.0","id":3,"result":{"resources":[]}}""")

                    body.contains("\"method\":\"tools/call\"") -> {
                        sawSessionHeaderOnToolCall = request.getHeader("Mcp-Session-Id") == "sess-xyz-999"
                        // Return as Streamable HTTP SSE (`text/event-stream`) to verify SSE parser too!
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "text/event-stream")
                            .setBody(
                                "event: message\n" +
                                    "data: {\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"Aetherblade = ดาบอีเธอร์เบลด (อาวุธระดับตำนาน)\"}]}}\n\n"
                            )
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val config = McpServerConfig(
            id = 1L,
            name = "GameGlossaryMCP",
            serverUrl = mcpServer.url("/mcp").toString(),
            enabled = true
        )
        val client = McpClient(httpClient)
        val manager = McpManager(
            mcpClient = client,
            loadServers = { listOf(config) },
            loadTokenForServer = { "mcp-secret-token" }
        )

        val status = manager.connectServer(config)
        assertTrue(status is McpConnectionStatus.Connected)
        val connected = status as McpConnectionStatus.Connected
        assertEquals("GameGlossaryMCP", connected.serverName)
        assertEquals(1, connected.tools.size)
        assertEquals("lookup_glossary", connected.tools.first().name)

        // Now verify TranslationEngine enriches LLM prompt using MCP tool output!
        llmServer.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"{\"translation\":\"สวมใส่ดาบอีเธอร์เบลดเพื่อเพิ่มพลังโจมตี\",\"alternatives\":[],\"detected_language\":\"en\",\"tone_note\":\"\",\"preserved_terms\":[\"ดาบอีเธอร์เบลด\"],\"uncertain_meaning\":false}"}}]}"""
            )
        )

        val engine = TranslationEngine(ContextMemoryManager(), httpClient, mcpManager = manager)
        val outcome = engine.translate(
            rawRequest = TranslationRequest(
                text = "Equip Aetherblade to increase ATK",
                targetLanguage = TargetLanguage.THAI
            ),
            config = AiConfig(
                providerType = AiProviderType.OPENAI_COMPATIBLE,
                endpoint = llmServer.url("/v1").toString(),
                modelName = "gpt-4o-mini"
            ),
            apiKey = "sk-test-key",
            mcpEnabled = true,
            mcpIntegrationMode = McpIntegrationMode.CONTEXT_ENRICHMENT
        )

        assertTrue(outcome is TranslationOutcome.Success)
        val res = (outcome as TranslationOutcome.Success).result
        assertTrue(sawBearerToken)
        assertTrue(sawSessionHeaderOnToolCall)
        assertEquals(listOf("GameGlossaryMCP:lookup_glossary"), res.mcpToolsUsed)

        val llmBody = llmServer.takeRequest().body.readUtf8()
        assertTrue(llmBody.contains("ดาบอีเธอร์เบลด"))
    }

    @Test
    fun mcpDirectTranslationMode_translatesDirectlyViaMcpToolWithoutLlmKey() = runTest {
        mcpServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("\"method\":\"initialize\"") -> MockResponse().setResponseCode(200)
                        .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","serverInfo":{"name":"DirectTranslateMCP"}}}""")
                    body.contains("\"method\":\"notifications/initialized\"") -> MockResponse().setResponseCode(202)
                    body.contains("\"method\":\"tools/list\"") -> MockResponse().setResponseCode(200)
                        .setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"translate_text","description":"Direct translator"}]}}""")
                    body.contains("\"method\":\"resources/list\"") -> MockResponse().setResponseCode(200)
                        .setBody("""{"jsonrpc":"2.0","id":3,"result":{"resources":[]}}""")
                    body.contains("\"method\":\"tools/call\"") -> MockResponse().setResponseCode(200)
                        .setBody("""{"jsonrpc":"2.0","id":4,"result":{"content":[{"type\":\"text\",\"text\":\"こんにちは世界\"}]}}""".replace("\\\"", "\""))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val config = McpServerConfig(
            id = 2L,
            name = "DirectTranslateMCP",
            serverUrl = mcpServer.url("/mcp").toString(),
            enabled = true,
            preferredToolName = "translate_text"
        )
        val manager = McpManager(McpClient(httpClient), { listOf(config) }, { "" })
        val engine = TranslationEngine(ContextMemoryManager(), httpClient, mcpManager = manager)

        val outcome = engine.translate(
            rawRequest = TranslationRequest(text = "Hello world", targetLanguage = TargetLanguage.JAPANESE),
            config = AiConfig(demoModeEnabled = false),
            apiKey = "", // No separate LLM key needed in Direct MCP Tool mode!
            mcpEnabled = true,
            mcpIntegrationMode = McpIntegrationMode.DIRECT_TRANSLATION_TOOL
        )

        assertTrue(outcome is TranslationOutcome.Success)
        val res = (outcome as TranslationOutcome.Success).result
        assertEquals("こんにちは世界", res.translatedText)
        assertEquals(TargetLanguage.JAPANESE, res.targetLanguage)
    }
}
