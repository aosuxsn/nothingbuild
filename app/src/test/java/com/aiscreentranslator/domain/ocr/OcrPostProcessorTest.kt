package com.aiscreentranslator.domain.ocr

import com.aiscreentranslator.domain.model.BoundingBoxRect
import com.aiscreentranslator.domain.model.OcrBlock
import com.aiscreentranslator.domain.model.SourceLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests covering Part 12 OCR requirements:
 * English, Chinese Simplified, Chinese Traditional, Mixed Languages, Small Text,
 * Multi-line spatial ordering, Duplicate suppression, Low Confidence/Low Contrast, and No Hallucination.
 */
class OcrPostProcessorTest {

    @Test
    fun englishText_isDetectedAndOrdered() {
        val blocks = listOf(
            OcrBlock("Second line here", BoundingBoxRect(20, 120, 400, 160), 0.94f, SourceLanguage.ENGLISH),
            OcrBlock("First line here", BoundingBoxRect(20, 40, 400, 80), 0.96f, SourceLanguage.ENGLISH)
        )
        val result = OcrPostProcessor.processBlocks(blocks)
        assertEquals(SourceLanguage.ENGLISH, result.detectedLanguage)
        assertFalse(result.isMixedLanguage)
        assertEquals("First line here\nSecond line here", result.fullOrderedText)
        assertFalse(result.hasLowConfidenceSegments)
    }

    @Test
    fun chineseSimplified_isDetectedAccurately() {
        val blocks = listOf(
            OcrBlock("欢迎来到冒险世界，准备好战斗了吗？", BoundingBoxRect(10, 10, 500, 60), 0.91f, SourceLanguage.AUTO)
        )
        val result = OcrPostProcessor.processBlocks(blocks)
        assertEquals(SourceLanguage.CHINESE_SIMPLIFIED, result.detectedLanguage)
        assertFalse(result.isMixedLanguage)
    }

    @Test
    fun chineseTraditional_isDetectedAccurately() {
        val blocks = listOf(
            OcrBlock("歡迎來到這個冒險世界，請選擇你的裝備與技能！", BoundingBoxRect(10, 10, 520, 60), 0.92f, SourceLanguage.AUTO)
        )
        val result = OcrPostProcessor.processBlocks(blocks)
        assertEquals(SourceLanguage.CHINESE_TRADITIONAL, result.detectedLanguage)
        assertFalse(result.isMixedLanguage)
    }

    @Test
    fun mixedLanguages_englishAndChinese_preservesBothAndFlagsMixed() {
        val blocks = listOf(
            OcrBlock("Boss 暴击率 +25% Critical Strike", BoundingBoxRect(10, 10, 600, 55), 0.89f, SourceLanguage.AUTO)
        )
        val result = OcrPostProcessor.processBlocks(blocks)
        assertTrue(result.isMixedLanguage)
        assertTrue(result.fullOrderedText.contains("Boss"))
        assertTrue(result.fullOrderedText.contains("暴击率"))
    }

    @Test
    fun multiLineAndSmallTextGrid_sortsTopToBottomThenLeftToRight() {
        val blocks = listOf(
            OcrBlock("HP 1200", BoundingBoxRect(300, 52, 420, 72), 0.88f, SourceLanguage.ENGLISH),
            OcrBlock("Lv.45", BoundingBoxRect(20, 50, 110, 70), 0.90f, SourceLanguage.ENGLISH),
            OcrBlock("Item: Dragon Blade", BoundingBoxRect(20, 10, 260, 32), 0.92f, SourceLanguage.ENGLISH),
            OcrBlock("Deals 180% fire damage.", BoundingBoxRect(20, 110, 380, 130), 0.87f, SourceLanguage.ENGLISH)
        )
        val result = OcrPostProcessor.processBlocks(blocks)
        assertEquals(
            "Item: Dragon Blade\nLv.45\nHP 1200\nDeals 180% fire damage.",
            result.fullOrderedText
        )
    }

    @Test
    fun duplicateOverlappingBoxes_fromDualRecognizerPass_areSuppressed() {
        val latinPass = OcrBlock("Attack Power +50", BoundingBoxRect(100, 200, 360, 240), 0.95f, SourceLanguage.ENGLISH)
        val chinesePassDup = OcrBlock("Attack Power +50", BoundingBoxRect(102, 198, 358, 242), 0.82f, SourceLanguage.CHINESE_SIMPLIFIED)
        val result = OcrPostProcessor.processBlocks(listOf(latinPass, chinesePassDup), suppressDuplicates = true)
        assertEquals(1, result.blocks.size)
        assertEquals("Attack Power +50", result.fullOrderedText)
    }

