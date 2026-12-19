package com.aiscreentranslator.data.ai

import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.translation.PromptBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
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
 * Google Gemini REST API provider (bug-fixed edition):
 * - Normalizes endpoint & strips accidental `models/` prefix on modelName
 * - Filters out Gemini 2.5 internal thinking parts (`thought: true`) so reasoning never pollutes output
 * - Supports unlimited Max Tokens (omits `maxOutputTokens` when null/0; accepts ANY positive integer!)
 * - Detects `MAX_TOKENS` / `SAFETY` finishReason cleanly
 */
class GeminiTranslationProvider(
    private val baseClient: OkHttpClient
) : AiTranslationProvider {

    override val providerName: String = "Google Gemini"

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

        val url = buildGeminiUrl(config.endpoint, config.modelName)

        val payload = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject { put("text", systemPrompt) })
                })
            })
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", userPrompt) })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", config.temperature.toDouble())
                // Support unlimited Max Tokens: only send maxOutputTokens if explicitly set (> 0)
                val maxTok = config.maxTokens
                if (maxTok != null && maxTok > 0) {
                    put("maxOutputTokens", maxTok)
                }
                put("responseMimeType", "application/json")
            })
        }

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val startMs = System.currentTimeMillis()

        AiProviderSupport.executeWithRetry(apiKeyToRedact = apiKey) {
            val reqBuilder = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody(mediaType))
                .header("Content-Type", "application/json")

            if (apiKey.isNotBlank()) {
                reqBuilder.header("x-goog-api-key", apiKey.trim())
            }

            client.newCall(reqBuilder.build()).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@executeWithRetry TranslationOutcome.Failure(
                        AiProviderSupport.mapHttpError(
                            code = response.code,
                            rawBody = bodyStr,
                            retryAfterHeader = response.header("Retry-After"),
                            apiKeyToRedact = apiKey
                        )
                    )
                }

                val extracted = extractGeminiResult(bodyStr)
                if (extracted.text.isNullOrBlank()) {
                    val reason = extracted.finishReason ?: "EMPTY"
                    return@executeWithRetry TranslationOutcome.Failure(
                        TranslationError.ProviderFailure(
                            code = response.code,
                            detail = "Gemini returned empty text (finishReason=$reason)"
                        )
                    )
                }

                val latency = System.currentTimeMillis() - startMs
                TranslationOutcome.Success(
                    AiProviderSupport.parseStructuredResponse(
                        rawText = extracted.text,
                        request = request,
                        providerName = "$providerName (${config.modelName.removePrefix("models/")})",
                        latencyMs = latency,
                        wasTruncated = extracted.finishReason.equals("MAX_TOKENS", ignoreCase = true)
                    )
                )
            }
        }
    }

    private data class GeminiExtracted(val text: String?, val finishReason: String?)

    private fun extractGeminiResult(responseBody: String): GeminiExtracted {
        val root = runCatching { AiProviderSupport.json.parseToJsonElement(responseBody).jsonObject }.getOrNull()
            ?: return GeminiExtracted(null, "INVALID_JSON")
        val candidates = root["candidates"]?.jsonArray ?: return GeminiExtracted(null, "NO_CANDIDATES")
        val firstCandidate = candidates.firstOrNull()?.jsonObject ?: return GeminiExtracted(null, "EMPTY_CANDIDATES")
        val finishReason = firstCandidate["finishReason"]?.jsonPrimitive?.contentOrNull
        val content = firstCandidate["content"]?.jsonObject ?: return GeminiExtracted(null, finishReason)
        val parts = content["parts"]?.jsonArray ?: return GeminiExtracted(null, finishReason)

        // Exclude Gemini 2.5 thinking parts (`thought: true`) so only the final JSON translation part is parsed
        val answerParts = parts.mapNotNull { part ->
            val obj = part as? JsonObject ?: return@mapNotNull null
            if (obj["thought"]?.jsonPrimitive?.booleanOrNull == true) return@mapNotNull null
            obj["text"]?.jsonPrimitive?.contentOrNull
        }
        val text = answerParts.joinToString("\n").ifBlank {
            // Fallback if every part had thought flag unexpectedly
            parts.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }.lastOrNull()
        }
        return GeminiExtracted(text, finishReason)
    }

    companion object {
        fun buildGeminiUrl(endpoint: String, modelName: String): String {
            val base = endpoint.trim().trimEnd('/')
            if (base.contains(":generateContent")) return base
            val cleanModel = modelName.trim().removePrefix("models/")
            return if (base.endsWith("/v1beta") || base.endsWith("/v1")) {
                "$base/models/$cleanModel:generateContent"
            } else if (base.endsWith("/models")) {
                "$base/$cleanModel:generateContent"
            } else {
                "$base/v1beta/models/$cleanModel:generateContent"
            }
        }
    }
}
