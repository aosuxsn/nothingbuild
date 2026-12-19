package com.aiscreentranslator.domain.translation

import com.aiscreentranslator.domain.model.GameContentCategory
import com.aiscreentranslator.domain.model.GlossaryEntry

/**
 * Smart Gaming Translator domain classifier and glossary matcher.
 * Preserves game proper nouns, fantasy/RPG/MOBA terminology, and recurring terms.
 */
object GamingGlossaryManager {

    val defaultGamingGlossary: List<GlossaryEntry> = listOf(
        GlossaryEntry(sourceTerm = "HP", targetTerm = "HP (พลังชีวิต)", category = "Stat"),
        GlossaryEntry(sourceTerm = "MP", targetTerm = "MP (มานา)", category = "Stat"),
        GlossaryEntry(sourceTerm = "EXP", targetTerm = "EXP (ค่าประสบการณ์)", category = "Stat"),
        GlossaryEntry(sourceTerm = "DPS", targetTerm = "DPS (ดาเมจต่อวินาที)", category = "Combat"),
        GlossaryEntry(sourceTerm = "AOE", targetTerm = "AOE (โจมตีหมู่)", category = "Combat"),
        GlossaryEntry(sourceTerm = "Crit Rate", targetTerm = "อัตราคริติคอล (Crit Rate)", category = "Stat"),
        GlossaryEntry(sourceTerm = "Crit DMG", targetTerm = "ความแรงคริติคอล (Crit DMG)", category = "Stat"),
        GlossaryEntry(sourceTerm = "Cooldown", targetTerm = "คูลดาวน์ (CD)", category = "Skill"),
        GlossaryEntry(sourceTerm = "Buff", targetTerm = "บัฟ", category = "Combat"),
        GlossaryEntry(sourceTerm = "Debuff", targetTerm = "ดีบัฟ", category = "Combat"),
        GlossaryEntry(sourceTerm = "Aggro", targetTerm = "ดึงมอน (Aggro)", category = "Combat"),
        GlossaryEntry(sourceTerm = "Ultimate", targetTerm = "อัลติเมต (ท่าไม้ตาย)", category = "Skill"),
        GlossaryEntry(sourceTerm = "Passive", targetTerm = "สกิลติดตัว (Passive)", category = "Skill"),
        GlossaryEntry(sourceTerm = "Boss", targetTerm = "บอส", category = "Combat"),
        GlossaryEntry(sourceTerm = "Guild", targetTerm = "กิลด์", category = "System"),
        GlossaryEntry(sourceTerm = "Party", targetTerm = "ปาร์ตี้", category = "System"),
        GlossaryEntry(sourceTerm = "Quest", targetTerm = "เควสต์", category = "Quest"),
        GlossaryEntry(sourceTerm = "NPC", targetTerm = "NPC", category = "Character"),
        GlossaryEntry(sourceTerm = "Gacha", targetTerm = "กาชา", category = "System"),
        GlossaryEntry(sourceTerm = "暴击", targetTerm = "คริติคอล", category = "Stat"),
        GlossaryEntry(sourceTerm = "冷却时间", targetTerm = "คูลดาวน์", category = "Skill"),
        GlossaryEntry(sourceTerm = "副本", targetTerm = "ดันเจี้ยน", category = "Quest"),
        GlossaryEntry(sourceTerm = "任务", targetTerm = "เควสต์", category = "Quest"),
        GlossaryEntry(sourceTerm = "装备", targetTerm = "อุปกรณ์สวมใส่", category = "Item"),
        GlossaryEntry(sourceTerm = "技能", targetTerm = "สกิล", category = "Skill"),
        GlossaryEntry(sourceTerm = "生命值", targetTerm = "พลังชีวิต (HP)", category = "Stat"),
        GlossaryEntry(sourceTerm = "攻击力", targetTerm = "พลังโจมตี (ATK)", category = "Stat"),
        GlossaryEntry(sourceTerm = "防御力", targetTerm = "พลังป้องกัน (DEF)", category = "Stat")
    )

    /**
     * Classifies game screen text into Dialogue, Quest, Item, Skill, Character Info, Menu, or System Message.
     */
    fun classifyContent(text: String): GameContentCategory {
        val lower = text.lowercase()
        return when {
            lower.contains("quest") || lower.contains("objective") || lower.contains("mission") ||
                text.contains("任务") || text.contains("任務") || text.contains("委托") ->
                GameContentCategory.QUEST

            lower.contains("cooldown") || lower.contains("mana cost") || lower.contains("deals ") ||
                lower.contains("skill") || lower.contains("passive") || lower.contains("ultimate") ||
                text.contains("技能") || text.contains("冷却") || text.contains("冷卻") ->
                GameContentCategory.SKILL_DESCRIPTION

            lower.contains("rarity") || lower.contains("equip") || lower.contains("consumable") ||
                lower.contains("item") || lower.contains("weapon") || lower.contains("armor") ||
                text.contains("装备") || text.contains("裝備") || text.contains("道具") ->
                GameContentCategory.ITEM_DESCRIPTION

            lower.contains("lv.") || lower.contains("level ") || lower.contains("atk") ||
                lower.contains("def") || lower.contains("hp") || lower.contains("stats") ||
                text.contains("属性") || text.contains("屬性") || text.contains("角色") ->
                GameContentCategory.CHARACTER_INFO

            lower.contains("settings") || lower.contains("inventory") || lower.contains("shop") ||
                lower.contains("confirm") || lower.contains("cancel") ||
                text.contains("设置") || text.contains("背包") || text.contains("商店") ->
                GameContentCategory.GAME_MENU

            lower.contains("server") || lower.contains("maintenance") || lower.contains("disconnected") ||
                lower.contains("reward claimed") || lower.contains("unlocked") ||
                text.contains("系统") || text.contains("系統") || text.contains("提示") ->
                GameContentCategory.SYSTEM_MESSAGE

            text.contains("\"") || text.contains("「") || text.contains("“") ||
                text.contains(":") || text.contains("：") || text.contains("?") || text.contains("!") ->
                GameContentCategory.DIALOGUE

            else -> GameContentCategory.GENERAL
        }
    }

    /**
     * Selects glossary terms relevant to the current text to keep prompts focused and compact.
     */
    fun findMatchingTerms(
        text: String,
        userGlossary: List<GlossaryEntry>
    ): List<GlossaryEntry> {
        if (text.isBlank()) return emptyList()
        val merged = LinkedHashMap<String, GlossaryEntry>()
        // User glossary takes precedence over defaults
        for (entry in defaultGamingGlossary) {
            merged[entry.sourceTerm.lowercase()] = entry
        }
        for (entry in userGlossary) {
            merged[entry.sourceTerm.lowercase()] = entry
        }

        val lower = text.lowercase()
        return merged.values.filter { entry ->
            val termLower = entry.sourceTerm.lowercase()
            if (termLower.all { it.isLetterOrDigit() || it == ' ' }) {
                Regex("\\b${Regex.escape(termLower)}\\b").containsMatchIn(lower)
            } else {
                text.contains(entry.sourceTerm, ignoreCase = true)
            }
        }
    }
}
