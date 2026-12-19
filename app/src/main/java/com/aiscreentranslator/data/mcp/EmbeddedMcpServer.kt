package com.aiscreentranslator.data.mcp

import com.aiscreentranslator.data.ai.AiProviderSupport
import com.aiscreentranslator.data.ai.FastFreeTranslator
import com.aiscreentranslator.data.ai.KeylessAiTranslator
import com.aiscreentranslator.domain.model.GlossaryEntry
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.domain.translation.GamingGlossaryManager
import com.aiscreentranslator.domain.translation.PromptBuilder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Full-Featured Embedded Model Context Protocol (MCP) Server hosted directly by AI Screen Translator!
 *
 * Connects seamlessly with ANY external AI client (Claude Desktop, Cursor, Windsurf, Gemini CLI,
 * ChatGPT Connectors, Cherry Studio, OpenWebUI, Cline, AnythingLLM) AND works internally for users
 * without an API key:
 * - Dual Transport:
 *   1. Streamable HTTP (`POST /mcp`, `GET /mcp`, `DELETE /mcp`) — MCP 2025-03-26 spec
 *   2. Legacy HTTP + SSE (`GET /sse` + `POST /messages?sessionId=...`) — MCP 2024-11-05 spec
 * - Full CORS (`OPTIONS` preflight + `Access-Control-Allow-*` headers) for Web/Mobile AI apps
 * - Safe by default (`127.0.0.1` loopback), with optional Wi-Fi/LAN sharing (`0.0.0.0`) protected by Bearer Token!
 * - Exposes 7 live App Tools, 3 live Resources, and 2 Prompts directly linked to the phone's live screen & DB!
 */