    @Test
    fun lowContrastAndLowConfidence_flagsWarningAndNeverHallucinates() {
        val lowConfBlock = OcrBlock("faint text", BoundingBoxRect(10, 10, 120, 30), 0.32f, SourceLanguage.ENGLISH)
        val garbageNoise = OcrBlock("...", BoundingBoxRect(10, 40, 50, 50), 0.15f, SourceLanguage.ENGLISH)
        val result = OcrPostProcessor.processBlocks(listOf(lowConfBlock, garbageNoise), minConfidence = 0.45f)

        assertTrue(result.hasLowConfidenceSegments)
        assertNotNull(result.lowConfidenceWarning)
        assertEquals("faint text", result.fullOrderedText)
    }

    @Test
    fun completelyUnreadableInput_returnsEmptyWithoutFabricatingText() {
        val unreadable = listOf(
            OcrBlock("~~~", BoundingBoxRect(0, 0, 20, 10), 0.10f, SourceLanguage.AUTO),
            OcrBlock("   ", BoundingBoxRect(0, 20, 20, 30), 0.05f, SourceLanguage.AUTO)
        )
        val result = OcrPostProcessor.processBlocks(unreadable)
        assertTrue(result.isEmpty)
        assertEquals("", result.fullOrderedText)
    }

    @Test
    fun textHashAndSimilarity_detectsIdenticalVsChangedText() {
        val h1 = OcrPostProcessor.computeNormalizedHash("Why did you leave?")
        val h2 = OcrPostProcessor.computeNormalizedHash("why did you leave!")
        val h3 = OcrPostProcessor.computeNormalizedHash("I had no choice.")
        assertEquals(h1, h2)
        assertNotEquals(h1, h3)
        assertTrue(OcrPostProcessor.computeTextSimilarity("Why did you leave?", "Why did you leave") > 0.95f)
        assertTrue(OcrPostProcessor.computeTextSimilarity("Why did you leave?", "I had no choice.") < 0.30f)
    }

    @Test
    fun garbledGibberishFilter_rejectsNoiseAndPreservesRealAnimeDialogue() {
        assertTrue(OcrPostProcessor.isGarbledGibberish("LIVE (4 Fast (JGə5) • GAMING WnõAnsiɔ"))
        assertTrue(OcrPostProcessor.isGarbledGibberish("àhoUšun X"))
        assertTrue(OcrPostProcessor.isGarbledGibberish("WnčDNSTO"))
        assertTrue(OcrPostProcessor.isGarbledGibberish("04:53"))
        // Real Bilibili anime screenshot noise cases reported in v1.4.0
        assertTrue(OcrPostProcessor.isGarbledGibberish("5.J0á"))
        assertTrue(OcrPostProcessor.isGarbledGibberish("D2224Isnat5clsia5, S65 0og"))
        assertTrue(OcrPostProcessor.isGarbledGibberish("[islu"))
        assertTrue(OcrPostProcessor.isGarbledGibberish("の:"))
        assertTrue(OcrPostProcessor.isGarbledGibberish("girfré0ds"))

        // Real dialogue and gaming labels must ALWAYS pass!
        assertFalse(OcrPostProcessor.isGarbledGibberish("倒是有宗主早些年的气派"))
        assertFalse(OcrPostProcessor.isGarbledGibberish("就是有个黑粉【工业糖精】"))
        assertFalse(OcrPostProcessor.isGarbledGibberish("Why did you leave?"))
        assertFalse(OcrPostProcessor.isGarbledGibberish("Lv.45"))
        assertFalse(OcrPostProcessor.isGarbledGibberish("HP 1200"))
        assertFalse(OcrPostProcessor.isGarbledGibberish("Episodes"))
    }

    @Test
    fun perBlockLanguageDetection_isolatesChineseAndEnglishOnMixedScreen() {
        assertEquals("zh-CN", OcrPostProcessor.detectBlockLanguageCode("就是有个黑粉【工业糖精】", SourceLanguage.ENGLISH))
        assertEquals("zh-CN", OcrPostProcessor.detectBlockLanguageCode("粉丝+9999", SourceLanguage.ENGLISH))
        assertEquals("zh-TW", OcrPostProcessor.detectBlockLanguageCode("歡迎來到這個冒險世界", SourceLanguage.ENGLISH))
        assertEquals("en", OcrPostProcessor.detectBlockLanguageCode("Episodes", SourceLanguage.CHINESE_SIMPLIFIED))
        assertEquals("en", OcrPostProcessor.detectBlockLanguageCode("Sweet Romance Completed", SourceLanguage.AUTO))
    }
}
