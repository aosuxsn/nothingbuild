package com.aiscreentranslator.domain.translation

import com.aiscreentranslator.domain.model.GameContentCategory
import com.aiscreentranslator.domain.model.GlossaryEntry
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.domain.model.TranslationStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests covering Part 4, Part 7, and Part 12 Translation rules:
 * Context-dependent sentences, Clear Context, Slang/Idioms, Gaming Dialogue & Glossary, Long sentences, and all 5 Styles.
 */
class PromptBuilderAndContextTest {

    @Test
    fun contextMemory_preservesSequentialTurnsAndSupportsClear() {
        var clock = 1000L
        val memory = ContextMemoryManager(maxTurns = 4, timeProvider = { clock })

        memory.addTurn("Why did you leave?", "ทำไมเธอถึงจากไปล่ะ?", SourceLanguage.ENGLISH)
        clock += 2000L
        memory.addTurn("I had no choice.", "ฉันไม่มีทางเลือกจริง ๆ", SourceLanguage.ENGLISH)

        val turns = memory.getActiveContext()
        assertEquals(2, turns.size)
        assertEquals("Why did you leave?", turns[0].originalText)
        assertEquals("I had no choice.", turns[1].originalText)

        val nextRequest = TranslationRequest(
            text = "You could have told me.",
            contextTurns = turns,
            style = TranslationStyle.NATURAL
        )
        val userPrompt = PromptBuilder.buildUserPrompt(nextRequest)
        assertTrue(userPrompt.contains("Why did you leave?"))
        assertTrue(userPrompt.contains("I had no choice."))

        memory.clearContext()
        assertEquals(0, memory.getActiveContext().size)
        assertEquals(0, memory.turnCount.value)
    }

    @Test
    fun systemPrompt_enforcesNaturalTranslationRulesAndStyles() {
        TranslationStyle.entries.forEach { style ->
            val prompt = PromptBuilder.buildSystemPrompt(
                TranslationRequest(text = "No cap, that was wild.", style = style)
            )
            assertTrue(prompt.contains("CORE TRANSLATION QUALITY RULES"))
            assertTrue(prompt.contains(style.displayName))
            assertTrue(prompt.contains("STRICT VALID JSON OBJECT ONLY"))
        }
    }

    @Test
    fun gamingTranslator_classifiesContentAndInjectsGlossary() {
        assertEquals(
            GameContentCategory.QUEST,
            GamingGlossaryManager.classifyContent("Main Quest: Defeat the Shadow Dragon")
        )
        assertEquals(
            GameContentCategory.SKILL_DESCRIPTION,
            GamingGlossaryManager.classifyContent("Active Skill: Deals 240% AOE damage. Cooldown: 12s.")
        )
        assertEquals(
            GameContentCategory.ITEM_DESCRIPTION,
            GamingGlossaryManager.classifyContent("传说装备：暴击率 +15%")
        )

        val customGlossary = listOf(
            GlossaryEntry(sourceTerm = "Aetherblade", targetTerm = "ดาบอีเธอร์เบลด", gameTitle = "Chrono RPG")
        )
        val request = TranslationRequest(
            text = "Equip Aetherblade to boost Crit Rate by 20% and reduce Cooldown.",
            style = TranslationStyle.GAMING,
            gamingModeEnabled = true,
            gameContentCategory = GameContentCategory.ITEM_DESCRIPTION,
            glossaryEntries = customGlossary
        )
        val sysPrompt = PromptBuilder.buildSystemPrompt(request)
        val userPrompt = PromptBuilder.buildUserPrompt(request)

        assertTrue(sysPrompt.contains("SMART GAMING TRANSLATION RULES"))
        assertTrue(userPrompt.contains("Aetherblade => ดาบอีเธอร์เบลด"))
        assertTrue(userPrompt.contains("Crit Rate"))
        assertTrue(userPrompt.contains("Cooldown"))
    }

    @Test
    fun longSentenceAndChineseIdiom_preservedWithoutTruncationInPrompt() {
        val longChinese = "画蛇添足的做法只会让整个计划功亏一篑，我们必须保持冷静，等待最佳时机再行动。"
        val req = TranslationRequest(
            text = longChinese,
            sourceLanguageHint = SourceLanguage.CHINESE_SIMPLIFIED,
            style = TranslationStyle.NATURAL
        )
        val prompt = PromptBuilder.buildUserPrompt(req)
        assertTrue(prompt.contains(longChinese))
        assertFalse(prompt.contains("..."))
    }
}
