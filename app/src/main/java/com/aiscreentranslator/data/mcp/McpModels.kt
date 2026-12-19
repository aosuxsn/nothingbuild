package com.aiscreentranslator.data.mcp

/**
 * Domain models for Model Context Protocol (MCP) Streamable HTTP / JSON-RPC 2.0 integration.
 */
data class McpServerConfig(
    val id: Long = 0L,
    val name: String,
    val serverUrl: String,
    val enabled: Boolean = true,
    val authHeaderName: String = "Authorization",
    val preferredToolName: String = "",
    val timeoutSeconds: Int = 20
)

data class McpToolInfo(
    val name: String,
    val description: String = "",
    val inputSchemaJson: String = "{}"
)

data class McpResourceInfo(
    val uri: String,
    val name: String,
    val description: String = "",
    val mimeType: String = ""
)

data class McpToolCallResult(
    val toolName: String,
    val textContent: String,
    val isError: Boolean = false
)

sealed class McpConnectionStatus {
    data object Disconnected : McpConnectionStatus()
    data object Connecting : McpConnectionStatus()
    data class Connected(
        val serverName: String,
        val protocolVersion: String,
        val tools: List<McpToolInfo>,
        val resources: List<McpResourceInfo>,
        val sessionId: String? = null
    ) : McpConnectionStatus()

    data class Error(val message: String) : McpConnectionStatus()
}
