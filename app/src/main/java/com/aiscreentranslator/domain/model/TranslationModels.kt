package com.aiscreentranslator.domain.model

import kotlinx.serialization.Serializable

/**
 * Configurable App UI display languages.
 */
enum class AppLanguage(
    val code: String,
    val nativeName: String
) {
    THAI("th", "ภาษาไทย"),
    ENGLISH("en", "English"),
    CHINESE_SIMPLIFIED("zh-Hans", "简体中文"),
    CHINESE_TRADITIONAL("zh-Hant", "繁體中文"),
    JAPANESE("ja", "日本語"),
    SYSTEM("system", "System Default");

    companion object {
        fun fromCode(code: String?): AppLanguage =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: THAI
    }
}

/**
 * Supported source languages for OCR and AI Translation.
 */
enum class SourceLanguage(
    val code: String,
    val displayName: String,
    val nativeLabel: String,
    val thaiLabel: String
) {
    AUTO("auto", "Auto Detect", "Auto (EN/中/日/한)", "ตรวจจับอัตโนมัติ"),
    ENGLISH("en", "English", "English", "อังกฤษ"),
    CHINESE_SIMPLIFIED("zh-Hans", "Chinese (Simplified)", "简体中文", "จีนตัวย่อ"),
    CHINESE_TRADITIONAL("zh-Hant", "Chinese (Traditional)", "繁體中文", "จีนตัวเต็ม"),
    JAPANESE("ja", "Japanese", "日本語", "ญี่ปุ่น"),
    KOREAN("ko", "Korean", "한국어", "เกาหลี"),
    THAI("th", "Thai", "ภาษาไทย", "ไทย");

    companion object {
        fun fromCode(code: String?): SourceLanguage {
            val normalized = code?.trim()?.lowercase() ?: return AUTO
            return when {
                normalized in setOf("en", "english", "eng") -> ENGLISH
                normalized in setOf("zh-hans", "zh-cn", "zh_cn", "zh-sg", "simplified", "chinese simplified") -> CHINESE_SIMPLIFIED
                normalized in setOf("zh-hant", "zh-tw", "zh_tw", "zh-hk", "traditional", "chinese traditional") -> CHINESE_TRADITIONAL
                normalized.startsWith("zh") -> CHINESE_SIMPLIFIED
                normalized in setOf("ja", "jp", "japanese") -> JAPANESE
                normalized in setOf("ko", "kr", "korean") -> KOREAN
                normalized in setOf("th", "thai") -> THAI
                else -> AUTO
            }
        }
    }
}

/**
 * Configurable target translation languages (no longer hardcoded to Thai).
 */
enum class TargetLanguage(
    val code: String,
    val englishName: String,
    val nativeLabel: String,
    val thaiLabel: String
) {
    THAI("th", "Thai", "ภาษาไทย", "ภาษาไทย"),
    ENGLISH("en", "English", "English", "ภาษาอังกฤษ"),
    CHINESE_SIMPLIFIED("zh-Hans", "Chinese (Simplified)", "简体中文", "ภาษาจีนตัวย่อ"),
    CHINESE_TRADITIONAL("zh-Hant", "Chinese (Traditional)", "繁體中文", "ภาษาจีนตัวเต็ม"),
    JAPANESE("ja", "Japanese", "日本語", "ภาษาญี่ปุ่น"),
    KOREAN("ko", "Korean", "한국어", "ภาษาเกาหลี"),
    VIETNAMESE("vi", "Vietnamese", "Tiếng Việt", "ภาษาเวียดนาม"),
    INDONESIAN("id", "Indonesian", "Bahasa Indonesia", "ภาษาอินโดนีเซีย"),
    SPANISH("es", "Spanish", "Español", "ภาษาสเปน"),
    FRENCH("fr", "French", "Français", "ภาษาฝรั่งเศส"),
    GERMAN("de", "German", "Deutsch", "ภาษาเยอรมัน"),
    RUSSIAN("ru", "Russian", "Русский", "ภาษารัสเซีย");

    companion object {
        fun fromCode(code: String?): TargetLanguage =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: THAI
    }
}

