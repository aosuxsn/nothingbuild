package com.aiscreentranslator.data.local.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.AiProviderType
import com.aiscreentranslator.domain.model.AppLanguage
import com.aiscreentranslator.domain.model.AppSettings
import com.aiscreentranslator.domain.model.AppThemeMode
import com.aiscreentranslator.domain.model.FloatingButtonStyle
import com.aiscreentranslator.domain.model.OverlayBgMode
import com.aiscreentranslator.domain.model.OverlayFontFamily
import com.aiscreentranslator.domain.model.OverlayTextStyleConfig
import com.aiscreentranslator.domain.model.McpIntegrationMode
import com.aiscreentranslator.domain.model.PerformanceMode
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslationStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "translator_settings")

class SettingsRepository(private val context: Context) {

    private object Keys {
        val PROVIDER = stringPreferencesKey("ai_provider")
        val ENDPOINT = stringPreferencesKey("ai_endpoint")
        val MODEL = stringPreferencesKey("ai_model")
        val TEMPERATURE = floatPreferencesKey("ai_temperature")
        val MAX_TOKENS = intPreferencesKey("ai_max_tokens") // <= 0 means Unlimited / Auto; ANY positive Int allowed!
        val TIMEOUT_SEC = intPreferencesKey("ai_timeout_sec")
        val USE_PROXY = booleanPreferencesKey("ai_use_backend_proxy")
        val DEMO_MODE = booleanPreferencesKey("ai_demo_mode")

        val APP_LANG = stringPreferencesKey("app_language")
        val SOURCE_LANG = stringPreferencesKey("source_language")
        val TARGET_LANG = stringPreferencesKey("target_language")
        val STYLE = stringPreferencesKey("translation_style")
        val PERFORMANCE = stringPreferencesKey("performance_mode")
        val OVERLAY_STYLE = stringPreferencesKey("overlay_display_style")
        val FAST_FREE_ENGINE = booleanPreferencesKey("fast_free_engine_enabled")
        val GAMING_MODE = booleanPreferencesKey("gaming_mode")

        val MCP_ENABLED = booleanPreferencesKey("mcp_enabled")
        val MCP_MODE = stringPreferencesKey("mcp_integration_mode")

        val FLOATING_SIZE = intPreferencesKey("floating_btn_size_dp")
        val FLOATING_OPACITY = floatPreferencesKey("floating_btn_opacity")
        val LIVE_OPACITY = floatPreferencesKey("live_overlay_opacity")
        val SHOW_ORIG_OVERLAY = booleanPreferencesKey("show_original_in_overlay")

        val OCR_SMALL_BOOST = booleanPreferencesKey("ocr_small_text_boost")
        val OCR_MIN_CONF = floatPreferencesKey("ocr_min_confidence")
        val OCR_SUPPRESS_DUP = booleanPreferencesKey("ocr_suppress_duplicates")

        val SAVE_HISTORY = booleanPreferencesKey("save_translation_history")
        val PRIVACY_ACCEPTED = booleanPreferencesKey("privacy_notice_accepted")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val GLASS_FROST = floatPreferencesKey("liquid_glass_frost")

        val FLOATING_BTN_STYLE = stringPreferencesKey("floating_btn_style")
        val FLOATING_BTN_ACCENT = intPreferencesKey("floating_btn_accent_argb")

