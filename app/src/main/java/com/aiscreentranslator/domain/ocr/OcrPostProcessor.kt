package com.aiscreentranslator.domain.ocr

import com.aiscreentranslator.domain.model.BoundingBoxRect
import com.aiscreentranslator.domain.model.OcrBlock
import com.aiscreentranslator.domain.model.OcrResult
import com.aiscreentranslator.domain.model.SourceLanguage
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin OCR post-processing engine:
 * - Spatial sorting (reading order: top-to-bottom, left-to-right with row clustering)
 * - Duplicate/overlapping bounding box suppression (important when fusing Latin + Chinese ML Kit recognizers)
 * - Low-confidence filtering & explicit uncertainty reporting (never hallucinates text!)
 * - Language/script detection (English, Chinese Simplified, Chinese Traditional, Mixed)
 * - Stable text hashing & similarity comparison for Live Translation deduplication
 */
object OcrPostProcessor {

    // Characters distinctive to Traditional Chinese vs Simplified Chinese
    private val traditionalDistinctiveChars = setOf(
        '體', '國', '學', '說', '這', '個', '們', '來', '時', '會', '發', '對', '開', '關',
        '點', '東', '車', '馬', '長', '門', '問', '間', '見', '觀', '覺', '讓', '話', '語',
        '請', '謝', '誰', '變', '歡', '樂', '機', '氣', '無', '為', '與', '萬', '業', '經',
        '頭', '體', '實', '寫', '愛', '應', '當', '從', '後', '進', '過', '還', '邊', '選',
        '錯', '難', '電', '風', '飛', '體', '戰', '鬥', '裝', '備', '務', '技', '屬', '護',
        '龍', '劍', '靈', '魂', '魔', '傳', '奇', '號', '碼', '網', '絡', '訊', '息', '設'
    )

    private val simplifiedDistinctiveChars = setOf(
        '体', '国', '学', '说', '这', '个', '们', '来', '时', '会', '发', '对', '开', '关',
        '点', '东', '车', '马', '长', '门', '问', '间', '见', '观', '觉', '让', '话', '语',
        '请', '谢', '谁', '变', '欢', '乐', '机', '气', '无', '为', '与', '万', '业', '经',
        '头', '实', '写', '爱', '应', '当', '从', '后', '进', '过', '还', '边', '选', '错',
        '难', '电', '风', '飞', '战', '斗', '装', '备', '属', '护', '龙', '剑', '灵', '传',
        '号', '码', '网', '络', '讯', '设', '击', '杀', '级', '蓝', '红', '药', '币'
    )

    fun processBlocks(
        rawBlocks: List<OcrBlock>,
        minConfidence: Float = 0.45f,
        suppressDuplicates: Boolean = true,
        processingTimeMs: Long = 0L,
        allowThaiSource: Boolean = false
    ): OcrResult {
        if (rawBlocks.isEmpty()) {
            return OcrResult(
                blocks = emptyList(),
                fullOrderedText = "",
                detectedLanguage = SourceLanguage.AUTO,
                averageConfidence = 0f,
                hasLowConfidenceSegments = false,
                lowConfidenceWarning = null,
                textHash = "",
                processingTimeMs = processingTimeMs
            )
        }

        // 1. Filter pure noise, UI chrome badges, and garbled OCR gibberish (e.g. Thai read as accented Latin "WnõAnsiɔ")
        val cleaned = rawBlocks.mapNotNull { block ->
            val trimmed = normalizeBlockText(block.text)
            if (trimmed.isEmpty() || isPureNoise(trimmed) || isGarbledGibberish(trimmed, allowThaiSource)) {
                null
            } else {
                block.copy(
                    text = trimmed,
                    lines = block.lines.map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(trimmed) },
                    scriptHint = detectLanguage(trimmed).first
                )
            }
        }

        if (cleaned.isEmpty()) {
            return OcrResult(
                blocks = emptyList(),
                fullOrderedText = "",
                detectedLanguage = SourceLanguage.AUTO,
                averageConfidence = 0f,
                hasLowConfidenceSegments = false,
                lowConfidenceWarning = null,
                textHash = "",
                processingTimeMs = processingTimeMs
            )
        }

