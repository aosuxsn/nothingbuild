package com.aiscreentranslator.data.ai

import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.translation.PromptBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Custom Translation / Backend Proxy Endpoint provider.
 * Sends configurable target_language and optional unlimited max_tokens.
 */
class CustomEndpointProvider(
    private val baseClient: OkHttpClient
) : AiTranslationProvider {

    override val providerName: String = "Custom Endpoint"

    override suspend fun translate(
        request: TranslationRequest,
        config: AiConfig,
        apiKey: String
    ): TranslationOutcome = withContext(Dispatchers.IO) {
        val url = config.endpoint.trim()
        if (url.isBlank() || (!url.startsWith("https://") && !url.startsWith("http://"))) {
            return@withContext TranslationOutcome.Failure(
                TranslationError.InvalidInput("กรุณาระบุ Custom Endpoint URL ที่ถูกต้อง (เริ่มต้นด้วย https://)")
            )
        }
        if (apiKey.isBlank() && !config.useBackendProxy) {
            return@withContext TranslationOutcome.Failure(TranslationError.ApiKeyMissing)
        }

        val client = AiProviderSupport.buildHttpClient(baseClient, config.timeoutSeconds)
        val payload = buildJsonObject {
            put("text", request.text)
            put("source_language", request.sourceLanguageHint.code)
            put("target_language", request.targetLanguage.code)
            put("style", request.style.id)
            put("gaming_mode", request.gamingModeEnabled)
            put("model", config.modelName.trim())
            put("temperature", config.temperature.toDouble())
            val maxTok = config.maxTokens
            if (maxTok != null && maxTok > 0) {
                put("max_tokens", maxTok)
            }
            put("system_prompt", PromptBuilder.buildSystemPrompt(request))
            put("user_prompt", PromptBuilder.buildUserPrompt(request))
            put("context", buildJsonArray {
                request.contextTurns.forEach { turn ->
                    add(buildJsonObject {
                        put("original", turn.originalText)
                        put("translated", turn.translatedText)
                    })
                }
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
                reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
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

                val normalizedJson = normalizeCustomResponse(bodyStr)
                val latency = System.currentTimeMillis() - startMs
                TranslationOutcome.Success(
                    AiProviderSupport.parseStructuredResponse(
                        rawText = normalizedJson,
                        request = request,
                        providerName = providerName,
                        latencyMs = latency
                    )
                )
            }
        }
    }

    private fun normalizeCustomResponse(bodyStr: String): String {
        val root = runCatching { AiProviderSupport.json.parseToJsonElement(bodyStr).jsonObject }.getOrNull()
            ?: return bodyStr
        if (root.containsKey("translation")) return bodyStr
        val altField = root["translatedText"]?.jsonPrimitive?.contentOrNull
            ?: root["translated_text"]?.jsonPrimitive?.contentOrNull
            ?: root["result"]?.jsonPrimitive?.contentOrNull
        return if (altField != null) {
            buildJsonObject {
                put("translation", altField)
                put("detected_language", root["detected_language"]?.jsonPrimitive?.contentOrNull ?: "auto")
            }.toString()
        } else {
            bodyStr
        }
    }
}
