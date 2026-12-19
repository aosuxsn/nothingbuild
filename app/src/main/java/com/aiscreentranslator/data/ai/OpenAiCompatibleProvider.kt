package com.aiscreentranslator.data.ai

import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.AiProviderType
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.translation.PromptBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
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

/**
 * Bulletproof OpenAI-Compatible & OpenRouter Chat Completions provider:
 * - Auto-normalizes base `/v1` or `/api/v1` URLs -> `.../chat/completions`
 * - Automatically attaches `HTTP-Referer` & `X-Title` headers for OpenRouter (`:free` and paid models)
 * - Supports unlimited Max Tokens (omits `max_tokens` when null/0; accepts ANY positive integer!)
 * - Automatic compatibility fallbacks on HTTP 400/422:
 *   1. Drops `response_format` if rejected by model/provider
 *   2. Switches `max_tokens` -> `max_completion_tokens` if required (e.g. o1/o3/gpt-5)
 *   3. Merges `system` role into `user` message if model rejects system prompts
 * - Strips `<think>...</think>` tags from reasoning models and falls back gracefully if content is empty
 */
class OpenAiCompatibleProvider(
    private val baseClient: OkHttpClient
) : AiTranslationProvider {

    override val providerName: String = "OpenRouter / OpenAI-Compatible"

    override suspend fun translate(
        request: TranslationRequest,
        config: AiConfig,
        apiKey: String
    ): TranslationOutcome = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() && !config.useBackendProxy) {
            return@withContext TranslationOutcome.Failure(TranslationError.ApiKeyMissing)
        }

        val client = AiProviderSupport.buildHttpClient(baseClient, config.timeoutSeconds)
        val systemPrompt = PromptBuilder.buildSystemPrompt(request)
        val userPrompt = PromptBuilder.buildUserPrompt(request)
        val url = normalizeChatCompletionsUrl(config.endpoint, apiKey)
        val isOpenRouter = config.providerType == AiProviderType.OPENROUTER ||
            url.contains("openrouter.ai", ignoreCase = true) ||
            apiKey.trim().startsWith("sk-or-")
        val startMs = System.currentTimeMillis()

        AiProviderSupport.executeWithRetry(apiKeyToRedact = apiKey) {
            var useJsonResponseFormat = true
            var useMaxCompletionTokens = false
            var mergeSystemIntoUser = false
            var includeDisableReasoning = true

            var attemptOutcome: TranslationOutcome = TranslationOutcome.Failure(TranslationError.NetworkUnavailable)
            for (compatStep in 0..4) {
                val payload = buildPayload(
                    config = config,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    includeResponseFormat = useJsonResponseFormat,
                    useMaxCompletionTokens = useMaxCompletionTokens,
                    mergeSystemIntoUser = mergeSystemIntoUser,
                    includeDisableReasoning = includeDisableReasoning
                )
                val (code, bodyStr, retryAfter) = executePost(client, url, payload.toString(), apiKey, isOpenRouter)

                if (code in 200..299) {
                    val extracted = extractContent(bodyStr)
                    val usableText = extracted.text?.takeIf { it.isNotBlank() }
                    if (usableText == null) {
                        // Some reasoning models return empty content under strict json_object mode — retry without it!
                        if (useJsonResponseFormat) {
                            useJsonResponseFormat = false
                            continue
                        }
                        attemptOutcome = TranslationOutcome.Failure(
                            TranslationError.ProviderFailure(code = code, detail = "Provider returned empty choices content")
                        )
                    } else {
                        val latency = System.currentTimeMillis() - startMs
                        val label = if (isOpenRouter) "OpenRouter" else "OpenAI-Compatible"
                        attemptOutcome = TranslationOutcome.Success(
                            AiProviderSupport.parseStructuredResponse(
                                rawText = usableText,
                                request = request,
                                providerName = "$label (${config.modelName})",
                                latencyMs = latency,
                                wasTruncated = extracted.finishReason.equals("length", ignoreCase = true)
                            )
                        )
                    }
                    break
                }

                // Broad HTTP 400/422 compatibility adaptation (handles OpenRouter `:free`, Ollama, o1/o3, Gemma, etc.)
                val lowerBody = bodyStr.lowercase()
                if (code == 400 || code == 422) {
                    if (includeDisableReasoning && lowerBody.contains("reasoning")) {
                        includeDisableReasoning = false
                        continue
                    }
                    if (!useMaxCompletionTokens && lowerBody.contains("max_completion_tokens")) {
                        useMaxCompletionTokens = true
                        continue
                    }
                    if (useJsonResponseFormat) {
                        useJsonResponseFormat = false
                        continue
                    }
                    if (!mergeSystemIntoUser && (lowerBody.contains("system") || lowerBody.contains("developer") || lowerBody.contains("role"))) {
                        mergeSystemIntoUser = true
                        continue
                    }
                }

                attemptOutcome = TranslationOutcome.Failure(
                    AiProviderSupport.mapHttpError(
                        code = code,
                        rawBody = bodyStr,
                        retryAfterHeader = retryAfter,
                        apiKeyToRedact = apiKey
                    )
                )
                break
            }
            attemptOutcome
        }
    }

    private fun buildPayload(
        config: AiConfig,
        systemPrompt: String,
        userPrompt: String,
        includeResponseFormat: Boolean,
        useMaxCompletionTokens: Boolean,
        mergeSystemIntoUser: Boolean,
        includeDisableReasoning: Boolean
    ): JsonObject = buildJsonObject {
        put("model", config.modelName.trim())
        put("temperature", config.temperature.toDouble())
        val maxTok = config.maxTokens
        if (maxTok != null && maxTok > 0) {
            if (useMaxCompletionTokens) {
                put("max_completion_tokens", maxTok)
            } else {
                put("max_tokens", maxTok)
            }
        }
        if (includeResponseFormat) {
            put("response_format", buildJsonObject { put("type", "json_object") })
        }
        // For fast live/overlay translation on OpenRouter reasoning models that support disabling reasoning (e.g. nemotron), skip thinking for 3x speed!
        val modelLower = config.modelName.lowercase()
        if (includeDisableReasoning && (modelLower.contains("nemotron") || modelLower.contains("deepseek") || modelLower.contains("qwen"))) {
            put("reasoning", buildJsonObject { put("enabled", false) })
        }
        put("messages", buildJsonArray {
            if (mergeSystemIntoUser) {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", "$systemPrompt\n\n$userPrompt")
                })
            } else {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userPrompt)
                })
            }
        })
    }

    private fun executePost(
        client: OkHttpClient,
        url: String,
        jsonBody: String,
        apiKey: String,
        isOpenRouter: Boolean
    ): Triple<Int, String, String?> {
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val reqBuilder = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(mediaType))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")

        if (isOpenRouter) {
            reqBuilder.header("HTTP-Referer", "https://aiscreentranslator.app")
            reqBuilder.header("X-Title", "AI Screen Translator")
        }
        if (apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }
        return client.newCall(reqBuilder.build()).execute().use { resp ->
            Triple(resp.code, resp.body?.string().orEmpty(), resp.header("Retry-After"))
        }
    }

    private data class OpenAiExtracted(val text: String?, val finishReason: String?)

    private fun extractContent(responseBody: String): OpenAiExtracted {
        val root = runCatching { AiProviderSupport.json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: return OpenAiExtracted(null, null)
        val choices = root["choices"]?.jsonArray ?: return OpenAiExtracted(null, null)
        val first = choices.firstOrNull()?.jsonObject ?: return OpenAiExtracted(null, null)
        val finishReason = first["finish_reason"]?.jsonPrimitive?.contentOrNull
        val message = first["message"]?.jsonObject ?: return OpenAiExtracted(null, finishReason)
        val content = message["content"]?.jsonPrimitive?.contentOrNull
            ?.replace(Regex("<think>[\\s\\S]*?</think>"), "")
            ?.trim()
        return OpenAiExtracted(content, finishReason)
    }

    companion object {
        fun normalizeChatCompletionsUrl(endpoint: String, apiKey: String = ""): String {
            val trimmed = endpoint.trim().trimEnd('/')
            if (apiKey.trim().startsWith("sk-or-") && trimmed.contains("generativelanguage.googleapis.com", ignoreCase = true)) {
                return "https://openrouter.ai/api/v1/chat/completions"
            }
            return when {
                trimmed.endsWith("/chat/completions") -> trimmed
                trimmed.equals("https://openrouter.ai", ignoreCase = true) -> "$trimmed/api/v1/chat/completions"
                trimmed.equals("https://openrouter.ai/api", ignoreCase = true) -> "$trimmed/v1/chat/completions"
                trimmed.endsWith("/v1") || trimmed.endsWith("/api/v1") -> "$trimmed/chat/completions"
                trimmed.contains("openrouter.ai", ignoreCase = true) && !trimmed.contains("/chat/completions") ->
                    "https://openrouter.ai/api/v1/chat/completions"
                else -> trimmed
            }
        }
    }
}