        val TXT_FONT_SCALE = floatPreferencesKey("overlay_txt_font_scale")
        val TXT_USE_CUSTOM_COLOR = booleanPreferencesKey("overlay_txt_use_custom_color")
        val TXT_COLOR_ARGB = intPreferencesKey("overlay_txt_color_argb")
        val TXT_BG_MODE = stringPreferencesKey("overlay_txt_bg_mode")
        val TXT_BG_COLOR_ARGB = intPreferencesKey("overlay_txt_bg_color_argb")
        val TXT_BG_OPACITY = floatPreferencesKey("overlay_txt_bg_opacity")
        val TXT_STROKE_ENABLED = booleanPreferencesKey("overlay_txt_stroke_enabled")
        val TXT_STROKE_COLOR_ARGB = intPreferencesKey("overlay_txt_stroke_color_argb")
        val TXT_STROKE_WIDTH_DP = floatPreferencesKey("overlay_txt_stroke_width_dp")
        val TXT_SHADOW_ENABLED = booleanPreferencesKey("overlay_txt_shadow_enabled")
        val TXT_IS_BOLD = booleanPreferencesKey("overlay_txt_is_bold")
        val TXT_FONT_FAMILY = stringPreferencesKey("overlay_txt_font_family")
        val TXT_CORNER_RADIUS_DP = floatPreferencesKey("overlay_txt_corner_radius_dp")
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val provider = AiProviderType.fromId(prefs[Keys.PROVIDER])
        val storedMaxTokens = prefs[Keys.MAX_TOKENS]
        val resolvedMaxTokens = if (storedMaxTokens != null && storedMaxTokens > 0) storedMaxTokens else null

        AppSettings(
            aiConfig = AiConfig(
                providerType = provider,
                endpoint = prefs[Keys.ENDPOINT] ?: provider.defaultEndpoint,
                modelName = prefs[Keys.MODEL] ?: provider.defaultModel,
                temperature = prefs[Keys.TEMPERATURE] ?: 0.25f,
                maxTokens = resolvedMaxTokens,
                timeoutSeconds = prefs[Keys.TIMEOUT_SEC] ?: 30,
                useBackendProxy = prefs[Keys.USE_PROXY] ?: false,
                demoModeEnabled = prefs[Keys.DEMO_MODE] ?: false
            ),
            appLanguage = AppLanguage.fromCode(prefs[Keys.APP_LANG]),
            sourceLanguage = SourceLanguage.fromCode(prefs[Keys.SOURCE_LANG]),
            targetLanguage = TargetLanguage.fromCode(prefs[Keys.TARGET_LANG]),
            translationStyle = TranslationStyle.fromId(prefs[Keys.STYLE]),
            performanceMode = PerformanceMode.fromId(prefs[Keys.PERFORMANCE]),
            overlayDisplayStyle = com.aiscreentranslator.domain.model.OverlayDisplayStyle.fromId(prefs[Keys.OVERLAY_STYLE]),
            fastFreeEngineEnabled = prefs[Keys.FAST_FREE_ENGINE] ?: true,
            gamingModeEnabled = prefs[Keys.GAMING_MODE] ?: false,
            mcpEnabled = prefs[Keys.MCP_ENABLED] ?: true,
            mcpIntegrationMode = McpIntegrationMode.fromId(prefs[Keys.MCP_MODE]),
            floatingButtonSizeDp = prefs[Keys.FLOATING_SIZE] ?: 56,
            floatingButtonOpacity = prefs[Keys.FLOATING_OPACITY] ?: 0.90f,
            liveOverlayOpacity = prefs[Keys.LIVE_OPACITY] ?: 0.88f,
            showOriginalInOverlay = prefs[Keys.SHOW_ORIG_OVERLAY] ?: true,
            ocrSmallTextBoost = prefs[Keys.OCR_SMALL_BOOST] ?: true,
            ocrMinConfidence = prefs[Keys.OCR_MIN_CONF] ?: 0.45f,
            ocrSuppressDuplicates = prefs[Keys.OCR_SUPPRESS_DUP] ?: true,
            saveTranslationHistory = prefs[Keys.SAVE_HISTORY] ?: true,
            privacyNoticeAccepted = prefs[Keys.PRIVACY_ACCEPTED] ?: false,
            themeMode = AppThemeMode.fromId(prefs[Keys.THEME_MODE]),
            glassFrost = (prefs[Keys.GLASS_FROST] ?: 0.25f).coerceIn(0f, 1f),
            floatingButtonStyle = FloatingButtonStyle.fromId(prefs[Keys.FLOATING_BTN_STYLE]),
            floatingButtonAccentColor = prefs[Keys.FLOATING_BTN_ACCENT] ?: 0xFF38BDF8.toInt(),
            overlayTextStyle = OverlayTextStyleConfig(
                fontScale = (prefs[Keys.TXT_FONT_SCALE] ?: 1.0f).coerceIn(0.70f, 1.80f),
                useCustomTextColor = prefs[Keys.TXT_USE_CUSTOM_COLOR] ?: false,
                textColorArgb = prefs[Keys.TXT_COLOR_ARGB] ?: 0xFFFFFFFF.toInt(),
                bgMode = OverlayBgMode.fromId(prefs[Keys.TXT_BG_MODE]),
                bgColorArgb = prefs[Keys.TXT_BG_COLOR_ARGB] ?: 0xFF101522.toInt(),
                bgOpacity = (prefs[Keys.TXT_BG_OPACITY] ?: 0.92f).coerceIn(0f, 1f),
                strokeEnabled = prefs[Keys.TXT_STROKE_ENABLED] ?: false,
                strokeColorArgb = prefs[Keys.TXT_STROKE_COLOR_ARGB] ?: 0xFF000000.toInt(),
                strokeWidthDp = (prefs[Keys.TXT_STROKE_WIDTH_DP] ?: 2.0f).coerceIn(0.5f, 6.0f),
                shadowEnabled = prefs[Keys.TXT_SHADOW_ENABLED] ?: true,
                isBold = prefs[Keys.TXT_IS_BOLD] ?: true,
                fontFamily = OverlayFontFamily.fromId(prefs[Keys.TXT_FONT_FAMILY]),
                cornerRadiusDp = (prefs[Keys.TXT_CORNER_RADIUS_DP] ?: 7f).coerceIn(0f, 22f)
            )
        )
    }

