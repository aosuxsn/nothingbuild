package com.aiscreentranslator.data.mcp

import com.aiscreentranslator.data.ai.AiProviderSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Standards-compliant Model Context Protocol (MCP) Client over Streamable HTTP (JSON-RPC 2.0 + SSE).
 * Implements:
 * - `initialize` + `notifications/initialized` handshake with `Mcp-Session-Id` header persistence
 * - `tools/list` tool discovery
 * - `tools/call` tool invocation
 * - `resources/list` & `resources/read` resource loading
 * - Transparent parsing of both `application/json` and `text/event-stream` (SSE) MCP responses
 */
class McpClient(
    private val baseClient: OkHttpClient
) {
    private val rpcId = AtomicInteger(1)
    private val mediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * Performs full MCP handshake (`initialize` -> `notifications/initialized`) and discovers tools & resources.
     */
    suspend fun connectAndDiscover(
        config: McpServerConfig,
        authToken: String = ""
    ): McpConnectionStatus = withContext(Dispatchers.IO) {
        val url = config.serverUrl.trim()
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            return@withContext McpConnectionStatus.Error("Invalid MCP Server URL (must start with https:// or http://)")
        }

        val client = buildClient(config.timeoutSeconds)
        try {
            val initParams = buildJsonObject {
                put("protocolVersion", MCP_PROTOCOL_VERSION)
                put("capabilities", buildJsonObject {
                    put("tools", buildJsonObject {})
                    put("resources", buildJsonObject {})
                })
                put("clientInfo", buildJsonObject {
                    put("name", "AIScreenTranslator")
                    put("version", "1.1.0")
                })
            }

            val initResp = sendRpc(
                client = client,
                config = config,
                authToken = authToken,
                sessionId = null,
                method = "initialize",
                params = initParams
            )

            if (initResp.errorMessage != null) {
                return@withContext McpConnectionStatus.Error(initResp.errorMessage)
            }

            val sessionId = initResp.sessionId
            val resultObj = initResp.result?.jsonObject
            val protocolVersion = resultObj?.get("protocolVersion")?.jsonPrimitive?.contentOrNull ?: MCP_PROTOCOL_VERSION
            val serverInfo = resultObj?.get("serverInfo")?.jsonObject
            val serverName = serverInfo?.get("name")?.jsonPrimitive?.contentOrNull ?: config.name

            // Send initialized notification (best effort per MCP spec)
            runCatching {
                sendNotification(
                    client = client,
                    config = config,
                    authToken = authToken,
                    sessionId = sessionId,
                    method = "notifications/initialized"
                )
            }

            val tools = listToolsInternal(client, config, authToken, sessionId)
            val resources = runCatching { listResourcesInternal(client, config, authToken, sessionId) }.getOrDefault(emptyList())

            McpConnectionStatus.Connected(
                serverName = serverName,
                protocolVersion = protocolVersion,
                tools = tools,
                resources = resources,
                sessionId = sessionId
            )
        } catch (e: Exception) {
            McpConnectionStatus.Error(
                AiProviderSupport.redactSecrets(e.message ?: "Failed to connect to MCP server", authToken)
            )
        }
    }

    /**
     * Calls a specific MCP tool (`tools/call`) with JSON arguments and returns extracted text content.
     */
    suspend fun callTool(
        config: McpServerConfig,
        authToken: String,
        sessionId: String?,
        toolName: String,
        arguments: JsonObject
    ): McpToolCallResult = withContext(Dispatchers.IO) {
        val client = buildClient(config.timeoutSeconds)
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }

        val resp = sendRpc(
            client = client,
            config = config,
            authToken = authToken,
            sessionId = sessionId,
            method = "tools/call",
            params = params
        )

        if (resp.errorMessage != null) {
            return@withContext McpToolCallResult(toolName, resp.errorMessage, isError = true)
        }

        val resultObj = resp.result?.jsonObject
        val isError = resultObj?.get("isError")?.jsonPrimitive?.booleanOrNull == true
        val contentArr = resultObj?.get("content")?.jsonArray
        val textParts = contentArr?.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            obj["text"]?.jsonPrimitive?.contentOrNull
        }.orEmpty()

        val combinedText = if (textParts.isNotEmpty()) {
            textParts.joinToString("\n").trim()
        } else {
            resultObj?.toString().orEmpty()
        }

        McpToolCallResult(
            toolName = toolName,
            textContent = combinedText,
            isError = isError
        )
    }

    suspend fun readResource(
        config: McpServerConfig,
        authToken: String,
        sessionId: String?,
        uri: String
    ): String? = withContext(Dispatchers.IO) {
        val client = buildClient(config.timeoutSeconds)
        val params = buildJsonObject { put("uri", uri) }
        val resp = sendRpc(
            client = client,
            config = config,
            authToken = authToken,
            sessionId = sessionId,
            method = "resources/read",
            params = params
        )
        if (resp.errorMessage != null) return@withContext null
        val contents = resp.result?.jsonObject?.get("contents")?.jsonArray ?: return@withContext null
        contents.mapNotNull { item ->
            (item as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
        }.joinToString("\n").trim().ifEmpty { null }
    }

    private fun listToolsInternal(
        client: OkHttpClient,
        config: McpServerConfig,
        authToken: String,
        sessionId: String?
    ): List<McpToolInfo> {
        val resp = sendRpc(client, config, authToken, sessionId, "tools/list", buildJsonObject {})
        if (resp.errorMessage != null) return emptyList()
        val arr = resp.result?.jsonObject?.get("tools")?.jsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val schema = obj["inputSchema"]?.toString() ?: "{}"
            McpToolInfo(name = name, description = desc, inputSchemaJson = schema)
        }
    }

    private fun listResourcesInternal(
        client: OkHttpClient,
        config: McpServerConfig,
        authToken: String,
        sessionId: String?
    ): List<McpResourceInfo> {
        val resp = sendRpc(client, config, authToken, sessionId, "resources/list", buildJsonObject {})
        if (resp.errorMessage != null) return emptyList()
        val arr = resp.result?.jsonObject?.get("resources")?.jsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val uri = obj["uri"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: uri
            val desc = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val mime = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
            McpResourceInfo(uri = uri, name = name, description = desc, mimeType = mime)
        }
    }

    private data class RpcOutcome(
        val result: JsonElement? = null,
        val errorMessage: String? = null,
        val sessionId: String? = null
    )

    private fun sendRpc(
        client: OkHttpClient,
        config: McpServerConfig,
        authToken: String,
        sessionId: String?,
        method: String,
        params: JsonObject
    ): RpcOutcome {
        val id = rpcId.getAndIncrement()
        val bodyJson = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }

        val req = buildRequest(config, authToken, sessionId, bodyJson.toString())
        return client.newCall(req).execute().use { response ->
            val respSessionId = response.header("Mcp-Session-Id") ?: sessionId
            val rawBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return@use RpcOutcome(
                    errorMessage = "MCP HTTP ${response.code}: ${AiProviderSupport.redactSecrets(rawBody.take(220), authToken)}",
                    sessionId = respSessionId
                )
            }

            val contentType = response.header("Content-Type").orEmpty().lowercase()
            val jsonPayload = if (contentType.contains("text/event-stream") || rawBody.trimStart().startsWith("event:") || rawBody.trimStart().startsWith("data:")) {
                extractLastJsonFromSse(rawBody)
            } else {
                rawBody.trim()
            }

            if (jsonPayload.isBlank()) {
                return@use RpcOutcome(errorMessage = "Empty MCP response for $method", sessionId = respSessionId)
            }

            val root = runCatching { AiProviderSupport.json.parseToJsonElement(jsonPayload).jsonObject }.getOrNull()
                ?: return@use RpcOutcome(errorMessage = "Invalid JSON-RPC response from MCP server", sessionId = respSessionId)

            val rpcError = root["error"]?.jsonObject
            if (rpcError != null) {
                val msg = rpcError["message"]?.jsonPrimitive?.contentOrNull ?: "MCP RPC error"
                return@use RpcOutcome(errorMessage = msg, sessionId = respSessionId)
            }

            RpcOutcome(result = root["result"], sessionId = respSessionId)
        }
    }

    private fun sendNotification(
        client: OkHttpClient,
        config: McpServerConfig,
        authToken: String,
        sessionId: String?,
        method: String
    ) {
        val bodyJson = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
        }
        val req = buildRequest(config, authToken, sessionId, bodyJson.toString())
        client.newCall(req).execute().close()
    }

    private fun buildRequest(
        config: McpServerConfig,
        authToken: String,
        sessionId: String?,
        body: String
    ): Request {
        val builder = Request.Builder()
            .url(config.serverUrl.trim())
            .post(body.toRequestBody(mediaType))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")

        if (!sessionId.isNullOrBlank()) {
            builder.header("Mcp-Session-Id", sessionId)
        }
        if (authToken.isNotBlank()) {
            val headerName = config.authHeaderName.ifBlank { "Authorization" }
            val value = if (headerName.equals("Authorization", ignoreCase = true) && !authToken.startsWith("Bearer ", ignoreCase = true)) {
                "Bearer ${authToken.trim()}"
            } else {
                authToken.trim()
            }
            builder.header(headerName, value)
        }
        return builder.build()
    }

    private fun buildClient(timeoutSeconds: Int): OkHttpClient {
        val timeout = timeoutSeconds.coerceIn(5, 120).toLong()
        return baseClient.newBuilder()
            .connectTimeout(timeout, TimeUnit.SECONDS)
            .readTimeout(timeout, TimeUnit.SECONDS)
            .writeTimeout(timeout, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Parses Streamable HTTP `text/event-stream` SSE chunks and returns the final JSON-RPC message payload.
     */
    private fun extractLastJsonFromSse(sseBody: String): String {
        val dataLines = mutableListOf<String>()
        val events = mutableListOf<String>()
        for (line in sseBody.lineSequence()) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith("data:") -> {
                    val payload = trimmed.removePrefix("data:").trim()
                    if (payload.isNotEmpty() && payload != "[DONE]") {
                        dataLines.add(payload)
                    }
                }
                trimmed.isEmpty() && dataLines.isNotEmpty() -> {
                    events.add(dataLines.joinToString("\n"))
                    dataLines.clear()
                }
            }
        }
        if (dataLines.isNotEmpty()) {
            events.add(dataLines.joinToString("\n"))
        }
        return events.lastOrNull { it.trimStart().startsWith("{") }.orEmpty()
    }

    companion object {
        const val MCP_PROTOCOL_VERSION = "2025-03-26"
    }
}
