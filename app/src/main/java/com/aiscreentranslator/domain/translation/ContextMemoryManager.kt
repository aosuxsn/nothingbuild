package com.aiscreentranslator.domain.translation

import com.aiscreentranslator.domain.model.ConversationTurn
import com.aiscreentranslator.domain.model.SourceLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages short-term conversation context memory so sequential dialogue lines
 * (e.g., "Why did you leave?" -> "I had no choice.") are translated cohesively.
 * Includes explicit clear() to prevent unrelated conversations from bleeding together.
 */
class ContextMemoryManager(
    private val maxTurns: Int = 8,
    private val maxTurnAgeMs: Long = 10 * 60 * 1000L, // 10 minutes
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val turns = ArrayDeque<ConversationTurn>()

    private val _turnCount = MutableStateFlow(0)
    val turnCount: StateFlow<Int> = _turnCount.asStateFlow()

    private val _recentTurns = MutableStateFlow<List<ConversationTurn>>(emptyList())
    val recentTurns: StateFlow<List<ConversationTurn>> = _recentTurns.asStateFlow()

    fun addTurn(
        originalText: String,
        translatedText: String,
        sourceLanguage: SourceLanguage
    ) {
        val cleanOrig = originalText.trim()
        val cleanTrans = translatedText.trim()
        if (cleanOrig.isEmpty() || cleanTrans.isEmpty()) return

        synchronized(lock) {
            pruneExpiredLocked()
            // Avoid duplicating identical consecutive turns
            val last = turns.lastOrNull()
            if (last != null && last.originalText.equals(cleanOrig, ignoreCase = true)) {
                turns.removeLast()
            }
            turns.addLast(
                ConversationTurn(
                    originalText = cleanOrig,
                    translatedText = cleanTrans,
                    sourceLanguage = sourceLanguage,
                    timestampMs = timeProvider()
                )
            )
            while (turns.size > maxTurns) {
                turns.removeFirst()
            }
            publishStateLocked()
        }
    }

    fun getActiveContext(limit: Int = maxTurns): List<ConversationTurn> {
        synchronized(lock) {
            pruneExpiredLocked()
            publishStateLocked()
            return turns.toList().takeLast(limit.coerceAtLeast(0))
        }
    }

    fun clearContext() {
        synchronized(lock) {
            turns.clear()
            publishStateLocked()
        }
    }

    private fun pruneExpiredLocked() {
        val now = timeProvider()
        while (turns.isNotEmpty() && (now - turns.first().timestampMs) > maxTurnAgeMs) {
            turns.removeFirst()
        }
    }

    private fun publishStateLocked() {
        val snapshot = turns.toList()
        _recentTurns.value = snapshot
        _turnCount.value = snapshot.size
    }
}
