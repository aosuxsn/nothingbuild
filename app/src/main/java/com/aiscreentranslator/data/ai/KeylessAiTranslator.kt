package com.aiscreentranslator.data.ai

import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.domain.translation.PromptBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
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
import java.util.concurrent.TimeUnit

/**
 * Keyless natural-AI translator used to "refine" Fast Free (literal) results when the user
 * has NOT configured an API key. Sends ONE compact tagged batch (`[#N] text`) to a public,
 * no-key OpenAI-compatible endpoint and maps the tagged lines back to each block.
 *
 * Returns null entries for anything that failed — callers keep the fast translation then.
 */
class KeylessAiTranslator(
    baseClient: OkHttpClient,
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val model: String = DEFAULT_MODEL
) {
    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(14, TimeUnit.SECONDS)
        .callTimeout(16, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    val providerName: String = "AI Natural (ฟรี ไม่ใช้คีย์)"

    suspend fun translateBatch(
        texts: List<String>,
        targetLanguage: TargetLanguage,
        style: TranslationStyle
    ): List<String?> = withContext(Dispatchers.IO) {
        if (texts.isEmpty()) return@withContext emptyList()
        val userContent = buildTaggedInput(texts)
        val payload = buildJsonObject {
            put("model", model)
            put("temperature", 0.15)
            put("private", true)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", PromptBuilder.buildScreenLocalizationPrompt(targetLanguage, style))
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userContent)
                })
            })
        }.toString()

        val request = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        val content = runCatching {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string().orEmpty()
                val root = json.parseToJsonElement(body).jsonObject
                root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("message")?.jsonObject
                    ?.get("content")?.jsonPrimitive?.contentOrNull
            }
        }.getOrNull()

        if (content.isNullOrBlank()) return@withContext List(texts.size) { null }
        parseTaggedOutput(content, texts.size)
    }

    companion object {
        const val DEFAULT_ENDPOINT = "https://text.pollinations.ai/openai"
        const val DEFAULT_MODEL = "openai"

        fun buildTaggedInput(texts: List<String>): String =
            texts.mapIndexed { idx, t -> "[#$idx] ${FastFreeTranslator.joinWrappedLines(t)}" }.joinToString("\n")

        // Tolerates "[#1]", "[# 1]", "[#1]:" and "[#1] -" (small models are sloppy with the exact tag format).
        private val tagRegex = Regex("\\[\\s*#\\s*(\\d+)\\s*]\\s*[:：.\\-–]?\\s*")

        private fun stripReplyNoise(raw: String): String = raw
            .replace(Regex("(?s)<think>.*?</think>"), "")
            .replace("```", "")
            .trim()

        /**
         * Extracts `id -> text` for every "[#id] text" segment (segment text flattened onto one line).
         * Empty when the reply contains no tag at all.
         */
        fun parseTaggedSegments(raw: String): Map<Int, String> {
            val cleaned = stripReplyNoise(raw)
            val matches = tagRegex.findAll(cleaned).toList()
            val out = LinkedHashMap<Int, String>()
            for (i in matches.indices) {
                val id = matches[i].groupValues[1].toIntOrNull() ?: continue
                val start = matches[i].range.last + 1
                val end = if (i + 1 < matches.size) matches[i + 1].range.first else cleaned.length
                val seg = cleaned.substring(start, end).trim().trim('"').trim()
                    .replace(Regex("\\s*\\n\\s*"), " ")
                if (seg.isNotEmpty() && id !in out) out[id] = seg
            }
            return out
        }

        /**
         * Maps "[#N] translation" lines back to their slots. Strips think-tags / code fences.
         * Untagged output is only accepted for a single-item batch (never guesses alignment).
         */
        fun parseTaggedOutput(raw: String, expected: Int): List<String?> {
            val cleaned = stripReplyNoise(raw)
            val result = arrayOfNulls<String>(expected)
            val segments = parseTaggedSegments(cleaned)
            if (segments.isEmpty()) {
                if (expected == 1 && cleaned.isNotBlank()) result[0] = cleaned.lines().first { it.isNotBlank() }.trim()
                return result.toList()
            }
            for ((id, seg) in segments) {
                if (id in 0 until expected) result[id] = seg
            }
            return result.toList()
        }
    }
}
