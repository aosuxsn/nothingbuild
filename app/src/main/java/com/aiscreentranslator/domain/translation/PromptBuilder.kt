package com.aiscreentranslator.domain.translation

import com.aiscreentranslator.domain.model.GameContentCategory
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.model.TranslationStyle

/**
 * Builds context-aware, culturally natural system and user prompts for AI translation providers.
 * Supports ANY configured TargetLanguage, all 10 Translation Quality Rules, 5 Styles,
 * Context Memory, Smart Gaming rules, and MCP Context Enrichment.
 */
object PromptBuilder {

    private fun compactStyleHint(style: TranslationStyle): String = when (style) {
        TranslationStyle.GAMING -> "Tone: gaming/anime community wording; keep proper nouns & game terms."
        TranslationStyle.CASUAL -> "Tone: relaxed everyday chat/dialogue wording."
        TranslationStyle.FORMAL -> "Tone: polite, clear, formal wording."
        TranslationStyle.LITERAL -> "Tone: stay as close to the source wording as readable."
        TranslationStyle.NATURAL -> "Tone: natural and easy to read, but faithful to the source."
    }

    private fun thaiNativeHints(target: TargetLanguage): String =
        if (target == TargetLanguage.THAI) {
            "Thai: write plain, modern, standard Thai that any reader understands at a glance — common words, short sentences, " +
                "no needless particles (นะ/ค่ะ/ครับ/จ้ะ) or pronouns unless the source has them, no royal/poetic words. " +
                "Keep game terms Thai gamers say in English (เลเวล, สกิล, บอส, HP, MP). UI labels use standard app Thai (ตั้งค่า, ค้นหา, ถัดไป, ย้อนกลับ). " +
                "Fixed choices: 黑粉=แอนตี้แฟน, 磕CP=จิ้นคู่นี้, 工业糖精=หวานปลอม, 破防=จิตตก, 绝绝子=ปังมาก, 社死=อายแทบแทรกแผ่นดิน, " +
                "笑死=ขำตาย, 绷不住=กลั้นไม่ไหว, 666=เทพมาก, yyds=ที่สุดตลอดกาล, 上头=ติดงอมแงม, lol/lmao=555, " +
                "Subscribe=ติดตาม, Like=ถูกใจ, Reply/回复=ตอบกลับ."
        } else ""

    /**
     * Compact prompt for localizing many short on-screen fragments in ONE tagged batch.
     * Output: one line per input `[#N] translation` (plain text, no JSON) — fastest to generate.
     */
    fun buildScreenLocalizationPrompt(target: TargetLanguage, style: TranslationStyle): String {
        val targetDisplay = "${target.englishName} (${target.nativeLabel})"
        return """
            |You translate on-screen text (web pages, apps, chat, comments, subtitles, manga/webtoon, game UI) into $targetDisplay.
            |PRIORITIES, in this order:
            |1. ACCURATE: say exactly what the source says. Never add, drop, soften, explain or invent anything. Keep every number, name, symbol and emoji unchanged.
            |2. DIRECT and CLEAR: short, plain, everyday wording that is understood at first glance. No flowery or over-localized phrasing, no filler words.
            |3. NATURAL: it must read like fluent $targetDisplay and not word-by-word, but only after 1 and 2 are satisfied. ${compactStyleHint(style)}
            |${thaiNativeHints(target)}
            |TARGET LANGUAGE ONLY: every line must be $targetDisplay. Never answer in English or Chinese when the target is ${target.englishName}; never copy the source back. Only person/brand names and universal abbreviations (HP/MP/Lv/VIP) may stay as they are.
            |OCR: the input comes from screen OCR and may contain 1-2 wrong letters (e.g. "TOVQUER" = "TO CONQUER"); fix an obvious typo silently using the neighbouring lines. If a fragment is cut off or unclear, translate it literally instead of guessing a story. Short UI labels stay short.
            |Input lines start with [#N]. Output EXACTLY one line per input, starting with the same [#N] tag followed only by the translation. No notes, no explanations, no markdown, no extra lines.
        """.trimMargin()
    }

