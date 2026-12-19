package com.aiscreentranslator.data.ai

import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.AiProviderType
import com.aiscreentranslator.domain.model.TargetLanguage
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
 * Gemini-Style Screen AI Assistant & Answer Engine!
 * Answers questions, solves math/quizzes/puzzles, summarizes articles, explains errors/UI,
 * and supports multi-turn follow-up chat about the current screen (or any typed question).
 *
 * Smart Provider Routing:
 * 1. Gemini API (with API key) -> TRUE Multimodal Vision (sends JPEG screenshot + OCR + question!)
 * 2. OpenRouter / OpenAI-Compatible (with API key) -> Vision for vision-capable models, text otherwise
 * 3. Free Built-in Keyless AI (`text.pollinations.ai/openai`) -> Real LLM answers with ZERO API key!
 */
class AiScreenAssistantEngine(
    private val baseClient: OkHttpClient = OkHttpClient(),
    private val keylessEndpoint: String = KeylessAiTranslator.DEFAULT_ENDPOINT,
    private val keylessModel: String = KeylessAiTranslator.DEFAULT_MODEL
) {
    data class ChatTurn(
        val isUser: Boolean,
        val text: String
    )

    data class AssistantAnswer(
        val answerText: String,
        val providerLabel: String,
        val latencyMs: Long,
        val usedVision: Boolean = false,
        val isError: Boolean = false
    )

    data class QuickPreset(
        val id: String,
        val icon: String,
        val shortLabel: String,
        val prompt: String
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun buildClient(timeoutSec: Int): OkHttpClient = baseClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(timeoutSec.coerceIn(15, 60).toLong(), TimeUnit.SECONDS)
        .callTimeout((timeoutSec + 8).coerceIn(20, 70).toLong(), TimeUnit.SECONDS)
        .build()

    suspend fun ask(
        question: String,
        screenOcrText: String,
        screenImageBase64: String? = null,
        history: List<ChatTurn> = emptyList(),
        targetLanguage: TargetLanguage = TargetLanguage.THAI,
        config: AiConfig = AiConfig(),
        apiKey: String = ""
    ): AssistantAnswer = withContext(Dispatchers.IO) {
        val cleanQuestion = question.trim().ifEmpty { PRESETS.first().prompt }
        val cleanScreen = screenOcrText.trim().take(3500)
        val startMs = System.currentTimeMillis()
        val systemPrompt = buildAssistantSystemPrompt(targetLanguage)
        val userMessage = buildUserMessage(cleanQuestion, cleanScreen, hasImage = !screenImageBase64.isNullOrBlank())

        val keyTrim = apiKey.trim()
        val endpointLower = config.endpoint.trim().lowercase()
        val hasKey = keyTrim.isNotBlank() || config.useBackendProxy

        if (hasKey && !config.demoModeEnabled) {
            val isOpenAiStyle = keyTrim.startsWith("sk-or-") ||
                endpointLower.contains("openrouter.ai") ||
                endpointLower.contains("api.openai.com") ||
                endpointLower.contains("deepseek.com") ||
                endpointLower.contains("/chat/completions") ||
                config.providerType == AiProviderType.OPENROUTER ||
                config.providerType == AiProviderType.OPENAI_COMPATIBLE

            if (!isOpenAiStyle && config.providerType == AiProviderType.GEMINI) {
                // Priority 1: Gemini Native Multimodal Vision + Text!
                val geminiRes = callGeminiAssistant(
                    systemPrompt = systemPrompt,
                    userMessage = userMessage,
                    history = history,
                    imageBase64 = screenImageBase64,
                    config = config,
                    apiKey = keyTrim
                )
                if (geminiRes != null) {
                    return@withContext AssistantAnswer(
                        answerText = formatCleanReadableAnswer(geminiRes.first),
                        providerLabel = if (geminiRes.second) "Gemini Vision" else "Gemini AI",
                        latencyMs = System.currentTimeMillis() - startMs,
                        usedVision = geminiRes.second
                    )
                }
            } else if (isOpenAiStyle) {
                // Priority 2: OpenRouter / OpenAI-Compatible (multimodal if vision model)
                val openAiRes = callOpenAiAssistant(
                    systemPrompt = systemPrompt,
                    userMessage = userMessage,
                    history = history,
                    imageBase64 = if (isLikelyVisionModel(config.modelName)) screenImageBase64 else null,
                    config = config,
                    apiKey = keyTrim
                )
                if (openAiRes != null) {
                    val label = if (endpointLower.contains("openrouter.ai") || keyTrim.startsWith("sk-or-")) {
                        if (openAiRes.second) "OpenRouter Vision" else "OpenRouter AI"
                    } else {
                        "${config.providerType.displayName}"
                    }
                    return@withContext AssistantAnswer(
                        answerText = formatCleanReadableAnswer(openAiRes.first),
                        providerLabel = label,
                        latencyMs = System.currentTimeMillis() - startMs,
                        usedVision = openAiRes.second
                    )
                }
            }
        }

        // Priority 3: Free Built-in Keyless AI (zero API key required!)
        val keyless = callKeylessAssistant(
            systemPrompt = systemPrompt,
            userMessage = userMessage,
            history = history
        )
        if (!keyless.isNullOrBlank()) {
            return@withContext AssistantAnswer(
                answerText = formatCleanReadableAnswer(keyless),
                providerLabel = "Free AI Assistant",
                latencyMs = System.currentTimeMillis() - startMs,
                usedVision = false
            )
        }

        AssistantAnswer(
            answerText = "ไม่สามารถเชื่อมต่อผู้ช่วย AI ได้ในขณะนี้ กรุณาตรวจสอบอินเทอร์เน็ตหรือ API Key ในหน้าตั้งค่า",
            providerLabel = "ออฟไลน์",
            latencyMs = System.currentTimeMillis() - startMs,
            isError = true
        )
    }

    private fun callGeminiAssistant(
        systemPrompt: String,
        userMessage: String,
        history: List<ChatTurn>,
        imageBase64: String?,
        config: AiConfig,
        apiKey: String
    ): Pair<String, Boolean>? {
        val base = config.endpoint.trim().ifEmpty { AiProviderType.GEMINI.defaultEndpoint }.trimEnd('/')
        val model = config.modelName.trim().ifEmpty { AiProviderType.GEMINI.defaultModel }
        val url = if (base.contains(":generateContent")) {
            base
        } else {
            "$base/$model:generateContent"
        }
        val finalUrl = if (apiKey.isNotBlank() && !url.contains("key=")) {
            val sep = if (url.contains("?")) "&" else "?"
            "$url${sep}key=$apiKey"
        } else url

        val client = buildClient(config.timeoutSeconds)
        // Try with vision image first if available, then fall back to text-only if model rejects image
        val attempts = if (!imageBase64.isNullOrBlank()) listOf(true, false) else listOf(false)
        for (withImage in attempts) {
            val payload = buildJsonObject {
                put("system_instruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", systemPrompt) })
                    })
                })
                put("contents", buildJsonArray {
                    history.takeLast(6).forEach { turn ->
                        add(buildJsonObject {
                            put("role", if (turn.isUser) "user" else "model")
                            put("parts", buildJsonArray {
                                add(buildJsonObject { put("text", turn.text.take(1500)) })
                            })
                        })
                    }
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", userMessage) })
                            if (withImage && !imageBase64.isNullOrBlank()) {
                                add(buildJsonObject {
                                    put("inline_data", buildJsonObject {
                                        put("mime_type", "image/jpeg")
                                        put("data", imageBase64)
                                    })
                                })
                            }
                        })
                    })
                })
                put("generationConfig", buildJsonObject {
                    put("temperature", 0.35)
                })
            }.toString()

            val req = Request.Builder()
                .url(finalUrl)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()

            val extracted = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("content")?.jsonObject?.get("parts")?.jsonArray
                    parts?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                        ?.joinToString("\n")?.trim()?.ifEmpty { null }
                }
            }.getOrNull()

            if (!extracted.isNullOrBlank()) return extracted to withImage
        }
        return null
    }

    private fun callOpenAiAssistant(
        systemPrompt: String,
        userMessage: String,
        history: List<ChatTurn>,
        imageBase64: String?,
        config: AiConfig,
        apiKey: String
    ): Pair<String, Boolean>? {
        val url = OpenAiCompatibleProvider.normalizeChatCompletionsUrl(config.endpoint, apiKey)
        val model = config.modelName.trim().ifEmpty { AiProviderType.OPENROUTER.defaultModel }
        val isOpenRouter = config.providerType == AiProviderType.OPENROUTER ||
            url.contains("openrouter.ai", ignoreCase = true) ||
            apiKey.startsWith("sk-or-")
        val client = buildClient(config.timeoutSeconds)

        val attempts = if (!imageBase64.isNullOrBlank()) listOf(true, false) else listOf(false)
        for (withImage in attempts) {
            val payload = buildJsonObject {
                put("model", model)
                put("temperature", 0.35)
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                    history.takeLast(6).forEach { turn ->
                        add(buildJsonObject {
                            put("role", if (turn.isUser) "user" else "assistant")
                            put("content", turn.text.take(1500))
                        })
                    }
                    add(buildJsonObject {
                        put("role", "user")
                        if (withImage && !imageBase64.isNullOrBlank()) {
                            put("content", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", userMessage)
                                })
                                add(buildJsonObject {
                                    put("type", "image_url")
                                    put("image_url", buildJsonObject {
                                        put("url", "data:image/jpeg;base64,$imageBase64")
                                    })
                                })
                            })
                        } else {
                            put("content", userMessage)
                        }
                    })
                })
            }.toString()

            val reqBuilder = Request.Builder()
                .url(url)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json".toMediaType()))
            if (apiKey.isNotBlank()) reqBuilder.header("Authorization", "Bearer $apiKey")
            if (isOpenRouter) {
                reqBuilder.header("HTTP-Referer", "https://aiscreentranslator.app")
                reqBuilder.header("X-Title", "AI Screen Translator")
            }

            val extracted = runCatching {
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("message")?.jsonObject
                        ?.get("content")?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null }
                }
            }.getOrNull()

            if (!extracted.isNullOrBlank()) return extracted to withImage
        }
        return null
    }

    private fun callKeylessAssistant(
        systemPrompt: String,
        userMessage: String,
        history: List<ChatTurn>
    ): String? {
        val client = buildClient(22)
        val payload = buildJsonObject {
            put("model", keylessModel)
            put("temperature", 0.35)
            put("private", true)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                history.takeLast(6).forEach { turn ->
                    add(buildJsonObject {
                        put("role", if (turn.isUser) "user" else "assistant")
                        put("content", turn.text.take(1200))
                    })
                }
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userMessage)
                })
            })
        }.toString()

        val req = Request.Builder()
            .url(keylessEndpoint)
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("message")?.jsonObject
                    ?.get("content")?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { null }
            }
        }.getOrNull()
    }

    companion object {
        val PRESETS: List<QuickPreset> = listOf(
            QuickPreset("solve", "", "หาคำตอบ", "หาคำตอบที่ถูกต้องที่สุดจากหน้าจอนี้ พร้อมเหตุผลหรือวิธีคิดสั้นๆ เข้าใจง่าย"),
            QuickPreset("explain", "", "อธิบาย", "อธิบายเนื้อหาหรือสิ่งที่ปรากฏบนหน้าจอนี้ให้เข้าใจง่ายๆ"),
            QuickPreset("summary", "", "สรุป", "สรุปใจความสำคัญจากหน้าจอนี้เป็นข้อๆ กระชับชัดเจน"),
            QuickPreset("steps", "", "วิธีทำ", "แสดงวิธีคิดและวิธีแก้โจทย์ทีละขั้นตอนอย่างละเอียดพร้อมสรุปคำตอบสุดท้าย"),
            QuickPreset("reply", "", "คิดคำตอบแชต", "ช่วยร่างข้อความตอบกลับที่เหมาะสมและเป็นธรรมชาติให้ 2-3 ตัวเลือก")
        )

        fun buildAssistantSystemPrompt(target: TargetLanguage): String {
            val langName = "${target.englishName} (${target.nativeLabel})"
            return """
                |You are an intelligent on-screen AI Assistant (like Google Gemini).
                |Answer clearly, accurately, and concisely in natural $langName.
                |Format rules:
                |1. Put the direct answer first (e.g. "คำตอบ: ..." if Thai) so the user sees it immediately.
                |2. Follow with a crisp, easy-to-read explanation or steps using simple bullet points (•).
                |3. NEVER output raw LaTeX delimiters like \( \), \[ \], or markdown ** / ### symbols — write clean plain Unicode math (×, ÷, =, ², √) so it displays cleanly on mobile overlays.
                |4. If the screen contains a quiz, math problem, game puzzle, error, code, or chat message, directly solve or help with it faithfully without inventing facts not shown.
            """.trimMargin()
        }

        fun buildUserMessage(question: String, screenText: String, hasImage: Boolean): String = buildString {
            if (screenText.isNotBlank()) {
                appendLine("เนื้อหา/ข้อความจากหน้าจอ:")
                appendLine(screenText)
                appendLine()
            } else if (hasImage) {
                appendLine("(กรุณาดูรายละเอียดจากภาพหน้าจอที่แนบมา)")
                appendLine()
            }
            append("คำถามของผู้ใช้: ")
            append(question)
        }

        fun isLikelyVisionModel(modelName: String): Boolean {
            val m = modelName.lowercase()
            return m.contains("gemini") || m.contains("gpt-4o") || m.contains("gpt-4.1") ||
                m.contains("gpt-5") || m.contains("claude-3") || m.contains("claude-4") ||
                m.contains("vision") || m.contains("-vl") || m.contains("pixtral") || m.contains("llava")
        }

        /**
         * Cleans `<think>` reasoning traces, raw markdown `**`/`###`, and LaTeX `\( \)` delimiters
         * into clean, human-readable mobile text!
         */
        fun formatCleanReadableAnswer(raw: String): String {
            var s = raw
                .replace(Regex("(?s)<think>.*?</think>"), "")
                .replace(Regex("```[a-zA-Z]*\\n?"), "")
                .replace("```", "")
                .replace(Regex("""\\\[|\\\]|\\\(|\\\)"""), "")
                .replace("\\times", "×")
                .replace("\\div", "÷")
                .replace("\\pm", "±")
                .replace("\\neq", "≠")
                .replace("\\leq", "≤")
                .replace("\\geq", "≥")
                .replace("\\approx", "≈")
                .replace(Regex("""\\frac\{([^{}]+)\}\{([^{}]+)\}"""), "(\$1 / \$2)")
                .replace(Regex("""\\sqrt\{([^{}]+)\}"""), "√(\$1)")
                .replace(Regex("(?m)^#{1,6}\\s+"), "")
                .replace(Regex("\\*\\*(.+?)\\*\\*"), "\$1")
                .replace(Regex("(?m)^\\s*[-*]\\s+"), "• ")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
            if (s.isEmpty()) s = raw.trim()
            return s
        }
    }
}