        // 2. Reject severely unreadable garbage (confidence < 0.20) so we never hallucinate
        val hardFloor = min(0.20f, minConfidence * 0.5f)
        val filtered = cleaned.filter { it.confidence >= hardFloor }
        val rejectedCount = cleaned.size - filtered.size

        // 3. Suppress duplicates / overlapping boxes (critical for fused Latin + Chinese passes)
        val deduped = if (suppressDuplicates) deduplicateBlocks(filtered) else filtered

        // 4. Sort spatially in natural reading order (top-to-bottom rows, left-to-right columns)
        val sorted = sortBlocksInReadingOrder(deduped).mapIndexed { idx, block ->
            block.copy(orderIndex = idx)
        }

        val fullText = sorted.joinToString("\n") { it.text }.trim()
        val (detectedLang, isMixed) = detectLanguage(fullText)
        val avgConfidence = if (sorted.isNotEmpty()) {
            sorted.map { it.confidence }.average().toFloat()
        } else {
            0f
        }

        val lowConfBlocks = sorted.count { it.confidence < minConfidence }
        val hasLowConf = lowConfBlocks > 0 || rejectedCount > 0 || (sorted.isNotEmpty() && avgConfidence < minConfidence)
        val warning = when {
            sorted.isEmpty() && rejectedCount > 0 ->
                "ภาพไม่ชัดเจนพอสำหรับอ่านข้อความ (ความมั่นใจต่ำมาก) กรุณาซูมหรือเลือกพื้นที่เฉพาะข้อความ"
            lowConfBlocks > 0 ->
                "พบข้อความ $lowConfBlocks จุดที่ OCR มีความมั่นใจต่ำ (< ${(minConfidence * 100).toInt()}%) กรุณาตรวจสอบข้อความต้นฉบับ"
            rejectedCount > 0 ->
                "คัดกรองข้อความที่ไม่ชัดเจนออก $rejectedCount จุด เพื่อป้องกันการแปลผิดพลาด"
            else -> null
        }

