package com.aiscreentranslator.ui.i18n

import com.aiscreentranslator.domain.model.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLocalizationTest {

    @Test
    fun allAppLanguages_provideDistinctLocalizedLabels() {
        val th = stringsFor(AppLanguage.THAI)
        val en = stringsFor(AppLanguage.ENGLISH)
        val zhHans = stringsFor(AppLanguage.CHINESE_SIMPLIFIED)
        val zhHant = stringsFor(AppLanguage.CHINESE_TRADITIONAL)
        val ja = stringsFor(AppLanguage.JAPANESE)

        assertEquals("แดชบอร์ด", th.navDashboard)
        assertEquals("Dashboard", en.navDashboard)
        assertEquals("主页", zhHans.navDashboard)
        assertEquals("主頁", zhHant.navDashboard)
        assertEquals("ホーム", ja.navDashboard)

        assertNotEquals(th.startTranslation, en.startTranslation)
        assertTrue(zhHans.liquidGlassHeader.contains("液态玻璃"))
        assertTrue(ja.liquidGlassHeader.contains("リキッドグラス"))
    }
}
