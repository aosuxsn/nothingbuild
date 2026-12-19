package com.aiscreentranslator.data.mcp

import com.aiscreentranslator.domain.model.TranslationRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Coordinates active MCP servers, caches discovered tools/sessions, and provides:
 * 1. Context enrichment via MCP lookup/glossary tools or resources
 * 2. Direct translation invocation via an MCP server's translation tool
 */
class McpManager(
    private val mcpClient: McpClient,
    private val loadServers: suspend () -> List<McpServerConfig>,
    private val loadTokenForServer: (Long) -> String
) {
    private val _serverStatuses = MutableStateFlow<Map<Long, McpConnectionStatus>>(emptyMap())
    val serverStatuses: StateFlow<Map<Long, McpConnectionStatus>> = _serverStatuses.asStateFlow()

    data class EnrichmentOutput(
        val contextText: String,
        val toolsUsed: List<String>
    )

    suspend fun connectServer(config: McpServerConfig, explicitToken: String? = null): McpConnectionStatus {
        setStatus(config.id, McpConnectionStatus.Connecting)
        val token = explicitToken ?: loadTokenForServer(config.id)
        val status = mcpClient.connectAndDiscover(config, token)
        setStatus(config.id, status)
        return status
    }

    suspend fun disconnectServer(serverId: Long) {
        setStatus(serverId, McpConnectionStatus.Disconnected)
    }

    /**
     * Queries enabled MCP servers for additional glossary/context information to feed into the AI translator.
     */
    suspend fun enrichContext(request: TranslationRequest): EnrichmentOutput {
        val enabledServers = runCatching { loadServers().filter { it.enabled } }.getOrDefault(emptyList())
        if (enabledServers.isEmpty()) return EnrichmentOutput("", emptyList())

        val snippets = mutableListOf<String>()
        val usedTools = mutableListOf<String>()

        for (server in enabledServers) {
            val status = ensureConnected(server) as? McpConnectionStatus.Connected ?: continue
            val token = loadTokenForServer(server.id)

            // Prefer explicitly configured tool, else pick a context/glossary/lookup/search tool
            val candidateTool = pickTool(
                tools = status.tools,
                preferred = server.preferredToolName,
                keywords = listOf("glossary", "context", "lookup", "search", "terminology", "dict", "memory", "translate")
            )

            if (candidateTool != null) {
                val args = buildJsonObject {
                    put("text", request.text)
                    put("query", request.text)
                    put("source_language", request.sourceLanguageHint.code)
                    put("target_language", request.targetLanguage.code)
                    put("style", request.style.id)
                }
                val result = runCatching {
                    mcpClient.callTool(server, token, status.sessionId, candidateTool.name, args)
                }.getOrNull()

                if (result != null && !result.isError && result.textContent.isNotBlank()) {
                    snippets.add("[MCP ${server.name}/${candidateTool.name}]: ${result.textContent.take(1000)}")
                    usedTools.add("${server.name}:${candidateTool.name}")
                }
            } else if (status.resources.isNotEmpty()) {
                val res = status.resources.first()
                val content = runCatching {
                    mcpClient.readResource(server, token, status.sessionId, res.uri)
                }.getOrNull()
                if (!content.isNullOrBlank()) {
                    snippets.add("[MCP Resource ${res.name}]: ${content.take(1000)}")
                    usedTools.add("${server.name}:${res.name}")
                }
            }
        }

        return EnrichmentOutput(
            contextText = snippets.joinToString("\n\n"),
            toolsUsed = usedTools
        )
    }

    /**
     * Attempts direct translation via an enabled MCP server's translation tool.
     * Returns Pair(translatedText, usedToolLabel) or null if no direct tool succeeded.
     */
    suspend fun translateDirectly(request: TranslationRequest): Pair<String, String>? {
        val enabledServers = runCatching { loadServers().filter { it.enabled } }.getOrDefault(emptyList())
        for (server in enabledServers) {
            val status = ensureConnected(server) as? McpConnectionStatus.Connected ?: continue
            val token = loadTokenForServer(server.id)
            val tool = pickTool(
                tools = status.tools,
                preferred = server.preferredToolName,
                keywords = listOf("translate", "translator", "localize")
            ) ?: status.tools.firstOrNull() ?: continue

            val args = buildJsonObject {
                put("text", request.text)
                put("source_language", request.sourceLanguageHint.code)
                put("target_language", request.targetLanguage.code)
                put("style", request.style.id)
            }
            val result = runCatching {
                mcpClient.callTool(server, token, status.sessionId, tool.name, args)
            }.getOrNull()

            if (result != null && !result.isError && result.textContent.isNotBlank()) {
                return result.textContent.trim() to "${server.name}:${tool.name}"
            }
        }
        return null
    }

    private suspend fun ensureConnected(config: McpServerConfig): McpConnectionStatus {
        val existing = _serverStatuses.value[config.id]
        if (existing is McpConnectionStatus.Connected) return existing
        return connectServer(config)
    }

    private fun pickTool(
        tools: List<McpToolInfo>,
        preferred: String,
        keywords: List<String>
    ): McpToolInfo? {
        if (tools.isEmpty()) return null
        if (preferred.isNotBlank()) {
            tools.firstOrNull { it.name.equals(preferred.trim(), ignoreCase = true) }?.let { return it }
        }
        return tools.firstOrNull { tool ->
            val lower = "${tool.name} ${tool.description}".lowercase()
            keywords.any { lower.contains(it) }
        }
    }

    private fun setStatus(serverId: Long, status: McpConnectionStatus) {
        _serverStatuses.value = _serverStatuses.value.toMutableMap().apply {
            put(serverId, status)
        }
    }
}
