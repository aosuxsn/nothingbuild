package com.aiscreentranslator.data.mcp

import com.aiscreentranslator.data.ai.TranslationEngine
import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.AiProviderType
import com.aiscreentranslator.domain.model.BoundingBoxRect
import com.aiscreentranslator.domain.model.McpIntegrationMode
import com.aiscreentranslator.domain.model.OcrBlock
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.domain.translation.ContextMemoryManager
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the real Embedded Free MCP Server (loopback JSON-RPC 2.0) AND
 * single-call batch block translation for Always-On In-Place Screen Overlay!
 */
class EmbeddedMcpAndBatchOverlayTest {

    @Test
    fun embeddedMcpServer_startsOnLoopbackAndCompletesRealMcpHandshakeAndToolDiscovery() = runTest {
        val http = OkHttpClient()
        val server = EmbeddedMcpServer(http, preferredPort = 0)
        assertTrue(server.start())
        try {
            val client = McpClient(http)
            val cfg = McpServerConfig(
                id = 1L,
                name = EmbeddedMcpServer.DEFAULT_SERVER_NAME,
                serverUrl = server.endpointUrl,
                enabled = true
            )
            val status = client.connectAndDiscover(cfg)
            assertTrue(status is McpConnectionStatus.Connected)
            val connected = status as McpConnectionStatus.Connected
            assertTrue(connected.tools.any { it.name == EmbeddedMcpServer.TOOL_TRANSLATE })
            assertTrue(connected.tools.any { it.name == EmbeddedMcpServer.TOOL_GLOSSARY })

            val glossaryResult = client.callTool(
                config = cfg,
                authToken = "",
                sessionId = connected.sessionId,
                toolName = EmbeddedMcpServer.TOOL_GLOSSARY,
                arguments = kotlinx.serialization.json.buildJsonObject {
                    put("text", kotlinx.serialization.json.JsonPrimitive("Increase Crit Rate and Cooldown"))
                }
            )
            assertTrue(!glossaryResult.isError)
            assertTrue(glossaryResult.textContent.contains("คริติคอล"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun batchOverlayTranslation_mapsAllOcrBlocksToExactScreenCoordinatesInSingleApiCall() = runTest {
        val mockOpenRouter = MockWebServer().apply { start() }
        try {
            mockOpenRouter.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "choices": [
                        {
                          "finish_reason": "stop",
                          "message": {
                            "content": "<think>translating blocks</think>{\"translation\":\"[#0] ภารกิจหลัก: พิชิตมังกรเงา\\n[#1] รางวัล: 500 ทอง\",\"alternatives\":[],\"detected_language\":\"en\"}"
                          }
                        }
                      ]
                    }
                    """.trimIndent()
                )
            )

            val blocks = listOf(
                OcrBlock("Main Quest: Defeat Shadow Dragon", BoundingBoxRect(40, 120, 680, 180), 0.96f, SourceLanguage.ENGLISH),
                OcrBlock("Reward: 500 Gold", BoundingBoxRect(40, 200, 420, 250), 0.94f, SourceLanguage.ENGLISH)
            )
            val engine = TranslationEngine(ContextMemoryManager(), OkHttpClient())
            val (overlayBlocks, outcome) = engine.translateBlocksForOverlay(
                blocks = blocks,
                sourceLanguage = SourceLanguage.ENGLISH,
                targetLanguage = TargetLanguage.THAI,
                style = TranslationStyle.GAMING,
                gamingModeEnabled = true,
                config = AiConfig(
                    providerType = AiProviderType.OPENROUTER,
                    endpoint = mockOpenRouter.url("/api/v1").toString(),
                    modelName = "meta/muse-ember-1.1:free"
                ),
                apiKey = "sk-or-test-key",
                mcpEnabled = false,
                mcpIntegrationMode = McpIntegrationMode.CONTEXT_ENRICHMENT
            )

            assertTrue(outcome is TranslationOutcome.Success)
            assertEquals(1, mockOpenRouter.requestCount)
            assertEquals(2, overlayBlocks.size)
            assertEquals("ภารกิจหลัก: พิชิตมังกรเงา", overlayBlocks[0].translatedText)
            assertEquals(BoundingBoxRect(40, 120, 680, 180), overlayBlocks[0].boundingBox)
            assertEquals("รางวัล: 500 ทอง", overlayBlocks[1].translatedText)
            assertEquals(BoundingBoxRect(40, 200, 420, 250), overlayBlocks[1].boundingBox)

            val recorded = mockOpenRouter.takeRequest()
            assertEquals("https://aiscreentranslator.app", recorded.getHeader("HTTP-Referer"))
            assertEquals("AI Screen Translator", recorded.getHeader("X-Title"))
            assertTrue(recorded.path.orEmpty().endsWith("/api/v1/chat/completions"))

            // Simulate scrolling: Block 0 stayed on screen (shifted up), Block 2 is newly scrolled in!
            // Per-Block LRU Cache must reuse Block 0 in 0ms and send ONLY the 1 new block!
            mockOpenRouter.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"finish_reason":"stop","message":{"content":"{\"translation\":\"เริ่มการต่อสู้ทันที\"}"}}]}"""
                )
            )
            val scrolledBlocks = listOf(
                OcrBlock("Main Quest: Defeat Shadow Dragon", BoundingBoxRect(40, 60, 680, 120), 0.96f, SourceLanguage.ENGLISH),
                OcrBlock("Start Battle Now", BoundingBoxRect(40, 300, 420, 350), 0.95f, SourceLanguage.ENGLISH)
            )
            val (scrolledResult, scrolledOutcome) = engine.translateBlocksForOverlay(
                blocks = scrolledBlocks,
                sourceLanguage = SourceLanguage.ENGLISH,
                targetLanguage = TargetLanguage.THAI,
                style = TranslationStyle.GAMING,
                gamingModeEnabled = true,
                config = AiConfig(
                    providerType = AiProviderType.OPENROUTER,
                    endpoint = mockOpenRouter.url("/api/v1").toString(),
                    modelName = "meta/muse-ember-1.1:free"
                ),
                apiKey = "sk-or-test-key"
            )
            assertTrue(scrolledOutcome is TranslationOutcome.Success)
            assertEquals(2, scrolledResult.size)
            assertEquals("ภารกิจหลัก: พิชิตมังกรเงา", scrolledResult[0].translatedText)
            assertEquals(BoundingBoxRect(40, 60, 680, 120), scrolledResult[0].boundingBox) // New scrolled coordinates!
            assertEquals("เริ่มการต่อสู้ทันที", scrolledResult[1].translatedText)
            val secondReqBody = mockOpenRouter.takeRequest().body.readUtf8()
            val translateTargetSection = secondReqBody.substringAfter("Translate the following text")
            assertTrue(translateTargetSection.contains("Start Battle Now"))
            assertTrue(!translateTargetSection.contains("Defeat Shadow Dragon")) // Cached block NOT re-sent!
        } finally {
            mockOpenRouter.shutdown()
        }
    }

    @Test
    fun fastFreeSlangPolisher_normalizesChineseAndEnglishSlangNaturally() {
        // Leading OCR noise before Chinese subtitle is cleanly stripped
        assertEquals(
            "就是有个黑粉【工业糖精】",
            com.aiscreentranslator.data.ai.FastFreeTranslator.sanitizeInputForTranslation("Carnesge 就是有个黑粉【工业糖精】")
        )
        // Legitimate Boss prefix is preserved
        assertEquals(
            "Boss 暴击率 +25% Critical Strike",
            com.aiscreentranslator.data.ai.FastFreeTranslator.sanitizeInputForTranslation("Boss 暴击率 +25% Critical Strike")
        )
        // 0ms standalone slang lookups
        assertEquals("หวานปลอม", com.aiscreentranslator.data.ai.FastFreeTranslator.exactThaiSlangLookup("工业糖精"))
        assertEquals("แฟนคลับ +9999", com.aiscreentranslator.data.ai.FastFreeTranslator.exactThaiSlangLookup("粉丝+9999"))
        assertEquals("999 คนกดไลก์", com.aiscreentranslator.data.ai.FastFreeTranslator.exactThaiSlangLookup("999人点赞"))

        // Literal GTX error post-polishing
        val (prepared, tokens) = com.aiscreentranslator.data.ai.FastFreeTranslator.prepareSlangProtectedInput("就是有个黑粉【工业糖精】")
        assertTrue(prepared.contains("AntiFanTerm"))
        assertTrue(prepared.contains("FakeSugarTerm"))
        val polished = com.aiscreentranslator.data.ai.FastFreeTranslator.polishThaiNaturalness(
            "มีเพียง AntiFanTerm 【 FakeSugarTerm 】",
            tokens,
            TargetLanguage.THAI
        )
        assertEquals("ก็มีแอนตี้แฟน 【หวานปลอม】", polished)
    }

    @Test
    fun overlayQualityGate_rejectsUntranslatedForeignGarbageAndAcceptsThai() {
        assertTrue(!TranslationEngine.isAcceptableOverlayTranslation("工业龍精巴", "工业龍精巴", TargetLanguage.THAI))
        assertTrue(!TranslationEngine.isAcceptableOverlayTranslation("丝9999", "丝9999", TargetLanguage.THAI))
        assertTrue(!TranslationEngine.isAcceptableOverlayTranslation("D2224Isnat5clsia5", "D2224Isnat5clsia5", TargetLanguage.THAI))
        assertTrue(TranslationEngine.isAcceptableOverlayTranslation("就是有个黑粉【工业糖精】", "ก็มีแอนตี้แฟน【หวานปลอม】", TargetLanguage.THAI))
        assertTrue(TranslationEngine.isAcceptableOverlayTranslation("Episodes", "ตอน", TargetLanguage.THAI))
    }

    @Test
    fun appMcpServer_exposesAllSevenToolsLiveResourcesAndJsonConfigForExternalAi() = runTest {
        val http = OkHttpClient()
        var savedTerm = ""
        val bridge = EmbeddedMcpServer.AppMcpBridge(
            getLatestScreen = {
                EmbeddedMcpServer.ScreenSnapshot(
                    originalText = "Solve: 3x + 7 = 22",
                    translatedText = "แก้สมการ: 3x + 7 = 22",
                    sourceLanguage = "English",
                    targetLanguage = "ภาษาไทย",
                    providerName = "⚡ Fast Free",
                    serviceStatus = "ACTIVE_LIVE",
                    timestampMs = 1000L
                )
            },
            getLiveSubtitles = {
                listOf(EmbeddedMcpServer.SubtitleSnapshot("快跑！", "รีบหนีเร็ว!", 1001L))
            },
            searchHistory = { q, _ ->
                listOf(
                    EmbeddedMcpServer.HistorySnapshot("Main Quest ($q)", "ภารกิจหลัก", "en", "th", 1002L, true)
                )
            },
            addGlossaryTerm = { src, tgt, _, _ ->
                savedTerm = "$src=>$tgt"
                true
            },
            askScreenAi = { q, ctx, _ -> "คำตอบสำหรับ [$q] จาก [$ctx]: x = 5" }
        )
        val server = EmbeddedMcpServer(http, preferredPort = 0, bridge = bridge)
        assertTrue(server.start(exposeOnLan = false, authToken = "mcp_test_tok"))
        try {
            val client = McpClient(http)
            val cfg = McpServerConfig(id = 10L, name = "AppMCP", serverUrl = server.endpointUrl, enabled = true)
            val status = client.connectAndDiscover(cfg)
            assertTrue(status is McpConnectionStatus.Connected)
            val conn = status as McpConnectionStatus.Connected

            // All 7 live tools must be discoverable by Claude / Cursor / ChatGPT / Gemini!
            assertEquals(7, conn.tools.size)
            EmbeddedMcpServer.ALL_TOOL_NAMES.forEach { expectedTool ->
                assertTrue("Missing tool $expectedTool", conn.tools.any { it.name == expectedTool })
            }
            assertTrue(conn.resources.any { it.uri == "screen://latest" })
            assertTrue(conn.resources.any { it.uri == "history://recent" })

            val screenRes = client.callTool(cfg, "", conn.sessionId, EmbeddedMcpServer.TOOL_GET_LATEST_SCREEN, kotlinx.serialization.json.buildJsonObject {})
            assertTrue(!screenRes.isError && screenRes.textContent.contains("3x + 7 = 22"))

            val subRes = client.callTool(cfg, "", conn.sessionId, EmbeddedMcpServer.TOOL_GET_LIVE_SUBTITLES, kotlinx.serialization.json.buildJsonObject {})
            assertTrue(!subRes.isError && subRes.textContent.contains("รีบหนีเร็ว!"))

            val histRes = client.callTool(
                cfg, "", conn.sessionId, EmbeddedMcpServer.TOOL_SEARCH_HISTORY,
                kotlinx.serialization.json.buildJsonObject { put("query", kotlinx.serialization.json.JsonPrimitive("Quest")) }
            )
            assertTrue(!histRes.isError && histRes.textContent.contains("ภารกิจหลัก"))

            val askRes = client.callTool(
                cfg, "", conn.sessionId, EmbeddedMcpServer.TOOL_ASK_SCREEN_AI,
                kotlinx.serialization.json.buildJsonObject { put("question", kotlinx.serialization.json.JsonPrimitive("หาค่า x")) }
            )
            assertTrue(!askRes.isError && askRes.textContent.contains("x = 5"))

            val addRes = client.callTool(
                cfg, "", conn.sessionId, EmbeddedMcpServer.TOOL_ADD_GLOSSARY,
                kotlinx.serialization.json.buildJsonObject {
                    put("source_term", kotlinx.serialization.json.JsonPrimitive("Shadow Blade"))
                    put("target_term", kotlinx.serialization.json.JsonPrimitive("ดาบเงา"))
                }
            )
            assertTrue(!addRes.isError && savedTerm == "Shadow Blade=>ดาบเงา")

            val liveResource = client.readResource(cfg, "", conn.sessionId, "screen://latest")
            assertTrue(liveResource != null && liveResource.contains("แก้สมการ"))

            val cfgJson = server.buildClientConfigJson(useSse = false)
            assertTrue(cfgJson.contains("\"ai-screen-translator\"") && cfgJson.contains("/mcp"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun appMcpServer_enforcesBearerAuthAndRespondsToCorsPreflight() = runTest {
        val http = OkHttpClient()
        val server = EmbeddedMcpServer(http, preferredPort = 0)
        assertTrue(server.start(exposeOnLan = false, authToken = "mcp_secret_123", enforceAuthEverywhere = true))
        try {
            // 1. CORS OPTIONS preflight must return 204 with Access-Control-Allow-Origin: *
            val optReq = okhttp3.Request.Builder().url(server.endpointUrl).method("OPTIONS", null).build()
            http.newCall(optReq).execute().use { resp ->
                assertEquals(204, resp.code)
                assertEquals("*", resp.header("Access-Control-Allow-Origin"))
            }

            // 2. Missing Bearer token -> 401 Unauthorized
            val media = okhttp3.MediaType.Companion.run { "application/json".toMediaType() }
            val pingBody = okhttp3.RequestBody.Companion.run { """{"jsonrpc":"2.0","id":1,"method":"ping"}""".toRequestBody(media) }
            val unauthReq = okhttp3.Request.Builder().url(server.endpointUrl).post(pingBody).build()
            http.newCall(unauthReq).execute().use { resp ->
                assertEquals(401, resp.code)
            }

            // 3. Valid Bearer token -> 200 OK
            val authReq = okhttp3.Request.Builder()
                .url(server.endpointUrl)
                .header("Authorization", "Bearer mcp_secret_123")
                .post(pingBody)
                .build()
            http.newCall(authReq).execute().use { resp ->
                assertEquals(200, resp.code)
                assertTrue(resp.body?.string().orEmpty().contains("\"result\":{}"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun appMcpServer_supportsLegacySseTransportHandshakeAndMessageDispatch() {
        val http = OkHttpClient.Builder()
            .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val server = EmbeddedMcpServer(http, preferredPort = 0)
        assertTrue(server.start(exposeOnLan = false, authToken = ""))
        try {
            val sseReq = okhttp3.Request.Builder().url(server.sseEndpointUrl).get().build()
            http.newCall(sseReq).execute().use { sseResp ->
                assertEquals(200, sseResp.code)
                assertTrue(sseResp.header("Content-Type").orEmpty().contains("text/event-stream"))
                val reader = sseResp.body!!.charStream().buffered()

                // Read initial `event: endpoint` + `data: /messages?sessionId=...`
                var endpointPath = ""
                for (i in 0 until 6) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("data:")) {
                        endpointPath = line.removePrefix("data:").trim()
                        break
                    }
                }
                assertTrue("Expected /messages?sessionId=... got '$endpointPath'", endpointPath.startsWith("/messages?sessionId="))

                // POST JSON-RPC `tools/list` to the session endpoint -> server pushes result onto the live SSE stream!
                val media = okhttp3.MediaType.Companion.run { "application/json".toMediaType() }
                val postBody = okhttp3.RequestBody.Companion.run { """{"jsonrpc":"2.0","id":7,"method":"tools/list","params":{}}""".toRequestBody(media) }
                val msgUrl = "http://127.0.0.1:${server.boundPort}$endpointPath"
                http.newCall(okhttp3.Request.Builder().url(msgUrl).post(postBody).build()).execute().use { postResp ->
                    assertEquals(202, postResp.code)
                }

                // Read `event: message` + JSON-RPC response from the SSE stream!
                var messageJson = ""
                for (i in 0 until 8) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("data:") && line.contains("\"id\":7")) {
                        messageJson = line.removePrefix("data:").trim()
                        break
                    }
                }
                assertTrue("Expected tools/list response on SSE stream, got '$messageJson'", messageJson.contains(EmbeddedMcpServer.TOOL_GET_LATEST_SCREEN))
            }
        } finally {
            server.stop()
        }
    }
}