/**
 * Translation tone/style presets. Default is NATURAL.
 */
enum class TranslationStyle(
    val id: String,
    val displayName: String,
    val thaiLabel: String,
    val description: String
) {
    NATURAL("natural", "Natural", "ภาษาพูดธรรมชาติ", "ลื่นไหล เป็นธรรมชาติ เข้าใจง่ายแบบเจ้าของภาษา"),
    CASUAL("casual", "Casual", "ภาษาคุยทั่วไป", "เป็นกันเอง เหมาะกับแชต โซเชียล และบทสนทนาทั่วไป"),
    FORMAL("formal", "Formal", "ภาษาสุภาพ", "สุภาพ เรียบร้อย เหมาะกับบทความ เอกสาร หรืองานทางการ"),
    GAMING("gaming", "Gaming", "ภาษาเกม", "เหมาะกับเกม RPG/MOBA รักษาชื่อเฉพาะและศัพท์เกมอย่างแม่นยำ"),
    LITERAL("literal", "Literal", "แปลตรงความหมาย", "รักษาโครงสร้างและความหมายใกล้เคียงต้นฉบับมากที่สุด");

    companion object {
        fun fromId(id: String?): TranslationStyle =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: NATURAL
    }
}

/**
 * Performance & Battery Optimization profiles for Continuous Live Translation.
 */
enum class PerformanceMode(
    val id: String,
    val displayName: String,
    val thaiLabel: String,
    val frameIntervalMs: Long,
    val visualDiffThreshold: Float,
    val debounceMs: Long,
    val maxRequestsPerMinute: Int
) {
    ULTRA_FAST(
        id = "ultra_fast",
        displayName = "Fast (0.1 วิ)",
        thaiLabel = "เร็วสุด วิต่อวิ (~0.1 วิ)",
        frameIntervalMs = 120L,
        visualDiffThreshold = 0.012f,
        debounceMs = 0L,
        maxRequestsPerMinute = 300
    ),
    PERFORMANCE(
        id = "performance",
        displayName = "Performance",
        thaiLabel = "ความเร็วสูง (0.5 วิ)",
        frameIntervalMs = 500L,
        visualDiffThreshold = 0.015f,
        debounceMs = 120L,
        maxRequestsPerMinute = 100
    ),
    BALANCED(
        id = "balanced",
        displayName = "Balanced",
        thaiLabel = "สมดุล (1 วิ)",
        frameIntervalMs = 1000L,
        visualDiffThreshold = 0.025f,
        debounceMs = 250L,
        maxRequestsPerMinute = 45
    ),
    BATTERY_SAVER(
        id = "battery_saver",
        displayName = "Battery Saver",
        thaiLabel = "ประหยัดแบตเตอรี่ (2 วิ)",
        frameIntervalMs = 2000L,
        visualDiffThreshold = 0.045f,
        debounceMs = 500L,
        maxRequestsPerMinute = 20
    );

    companion object {
        fun fromId(id: String?): PerformanceMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: ULTRA_FAST
    }
}

/**
 * Supported AI Translation Providers.
 */
