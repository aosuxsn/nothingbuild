package com.aiscreentranslator.data.ai

import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.StructuredAiTranslationPayload
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.model.TranslationResult
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Provider-agnostic interface so AI backends (Gemini, OpenAI-compatible, Custom Proxy, Demo)
 * can be swapped cleanly without changing OCR or UI layers.
 */
interface AiTranslationProvider {
    val providerName: String

    suspend fun translate(
        request: TranslationRequest,
        config: AiConfig,
        apiKey: String
    ): TranslationOutcome

    suspend fun testConnection(
        config: AiConfig,
        apiKey: String,
        targetLanguage: TargetLanguage = TargetLanguage.THAI
    ): TranslationOutcome {
        return translate(
            request = TranslationRequest(
                text = "Hello! Ready to translate.",
                sourceLanguageHint = SourceLanguage.ENGLISH,
                targetLanguage = targetLanguage,
                requestAlternatives = false
            ),
            config = config,
            apiKey = apiKey
        )
    }
}

/**
 * Shared JSON parsing (with truncated-JSON recovery!), retry with exponential backoff,
 * HTTP error mapping, and API-key redaction helpers.
 */
object AiProviderSupport {

    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun buildHttpClient(baseClient: OkHttpClient, timeoutSeconds: Int): OkHttpClient {
        val safeTimeout = timeoutSeconds.coerceIn(5, 300).toLong()
        return baseClient.newBuilder()
            .connectTimeout(safeTimeout, TimeUnit.SECONDS)
            .readTimeout(safeTimeout, TimeUnit.SECONDS)
            .writeTimeout(safeTimeout, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Retries transient network/5xx errors up to [maxRetries] times with exponential backoff.
     */
    suspend fun executeWithRetry(
        maxRetries: Int = 2,
        apiKeyToRedact: String = "",
        block: suspend () -> TranslationOutcome
    ): TranslationOutcome {
        var attempt = 0
        var lastOutcome: TranslationOutcome = TranslationOutcome.Failure(TranslationError.NetworkUnavailable)
        while (attempt <= maxRetries) {
            lastOutcome = try {
                block()
            } catch (e: SocketTimeoutException) {
                TranslationOutcome.Failure(TranslationError.Timeout)
            } catch (e: UnknownHostException) {
                TranslationOutcome.Failure(TranslationError.NetworkUnavailable)
            } catch (e: IOException) {
                TranslationOutcome.Failure(TranslationError.NetworkUnavailable)
            } catch (e: Exception) {
                TranslationOutcome.Failure(
                    TranslationError.ProviderFailure(
                        code = -1,
                        detail = redactSecrets(e.message ?: "Unexpected error", apiKeyToRedact)
                    )
                )
            }

            if (lastOutcome is TranslationOutcome.Success) return lastOutcome

            val failure = (lastOutcome as TranslationOutcome.Failure).error
            val isRetryable = when (failure) {
                is TranslationError.Timeout,
                is TranslationError.NetworkUnavailable -> true
                is TranslationError.ProviderFailure -> failure.code in 500..599
                else -> false
            }

            if (!isRetryable || attempt == maxRetries) {
                return lastOutcome
            }
            val backoffMs = 600L * (1 shl attempt)
            delay(backoffMs)
            attempt++
        }
        return lastOutcome
    }

    fun mapHttpError(
        code: Int,
        rawBody: String?,
        retryAfterHeader: String?,
        apiKeyToRedact: String
    ): TranslationError {
        val safeDetail = redactSecrets(rawBody.orEmpty().take(350), apiKeyToRedact)
        return when (code) {
            401, 403 -> TranslationError.Unauthorized
            429 -> TranslationError.QuotaExceeded(retryAfterHeader?.toIntOrNull())
            408, 504 -> TranslationError.Timeout
            else -> TranslationError.ProviderFailure(code = code, detail = safeDetail)
        }
    }

    /**
     * Parses structured JSON emitted by the LLM with resilient recovery for:
     * 1. Markdown code fences (```json ... ```)
     * 2. Truncated JSON due to MAX_TOKENS (recovers the `"translation"` string cleanly instead of leaking raw JSON!)
     * 3. Plain-text fallback when custom/smaller models ignore JSON formatting
     */
    fun parseStructuredResponse(
        rawText: String,
        request: TranslationRequest,
        providerName: String,
        latencyMs: Long,
        wasTruncated: Boolean = false
    ): TranslationResult {
        val cleaned = extractJsonObject(rawText)
        val parsed = runCatching {
            json.decodeFromString<StructuredAiTranslationPayload>(cleaned)
        }.getOrNull()

        if (parsed != null && parsed.translation.isNotBlank()) {
            val confidenceWarning = buildConfidenceWarning(
                uncertainMeaning = parsed.uncertain_meaning,
                ocrLowConfidence = request.ocrHasLowConfidence,
                wasTruncated = wasTruncated
            )

            return TranslationResult(
                originalText = request.text,
                translatedText = parsed.translation.trim(),
                alternatives = parsed.alternatives
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it != parsed.translation.trim() }
                    .distinct()
                    .take(3),
                detectedLanguage = SourceLanguage.fromCode(parsed.detected_language).let {
                    if (it == SourceLanguage.AUTO) request.sourceLanguageHint else it
                },
                targetLanguage = request.targetLanguage,
                style = request.style,
                toneNote = parsed.tone_note.trim().ifEmpty { null },
                preservedTerms = parsed.preserved_terms.map { it.trim() }.filter { it.isNotEmpty() },
                confidenceWarning = confidenceWarning,
                usedContextCount = request.contextTurns.size,
                providerName = providerName,
                latencyMs = latencyMs,
                isDemoResult = false
            )
        }

        // Recovery #1: If JSON was truncated mid-output (e.g. MAX_TOKENS), extract "translation" field cleanly!
        val recoveredTranslation = recoverTranslationFieldFromBrokenJson(rawText)
        val finalText = (recoveredTranslation ?: rawText.trim().removeSurrounding("```").trim())
            .ifBlank { rawText.trim() }

        return TranslationResult(
            originalText = request.text,
            translatedText = finalText,
            alternatives = emptyList(),
            detectedLanguage = request.sourceLanguageHint,
            targetLanguage = request.targetLanguage,
            style = request.style,
            confidenceWarning = buildConfidenceWarning(
                uncertainMeaning = false,
                ocrLowConfidence = request.ocrHasLowConfidence,
                wasTruncated = wasTruncated || recoveredTranslation != null
            ),
            usedContextCount = request.contextTurns.size,
            providerName = providerName,
            latencyMs = latencyMs,
            isDemoResult = false
        )
    }

    fun redactSecrets(input: String, apiKey: String): String {
        var result = input
        if (apiKey.length >= 6) {
            result = result.replace(apiKey, "[REDACTED]")
        }
        result = result.replace(Regex("(key=)[^&\\s\"']+"), "\$1[REDACTED]")
        result = result.replace(Regex("(Bearer\\s+)[A-Za-z0-9._\\-]+"), "\$1[REDACTED]")
        return result
    }

    private fun buildConfidenceWarning(
        uncertainMeaning: Boolean,
        ocrLowConfidence: Boolean,
        wasTruncated: Boolean
    ): String? {
        val notes = mutableListOf<String>()
        if (wasTruncated) {
            notes.add("คำตอบถูกตัดเนื่องจาก Max Tokens แนะนำให้เพิ่ม Max Tokens หรือตั้งเป็น Unlimited")
        }
        if (ocrLowConfidence) {
            notes.add("OCR มีความมั่นใจต่ำ กรุณาตรวจสอบข้อความต้นฉบับ")
        }
        if (uncertainMeaning) {
            notes.add("บริบทอาจยังไม่ครบถ้วน")
        }
        return if (notes.isEmpty()) null else notes.joinToString(" • ")
    }

    private fun extractJsonObject(raw: String): String {
        val trimmed = raw.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) {
            trimmed.substring(start, end + 1)
        } else {
            trimmed
        }
    }

    private fun recoverTranslationFieldFromBrokenJson(raw: String): String? {
        val markerRegex = Regex("\"translation\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)")
        val match = markerRegex.find(raw) ?: return null
        val captured = match.groupValues.getOrNull(1)?.trim() ?: return null
        if (captured.isEmpty()) return null
        return captured
            .replace("\\n", "\n")
            .replace("\\t", "\t")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
    }
}
