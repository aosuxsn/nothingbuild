package com.aiscreentranslator.data.local.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android Instrumented Tests verifying Room Database persistence for Translation History and Gaming Glossary.
 */
@RunWith(AndroidJUnit4::class)
class TranslationHistoryDaoTest {

    private lateinit var database: AppDatabase
    private lateinit var historyDao: TranslationHistoryDao
    private lateinit var glossaryDao: GlossaryDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        historyDao = database.translationHistoryDao()
        glossaryDao = database.glossaryDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun insertSearchFavoriteAndDeleteHistory() = runTest {
        val id1 = historyDao.insert(
            TranslationHistoryEntity(
                originalText = "Why did you leave?",
                translatedText = "ทำไมเธอถึงจากไปล่ะ?",
                sourceLanguage = "en",
                translationStyle = "natural",
                timestampMs = 1000L
            )
        )
        val id2 = historyDao.insert(
            TranslationHistoryEntity(
                originalText = "你准备好了吗？",
                translatedText = "คุณพร้อมหรือยัง?",
                sourceLanguage = "zh-Hans",
                translationStyle = "casual",
                timestampMs = 2000L
            )
        )

        assertEquals(2, historyDao.count())
        val searchResults = historyDao.search("พร้อม").first()
        assertEquals(1, searchResults.size)
        assertEquals(id2, searchResults.first().id)

        historyDao.setFavorite(id1, true)
        val favs = historyDao.observeFavorites().first()
        assertEquals(1, favs.size)
        assertEquals(id1, favs.first().id)

        historyDao.deleteById(id2)
        assertEquals(1, historyDao.count())

        historyDao.deleteAll()
        assertEquals(0, historyDao.count())
    }

    @Test
    fun gamingGlossaryUpsertAndIncrementEncounter() = runTest {
        glossaryDao.upsert(
            GlossaryEntity(
                sourceTerm = "Frostmourne",
                targetTerm = "ฟรอสต์มอร์น",
                category = "Weapon",
                gameTitle = "Fantasy RPG"
            )
        )
        glossaryDao.incrementEncounter("Frostmourne")
        val all = glossaryDao.getAllOnce()
        assertEquals(1, all.size)
        assertTrue(all.first().encounterCount == 2)
    }
}