enum class AiProviderType(
    val id: String,
    val displayName: String,
    val defaultEndpoint: String,
    val defaultModel: String,
    val recommendedModels: List<String>
) {
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter API",
        defaultEndpoint = "https://openrouter.ai/api/v1/chat/completions",
        defaultModel = "meta/muse-ember-1.1:free",
        recommendedModels = listOf(
            "meta/muse-ember-1.1:free",
            "google/gemma-4-26b-a4b-it:free",
            "z-ai/glm-5.3:free",
            "nvidia/nemotron-3.5-lightning:free",
            "openai/gpt-4o-mini"
        )
    ),
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini API",
        defaultEndpoint = "https://generativelanguage.googleapis.com/v1beta",
        defaultModel = "gemini-2.5-flash",
        recommendedModels = listOf("gemini-2.5-flash", "gemini-2.0-flash", "gemini-2.5-pro")
    ),
    OPENAI_COMPATIBLE(
        id = "openai_compatible",
        displayName = "OpenAI-Compatible API",
        defaultEndpoint = "https://api.openai.com/v1/chat/completions",
        defaultModel = "gpt-4o-mini",
        recommendedModels = listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o", "deepseek-chat")
    ),
    CUSTOM_ENDPOINT(
        id = "custom_endpoint",
        displayName = "Custom / Backend Proxy",
        defaultEndpoint = "https://your-proxy.example.com/v1/translate",
        defaultModel = "default",
        recommendedModels = listOf("default", "meta/muse-ember-1.1:free", "gemini-2.5-flash")
    );

    companion object {
        fun fromId(id: String?): AiProviderType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: OPENROUTER
    }
}

/**
 * How screen translations are rendered over other apps.
 * IN_PLACE_OVERLAY places translated boxes directly on top of original OCR bounding boxes and keeps them visible!
 */
enum class OverlayDisplayStyle(val id: String, val displayName: String, val thaiLabel: String) {
    IN_PLACE_OVERLAY("in_place", "In-Place Overlay", "วางทับข้อความบนจอ (แสดงตลอด)"),
    SUBTITLE_BAR("subtitle", "Subtitle Bar", "แถบซับไตเติลลอย"),
    POPUP_CARD("card", "Popup Card", "การ์ดผลลัพธ์");

    companion object {
        fun fromId(id: String?): OverlayDisplayStyle =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: IN_PLACE_OVERLAY
    }
}

/**
 * Custom-crafted floating button designs (pure vector Canvas, zero emojis).
 */
enum class FloatingButtonStyle(
    val id: String,
    val displayName: String,
    val thaiLabel: String
) {
    LIQUID_ORB("liquid_orb", "Liquid Orb", "ลูกแก้วกระจกเหลว"),
    GLASS_PILL("glass_pill", "Glass Capsule", "แคปซูลกระจก"),
    MINIMAL_RING("minimal_ring", "Minimal Ring", "วงแหวนมินิมอล"),
    CYBER_FRAME("cyber_frame", "Cyber Frame", "กรอบเหลี่ยมไซเบอร์");

    companion object {
        fun fromId(id: String?): FloatingButtonStyle =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: LIQUID_ORB
    }
}

/**
 * Background rendering mode for in-place translated text overlays.
 */
enum class OverlayBgMode(
    val id: String,
    val thaiLabel: String
) {
    AUTO_SAMPLE("auto_sample", "ดูดสีพื้นหลังอัตโนมัติ"),
    SOLID_CUSTOM("solid_custom", "สีพื้นหลังกำหนดเอง"),
    GLASS_DARK("glass_dark", "กระจกใสโทนเข้ม"),
    TRANSPARENT_OUTLINE("transparent_outline", "โปร่งใส + ขอบตัวอักษร");

    companion object {
        fun fromId(id: String?): OverlayBgMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: AUTO_SAMPLE
    }
}

/**
 * Font family options for translated overlay text.
 */
enum class OverlayFontFamily(
    val id: String,
    val thaiLabel: String
) {
    SANS_SERIF("sans", "ไร้เชิง (Sans)"),
    ROUNDED("rounded", "โมเดิร์น (Medium)"),
    SERIF("serif", "มีเชิง (Serif)"),
    MONOSPACE("mono", "ช่องไฟเท่า (Mono)");

    companion object {
        fun fromId(id: String?): OverlayFontFamily =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SANS_SERIF
    }
}

/**
 * Full customizable text styling configuration for translated screen overlays & subtitle bar.
 */
