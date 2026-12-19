package com.aiscreentranslator.data.ai

import com.aiscreentranslator.domain.model.TargetLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationQualityHelpersTest {

    @Test
    fun joinWrappedLines_joinsLikeAReader() {
        assertEquals(
            "The quick brown fox jumps over the lazy dog",
            FastFreeTranslator.joinWrappedLines("The quick brown\nfox jumps over\nthe lazy dog")
        )
        assertEquals("这个黑粉太离谱了", FastFreeTranslator.joinWrappedLines("这个黑粉太\n离谱了"))
        assertEquals("a translation engine", FastFreeTranslator.joinWrappedLines("a trans-\nlation engine"))
        assertEquals("Wait - What?", FastFreeTranslator.joinWrappedLines("Wait -\nWhat?"))
    }

    @Test
    fun splitSeparateItemLines_onlyForStacksOfShortUiItems() {
        assertEquals(listOf("Home", "Settings", "Profile"), FastFreeTranslator.splitSeparateItemLines("Home\nSettings\nProfile"))
        assertNull(FastFreeTranslator.splitSeparateItemLines("I went to the\nmarket and bought"))
        assertNull(FastFreeTranslator.splitSeparateItemLines("Hello,\nWorld"))
        assertNull(FastFreeTranslator.splitSeparateItemLines("设置\n帮助"))
        assertNull(FastFreeTranslator.splitSeparateItemLines("Home"))
    }

    @Test
    fun myMemory_warningsAndLowMatchesAreNeverShown() {
        assertFalse(FastFreeTranslator.isTrustedMyMemoryAnswer("hello", "MYMEMORY WARNING: YOU USED ALL AVAILABLE FREE TRANSLATIONS", 0.9, "200"))
        assertFalse(FastFreeTranslator.isTrustedMyMemoryAnswer("hello", "สวัสดี", 0.3, "200"))
        assertFalse(FastFreeTranslator.isTrustedMyMemoryAnswer("hello", "Hello", 0.9, "200"))
        assertTrue(FastFreeTranslator.isTrustedMyMemoryAnswer("hello", "สวัสดี", 0.85, "200"))
    }

    @Test
    fun polish_cleansEntitiesAndFullWidthPunctuation_butKeepsUnrelatedThaiUntouched() {
        assertEquals("It's & \"ok\"", FastFreeTranslator.cleanTranslatedOutput("It&#39;s &amp; &quot;ok&quot;", TargetLanguage.THAI))
        assertEquals("ไปกัน,เร็วเข้า!", FastFreeTranslator.cleanTranslatedOutput("ไปกัน，เร็วเข้า！", TargetLanguage.THAI))
        // slang rewrites only run when the source really contained a protected slang term
        assertEquals(
            "บัญชีสำรองของฉันถูกระงับ",
            FastFreeTranslator.polishThaiNaturalness("บัญชีสำรองของฉันถูกระงับ", emptyList(), TargetLanguage.THAI)
        )
        assertEquals(
            "ผงสีดำเป็นวัตถุระเบิด",
            FastFreeTranslator.polishThaiNaturalness("ผงสีดำเป็นวัตถุระเบิด", emptyList(), TargetLanguage.THAI)
        )
    }

    @Test
    fun aiRefinementGuard_keepsNumbers_rejectsPromoInventedWordsAndTruncation() {
        assertTrue(TranslationEngine.isSafeAiRefinement("Level 25 reached", "ถึงเลเวล 25 แล้ว", TargetLanguage.THAI))
        assertTrue(TranslationEngine.isSafeAiRefinement("Level 25 reached", "ถึงเลเวล ๒๕ แล้ว", TargetLanguage.THAI))
        assertFalse(TranslationEngine.isSafeAiRefinement("Level 25 reached", "ถึงเลเวลสูงสุดแล้ว", TargetLanguage.THAI))
        assertTrue(TranslationEngine.isSafeAiRefinement("You got 1,000 gold", "คุณได้ทอง 1,000 เหรียญ", TargetLanguage.THAI))
        assertFalse(TranslationEngine.isSafeAiRefinement("Hello friend", "สวัสดีเพื่อน Powered by Pollinations", TargetLanguage.THAI))
        assertFalse(TranslationEngine.isSafeAiRefinement("Hello friend", "**สวัสดีเพื่อน**", TargetLanguage.THAI))
        assertFalse(TranslationEngine.isSafeAiRefinement("这个太离谱了吧", "สิ่งนี้ Ridiculous มาก", TargetLanguage.THAI))
        assertTrue(TranslationEngine.isSafeAiRefinement("Open Settings menu", "เปิดเมนู Settings", TargetLanguage.THAI))
        assertFalse(TranslationEngine.isSafeAiRefinement("我今天去了商店买了很多东西然后回家了", "ไปร้าน", TargetLanguage.THAI))
    }

    @Test
    fun taggedOutput_neverShiftsTranslationsOntoTheWrongBlock() {
        // [#1] missing -> slot 1 stays empty instead of receiving block 2's text
        assertEquals(listOf("a", null, "c"), KeylessAiTranslator.parseTaggedOutput("[#0] a\n[#2] c", 3))
        // sloppy tag formats are still understood
        assertEquals(listOf("a", "b"), KeylessAiTranslator.parseTaggedOutput("[# 0]: a\n[#1] - b", 2))
        // untagged multi-line replies are never guessed
        assertEquals(listOf<String?>(null, null), KeylessAiTranslator.parseTaggedOutput("x\ny", 2))
        assertEquals(mapOf(0 to "line one line two", 1 to "b"), KeylessAiTranslator.parseTaggedSegments("[#0] line one\nline two\n[#1] b"))
    }
}