    suspend fun getCurrentSettings(): AppSettings = settingsFlow.first()

    suspend fun updateProvider(provider: AiProviderType) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.PROVIDER] = provider.id
            prefs[Keys.ENDPOINT] = provider.defaultEndpoint
            prefs[Keys.MODEL] = provider.defaultModel
        }
    }

    suspend fun updateAiConfig(config: AiConfig) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.PROVIDER] = config.providerType.id
            prefs[Keys.ENDPOINT] = config.endpoint.trim()
            prefs[Keys.MODEL] = config.modelName.trim()
            prefs[Keys.TEMPERATURE] = config.temperature.coerceIn(0f, 2.0f)
            // Unlimited Max Tokens: store 0 for unlimited/auto, or ANY positive integer with NO upper cap!
            val mt = config.maxTokens
            prefs[Keys.MAX_TOKENS] = if (mt != null && mt > 0) mt else 0
            prefs[Keys.TIMEOUT_SEC] = config.timeoutSeconds.coerceIn(5, 300)
            prefs[Keys.USE_PROXY] = config.useBackendProxy
            prefs[Keys.DEMO_MODE] = config.demoModeEnabled
        }
    }

    suspend fun setDemoMode(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.DEMO_MODE] = enabled }
    }

    suspend fun setAppLanguage(language: AppLanguage) {
        context.settingsDataStore.edit { it[Keys.APP_LANG] = language.code }
    }

    suspend fun setSourceLanguage(language: SourceLanguage) {
        context.settingsDataStore.edit { it[Keys.SOURCE_LANG] = language.code }
    }

    suspend fun setTargetLanguage(language: TargetLanguage) {
        context.settingsDataStore.edit { it[Keys.TARGET_LANG] = language.code }
    }

    suspend fun setTranslationStyle(style: TranslationStyle) {
        context.settingsDataStore.edit { it[Keys.STYLE] = style.id }
    }

    suspend fun setPerformanceMode(mode: PerformanceMode) {
        context.settingsDataStore.edit { it[Keys.PERFORMANCE] = mode.id }
    }

    suspend fun setOverlayDisplayStyle(style: com.aiscreentranslator.domain.model.OverlayDisplayStyle) {
        context.settingsDataStore.edit { it[Keys.OVERLAY_STYLE] = style.id }
    }

    suspend fun setFastFreeEngineEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.FAST_FREE_ENGINE] = enabled }
    }

    suspend fun setGamingMode(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.GAMING_MODE] = enabled }
    }

    suspend fun setMcpEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.MCP_ENABLED] = enabled }
    }

    suspend fun setMcpIntegrationMode(mode: McpIntegrationMode) {
        context.settingsDataStore.edit { it[Keys.MCP_MODE] = mode.id }
    }

    suspend fun updateOverlaySettings(
        sizeDp: Int,
        buttonOpacity: Float,
        liveOpacity: Float,
        showOriginal: Boolean
    ) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.FLOATING_SIZE] = sizeDp.coerceIn(44, 76)
            prefs[Keys.FLOATING_OPACITY] = buttonOpacity.coerceIn(0.35f, 1.0f)
            prefs[Keys.LIVE_OPACITY] = liveOpacity.coerceIn(0.45f, 1.0f)
            prefs[Keys.SHOW_ORIG_OVERLAY] = showOriginal
        }
    }

    suspend fun updateOcrSettings(
        smallTextBoost: Boolean,
        minConfidence: Float,
        suppressDuplicates: Boolean
    ) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.OCR_SMALL_BOOST] = smallTextBoost
            prefs[Keys.OCR_MIN_CONF] = minConfidence.coerceIn(0.20f, 0.85f)
            prefs[Keys.OCR_SUPPRESS_DUP] = suppressDuplicates
        }
    }

    suspend fun setSaveHistory(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SAVE_HISTORY] = enabled }
    }

    suspend fun setPrivacyNoticeAccepted(accepted: Boolean) {
        context.settingsDataStore.edit { it[Keys.PRIVACY_ACCEPTED] = accepted }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.settingsDataStore.edit { it[Keys.THEME_MODE] = mode.id }
    }

    suspend fun setGlassFrost(frost: Float) {
        context.settingsDataStore.edit { it[Keys.GLASS_FROST] = frost.coerceIn(0f, 1f) }
    }

    suspend fun setFloatingButtonStyle(style: FloatingButtonStyle) {
        context.settingsDataStore.edit { it[Keys.FLOATING_BTN_STYLE] = style.id }
    }

    suspend fun setFloatingButtonAccentColor(argb: Int) {
        context.settingsDataStore.edit { it[Keys.FLOATING_BTN_ACCENT] = argb }
    }

    suspend fun updateOverlayTextStyle(style: OverlayTextStyleConfig) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.TXT_FONT_SCALE] = style.fontScale.coerceIn(0.70f, 1.80f)
            prefs[Keys.TXT_USE_CUSTOM_COLOR] = style.useCustomTextColor
            prefs[Keys.TXT_COLOR_ARGB] = style.textColorArgb
            prefs[Keys.TXT_BG_MODE] = style.bgMode.id
            prefs[Keys.TXT_BG_COLOR_ARGB] = style.bgColorArgb
            prefs[Keys.TXT_BG_OPACITY] = style.bgOpacity.coerceIn(0f, 1f)
            prefs[Keys.TXT_STROKE_ENABLED] = style.strokeEnabled
            prefs[Keys.TXT_STROKE_COLOR_ARGB] = style.strokeColorArgb
            prefs[Keys.TXT_STROKE_WIDTH_DP] = style.strokeWidthDp.coerceIn(0.5f, 6.0f)
            prefs[Keys.TXT_SHADOW_ENABLED] = style.shadowEnabled
            prefs[Keys.TXT_IS_BOLD] = style.isBold
            prefs[Keys.TXT_FONT_FAMILY] = style.fontFamily.id
            prefs[Keys.TXT_CORNER_RADIUS_DP] = style.cornerRadiusDp.coerceIn(0f, 22f)
        }
    }
}