data class OverlayTextStyleConfig(
    val fontScale: Float = 1.0f,
    val useCustomTextColor: Boolean = false,
    val textColorArgb: Int = 0xFFFFFFFF.toInt(),
    val bgMode: OverlayBgMode = OverlayBgMode.AUTO_SAMPLE,
    val bgColorArgb: Int = 0xFF101522.toInt(),
    val bgOpacity: Float = 0.92f,
    val strokeEnabled: Boolean = false,
    val strokeColorArgb: Int = 0xFF000000.toInt(),
    val strokeWidthDp: Float = 2.0f,
    val shadowEnabled: Boolean = true,
    val isBold: Boolean = true,
    val fontFamily: OverlayFontFamily = OverlayFontFamily.SANS_SERIF,
    val cornerRadiusDp: Float = 7f
)

enum class OverlayTextStylePreset(
    val id: String,
    val thaiLabel: String,
    val config: OverlayTextStyleConfig
) {
    AUTO_SEAMLESS(
        id = "auto_seamless",
        thaiLabel = "เนียนอัตโนมัติ",
        config = OverlayTextStyleConfig(
            fontScale = 1.0f,
            useCustomTextColor = false,
            textColorArgb = 0xFFFFFFFF.toInt(),
            bgMode = OverlayBgMode.AUTO_SAMPLE,
            bgColorArgb = 0xFF101522.toInt(),
            bgOpacity = 0.94f,
            strokeEnabled = false,
            strokeColorArgb = 0xFF000000.toInt(),
            strokeWidthDp = 2.0f,
            shadowEnabled = true,
            isBold = true,
            fontFamily = OverlayFontFamily.SANS_SERIF,
            cornerRadiusDp = 7f
        )
    ),
    MANGA_CLEAN(
        id = "manga_clean",
        thaiLabel = "มังงะพื้นขาว",
        config = OverlayTextStyleConfig(
            fontScale = 1.05f,
            useCustomTextColor = true,
            textColorArgb = 0xFF111827.toInt(),
            bgMode = OverlayBgMode.SOLID_CUSTOM,
            bgColorArgb = 0xFFFFFFFF.toInt(),
            bgOpacity = 0.98f,
            strokeEnabled = false,
            strokeColorArgb = 0xFFFFFFFF.toInt(),
            strokeWidthDp = 1.5f,
            shadowEnabled = false,
            isBold = true,
            fontFamily = OverlayFontFamily.ROUNDED,
            cornerRadiusDp = 10f
        )
    ),
    GAME_SUBTITLE(
        id = "game_subtitle",
        thaiLabel = "ซับเกมขอบดำ",
        config = OverlayTextStyleConfig(
            fontScale = 1.08f,
            useCustomTextColor = true,
            textColorArgb = 0xFFFFE066.toInt(),
            bgMode = OverlayBgMode.TRANSPARENT_OUTLINE,
            bgColorArgb = 0xFF000000.toInt(),
            bgOpacity = 0.22f,
            strokeEnabled = true,
            strokeColorArgb = 0xFF000000.toInt(),
            strokeWidthDp = 3.0f,
            shadowEnabled = true,
            isBold = true,
            fontFamily = OverlayFontFamily.SANS_SERIF,
            cornerRadiusDp = 6f
        )
    ),
    GLASS_DARK(
        id = "glass_dark",
        thaiLabel = "กระจกใสโทนมืด",
        config = OverlayTextStyleConfig(
            fontScale = 1.0f,
            useCustomTextColor = true,
            textColorArgb = 0xFFF8FAFC.toInt(),
            bgMode = OverlayBgMode.GLASS_DARK,
            bgColorArgb = 0xFF0F172A.toInt(),
            bgOpacity = 0.80f,
            strokeEnabled = false,
            strokeColorArgb = 0xFF000000.toInt(),
            strokeWidthDp = 1.5f,
            shadowEnabled = true,
            isBold = false,
            fontFamily = OverlayFontFamily.SANS_SERIF,
            cornerRadiusDp = 11f
        )
    ),
    NEON_CYBER(
        id = "neon_cyber",
        thaiLabel = "นีออนคมชัด",
        config = OverlayTextStyleConfig(
            fontScale = 1.04f,
            useCustomTextColor = true,
            textColorArgb = 0xFF38BDF8.toInt(),
            bgMode = OverlayBgMode.SOLID_CUSTOM,
            bgColorArgb = 0xFF090D16.toInt(),
            bgOpacity = 0.88f,
            strokeEnabled = true,
            strokeColorArgb = 0xFF020617.toInt(),
            strokeWidthDp = 2.0f,
            shadowEnabled = true,
            isBold = true,
            fontFamily = OverlayFontFamily.MONOSPACE,
            cornerRadiusDp = 4f
        )
    );
}

