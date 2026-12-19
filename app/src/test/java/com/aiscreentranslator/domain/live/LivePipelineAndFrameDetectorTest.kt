package com.aiscreentranslator.domain.live

import com.aiscreentranslator.domain.capture.FrameChangeDetector
import com.aiscreentranslator.domain.model.OcrResult
import com.aiscreentranslator.domain.model.PerformanceMode
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationResult
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.domain.ocr.OcrPostProcessor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Unit tests for FrameChangeDetector (including FLAG_SECURE black screen detection)
 * and LiveTranslationCoordinator (visual diff gating, text hash dedup, LRU cache, debounce, rate limiting).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LivePipelineAndFrameDetectorTest {

    @Test
    fun frameChangeDetector_skipsIdenticalFramesAndFlagsProtectedBlackFrame() {
        val detector = FrameChangeDetector()
        val width = 48
        val height = 48

        val blackPixels = IntArray(width * height) { 0xFF000000.toInt() }
        val blackSig = detector.extractSignature(blackPixels, width, height)
        assertTrue(blackSig.isLikelyProtectedOrBlank)

        val frameA = IntArray(width * height) { 0xFF203040.toInt() }
        val sigA = detector.extractSignature(frameA, width, height)
        assertFalse(sigA.isLikelyProtectedOrBlank)
        assertTrue(detector.hasSignificantChange(sigA, 0.025f))

        // Same frame again should NOT trigger OCR
        assertFalse(detector.hasSignificantChange(sigA, 0.025f))

        // Noticeable change across screen SHOULD trigger OCR
        val frameB = IntArray(width * height) { idx -> if (idx < (width * height) / 2) 0xFFE0E0E0.toInt() else 0xFF203040.toInt() }
        val sigB = detector.extractSignature(frameB, width, height)
        assertTrue(detector.hasSignificantChange(sigB, 0.025f))
    }

    @Test
    fun liveCoordinator_deduplicatesSameTextAndUsesCacheWithoutDuplicateApiCalls() = runTest {
        val apiCalls = AtomicInteger(0)
        val coordinator = LiveTranslationCoordinator(
            scope = this,
            translateAction = { req ->
                val n = apiCalls.incrementAndGet()
                TranslationOutcome.Success(
                    TranslationResult(
                        originalText = req.text,
                        translatedText = "คำแปล #$n: ${req.text}",
                        detectedLanguage = SourceLanguage.ENGLISH,
                        style = req.style
                    )
                )
            }
        )

        fun makeOcr(text: String) = OcrResult(
            blocks = emptyList(),
            fullOrderedText = text,
            detectedLanguage = SourceLanguage.ENGLISH,
            averageConfidence = 0.95f,
            hasLowConfidenceSegments = false,
            textHash = OcrPostProcessor.computeNormalizedHash(text)
        )

        // First line triggers 1 API call after debounce
        coordinator.onOcrResult(makeOcr("Hello adventurer!"), SourceLanguage.AUTO, TranslationStyle.NATURAL, PerformanceMode.BALANCED, false)
        advanceUntilIdle()
        assertEquals(1, apiCalls.get())
        assertEquals(1, coordinator.subtitles.value.size)

        // Identical text again is skipped via hash dedup -> still 1 API call
        coordinator.onOcrResult(makeOcr("Hello adventurer!"), SourceLanguage.AUTO, TranslationStyle.NATURAL, PerformanceMode.BALANCED, false)
        advanceUntilIdle()
        assertEquals(1, apiCalls.get())
        assertEquals(1, coordinator.stats.value.ocrDedupSkipped)

        // New line triggers 2nd API call
        coordinator.onOcrResult(makeOcr("Watch out for the trap!"), SourceLanguage.AUTO, TranslationStyle.NATURAL, PerformanceMode.BALANCED, false)
        advanceUntilIdle()
        assertEquals(2, apiCalls.get())
        assertEquals(2, coordinator.subtitles.value.size)

        // Returning to previous line hits LRU cache -> still only 2 API calls!
        coordinator.onOcrResult(makeOcr("Hello adventurer!"), SourceLanguage.AUTO, TranslationStyle.NATURAL, PerformanceMode.BALANCED, false)
        advanceUntilIdle()
        assertEquals(2, apiCalls.get())
        assertEquals(1, coordinator.stats.value.cacheHits)
    }

    @Test
    fun liveCoordinator_cancelsStaleDebouncedFramesToSaveApiQuota() = runTest {
        val apiCalls = AtomicInteger(0)
        val coordinator = LiveTranslationCoordinator(
            scope = this,
            translateAction = { req ->
                apiCalls.incrementAndGet()
                TranslationOutcome.Success(
                    TranslationResult(req.text, "แปล: ${req.text}", detectedLanguage = SourceLanguage.ENGLISH)
                )
            }
        )

        fun makeOcr(text: String) = OcrResult(
            blocks = emptyList(),
            fullOrderedText = text,
            detectedLanguage = SourceLanguage.ENGLISH,
            averageConfidence = 0.9f,
            hasLowConfidenceSegments = false,
            textHash = OcrPostProcessor.computeNormalizedHash(text)
        )

        // Rapid scrolling: 3 frames arrive within 100ms (< 650ms Battery Saver debounce)
        coordinator.onOcrResult(makeOcr("Frame 1 scrolling"), SourceLanguage.AUTO, TranslationStyle.NATURAL, PerformanceMode.BATTERY_SAVER, false)
        advanceTimeBy(100)
        coordinator.onOcrResult(makeOcr("Frame 2 scrolling"), SourceLanguage.AUTO, TranslationStyle.NATURAL, PerformanceMode.BATTERY_SAVER, false)
        advanceTimeBy(100)
        coordinator.onOcrResult(makeOcr("Frame 3 settled text"), SourceLanguage.AUTO, TranslationStyle.NATURAL, PerformanceMode.BATTERY_SAVER, false)
        advanceUntilIdle()

        // Only the settled frame should call the AI API!
        assertEquals(1, apiCalls.get())
        assertEquals("แปล: Frame 3 settled text", coordinator.subtitles.value.last().translatedText)
    }
}