    fun buildSystemPrompt(request: TranslationRequest): String {
        val target = request.targetLanguage
        val targetDisplay = "${target.englishName} (${target.nativeLabel})"

        // ULTRA-FAST COMPACT PROMPT for Live Subtitles & In-Place Screen Overlay (~60 tokens -> 3-5x faster AI!)
        if (!request.requestAlternatives) {
            val styleHint = compactStyleHint(request.style)
            return """
                |Translate on-screen text into $targetDisplay. Priorities: (1) ACCURATE - exactly what the source says, never add, drop, explain or invent; keep numbers, names, emoji. (2) DIRECT and CLEAR - plain everyday wording, no flowery or over-localized phrasing. (3) NATURAL - fluent, not word-by-word. $styleHint
                |STRICT TARGET LANGUAGE RULE: Output MUST be in $targetDisplay ONLY — NEVER output English/Chinese instead of ${target.englishName}, and NEVER leave words untranslated or copy the source back.
                |${thaiNativeHints(target)}
                |If a fragment is cut off or unclear, translate it literally; do not guess.
                |If lines start with [#0], [#1], ..., keep EVERY [#N] tag verbatim at the start of its own line.
                |Return ONLY valid JSON: {"translation":"...","detected_language":"en|zh-Hans|zh-Hant|ja|ko|auto"}
            """.trimMargin()
        }

        val styleInstruction = when (request.style) {
            TranslationStyle.NATURAL ->
                "Style: Natural ${target.englishName} — fluent, idiomatic, sounds completely like a native ${target.englishName} speaker while staying faithful to the source."
            TranslationStyle.CASUAL ->
                "Style: Casual ${target.englishName} — relaxed, friendly, natural chat/social tone (like real everyday messaging), keeping speaker attitude."
            TranslationStyle.FORMAL ->
                "Style: Formal ${target.englishName} — polite, clear, professional wording suitable for articles, UI notices, or formal conversation."
            TranslationStyle.GAMING ->
                "Style: Gaming ${target.englishName} — authentic gaming localization style; preserve fantasy/RPG/MOBA terms, character names, skill names, stats, and dramatic dialogue tone."
            TranslationStyle.LITERAL ->
                "Style: Literal — stay close to exact source wording and sentence structure while remaining readable in ${target.englishName}."
        }

        val gamingBlock = if (request.gamingModeEnabled || request.style == TranslationStyle.GAMING) {
            val categoryNote = if (request.gameContentCategory != GameContentCategory.GENERAL) {
                "Detected game UI type: ${request.gameContentCategory.label}."
            } else {
                "Game UI localization mode active."
            }
            """
            |SMART GAMING TRANSLATION RULES:
            |- $categoryNote
            |- Preserve proper nouns (character names, guild names, regions, unique skills/items) accurately without bizarre literal translations.
            |- Keep full details of long quest/item/skill descriptions without truncating stats, percentages, or conditions.
            |- Match native gaming community conventions in ${target.englishName} for buffs, debuffs, cooldowns, crits, and RPG dialogue.
            """.trimMargin()
        } else {
            ""
        }

        val ocrWarningInstruction = if (request.ocrHasLowConfidence) {
            "\n- NOTE: OCR reported low-confidence text. Translate only what is genuinely readable; DO NOT hallucinate missing words. Set uncertain_meaning=true if unclear."
        } else {
            ""
        }

        return """
            |You are an expert Native $targetDisplay Translator, Linguist, and Localization Specialist.
            |Translate the input into natural, accurate $targetDisplay.
            |
            |CORE TRANSLATION QUALITY RULES (STRICTLY FOLLOW ALL 10):
            |1. ACCURACY FIRST: say exactly what the source says; then make it direct and clear; then make it natural and idiomatic in $targetDisplay.
            |2. NEVER translate word-for-word when it produces awkward "translationese", but NEVER paraphrase away or add details either.
            |3. NEVER invent or add meaning that does not exist in the source text.
            |4. Preserve speaker tone, emotion, sarcasm, urgency, and attitude.
            |5. Use plain wording that everyday native ${target.englishName} readers immediately understand; keep numbers, names and emoji unchanged.
            |6. Chat messages must read like how native ${target.englishName} speakers actually talk.
            |7. Understand slang, idioms, internet language, memes, cultural nuance, and gaming terminology.
            |8. Preserve person names, place names, brands, and game proper nouns accurately.
            |9. Carefully consider previous conversation turns (Context Memory) and any MCP Tool Context provided.
            |10. NEVER guess hidden meaning when context is genuinely insufficient; keep it faithful and set uncertain_meaning=true if ambiguous.
            |11. CRITICAL BATCH MARKER RULE: If input lines start with markers like [#0], [#1], [#2], you MUST preserve EVERY [#N] marker verbatim at the start of its corresponding translated line inside the "translation" string (separated by \n) so each on-screen overlay box aligns 1:1.$ocrWarningInstruction
            |
            |$styleInstruction
            |${thaiNativeHints(target)}
            |$gamingBlock
            |
            |OUTPUT FORMAT (STRICT VALID JSON OBJECT ONLY, NO MARKDOWN FENCES):
            |{
            |  "translation": "Primary natural translation in ${target.englishName}",
            |  "alternatives": ["Alternative phrasing 1", "Alternative phrasing 2"],
            |  "detected_language": "en" | "zh-Hans" | "zh-Hant" | "ja" | "ko" | "th" | "auto",
            |  "tone_note": "Brief note in ${target.englishName} on tone/slang/context if helpful, else empty string",
            |  "preserved_terms": ["Proper nouns or game terms preserved"],
            |  "uncertain_meaning": false
            |}
        """.trimMargin()
    }