data class TranslatedOverlayBlock(
    val id: Int,
    val originalText: String,
    val translatedText: String,
    val boundingBox: BoundingBoxRect,
    val confidence: Float = 1f,
    val sampledBgColor: Int? = null,
    val sampledTextColor: Int? = null,
    val isUniformBg: Boolean = false
)

/**
 * How connected MCP (Model Context Protocol) servers participate in translation.
 */
enum class McpIntegrationMode(val id: String, val label: String) {
    CONTEXT_ENRICHMENT("context_enrichment", "Enrich AI with MCP Tools/Resources"),
    DIRECT_TRANSLATION_TOOL("direct_tool", "Translate Directly via MCP Tool");

    companion object {
        fun fromId(id: String?): McpIntegrationMode =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: CONTEXT_ENRICHMENT
    }
}

enum class GameContentCategory(val label: String, val thaiLabel: String) {
    DIALOGUE("Dialogue", "บทสนทนา"),
    QUEST("Quest", "ภารกิจ / เควสต์"),
    ITEM_DESCRIPTION("Item Description", "รายละเอียดไอเทม"),
    SKILL_DESCRIPTION("Skill Description", "คำอธิบายสกิล"),
    CHARACTER_INFO("Character Info", "ข้อมูลตัวละคร"),
    GAME_MENU("Game Menu", "เมนูเกม"),
    SYSTEM_MESSAGE("System Message", "ข้อความระบบ"),
    GENERAL("General", "ทั่วไป")
}

/**
 * Liquid Glass theme modes modeled after liquid_glass.html (Dark, Light, System).
 */
enum class AppThemeMode(val id: String, val thaiLabel: String) {
    LIQUID_GLASS_DARK("liquid_dark", "Liquid Glass Dark"),
    LIQUID_GLASS_LIGHT("liquid_light", "Liquid Glass Light"),
    SYSTEM("system", "ตามระบบ Android");

    companion object {
        fun fromId(id: String?): AppThemeMode = when (id?.lowercase()) {
            "liquid_light", "light" -> LIQUID_GLASS_LIGHT
            "system" -> SYSTEM
            else -> LIQUID_GLASS_DARK
        }
    }
}

data class BoundingBoxRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Int get() = width * height
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

data class OcrBlock(
    val text: String,
    val boundingBox: BoundingBoxRect,
    val confidence: Float,
    val scriptHint: SourceLanguage,
    val lines: List<String> = listOf(text),
    val orderIndex: Int = 0,
    val sampledBgColor: Int? = null,
    val sampledTextColor: Int? = null,
    val isUniformBg: Boolean = false
)

data class OcrResult(
    val blocks: List<OcrBlock>,
    val fullOrderedText: String,
    val detectedLanguage: SourceLanguage,
    val averageConfidence: Float,
    val hasLowConfidenceSegments: Boolean,
    val lowConfidenceWarning: String? = null,
    val textHash: String = "",
    val processingTimeMs: Long = 0L,
    val isMixedLanguage: Boolean = false
) {
    val isEmpty: Boolean get() = fullOrderedText.isBlank()
}

data class ConversationTurn(
    val originalText: String,
    val translatedText: String,
    val sourceLanguage: SourceLanguage,
    val targetLanguage: TargetLanguage = TargetLanguage.THAI,
    val timestampMs: Long = System.currentTimeMillis()
)

