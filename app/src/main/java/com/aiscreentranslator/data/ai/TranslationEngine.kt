package com.aiscreentranslator.data.ai

import com.aiscreentranslator.data.mcp.McpManager
import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.AiProviderType
import com.aiscreentranslator.domain.model.GameContentCategory
import com.aiscreentranslator.domain.model.GlossaryEntry
import com.aiscreentranslator.domain.model.McpIntegrationMode
import com.aiscreentranslator.domain.model.OcrBlock
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslatedOverlayBlock
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.model.TranslationResult
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.domain.ocr.OcrPostProcessor
import com.aiscreentranslator.domain.translation.ContextMemoryManager
import com.aiscreentranslator.domain.translation.GamingGlossaryManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient

/**
 * Central Translation Engine orchestrating:
 * - Ultra-Fast Free Engine (`FastFreeTranslator`, ~20-100ms warm HTTP/2) for sub-second ("วิ ต่อ วิ") Live Overlay!
 * - Per-Block LRU Cache (500 blocks): cached blocks resolve in 0ms while scrolling feeds!
 * - Natural AI Providers: OpenRouter, Gemini, OpenAI-Compatible, Custom Proxy, Demo Mode
 * - MCP Context Enrichment & Direct MCP Tool Translation
 */
class TranslationEngine(
    private val contextMemory: ContextMemoryManager,
    okHttpClient: OkHttpClient = OkHttpClient(),
    private val geminiProvider: AiTranslationProvider = GeminiTranslationProvider(okHttpClient),
    private val openAiProvider: AiTranslationProvider = OpenAiCompatibleProvider(okHttpClient),
    private val customProvider: AiTranslationProvider = CustomEndpointProvider(okHttpClient),
    private val demoProvider: AiTranslationProvider = DemoTranslationProvider(),
    private val fastFreeTranslator: FastFreeTranslator = FastFreeTranslator(okHttpClient),
    private val mcpManager: McpManager? = null,
    private val keylessAiTranslator: KeylessAiTranslator = KeylessAiTranslator(okHttpClient)
) {
    private val cacheLock = Any()
    private val lruCache = object : LinkedHashMap<String, TranslationResult>(180, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TranslationResult>?): Boolean =
            size > 180
    }

    // Per-block cache so scrolling Douyin/manga/games reuses already-translated blocks in 0ms!
    private val blockCache = object : LinkedHashMap<String, String>(500, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > 500
    }

    // Dedicated Natural AI refined cache — ALWAYS preferred over literal fast cache!
    private val refinedBlockCache = object : LinkedHashMap<String, String>(600, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > 600
    }

    private val _quotaWarning = MutableStateFlow<String?>(null)
    val quotaWarning: StateFlow<String?> = _quotaWarning.asStateFlow()

    suspend fun translate(
        rawRequest: TranslationRequest,
        config: AiConfig,
        apiKey: String,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
        saveToContext: Boolean = true,
        mcpEnabled: Boolean = false,
        mcpIntegrationMode: McpIntegrationMode = McpIntegrationMode.CONTEXT_ENRICHMENT,
        fastFreeEngineEnabled: Boolean = false
    ): TranslationOutcome {
        val trimmedText = rawRequest.text.trim()
        if (trimmedText.isEmpty()) {
            return TranslationOutcome.Failure(TranslationError.InvalidInput("ไม่พบข้อความสำหรับแปล"))
        }

        // Ultra-Fast Free Engine path (~20-100ms, zero API key needed!) — prefers Natural AI refined cache if already available!
        if (fastFreeEngineEnabled && !config.demoModeEnabled) {
            val refinedKey = buildRefinedCacheKey(trimmedText, rawRequest.targetLanguage, rawRequest.style)
            val fastKey = "fast|${rawRequest.targetLanguage.code}|${OcrPostProcessor.computeNormalizedHash(trimmedText)}"
            if (!rawRequest.forceBypassCache) {
                val refinedHit = synchronized(cacheLock) { refinedBlockCache[refinedKey] }
                if (refinedHit != null) {
                    return TranslationOutcome.Success(
                        TranslationResult(
                            originalText = trimmedText,
                            translatedText = refinedHit,
                            detectedLanguage = rawRequest.sourceLanguageHint,
                            targetLanguage = rawRequest.targetLanguage,
                            style = rawRequest.style,
                            providerName = "AI Natural Cache",
                            latencyMs = 0L,
                            fromCache = true
                        )
                    )
                }
                val cached = synchronized(cacheLock) { lruCache[fastKey] }
                if (cached != null) return TranslationOutcome.Success(cached.copy(fromCache = true))
            }
            val fastOutcome = fastFreeTranslator.translate(rawRequest.copy(text = trimmedText), config, "")
            if (fastOutcome is TranslationOutcome.Success) {
                synchronized(cacheLock) { lruCache[fastKey] = fastOutcome.result }
                if (saveToContext) {
                    contextMemory.addTurn(
                        originalText = fastOutcome.result.originalText,
                        translatedText = fastOutcome.result.translatedText,
                        sourceLanguage = fastOutcome.result.detectedLanguage
                    )
                }
                return fastOutcome
            }
            // Fall through to MCP / AI if fast endpoint transiently failed
        }

        val hasDirectLlmCredentials = apiKey.isNotBlank() || config.useBackendProxy || config.demoModeEnabled
        val useDirectMcp = mcpEnabled && mcpManager != null && (
            mcpIntegrationMode == McpIntegrationMode.DIRECT_TRANSLATION_TOOL || !hasDirectLlmCredentials
            )

        if (useDirectMcp) {
            val activeMcp = mcpManager!!
            val cacheKey = buildCacheKey(rawRequest.copy(text = trimmedText), config, mcpEnabled = true, directMcp = true)
            if (!rawRequest.forceBypassCache) {
                val cached = synchronized(cacheLock) { lruCache[cacheKey] }
                if (cached != null) return TranslationOutcome.Success(cached.copy(fromCache = true))
            }

            val startMs = System.currentTimeMillis()
            val direct = runCatching { activeMcp.translateDirectly(rawRequest.copy(text = trimmedText)) }.getOrNull()
            if (direct != null) {
                val (rawMcpText, toolLabel) = direct
                val parsed = AiProviderSupport.parseStructuredResponse(
                    rawText = rawMcpText,
                    request = rawRequest.copy(text = trimmedText),
                    providerName = "MCP ($toolLabel)",
                    latencyMs = System.currentTimeMillis() - startMs
                ).copy(mcpToolsUsed = listOf(toolLabel))

                synchronized(cacheLock) { lruCache[cacheKey] = parsed }
                if (saveToContext) {
                    contextMemory.addTurn(
                        originalText = parsed.originalText,
                        translatedText = parsed.translatedText,
                        sourceLanguage = parsed.detectedLanguage
                    )
                }
                return TranslationOutcome.Success(parsed)
            }
        }

        if (!hasDirectLlmCredentials) {
            return TranslationOutcome.Failure(TranslationError.ApiKeyMissing)
        }

        val activeContext = if (rawRequest.contextTurns.isNotEmpty()) {
            rawRequest.contextTurns
        } else {
            contextMemory.getActiveContext()
        }

        val gameCategory = if (rawRequest.gamingModeEnabled && rawRequest.gameContentCategory == GameContentCategory.GENERAL) {
            GamingGlossaryManager.classifyContent(trimmedText)
        } else {
            rawRequest.gameContentCategory
        }

        var mcpContextText = rawRequest.mcpContext
        var mcpToolsUsed = emptyList<String>()
        if (mcpEnabled && mcpManager != null && mcpIntegrationMode == McpIntegrationMode.CONTEXT_ENRICHMENT && !config.demoModeEnabled) {
            val activeMcp = mcpManager
            val enriched = runCatching { activeMcp.enrichContext(rawRequest.copy(text = trimmedText)) }.getOrNull()
            if (enriched != null && enriched.contextText.isNotBlank()) {
                mcpContextText = listOfNotNull(mcpContextText, enriched.contextText).joinToString("\n")
                mcpToolsUsed = enriched.toolsUsed
            }
        }

        val enrichedRequest = rawRequest.copy(
            text = trimmedText,
            contextTurns = activeContext,
            glossaryEntries = rawRequest.glossaryEntries.ifEmpty { glossaryEntries },
            gameContentCategory = gameCategory,
            mcpContext = mcpContextText
        )

        val cacheKey = buildCacheKey(enrichedRequest, config, mcpEnabled, directMcp = false)
        if (!enrichedRequest.forceBypassCache) {
            val cached = synchronized(cacheLock) { lruCache[cacheKey] }
            if (cached != null) {
                return TranslationOutcome.Success(cached.copy(fromCache = true))
            }
        }

        val provider = selectProvider(config, apiKey)
        val outcome = provider.translate(enrichedRequest, config, apiKey)

        when (outcome) {
            is TranslationOutcome.Success -> {
                _quotaWarning.value = null
                val finalResult = outcome.result.copy(mcpToolsUsed = mcpToolsUsed)
                synchronized(cacheLock) { lruCache[cacheKey] = finalResult }
                if (saveToContext && !finalResult.isDemoResult) {
                    contextMemory.addTurn(
                        originalText = finalResult.originalText,
                        translatedText = finalResult.translatedText,
                        sourceLanguage = finalResult.detectedLanguage
                    )
                }
                return TranslationOutcome.Success(finalResult)
            }
            is TranslationOutcome.Failure -> {
                if (outcome.error is TranslationError.QuotaExceeded) {
                    _quotaWarning.value = outcome.error.userMessage
                }
                return outcome
            }
        }
    }

    /**
     * Sub-Second Per-Block Cached Batch Overlay Translation!
     * - Already-seen blocks resolve in 0ms from `blockCache`
     * - Only genuinely NEW blocks are sent in ONE compact batch request (~30ms in Fast Free mode!)
     */
    suspend fun translateBlocksForOverlay(
        blocks: List<OcrBlock>,
        sourceLanguage: SourceLanguage,
        targetLanguage: TargetLanguage,
        style: TranslationStyle,
        gamingModeEnabled: Boolean,
        config: AiConfig,
        apiKey: String,
        glossaryEntries: List<GlossaryEntry> = emptyList(),
        mcpEnabled: Boolean = false,
        mcpIntegrationMode: McpIntegrationMode = McpIntegrationMode.CONTEXT_ENRICHMENT,
        fastFreeEngineEnabled: Boolean = false
    ): Pair<List<TranslatedOverlayBlock>, TranslationOutcome> {
        if (blocks.isEmpty()) {
            return emptyList<TranslatedOverlayBlock>() to TranslationOutcome.Failure(
                TranslationError.InvalidInput("ไม่พบข้อความบนหน้าจอ")
            )
        }

        val cappedBlocks = blocks.take(100)
        val modeTag = if (fastFreeEngineEnabled) "fast" else "${config.providerType.id}:${style.id}"

        // 1. Separate cached blocks (0ms!) from uncached new blocks — ALWAYS prefer Natural AI refined cache!
        val resolvedByPos = arrayOfNulls<String>(cappedBlocks.size)
        val missingIndices = mutableListOf<Int>()
        var refinedHitCount = 0

        synchronized(cacheLock) {
            cappedBlocks.forEachIndexed { idx, block ->
                val rKey = buildRefinedCacheKey(block.text, targetLanguage, style)
                val refinedHit = refinedBlockCache[rKey]
                if (refinedHit != null && isAcceptableOverlayTranslation(block.text, refinedHit, targetLanguage)) {
                    resolvedByPos[idx] = refinedHit
                    refinedHitCount++
                } else {
                    val bKey = buildBlockCacheKey(block.text, targetLanguage, modeTag)
                    val hit = blockCache[bKey]
                    if (hit != null && isAcceptableOverlayTranslation(block.text, hit, targetLanguage)) {
                        resolvedByPos[idx] = hit
                    } else {
                        missingIndices.add(idx)
                    }
                }
            }
        }

        // All blocks already cached -> 0ms instant overlay refresh!
        if (missingIndices.isEmpty()) {
            val allBlocks = cappedBlocks.mapIndexedNotNull { idx, b ->
                val t = resolvedByPos[idx] ?: return@mapIndexedNotNull null
                if (!isAcceptableOverlayTranslation(b.text, t, targetLanguage)) null
                else toOverlayBlock(idx, b, t)
            }
            return allBlocks to TranslationOutcome.Success(
                TranslationResult(
                    originalText = cappedBlocks.joinToString("\n") { it.text },
                    translatedText = allBlocks.joinToString("\n") { it.translatedText },
                    detectedLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    style = style,
                    providerName = when {
                        refinedHitCount == cappedBlocks.size -> "AI Natural Cache"
                        fastFreeEngineEnabled -> "Fast Cache"
                        else -> "AI Cache"
                    },
                    latencyMs = 0L,
                    fromCache = true
                )
            )
        }

        // 2A. Ultra-Fast Free Engine path: Throttled HTTP/2 parallel per-block translation (zero 429 drops!)
        val missingBlocks = missingIndices.map { cappedBlocks[it] }
        if (fastFreeEngineEnabled && !config.demoModeEnabled) {
            val (translatedList, elapsedMs) = fastFreeTranslator.translateBlocksParallel(
                texts = missingBlocks.map { it.text },
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage
            )
            var successCount = 0
            val stubbornIndices = mutableListOf<Int>()
            synchronized(cacheLock) {
                translatedList.forEachIndexed { localIdx, translated ->
                    val globalIdx = missingIndices[localIdx]
                    val origText = cappedBlocks[globalIdx].text
                    // CRITICAL: NEVER poison blockCache with untranslated or wrong-language results!
                    if (!translated.isNullOrBlank() && isAcceptableOverlayTranslation(origText, translated, targetLanguage)) {
                        resolvedByPos[globalIdx] = translated
                        blockCache[buildBlockCacheKey(origText, targetLanguage, modeTag)] = translated
                        successCount++
                    } else {
                        stubbornIndices.add(globalIdx)
                    }
                }
            }

            // Only run synchronous Keyless AI rescue if Fast Free returned ZERO blocks (total fallback).
            // When fast blocks succeeded, return IMMEDIATELY (~120ms) and let Stage-2 background refine stubborn blocks without blocking!
            if (stubbornIndices.isNotEmpty() && successCount == 0) {
                for (chunk in stubbornIndices.chunked(10).take(2)) {
                    val rescueTexts = chunk.map { cappedBlocks[it].text }
                    val rescued = runCatching {
                        keylessAiTranslator.translateBatch(rescueTexts, targetLanguage, style)
                    }.getOrDefault(emptyList())
                    synchronized(cacheLock) {
                        rescued.forEachIndexed { rIdx, rawOut ->
                            if (!rawOut.isNullOrBlank()) {
                                val globalIdx = chunk[rIdx]
                                val origText = cappedBlocks[globalIdx].text
                                val polished = FastFreeTranslator.polishThaiNaturalness(rawOut, emptyList(), targetLanguage)
                                if (isSafeAiRefinement(origText, polished, targetLanguage)) {
                                    resolvedByPos[globalIdx] = polished
                                    blockCache[buildBlockCacheKey(origText, targetLanguage, modeTag)] = polished
                                    refinedBlockCache[buildRefinedCacheKey(origText, targetLanguage, style)] = polished
                                    successCount++
                                }
                            }
                        }
                    }
                }
            }

            if (successCount > 0) {
                val finalBlocks = cappedBlocks.mapIndexedNotNull { idx, b ->
                    val t = resolvedByPos[idx]
                    if (t.isNullOrBlank() || !isAcceptableOverlayTranslation(b.text, t, targetLanguage)) null
                    else toOverlayBlock(idx, b, t)
                }
                return finalBlocks to TranslationOutcome.Success(
                    TranslationResult(
                        originalText = cappedBlocks.joinToString("\n") { it.text },
                        translatedText = finalBlocks.joinToString("\n") { it.translatedText },
                        detectedLanguage = sourceLanguage,
                        targetLanguage = targetLanguage,
                        style = style,
                        providerName = fastFreeTranslator.providerName,
                        latencyMs = elapsedMs
                    )
                )
            }
        }

        // 2B. AI Natural / MCP batch path: translate ONLY missing blocks in 1 compact call!
        val combinedTagged = if (missingBlocks.size == 1) {
            FastFreeTranslator.joinWrappedLines(missingBlocks.first().text)
        } else {
            missingBlocks.mapIndexed { localIdx, block ->
                "[#$localIdx] ${FastFreeTranslator.joinWrappedLines(block.text)}"
            }.joinToString("\n")
        }

        val outcome = translate(
            rawRequest = TranslationRequest(
                text = combinedTagged,
                sourceLanguageHint = sourceLanguage,
                targetLanguage = targetLanguage,
                style = style,
                gamingModeEnabled = gamingModeEnabled,
                requestAlternatives = false
            ),
            config = config,
            apiKey = apiKey,
            glossaryEntries = glossaryEntries,
            saveToContext = !fastFreeEngineEnabled,
            mcpEnabled = mcpEnabled,
            mcpIntegrationMode = mcpIntegrationMode,
            fastFreeEngineEnabled = false
        )

        if (outcome !is TranslationOutcome.Success) {
            // Even if network failed for new blocks, still render whatever blocks were already cached!
            val partial = cappedBlocks.mapIndexedNotNull { idx, b ->
                val t = resolvedByPos[idx]
                if (t.isNullOrBlank() || !isAcceptableOverlayTranslation(b.text, t, targetLanguage)) null
                else toOverlayBlock(idx, b, t)
            }
            return partial to outcome
        }

        val isRealAi = !outcome.result.isDemoResult
        // 3. Map newly translated blocks back into `resolvedByPos` & populate both caches (only if target language valid!)
        if (missingBlocks.size == 1) {
            val idx = missingIndices.first()
            val t = outcome.result.translatedText.trim()
            if (isAcceptableOverlayTranslation(cappedBlocks[idx].text, t, targetLanguage)) {
                resolvedByPos[idx] = t
                synchronized(cacheLock) {
                    blockCache[buildBlockCacheKey(cappedBlocks[idx].text, targetLanguage, modeTag)] = t
                    if (isRealAi) {
                        refinedBlockCache[buildRefinedCacheKey(cappedBlocks[idx].text, targetLanguage, style)] = t
                    }
                }
            }
        } else {
            val newlyMapped = splitTaggedTranslation(missingBlocks, outcome.result.translatedText)
            synchronized(cacheLock) {
                newlyMapped.forEach { mapped ->
                    val globalIdx = missingIndices.getOrNull(mapped.id) ?: return@forEach
                    if (isAcceptableOverlayTranslation(cappedBlocks[globalIdx].text, mapped.translatedText, targetLanguage)) {
                        resolvedByPos[globalIdx] = mapped.translatedText
                        blockCache[buildBlockCacheKey(cappedBlocks[globalIdx].text, targetLanguage, modeTag)] = mapped.translatedText
                        if (isRealAi) {
                            refinedBlockCache[buildRefinedCacheKey(cappedBlocks[globalIdx].text, targetLanguage, style)] = mapped.translatedText
                        }
                    }
                }
            }
        }

        val finalBlocks = cappedBlocks.mapIndexedNotNull { idx, b ->
            val translated = resolvedByPos[idx]
            if (translated.isNullOrBlank() || !isAcceptableOverlayTranslation(b.text, translated, targetLanguage)) null
            else toOverlayBlock(idx, b, translated)
        }
        return finalBlocks to outcome
    }

    /**
     * Stage-2 Background Natural AI Refinement for Hybrid Mode!
     * Takes visible screen blocks currently showing literal fast translation and upgrades them into
     * idiomatic, natural translations using:
     * 1. User's configured AI provider (OpenRouter / Gemini / OpenAI / Custom) if API key or proxy is configured
     * 2. Keyless Natural AI (`KeylessAiTranslator`) automatically when no API key is configured!
     *
     * Returns a map of `normalizedTextHash -> refinedNaturalTranslation` and populates `refinedBlockCache`.
     */
    suspend fun refineOverlayBlocksWithAi(
        blocks: List<OcrBlock>,
        sourceLanguage: SourceLanguage,
        targetLanguage: TargetLanguage,
        style: TranslationStyle,
        gamingModeEnabled: Boolean,
        config: AiConfig,
        apiKey: String,
        glossaryEntries: List<GlossaryEntry> = emptyList()
    ): Map<String, String> {
        if (blocks.isEmpty() || config.demoModeEnabled) return emptyMap()
        // Stacks of separate short UI items are translated line by line by the fast engine; an AI rewrite of the
        // flattened text would merge them into one sentence, so they are left alone here.
        val capped = blocks.filter { FastFreeTranslator.splitSeparateItemLines(it.text) == null }.take(14)
        if (capped.isEmpty()) return emptyMap()
        val resultMap = LinkedHashMap<String, String>()
        val uncached = mutableListOf<OcrBlock>()

        synchronized(cacheLock) {
            for (b in capped) {
                val hash = OcrPostProcessor.computeNormalizedHash(b.text)
                val cached = refinedBlockCache[buildRefinedCacheKey(b.text, targetLanguage, style)]
                if (cached != null) {
                    resultMap[hash] = cached
                } else {
                    uncached.add(b)
                }
            }
        }

        if (uncached.isEmpty()) return resultMap

        val hasDirectKey = apiKey.isNotBlank() || config.useBackendProxy
        val refinedList: List<String?> = if (hasDirectKey) {
            val combinedTagged = if (uncached.size == 1) {
                FastFreeTranslator.joinWrappedLines(uncached.first().text)
            } else {
                uncached.mapIndexed { idx, b -> "[#$idx] ${FastFreeTranslator.joinWrappedLines(b.text)}" }.joinToString("\n")
            }
            val outcome = runCatching {
                translate(
                    rawRequest = TranslationRequest(
                        text = combinedTagged,
                        sourceLanguageHint = sourceLanguage,
                        targetLanguage = targetLanguage,
                        style = style,
                        gamingModeEnabled = gamingModeEnabled,
                        requestAlternatives = false
                    ),
                    config = config,
                    apiKey = apiKey,
                    glossaryEntries = glossaryEntries,
                    saveToContext = false,
                    mcpEnabled = false,
                    fastFreeEngineEnabled = false
                )
            }.getOrNull()

            if (outcome is TranslationOutcome.Success) {
                if (uncached.size == 1) {
                    listOf(outcome.result.translatedText.trim())
                } else {
                    KeylessAiTranslator.parseTaggedOutput(outcome.result.translatedText, uncached.size)
                }
            } else {
                // If user's API temporarily fails/rate-limits, seamlessly fall back to Keyless Natural AI!
                keylessAiTranslator.translateBatch(uncached.map { it.text }, targetLanguage, style)
            }
        } else {
            keylessAiTranslator.translateBatch(uncached.map { it.text }, targetLanguage, style)
        }

        synchronized(cacheLock) {
            uncached.forEachIndexed { idx, block ->
                val rawRefined = refinedList.getOrNull(idx)?.trim() ?: return@forEachIndexed
                // Never let an anonymous free LLM overwrite our verified exact Thai UI/slang lexicon!
                if (!hasDirectKey && targetLanguage == TargetLanguage.THAI &&
                    FastFreeTranslator.exactThaiSlangLookup(block.text) != null
                ) {
                    return@forEachIndexed
                }
                val polished = FastFreeTranslator.polishThaiNaturalness(rawRefined, emptyList(), targetLanguage)
                if (isSafeAiRefinement(block.text, polished, targetLanguage)) {
                    val hash = OcrPostProcessor.computeNormalizedHash(block.text)
                    refinedBlockCache[buildRefinedCacheKey(block.text, targetLanguage, style)] = polished
                    resultMap[hash] = polished
                }
            }
        }
        return resultMap
    }

    /**
     * Stage-2 Natural AI Refinement for a single spoken subtitle line (Subtitle Bar Mode).
     * Returns the upgraded natural translation (or null if unchanged/unavailable).
     */
    suspend fun refineSingleTextWithAi(
        originalText: String,
        sourceLanguage: SourceLanguage,
        targetLanguage: TargetLanguage,
        style: TranslationStyle,
        gamingModeEnabled: Boolean,
        config: AiConfig,
        apiKey: String,
        glossaryEntries: List<GlossaryEntry> = emptyList()
    ): String? {
        val clean = originalText.trim()
        if (clean.length < 2 || config.demoModeEnabled) return null
        val rKey = buildRefinedCacheKey(clean, targetLanguage, style)
        synchronized(cacheLock) {
            refinedBlockCache[rKey]?.let { return it }
        }
        val singleBlock = OcrBlock(
            text = clean,
            boundingBox = com.aiscreentranslator.domain.model.BoundingBoxRect(0, 0, 100, 30),
            confidence = 1f,
            scriptHint = sourceLanguage
        )
        val map = refineOverlayBlocksWithAi(
            blocks = listOf(singleBlock),
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
            style = style,
            gamingModeEnabled = gamingModeEnabled,
            config = config,
            apiKey = apiKey,
            glossaryEntries = glossaryEntries
        )
        return map[OcrPostProcessor.computeNormalizedHash(clean)]
    }

    fun getRefinedHashes(
        texts: Collection<String>,
        targetLanguage: TargetLanguage,
        style: TranslationStyle
    ): Set<String> = synchronized(cacheLock) {
        val out = HashSet<String>()
        for (t in texts) {
            if (refinedBlockCache.containsKey(buildRefinedCacheKey(t, targetLanguage, style))) {
                out.add(OcrPostProcessor.computeNormalizedHash(t))
            }
        }
        out
    }

    private fun toOverlayBlock(id: Int, source: OcrBlock, translatedText: String): TranslatedOverlayBlock =
        TranslatedOverlayBlock(
            id = id,
            originalText = source.text,
            translatedText = translatedText,
            boundingBox = source.boundingBox,
            confidence = source.confidence,
            sampledBgColor = source.sampledBgColor,
            sampledTextColor = source.sampledTextColor,
            isUniformBg = source.isUniformBg
        )

    suspend fun testConnection(
        config: AiConfig,
        apiKey: String,
        targetLanguage: TargetLanguage = TargetLanguage.THAI
    ): TranslationOutcome {
        if (!config.demoModeEnabled && apiKey.isBlank() && !config.useBackendProxy) {
            return TranslationOutcome.Failure(TranslationError.ApiKeyMissing)
        }
        return selectProvider(config, apiKey).testConnection(config, apiKey, targetLanguage)
    }

    fun clearCache() {
        synchronized(cacheLock) {
            lruCache.clear()
            blockCache.clear()
            refinedBlockCache.clear()
        }
    }

    private fun selectProvider(config: AiConfig, apiKey: String = ""): AiTranslationProvider {
        if (config.demoModeEnabled) return demoProvider
        val endpointLower = config.endpoint.trim().lowercase()
        val keyTrim = apiKey.trim()
        if (keyTrim.startsWith("sk-or-") ||
            endpointLower.contains("openrouter.ai") ||
            endpointLower.contains("api.openai.com") ||
            endpointLower.contains("deepseek.com") ||
            endpointLower.contains("/chat/completions")
        ) {
            return openAiProvider
        }
        return when (config.providerType) {
            AiProviderType.OPENROUTER -> openAiProvider
            AiProviderType.GEMINI -> geminiProvider
            AiProviderType.OPENAI_COMPATIBLE -> openAiProvider
            AiProviderType.CUSTOM_ENDPOINT -> customProvider
        }
    }

    private fun splitTaggedTranslation(
        blocks: List<OcrBlock>,
        translatedCombined: String
    ): List<TranslatedOverlayBlock> {
        val byIndex = KeylessAiTranslator.parseTaggedSegments(translatedCombined)

        // Positional fallback ONLY when the model returned no tags at all AND exactly one line per block.
        // (Once any tag exists, a missing tag must stay missing: filling it from "the idx-th line" would put block N+1's
        // translation on block N.)
        val positional: List<String>? = if (byIndex.isEmpty()) {
            val lines = translatedCombined.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size == blocks.size) lines else null
        } else {
            null
        }

        return blocks.mapIndexedNotNull { idx, block ->
            val translated = byIndex[idx] ?: positional?.getOrNull(idx)
            if (translated.isNullOrBlank()) null
            else TranslatedOverlayBlock(
                id = idx,
                originalText = block.text,
                translatedText = translated,
                boundingBox = block.boundingBox,
                confidence = block.confidence,
                sampledBgColor = block.sampledBgColor,
                sampledTextColor = block.sampledTextColor,
                isUniformBg = block.isUniformBg
            )
        }
    }

    private fun buildBlockCacheKey(text: String, target: TargetLanguage, modeTag: String): String =
        "$modeTag|${target.code}|${OcrPostProcessor.computeNormalizedHash(text)}"

    private fun buildRefinedCacheKey(text: String, target: TargetLanguage, style: TranslationStyle): String =
        "ai|${target.code}|${style.id}|${OcrPostProcessor.computeNormalizedHash(text)}"

    private fun buildCacheKey(request: TranslationRequest, config: AiConfig, mcpEnabled: Boolean, directMcp: Boolean): String {
        val textHash = OcrPostProcessor.computeNormalizedHash(request.text)
        val contextSig = request.contextTurns.lastOrNull()?.originalText?.hashCode() ?: 0
        return "${config.providerType.id}|${config.modelName}|${config.demoModeEnabled}|${request.targetLanguage.code}|${request.style.id}|${request.gamingModeEnabled}|$mcpEnabled|$directMcp|$textHash|$contextSig"
    }

    companion object {
        /**
         * Strict Target-Language Quality Gate!
         * Rejects:
         * - Untranslated / garbled foreign-script passthroughs (e.g. "工业龍精巴", "丝9999", "D2224Isnat5clsia5")
         * - WRONG-LANGUAGE outputs (e.g. AI replying "Settings" in English when Target Language is THAI!)
         */
        fun isAcceptableOverlayTranslation(
            originalText: String,
            translatedText: String,
            targetLanguage: TargetLanguage
        ): Boolean {
            val orig = originalText.trim()
            val trans = translatedText.trim()
            if (trans.isEmpty()) return false

            val thaiCount = trans.count { it.code in 0x0E00..0x0E7F }
            val cjkCount = trans.count { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF }
            val kanaCount = trans.count { it.code in 0x3040..0x30FF }
            val hangulCount = trans.count { it.code in 0xAC00..0xD7AF }
            val latinCount = trans.count { it in 'A'..'Z' || it in 'a'..'z' }
            val normOrig = orig.lowercase().replace(Regex("\\s+"), "")
            val normTrans = trans.lowercase().replace(Regex("\\s+"), "")

            return when (targetLanguage) {
                TargetLanguage.THAI -> {
                    // Reject untranslated Chinese/Japanese/Korean characters
                    if (cjkCount >= 1 && thaiCount == 0) return false
                    if (cjkCount >= 2 && thaiCount < 2) return false
                    if ((kanaCount >= 2 || hangulCount >= 2) && thaiCount == 0) return false
                    // Reject wrong-language English output when Target is THAI! (e.g. "设置" -> "Settings", "Settings" -> "Settings")
                    if (thaiCount == 0 && latinCount >= 3) return false
                    if (normOrig == normTrans && thaiCount == 0) return false
                    // Reject garbled half-Thai + raw ALL-CAPS OCR typo leftovers like "โวกลันVQUER"!
                    val gluedCaps = Regex("[\\u0E00-\\u0E7F][A-Z]{4,}|[A-Z]{4,}[\\u0E00-\\u0E7F]").findAll(trans)
                    if (gluedCaps.any { m ->
                            val caps = Regex("[A-Z]{4,}").find(m.value)?.value.orEmpty()
                            !FastFreeTranslator.isPreservedAcronym(caps)
                        }
                    ) return false
                    true
                }

                TargetLanguage.ENGLISH -> {
                    if (latinCount == 0 && (cjkCount >= 1 || thaiCount >= 2 || kanaCount >= 1 || hangulCount >= 1)) return false
                    if (normOrig == normTrans && (cjkCount >= 1 || thaiCount >= 2 || kanaCount >= 1 || hangulCount >= 1)) return false
                    true
                }

                TargetLanguage.CHINESE_SIMPLIFIED,
                TargetLanguage.CHINESE_TRADITIONAL -> {
                    if (cjkCount == 0 && (latinCount >= 3 || thaiCount >= 2 || hangulCount >= 2)) return false
                    true
                }

                TargetLanguage.JAPANESE -> {
                    if (kanaCount == 0 && cjkCount == 0 && (latinCount >= 3 || thaiCount >= 2 || hangulCount >= 2)) return false
                    true
                }

                TargetLanguage.KOREAN -> {
                    if (hangulCount == 0 && (latinCount >= 3 || thaiCount >= 2 || cjkCount >= 2)) return false
                    true
                }

                else -> {
                    // Other Latin/Cyrillic targets: reject raw unchanged CJK/Thai passthrough
                    if (normOrig == normTrans && (cjkCount >= 1 || thaiCount >= 2 || kanaCount >= 1 || hangulCount >= 1)) return false
                    true
                }
            }
        }

        /** Thai digits (๐-๙) and full-width digits (０-９) -> ASCII, so number preservation can be compared. */
        internal fun normalizeDigits(text: String): String {
            if (text.none { it in '\u0E50'..'\u0E59' || it in '\uFF10'..'\uFF19' }) return text
            val sb = StringBuilder(text.length)
            for (c in text) {
                sb.append(
                    when (c) {
                        in '\u0E50'..'\u0E59' -> '0' + (c - '\u0E50')
                        in '\uFF10'..'\uFF19' -> '0' + (c - '\uFF10')
                        else -> c
                    }
                )
            }
            return sb.toString()
        }

        /**
         * Anti-nonsense / anti-hallucination guard for Stage-2 AI refinement and AI rescue!
         * Blocks LLM tag leakage (`[#1]`), meta-commentary ("แปลว่า:", "Translation:"),
         * multi-line explanations, and runaway length explosions.
         */
        fun isSafeAiRefinement(
            originalText: String,
            candidate: String,
            targetLanguage: TargetLanguage
        ): Boolean {
            if (!isAcceptableOverlayTranslation(originalText, candidate, targetLanguage)) return false
            val orig = originalText.trim()
            val out = candidate.trim()
            val lower = out.lowercase()

            // Reject tag leakage, markdown fences, or LLM meta-commentary
            if (out.contains("[#") || out.contains("```") || out.contains("<think>")) return false
            if (lower.startsWith("translation:") || lower.startsWith("here is") ||
                lower.startsWith("note:") || lower.startsWith("หมายเหตุ") ||
                lower.startsWith("คำแปล:") || lower.startsWith("แปลว่า")
            ) {
                return false
            }

            // Reject single-line source suddenly exploding into multi-paragraph explanation
            val origLines = orig.lines().count { it.isNotBlank() }.coerceAtLeast(1)
            val outLines = out.lines().count { it.isNotBlank() }.coerceAtLeast(1)
            if (origLines == 1 && outLines > 2) return false

            // Sane length ceiling: Chinese/Japanese can expand ~3.5x into Thai chars; Latin ~2.5x
            val origCjk = orig.count { it.code in 0x4E00..0x9FFF || it.code in 0x3040..0x30FF }
            val maxAllowedLen = if (origCjk >= 2) {
                (orig.length * 6 + 24).coerceAtLeast(36)
            } else {
                (orig.length * 3 + 22).coerceAtLeast(32)
            }
            if (out.length > maxAllowedLen) return false

            // Too SHORT for the source = the model dropped part of the sentence.
            if (origCjk >= 8 && out.length < origCjk * 0.8) return false
            if (origCjk < 2 && orig.length >= 24 && out.length < orig.length * 0.30) return false

            // Promo / markdown / refusal junk that anonymous free LLM endpoints like to append or answer with
            if (lower.contains("pollinations") || lower.contains("as an ai") || lower.contains("i cannot") ||
                lower.contains("i can't") || out.contains("**") || out.contains("##") || out.contains("ไม่สามารถแปล")
            ) return false
            val sourceHasUrl = orig.contains("http", ignoreCase = true) || orig.contains("www.", ignoreCase = true)
            if (!sourceHasUrl && (lower.contains("http") || lower.contains("www."))) return false

            // Every number in the source must survive (a dropped / changed number is a wrong translation)
            val outDigits = normalizeDigits(out).replace(Regex("(?<=\\d)[,\\s](?=\\d{3}\\b)"), "")
            val origDigits = Regex("\\d+(?:[.,]\\d+)*").findAll(normalizeDigits(orig)).map { it.value }.toList()
            for (num in origDigits) {
                val plain = num.replace(",", "")
                if (!outDigits.contains(plain) && !outDigits.contains(num)) return false
            }

            // Thai output must not smuggle in long Latin words that are not in the source (invented names / English leftovers)
            if (targetLanguage == TargetLanguage.THAI) {
                val srcLower = orig.lowercase()
                val invented = Regex("[A-Za-z]{5,}").findAll(out).any { m ->
                    val w = m.value
                    !srcLower.contains(w.lowercase()) && !FastFreeTranslator.isPreservedAcronym(w)
                }
                if (invented) return false
            }
            return true
        }
    }
}
