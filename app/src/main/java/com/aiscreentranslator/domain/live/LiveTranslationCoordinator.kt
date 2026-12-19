package com.aiscreentranslator.domain.live

import com.aiscreentranslator.domain.capture.FrameChangeDetector
import com.aiscreentranslator.domain.model.LiveSubtitleItem
import com.aiscreentranslator.domain.model.OcrResult
import com.aiscreentranslator.domain.model.PerformanceMode
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.model.TranslationResult
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.domain.ocr.OcrPostProcessor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates the Continuous Live Translation pipeline with configurable TargetLanguage,
 * visual diff gating, text hash deduplication, LRU cache, debounce, rate limiting, and stale-job cancellation.
 */
class LiveTranslationCoordinator(
    private val scope: CoroutineScope,
    private val translateAction: suspend (TranslationRequest) -> TranslationOutcome,
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val refineAction: (suspend (originalText: String, detectedLanguage: SourceLanguage) -> String?)? = null
) {
    private val frameChangeDetector = FrameChangeDetector()
    private val cacheLock = Any()
    private val translationCache = object : LinkedHashMap<String, TranslationResult>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TranslationResult>?): Boolean =
            size > 120
    }

    private val requestTimestamps = ArrayDeque<Long>()
    private val itemIdGenerator = AtomicLong(1L)

    private var lastProcessedText: String = ""
    private var lastProcessedHash: String = ""
    private var lastTargetLang: TargetLanguage = TargetLanguage.THAI
    private var activeTranslationJob: Job? = null
    private var activeRefineJob: Job? = null

    private val _subtitles = MutableStateFlow<List<LiveSubtitleItem>>(emptyList())
    val subtitles: StateFlow<List<LiveSubtitleItem>> = _subtitles.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _isTranslating = MutableStateFlow(false)
    val isTranslating: StateFlow<Boolean> = _isTranslating.asStateFlow()

    private val _lastError = MutableStateFlow<TranslationError?>(null)
    val lastError: StateFlow<TranslationError?> = _lastError.asStateFlow()

    private val _stats = MutableStateFlow(LivePipelineStats())
    val stats: StateFlow<LivePipelineStats> = _stats.asStateFlow()

    data class LivePipelineStats(
        val framesEvaluated: Int = 0,
        val framesSkippedUnchanged: Int = 0,
        val ocrDedupSkipped: Int = 0,
        val cacheHits: Int = 0,
        val apiCallsMade: Int = 0,
        val rateLimitedSkips: Int = 0
    )

    fun setPaused(paused: Boolean) {
        _isPaused.value = paused
        if (paused) {
            activeTranslationJob?.cancel()
            activeRefineJob?.cancel()
            _isTranslating.value = false
        }
    }

    fun clearSubtitles() {
        _subtitles.value = emptyList()
        lastProcessedText = ""
        lastProcessedHash = ""
        _lastError.value = null
    }

    fun clearCache() {
        synchronized(cacheLock) {
            translationCache.clear()
        }
    }

    fun reset() {
        activeTranslationJob?.cancel()
        activeRefineJob?.cancel()
        frameChangeDetector.reset()
        lastProcessedText = ""
        lastProcessedHash = ""
        _isTranslating.value = false
        _lastError.value = null
    }

    fun shouldRunOcrForFrame(
        signature: FrameChangeDetector.FrameSignature,
        performanceMode: PerformanceMode
    ): Boolean {
        if (_isPaused.value) return false
        _stats.value = _stats.value.copy(framesEvaluated = _stats.value.framesEvaluated + 1)

        if (signature.isLikelyProtectedOrBlank) {
            return false
        }

        val changed = frameChangeDetector.hasSignificantChange(signature, performanceMode.visualDiffThreshold)
        if (!changed) {
            _stats.value = _stats.value.copy(framesSkippedUnchanged = _stats.value.framesSkippedUnchanged + 1)
        }
        return changed
    }

    fun onOcrResult(
        ocrResult: OcrResult,
        sourceLanguage: SourceLanguage,
        style: TranslationStyle,
        performanceMode: PerformanceMode,
        gamingModeEnabled: Boolean,
        targetLanguage: TargetLanguage = TargetLanguage.THAI
    ) {
        if (_isPaused.value || ocrResult.isEmpty) return

        val text = ocrResult.fullOrderedText.trim()
        val hash = ocrResult.textHash.ifEmpty { OcrPostProcessor.computeNormalizedHash(text) }

        val sameTarget = (targetLanguage == lastTargetLang)
        if (sameTarget && (hash == lastProcessedHash ||
            (lastProcessedText.isNotEmpty() && OcrPostProcessor.computeTextSimilarity(lastProcessedText, text) >= 0.92f))
        ) {
            _stats.value = _stats.value.copy(ocrDedupSkipped = _stats.value.ocrDedupSkipped + 1)
            return
        }

        val cacheKey = buildCacheKey(hash, targetLanguage, style, gamingModeEnabled)
        val cached = synchronized(cacheLock) { translationCache[cacheKey] }
        if (cached != null) {
            lastProcessedHash = hash
            lastProcessedText = text
            lastTargetLang = targetLanguage
            _stats.value = _stats.value.copy(cacheHits = _stats.value.cacheHits + 1)
            appendSubtitle(cached, ocrResult.hasLowConfidenceSegments)
            return
        }

        activeTranslationJob?.cancel()
        activeTranslationJob = scope.launch {
            if (performanceMode.debounceMs > 0L) {
                delay(performanceMode.debounceMs)
            }
            if (_isPaused.value) return@launch

            if (!tryAcquireRateLimitSlot(performanceMode.maxRequestsPerMinute)) {
                _stats.value = _stats.value.copy(rateLimitedSkips = _stats.value.rateLimitedSkips + 1)
                return@launch
            }

            _isTranslating.value = true
            _stats.value = _stats.value.copy(apiCallsMade = _stats.value.apiCallsMade + 1)

            val request = TranslationRequest(
                text = text,
                sourceLanguageHint = if (sourceLanguage == SourceLanguage.AUTO) ocrResult.detectedLanguage else sourceLanguage,
                targetLanguage = targetLanguage,
                style = style,
                gamingModeEnabled = gamingModeEnabled,
                ocrHasLowConfidence = ocrResult.hasLowConfidenceSegments,
                requestAlternatives = false
            )

            when (val outcome = translateAction(request)) {
                is TranslationOutcome.Success -> {
                    lastProcessedHash = hash
                    lastProcessedText = text
                    lastTargetLang = targetLanguage
                    _lastError.value = null
                    synchronized(cacheLock) {
                        translationCache[cacheKey] = outcome.result
                    }
                    val itemId = appendSubtitle(outcome.result, ocrResult.hasLowConfidenceSegments)
                    // Stage-2: seamlessly upgrade fast-engine subtitle with natural AI in-place!
                    val isFastProvider = outcome.result.providerName.contains("Fast", ignoreCase = true)
                    if (itemId != null && isFastProvider && refineAction != null && !outcome.result.isDemoResult) {
                        scheduleSubtitleRefinement(itemId, cacheKey, outcome.result)
                    }
                }
                is TranslationOutcome.Failure -> {
                    _lastError.value = outcome.error
                }
            }
            _isTranslating.value = false
        }
    }

    private fun scheduleSubtitleRefinement(itemId: Long, cacheKey: String, baseResult: TranslationResult) {
        val refiner = refineAction ?: return
        activeRefineJob?.cancel()
        activeRefineJob = scope.launch {
            val refined = runCatching {
                refiner(baseResult.originalText, baseResult.detectedLanguage)
            }.getOrNull()?.trim()
            if (refined.isNullOrBlank() || refined == baseResult.translatedText || _isPaused.value) return@launch

            val upgraded = baseResult.copy(translatedText = refined, providerName = "AI Natural")
            synchronized(cacheLock) {
                translationCache[cacheKey] = upgraded
            }
            val list = _subtitles.value
            val idx = list.indexOfFirst { it.id == itemId }
            if (idx >= 0) {
                val mutable = list.toMutableList()
                mutable[idx] = mutable[idx].copy(translatedText = refined)
                _subtitles.value = mutable
            }
        }
    }

    private fun tryAcquireRateLimitSlot(maxRequestsPerMinute: Int): Boolean {
        val now = timeProvider()
        val windowStart = now - 60_000L
        while (requestTimestamps.isNotEmpty() && requestTimestamps.first() < windowStart) {
            requestTimestamps.removeFirst()
        }
        if (requestTimestamps.size >= maxRequestsPerMinute) {
            return false
        }
        requestTimestamps.addLast(now)
        return true
    }

    private fun appendSubtitle(result: TranslationResult, isLowConfidence: Boolean): Long? {
        val current = _subtitles.value
        val now = timeProvider()
        val normNew = result.translatedText.trim().replace(Regex("\\s+"), " ")
        // Suppress oscillating duplicate subtitles (e.g. A -> B -> A within 5 seconds)
        val recentMatch = current.takeLast(3).lastOrNull { item ->
            item.translatedText.trim().replace(Regex("\\s+"), " ") == normNew ||
                (now - item.timestampMs <= 5_000L &&
                    OcrPostProcessor.computeTextSimilarity(item.originalText, result.originalText) >= 0.85f)
        }
        if (recentMatch != null) return recentMatch.id

        val newId = itemIdGenerator.getAndIncrement()
        val newItem = LiveSubtitleItem(
            id = newId,
            originalText = result.originalText,
            translatedText = result.translatedText,
            detectedLanguage = result.detectedLanguage,
            targetLanguage = result.targetLanguage,
            timestampMs = now,
            isLowConfidence = isLowConfidence,
            isDemo = result.isDemoResult
        )
        _subtitles.value = (current + newItem).takeLast(12)
        return newId
    }

    private fun buildCacheKey(hash: String, target: TargetLanguage, style: TranslationStyle, gamingMode: Boolean): String =
        "$hash|${target.code}|${style.id}|$gamingMode"
}