data class GlossaryEntry(
    val id: Long = 0L,
    val sourceTerm: String,
    val targetTerm: String,
    val category: String = "Gaming",
    val gameTitle: String = "",
    val encounterCount: Int = 1
)

/**
 * AI Provider Configuration.
 * [maxTokens] accepts ANY positive integer (no upper cap!), or null / 0 for Unlimited (provider default).
 */
data class AiConfig(
    val providerType: AiProviderType = AiProviderType.GEMINI,
    val endpoint: String = AiProviderType.GEMINI.defaultEndpoint,
    val modelName: String = AiProviderType.GEMINI.defaultModel,
    val temperature: Float = 0.25f,
    val maxTokens: Int? = null, // null or <= 0 means Unlimited / Auto; any positive integer allowed
    val timeoutSeconds: Int = 30,
    val useBackendProxy: Boolean = false,
    val demoModeEnabled: Boolean = false
)

data class TranslationRequest(
    val text: String,
    val sourceLanguageHint: SourceLanguage = SourceLanguage.AUTO,
    val targetLanguage: TargetLanguage = TargetLanguage.THAI,
    val style: TranslationStyle = TranslationStyle.NATURAL,
    val gamingModeEnabled: Boolean = false,
    val gameContentCategory: GameContentCategory = GameContentCategory.GENERAL,
    val contextTurns: List<ConversationTurn> = emptyList(),
    val glossaryEntries: List<GlossaryEntry> = emptyList(),
    val mcpContext: String? = null,
    val ocrHasLowConfidence: Boolean = false,
    val forceBypassCache: Boolean = false,
    val requestAlternatives: Boolean = true
)