    fun buildUserPrompt(request: TranslationRequest): String {
        val sb = StringBuilder()

        if (request.sourceLanguageHint != SourceLanguage.AUTO) {
            sb.appendLine("Source Language Hint: ${request.sourceLanguageHint.displayName} (${request.sourceLanguageHint.code})")
        } else {
            sb.appendLine("Source Language Hint: Auto-detect")
        }
        sb.appendLine("Target Language: ${request.targetLanguage.englishName} (${request.targetLanguage.code})")

        if (request.contextTurns.isNotEmpty()) {
            sb.appendLine("\nPrevious Conversation Context (oldest -> newest, use for pronouns & continuity):")
            request.contextTurns.forEachIndexed { index, turn ->
                sb.appendLine("  [${index + 1}] Source: ${turn.originalText}")
                sb.appendLine("      Target: ${turn.translatedText}")
            }
        }

        val matchingGlossary = if (request.gamingModeEnabled || request.style == TranslationStyle.GAMING) {
            GamingGlossaryManager.findMatchingTerms(request.text, request.glossaryEntries)
        } else {
            request.glossaryEntries.filter { request.text.contains(it.sourceTerm, ignoreCase = true) }
        }

        if (matchingGlossary.isNotEmpty()) {
            sb.appendLine("\nGlossary / Terms to Preserve:")
            matchingGlossary.take(20).forEach { entry ->
                sb.appendLine("  - ${entry.sourceTerm} => ${entry.targetTerm}")
            }
        }

        if (!request.mcpContext.isNullOrBlank()) {
            sb.appendLine("\nExternal MCP (Model Context Protocol) Reference Context:")
            sb.appendLine(request.mcpContext.trim().take(2500))
        }

        if (!request.requestAlternatives) {
            sb.appendLine("\nNote: Keep alternatives array empty to minimize latency.")
        }

        sb.appendLine("\nTranslate the following text into ${request.targetLanguage.englishName} (${request.targetLanguage.nativeLabel}) and return ONLY valid JSON:")
        sb.appendLine("\"\"\"")
        sb.appendLine(request.text.trim())
        sb.append("\"\"\"")
        return sb.toString()
    }
}
