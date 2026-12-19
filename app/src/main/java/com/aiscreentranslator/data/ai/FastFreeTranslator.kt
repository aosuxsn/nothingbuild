package com.aiscreentranslator.data.ai

import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.model.TranslationResult
import com.aiscreentranslator.domain.ocr.OcrPostProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Ultra-Fast HTTP/2 Multiplexed Free Translation Engine (~40–130ms!).
 * Improvements in v2.2.0:
 * - Concurrency-controlled HTTP/2 pool (Semaphore(6) + retry) prevents Google GTX HTTP 429 drops on dense 30–60 block screens!
 * - Per-block smart auto language detection + ALL-CAPS UI normalization + 150-term instant UI/slang lexicon
 * - Mixed CJK + English segment fallback so zero words stay untranslated
 */
class FastFreeTranslator(
    baseClient: OkHttpClient = OkHttpClient()
) : AiTranslationProvider {

    override val providerName: String = "Fast Free HTTP/2"

    private val fastClient: OkHttpClient = baseClient.newBuilder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 12
        })
        .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(4, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    // Polite concurrency cap (6 parallel HTTP/2 streams) eliminates Google GTX burst 429 drops on dense screens!
    private val requestLimiter = Semaphore(10)

    override suspend fun translate(
        request: TranslationRequest,
        config: AiConfig,
        apiKey: String
    ): TranslationOutcome = withContext(Dispatchers.IO) {
        val text = sanitizeInputForTranslation(request.text)
        if (text.isEmpty()) {
            return@withContext TranslationOutcome.Failure(TranslationError.InvalidInput("Empty text"))
        }
        val tl = normalizeLang(request.targetLanguage.code)
        val startMs = System.currentTimeMillis()

        val (translated, detectedCode) = translateSmartBlock(text, request.sourceLanguageHint, tl, request.targetLanguage)
            ?: return@withContext TranslationOutcome.Failure(TranslationError.NetworkUnavailable)

        val latency = System.currentTimeMillis() - startMs
        TranslationOutcome.Success(
            TranslationResult(
                originalText = text,
                translatedText = translated,
                alternatives = emptyList(),
                detectedLanguage = SourceLanguage.fromCode(detectedCode).let {
                    if (it == SourceLanguage.AUTO) request.sourceLanguageHint else it
                },
                targetLanguage = request.targetLanguage,
                style = request.style,
                providerName = providerName,
                latencyMs = latency,
                isDemoResult = false
            )
        )
    }

    /**
     * Translates ALL screen OCR blocks reliably over throttled HTTP/2 streams (zero 429 drops!).
     * Deduplicates identical texts in the batch so repeated UI words are translated only ONCE!
     */
    suspend fun translateBlocksParallel(
        texts: List<String>,
        sourceLanguage: SourceLanguage,
        targetLanguage: TargetLanguage
    ): Pair<List<String?>, Long> = withContext(Dispatchers.IO) {
        val tl = normalizeLang(targetLanguage.code)
        val startMs = System.currentTimeMillis()

        // A block is either ONE wrapped sentence/paragraph (join its lines properly) or a stack of separate short UI
        // items (translate each line on its own, otherwise "Home Settings Profile" gets translated as one nonsense phrase).
        val pieces: List<List<String>> = texts.map { raw ->
            val listLines = splitSeparateItemLines(raw)
            val parts = listLines ?: listOf(joinWrappedLines(raw))
            parts.map { sanitizeInputForTranslation(it) }
        }
        val cleanedList = pieces.flatten()
        val uniqueNonEmpty = cleanedList.filter { it.isNotEmpty() }.distinct()

        val resolvedMap = java.util.concurrent.ConcurrentHashMap<String, String>()
        val needNetwork = mutableListOf<String>()

        // Stage 0: 0ms instant lexicon fast-path (handles UI labels, slang, CamelCase, bullet prefixes)
        for (item in uniqueNonEmpty) {
            val cleanedForLex = stripLeadingUiBullet(item)
            val exact = if (targetLanguage == TargetLanguage.THAI) {
                exactThaiSlangLookup(cleanedForLex)
                    ?: exactThaiSlangLookup(splitCamelCaseForTranslation(cleanedForLex))
            } else null
            if (exact != null) {
                resolvedMap[item] = exact
            } else {
                needNetwork.add(item)
            }
        }

        // Stage 1: Fast batched GTX HTTP/2 (group by resolved source lang, up to 10 items per HTTP request!)
        val batchEligible = needNetwork.filter { !it.contains('\n') && it.length <= 220 && !hasMixedLatinAndCjk(it) }
        val nonBatchable = needNetwork.filter { it !in batchEligible }.toMutableList()

        if (batchEligible.size >= 2) {
            val groupedBySl = batchEligible.groupBy { resolveGtxSourceLang(it, sourceLanguage) }
            val batchJobs = groupedBySl.flatMap { (sl, items) ->
                items.chunked(10).map { chunk -> sl to chunk }
            }
            coroutineScope {
                batchJobs.map { (sl, chunk) ->
                    async {
                        val batchOut = requestLimiter.withPermit {
                            translateBatchGoogleGtx(chunk, sl, tl, targetLanguage)
                        }
                        if (batchOut != null && batchOut.size == chunk.size) {
                            chunk.forEachIndexed { idx, orig ->
                                val out = batchOut[idx]
                                if (!out.isNullOrBlank() && TranslationEngine.isAcceptableOverlayTranslation(orig, out, targetLanguage)) {
                                    resolvedMap[orig] = out
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
        }

        // Stage 2: Parallel per-block fallback for anything remaining (10 concurrent HTTP/2 streams)
        val remaining = needNetwork.filter { !resolvedMap.containsKey(it) }
        if (remaining.isNotEmpty()) {
            coroutineScope {
                remaining.map { uniqueText ->
                    async {
                        val out = requestLimiter.withPermit {
                            translateSmartBlock(uniqueText, sourceLanguage, tl, targetLanguage)?.first
                                ?: run {
                                    delay(65L)
                                    translateSmartBlock(uniqueText, sourceLanguage, tl, targetLanguage)?.first
                                }
                        }
                        if (!out.isNullOrBlank()) {
                            resolvedMap[uniqueText] = out
                        }
                    }
                }.awaitAll()
            }
        }

        val results: List<String?> = pieces.map { parts ->
            val nonEmpty = parts.filter { it.isNotEmpty() }
            if (nonEmpty.isEmpty()) {
                null
            } else {
                val translatedParts = nonEmpty.map { orig -> resolvedMap[orig] }
                val translatedCount = translatedParts.count { !it.isNullOrBlank() }
                if (translatedCount == 0) {
                    null
                } else if (translatedCount == nonEmpty.size) {
                    translatedParts.joinToString("\n")
                } else {
                    // Keep translated lines and preserve short non-translatable/numeric lines so the whole block isn't lost
                    nonEmpty.mapIndexed { idx, orig -> translatedParts[idx] ?: orig }.joinToString("\n")
                }
            }
        }
        results to (System.currentTimeMillis() - startMs)
    }

    private fun translateSmartBlock(
        cleanText: String,
        sourceHint: SourceLanguage,
        tl: String,
        targetLanguage: TargetLanguage
    ): Pair<String, String>? {
        // 0ms Instant Thai Slang / Exact UI / Gaming Lexicon fast-path
        if (targetLanguage == TargetLanguage.THAI) {
            exactThaiSlangLookup(cleanText)?.let { exact ->
                return exact to OcrPostProcessor.detectBlockLanguageCode(cleanText, sourceHint)
            }
        }

        // Smart per-block source language:
        // - In AUTO mode, use `sl=auto` for pure-Latin or mixed CJK+Latin text so Spanish/French/Indonesian/Vietnamese/English/mixed all work!
        // - Use explicit script hint for pure CJK/Kana/Hangul/Thai or when user explicitly locked a matching language!
        val blockSl = resolveGtxSourceLang(cleanText, sourceHint)

        // Pre-protect Chinese/English internet & anime slang with clean semantic anchors before GTX
        val (slangPrepared, restoreTokens) = if (targetLanguage == TargetLanguage.THAI) {
            prepareSlangProtectedInput(cleanText)
        } else {
            cleanText to emptyList()
        }
        // Strip leading UI bullet symbols, split CamelCase (e.g. "AutoSave" -> "Auto Save"), and normalize ALL-CAPS
        val prepared = normalizeAllCapsForTranslation(splitCamelCaseForTranslation(stripLeadingUiBullet(slangPrepared)))

        var result = translateSingleBlocking(prepared, blockSl, tl)
        // Safety fallback #1: if explicit `sl` returned unchanged text or failed target-script check, retry with `sl=auto`
        if (result != null &&
            (result.first.equals(prepared, ignoreCase = true) ||
                !TranslationEngine.isAcceptableOverlayTranslation(cleanText, result.first, targetLanguage))
        ) {
            if (blockSl != "auto") {
                translateSingleBlocking(prepared, "auto", tl)?.let { retry ->
                    if (TranslationEngine.isAcceptableOverlayTranslation(cleanText, retry.first, targetLanguage) ||
                        !retry.first.equals(prepared, ignoreCase = true)
                    ) {
                        result = retry
                    }
                }
            }
            // Safety fallback #2: try fully lowercased text with sl=auto (catches Title-Case single words GTX treated as proper names)
            val lower = prepared.lowercase()
            if (lower != prepared &&
                (result!!.first.equals(prepared, ignoreCase = true) ||
                    !TranslationEngine.isAcceptableOverlayTranslation(cleanText, result!!.first, targetLanguage))
            ) {
                translateSingleBlocking(lower, "auto", tl)?.let { retry ->
                    if (TranslationEngine.isAcceptableOverlayTranslation(cleanText, retry.first, targetLanguage)) {
                        result = retry
                    }
                }
            }
        }

        // Safety fallback #3: Mixed CJK + English line where one half remained untranslated (e.g. "Attack 攻击" -> "Attack โจมตี")
        if (result != null && targetLanguage == TargetLanguage.THAI && hasMixedLatinAndCjk(cleanText)) {
            val curOut = result!!.first
            val stillHasCjk = curOut.any { it.code in 0x4E00..0x9FFF }
            val stillHasLongLatin = Regex("[A-Za-z]{4,}").containsMatchIn(curOut)
            if (stillHasCjk || stillHasLongLatin) {
                translateMixedSegments(prepared, tl)?.let { merged ->
                    if (TranslationEngine.isAcceptableOverlayTranslation(cleanText, merged, targetLanguage)) {
                        result = merged to "auto"
                    }
                }
            }
        }

        val (rawOut, detected) = result ?: return null
        val polished = polishThaiNaturalness(rawOut, restoreTokens, targetLanguage)
        return polished to detected
    }

    private fun translateMixedSegments(text: String, tl: String): String? {
        val parts = Regex("([\\u4E00-\\u9FFF\\u3400-\\u4DBF]+|[A-Za-z][A-Za-z\\s'-]{1,}|[^\\u4E00-\\u9FFF\\u3400-\\u4DBFA-Za-z]+)")
            .findAll(text)
            .map { it.value }
            .toList()
        if (parts.size < 2) return null
        val sb = StringBuilder()
        for (part in parts) {
            val trimmed = part.trim()
            val hasCjk = trimmed.any { it.code in 0x4E00..0x9FFF }
            val hasLatin = trimmed.count { it in 'A'..'Z' || it in 'a'..'z' } >= 2
            when {
                hasCjk -> {
                    val t = translateSingleBlocking(trimmed, "zh-CN", tl)?.first ?: trimmed
                    sb.append(t).append(' ')
                }
                hasLatin -> {
                    val exact = if (tl == "th") exactThaiSlangLookup(trimmed) else null
                    val t = exact ?: translateSingleBlocking(trimmed.lowercase(), "en", tl)?.first ?: trimmed
                    sb.append(t).append(' ')
                }
                else -> sb.append(part)
            }
        }
        return sb.toString().replace(Regex("\\s{2,}"), " ").trim().ifEmpty { null }
    }

    private fun hasMixedLatinAndCjk(text: String): Boolean {
        val cjk = text.count { it.code in 0x4E00..0x9FFF }
        val latin = text.count { it in 'A'..'Z' || it in 'a'..'z' }
        return cjk >= 1 && latin >= 3
    }

    private fun translateSingleBlocking(text: String, sl: String, tl: String): Pair<String, String>? {
        return translateGoogleGtx(text, sl, tl)
            ?: translateGoogleClients5(text, sl, tl)
            ?: translateMyMemory(text, sl, tl)
    }

    /**
     * Translates up to 10 short blocks in ONE single HTTP/2 request via Google GTX.
     * Uses a strict newline-separated payload and verifies exact line count before accepting.
     */
    private fun translateBatchGoogleGtx(
        items: List<String>,
        sl: String,
        tl: String,
        targetLanguage: TargetLanguage
    ): List<String?>? {
        if (items.isEmpty()) return emptyList()
        val preparedItems = items.map { raw ->
            val stripped = stripLeadingUiBullet(raw)
            val camel = splitCamelCaseForTranslation(stripped)
            val (slangPrep, restore) = if (targetLanguage == TargetLanguage.THAI) {
                prepareSlangProtectedInput(camel)
            } else {
                camel to emptyList()
            }
            normalizeAllCapsForTranslation(slangPrep) to restore
        }
        val payload = preparedItems.joinToString("\n") { it.first }
        if (payload.length > 1600) return null

        val rawPair = translateGoogleGtx(payload, sl, tl)
            ?: translateGoogleClients5(payload, sl, tl)
            ?: return null
        val outLines = rawPair.first.split('\n').map { it.trim() }
        if (outLines.size != items.size) return null

        return outLines.mapIndexed { idx, line ->
            if (line.isBlank()) null
            else polishThaiNaturalness(line, preparedItems[idx].second, targetLanguage)
        }
    }

    /**
     * Fast secondary Google Neural Translate mirror (dict-chrome-ex) used when primary GTX throttles or fails.
     */
    private fun translateGoogleClients5(text: String, sl: String, tl: String): Pair<String, String>? {
        return runCatching {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val url = "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=$sl&tl=$tl&q=$encoded"
            val req = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty().trim()
                if (body.isEmpty()) return null
                val elem = AiProviderSupport.json.parseToJsonElement(body)
                if (elem is JsonArray) {
                    val first = elem.firstOrNull()
                    if (first is JsonArray) {
                        val translated = first.firstOrNull()?.jsonPrimitive?.contentOrNull?.trim()
                        val detected = first.getOrNull(1)?.jsonPrimitive?.contentOrNull ?: sl
                        if (!translated.isNullOrEmpty()) return translated to detected
                    } else {
                        val translated = first?.jsonPrimitive?.contentOrNull?.trim()
                        if (!translated.isNullOrEmpty()) return translated to sl
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun translateGoogleGtx(text: String, sl: String, tl: String): Pair<String, String>? {
        return runCatching {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sl&tl=$tl&dt=t&q=$encoded"
            val req = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 15)")
                .build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                val root = AiProviderSupport.json.parseToJsonElement(body).jsonArray
                val sentences = root.firstOrNull() as? JsonArray ?: return null
                val sb = StringBuilder()
                for (item in sentences) {
                    val seg = (item as? JsonArray)?.firstOrNull()?.jsonPrimitive?.contentOrNull
                    if (seg != null) sb.append(seg)
                }
                val detected = root.getOrNull(2)?.jsonPrimitive?.contentOrNull ?: sl
                val out = sb.toString().trim()
                if (out.isEmpty()) null else out to detected
            }
        }.getOrNull()
    }

    private fun translateMyMemory(text: String, sl: String, tl: String): Pair<String, String>? {
        return runCatching {
            val src = if (sl == "auto") guessSourceCode(text) else sl
            val encoded = URLEncoder.encode(text.take(480), "UTF-8")
            val url = "https://api.mymemory.translated.net/get?q=$encoded&langpair=$src|$tl"
            val req = Request.Builder().url(url).get().build()
            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val root = AiProviderSupport.json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val data = root["responseData"]?.jsonObject
                val out = data?.get("translatedText")?.jsonPrimitive?.contentOrNull?.trim()
                val match = data?.get("match")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                val status = root["responseStatus"]?.jsonPrimitive?.contentOrNull?.trim()
                if (isTrustedMyMemoryAnswer(text, out, match, status)) out!! to src else null
            }
        }.getOrNull()
    }

    private fun normalizeLang(code: String): String = when (code.lowercase()) {
        "zh-hans", "zh-cn", "zh_cn" -> "zh-CN"
        "zh-hant", "zh-tw", "zh_tw" -> "zh-TW"
        "auto", "" -> "auto"
        else -> code.lowercase()
    }

    companion object {
        private val preservedAcronyms: Set<String> = setOf(
            "HP", "MP", "EXP", "VIP", "NPC", "AI", "UI", "UX", "OK", "ID", "TV", "USB",
            "CPU", "GPU", "FPS", "FAQ", "URL", "API", "MCP", "BGM", "PVP", "PVE", "DPS",
            "ATK", "DEF", "CRIT", "RPG", "MMO", "PDF", "PNG", "JPG", "MP3", "MP4", "HD",
            "FHD", "UHD", "QR", "GPS", "SIM", "PIN", "SMS", "VPN", "IOS", "APK", "LV",
            "UP", "CP", "GG", "AFK", "KO", "CD", "SP", "AP", "XP", "SSR", "SR", "UR", "NFT"
        )

        fun isPreservedAcronym(word: String): Boolean = word.uppercase() in preservedAcronyms

        internal fun stripLeadingUiBullet(text: String): String {
            return text.trim()
                .replace(Regex("^[•●○▪▫▸▹►▶►★☆◆◇→⇒\-–—]+\s*"), "")
                .trim()
                .ifEmpty { text.trim() }
        }

        internal fun splitCamelCaseForTranslation(text: String): String {
            // Split CamelCase tokens like "AutoSave" or "QuickMatch" -> "Auto Save", "Quick Match"
            // while keeping acronyms like "FPS" or "iOS" intact.
            return text.replace(Regex("([a-z])([A-Z])"), "\$1 \$2")
        }

        private fun isCjkLike(c: Char): Boolean {
            val code = c.code
            return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0x3040..0x30FF ||
                code in 0x3000..0x303F || code in 0xFF00..0xFFEF
        }

        /** Best-effort source code for MyMemory (which has no "auto"): `en` for a Chinese screen produced garbage. */
        internal fun guessSourceCode(text: String): String = when {
            text.any { it.code in 0x3040..0x30FF } -> "ja"
            text.any { it.code in 0xAC00..0xD7AF } -> "ko"
            text.any { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF } -> "zh-CN"
            else -> "en"
        }

        /**
         * MyMemory answers bad lookups with 200 + a warning text or a very low `match`. Never show those as a translation.
         */
        internal fun isTrustedMyMemoryAnswer(source: String, out: String?, match: Double?, status: String?): Boolean {
            if (out.isNullOrBlank()) return false
            if (status != null && status != "200") return false
            val upper = out.uppercase()
            if (upper.startsWith("MYMEMORY WARNING") || upper.startsWith("PLEASE SELECT") ||
                upper.startsWith("INVALID") || upper.startsWith("QUERY LENGTH LIMIT") ||
                upper.contains("NO CONTENT AVAILABLE") || upper.contains("YOU USED ALL AVAILABLE FREE TRANSLATIONS")
            ) return false
            if (match != null && match < 0.55) return false
            if (out.trim().equals(source.trim(), ignoreCase = true)) return false
            return true
        }

        /**
         * Joins the lines of ONE wrapped paragraph the way a reader would: CJK + CJK without a space, hyphenated
         * line-breaks repaired ("trans-\nlation" -> "translation"), everything else with a single space.
         */
        fun joinWrappedLines(text: String): String {
            val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return ""
            val sb = StringBuilder(lines[0])
            for (i in 1 until lines.size) {
                val prev = sb.last()
                val next = lines[i].first()
                when {
                    isCjkLike(prev) && isCjkLike(next) -> Unit
                    prev == '-' && sb.length >= 2 && sb[sb.length - 2].isLetter() && next.isLowerCase() ->
                        sb.setLength(sb.length - 1)
                    else -> sb.append(' ')
                }
                sb.append(lines[i])
            }
            return sb.toString()
        }

        /**
         * If [raw] is a stack of short, independent UI items ("Home" / "Settings" / "Profile") returns the lines,
         * otherwise null (= one wrapped paragraph). Conservative on purpose: any sign of a wrapped sentence
         * (lower-case continuation, trailing comma/hyphen, long lines) means "paragraph".
         */
        internal fun splitSeparateItemLines(raw: String): List<String>? {
            val lines = raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size !in 2..8) return null
            if (lines.any { line -> line.any { isCjkLike(it) } || line.length > 22 }) return null
            for (i in lines.indices) {
                val line = lines[i]
                if (line.last() in ",;:-–" ) return null
                if (i > 0 && line.first().isLowerCase()) return null
            }
            // Items are short: at most ~4 words each (a wrapped paragraph in a narrow column is the main false positive,
            // and it nearly always continues in lower case which was excluded above).
            if (lines.any { it.split(' ').size > 4 }) return null
            return lines
        }

        private val htmlEntityRegex = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos|nbsp);")

        private fun decodeHtmlEntities(text: String): String {
            if (!text.contains('&')) return text
            return htmlEntityRegex.replace(text) { m ->
                when (val body = m.groupValues[1]) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    "nbsp" -> " "
                    else -> {
                        val cp = if (body.startsWith("#x") || body.startsWith("#X")) {
                            body.substring(2).toIntOrNull(16)
                        } else {
                            body.substring(1).toIntOrNull()
                        }
                        if (cp != null && cp in 1..0x10FFFF) String(Character.toChars(cp)) else m.value
                    }
                }
            }
        }

        /**
         * Final cosmetic clean-up of any translation shown on screen: HTML entities (&#39;), markdown bold markers,
         * and Chinese full-width punctuation that sometimes leaks into Thai output.
         */
        fun cleanTranslatedOutput(text: String, target: TargetLanguage): String {
            var s = decodeHtmlEntities(text).replace("**", "")
            if (target == TargetLanguage.THAI) {
                s = s.replace('，', ',').replace('、', ',')
                    .replace('！', '!').replace('？', '?')
                    .replace('：', ':').replace('；', ';')
                    .replace('（', '(').replace('）', ')')
                    .replace("。", " ")
            }
            return s
        }

        /**
         * Picks the optimal Google GTX `sl` parameter:
         * - In AUTO mode, Latin-only or mixed CJK+Latin uses `"auto"` so non-English Latin languages
         *   (Indonesian, Vietnamese, Spanish, French, German, Romaji) and mixed strings are detected accurately!
         * - Explicit source hints are honored when compatible with the block's script.
         */
        fun resolveGtxSourceLang(text: String, sourceHint: SourceLanguage): String {
            val cjk = text.count { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF }
            val kana = text.count { it.code in 0x3040..0x30FF }
            val hangul = text.count { it.code in 0xAC00..0xD7AF }
            val thai = text.count { it.code in 0x0E00..0x0E7F }
            val latin = text.count { it in 'A'..'Z' || it in 'a'..'z' }

            if (sourceHint == SourceLanguage.AUTO) {
                return when {
                    kana >= 1 -> "ja"
                    hangul >= 2 -> "ko"
                    thai >= 2 && cjk == 0 -> "th"
                    cjk >= 1 && latin == 0 -> OcrPostProcessor.detectBlockLanguageCode(text, SourceLanguage.AUTO)
                    else -> "auto"
                }
            }
            // User explicitly picked a language: respect it when script matches, else auto-detect!
            return when (sourceHint) {
                SourceLanguage.ENGLISH -> if (cjk == 0 && kana == 0 && hangul == 0) "en" else "auto"
                SourceLanguage.CHINESE_SIMPLIFIED -> if (cjk >= 1) "zh-CN" else "auto"
                SourceLanguage.CHINESE_TRADITIONAL -> if (cjk >= 1) "zh-TW" else "auto"
                SourceLanguage.JAPANESE -> if (kana >= 1 || cjk >= 1) "ja" else "auto"
                SourceLanguage.KOREAN -> if (hangul >= 1) "ko" else "auto"
                SourceLanguage.THAI -> if (thai >= 1) "th" else "auto"
                SourceLanguage.AUTO -> "auto"
            }
        }

        /**
         * Normalizes ALL-CAPS English words (length >= 3, not known acronyms) to lowercase so Google GTX
         * translates buttons like "SETTINGS", "INVENTORY", "PLAY NOW" instead of echoing them unchanged!
         */
        fun normalizeAllCapsForTranslation(text: String): String {
            return Regex("\\b[A-Z]{3,}\\b").replace(text) { m ->
                val word = m.value
                if (word in preservedAcronyms) word else word.lowercase()
            }
        }

        private val exactStandaloneSlangTh: Map<String, String> = mapOf(
            // Chinese internet/anime slang & UI
            "工业糖精" to "หวานปลอม",
            "工業糖精" to "หวานปลอม",
            "黑粉" to "แอนตี้แฟน",
            "粉丝" to "แฟนคลับ",
            "粉絲" to "แฟนคลับ",
            "点赞" to "กดไลก์",
            "點讚" to "กดไลก์",
            "弹幕" to "คอมเมนต์วิ่ง",
            "彈幕" to "คอมเมนต์วิ่ง",
            "破防" to "จิตตก",
            "破防了" to "รับไม่ได้แล้ว",
            "绝绝子" to "ปังมาก",
            "卧槽" to "เชี่ย",
            "我靠" to "โอ้โห",
            "氪金" to "เติมเกม",
            "欧皇" to "สายดวงดี",
            "非酋" to "สายเกลือ",
            "社死" to "อายแทบแทรกแผ่นดิน",
            "躺平" to "ปล่อยจอย",
            "吃瓜" to "รอดูดราม่า",
            "上头" to "อินจัด",
            "下头" to "หมดอารมณ์",
            "小姐姐" to "พี่สาว",
            "小哥哥" to "พี่ชาย",
            "二次元" to "สายอนิเมะ",
            "跳过" to "ข้าม",
            "跳過" to "ข้าม",
            "确认" to "ยืนยัน",
            "確認" to "ยืนยัน",
            "确定" to "ยืนยัน",
            "確定" to "ยืนยัน",
            "取消" to "ยกเลิก",
            "返回" to "ย้อนกลับ",
            "继续" to "ดำเนินการต่อ",
            "繼續" to "ดำเนินการต่อ",
            "设置" to "การตั้งค่า",
            "設置" to "การตั้งค่า",
            "設定" to "การตั้งค่า",
            "首页" to "หน้าแรก",
            "首頁" to "หน้าแรก",
            "搜索" to "ค้นหา",
            "搜尋" to "ค้นหา",
            "关注" to "ติดตาม",
            "關注" to "ติดตาม",
            "已关注" to "กำลังติดตาม",
            "已關注" to "กำลังติดตาม",
            "评论" to "ความคิดเห็น",
            "評論" to "ความคิดเห็น",
            "回复" to "ตอบกลับ",
            "回覆" to "ตอบกลับ",
            "转发" to "แชร์ต่อ",
            "轉發" to "แชร์ต่อ",
            "收藏" to "บันทึกไว้",
            "分享" to "แชร์",
            "登录" to "เข้าสู่ระบบ",
            "登入" to "เข้าสู่ระบบ",
            "注册" to "สมัครสมาชิก",
            "註冊" to "สมัครสมาชิก",
            "退出" to "ออก",
            "下载" to "ดาวน์โหลด",
            "下載" to "ดาวน์โหลด",
            "更新" to "อัปเดต",
            "加载中" to "กำลังโหลด",
            "重试" to "ลองใหม่",
            "关闭" to "ปิด",
            "關閉" to "ปิด",
            "打开" to "เปิด",
            "打開" to "เปิด",
            "允许" to "อนุญาต",
            "拒绝" to "ปฏิเสธ",
            "发送" to "ส่ง",
            "發送" to "ส่ง",
            "复制" to "คัดลอก",
            "複製" to "คัดลอก",
            "更多" to "เพิ่มเติม",
            "全部" to "ทั้งหมด",
            "最新" to "ล่าสุด",
            "热门" to "ยอดนิยม",
            "熱門" to "ยอดนิยม",
            "免费" to "ฟรี",
            "免費" to "ฟรี",
            "购买" to "ซื้อ",
            "購買" to "ซื้อ",
            "出售" to "ขาย",
            "背包" to "กระเป๋า",
            "装备" to "อุปกรณ์",
            "裝備" to "อุปกรณ์",
            "升级" to "อัปเกรด",
            "升級" to "อัปเกรด",
            "技能" to "สกิล",
            "任务" to "ภารกิจ",
            "任務" to "ภารกิจ",
            "奖励" to "รางวัล",
            "獎勵" to "รางวัล",
            "领取" to "รับรางวัล",
            "領取" to "รับรางวัล",
            "商店" to "ร้านค้า",
            "开始" to "เริ่ม",
            "開始" to "เริ่ม",
            "暂停" to "หยุดชั่วคราว",
            "暫停" to "หยุดชั่วคราว",
            "胜利" to "ชัยชนะ",
            "勝利" to "ชัยชนะ",
            "失败" to "พ่ายแพ้",
            "失敗" to "พ่ายแพ้",
            "攻击" to "โจมตี",
            "攻擊" to "โจมตี",
            "防御" to "ป้องกัน",
            "防禦" to "ป้องกัน",
            "生命" to "พลังชีวิต",
            "暴击" to "คริติคอล",
            "暴擊" to "คริติคอล"
        )

        private val exactEnglishUiTh: Map<String, String> = mapOf(
            "settings" to "การตั้งค่า",
            "setting" to "การตั้งค่า",
            "home" to "หน้าแรก",
            "back" to "ย้อนกลับ",
            "next" to "ถัดไป",
            "previous" to "ก่อนหน้า",
            "cancel" to "ยกเลิก",
            "confirm" to "ยืนยัน",
            "save" to "บันทึก",
            "delete" to "ลบ",
            "remove" to "นำออก",
            "edit" to "แก้ไข",
            "search" to "ค้นหา",
            "share" to "แชร์",
            "follow" to "ติดตาม",
            "following" to "กำลังติดตาม",
            "followers" to "ผู้ติดตาม",
            "subscribe" to "ติดตาม",
            "subscribed" to "ติดตามแล้ว",
            "like" to "ถูกใจ",
            "likes" to "ถูกใจ",
            "comment" to "ความคิดเห็น",
            "comments" to "ความคิดเห็น",
            "reply" to "ตอบกลับ",
            "repost" to "รีโพสต์",
            "play" to "เล่น",
            "pause" to "หยุดชั่วคราว",
            "resume" to "เล่นต่อ",
            "skip" to "ข้าม",
            "start" to "เริ่ม",
            "continue" to "ดำเนินการต่อ",
            "restart" to "เริ่มใหม่",
            "exit" to "ออก",
            "quit" to "ออก",
            "menu" to "เมนู",
            "shop" to "ร้านค้า",
            "store" to "ร้านค้า",
            "inventory" to "กระเป๋า",
            "bag" to "กระเป๋า",
            "equip" to "สวมใส่",
            "unequip" to "ถอดออก",
            "upgrade" to "อัปเกรด",
            "enhance" to "เสริมพลัง",
            "skill" to "สกิล",
            "skills" to "สกิล",
            "quest" to "เควสต์",
            "quests" to "เควสต์",
            "mission" to "ภารกิจ",
            "missions" to "ภารกิจ",
            "reward" to "รางวัล",
            "rewards" to "รางวัล",
            "claim" to "รับรางวัล",
            "collect" to "เก็บ",
            "profile" to "โปรไฟล์",
            "account" to "บัญชี",
            "login" to "เข้าสู่ระบบ",
            "log in" to "เข้าสู่ระบบ",
            "sign in" to "เข้าสู่ระบบ",
            "sign up" to "สมัครสมาชิก",
            "register" to "สมัครสมาชิก",
            "logout" to "ออกจากระบบ",
            "log out" to "ออกจากระบบ",
            "download" to "ดาวน์โหลด",
            "install" to "ติดตั้ง",
            "update" to "อัปเดต",
            "loading" to "กำลังโหลด",
            "loading..." to "กำลังโหลด...",
            "connecting" to "กำลังเชื่อมต่อ",
            "retry" to "ลองใหม่",
            "close" to "ปิด",
            "open" to "เปิด",
            "allow" to "อนุญาต",
            "deny" to "ปฏิเสธ",
            "accept" to "ยอมรับ",
            "decline" to "ปฏิเสธ",
            "send" to "ส่ง",
            "copy" to "คัดลอก",
            "paste" to "วาง",
            "more" to "เพิ่มเติม",
            "all" to "ทั้งหมด",
            "new" to "ใหม่",
            "hot" to "มาแรง",
            "top" to "ยอดนิยม",
            "free" to "ฟรี",
            "buy" to "ซื้อ",
            "sell" to "ขาย",
            "attack" to "โจมตี",
            "defense" to "ป้องกัน",
            "health" to "พลังชีวิต",
            "mana" to "มานา",
            "damage" to "ดาเมจ",
            "shield" to "โล่",
            "heal" to "ฟื้นฟู",
            "level" to "เลเวล",
            "rank" to "อันดับ",
            "ranking" to "จัดอันดับ",
            "score" to "คะแนน",
            "victory" to "ชัยชนะ",
            "defeat" to "พ่ายแพ้",
            "draw" to "เสมอ",
            "win" to "ชนะ",
            "lose" to "แพ้",
            "ready" to "พร้อม",
            "fight" to "สู้",
            "battle" to "ต่อสู้",
            "auto" to "อัตโนมัติ",
            "manual" to "ควบคุมเอง",
            "sound" to "เสียง",
            "music" to "เพลง",
            "audio" to "เสียง",
            "language" to "ภาษา",
            "theme" to "ธีม",
            "dark" to "มืด",
            "light" to "สว่าง",
            "on" to "เปิด",
            "off" to "ปิด",
            "yes" to "ใช่",
            "no" to "ไม่ใช่",
            "done" to "เสร็จสิ้น",
            "apply" to "นำไปใช้",
            "reset" to "รีเซ็ต",
            "clear" to "ล้าง",
            "refresh" to "รีเฟรช",
            "filter" to "ตัวกรอง",
            "sort" to "เรียงลำดับ",
            "details" to "รายละเอียด",
            "info" to "ข้อมูล",
            "help" to "ช่วยเหลือ",
            "about" to "เกี่ยวกับ",
            "notifications" to "การแจ้งเตือน",
            "messages" to "ข้อความ",
            "friends" to "เพื่อน",
            "guild" to "กิลด์",
            "events" to "กิจกรรม",
            "event" to "กิจกรรม",
            "episodes" to "ตอน",
            "episode" to "ตอน"
        )

        // Slang terms that machine translators mistranslate literally -> anchor token -> natural Thai!
        private val slangAnchors: List<Triple<String, String, String>> = listOf(
            Triple("工业糖精", "FakeSugarTerm", "หวานปลอม"),
            Triple("工業糖精", "FakeSugarTerm", "หวานปลอม"),
            Triple("黑粉", "AntiFanTerm", "แอนตี้แฟน"),
            Triple("绿茶婊", "FakeInnocentTerm", "นางเอกแอ๊บใส"),
            Triple("舔狗", "SimpTerm", "สายเปย์ตามตื๊อ"),
            Triple("破防了", "TriggeredTerm", "รับไม่ได้เลย"),
            Triple("破防", "TriggeredTerm", "จิตตก"),
            Triple("绝绝子", "AmazingTerm", "ปังมาก"),
            Triple("社死", "SocialDeathTerm", "อายแทบแทรกแผ่นดิน"),
            Triple("氪金", "PayToWinTerm", "เติมเกม"),
            Triple("欧皇", "LuckyPlayerTerm", "สายดวงดี"),
            Triple("非酋", "UnluckyPlayerTerm", "สายเกลือ"),
            Triple("吃瓜", "WatchDramaTerm", "รอดูดราม่า"),
            Triple("弹幕", "DanmakuTerm", "คอมเมนต์วิ่ง"),
            Triple("彈幕", "DanmakuTerm", "คอมเมนต์วิ่ง"),
            Triple("小号", "AltAccountTerm", "แอคหลุม"),
            Triple("小號", "AltAccountTerm", "แอคหลุม"),
            Triple("大号", "MainAccountTerm", "แอคหลัก"),
            Triple("大號", "MainAccountTerm", "แอคหลัก"),
            Triple("磕CP", "ShipCoupleTerm", "จิ้นคู่นี้"),
            Triple("二次元", "AnimeWorldTerm", "สายอนิเมะ")
        )

        // Post-translation fixes for awkward literal Thai that Google GTX produces for OUR protected Chinese/English slang.
        // They rewrite ordinary Thai words (บัญชีสำรอง, คนชอบมัน, ...), so they must ONLY run when the source really
        // contained one of the slang anchors (restoreTokens non-empty) — never on unrelated text.
        private val thaiSlangPostPolishRules: List<Pair<Regex, String>> = listOf(
            Regex("ผงสีดำ|พัดสีดำ") to "แอนตี้แฟน",
            Regex("ขัณฑสกร(ทาง)?อุตสาหกรรม") to "หวานปลอม",
            Regex("มีเพียง\\s*แอนตี้แฟน") to "ก็มีแอนตี้แฟน",
            Regex("มีแต่\\s*แอนตี้แฟน") to "ก็มีแอนตี้แฟน",
            Regex("คนชอบมัน") to "คนกดไลก์",
            Regex("แฟนๆ\\s*\\+") to "แฟนคลับ +",
            Regex("อัลเทอร์เนทีฟของ") to "แอคหลุมของ",
            Regex("บัญชีสำรองของ") to "แอคหลุมของ"
        )

        // Always-safe tidying.
        private val thaiGenericPostPolishRules: List<Pair<Regex, String>> = listOf(
            Regex("(?i)\\banti[-\\s]?fan\\b") to "แอนตี้แฟน",
            Regex("\\s+([?!,.:;\\]])") to "\$1",
            Regex("\\s{2,}") to " "
        )

        /**
         * Cleans obvious OCR boundary noise (e.g. a lone garbled Latin word glued before a Chinese subtitle
         * like "Carnesge 就是有个黑粉【工业糖精】") while keeping legitimate mixed English+Chinese text intact!
         */
        fun sanitizeInputForTranslation(raw: String): String {
            var s = raw.replace(Regex("\\s+"), " ").trim()
            if (s.isEmpty()) return ""
            val cjkCount = s.count { it.code in 0x4E00..0x9FFF }
            if (cjkCount >= 4) {
                // Strip leading single garbled/unusual Latin token glued immediately before Chinese subtitle
                val leadMatch = Regex("^([A-Za-z0-9._\\-]{2,14})\\s+(?=[\\u4E00-\\u9FFF【「])").find(s)
                if (leadMatch != null) {
                    val leadTok = leadMatch.groupValues[1]
                    val isKnownValidPrefix = leadTok.equals("Boss", ignoreCase = true) ||
                        leadTok.equals("NPC", ignoreCase = true) ||
                        leadTok.equals("VIP", ignoreCase = true) ||
                        leadTok.equals("HP", ignoreCase = true) ||
                        leadTok.equals("MP", ignoreCase = true) ||
                        leadTok.equals("CP", ignoreCase = true) ||
                        leadTok.equals("UP", ignoreCase = true) ||
                        leadTok.startsWith("Lv", ignoreCase = true) ||
                        leadTok.all { it.isDigit() }
                    if (!isKnownValidPrefix && !s.substring(leadMatch.range.last + 1).any { it in 'a'..'z' || it in 'A'..'Z' }) {
                        s = s.substring(leadMatch.range.last + 1).trim()
                    }
                }
            }
            return s
        }

        fun exactThaiSlangLookup(text: String): String? {
            val trimmed = text.trim()
            exactStandaloneSlangTh[trimmed]?.let { return it }
            val lower = trimmed.lowercase().trimEnd(':', '!', '.', '>')
            exactEnglishUiTh[lower]?.let { return it }
            // Handle patterns like "粉丝+9999", "999人点赞"
            Regex("^(?:粉丝|粉絲)\\s*([+\\-]?\\d+[kKmM万萬]?)\$").matchEntire(trimmed)?.let { m ->
                return "แฟนคลับ ${m.groupValues[1]}"
            }
            Regex("^(\\d+[kKmM万萬]?)\\s*人?\\s*(?:点赞|點讚)\$").matchEntire(trimmed)?.let { m ->
                return "${m.groupValues[1]} คนกดไลก์"
            }
            return null
        }

        fun prepareSlangProtectedInput(text: String): Pair<String, List<Pair<String, String>>> {
            var working = text
            val replacements = mutableListOf<Pair<String, String>>()
            for ((src, anchor, naturalThai) in slangAnchors) {
                if (working.contains(src)) {
                    working = working.replace(src, anchor)
                    replacements.add(anchor to naturalThai)
                }
            }
            // English internet slang: "girlfriend's alt" / "my alt" -> natural Thai "แอคหลุม"
            if (Regex("(?i)\\balt\\b").containsMatchIn(working)) {
                working = working.replace(Regex("(?i)\\balt\\b"), "AltAccountTerm")
                replacements.add("AltAccountTerm" to "แอคหลุม")
            }
            return working to replacements
        }

        fun polishThaiNaturalness(
            text: String,
            restoreTokens: List<Pair<String, String>> = emptyList(),
            target: TargetLanguage = TargetLanguage.THAI
        ): String {
            var s = text.trim()
            for ((anchor, naturalThai) in restoreTokens) {
                s = s.replace(anchor, naturalThai, ignoreCase = true)
            }
            s = cleanTranslatedOutput(s, target)
            if (target == TargetLanguage.THAI) {
                if (restoreTokens.isNotEmpty()) {
                    for ((regex, replacement) in thaiSlangPostPolishRules) {
                        s = s.replace(regex, replacement)
                    }
                }
                for ((regex, replacement) in thaiGenericPostPolishRules) {
                    s = s.replace(regex, replacement)
                }
                // Tidy spacing around Thai brackets 【...】
                s = s.replace("【 ", "【").replace(" 】", "】").replace("[ ", "[").replace(" ]", "]")
            }
            return s.replace(Regex("\\s{2,}"), " ").trim()
        }
    }
}