data class TranslationResult(
    val originalText: String,
    val translatedText: String,
    val alternatives: List<String> = emptyList(),
    val detectedLanguage: SourceLanguage = SourceLanguage.AUTO,
    val targetLanguage: TargetLanguage = TargetLanguage.THAI,
    val style: TranslationStyle = TranslationStyle.NATURAL,
    val toneNote: String? = null,
    val preservedTerms: List<String> = emptyList(),
    val confidenceWarning: String? = null,
    val usedContextCount: Int = 0,
    val mcpToolsUsed: List<String> = emptyList(),
    val providerName: String = "",
    val latencyMs: Long = 0L,
    val fromCache: Boolean = false,
    val isDemoResult: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

sealed class TranslationError(val userMessage: String, val technicalDetail: String = "") {
    data object ApiKeyMissing : TranslationError(
        userMessage = "ยังไม่ได้ตั้งค่า API Key กรุณาไปที่หน้า 'ตั้งค่า AI' เพื่อใส่ API Key ของคุณ หรือเปิด Demo Mode เพื่อทดลองอินเทอร์เฟซ",
        technicalDetail = "API key is missing in API mode"
    )

    data class QuotaExceeded(val retryAfterSeconds: Int? = null) : TranslationError(
        userMessage = if (retryAfterSeconds != null) {
            "API Quota เต็มหรือส่งคำขอถี่เกินไป กรุณารอ $retryAfterSeconds วินาที หรือตรวจสอบโควตาผู้ให้บริการ"
        } else {
            "API Quota เต็มหรือถูกจำกัดอัตราการเรียกใช้งาน กรุณาตรวจสอบโควตา API ของคุณ"
        },
        technicalDetail = "HTTP 429 Quota/Rate limit exceeded"
    )

    data object Unauthorized : TranslationError(
        userMessage = "API Key ไม่ถูกต้องหรือหมดอายุ กรุณาตรวจสอบคีย์ในหน้าตั้งค่า AI",
        technicalDetail = "HTTP 401/403 Authentication error"
    )

    data object NetworkUnavailable : TranslationError(
        userMessage = "ไม่สามารถเชื่อมต่ออินเทอร์เน็ตได้ กรุณาตรวจสอบการเชื่อมต่อเครือข่าย",
        technicalDetail = "Network unreachable or IO failure"
    )

    data object Timeout : TranslationError(
        userMessage = "การเชื่อมต่อ AI หมดเวลา กรุณาลองใหม่หรือเพิ่มค่า Timeout ในหน้าตั้งค่า",
        technicalDetail = "Request timed out"
    )

    data class ProviderFailure(val code: Int, val detail: String) : TranslationError(
        userMessage = "ผู้ให้บริการ AI ส่งข้อผิดพลาดกลับ (รหัส $code): ${detail.take(140)}",
        technicalDetail = detail
    )

    data class InvalidInput(val detail: String) : TranslationError(
        userMessage = detail,
        technicalDetail = detail
    )
}

sealed class TranslationOutcome {
    data class Success(val result: TranslationResult) : TranslationOutcome()
    data class Failure(val error: TranslationError) : TranslationOutcome()
}

enum class CaptureMode {
    INSTANT,
    LIVE
}

enum class ServiceStatus {
    STOPPED,
    STARTING,
    ACTIVE_INSTANT,
    ACTIVE_LIVE,
    PROTECTED_SCREEN,
    ERROR
}

data class LiveSubtitleItem(
    val id: Long,
    val originalText: String,
    val translatedText: String,
    val detectedLanguage: SourceLanguage,
    val targetLanguage: TargetLanguage = TargetLanguage.THAI,
    val timestampMs: Long,
    val isLowConfidence: Boolean = false,
    val isDemo: Boolean = false
)

data class AppSettings(
    val aiConfig: AiConfig = AiConfig(
        providerType = AiProviderType.OPENROUTER,
        endpoint = AiProviderType.OPENROUTER.defaultEndpoint,
        modelName = AiProviderType.OPENROUTER.defaultModel
    ),
    val appLanguage: AppLanguage = AppLanguage.THAI,
    val sourceLanguage: SourceLanguage = SourceLanguage.AUTO,
    val targetLanguage: TargetLanguage = TargetLanguage.THAI,
    val translationStyle: TranslationStyle = TranslationStyle.NATURAL,
    val performanceMode: PerformanceMode = PerformanceMode.ULTRA_FAST,
    val overlayDisplayStyle: OverlayDisplayStyle = OverlayDisplayStyle.IN_PLACE_OVERLAY,
    val fastFreeEngineEnabled: Boolean = true,
    val gamingModeEnabled: Boolean = false,
    val mcpEnabled: Boolean = true,
    val mcpIntegrationMode: McpIntegrationMode = McpIntegrationMode.DIRECT_TRANSLATION_TOOL,
    val floatingButtonSizeDp: Int = 56,
    val floatingButtonOpacity: Float = 0.90f,
    val liveOverlayOpacity: Float = 0.88f,
    val showOriginalInOverlay: Boolean = true,
    val ocrSmallTextBoost: Boolean = true,
    val ocrMinConfidence: Float = 0.45f,
    val ocrSuppressDuplicates: Boolean = true,
    val saveTranslationHistory: Boolean = true,
    val privacyNoticeAccepted: Boolean = false,
    val themeMode: AppThemeMode = AppThemeMode.LIQUID_GLASS_DARK,
    val glassFrost: Float = 0.25f,
    val floatingButtonStyle: FloatingButtonStyle = FloatingButtonStyle.LIQUID_ORB,
    val floatingButtonAccentColor: Int = 0xFF38BDF8.toInt(),
    val overlayTextStyle: OverlayTextStyleConfig = OverlayTextStyleConfig()
)

@Serializable
data class StructuredAiTranslationPayload(
    val translation: String = "",
    val alternatives: List<String> = emptyList(),
    val detected_language: String = "auto",
    val tone_note: String = "",
    val preserved_terms: List<String> = emptyList(),
    val uncertain_meaning: Boolean = false
)