class EmbeddedMcpServer(
    private val httpClient: OkHttpClient,
    private val preferredPort: Int = DEFAULT_PORT,
    private val bridge: AppMcpBridge = AppMcpBridge()
) {
    data class ScreenSnapshot(
        val originalText: String,
        val translatedText: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val providerName: String,
        val serviceStatus: String,
        val timestampMs: Long
    )

    data class SubtitleSnapshot(
        val originalText: String,
        val translatedText: String,
        val timestampMs: Long
    )

    data class HistorySnapshot(
        val originalText: String,
        val translatedText: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val timestampMs: Long,
        val isFavorite: Boolean
    )

    data class AppMcpBridge(
        val getLatestScreen: () -> ScreenSnapshot? = { null },
        val getLiveSubtitles: () -> List<SubtitleSnapshot> = { emptyList() },
        val searchHistory: (query: String, limit: Int) -> List<HistorySnapshot> = { _, _ -> emptyList() },
        val getUserGlossary: () -> List<GlossaryEntry> = { emptyList() },
        val addGlossaryTerm: (source: String, target: String, category: String, gameTitle: String) -> Boolean = { _, _, _, _ -> false },
        val askScreenAi: (question: String, screenText: String, targetLangCode: String) -> String? = { _, _, _ -> null }
    )

    data class ServerState(
        val isRunning: Boolean = false,
        val boundPort: Int = DEFAULT_PORT,
        val exposeOnLan: Boolean = false,
        val lanIp: String? = null,
        val authEnabled: Boolean = true,
        val authToken: String = "",
        val requestCount: Int = 0,
        val activeSseClients: Int = 0,
        val lastMethod: String = ""
    ) {
        val localMcpUrl: String get() = "http://127.0.0.1:$boundPort/mcp"
        val localSseUrl: String get() = "http://127.0.0.1:$boundPort/sse"
        val lanMcpUrl: String? get() = lanIp?.let { "http://$it:$boundPort/mcp" }
        val lanSseUrl: String? get() = lanIp?.let { "http://$it:$boundPort/sse" }
        val primaryMcpUrl: String get() = if (exposeOnLan && !lanIp.isNullOrBlank()) lanMcpUrl!! else localMcpUrl
        val primarySseUrl: String get() = if (exposeOnLan && !lanIp.isNullOrBlank()) lanSseUrl!! else localSseUrl
    }

    private class SseClientSession(
        val id: String,
        val socket: Socket,
        val output: OutputStream
    ) {
        val writeLock = Any()
        @Volatile var alive: Boolean = true
    }

    private val running = AtomicBoolean(false)
    private val requestCounter = AtomicInteger(0)
    private val sseSessions = ConcurrentHashMap<String, SseClientSession>()
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null
    private val sessionId = "aiscreentranslator-mcp-${UUID.randomUUID().toString().take(8)}"

    @Volatile private var exposeOnLanFlag: Boolean = false
    @Volatile private var activeAuthToken: String = ""
    @Volatile private var enforceAuthOnLoopback: Boolean = false

    @Volatile
    var boundPort: Int = preferredPort
        private set

    private val _state = MutableStateFlow(ServerState(boundPort = preferredPort))
    val state: StateFlow<ServerState> = _state.asStateFlow()

    val endpointUrl: String
        get() = "http://127.0.0.1:$boundPort/mcp"

    val sseEndpointUrl: String
        get() = "http://127.0.0.1:$boundPort/sse"

    fun start(
        exposeOnLan: Boolean = false,
        authToken: String = "",
        enforceAuthEverywhere: Boolean = false
    ): Boolean {
        if (running.get()) {
            if (exposeOnLanFlag == exposeOnLan && activeAuthToken == authToken && enforceAuthOnLoopback == enforceAuthEverywhere) {
                refreshLanIp()
                return true
            }
            stop()
        }
        return runCatching {
            exposeOnLanFlag = exposeOnLan
            activeAuthToken = authToken.trim()
            enforceAuthOnLoopback = enforceAuthEverywhere

            val bindAddr = if (exposeOnLan) {
                InetAddress.getByName("0.0.0.0")
            } else {
                InetAddress.getByName("127.0.0.1")
            }
            val sock = runCatching { ServerSocket(preferredPort, 24, bindAddr) }
                .getOrElse { ServerSocket(0, 24, bindAddr) }
            serverSocket = sock
            boundPort = sock.localPort
            workerPool = Executors.newCachedThreadPool()
            running.set(true)

            publishState()

            acceptThread = Thread({
                while (running.get() && !sock.isClosed) {
                    val client = runCatching { sock.accept() }.getOrNull() ?: break
                    workerPool?.execute { handleClient(client) }
                }
            }, "EmbeddedMcpServer").apply {
                isDaemon = true
                start()
            }
            true
        }.getOrDefault(false)
    }

    fun updateAuth(authToken: String, enforceAuthEverywhere: Boolean = false) {
        activeAuthToken = authToken.trim()
        enforceAuthOnLoopback = enforceAuthEverywhere
        publishState()
    }

    fun refreshLanIp() {
        publishState()
    }

    fun stop() {
        running.set(false)
        sseSessions.values.forEach { s ->
            s.alive = false
            runCatching { s.socket.close() }
        }
        sseSessions.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { workerPool?.shutdownNow() }
        workerPool = null
        acceptThread = null
        publishState()
    }

    /**
     * Generates a ready-to-paste `mcpServers` JSON config for Claude Desktop, Cursor, Windsurf,
     * Gemini CLI, Cherry Studio, OpenWebUI, or any MCP-compatible AI client!
     */
    fun buildClientConfigJson(useSse: Boolean = false): String {
        val st = _state.value
        val targetUrl = if (useSse) st.primarySseUrl else st.primaryMcpUrl
        val needsToken = st.exposeOnLan && st.authEnabled && st.authToken.isNotBlank()
        val serverObj = buildJsonObject {
            put("url", targetUrl)
            if (useSse) {
                put("transport", "sse")
            }
            if (needsToken) {
                put("headers", buildJsonObject {
                    put("Authorization", "Bearer ${st.authToken}")
                })
            }
        }
        val root = buildJsonObject {
            put("mcpServers", buildJsonObject {
                put("ai-screen-translator", serverObj)
            })
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root)
    }

    private fun publishState(lastMethod: String = _state.value.lastMethod) {
        val detectedIp = if (exposeOnLanFlag) detectLanIpv4Address() else detectLanIpv4Address()
        _state.value = ServerState(
            isRunning = running.get(),
            boundPort = boundPort,
            exposeOnLan = exposeOnLanFlag,
            lanIp = detectedIp,
            authEnabled = activeAuthToken.isNotBlank(),
            authToken = activeAuthToken,
            requestCount = requestCounter.get(),
            activeSseClients = sseSessions.size,
            lastMethod = lastMethod
        )
    }

    private fun handleClient(socket: Socket) {
        var keepSocketOpenForSse = false
        try {
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val headerBytes = readUntilHeaderEnd(input) ?: return
            val headerText = String(headerBytes, Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty()
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0)?.uppercase().orEmpty()
            val rawTarget = parts.getOrNull(1).orEmpty()
            val path = rawTarget.substringBefore('?')
            val queryParams = parseQueryParams(rawTarget.substringAfter('?', ""))

            val headers = LinkedHashMap<String, String>()
            for (line in lines.drop(1)) {
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }

            // 1. CORS Preflight (for Web / Mobile AI clients)
            if (method == "OPTIONS") {
                writeCorsPreflight(output)
                return
            }

            // 2. Public health & discovery endpoints
            if (method == "GET" && (path == "/health" || path == "/")) {
                val st = _state.value
                val info = buildJsonObject {
                    put("status", "ok")
                    put("server", "AI Screen Translator MCP")
                    put("version", SERVER_VERSION)
                    put("protocolVersion", McpClient.MCP_PROTOCOL_VERSION)
                    put("streamableHttp", st.primaryMcpUrl)
                    put("sse", st.primarySseUrl)
                    put("toolsCount", ALL_TOOL_NAMES.size)
                    put("lanExposed", st.exposeOnLan)
                    put("authRequired", st.exposeOnLan && st.authEnabled)
                }.toString()
                writeHttpResponse(output, 200, "OK", info)
                return
            }

            // 3. Bearer Token Authentication Guard (enforced for external LAN requests or when enforceAuthOnLoopback=true)
            val remoteIsLoopback = socket.inetAddress?.isLoopbackAddress == true
            val requireAuth = activeAuthToken.isNotBlank() && (enforceAuthOnLoopback || !remoteIsLoopback)
            if (requireAuth && !isAuthorized(headers, queryParams)) {
                writeHttpResponse(
                    output,
                    401,
                    "Unauthorized",
                    """{"jsonrpc":"2.0","error":{"code":-32001,"message":"Unauthorized: missing or invalid Bearer token"}}"""
                )
                return
            }

            // 4. Legacy MCP SSE Transport: GET /sse (or GET /mcp with Accept: text/event-stream)
            val acceptHeader = headers["accept"].orEmpty().lowercase()
            if (method == "GET" && (path == "/sse" || (path == "/mcp" && acceptHeader.contains("text/event-stream")))) {
                keepSocketOpenForSse = true
                handleSseStream(socket, output, queryParams["token"])
                return
            }

            // 5. GET /mcp discovery (non-SSE browser inspect)
            if (method == "GET" && path == "/mcp") {
                val st = _state.value
                val info = buildJsonObject {
                    put("status", "ready")
                    put("server", "AI Screen Translator MCP")
                    put("transport", "streamable-http")
                    put("hint", "Send JSON-RPC 2.0 POST requests to /mcp or connect SSE at /sse")
                    put("url", st.primaryMcpUrl)
                }.toString()
                writeHttpResponse(output, 200, "OK", info)
                return
            }

            // 6. DELETE /mcp session termination
            if (method == "DELETE" && path == "/mcp") {
                writeHttpResponse(output, 200, "OK", """{"closed":true}""")
                return
            }

            // Read HTTP POST body
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val bodyBytes = ByteArray(contentLength.coerceIn(0, 2 * 1024 * 1024))
            var readTotal = 0
            while (readTotal < bodyBytes.size) {
                val n = input.read(bodyBytes, readTotal, bodyBytes.size - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            val bodyStr = String(bodyBytes, 0, readTotal, Charsets.UTF_8)

            // 7. Legacy SSE message endpoint: POST /messages?sessionId=<sid>
            if (method == "POST" && path == "/messages") {
                val sid = queryParams["sessionId"].orEmpty()
                val (statusCode, statusText, responseBody) = handleJsonRpc(bodyStr)
                val targetSse = sseSessions[sid]
                if (targetSse != null && targetSse.alive) {
                    if (responseBody.isNotEmpty()) {
                        sendSseEvent(targetSse, "message", responseBody)
                    }
                    writeHttpResponse(output, 202, "Accepted", """{"accepted":true}""")
                } else {
                    writeHttpResponse(output, statusCode, statusText, responseBody)
                }
                return
            }

            // 8. Standard Streamable HTTP: POST /mcp (or any other POST path)
            val (statusCode, statusText, responseBody) = handleJsonRpc(bodyStr)
            writeHttpResponse(output, statusCode, statusText, responseBody)
        } catch (_: Exception) {
            // Connection reset / client closed
        } finally {
            if (!keepSocketOpenForSse) {
                runCatching { socket.close() }
            }
        }
    }

    private fun handleSseStream(socket: Socket, output: OutputStream, queryToken: String?) {
        val sid = UUID.randomUUID().toString().replace("-", "").take(16)
        val sse = SseClientSession(sid, socket, output)
        sseSessions[sid] = sse
        publishState(lastMethod = "sse/connect")
        try {
            socket.soTimeout = 0 // long-lived SSE stream
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/event-stream; charset=utf-8\r\n")
                append("Cache-Control: no-cache, no-transform\r\n")
                append("Connection: keep-alive\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Access-Control-Expose-Headers: Mcp-Session-Id\r\n")
                append("Mcp-Session-Id: $sid\r\n\r\n")
            }
            synchronized(sse.writeLock) {
                output.write(headers.toByteArray(Charsets.ISO_8859_1))
                val tokenSuffix = if (!queryToken.isNullOrBlank()) "&token=${URLEncoder.encode(queryToken, "UTF-8")}" else ""
                val endpointEvent = "event: endpoint\ndata: /messages?sessionId=$sid$tokenSuffix\n\n"
                output.write(endpointEvent.toByteArray(Charsets.UTF_8))
                output.flush()
            }

            // Keep SSE connection alive with periodic comment pings until client closes or server stops
            while (running.get() && sse.alive && !socket.isClosed) {
                Thread.sleep(15_000L)
                if (!running.get() || !sse.alive || socket.isClosed) break
                synchronized(sse.writeLock) {
                    output.write(": keepalive\n\n".toByteArray(Charsets.UTF_8))
                    output.flush()
                }
            }
        } catch (_: Exception) {
            // Client disconnected cleanly
        } finally {
            sse.alive = false
            sseSessions.remove(sid)
            runCatching { socket.close() }
            publishState()
        }
    }

    private fun sendSseEvent(session: SseClientSession, eventName: String, dataJson: String) {
        runCatching {
            val payload = "event: $eventName\ndata: ${dataJson.replace("\n", "")}\n\n"
            synchronized(session.writeLock) {
                session.output.write(payload.toByteArray(Charsets.UTF_8))
                session.output.flush()
            }
        }.onFailure {
            session.alive = false
            sseSessions.remove(session.id)
        }
    }

    private fun isAuthorized(headers: Map<String, String>, queryParams: Map<String, String>): Boolean {
        val expected = activeAuthToken
        if (expected.isEmpty()) return true
        val authHeader = headers["authorization"].orEmpty().trim()
        val bearer = if (authHeader.startsWith("Bearer ", ignoreCase = true)) {
            authHeader.substring(7).trim()
        } else {
            authHeader
        }
        val apiKeyHeader = headers["x-api-key"].orEmpty().trim()
        val queryToken = queryParams["token"].orEmpty().trim()
        return bearer == expected || apiKeyHeader == expected || queryToken == expected
    }

    private fun handleJsonRpc(rawJson: String): Triple<Int, String, String> {
        val root = runCatching { AiProviderSupport.json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return Triple(400, "Bad Request", jsonRpcError(null, -32700, "Parse error"))

        val id: JsonElement? = root["id"]
        val method = root["method"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val params = root["params"]?.jsonObject ?: buildJsonObject {}

        requestCounter.incrementAndGet()
        publishState(lastMethod = method)

        return when (method) {
            "initialize" -> {
                val result = buildJsonObject {
                    put("protocolVersion", McpClient.MCP_PROTOCOL_VERSION)
                    put("capabilities", buildJsonObject {
                        put("tools", buildJsonObject { put("listChanged", false) })
                        put("resources", buildJsonObject { put("subscribe", false); put("listChanged", false) })
                        put("prompts", buildJsonObject { put("listChanged", false) })
                    })
                    put("serverInfo", buildJsonObject {
                        put("name", "AI Screen Translator MCP")
                        put("version", SERVER_VERSION)
                    })
                    put(
                        "instructions",
                        "Connected to AI Screen Translator on Android! You can read the user's current screen text & translations, live subtitles, translation history, gaming glossary, translate text, or ask the screen AI assistant."
                    )
                }
                Triple(200, "OK", jsonRpcSuccess(id, result))
            }

            "notifications/initialized", "notifications/cancelled" -> Triple(202, "Accepted", "")

            "ping" -> Triple(200, "OK", jsonRpcSuccess(id, buildJsonObject {}))

            "tools/list" -> Triple(200, "OK", jsonRpcSuccess(id, buildToolsListResult()))

            "resources/list" -> Triple(200, "OK", jsonRpcSuccess(id, buildResourcesListResult()))

            "resources/read" -> {
                val uri = params["uri"]?.jsonPrimitive?.contentOrNull.orEmpty()
                Triple(200, "OK", jsonRpcSuccess(id, handleResourceRead(uri)))
            }

            "prompts/list" -> Triple(200, "OK", jsonRpcSuccess(id, buildPromptsListResult()))

            "prompts/get" -> {
                val name = params["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                Triple(200, "OK", jsonRpcSuccess(id, handlePromptGet(name)))
            }

            "tools/call" -> {
                val toolName = params["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val args = params["arguments"]?.jsonObject ?: buildJsonObject {}
                handleToolCall(id, toolName, args)
            }

            else -> Triple(200, "OK", jsonRpcError(id, -32601, "Method not found: $method"))
        }
    }

    private fun buildToolsListResult(): JsonObject = buildJsonObject {
        put("tools", buildJsonArray {
            add(toolSchema(
                name = TOOL_GET_LATEST_SCREEN,
                description = "Read the latest OCR text and translation captured from the user's Android screen",
                properties = buildJsonObject {},
                required = emptyList()
            ))
            add(toolSchema(
                name = TOOL_GET_LIVE_SUBTITLES,
                description = "Read the recent live continuous subtitles (videos/anime/games) currently running on the phone",
                properties = buildJsonObject {
                    put("limit", buildJsonObject { put("type", "integer"); put("description", "Max subtitle entries to return (default 10)") })
                },
                required = emptyList()
            ))
            add(toolSchema(
                name = TOOL_SEARCH_HISTORY,
                description = "Search the user's saved screen translation history on this Android device",
                properties = buildJsonObject {
                    put("query", buildJsonObject { put("type", "string"); put("description", "Search keyword (leave empty for most recent items)") })
                    put("limit", buildJsonObject { put("type", "integer"); put("description", "Max items to return (default 10)") })
                },
                required = emptyList()
            ))
            add(toolSchema(
                name = TOOL_TRANSLATE,
                description = "Translate screen text or dialogue naturally into Thai or any target language (no API key required)",
                properties = buildJsonObject {
                    put("text", buildJsonObject { put("type", "string"); put("description", "Text to translate") })
                    put("source_language", buildJsonObject { put("type", "string"); put("description", "Source language code (auto, en, zh-Hans, zh-Hant, ja, ko, th)") })
                    put("target_language", buildJsonObject { put("type", "string"); put("description", "Target language code (th, en, zh-Hans, ja, ko, etc.)") })
                },
                required = listOf("text")
            ))
            add(toolSchema(
                name = TOOL_ASK_SCREEN_AI,
                description = "Ask the on-device Gemini-style Screen AI Assistant to solve, explain, or summarize the current screen or a custom question",
                properties = buildJsonObject {
                    put("question", buildJsonObject { put("type", "string"); put("description", "Question or instruction") })
                    put("screen_text", buildJsonObject { put("type", "string"); put("description", "Optional screen context (defaults to latest screen OCR if empty)") })
                    put("target_language", buildJsonObject { put("type", "string"); put("description", "Response language code (default th)") })
                },
                required = listOf("question")
            ))
            add(toolSchema(
                name = TOOL_GLOSSARY,
                description = "Look up built-in and user-saved RPG/MOBA gaming glossary terms",
                properties = buildJsonObject {
                    put("text", buildJsonObject { put("type", "string"); put("description", "Text or term to match against glossary") })
                },
                required = listOf("text")
            ))
            add(toolSchema(
                name = TOOL_ADD_GLOSSARY,
                description = "Save a custom gaming/domain translation term into AI Screen Translator's glossary",
                properties = buildJsonObject {
                    put("source_term", buildJsonObject { put("type", "string") })
                    put("target_term", buildJsonObject { put("type", "string") })
                    put("game_title", buildJsonObject { put("type", "string") })
                },
                required = listOf("source_term", "target_term")
            ))
        })
    }

    private fun toolSchema(
        name: String,
        description: String,
        properties: JsonObject,
        required: List<String>
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        put("inputSchema", buildJsonObject {
            put("type", "object")
            put("properties", properties)
            if (required.isNotEmpty()) {
                put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
            }
        })
    }

    private fun buildResourcesListResult(): JsonObject = buildJsonObject {
        put("resources", buildJsonArray {
            add(buildJsonObject {
                put("uri", "screen://latest")
                put("name", "Latest Android Screen OCR & Translation")
                put("mimeType", "text/plain")
            })
            add(buildJsonObject {
                put("uri", "history://recent")
                put("name", "Recent Screen Translation History")
                put("mimeType", "text/plain")
            })
            add(buildJsonObject {
                put("uri", "glossary://gaming/default")
                put("name", "Built-in & Custom Gaming Glossary")
                put("mimeType", "text/plain")
            })
        })
    }

    private fun handleResourceRead(uri: String): JsonObject {
        val text = when (uri) {
            "screen://latest" -> formatLatestScreenText(bridge.getLatestScreen())
            "history://recent" -> formatHistoryList(bridge.searchHistory("", 15))
            else -> {
                val combined = GamingGlossaryManager.defaultGamingGlossary + bridge.getUserGlossary()
                combined.joinToString("\n") { "${it.sourceTerm} => ${it.targetTerm}" }
            }
        }
        return buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("uri", uri.ifEmpty { "glossary://gaming/default" })
                    put("mimeType", "text/plain")
                    put("text", text)
                })
            })
        }
    }

    private fun buildPromptsListResult(): JsonObject = buildJsonObject {
        put("prompts", buildJsonArray {
            add(buildJsonObject {
                put("name", "analyze_current_screen")
                put("description", "Analyze, explain, or solve whatever is currently shown on the user's Android screen")
            })
            add(buildJsonObject {
                put("name", "summarize_recent_translations")
                put("description", "Summarize the recent translated texts captured on the user's phone")
            })
        })
    }

    private fun handlePromptGet(name: String): JsonObject {
        val content = when (name) {
            "summarize_recent_translations" -> {
                val hist = formatHistoryList(bridge.searchHistory("", 12))
                "สรุปใจความสำคัญจากประวัติการแปลหน้าจอล่าสุดต่อไปนี้:\n\n$hist"
            }
            else -> {
                val latest = formatLatestScreenText(bridge.getLatestScreen())
                "ช่วยวิเคราะห์และอธิบายหรือหาคำตอบจากหน้าจอมือถือล่าสุดนี้:\n\n$latest"
            }
        }
        return buildJsonObject {
            put("description", "Prompt generated from live Android screen context")
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonObject {
                        put("type", "text")
                        put("text", content)
                    })
                })
            })
        }
    }

    private fun handleToolCall(id: JsonElement?, toolName: String, args: JsonObject): Triple<Int, String, String> {
        return when (toolName) {
            TOOL_GET_LATEST_SCREEN -> {
                val snap = bridge.getLatestScreen()
                Triple(200, "OK", jsonRpcSuccess(id, toolTextResult(formatLatestScreenText(snap))))
            }

            TOOL_GET_LIVE_SUBTITLES -> {
                val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 30)
                val subs = bridge.getLiveSubtitles().takeLast(limit)
                val text = if (subs.isEmpty()) {
                    "No live subtitles captured yet on the phone."
                } else {
                    subs.joinToString("\n") { "• ${it.originalText} => ${it.translatedText}" }
                }
                Triple(200, "OK", jsonRpcSuccess(id, toolTextResult(text)))
            }

            TOOL_SEARCH_HISTORY -> {
                val query = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 10).coerceIn(1, 30)
                val items = bridge.searchHistory(query, limit)
                Triple(200, "OK", jsonRpcSuccess(id, toolTextResult(formatHistoryList(items))))
            }

            TOOL_TRANSLATE -> {
                val text = args["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val sl = normalizeLangForFreeApi(args["source_language"]?.jsonPrimitive?.contentOrNull ?: "auto")
                val tl = normalizeLangForFreeApi(args["target_language"]?.jsonPrimitive?.contentOrNull ?: "th")
                val translated = translateKeyless(text, sl, tl)
                if (translated != null) {
                    Triple(200, "OK", jsonRpcSuccess(id, toolTextResult(translated)))
                } else {
                    Triple(200, "OK", jsonRpcSuccess(id, toolTextResult("Free MCP translation failed (check internet connection)", isError = true)))
                }
            }

            TOOL_ASK_SCREEN_AI -> {
                val question = args["question"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val explicitScreen = args["screen_text"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val screenCtx = explicitScreen.ifEmpty { bridge.getLatestScreen()?.originalText.orEmpty() }
                val targetCode = args["target_language"]?.jsonPrimitive?.contentOrNull ?: "th"
                val answer = bridge.askScreenAi(question, screenCtx, targetCode)
                if (!answer.isNullOrBlank()) {
                    Triple(200, "OK", jsonRpcSuccess(id, toolTextResult(answer)))
                } else {
                    Triple(200, "OK", jsonRpcSuccess(id, toolTextResult("AI Screen Assistant could not answer right now.", isError = true)))
                }
            }

            TOOL_GLOSSARY -> {
                val query = args["text"]?.jsonPrimitive?.contentOrNull
                    ?: args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val userGlossary = bridge.getUserGlossary()
                val matches = GamingGlossaryManager.findMatchingTerms(query, userGlossary)
                val out = if (matches.isEmpty()) "" else matches.joinToString("; ") { "${it.sourceTerm} = ${it.targetTerm}" }
                Triple(200, "OK", jsonRpcSuccess(id, toolTextResult(out)))
            }

            TOOL_ADD_GLOSSARY -> {
                val src = args["source_term"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val tgt = args["target_term"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val game = args["game_title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (src.isEmpty() || tgt.isEmpty()) {
                    Triple(200, "OK", jsonRpcSuccess(id, toolTextResult("source_term and target_term are required", isError = true)))
                } else {
                    val saved = bridge.addGlossaryTerm(src, tgt, "MCP", game)
                    val msg = if (saved) "Saved glossary term: $src => $tgt" else "Glossary storage unavailable"
                    Triple(200, "OK", jsonRpcSuccess(id, toolTextResult(msg, isError = !saved)))
                }
            }

            else -> Triple(200, "OK", jsonRpcError(id, -32601, "Unknown MCP tool: $toolName"))
        }
    }

    private fun toolTextResult(text: String, isError: Boolean = false): JsonObject = buildJsonObject {
        put("isError", isError)
        put("content", buildJsonArray {
            add(buildJsonObject {
                put("type", "text")
                put("text", text)
            })
        })
    }

    private fun formatLatestScreenText(snap: ScreenSnapshot?): String {
        if (snap == null) return "No screen text captured yet. Start screen translation on the phone first."
        return buildString {
            appendLine("Service Status: ${snap.serviceStatus}")
            appendLine("Languages: ${snap.sourceLanguage} -> ${snap.targetLanguage} (${snap.providerName})")
            appendLine("Original Screen Text:")
            appendLine(snap.originalText)
            appendLine()
            appendLine("Translated Text:")
            append(snap.translatedText)
        }
    }

    private fun formatHistoryList(items: List<HistorySnapshot>): String {
        if (items.isEmpty()) return "No matching translation history found."
        return items.mapIndexed { idx, item ->
            val fav = if (item.isFavorite) "★ " else ""
            "${idx + 1}. $fav[${item.sourceLanguage}→${item.targetLanguage}] ${item.originalText} => ${item.translatedText}"
        }.joinToString("\n")
    }

    /**
     * Keyless Natural AI translation (Pollinations OpenAI-compatible) with Google GTX + Thai polisher
     * and MyMemory fallback. Preserves `[#0]`, `[#1]` batch markers for In-Place Screen Overlay!
     */
    private fun translateKeyless(text: String, sl: String, tl: String): String? {
        if (text.isBlank()) return ""
        val targetLang = TargetLanguage.fromCode(tl)
        if (targetLang == TargetLanguage.THAI) {
            FastFreeTranslator.exactThaiSlangLookup(text)?.let { return it }
        }
        val normalized = FastFreeTranslator.normalizeAllCapsForTranslation(text)
        if (normalized.trim().length >= 3) {
            val aiResult = translateViaKeylessAi(normalized, targetLang)
            if (!aiResult.isNullOrBlank()) {
                val polished = FastFreeTranslator.polishThaiNaturalness(aiResult, emptyList(), targetLang)
                if (com.aiscreentranslator.data.ai.TranslationEngine.isAcceptableOverlayTranslation(text, polished, targetLang)) {
                    return polished
                }
            }
        }
        val effectiveSl = if (sl == "auto") FastFreeTranslator.resolveGtxSourceLang(normalized, SourceLanguage.AUTO) else sl
        val gtx = translateViaGoogleGtx(normalized, effectiveSl, tl) ?: translateViaMyMemory(normalized, effectiveSl, tl) ?: return null
        return FastFreeTranslator.polishThaiNaturalness(gtx, emptyList(), targetLang)
    }

    private fun translateViaKeylessAi(text: String, target: TargetLanguage): String? {
        return runCatching {
            val shortClient = httpClient.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(9, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.SECONDS)
                .build()
            val payload = buildJsonObject {
                put("model", KeylessAiTranslator.DEFAULT_MODEL)
                put("temperature", 0.3)
                put("private", true)
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", PromptBuilder.buildScreenLocalizationPrompt(target, TranslationStyle.NATURAL))
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", text.trim())
                    })
                })
            }.toString()
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val req = Request.Builder()
                .url(KeylessAiTranslator.DEFAULT_ENDPOINT)
                .post(payload.toRequestBody(mediaType))
                .build()
            shortClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val root = AiProviderSupport.json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("message")?.jsonObject
                    ?.get("content")?.jsonPrimitive?.contentOrNull
                    ?.replace(Regex("(?s)<think>.*?</think>"), "")
                    ?.replace("```", "")
                    ?.trim()
                    ?.ifEmpty { null }
            }
        }.getOrNull()
    }

    private fun translateViaGoogleGtx(text: String, sl: String, tl: String): String? {
        return runCatching {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sl&tl=$tl&dt=t&q=$encoded"
            val req = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                val root = AiProviderSupport.json.parseToJsonElement(body).jsonArray
                val sentences = root.firstOrNull() as? JsonArray ?: return null
                val sb = StringBuilder()
                for (item in sentences) {
                    val seg = (item as? JsonArray)?.firstOrNull()?.jsonPrimitive?.contentOrNull
                    if (seg != null) sb.append(seg)
                }
                sb.toString().trim().ifEmpty { null }
            }
        }.getOrNull()
    }

    private fun translateViaMyMemory(text: String, sl: String, tl: String): String? {
        return runCatching {
            val src = if (sl == "auto") "en" else sl
            val encoded = URLEncoder.encode(text.take(500), "UTF-8")
            val url = "https://api.mymemory.translated.net/get?q=$encoded&langpair=$src|$tl"
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val root = AiProviderSupport.json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["responseData"]?.jsonObject?.get("translatedText")?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null }
            }
        }.getOrNull()
    }

    private fun normalizeLangForFreeApi(code: String): String = when (code.lowercase()) {
        "zh-hans", "zh-cn", "zh_cn" -> "zh-CN"
        "zh-hant", "zh-tw", "zh_tw" -> "zh-TW"
        "auto", "" -> "auto"
        else -> code.lowercase()
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault(pair.substring(0, idx))
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault(pair.substring(idx + 1))
                out[k] = v
            }
        }
        return out
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val buf = ArrayList<Byte>(512)
        var state = 0
        while (buf.size < 32_768) {
            val b = input.read()
            if (b == -1) return null
            buf.add(b.toByte())
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        return ByteArray(buf.size) { buf[it] }
    }

    private fun writeCorsPreflight(output: OutputStream) {
        val headers = buildString {
            append("HTTP/1.1 204 No Content\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, DELETE, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type, Authorization, Mcp-Session-Id, Accept, X-API-Key\r\n")
            append("Access-Control-Expose-Headers: Mcp-Session-Id\r\n")
            append("Access-Control-Max-Age: 86400\r\n")
            append("Content-Length: 0\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    private fun writeHttpResponse(output: OutputStream, code: Int, reason: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Headers: Content-Type, Authorization, Mcp-Session-Id, Accept, X-API-Key\r\n")
            append("Access-Control-Expose-Headers: Mcp-Session-Id\r\n")
            append("Mcp-Session-Id: $sessionId\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.ISO_8859_1))
        if (bytes.isNotEmpty()) output.write(bytes)
        output.flush()
    }

    private fun jsonRpcSuccess(id: JsonElement?, result: JsonObject): String = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("result", result)
    }.toString()

    private fun jsonRpcError(id: JsonElement?, code: Int, message: String): String = buildJsonObject {
        put("jsonrpc", "2.0")
        if (id != null) put("id", id)
        put("error", buildJsonObject {
            put("code", code)
            put("message", message)
        })
    }.toString()

    companion object {
        const val DEFAULT_PORT = 8765
        const val SERVER_VERSION = "2.1.0"
        const val DEFAULT_SERVER_NAME = "AI Screen Translator MCP (Built-in)"

        const val TOOL_GET_LATEST_SCREEN = "get_latest_screen_translation"
        const val TOOL_GET_LIVE_SUBTITLES = "get_live_subtitles"
        const val TOOL_SEARCH_HISTORY = "search_translation_history"
        const val TOOL_TRANSLATE = "translate_screen_text"
        const val TOOL_ASK_SCREEN_AI = "ask_screen_ai"
        const val TOOL_GLOSSARY = "lookup_gaming_glossary"
        const val TOOL_ADD_GLOSSARY = "add_gaming_glossary_term"

        val ALL_TOOL_NAMES = listOf(
            TOOL_GET_LATEST_SCREEN,
            TOOL_GET_LIVE_SUBTITLES,
            TOOL_SEARCH_HISTORY,
            TOOL_TRANSLATE,
            TOOL_ASK_SCREEN_AI,
            TOOL_GLOSSARY,
            TOOL_ADD_GLOSSARY
        )

        private val prettyJson = kotlinx.serialization.json.Json { prettyPrint = true }

        /**
         * Detects the device's active Wi-Fi / LAN IPv4 address (prefers 192.168.x.x / 10.x.x.x / wlan0)
         * without requiring location permissions.
         */
        fun detectLanIpv4Address(): String? {
            return runCatching {
                val candidates = mutableListOf<Pair<Int, String>>()
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                    val nameLower = iface.name.lowercase()
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            val ip = addr.hostAddress ?: continue
                            val priority = when {
                                nameLower.startsWith("wlan") -> 0
                                nameLower.startsWith("ap") || nameLower.startsWith("swlan") -> 1
                                ip.startsWith("192.168.") -> 2
                                ip.startsWith("10.") -> 3
                                ip.startsWith("172.") -> 4
                                else -> 5
                            }
                            candidates.add(priority to ip)
                        }
                    }
                }
                candidates.minByOrNull { it.first }?.second
            }.getOrNull()
        }
    }
}
