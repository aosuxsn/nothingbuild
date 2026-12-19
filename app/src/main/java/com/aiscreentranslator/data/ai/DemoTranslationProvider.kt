package com.aiscreentranslator.data.ai

import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.model.TranslationResult
import com.aiscreentranslator.domain.ocr.OcrPostProcessor

/**
 * Explicitly segregated Demo Mode provider.
 * Always flags results with `isDemoResult = true` and `[DEMO]`.
 */
class DemoTranslationProvider : AiTranslationProvider {

    override val providerName: String = "Demo Mode (Offline Preview)"

    private val demoThaiExamples: Map<String, Pair<String, List<String>>> = mapOf(
        "why did you leave?" to (
            "ทำไมคุณถึงจากไปล่ะ?" to listOf("ทำไมเธอถึงไปล่ะ?", "ทำไมถึงทิ้งไปแบบนั้น?")
        ),
        "i had no choice." to (
            "ฉันไม่มีทางเลือกเลย" to listOf("ผมไม่มีทางเลือกจริง ๆ", "มันจำเป็นจริง ๆ ฉันเลือกไม่ได้")
        ),
        "no cap, that boss fight was insane!" to (
            "พูดจริงเลยนะ บอสตัวนั้นสู้โหดมาก!" to listOf("เอาจริงนะ ด่านบอสนั่นเดือดสุด ๆ!", "ไม่จกตา บอสนั่นโหดเกิน!")
        ),
        "你准备好了吗？" to (
            "คุณพร้อมหรือยัง?" to listOf("พร้อมลุยหรือยัง?", "เตรียมตัวพร้อมแล้วใช่ไหม?")
        )
    )

    override suspend fun translate(
        request: TranslationRequest,
        config: AiConfig,
        apiKey: String
    ): TranslationOutcome {
        val normalized = request.text.trim().lowercase()
        val (detected, _) = OcrPostProcessor.detectLanguage(request.text)
        val matched = if (request.targetLanguage == TargetLanguage.THAI) demoThaiExamples[normalized] else null

        val translatedText = if (matched != null) {
            "[DEMO] ${matched.first}"
        } else {
            "[DEMO MODE → ${request.targetLanguage.nativeLabel}] \"${request.text.trim()}\""
        }

        val alternatives = matched?.second?.map { "[DEMO] $it" } ?: emptyList()

        return TranslationOutcome.Success(
            TranslationResult(
                originalText = request.text,
                translatedText = translatedText,
                alternatives = alternatives,
                detectedLanguage = if (detected == SourceLanguage.AUTO) request.sourceLanguageHint else detected,
                targetLanguage = request.targetLanguage,
                style = request.style,
                toneNote = "Demo Mode — Offline UI Preview",
                usedContextCount = request.contextTurns.size,
                providerName = providerName,
                latencyMs = 15L,
                isDemoResult = true
            )
        )
    }
}
