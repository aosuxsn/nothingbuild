package com.aiscreentranslator.domain.live

import com.aiscreentranslator.data.ai.KeylessAiTranslator
import com.aiscreentranslator.data.ai.TranslationEngine
import com.aiscreentranslator.domain.model.AiConfig
import com.aiscreentranslator.domain.model.AiProviderType
import com.aiscreentranslator.domain.model.BoundingBoxRect
import com.aiscreentranslator.domain.model.OcrBlock
import com.aiscreentranslator.domain.model.OcrResult
import com.aiscreentranslator.domain.model.PerformanceMode
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TargetLanguage
import com.aiscreentranslator.domain.model.TranslatedOverlayBlock
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationResult
import com.aiscreentranslator.domain.model.TranslationStyle
import com.aiscreentranslator.domain.ocr.OcrPostProcessor
import com.aiscreentranslator.domain.translation.ContextMemoryManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ZeroFlickerAndHybridAiTest {

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    @Test
    fun inPlaceOverlayTracker_keepsStaticPatchesRockSolid_andDropsOnlyChangedPerimeterPatch() {
        val tracker = InPlaceOverlayTracker()
        val uiButtonBox = BoundingBoxRect(900, 500, 1020, 550)
        val comicBox = BoundingBoxRect(100, 100, 320, 160)

        val blocks = listOf(
            TranslatedOverlayBlock(1, "Episodes", "ตอน", uiButtonBox, 0.96f),
            TranslatedOverlayBlock(2, "工业糖精", "หวานเลี่ยน", comicBox, 0.95f)
        )
        assertTrue(tracker.mergeNewBlocks(blocks, emptySet(), nowMs = 1000L))
        assertEquals(2, tracker.size())
        assertTrue(tracker.hasPendingBaselines())

        val drawnRects = tracker.getDisplayBlocks().associate { it.id to it.boundingBox }
        // Baseline frame: solid dark gray (30,30,30) everywhere
        val darkGray = rgb(30, 30, 30)
        assertTrue(tracker.capturePendingBaselines(1200, 600, drawnRects) { _, _ -> darkGray })
        assertFalse(tracker.hasPendingBaselines())

        // Frame 2: completely static -> ZERO stale patches (zero flicker!)
        val staticCheck = tracker.detectStalePatches(1200, 600, nowMs = 2000L) { _, _ -> darkGray }
        assertTrue(staticCheck.staleKeys.isEmpty())

        // Frame 3: scene cuts bright white around comicBox (y < 250), while bottom UI button stays dark gray
        val brightWhite = rgb(240, 240, 240)
        val cutCheck = tracker.detectStalePatches(1200, 600, nowMs = 2200L) { _, y ->
            if (y < 250) brightWhite else darkGray
        }
        assertEquals(1, cutCheck.staleKeys.size)
        tracker.removePatches(cutCheck.staleKeys)
        assertEquals(1, tracker.size())
        assertEquals("ตอน", tracker.getDisplayBlocks().first().translatedText)
    }

    @Test
    fun inPlaceOverlayTracker_detectsSubtitleChangeInsideSolidBlackBarViaInteriorBleedSensor() {
        val tracker = InPlaceOverlayTracker()
        val subtitleBox = BoundingBoxRect(200, 500, 800, 560)
        val sub = TranslatedOverlayBlock(1, "就是有个黑粉", "ก็มีแอนตี้แฟน", subtitleBox, 0.95f)
        tracker.mergeNewBlocks(listOf(sub), emptySet(), nowMs = 1000L)

        val drawnRects = tracker.getDisplayBlocks().associate { it.id to it.boundingBox }
        val solidBlack = rgb(12, 12, 12)
        // Simulate 10% translucent bleed from bright yellow underlying subtitle strokes inside x=250..750
        val faintSubtitleBleed = rgb(38, 36, 22)

        tracker.capturePendingBaselines(1000, 600, drawnRects) { x, y ->
            if (x in 240..760 && y in 512..548 && (x / 10) % 2 == 0) faintSubtitleBleed else solidBlack
        }

        // Same subtitle still on screen at t=2000ms -> stays 100% rock solid
        val stillSame = tracker.detectStalePatches(1000, 600, nowMs = 2000L) { x, y ->
            if (x in 240..760 && y in 512..548 && (x / 10) % 2 == 0) faintSubtitleBleed else solidBlack
        }
        assertTrue(stillSame.staleKeys.isEmpty())

        // Subtitle disappears behind the opaque/90% patch while outer black bar stays 100% solid black!
        val disappeared = tracker.detectStalePatches(1000, 600, nowMs = 2100L) { _, _ -> solidBlack }
        assertEquals(1, disappeared.staleKeys.size)
    }

    @Test
    fun inPlaceOverlayTracker_applyRefinements_updatesTextAndMarksBaselinePending() {
        val tracker = InPlaceOverlayTracker()
        val box = BoundingBoxRect(100, 100, 400, 150)
        val block = TranslatedOverlayBlock(1, "这个黑粉太离谱了", "ผงสีดำนี้เกินไป", box, 0.94f)
        tracker.mergeNewBlocks(listOf(block), emptySet(), nowMs = 1000L)
        val drawn = tracker.getDisplayBlocks().associate { it.id to it.boundingBox }
        tracker.capturePendingBaselines(1000, 600, drawn) { _, _ -> rgb(20, 20, 20) }
        assertFalse(tracker.hasPendingBaselines())
        assertEquals(1, tracker.getUnrefinedBlocks().size)

        val hash = OcrPostProcessor.computeNormalizedHash("这个黑粉太离谱了")
        val updated = tracker.applyRefinements(mapOf(hash to "แอนตี้แฟนคนนี้เว่อร์เกินไปแล้ว"))
        assertTrue(updated)
        assertEquals("แอนตี้แฟนคนนี้เว่อร์เกินไปแล้ว", tracker.getDisplayBlocks().first().translatedText)
        // Must mark baselinePending=true so our own updated Thai glyphs don't falsely trigger interior stale drop!
        assertTrue(tracker.hasPendingBaselines())
        assertTrue(tracker.getUnrefinedBlocks().isEmpty())
    }

    @Test
    fun inPlaceOverlayTracker_detectsAdjacentWiderSubtitleCollision() {
        val tracker = InPlaceOverlayTracker()
        val narrowPatch = TranslatedOverlayBlock(1, "你好", "สวัสดี", BoundingBoxRect(400, 500, 550, 550), 0.95f)
        tracker.mergeNewBlocks(listOf(narrowPatch), emptySet(), nowMs = 1000L)

        val pokingOut = OcrBlock("世界太疯狂", BoundingBoxRect(555, 502, 700, 548), 0.92f, SourceLanguage.CHINESE_SIMPLIFIED)
        val colliding = tracker.findCollidingPatchKeys(listOf(pokingOut))
        assertEquals(1, colliding.size)
    }

    @Test
    fun keylessAiTranslatorAndHybridEngine_refinesBlocksAndPrefersRefinedCacheInZeroMs() = runTest {
        val mockAi = MockWebServer().apply { start() }
        try {
            mockAi.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "choices": [{
                        "message": {
                          "content": "<think>localizing naturally</think>\n[#0] แอนตี้แฟนคนนี้เว่อร์เกินไปแล้ว\n[#1] เบื่อแลคเต็มทีละ 555"
                        }
                      }]
                    }
                    """.trimIndent()
                )
            )

            val http = OkHttpClient()
            val keyless = KeylessAiTranslator(
                baseClient = http,
                endpoint = mockAi.url("/openai").toString(),
                model = "openai"
            )
            val engine = TranslationEngine(
                contextMemory = ContextMemoryManager(),
                okHttpClient = http,
                keylessAiTranslator = keyless
            )

            val blocks = listOf(
                OcrBlock("这个黑粉太离谱了", BoundingBoxRect(20, 400, 500, 450), 0.95f, SourceLanguage.CHINESE_SIMPLIFIED),
                OcrBlock("I'm so done with this lag lol", BoundingBoxRect(20, 470, 520, 520), 0.96f, SourceLanguage.ENGLISH)
            )
            val config = AiConfig(providerType = AiProviderType.OPENROUTER, demoModeEnabled = false)

            // Stage-2 refinement without ANY API key uses KeylessAiTranslator!
            val refined = engine.refineOverlayBlocksWithAi(
                blocks = blocks,
                sourceLanguage = SourceLanguage.AUTO,
                targetLanguage = TargetLanguage.THAI,
                style = TranslationStyle.NATURAL,
                gamingModeEnabled = false,
                config = config,
                apiKey = ""
            )
            assertEquals(1, mockAi.requestCount)
            assertEquals("แอนตี้แฟนคนนี้เว่อร์เกินไปแล้ว", refined[OcrPostProcessor.computeNormalizedHash("这个黑粉太离谱了")])
            assertEquals("เบื่อแลคเต็มทีละ 555", refined[OcrPostProcessor.computeNormalizedHash("I'm so done with this lag lol")])

            // Subsequent Fast-mode overlay lookup MUST return the AI-refined natural Thai in 0ms!
            val (cachedBlocks, outcome) = engine.translateBlocksForOverlay(
                blocks = blocks,
                sourceLanguage = SourceLanguage.AUTO,
                targetLanguage = TargetLanguage.THAI,
                style = TranslationStyle.NATURAL,
                gamingModeEnabled = false,
                config = config,
                apiKey = "",
                fastFreeEngineEnabled = true
            )
            assertTrue(outcome is TranslationOutcome.Success)
            val success = outcome as TranslationOutcome.Success
            assertTrue(success.result.fromCache)
            assertEquals("✨ AI Natural Cache", success.result.providerName)
            assertEquals("แอนตี้แฟนคนนี้เว่อร์เกินไปแล้ว", cachedBlocks[0].translatedText)
            assertEquals("เบื่อแลคเต็มทีละ 555", cachedBlocks[1].translatedText)
        } finally {
            mockAi.shutdown()
        }
    }

    @Test
    fun liveTranslationCoordinator_upgradesFastSubtitleInPlaceWithoutDuplicating() = runTest {
        val coordinator = LiveTranslationCoordinator(
            scope = this,
            translateAction = { req ->
                TranslationOutcome.Success(
                    TranslationResult(
                        originalText = req.text,
                        translatedText = "มีผงสีดำอยู่คนหนึ่ง",
                        detectedLanguage = SourceLanguage.CHINESE_SIMPLIFIED,
                        targetLanguage = TargetLanguage.THAI,
                        style = TranslationStyle.NATURAL,
                        providerName = "⚡ Fast Free Engine",
                        latencyMs = 45L
                    )
                )
            },
            refineAction = { _, _ -> "มีแอนตี้แฟนอยู่คนนึง" }
        )

        val ocr = OcrResult(
            blocks = listOf(OcrBlock("就是有个黑粉", BoundingBoxRect(100, 850, 700, 920), 0.95f, SourceLanguage.CHINESE_SIMPLIFIED)),
            fullOrderedText = "就是有个黑粉",
            detectedLanguage = SourceLanguage.CHINESE_SIMPLIFIED,
            averageConfidence = 0.95f,
            textHash = OcrPostProcessor.computeNormalizedHash("就是有个黑粉"),
            hasLowConfidenceSegments = false
        )

        coordinator.onOcrResult(
            ocrResult = ocr,
            sourceLanguage = SourceLanguage.AUTO,
            style = TranslationStyle.NATURAL,
            performanceMode = PerformanceMode.ULTRA_FAST,
            gamingModeEnabled = false,
            targetLanguage = TargetLanguage.THAI
        )
        advanceUntilIdle()

        // Must have ONLY 1 subtitle entry, upgraded in-place to the natural AI phrasing!
        assertEquals(1, coordinator.subtitles.value.size)
        assertEquals("มีแอนตี้แฟนอยู่คนนึง", coordinator.subtitles.value.first().translatedText)
    }

    @Test
    fun inPlaceOverlayTracker_ignoresBackgroundMotionOutsidePatch_zeroVideoFlicker() {
        val tracker = InPlaceOverlayTracker()
        val subtitleBox = BoundingBoxRect(200, 500, 700, 550)
        tracker.mergeNewBlocks(
            listOf(TranslatedOverlayBlock(1, "就是有个黑粉", "มีแอนตี้แฟนอยู่คนนึง", subtitleBox, 0.96f)),
            emptySet(),
            nowMs = 1000L
        )
        val drawn = tracker.getDisplayBlocks().associate { it.id to it.boundingBox }
        val baseColor = rgb(25, 25, 25)
        tracker.capturePendingBaselines(1000, 600, drawn) { _, _ -> baseColor }

        // Background OUTSIDE subtitleBox flashes bright white (anime character moving behind subtitle!)
        // while interior of subtitleBox stays unchanged -> MUST NOT drop patch (ZERO flicker!)
        val outsideMovedOnly = tracker.detectStalePatches(1000, 600, nowMs = 2000L) { x, y ->
            if (x in subtitleBox.left..subtitleBox.right && y in subtitleBox.top..subtitleBox.bottom) {
                baseColor
            } else {
                rgb(240, 240, 240)
            }
        }
        assertTrue(outsideMovedOnly.staleKeys.isEmpty())
    }

    @Test
    fun inPlaceOverlayTracker_scrollingMovesSentenceAtomically_neverDuplicatesText() {
        val tracker = InPlaceOverlayTracker()
        val origBox = BoundingBoxRect(60, 500, 620, 550)
        tracker.mergeNewBlocks(
            listOf(TranslatedOverlayBlock(1, "这个黑粉太离谱了", "แอนตี้แฟนคนนี้เว่อร์เกินไปแล้ว", origBox, 0.95f)),
            setOf(OcrPostProcessor.computeNormalizedHash("这个黑粉太离谱了")),
            nowMs = 1000L
        )
        assertEquals(1, tracker.size())

        // User scrolls up 140px -> same sentence appears at y=360 while old patch wasn't cleared yet
        val scrolledBox = BoundingBoxRect(60, 360, 620, 410)
        val changed = tracker.mergeNewBlocks(
            listOf(TranslatedOverlayBlock(2, "这个黑粉太离谱了", "ผงสีดำนี้เกินไป", scrolledBox, 0.95f)),
            emptySet(),
            nowMs = 1300L
        )
        assertTrue(changed)
        // Must have ONLY 1 patch (NO duplicate!) moved to y=360 AND preserving the AI-refined Thai!
        assertEquals(1, tracker.size())
        val active = tracker.getDisplayBlocks().first()
        assertEquals(360, active.boundingBox.top)
        assertEquals("แอนตี้แฟนคนนี้เว่อร์เกินไปแล้ว", active.translatedText)
    }

    @Test
    fun inPlaceOverlayTracker_allowsDistinctFarApartShortLabels_dedupsNearbyJitter() {
        val tracker = InPlaceOverlayTracker()
        // Two distinct "Reply" buttons 350px apart in a comment list -> both kept
        tracker.mergeNewBlocks(
            listOf(
                TranslatedOverlayBlock(1, "Reply", "ตอบกลับ", BoundingBoxRect(80, 300, 180, 340), 0.95f),
                TranslatedOverlayBlock(2, "Reply", "ตอบกลับ", BoundingBoxRect(80, 650, 180, 690), 0.95f)
            ),
            emptySet(),
            nowMs = 1000L
        )
        assertEquals(2, tracker.size())

        // Jittered duplicate near the first "Reply" -> must NOT add a 3rd copy!
        tracker.mergeNewBlocks(
            listOf(TranslatedOverlayBlock(3, "Reply", "ตอบกลับ", BoundingBoxRect(84, 306, 184, 346), 0.95f)),
            emptySet(),
            nowMs = 1200L
        )
        assertEquals(2, tracker.size())
    }

    @Test
    fun ocrPostProcessor_suppressesNestedPartialDuplicateBoxAndRepeatedLines() {
        val full = OcrBlock("就是有个黑粉【工业糖精】", BoundingBoxRect(300, 900, 900, 960), 0.94f, SourceLanguage.CHINESE_SIMPLIFIED)
        val partialNested = OcrBlock("【工业糖精】", BoundingBoxRect(660, 902, 898, 958), 0.88f, SourceLanguage.CHINESE_SIMPLIFIED)
        val repeatedLineBlock = OcrBlock("Hello world\nHello world", BoundingBoxRect(100, 200, 400, 260), 0.95f, SourceLanguage.ENGLISH)

        val result = OcrPostProcessor.processBlocks(listOf(full, partialNested, repeatedLineBlock))
        assertEquals(2, result.blocks.size)
        assertEquals("Hello world", result.blocks[0].text)
        assertEquals("就是有个黑粉【工业糖精】", result.blocks[1].text)
    }

    @Test
    fun liquidGlassRenderer_smoothMinMetaball_mergesCloseDropletsAndSeparatesFarDroplets() {
        // Two 60px-diameter droplets (radius=30) with centers 68px apart (8px gap) -> smin(k=36) fuses a liquid bridge (sd < 0)!
        val dCloseA = com.aiscreentranslator.service.overlay.LiquidGlassRenderer.sdRoundBox(34f, 0f, 0f, 0f, 30f, 30f, 30f)
        val dCloseB = com.aiscreentranslator.service.overlay.LiquidGlassRenderer.sdRoundBox(34f, 0f, 68f, 0f, 30f, 30f, 30f)
        assertTrue(dCloseA > 0f && dCloseB > 0f) // midpoint is strictly outside both individual circles
        val fusedBridgeSd = com.aiscreentranslator.service.overlay.LiquidGlassRenderer.smoothMin(dCloseA, dCloseB, 36f)
        assertTrue(fusedBridgeSd < 0f) // polynomial smooth-min creates a solid liquid neck between them!

        // Pull droplets 110px apart (50px gap) -> bridge snaps cleanly apart (sd > 0 at midpoint)!
        val dFarA = com.aiscreentranslator.service.overlay.LiquidGlassRenderer.sdRoundBox(55f, 0f, 0f, 0f, 30f, 30f, 30f)
        val dFarB = com.aiscreentranslator.service.overlay.LiquidGlassRenderer.sdRoundBox(55f, 0f, 110f, 0f, 30f, 30f, 30f)
        val separatedSd = com.aiscreentranslator.service.overlay.LiquidGlassRenderer.smoothMin(dFarA, dFarB, 36f)
        assertTrue(separatedSd > 0f)
    }

    @Test
    fun aiScreenAssistantEngine_cleansMarkdownLatexAndDetectsVisionModels() {
        val raw = """
            <think>internal reasoning</think>
            ### คำตอบ
            **คำตอบ: 9**
            - ขั้นที่ 1: \(3x + 7 = 22\)
            - ขั้นที่ 2: \(x = \frac{15}{3} = 5\) และ \(2 \times 5 - 1 = \sqrt{81} = 9\)
        """.trimIndent()
        val cleaned = com.aiscreentranslator.data.ai.AiScreenAssistantEngine.formatCleanReadableAnswer(raw)
        assertFalse(cleaned.contains("<think>"))
        assertFalse(cleaned.contains("**"))
        assertFalse(cleaned.contains("###"))
        assertFalse(cleaned.contains("\\("))
        assertTrue(cleaned.contains("คำตอบ: 9"))
        assertTrue(cleaned.contains("×"))
        assertTrue(cleaned.contains("√(81)"))
        assertTrue(cleaned.contains("• "))

        assertTrue(com.aiscreentranslator.data.ai.AiScreenAssistantEngine.isLikelyVisionModel("gemini-2.5-flash"))
        assertTrue(com.aiscreentranslator.data.ai.AiScreenAssistantEngine.isLikelyVisionModel("openai/gpt-4o-mini"))
        assertFalse(com.aiscreentranslator.data.ai.AiScreenAssistantEngine.isLikelyVisionModel("meta/muse-ember-1.1:free"))
    }

    @Test
    fun aiScreenAssistantEngine_answersViaKeylessAiWithoutApiKey() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"choices":[{"message":{"content":"**คำตอบ: 9**\n- เพราะ x = 5 ดังนั้น 2×5 - 1 = 9"}}]}""")
        )
        server.start()
        try {
            val engine = com.aiscreentranslator.data.ai.AiScreenAssistantEngine(
                baseClient = OkHttpClient(),
                keylessEndpoint = server.url("/openai").toString(),
                keylessModel = "openai"
            )
            val ans = engine.ask(
                question = "หาคำตอบให้หน่อย",
                screenOcrText = "If 3x + 7 = 22, what is 2x - 1?",
                screenImageBase64 = "FAKE_B64_IGNORED_BY_KEYLESS",
                history = listOf(com.aiscreentranslator.data.ai.AiScreenAssistantEngine.ChatTurn(true, "สวัสดี")),
                targetLanguage = TargetLanguage.THAI,
                config = AiConfig(),
                apiKey = ""
            )
            assertFalse(ans.isError)
            assertFalse(ans.usedVision)
            assertTrue(ans.providerLabel.contains("Free AI"))
            assertTrue(ans.answerText.contains("คำตอบ: 9"))
            assertFalse(ans.answerText.contains("**"))

            val reqBody = server.takeRequest().body.readUtf8()
            assertTrue(reqBody.contains("3x + 7 = 22"))
            assertFalse(reqBody.contains("FAKE_B64_IGNORED_BY_KEYLESS"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun aiScreenAssistantEngine_usesGeminiVisionAndFallsBackToTextOnRejection() = runTest {
        val server = MockWebServer()
        // First attempt (with inline_data JPEG) rejected -> must automatically retry text-only!
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"image rejected"}}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"candidates":[{"content":{"parts":[{"text":"คำตอบ: B (Tokyo)"}]}}]}""")
        )
        server.start()
        try {
            val engine = com.aiscreentranslator.data.ai.AiScreenAssistantEngine(
                baseClient = OkHttpClient(),
                keylessEndpoint = server.url("/unused").toString()
            )
            val ans = engine.ask(
                question = "ข้อไหนถูก?",
                screenOcrText = "Capital of Japan? A) Osaka B) Tokyo",
                screenImageBase64 = "TEST_JPEG_BASE64",
                targetLanguage = TargetLanguage.THAI,
                config = AiConfig(
                    providerType = AiProviderType.GEMINI,
                    endpoint = server.url("/v1beta/models").toString(),
                    modelName = "gemini-2.5-flash"
                ),
                apiKey = "DUMMY_TEST_KEY"
            )
            assertFalse(ans.isError)
            assertFalse(ans.usedVision)
            assertEquals("✨ Gemini AI", ans.providerLabel)
            assertEquals("คำตอบ: B (Tokyo)", ans.answerText)

            val firstReq = server.takeRequest().body.readUtf8()
            val secondReq = server.takeRequest().body.readUtf8()
            assertTrue(firstReq.contains("TEST_JPEG_BASE64"))
            assertFalse(secondReq.contains("TEST_JPEG_BASE64"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fastFreeTranslator_normalizesAllCapsAndMatchesUiLexiconAndResolvesAutoLang() {
        // ALL-CAPS English buttons must normalize to lowercase while preserving real gaming acronyms!
        assertEquals("settings", com.aiscreentranslator.data.ai.FastFreeTranslator.normalizeAllCapsForTranslation("SETTINGS"))
        assertEquals("play now HP VIP", com.aiscreentranslator.data.ai.FastFreeTranslator.normalizeAllCapsForTranslation("PLAY NOW HP VIP"))

        // Instant 0ms lexicon covers common English & Chinese UI words so they are NEVER left untranslated
        assertEquals("การตั้งค่า", com.aiscreentranslator.data.ai.FastFreeTranslator.exactThaiSlangLookup("SETTINGS"))
        assertEquals("กระเป๋า", com.aiscreentranslator.data.ai.FastFreeTranslator.exactThaiSlangLookup("Inventory"))
        assertEquals("การตั้งค่า", com.aiscreentranslator.data.ai.FastFreeTranslator.exactThaiSlangLookup("设置"))

        // AUTO mode uses `auto` for Latin & mixed scripts (preventing wrong `sl=en` on Indonesian/Spanish/mixed)
        assertEquals("auto", com.aiscreentranslator.data.ai.FastFreeTranslator.resolveGtxSourceLang("Selamat pagi", SourceLanguage.AUTO))
        assertEquals("auto", com.aiscreentranslator.data.ai.FastFreeTranslator.resolveGtxSourceLang("Boss 攻击 +50", SourceLanguage.AUTO))
        assertEquals("zh-CN", com.aiscreentranslator.data.ai.FastFreeTranslator.resolveGtxSourceLang("就是有个黑粉", SourceLanguage.AUTO))
        assertEquals("ja", com.aiscreentranslator.data.ai.FastFreeTranslator.resolveGtxSourceLang("こんにちは世界", SourceLanguage.AUTO))
    }

    @Test
    fun translationEngine_strictTargetLanguageGate_rejectsWrongLanguageOutputs() {
        // Target THAI: reject English output for Chinese input ("设置" -> "Settings" = WRONG LANGUAGE!)
        assertFalse(TranslationEngine.isAcceptableOverlayTranslation("设置", "Settings", TargetLanguage.THAI))
        // Target THAI: reject untranslated English word
        assertFalse(TranslationEngine.isAcceptableOverlayTranslation("Inventory", "Inventory", TargetLanguage.THAI))
        // Target THAI: accept valid Thai translation
        assertTrue(TranslationEngine.isAcceptableOverlayTranslation("设置", "การตั้งค่า", TargetLanguage.THAI))
        // Target ENGLISH: reject untranslated Thai/Chinese output
        assertFalse(TranslationEngine.isAcceptableOverlayTranslation("การตั้งค่า", "การตั้งค่า", TargetLanguage.ENGLISH))
        assertTrue(TranslationEngine.isAcceptableOverlayTranslation("การตั้งค่า", "Settings", TargetLanguage.ENGLISH))
        // Target CHINESE: reject pure English output
        assertFalse(TranslationEngine.isAcceptableOverlayTranslation("Settings", "Settings", TargetLanguage.CHINESE_SIMPLIFIED))
        assertTrue(TranslationEngine.isAcceptableOverlayTranslation("Settings", "设置", TargetLanguage.CHINESE_SIMPLIFIED))
    }

    @Test
    fun geminiCircleOverlay_computesTightCircleAndExpandsHorizontalUnderline() {
        val density = 3f
        // 1. Freehand circle loop around (200..500, 400..620)
        val circlePoints = listOf(
            350f to 400f, 490f to 450f, 500f to 540f, 420f to 620f,
            260f to 610f, 200f to 510f, 250f to 420f, 350f to 402f
        )
        val circleRect = com.aiscreentranslator.service.overlay.GeminiCircleOverlayView.computeCircledCropRect(
            points = circlePoints, screenWidth = 1080, screenHeight = 2400, density = density
        )
        assertTrue(circleRect != null)
        assertTrue(circleRect!!.left <= 200 && circleRect.right >= 500)
        assertTrue(circleRect.top <= 400 && circleRect.bottom >= 620)

        // 2. Horizontal underline beneath a math equation at y=800 (width=300px, height=8px) -> auto-expands upward!
        val underlinePoints = listOf(200f to 800f, 350f to 805f, 500f to 798f)
        val underlineRect = com.aiscreentranslator.service.overlay.GeminiCircleOverlayView.computeCircledCropRect(
            points = underlinePoints, screenWidth = 1080, screenHeight = 2400, density = density
        )
        assertTrue(underlineRect != null)
        assertTrue(underlineRect!!.top < 700) // expanded upward to capture the full line above the underline!
        assertTrue(underlineRect.bottom > 820)

        // 3. Tiny accidental tap (< 22dp) -> cancels cleanly (returns null)
        val tinyTap = listOf(300f to 300f, 308f to 305f)
        val tapRect = com.aiscreentranslator.service.overlay.GeminiCircleOverlayView.computeCircledCropRect(
            points = tinyTap, screenWidth = 1080, screenHeight = 2400, density = density
        )
        assertEquals(null, tapRect)
    }

    @Test
    fun inPlaceOverlayTracker_hysteresisSuppressesSingleFrameGlitch_andDropsStuckPatchOnSecondFrame() {
        val tracker = InPlaceOverlayTracker()
        val box = BoundingBoxRect(100, 300, 420, 350)
        tracker.mergeNewBlocks(
            listOf(TranslatedOverlayBlock(1, "Inventory", "กระเป๋า", box, 0.96f)),
            emptySet(),
            nowMs = 1000L
        )
        val drawn = tracker.getDisplayBlocks().associate { it.id to it.boundingBox }
        val baseDark = rgb(24, 24, 24)
        // Subtle dark-on-dark bleed shift (+10 luma = above INTERIOR_STRONG_LUMA_DELTA=8, below FAST=14)
        val subtleShift = rgb(34, 34, 34)
        tracker.capturePendingBaselines(1000, 800, drawn) { _, _ -> baseDark }

        // Frame 1: subtle 1-frame compression glitch -> MUST NOT drop (zero flicker!)
        val frame1 = tracker.detectStalePatches(1000, 800, nowMs = 1500L, nonPatchDiff = 0.02f) { _, _ -> subtleShift }
        assertTrue(frame1.staleKeys.isEmpty())

        // Frame 2 returns to baseline -> streak resets cleanly!
        val frame2Recovered = tracker.detectStalePatches(1000, 800, nowMs = 1650L, nonPatchDiff = 0.01f) { _, _ -> baseDark }
        assertTrue(frame2Recovered.staleKeys.isEmpty())

        // Frame 3: real dark-on-dark word disappears (1st confirmation frame -> streak=1, hold)
        val frame3 = tracker.detectStalePatches(1000, 800, nowMs = 1800L, nonPatchDiff = 0.03f) { _, _ -> subtleShift }
        assertTrue(frame3.staleKeys.isEmpty())

        // Frame 4: still shifted on 2nd consecutive frame -> DROPPED cleanly (zero stuck ghost words!)
        val frame4 = tracker.detectStalePatches(1000, 800, nowMs = 1950L, nonPatchDiff = 0.03f) { _, _ -> subtleShift }
        assertEquals(1, frame4.staleKeys.size)
        tracker.removePatches(frame4.staleKeys)
        assertEquals(0, tracker.size())

        // Scroll-backed perimeter drop: same 2-frame confirmation when user scrolls a feed
        val cardBox = BoundingBoxRect(80, 420, 360, 470)
        tracker.mergeNewBlocks(
            listOf(TranslatedOverlayBlock(2, "Recommended", "แนะนำ", cardBox, 0.95f)),
            emptySet(),
            nowMs = 2000L
        )
        val cardDrawn = tracker.getDisplayBlocks().associate { it.id to it.boundingBox }
        tracker.capturePendingBaselines(1000, 800, cardDrawn) { _, _ -> baseDark }
        val scrollBg = rgb(48, 48, 48) // +24 luma outside patch during scroll
        val scrollF1 = tracker.detectStalePatches(1000, 800, nowMs = 2300L, nonPatchDiff = 0.25f) { x, y ->
            if (x in cardBox.left..cardBox.right && y in cardBox.top..cardBox.bottom) baseDark else scrollBg
        }
        assertTrue(scrollF1.staleKeys.isEmpty())
        val scrollF2 = tracker.detectStalePatches(1000, 800, nowMs = 2450L, nonPatchDiff = 0.25f) { x, y ->
            if (x in cardBox.left..cardBox.right && y in cardBox.top..cardBox.bottom) baseDark else scrollBg
        }
        assertEquals(1, scrollF2.staleKeys.size)
        tracker.clear()

        // Short UI labels MUST NOT be sent to Stage-2 anonymous LLM, while real sentences ARE refined
        assertFalse(InPlaceOverlayTracker.isWorthAiRefining("Settings"))
        assertFalse(InPlaceOverlayTracker.isWorthAiRefining("AI Screen"))
        assertFalse(InPlaceOverlayTracker.isWorthAiRefining("设置"))
        assertTrue(InPlaceOverlayTracker.isWorthAiRefining("这个黑粉太离谱了"))
        assertTrue(InPlaceOverlayTracker.isWorthAiRefining("Why did you leave so early?"))

        // High-density screen support: tracker must comfortably hold >24 blocks (up to 60)
        val denseBlocks = (0 until 40).map { i ->
            val col = i % 4
            val row = i / 4
            val left = 20 + col * 240
            val top = 60 + row * 120
            TranslatedOverlayBlock(i + 1, "Item $i", "รายการ $i", BoundingBoxRect(left, top, left + 180, top + 40), 0.95f)
        }
        assertTrue(tracker.mergeNewBlocks(denseBlocks, emptySet(), nowMs = 3000L))
        assertEquals(40, tracker.size())
    }

    @Test
    fun translationEngine_isSafeAiRefinement_blocksHallucinationsAndTagLeakage() {
        // Valid natural Thai refinements pass
        assertTrue(TranslationEngine.isSafeAiRefinement("这个黑粉太离谱了", "แอนตี้แฟนคนนี้เว่อร์เกินไปแล้ว", TargetLanguage.THAI))
        assertTrue(TranslationEngine.isSafeAiRefinement("Why did you leave?", "ทำไมถึงเดินออกมาล่ะ?", TargetLanguage.THAI))

        // Block tag leakage, reasoning tags, and LLM meta-commentary
        assertFalse(TranslationEngine.isSafeAiRefinement("Settings", "[#1] การตั้งค่า", TargetLanguage.THAI))
        assertFalse(TranslationEngine.isSafeAiRefinement("Hello", "<think>hmm</think> สวัสดี", TargetLanguage.THAI))
        assertFalse(TranslationEngine.isSafeAiRefinement("Play", "คำแปล: เล่น", TargetLanguage.THAI))
        assertFalse(TranslationEngine.isSafeAiRefinement("Play", "หมายเหตุ: แปลว่าเล่นเกม", TargetLanguage.THAI))
        assertFalse(TranslationEngine.isSafeAiRefinement("Play", "Translation: เล่น", TargetLanguage.THAI))

        // Block multi-line paragraph explosion and runaway hallucinations for short inputs
        assertFalse(
            TranslationEngine.isSafeAiRefinement(
                "Save",
                "บันทึก\nใช้สำหรับจัดเก็บข้อมูล\nกดเพื่อยืนยัน",
                TargetLanguage.THAI
            )
        )
        assertFalse(
            TranslationEngine.isSafeAiRefinement(
                "Back",
                "ปุ่มย้อนกลับไปยังหน้าจอก่อนหน้านี้ที่คุณเปิดใช้งานค้างไว้ก่อนหน้านี้ในระบบแอปพลิเคชัน",
                TargetLanguage.THAI
            )
        )
    }

    @Test
    fun ocrPostProcessor_keepsValidAccentedWords_whileRejectingGibberish() {
        val cafe = OcrBlock("Café Menu", BoundingBoxRect(40, 100, 260, 145), 0.94f, SourceLanguage.ENGLISH)
        val pokemon = OcrBlock("Pokémon", BoundingBoxRect(40, 170, 240, 215), 0.93f, SourceLanguage.ENGLISH)
        val gibberish = OcrBlock("Ä3ß9xQ2mK", BoundingBoxRect(40, 240, 240, 285), 0.85f, SourceLanguage.ENGLISH)

        val result = OcrPostProcessor.processBlocks(listOf(cafe, pokemon, gibberish))
        assertEquals(2, result.blocks.size)
        assertEquals("Café Menu", result.blocks[0].text)
        assertEquals("Pokémon", result.blocks[1].text)
    }

    @Test
    fun inPlaceOverlayTracker_detectVerticalScroll_catchesHalfBlackWebtoonScroll_ignoresStaticAndSceneCut() {
        val grid = 24
        fun makeSig(lumaAt: (r: Int, c: Int) -> Int): com.aiscreentranslator.domain.capture.FrameChangeDetector.FrameSignature {
            val arr = ByteArray(grid * grid)
            for (r in 0 until grid) {
                for (c in 0 until grid) {
                    arr[r * grid + c] = lumaAt(r, c).coerceIn(0, 255).toByte()
                }
            }
            return com.aiscreentranslator.domain.capture.FrameChangeDetector.FrameSignature(1080, 2400, arr, 0.5f)
        }

        // Simulate a manhwa/webtoon page: top 12 rows have distinct comic artwork, bottom 12 rows are pure solid black!
        fun pageLuma(pageRow: Int, col: Int): Int {
            if (pageRow >= 14) return 0
            return ((pageRow * 47 + col * 29) % 180) + 40
        }

        val frameBefore = makeSig { r, c -> pageLuma(r, c) }
        val frameStatic = makeSig { r, c -> pageLuma(r, c) }
        val frameScrolledDown2Rows = makeSig { r, c -> pageLuma(r + 2, c) }
        val frameUnrelatedCut = makeSig { r, c -> if ((r + c) % 2 == 0) 210 else 25 }

        // Static screen -> NEVER scroll
        assertFalse(InPlaceOverlayTracker.detectVerticalScroll(frameBefore, frameStatic))
        // Vertical scroll of half-black webtoon -> MUST detect scroll cleanly so ghost words over black disappear!
        assertTrue(InPlaceOverlayTracker.detectVerticalScroll(frameBefore, frameScrolledDown2Rows))
        // Unrelated flash/cut -> NOT a vertical scroll
        assertFalse(InPlaceOverlayTracker.detectVerticalScroll(frameBefore, frameUnrelatedCut))
    }

    @Test
    fun translationEngine_rejectsGarbledThaiPlusAllCapsOcrLeftover_andCircleAllowsSmallWord() {
        // Garbled half-Thai + raw ALL-CAPS OCR typo leftover ("โวกลันVQUER") MUST be rejected so AI rescues it!
        assertFalse(TranslationEngine.isAcceptableOverlayTranslation("TOVQUER", "โวกลันVQUER", TargetLanguage.THAI))
        // Real Thai translation & valid gaming acronyms pass cleanly
        assertTrue(TranslationEngine.isAcceptableOverlayTranslation("TO CONQUER", "เพื่อพิชิต", TargetLanguage.THAI))
        assertTrue(TranslationEngine.isAcceptableOverlayTranslation("Restore HP", "ฟื้นฟูHP", TargetLanguage.THAI))
        assertTrue(TranslationEngine.isAcceptableOverlayTranslation("PLAY VIP", "เล่น VIP", TargetLanguage.THAI))

        // Small single-word circle (~18dp = 54px at density=3) MUST succeed now (14dp threshold)
        val smallWordCircle = listOf(100f to 200f, 154f to 210f, 130f to 238f, 100f to 202f)
        val smallRect = com.aiscreentranslator.service.overlay.GeminiCircleOverlayView.computeCircledCropRect(
            points = smallWordCircle, screenWidth = 1080, screenHeight = 2400, density = 3f
        )
        assertTrue(smallRect != null)
    }
}