        return OcrResult(
            blocks = sorted,
            fullOrderedText = fullText,
            detectedLanguage = detectedLang,
            averageConfidence = avgConfidence,
            hasLowConfidenceSegments = hasLowConf,
            lowConfidenceWarning = warning,
            textHash = computeNormalizedHash(fullText),
            processingTimeMs = processingTimeMs,
            isMixedLanguage = isMixed
        )
    }

    /**
     * Suppresses overlapping or identical OCR blocks (e.g., when both Latin and Chinese models detect the same box).
     * Prefers the block whose script matches its text and has higher confidence.
     */
    fun deduplicateBlocks(blocks: List<OcrBlock>): List<OcrBlock> {
        if (blocks.size <= 1) return blocks
        val kept = mutableListOf<OcrBlock>()
        // Process higher-confidence and richer blocks first
        val ranked = blocks.sortedWith(
            compareByDescending<OcrBlock> { blockQualityScore(it) }
                .thenByDescending { it.text.length }
        )

        for (candidate in ranked) {
            val normCand = normalizeForComparison(candidate.text)
            val isDup = kept.any { existing ->
                val iou = computeIoU(existing.boundingBox, candidate.boundingBox)
                val minOverlap = computeOverlapOverSmaller(existing.boundingBox, candidate.boundingBox)
                val normExist = normalizeForComparison(existing.text)
                val sameNormalized = normExist == normCand && normCand.isNotEmpty()
                val textContained = normCand.length >= 2 &&
                    (normExist.contains(normCand) || normCand.contains(normExist))
                val textSimilar = normCand.length >= 4 && normExist.length >= 4 &&
                    computeTextSimilarity(existing.text, candidate.text) >= 0.72f
                val sameRowBand = sharesHorizontalBand(existing.boundingBox, candidate.boundingBox)

                iou >= 0.52f ||
                    (minOverlap >= 0.68f && (textContained || textSimilar || iou >= 0.38f)) ||
                    (isSignificantlyContained(candidate.boundingBox, existing.boundingBox) && (textContained || textSimilar || minOverlap >= 0.72f)) ||
                    (sameRowBand && minOverlap >= 0.28f && (textContained || textSimilar)) ||
                    (sameNormalized && areSpaciallyClose(existing.boundingBox, candidate.boundingBox))
            }
            if (!isDup) {
                kept.add(candidate)
            }
        }
        return kept
    }

    /**
     * Clusters blocks into horizontal rows using vertical overlap, then orders rows top-to-bottom
     * and blocks within each row left-to-right.
     */
    fun sortBlocksInReadingOrder(blocks: List<OcrBlock>): List<OcrBlock> {
        if (blocks.size <= 1) return blocks

        val sortedByTop = blocks.sortedBy { it.boundingBox.top }
        val rows = mutableListOf<MutableList<OcrBlock>>()

        for (block in sortedByTop) {
            val matchingRow = rows.firstOrNull { row ->
                val rowMinTop = row.minOf { it.boundingBox.top }
                val rowMaxBottom = row.maxOf { it.boundingBox.bottom }
                val overlap = min(rowMaxBottom, block.boundingBox.bottom) - max(rowMinTop, block.boundingBox.top)
                val minHeight = max(1, min(rowMaxBottom - rowMinTop, block.boundingBox.height))
                overlap > minHeight * 0.4f
            }
            if (matchingRow != null) {
                matchingRow.add(block)
            } else {
                rows.add(mutableListOf(block))
            }
        }

        return rows
            .sortedBy { row -> row.minOf { it.boundingBox.top } }
            .flatMap { row -> row.sortedBy { it.boundingBox.left } }
    }

    /**
     * Detects English vs Chinese Simplified vs Chinese Traditional, and reports whether text is mixed-language.
     */
    fun detectLanguage(text: String): Pair<SourceLanguage, Boolean> {
        var latinCount = 0
        var cjkCount = 0
        var tradScore = 0
        var simpScore = 0

        for (ch in text) {
            when {
                ch in 'A'..'Z' || ch in 'a'..'z' -> latinCount++
                isCjkIdeograph(ch) -> {
                    cjkCount++
                    if (ch in traditionalDistinctiveChars) tradScore++
                    if (ch in simplifiedDistinctiveChars) simpScore++
                }
            }
        }

        val isMixed = latinCount >= 3 && cjkCount >= 2
        val language = when {
            cjkCount == 0 && latinCount == 0 -> SourceLanguage.AUTO
            cjkCount == 0 -> SourceLanguage.ENGLISH
            cjkCount >= latinCount / 2 -> {
                if (tradScore > simpScore) SourceLanguage.CHINESE_TRADITIONAL
                else SourceLanguage.CHINESE_SIMPLIFIED
            }
            else -> SourceLanguage.ENGLISH
        }
        return language to isMixed
    }

    fun computeNormalizedHash(text: String): String {
        val normalized = normalizeForComparison(text)
        if (normalized.isEmpty()) return ""
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    /**
     * Computes normalized character similarity in [0.0, 1.0] to ignore tiny OCR jitter on static screens.
     */
    fun computeTextSimilarity(a: String, b: String): Float {
        val na = normalizeForComparison(a)
        val nb = normalizeForComparison(b)
        if (na == nb) return 1f
        if (na.isEmpty() || nb.isEmpty()) return 0f

        // Fast token/bigram Dice coefficient for O(n) live comparison
        val bigramsA = toBigrams(na)
        val bigramsB = toBigrams(nb)
        if (bigramsA.isEmpty() || bigramsB.isEmpty()) {
            return if (na == nb) 1f else 0f
        }
        var intersection = 0
        val countsB = bigramsB.groupingBy { it }.eachCount().toMutableMap()
        for (bg in bigramsA) {
            val count = countsB[bg] ?: 0
            if (count > 0) {
                intersection++
                countsB[bg] = count - 1
            }
        }
        return (2f * intersection) / (bigramsA.size + bigramsB.size)
    }

    fun computeIoU(a: BoundingBoxRect, b: BoundingBoxRect): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        val interW = (interRight - interLeft).coerceAtLeast(0)
        val interH = (interBottom - interTop).coerceAtLeast(0)
        val interArea = interW.toFloat() * interH.toFloat()
        if (interArea <= 0f) return 0f
        val unionArea = a.area.toFloat() + b.area.toFloat() - interArea
        return if (unionArea <= 0f) 0f else interArea / unionArea
    }

    private fun computeOverlapOverSmaller(a: BoundingBoxRect, b: BoundingBoxRect): Float {
        val minArea = min(a.area, b.area).coerceAtLeast(0)
        if (minArea <= 0) return 0f
        val interW = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0)
        val interH = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0)
        return (interW.toFloat() * interH.toFloat()) / minArea.toFloat()
    }

    private fun sharesHorizontalBand(a: BoundingBoxRect, b: BoundingBoxRect): Boolean {
        val vOverlap = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0)
        val minH = min(a.height, b.height).coerceAtLeast(1)
        return vOverlap.toFloat() / minH.toFloat() >= 0.40f
    }

    private fun isSignificantlyContained(inner: BoundingBoxRect, outer: BoundingBoxRect): Boolean {
        if (inner.area <= 0) return false
        val interLeft = max(inner.left, outer.left)
        val interTop = max(inner.top, outer.top)
        val interRight = min(inner.right, outer.right)
        val interBottom = min(inner.bottom, outer.bottom)
        val interArea = (interRight - interLeft).coerceAtLeast(0) * (interBottom - interTop).coerceAtLeast(0)
        return interArea.toFloat() / inner.area.toFloat() >= 0.70f
    }

    private fun areSpaciallyClose(a: BoundingBoxRect, b: BoundingBoxRect): Boolean {
        val tolX = max(36, max(a.width, b.width) / 2)
        val tolY = max(36, max(a.height, b.height))
        return abs(a.centerX - b.centerX) <= tolX && abs(a.centerY - b.centerY) <= tolY
    }

    private fun blockQualityScore(block: OcrBlock): Float {
        val cjkCount = block.text.count { isCjkIdeograph(it) }
        val cjkBonus = if (cjkCount > 0) 0.15f else 0f
        return block.confidence + cjkBonus
    }

    private fun normalizeBlockText(text: String): String {
        val out = mutableListOf<String>()
        var lastNorm = ""
        for (rawLine in text.lines()) {
            val cleaned = rawLine.trim().replace(Regex("\\s+"), " ")
            if (cleaned.isEmpty()) continue
            val norm = normalizeForComparison(cleaned)
            if (norm.isNotEmpty() && norm == lastNorm) continue
            out.add(cleaned)
            lastNorm = norm
        }
        return out.joinToString("\n").trim()
    }

    private fun normalizeForComparison(text: String): String =
        text.lowercase()
            .replace(Regex("[\\s\\p{Punct}]+"), "")
            .trim()

    private fun isPureNoise(text: String): Boolean {
        val meaningful = text.count { it.isLetterOrDigit() || isCjkIdeograph(it) || isKana(it) || isHangul(it) }
        return meaningful == 0 || (text.length == 1 && !isCjkIdeograph(text[0]) && !text[0].isDigit())
    }

    /**
     * Rejects garbled OCR artifacts (e.g., ML Kit misreading Thai UI text or anime artwork edges as
     * accented Latin / alphanumeric soup like "WnõAnsiɔ", "àhoUšun", "5.J0á", "D2224Isnat5clsia5, S65 0og",
     * "[islu", "の:", or reading our own LIVE overlay header).
     */
    fun isGarbledGibberish(text: String, allowThaiSource: Boolean = false): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return true

        // Never translate our own overlay status headers if accidentally captured
        val upper = clean.uppercase()
        if (upper.startsWith("LIVE (") || (upper.contains("FAST (") && upper.contains("GAMING"))) {
            return true
        }

        // If text already contains Thai characters (e.g. our own rendered translation), skip UNLESS translating FROM Thai!
        val thaiChars = clean.count { it.code in 0x0E00..0x0E7F }
        if (thaiChars >= 2 && thaiChars >= clean.length / 3) return !allowThaiSource

        val cjkCount = clean.count { isCjkIdeograph(it) }
        val hangulCount = clean.count { isHangul(it) }
        val kanaCount = clean.count { isKana(it) }

        // Real Chinese / Japanese / Korean sentences pass immediately
        if (cjkCount >= 2 || hangulCount >= 2 || kanaCount >= 2) return false

        // Single isolated Japanese Kana + punctuation (e.g. "の:", "つ.") from anime line art -> reject!
        if (kanaCount == 1 && cjkCount == 0 && clean.length <= 3) return true

        // Single CJK char paired only with stray noise/punctuation (e.g. "一:") -> reject if tiny noise
        if (cjkCount == 1 && clean.length <= 2 && clean.any { !isCjkIdeograph(it) && !it.isLetterOrDigit() }) {
            return true
        }

        // Exotic Latin diacritics/phonetic chars (ML Kit produces these when misreading Thai/anime art!)
        val exoticDiacritics = clean.count { ch ->
            ch.code in 0x0100..0x02AF || ch.code in 0x1E00..0x1EFF || ch in setOf('õ', 'š', 'č', 'ɔ', 'ə', 'ổ', 'ằ')
        }
        val ipaPhonetic = clean.count { ch -> ch.code in 0x0250..0x02AF || ch in setOf('ɔ', 'ə') }
        val totalLettersForExotic = clean.count { it.isLetter() }.coerceAtLeast(1)
        if (ipaPhonetic >= 1) return true
        if (exoticDiacritics >= 2 && (exoticDiacritics * 4 >= totalLettersForExotic || clean.length <= 14)) return true
        if (exoticDiacritics == 1 && clean.length <= 10 && clean.any { it.isDigit() || it in 'A'..'Z' } && clean.drop(1).any { it in 'A'..'Z' }) return true

        // Latin-1 accents (á, é, í, ó, ú, à, è, ò, ñ, ü) combined with digits or weird inner casing (e.g. "5.J0á", "girfré0ds")
        val latin1Accents = clean.count { ch -> ch.code in 0x00C0..0x00FF }
        if (latin1Accents >= 1) {
            val hasDigit = clean.any { it.isDigit() }
            val hasWeirdMidUpper = clean.split(Regex("\\s+")).any { tok ->
                tok.length >= 3 && tok.drop(1).any { it in 'A'..'Z' } && tok.any { it in 'a'..'z' }
            }
            if (hasDigit || hasWeirdMidUpper) return true
        }

        // Pure numbers/timestamps/counters like "04:53", "47.1K", "19:43"
        val letters = clean.count { it.isLetter() || isCjkIdeograph(it) || isKana(it) || isHangul(it) }
        if (letters == 0) return true

        // Short single token with unmatched leading/trailing bracket or symbol (e.g. "[islu", "}abc", "|x0")
        val tokens = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size == 1 && clean.length <= 7) {
            val first = clean.first()
            val last = clean.last()
            val unmatchedOpen = (first == '[' && !clean.contains(']')) ||
                (first == '{' && !clean.contains('}')) ||
                (first == '(' && !clean.contains(')')) ||
                (first == '<' && !clean.contains('>'))
            val unmatchedClose = (last == ']' && !clean.contains('[')) ||
                (last == '}' && !clean.contains('{'))
            if (unmatchedOpen || unmatchedClose) return true
        }

        // Random alternating case+digit soup like "JGə5", "Wn6oAsle", "a0l4", "D2224Isnat5clsia5", "S65 0og"
        if (tokens.isNotEmpty()) {
            val weirdTokens = tokens.count { isSuspiciousAlphanumericSoup(it) }
            if (weirdTokens >= 1 && weirdTokens * 2 >= tokens.size) return true
            if (weirdTokens >= 2 && tokens.size <= 5) return true
        }

        return false
    }

    /**
     * Detects OCR artwork hallucination tokens like "D2224Isnat5clsia5", "5.J0á", "0og", "Wn6oAsle", "S65",
     * while preserving real gaming/UI tokens like "Lv.45", "HP", "1200", "25%", "MP3", "1080p", "2D", "3D", "v1.5", "Ep.12", "Ch.5".
     */
    fun isSuspiciousAlphanumericSoup(token: String): Boolean {
        val tok = token.trim(',', '.', ';', ':', '!', '?', '"', '\'', '(', ')', '[', ']')
        if (tok.isEmpty()) return false
        if (tok.startsWith("Lv", ignoreCase = true) ||
            tok.matches(Regex("(?i)(v?\\d+(\\.\\d+)*[kmgpx%]?|\\d+[dp]|mp[34]|h264|4k|8k|1080p|720p|60fps|30fps|ep\\.?\\d+|ch\\.?\\d+|s\\d+e?\\d*|no\\.?\\d+|pt\\.?\\d+)"))
        ) {
            return false
        }
        val digitCount = tok.count { it.isDigit() }
        val upperCount = tok.count { it in 'A'..'Z' }
        val lowerCount = tok.count { it in 'a'..'z' }
        val letterCount = upperCount + lowerCount
        if (digitCount == 0 || letterCount == 0) return false

        // Mixed digits + both upper & lower letters (e.g. "D2224Isnat5clsia5", "Wn6oAsle", "5.J0a")
        if (upperCount >= 1 && lowerCount >= 1) return true
        // Digit embedded inside or before lowercase gibberish (e.g. "0og", "a0l4", "girfré0ds")
        if (tok.matches(Regex(".*\\d[a-z]{2,}.*")) || tok.matches(Regex(".*[a-z]+\\d+[a-z]+.*"))) return true
        // Multiple digit/letter transitions in one word (e.g. "a1b2c")
        var transitions = 0
        for (i in 1 until tok.length) {
            val prevDigit = tok[i - 1].isDigit()
            val curDigit = tok[i].isDigit()
            if (prevDigit != curDigit && (tok[i - 1].isLetterOrDigit() && tok[i].isLetterOrDigit())) {
                transitions++
            }
        }
        return transitions >= 3
    }

    /**
     * Detects the optimal per-block Google/AI source language code so mixed Chinese+English screens
     * NEVER force `sl=en` onto Chinese subtitles or `sl=zh-CN` onto English headers!
     */
    fun detectBlockLanguageCode(text: String, fallbackHint: SourceLanguage = SourceLanguage.AUTO): String {
        var cjkCount = 0
        var tradScore = 0
        var simpScore = 0
        var kanaCount = 0
        var hangulCount = 0
        var thaiCount = 0
        var latinCount = 0

        for (ch in text) {
            when {
                isCjkIdeograph(ch) -> {
                    cjkCount++
                    if (ch in traditionalDistinctiveChars) tradScore++
                    if (ch in simplifiedDistinctiveChars) simpScore++
                }
                isKana(ch) -> kanaCount++
                isHangul(ch) -> hangulCount++
                ch.code in 0x0E00..0x0E7F -> thaiCount++
                ch in 'A'..'Z' || ch in 'a'..'z' -> latinCount++
            }
        }

        return when {
            thaiCount >= 2 && cjkCount == 0 && kanaCount == 0 && hangulCount == 0 -> "th"
            kanaCount >= 2 -> "ja"
            hangulCount >= 2 -> "ko"
            cjkCount >= 2 -> {
                if (fallbackHint == SourceLanguage.JAPANESE && tradScore == 0 && simpScore == 0) "ja"
                else if (fallbackHint == SourceLanguage.CHINESE_TRADITIONAL) "zh-TW"
                else if (tradScore > simpScore) "zh-TW"
                else "zh-CN"
            }
            cjkCount == 1 && latinCount <= 2 -> {
                if (fallbackHint == SourceLanguage.JAPANESE) "ja"
                else if (tradScore > simpScore) "zh-TW"
                else "zh-CN"
            }
            latinCount >= 2 && cjkCount == 0 -> "en"
            else -> when (fallbackHint) {
                SourceLanguage.CHINESE_SIMPLIFIED -> "zh-CN"
                SourceLanguage.CHINESE_TRADITIONAL -> "zh-TW"
                SourceLanguage.JAPANESE -> "ja"
                SourceLanguage.KOREAN -> "ko"
                SourceLanguage.ENGLISH -> "en"
                SourceLanguage.THAI -> "th"
                SourceLanguage.AUTO -> "auto"
            }
        }
    }

    private fun isCjkIdeograph(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF
    }

    private fun isKana(ch: Char): Boolean {
        val code = ch.code
        return code in 0x3040..0x30FF
    }

    private fun isHangul(ch: Char): Boolean {
        val code = ch.code
        return code in 0xAC00..0xD7AF || code in 0x1100..0x11FF
    }

    private fun toBigrams(s: String): List<String> {
        if (s.length < 2) return listOf(s)
        return (0 until s.length - 1).map { s.substring(it, it + 2) }
    }
}
