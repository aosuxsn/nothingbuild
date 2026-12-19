package com.aiscreentranslator.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.util.Base64
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.aiscreentranslator.AiScreenTranslatorApp
import com.aiscreentranslator.MainActivity
import com.aiscreentranslator.R
import com.aiscreentranslator.data.ai.AiScreenAssistantEngine
import com.aiscreentranslator.domain.capture.FrameChangeDetector
import java.io.ByteArrayOutputStream
import com.aiscreentranslator.domain.live.InPlaceOverlayTracker
import com.aiscreentranslator.domain.live.LiveTranslationCoordinator
import com.aiscreentranslator.domain.model.AppSettings
import com.aiscreentranslator.domain.model.BoundingBoxRect
import com.aiscreentranslator.domain.model.CaptureMode
import com.aiscreentranslator.domain.model.OverlayDisplayStyle
import com.aiscreentranslator.domain.model.ServiceStatus
import com.aiscreentranslator.domain.model.TranslatedOverlayBlock
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationOutcome
import com.aiscreentranslator.domain.model.TranslationRequest
import com.aiscreentranslator.service.overlay.FloatingOverlayController
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground Service managing MediaProjection screen capture, Floating Overlays,
 * Instant Translation (Full Screen & Area Selection), and Zero-Flicker Continuous Live Translation.
 */
class ScreenTranslatorForegroundService : Service() {

    /**
     * Safety net: an uncaught exception inside ANY service coroutine (OCR, network, overlay, ...) used to
     * propagate to the thread's uncaught-exception handler and kill the whole app ("app closes when I use it").
     * Now it is logged, the busy state is cleared and the user sees a small error card instead.
     */
    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, throwable ->
                Log.e(TAG, "Unhandled error in service coroutine (service kept alive)", throwable)
                runCatching {
                    app.container.runtimeState.setBusy(false)
                    overlayController.setBusy(false)
                    overlayController.showErrorCard(
                        TranslationError.InvalidInput(
                            "เกิดข้อผิดพลาดภายใน: ${throwable.localizedMessage ?: throwable.javaClass.simpleName} — ลองใหม่อีกครั้ง"
                        )
                    )
                }
            }
    )

    private lateinit var app: AiScreenTranslatorApp
    private lateinit var captureManager: ScreenCaptureManager
    private lateinit var overlayController: FloatingOverlayController
    private lateinit var liveCoordinator: LiveTranslationCoordinator

    private val inPlaceTracker = InPlaceOverlayTracker()
    private val trackerLock = Any()
    private val circleLock = Any()
    private var frozenCircleBitmap: Bitmap? = null
    @Volatile private var isCircleModeActive: Boolean = false

    private var settingsSnapshot: AppSettings = AppSettings()
    private var currentMode: CaptureMode = CaptureMode.INSTANT
    private var liveLoopJob: Job? = null
    private var instantJob: Job? = null
    private var aiRefineJob: Job? = null
    private var instantWatchJob: Job? = null
    private var askAiJob: Job? = null
    private var lastAskScreenText: String = ""
    private var lastAskImageBase64: String? = null
    private val askChatHistory = mutableListOf<com.aiscreentranslator.data.ai.AiScreenAssistantEngine.ChatTurn>()
    @Volatile private var lastCaptureW: Int = 0
    @Volatile private var lastCaptureH: Int = 0
    @Volatile private var configResetFlag: Boolean = false

    override fun onCreate() {
        super.onCreate()
        app = application as AiScreenTranslatorApp
        createNotificationChannel()

        captureManager = ScreenCaptureManager(
            context = this,
            onProjectionStopped = {
                serviceScope.launch {
                    stopAllAndShutdown("หยุดการจับภาพหน้าจอแล้ว")
                }
            },
            onProtectedContentDetected = { isProtected ->
                serviceScope.launch {
                    if (isProtected) {
                        app.container.runtimeState.updateServiceStatus(ServiceStatus.PROTECTED_SCREEN)
                        app.container.runtimeState.setProtectedScreenNotice(
                            "หน้าจอนี้ถูกป้องกันการจับภาพ (FLAG_SECURE) ระบบไม่สามารถอ่านข้อความจากหน้านี้ได้"
                        )
                        overlayController.showProtectedScreenNotice(true)
                    } else {
                        app.container.runtimeState.setProtectedScreenNotice(null)
                        overlayController.showProtectedScreenNotice(false)
                        if (captureManager.isRunning()) {
                            app.container.runtimeState.updateServiceStatus(
                                if (currentMode == CaptureMode.LIVE) ServiceStatus.ACTIVE_LIVE else ServiceStatus.ACTIVE_INSTANT
                            )
                        }
                    }
                }
            }
        )

        overlayController = FloatingOverlayController(
            context = this,
            callbacks = object : FloatingOverlayController.Callbacks {
                override fun onInstantTranslateClicked() {
                    triggerInstantTranslation(cropRect = null)
                }

                override fun onAreaSelected(rect: Rect) {
                    isCircleModeActive = false
                    triggerInstantTranslation(cropRect = rect)
                }

                override fun onAskAiScreenClicked() {
                    triggerAskAiFromScreen(cropRect = null)
                }

                override fun onAskAiAreaSelected(rect: Rect) {
                    isCircleModeActive = false
                    triggerAskAiFromScreen(cropRect = rect)
                }

                override fun onAskAiQuestionSubmitted(question: String) {
                    submitAskAiFollowUp(question)
                }

                override fun onAskAiRecaptureClicked() {
                    triggerAskAiFromScreen(cropRect = null)
                }

                override fun onPrepareCircleCapture(forAskAi: Boolean) {
                    prepareAndOpenCircleMode(forAskAi)
                }

                override fun onCircleCancelled() {
                    isCircleModeActive = false
                    clearFrozenCircleBitmap()
                }

                override fun onToggleLiveModeClicked() {
                    val next = if (currentMode == CaptureMode.LIVE) CaptureMode.INSTANT else CaptureMode.LIVE
                    switchCaptureMode(next)
                }

                override fun onToggleLivePauseClicked() {
                    val nextPaused = !liveCoordinator.isPaused.value
                    liveCoordinator.setPaused(nextPaused)
                    overlayController.setLivePaused(nextPaused)
                }

                override fun onRetranslateClicked(originalText: String) {
                    retranslateText(originalText)
                }

                override fun onClearContextClicked() {
                    app.container.contextMemory.clearContext()
                    liveCoordinator.clearSubtitles()
                }

                override fun onStopServiceClicked() {
                    stopAllAndShutdown(null)
                }
            }
        )

        liveCoordinator = LiveTranslationCoordinator(
            scope = serviceScope,
            translateAction = { request ->
                app.container.performTranslation(request, saveToHistoryIfEnabled = true)
            },
            refineAction = { originalText, detectedLanguage ->
                app.container.performAiRefinementForSubtitle(originalText, detectedLanguage)
            }
        )

        observeSettings()
        observeLiveCoordinator()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -1)
                val projectionData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
                }
                val modeName = intent.getStringExtra(EXTRA_MODE)
                val requestedMode = runCatching { CaptureMode.valueOf(modeName ?: "") }.getOrDefault(CaptureMode.INSTANT)
                val openAskAiImmediately = intent.getBooleanExtra(EXTRA_OPEN_ASK_AI, false)
                val openCircleAiImmediately = intent.getBooleanExtra(EXTRA_OPEN_CIRCLE_AI, false)

                // Android 8+ requires startForeground() right after startForegroundService() — do it FIRST, even if
                // we bail out below (otherwise: ForegroundServiceDidNotStartInTimeException crash).
                // Android 14/15/16 CRITICAL: MEDIA_PROJECTION type must be active BEFORE getMediaProjection().
                if (!startForegroundSafely(requestedMode)) {
                    stopAllAndShutdown("ไม่สามารถเริ่มบริการจับภาพหน้าจอได้ (ระบบปฏิเสธสิทธิ์บริการเบื้องหน้า)")
                    return START_NOT_STICKY
                }

                if (projectionData == null) {
                    stopAllAndShutdown("ไม่พบสิทธิ์การจับภาพหน้าจอ กรุณาอนุญาตใหม่อีกครั้ง")
                    return START_NOT_STICKY
                }

                val started = captureManager.start(resultCode, projectionData)
                if (!started) {
                    stopAllAndShutdown("ไม่สามารถเริ่มระบบจับภาพหน้าจอได้ กรุณาลองใหม่อีกครั้ง")
                    return START_NOT_STICKY
                }

                if (PermissionHelper.canDrawOverlays(this)) {
                    overlayController.showFloatingButton()
                }
                switchCaptureMode(requestedMode)
                if (openCircleAiImmediately) {
                    serviceScope.launch {
                        delay(420L) // wait for MainActivity to minimize cleanly before capturing clean screen!
                        prepareAndOpenCircleMode(forAskAi = true)
                    }
                } else if (openAskAiImmediately) {
                    serviceScope.launch {
                        delay(450L) // wait for MainActivity to move to background so we capture the target app!
                        triggerAskAiFromScreen(cropRect = null)
                    }
                }
            }

            ACTION_ASK_AI -> {
                if (captureManager.isRunning()) {
                    serviceScope.launch {
                        delay(350L)
                        triggerAskAiFromScreen(cropRect = null)
                    }
                }
            }

            ACTION_CIRCLE_ASK_AI -> {
                if (captureManager.isRunning()) {
                    serviceScope.launch {
                        delay(320L)
                        prepareAndOpenCircleMode(forAskAi = true)
                    }
                }
            }

            ACTION_TRANSLATE_NOW -> {
                if (captureManager.isRunning()) {
                    serviceScope.launch {
                        // Wait for the app to slide to the background so we translate the user's real screen,
                        // never our own Dashboard.
                        delay(450L)
                        triggerInstantTranslation(cropRect = null)
                    }
                } else {
                    Toast.makeText(this, "ยังไม่ได้เริ่มระบบแปล — กด \"เริ่มแปล\" ก่อน", Toast.LENGTH_SHORT).show()
                }
            }

            ACTION_SHOW_BUBBLE -> {
                if (!captureManager.isRunning()) {
                    Toast.makeText(this, "ยังไม่ได้เริ่มระบบแปล — กด \"เริ่มแปล\" ก่อน", Toast.LENGTH_SHORT).show()
                } else if (!PermissionHelper.canDrawOverlays(this)) {
                    Toast.makeText(this, "ต้องอนุญาตสิทธิ์ \"แสดงทับแอปอื่น\" ก่อน", Toast.LENGTH_LONG).show()
                } else {
                    overlayController.resetFloatingButton()
                }
            }

            ACTION_SWITCH_MODE -> {
                val modeName = intent.getStringExtra(EXTRA_MODE)
                val nextMode = runCatching { CaptureMode.valueOf(modeName ?: "") }.getOrDefault(CaptureMode.INSTANT)
                if (captureManager.isRunning()) {
                    switchCaptureMode(nextMode)
                }
            }

            ACTION_TOGGLE_LIVE -> {
                if (captureManager.isRunning()) {
                    val next = if (currentMode == CaptureMode.LIVE) CaptureMode.INSTANT else CaptureMode.LIVE
                    switchCaptureMode(next)
                }
            }

            ACTION_STOP -> {
                stopAllAndShutdown(null)
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        aiRefineJob?.cancel()
        instantWatchJob?.cancel()
        synchronized(trackerLock) { inPlaceTracker.clear() }
        configResetFlag = true
        captureManager.handleConfigurationChanged()
        overlayController.onConfigurationChanged()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        liveLoopJob?.cancel()
        instantJob?.cancel()
        aiRefineJob?.cancel()
        instantWatchJob?.cancel()
        askAiJob?.cancel()
        isCircleModeActive = false
        clearFrozenCircleBitmap()
        synchronized(trackerLock) { inPlaceTracker.clear() }
        overlayController.removeAllOverlays()
        captureManager.stop()
        app.container.runtimeState.updateServiceStatus(ServiceStatus.STOPPED)
        app.container.runtimeState.setBusy(false)
        app.container.runtimeState.setProtectedScreenNotice(null)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observeSettings() {
        serviceScope.launch {
            app.container.settingsRepository.settingsFlow.collectLatest { settings ->
                val prev = settingsSnapshot
                settingsSnapshot = settings
                overlayController.updateSettings(settings)
                if (prev.targetLanguage != settings.targetLanguage ||
                    prev.sourceLanguage != settings.sourceLanguage ||
                    prev.translationStyle != settings.translationStyle ||
                    prev.gamingModeEnabled != settings.gamingModeEnabled ||
                    prev.overlayDisplayStyle != settings.overlayDisplayStyle
                ) {
                    aiRefineJob?.cancel()
                    app.container.translationEngine.clearCache()
                    synchronized(trackerLock) { inPlaceTracker.clear() }
                    overlayController.clearInPlaceOverlay()
                    configResetFlag = true
                }
            }
        }
    }

    private fun observeLiveCoordinator() {
        serviceScope.launch {
            liveCoordinator.subtitles.collectLatest { items ->
                app.container.runtimeState.updateLiveSubtitles(items)
                overlayController.updateLiveSubtitles(items, liveCoordinator.lastError.value)
            }
        }
        serviceScope.launch {
            liveCoordinator.lastError.collectLatest { err ->
                overlayController.updateLiveSubtitles(liveCoordinator.subtitles.value, err)
            }
        }
    }

    private fun switchCaptureMode(mode: CaptureMode) {
        currentMode = mode
        app.container.runtimeState.updateCaptureMode(mode)
        app.container.runtimeState.updateServiceStatus(
            if (mode == CaptureMode.LIVE) ServiceStatus.ACTIVE_LIVE else ServiceStatus.ACTIVE_INSTANT
        )
        overlayController.updateMode(mode)
        updateNotification(mode)

        liveLoopJob?.cancel()
        aiRefineJob?.cancel()
        instantWatchJob?.cancel()
        synchronized(trackerLock) { inPlaceTracker.clear() }
        configResetFlag = true
        if (mode == CaptureMode.LIVE) {
            liveCoordinator.reset()
            liveCoordinator.setPaused(false)
            overlayController.setLivePaused(false)
            startLiveTranslationLoop()
        } else {
            liveCoordinator.reset()
        }
    }

    private fun triggerInstantTranslation(cropRect: Rect?, allowRetry: Boolean = true) {
        instantJob?.cancel()
        aiRefineJob?.cancel()
        instantWatchJob?.cancel()
        instantJob = serviceScope.launch {
            if (!captureManager.isRunning()) {
                overlayController.showErrorCard(
                    TranslationError.InvalidInput("ระบบจับภาพหน้าจอหยุดทำงานแล้ว กรุณากดเริ่มแปลใหม่")
                )
                return@launch
            }

            app.container.runtimeState.setBusy(true)
            overlayController.setBusy(true)

            // NEVER hide the floating button! For circled regions, reuse our pre-captured clean screen bitmap (0% scrim!)
            val excludeRects = overlayController.getOverlayExclusionRects()
            val preCapturedBmp = if (cropRect != null) takeFrozenCircleBitmap() else null
            val captured: ScreenCaptureManager.CapturedFrame? = if (preCapturedBmp != null) {
                ScreenCaptureManager.CapturedFrame(
                    bitmap = preCapturedBmp,
                    signature = FrameChangeDetector.FrameSignature(preCapturedBmp.width, preCapturedBmp.height, ByteArray(0), 1.0f),
                    isLikelyProtected = false
                )
            } else {
                if (overlayController.hasInPlaceBlocks()) {
                    synchronized(trackerLock) { inPlaceTracker.clear() }
                    overlayController.clearInPlaceOverlay()
                    delay(32L)
                }
                captureManager.captureLatestFrame(allowCachedFallback = true)
            }

            if (captured == null) {
                app.container.runtimeState.setBusy(false)
                overlayController.setBusy(false)
                overlayController.showErrorCard(
                    TranslationError.InvalidInput("ไม่สามารถจับภาพหน้าจอได้ หรือหน้าจอถูกป้องกันด้วย FLAG_SECURE")
                )
                return@launch
            }

            try {
                if (captured.isLikelyProtected) {
                    overlayController.showProtectedScreenNotice(true)
                    overlayController.showErrorCard(
                        TranslationError.InvalidInput("ตรวจพบหน้าจอที่ถูกป้องกัน (FLAG_SECURE) ไม่สามารถอ่านข้อความได้")
                    )
                    return@launch
                }

                val isFastProfile = settingsSnapshot.performanceMode == com.aiscreentranslator.domain.model.PerformanceMode.ULTRA_FAST ||
                    settingsSnapshot.performanceMode == com.aiscreentranslator.domain.model.PerformanceMode.PERFORMANCE

                val ocrResult = app.container.ocrEngine.recognize(
                    bitmap = captured.bitmap,
                    sourceLanguage = settingsSnapshot.sourceLanguage,
                    cropRect = cropRect,
                    smallTextBoost = settingsSnapshot.ocrSmallTextBoost,
                    minConfidence = settingsSnapshot.ocrMinConfidence,
                    suppressDuplicates = settingsSnapshot.ocrSuppressDuplicates,
                    fastMode = isFastProfile && cropRect == null,
                    excludeRects = if (cropRect == null) excludeRects else emptyList()
                )

                if (ocrResult.isEmpty) {
                    val msg = ocrResult.lowConfidenceWarning
                        ?: "ไม่พบข้อความบนหน้าจอ ลองใช้นิ้ววงกลมครอบบริเวณข้อความโดยตรง"
                    overlayController.showErrorCard(TranslationError.InvalidInput(msg))
                    return@launch
                }

                if (settingsSnapshot.overlayDisplayStyle == OverlayDisplayStyle.IN_PLACE_OVERLAY) {
                    val (overlayBlocks, outcome) = app.container.performBatchOverlayTranslation(
                        blocks = ocrResult.blocks,
                        detectedLanguage = ocrResult.detectedLanguage
                    )
                    when (outcome) {
                        is TranslationOutcome.Success -> {
                            if (overlayBlocks.isNotEmpty()) {
                                val w = captured.bitmap.width
                                val h = captured.bitmap.height
                                lastCaptureW = w
                                lastCaptureH = h
                                // The page may have scrolled / changed while OCR + translation were running: never stamp
                                // text on the position the old text used to have (circled areas use a frozen shot: skip).
                                val (freshBlocks, pageMovedMeanwhile) = if (cropRect == null && preCapturedBmp == null) {
                                    dropBlocksStaleSinceOcr(captured.bitmap, captured.signature, overlayBlocks)
                                } else {
                                    overlayBlocks to false
                                }
                                if (freshBlocks.isEmpty()) {
                                    synchronized(trackerLock) { inPlaceTracker.clear() }
                                    if (pageMovedMeanwhile && allowRetry) {
                                        // The page scrolled while we were translating: wait for it to hold still, then
                                        // translate what is on screen NOW (one automatic retry; a new tap cancels it).
                                        instantJob = serviceScope.launch {
                                            delay(320L)
                                            triggerInstantTranslation(null, allowRetry = false)
                                        }
                                    }
                                    return@launch
                                }
                                val refinedHashes = app.container.getRefinedHashes(
                                    freshBlocks.map { it.originalText },
                                    settingsSnapshot
                                )
                                val stampedBlocks = synchronized(trackerLock) {
                                    inPlaceTracker.clear()
                                    inPlaceTracker.mergeNewBlocks(freshBlocks, refinedHashes, System.currentTimeMillis())
                                    inPlaceTracker.getDisplayBlocks()
                                }
                                overlayController.showInPlaceOverlay(
                                    blocks = stampedBlocks,
                                    captureWidth = w,
                                    captureHeight = h
                                )
                                // Watch the page: scrolling / changing it must remove these patches again.
                                if (cropRect == null && captured.signature.hasFineGrid) {
                                    startInstantPatchWatcher(captured.signature)
                                }
                                // Stage-2: upgrade fast overlay into natural AI smoothly in background!
                                if (settingsSnapshot.fastFreeEngineEnabled) {
                                    scheduleOverlayAiRefinement(w, h)
                                }
                            } else {
                                overlayController.showTranslationResultCard(outcome.result)
                            }
                        }
                        is TranslationOutcome.Failure -> overlayController.showErrorCard(outcome.error)
                    }
                } else {
                    val style = if (settingsSnapshot.gamingModeEnabled) {
                        com.aiscreentranslator.domain.model.TranslationStyle.GAMING
                    } else {
                        settingsSnapshot.translationStyle
                    }

                    val request = TranslationRequest(
                        text = ocrResult.fullOrderedText,
                        sourceLanguageHint = if (settingsSnapshot.sourceLanguage == com.aiscreentranslator.domain.model.SourceLanguage.AUTO) {
                            ocrResult.detectedLanguage
                        } else {
                            settingsSnapshot.sourceLanguage
                        },
                        targetLanguage = settingsSnapshot.targetLanguage,
                        style = style,
                        gamingModeEnabled = settingsSnapshot.gamingModeEnabled,
                        ocrHasLowConfidence = ocrResult.hasLowConfidenceSegments,
                        requestAlternatives = true
                    )

                    when (val outcome = app.container.performTranslation(request)) {
                        is TranslationOutcome.Success -> overlayController.showTranslationResultCard(outcome.result)
                        is TranslationOutcome.Failure -> overlayController.showErrorCard(outcome.error)
                    }
                }
            } finally {
                if (!captured.bitmap.isRecycled) {
                    captured.bitmap.recycle()
                }
                app.container.runtimeState.setBusy(false)
                overlayController.setBusy(false)
            }
        }
    }

    private fun retranslateText(originalText: String) {
        instantJob?.cancel()
        instantJob = serviceScope.launch {
            app.container.runtimeState.setBusy(true)
            overlayController.setBusy(true)
            try {
                val request = TranslationRequest(
                    text = originalText,
                    sourceLanguageHint = settingsSnapshot.sourceLanguage,
                    targetLanguage = settingsSnapshot.targetLanguage,
                    style = settingsSnapshot.translationStyle,
                    gamingModeEnabled = settingsSnapshot.gamingModeEnabled,
                    forceBypassCache = true,
                    requestAlternatives = true
                )
                when (val outcome = app.container.performTranslation(request)) {
                    is TranslationOutcome.Success -> overlayController.showTranslationResultCard(outcome.result)
                    is TranslationOutcome.Failure -> overlayController.showErrorCard(outcome.error)
                }
            } finally {
                app.container.runtimeState.setBusy(false)
                overlayController.setBusy(false)
            }
        }
    }

    /**
     * ZERO-FLICKER Sub-Second ("วิ ต่อ วิ") Continuous Always-On Live Translation Loop!
     * - NEVER hides overlays (floating bubble, subtitle bar, or active in-place patches NEVER blink!)
     * - Uses 2-frame hysteresis confirmation in `InPlaceOverlayTracker` + scroll-perimeter sensors so
     *   video animations NEVER cause blinking while page scrolls & app switches cleanly drop every stuck word!
     */
    private fun startLiveTranslationLoop() {
        liveLoopJob?.cancel()
        liveLoopJob = serviceScope.launch(Dispatchers.Default) {
            // Self-healing: an unexpected error inside one pass restarts the loop instead of killing the app.
            while (isActive && captureManager.isRunning() && currentMode == CaptureMode.LIVE) {
                try {
                    runLiveTranslationLoop()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.e(TAG, "Live translation loop error — restarting loop", t)
                    delay(800L)
                }
            }
        }
    }

    private suspend fun runLiveTranslationLoop() {
            var lastNonPatchSig: FrameChangeDetector.FrameSignature? = null
            var prevFrameSig: FrameChangeDetector.FrameSignature? = null
            var lastScrollMs = 0L
            var firstPass = true
            var lastEmptyRescanMs = 0L
            var highGlobalDiffStreak = 0

            while (currentCoroutineContext().isActive && captureManager.isRunning() && currentMode == CaptureMode.LIVE) {
                val perfMode = settingsSnapshot.performanceMode
                val isFast = perfMode == com.aiscreentranslator.domain.model.PerformanceMode.ULTRA_FAST ||
                    perfMode == com.aiscreentranslator.domain.model.PerformanceMode.PERFORMANCE
                val isInPlace = settingsSnapshot.overlayDisplayStyle == OverlayDisplayStyle.IN_PLACE_OVERLAY

                if (configResetFlag) {
                    configResetFlag = false
                    firstPass = true
                    lastNonPatchSig = null
                    prevFrameSig = null
                    lastScrollMs = 0L
                    highGlobalDiffStreak = 0
                    synchronized(trackerLock) { inPlaceTracker.clear() }
                }

                if (!liveCoordinator.isPaused.value) {
                    // Circle-to-Search Guard: NEVER capture or draw live overlays while user is circling!
                    if (isCircleModeActive) {
                        delay(140L)
                        continue
                    }

                    // Own-App Foreground Guard: NEVER capture or stamp overlays over our own Dashboard/Settings UI!
                    if (app.container.runtimeState.isOwnAppForeground.value) {
                        val hadPatches = synchronized(trackerLock) {
                            val nonEmpty = !inPlaceTracker.isEmpty()
                            inPlaceTracker.clear()
                            nonEmpty
                        }
                        if (hadPatches || overlayController.hasInPlaceBlocks()) {
                            overlayController.clearInPlaceOverlay()
                        }
                        firstPass = true
                        lastNonPatchSig = null
                        prevFrameSig = null
                        highGlobalDiffStreak = 0
                        delay(220L)
                        continue
                    }

                    if (isInPlace) {
                        val needsBaseline = synchronized(trackerLock) { inPlaceTracker.hasPendingBaselines() }
                        // Wait for onDraw + 1 SurfaceFlinger vsync BEFORE pulling the ImageReader frame
                        // so we NEVER waste the freshly composited frame on a static screen!
                        if (needsBaseline && !overlayController.isInPlaceRenderSettled(36L)) {
                            delay(24L)
                            continue
                        }

                        val frame = captureManager.captureLatestFrame(allowCachedFallback = firstPass || needsBaseline)
                        if (frame != null) {
                            var skipDelay = false
                            try {
                                if (!frame.isLikelyProtected) {
                                    val bmp = frame.bitmap
                                    val w = bmp.width
                                    val h = bmp.height
                                    lastCaptureW = w
                                    lastCaptureH = h

                                    val nowMs = System.currentTimeMillis()
                                    val uiExcludeRects = withContext(Dispatchers.Main.immediate) {
                                        overlayController.getOverlayExclusionRects()
                                    }
                                    val uiExcludeBboxes = uiExcludeRects.map {
                                        BoundingBoxRect(it.left, it.top, it.right, it.bottom)
                                    }

                                    // 0. PAGE-SCROLL GUARD — runs on EVERY frame (while the tracker is empty, while baselines are
                                    // pending, and while scanning). Compares against the previous frame AND the last baseline so
                                    // slow drags are caught too. Our own patches / floating UI are ignored by the comparison.
                                    // A scrolled page drops every patch at once (they would sit on the OLD text position) and
                                    // OCR waits until the page has held still, so we never translate a half-scrolled frame.
                                    val previousSig = prevFrameSig
                                    val baselineSig = lastNonPatchSig
                                    val scrolledNow = synchronized(trackerLock) {
                                        inPlaceTracker.detectScrollOutsidePatches(previousSig, frame.signature, uiExcludeBboxes) ||
                                            (baselineSig != null && baselineSig !== previousSig &&
                                                inPlaceTracker.detectScrollOutsidePatches(baselineSig, frame.signature, uiExcludeBboxes))
                                    }
                                    prevFrameSig = frame.signature

                                    if (scrolledNow) {
                                        lastScrollMs = nowMs
                                        val hadPatches = synchronized(trackerLock) {
                                            val nonEmpty = !inPlaceTracker.isEmpty()
                                            inPlaceTracker.clear()
                                            nonEmpty
                                        }
                                        if (hadPatches || overlayController.hasInPlaceBlocks()) {
                                            overlayController.clearInPlaceOverlay()
                                        }
                                        firstPass = true
                                        lastNonPatchSig = null
                                        highGlobalDiffStreak = 0
                                    } else if (nowMs - lastScrollMs < SCROLL_SETTLE_MS) {
                                        // Page only just stopped moving: wait until it holds still before baselining / OCR.
                                    } else if (needsBaseline) {
                                        // 1. Capture interior+perimeter baselines right after onDraw + 1 vsync settled!
                                        val drawnMap = overlayController.getInPlaceDrawnRectsInCapture()
                                        synchronized(trackerLock) {
                                            inPlaceTracker.capturePendingBaselines(w, h, drawnMap) { x, y ->
                                                bmp.getPixel(x, y)
                                            }
                                        }
                                        lastNonPatchSig = frame.signature
                                        highGlobalDiffStreak = 0
                                    } else {
                                        val nonPatchDiff = synchronized(trackerLock) {
                                            inPlaceTracker.computeNonPatchFrameDiff(
                                                previous = lastNonPatchSig,
                                                current = frame.signature,
                                                extraExcludeRects = uiExcludeBboxes
                                            )
                                        }
                                        val trackerSize = synchronized(trackerLock) { inPlaceTracker.size() }

                                        // 2. Detect patches whose underlying text genuinely changed or scrolled away (with 2-frame anti-flicker hysteresis!)
                                        val staleResult = synchronized(trackerLock) {
                                            inPlaceTracker.detectStalePatches(w, h, nowMs, nonPatchDiff) { x, y ->
                                                bmp.getPixel(x, y)
                                            }
                                        }

                                        // Chat / web text only leaves the screen when the PAGE changes, so a big page-wide change
                                        // drops it sooner (and even one patch is enough). Video subtitles keep the strict rule
                                        // (>= 2 patches, huge diff) so playing video never blinks them away.
                                        val documentLike = synchronized(trackerLock) { inPlaceTracker.isDocumentLike() }
                                        val bigChangeDiff = if (documentLike) DOC_BIG_CHANGE_DIFF else VIDEO_BIG_CHANGE_DIFF
                                        val bigChangeMinPatches = if (documentLike) 1 else 2
                                        if (trackerSize >= bigChangeMinPatches && lastNonPatchSig != null && nonPatchDiff >= bigChangeDiff) {
                                            highGlobalDiffStreak++
                                        } else {
                                            highGlobalDiffStreak = 0
                                        }

                                        // Confirmed App-Switch / Scene-Change Ghost-Box Killer (ZERO video flicker!)
                                        val isGlobalAppSwitch = trackerSize > 0 && lastNonPatchSig != null && (
                                            staleResult.hadMajorSceneChange ||
                                                highGlobalDiffStreak >= 2 ||
                                                (nonPatchDiff >= 0.34f && staleResult.staleKeys.isNotEmpty())
                                            )

                                        if (isGlobalAppSwitch) {
                                            highGlobalDiffStreak = 0
                                            synchronized(trackerLock) { inPlaceTracker.clear() }
                                            overlayController.clearInPlaceOverlay()
                                            delay(30L)
                                            firstPass = true
                                            lastNonPatchSig = null
                                            skipDelay = true
                                        } else if (staleResult.staleKeys.isNotEmpty()) {
                                            val remaining = synchronized(trackerLock) {
                                                inPlaceTracker.removePatches(staleResult.staleKeys)
                                                inPlaceTracker.getDisplayBlocks()
                                            }
                                            if (remaining.isEmpty()) {
                                                overlayController.clearInPlaceOverlay()
                                            } else {
                                                overlayController.showInPlaceOverlay(remaining, w, h)
                                            }
                                            // Wait 1 short render frame (~30ms) so SurfaceFlinger exposes only those removed regions
                                            delay(30L)
                                            firstPass = true
                                            lastNonPatchSig = null
                                            skipDelay = true
                                        } else {
                                            // 3. Check if uncovered areas changed -> OCR ONLY uncovered areas (ZERO hiding!)
                                            val isTrackerEmpty = trackerSize == 0
                                            val shouldScan = firstPass ||
                                                nonPatchDiff >= perfMode.visualDiffThreshold ||
                                                (isTrackerEmpty && nowMs - lastEmptyRescanMs >= 650L)

                                            if (shouldScan) {
                                                firstPass = false
                                                lastEmptyRescanMs = nowMs
                                                lastNonPatchSig = frame.signature

                                                val patchExcludeRects = synchronized(trackerLock) {
                                                    inPlaceTracker.getExclusionRects(padPx = 6).map {
                                                        Rect(it.left, it.top, it.right, it.bottom)
                                                    }
                                                }
                                                val allExclusions = uiExcludeRects + patchExcludeRects

                                                val ocrResult = app.container.ocrEngine.recognize(
                                                    bitmap = bmp,
                                                    sourceLanguage = settingsSnapshot.sourceLanguage,
                                                    cropRect = null,
                                                    smallTextBoost = settingsSnapshot.ocrSmallTextBoost,
                                                    minConfidence = settingsSnapshot.ocrMinConfidence,
                                                    suppressDuplicates = settingsSnapshot.ocrSuppressDuplicates,
                                                    fastMode = isFast,
                                                    excludeRects = allExclusions
                                                )

                                                if (!ocrResult.isEmpty) {
                                                    // If new text pokes out adjacent to an old patch (e.g. wider subtitle), drop that old patch cleanly
                                                    val colliding = synchronized(trackerLock) {
                                                        inPlaceTracker.findCollidingPatchKeys(ocrResult.blocks)
                                                    }
                                                    if (colliding.isNotEmpty()) {
                                                        val remaining = synchronized(trackerLock) {
                                                            inPlaceTracker.removePatches(colliding)
                                                            inPlaceTracker.getDisplayBlocks()
                                                        }
                                                        if (remaining.isEmpty()) {
                                                            overlayController.clearInPlaceOverlay()
                                                        } else {
                                                            overlayController.showInPlaceOverlay(remaining, w, h)
                                                        }
                                                        delay(30L)
                                                        firstPass = true
                                                        skipDelay = true
                                                    } else {
                                                        val (rawOverlayBlocks, outcome) = app.container.performBatchOverlayTranslation(
                                                            blocks = ocrResult.blocks,
                                                            detectedLanguage = ocrResult.detectedLanguage,
                                                            saveToHistoryIfEnabled = !isFast
                                                        )
                                                        // OCR + translation can take a while. If the page moved or changed in the
                                                        // meantime, stamping the result would put text on the OLD position, so drop
                                                        // whatever no longer matches the screen and scan again once it settles.
                                                        val (overlayBlocks, changedMeanwhile) =
                                                            dropBlocksStaleSinceOcr(bmp, frame.signature, rawOverlayBlocks)
                                                        if (changedMeanwhile) {
                                                            firstPass = true
                                                            lastNonPatchSig = null
                                                            if (overlayBlocks.isEmpty() && rawOverlayBlocks.isNotEmpty()) {
                                                                lastScrollMs = System.currentTimeMillis()
                                                            }
                                                        }
                                                        when (outcome) {
                                                            is TranslationOutcome.Success -> {
                                                                if (overlayBlocks.isNotEmpty()) {
                                                                    val refinedHashes = app.container.getRefinedHashes(
                                                                        overlayBlocks.map { it.originalText },
                                                                        settingsSnapshot
                                                                    )
                                                                    val mergedBlocks = synchronized(trackerLock) {
                                                                        if (inPlaceTracker.mergeNewBlocks(overlayBlocks, refinedHashes, System.currentTimeMillis())) {
                                                                            inPlaceTracker.getDisplayBlocks()
                                                                        } else {
                                                                            null
                                                                        }
                                                                    }
                                                                    if (mergedBlocks != null) {
                                                                        overlayController.showInPlaceOverlay(mergedBlocks, w, h)
                                                                        delay(35L)
                                                                        skipDelay = true
                                                                        if (settingsSnapshot.fastFreeEngineEnabled) {
                                                                            scheduleOverlayAiRefinement(w, h)
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                            is TranslationOutcome.Failure -> {
                                                                if (overlayBlocks.isNotEmpty()) {
                                                                    val mergedBlocks = synchronized(trackerLock) {
                                                                        if (inPlaceTracker.mergeNewBlocks(overlayBlocks, emptySet(), System.currentTimeMillis())) {
                                                                            inPlaceTracker.getDisplayBlocks()
                                                                        } else {
                                                                            null
                                                                        }
                                                                    }
                                                                    if (mergedBlocks != null) {
                                                                        overlayController.showInPlaceOverlay(mergedBlocks, w, h)
                                                                        delay(35L)
                                                                        skipDelay = true
                                                                    }
                                                                } else if (synchronized(trackerLock) { inPlaceTracker.isEmpty() }) {
                                                                    overlayController.showErrorCard(outcome.error)
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } finally {
                                if (!frame.bitmap.isRecycled) frame.bitmap.recycle()
                            }
                            if (skipDelay) continue
                        }
                    } else {
                        // SPOKEN SUBTITLE BAR MODE — ZERO HIDING, ZERO FLICKER!
                        // Subtitle bar sits cleanly above the 78%-98% landscape spoken-subtitle strip and is excluded via excludeRects.
                        val frame = captureManager.captureLatestFrame(allowCachedFallback = firstPass)
                        if (frame != null) {
                            try {
                                val shouldScan = firstPass ||
                                    (!frame.isLikelyProtected && liveCoordinator.shouldRunOcrForFrame(frame.signature, perfMode))
                                if (shouldScan && !frame.isLikelyProtected) {
                                    firstPass = false
                                    val excludeRects = withContext(Dispatchers.Main.immediate) {
                                        overlayController.getOverlayExclusionRects()
                                    }
                                    val w = frame.bitmap.width
                                    val h = frame.bitmap.height
                                    val isLandscape = w > h
                                    // Target the spoken dialogue subtitle strip at the bottom of video/anime/games!
                                    val subtitleCrop = if (isLandscape) {
                                        Rect((w * 0.08f).toInt(), (h * 0.78f).toInt(), (w * 0.92f).toInt(), (h * 0.98f).toInt())
                                    } else {
                                        Rect((w * 0.05f).toInt(), (h * 0.62f).toInt(), (w * 0.95f).toInt(), (h * 0.92f).toInt())
                                    }

                                    val ocrResult = app.container.ocrEngine.recognize(
                                        bitmap = frame.bitmap,
                                        sourceLanguage = settingsSnapshot.sourceLanguage,
                                        cropRect = subtitleCrop,
                                        smallTextBoost = false,
                                        minConfidence = settingsSnapshot.ocrMinConfidence,
                                        suppressDuplicates = settingsSnapshot.ocrSuppressDuplicates,
                                        fastMode = isFast,
                                        excludeRects = excludeRects
                                    )

                                    if (!ocrResult.isEmpty) {
                                        val style = if (settingsSnapshot.gamingModeEnabled) {
                                            com.aiscreentranslator.domain.model.TranslationStyle.GAMING
                                        } else {
                                            settingsSnapshot.translationStyle
                                        }
                                        liveCoordinator.onOcrResult(
                                            ocrResult = ocrResult,
                                            sourceLanguage = settingsSnapshot.sourceLanguage,
                                            style = style,
                                            performanceMode = perfMode,
                                            gamingModeEnabled = settingsSnapshot.gamingModeEnabled,
                                            targetLanguage = settingsSnapshot.targetLanguage
                                        )
                                    }
                                }
                            } finally {
                                if (!frame.bitmap.isRecycled) frame.bitmap.recycle()
                            }
                        }
                    }
                }

                delay(perfMode.frameIntervalMs)
            }
    }

    /**
     * OCR + translation take 100 ms to several seconds. If the page scrolled or changed meanwhile, drawing the result would
     * stamp translated text at the position the old text USED to have. This re-captures the screen and compares it with the
     * frame the OCR ran on:
     *  - no newer frame            -> the screen did not change, keep everything
     *  - different size / coherent vertical scroll -> drop everything
     *  - otherwise, per block on a flat background: drop it when the pixels under it changed
     *    (blocks over video / artwork are kept: their background is expected to move).
     * Returns the blocks that still match the screen and whether anything was dropped.
     */
    private suspend fun dropBlocksStaleSinceOcr(
        ocrBitmap: Bitmap,
        ocrSignature: FrameChangeDetector.FrameSignature,
        blocks: List<TranslatedOverlayBlock>
    ): Pair<List<TranslatedOverlayBlock>, Boolean> {
        if (blocks.isEmpty() || !ocrSignature.hasFineGrid) return blocks to false
        val uiRects = withContext(Dispatchers.Main.immediate) {
            overlayController.getOverlayExclusionRects()
        }.map { BoundingBoxRect(it.left, it.top, it.right, it.bottom) }

        return withContext(Dispatchers.Default) {
            val latest = captureManager.captureLatestFrame(allowCachedFallback = false)
                ?: return@withContext blocks to false // no newer frame: the screen has not changed since the OCR frame
            try {
                if (latest.isLikelyProtected || ocrBitmap.isRecycled) return@withContext blocks to false
                val latestBmp = latest.bitmap
                if (latestBmp.width != ocrBitmap.width || latestBmp.height != ocrBitmap.height) {
                    return@withContext emptyList<TranslatedOverlayBlock>() to true
                }
                val scrolled = synchronized(trackerLock) {
                    inPlaceTracker.detectScrollOutsidePatches(ocrSignature, latest.signature, uiRects)
                }
                if (scrolled) return@withContext emptyList<TranslatedOverlayBlock>() to true

                val kept = blocks.filter { b -> !b.isUniformBg || !regionChangedSince(ocrBitmap, latestBmp, b.boundingBox) }
                kept to (kept.size < blocks.size)
            } finally {
                if (!latest.bitmap.isRecycled) latest.bitmap.recycle()
            }
        }
    }

    /** Samples a small grid inside [box]; true when more than ~10% of the sample points changed clearly. */
    private fun regionChangedSince(before: Bitmap, after: Bitmap, box: BoundingBoxRect): Boolean {
        val maxX = minOf(before.width, after.width) - 1
        val maxY = minOf(before.height, after.height) - 1
        if (maxX < 1 || maxY < 1) return false
        val l = box.left.coerceIn(0, maxX)
        val r = box.right.coerceIn(l, maxX)
        val t = box.top.coerceIn(0, maxY)
        val b = box.bottom.coerceIn(t, maxY)
        val cols = 20
        val rows = 6
        var changed = 0
        var total = 0
        for (ry in 0 until rows) {
            val y = t + ((b - t) * (2 * ry + 1)) / (2 * rows)
            for (cx in 0 until cols) {
                val x = l + ((r - l) * (2 * cx + 1)) / (2 * cols)
                val pa = before.getPixel(x, y)
                val pb = after.getPixel(x, y)
                val la = (((pa shr 16) and 0xFF) * 77 + ((pa shr 8) and 0xFF) * 150 + (pa and 0xFF) * 29) shr 8
                val lb = (((pb shr 16) and 0xFF) * 77 + ((pb shr 8) and 0xFF) * 150 + (pb and 0xFF) * 29) shr 8
                if (abs(la - lb) >= 24) changed++
                total++
            }
        }
        return total > 0 && changed.toFloat() / total.toFloat() > 0.10f
    }

    /**
     * INSTANT mode has no live loop, so nothing used to watch the patches it stamped: after the user scrolled they stayed
     * glued to the old text position forever. This light watcher runs only while instant patches are on screen and removes
     * them the moment the page scrolls / changes underneath them.
     */
    private fun startInstantPatchWatcher(initialSignature: FrameChangeDetector.FrameSignature?) {
        instantWatchJob?.cancel()
        instantWatchJob = serviceScope.launch(Dispatchers.Default) {
            try {
                runInstantPatchWatcher(initialSignature)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "Instant patch watcher error", t)
            }
        }
    }

    private suspend fun runInstantPatchWatcher(initialSignature: FrameChangeDetector.FrameSignature?) {
        var baselineSig: FrameChangeDetector.FrameSignature? = null
        var prevSig: FrameChangeDetector.FrameSignature? = initialSignature
        var bigChangeStreak = 0
        val startedAtMs = System.currentTimeMillis()

        fun dropAllPatches() {
            synchronized(trackerLock) { inPlaceTracker.clear() }
            overlayController.clearInPlaceOverlay()
        }

        while (currentCoroutineContext().isActive && captureManager.isRunning() && currentMode == CaptureMode.INSTANT) {
            if (synchronized(trackerLock) { inPlaceTracker.isEmpty() }) return
            if (System.currentTimeMillis() - startedAtMs > 900L && !overlayController.hasInPlaceBlocks()) {
                // The overlay was dismissed elsewhere (tap, retranslate...): forget the patches too.
                // (Not checked during the first moments: showInPlaceOverlay() is posted to the main thread.)
                synchronized(trackerLock) { inPlaceTracker.clear() }
                return
            }
            if (isCircleModeActive) {
                delay(140L)
                continue
            }
            if (app.container.runtimeState.isOwnAppForeground.value) {
                dropAllPatches()
                return
            }

            val needsBaseline = synchronized(trackerLock) { inPlaceTracker.hasPendingBaselines() }
            if (needsBaseline && !overlayController.isInPlaceRenderSettled(36L)) {
                delay(24L)
                continue
            }

            val frame = captureManager.captureLatestFrame(allowCachedFallback = needsBaseline)
            if (frame == null) {
                delay(INSTANT_WATCH_INTERVAL_MS)
                continue
            }
            var removedAll = false
            try {
                if (!frame.isLikelyProtected) {
                    val bmp = frame.bitmap
                    val w = bmp.width
                    val h = bmp.height
                    val nowMs = System.currentTimeMillis()
                    val uiRects = withContext(Dispatchers.Main.immediate) {
                        overlayController.getOverlayExclusionRects()
                    }.map { BoundingBoxRect(it.left, it.top, it.right, it.bottom) }

                    val previous = prevSig
                    val base = baselineSig
                    val scrolled = synchronized(trackerLock) {
                        inPlaceTracker.detectScrollOutsidePatches(previous, frame.signature, uiRects) ||
                            (base != null && base !== previous &&
                                inPlaceTracker.detectScrollOutsidePatches(base, frame.signature, uiRects))
                    }
                    prevSig = frame.signature

                    if (scrolled) {
                        dropAllPatches()
                        removedAll = true
                    } else if (needsBaseline) {
                        val drawnMap = overlayController.getInPlaceDrawnRectsInCapture()
                        synchronized(trackerLock) {
                            inPlaceTracker.capturePendingBaselines(w, h, drawnMap) { x, y -> bmp.getPixel(x, y) }
                        }
                        baselineSig = frame.signature
                        bigChangeStreak = 0
                    } else {
                        val nonPatchDiff = if (base == null) 0f else synchronized(trackerLock) {
                            inPlaceTracker.computeNonPatchFrameDiff(base, frame.signature, uiRects)
                        }
                        val trackerSize = synchronized(trackerLock) { inPlaceTracker.size() }
                        val documentLike = synchronized(trackerLock) { inPlaceTracker.isDocumentLike() }
                        val bigChangeDiff = if (documentLike) DOC_BIG_CHANGE_DIFF else VIDEO_BIG_CHANGE_DIFF
                        val bigChangeMinPatches = if (documentLike) 1 else 2
                        bigChangeStreak = if (base != null && trackerSize >= bigChangeMinPatches && nonPatchDiff >= bigChangeDiff) {
                            bigChangeStreak + 1
                        } else {
                            0
                        }
                        val staleResult = synchronized(trackerLock) {
                            inPlaceTracker.detectStalePatches(w, h, nowMs, nonPatchDiff) { x, y -> bmp.getPixel(x, y) }
                        }
                        if (staleResult.hadMajorSceneChange || bigChangeStreak >= 2) {
                            dropAllPatches()
                            removedAll = true
                        } else if (staleResult.staleKeys.isNotEmpty()) {
                            val remaining = synchronized(trackerLock) {
                                inPlaceTracker.removePatches(staleResult.staleKeys)
                                inPlaceTracker.getDisplayBlocks()
                            }
                            if (remaining.isEmpty()) {
                                overlayController.clearInPlaceOverlay()
                                removedAll = true
                            } else {
                                overlayController.showInPlaceOverlay(remaining, w, h)
                            }
                        }
                    }
                }
            } finally {
                if (!frame.bitmap.isRecycled) frame.bitmap.recycle()
            }
            if (removedAll) return
            delay(INSTANT_WATCH_INTERVAL_MS)
        }
    }

    /**
     * Stage-2 Background Natural AI Refinement!
     * Runs without canceling an in-flight AI request (no starvation during video playback),
     * upgrades visible patches smoothly in-place without flickering, and loops once if new
     * unrefined blocks arrived while the request was running.
     */
    private fun scheduleOverlayAiRefinement(captureW: Int, captureH: Int) {
        if (aiRefineJob?.isActive == true) return
        val hasPending = synchronized(trackerLock) { inPlaceTracker.getUnrefinedBlocks().isNotEmpty() }
        if (!hasPending) return

        aiRefineJob = serviceScope.launch(Dispatchers.IO) {
            delay(160L)
            for (pass in 0 until 2) {
                if (!isActive) break
                val toRefine = synchronized(trackerLock) { inPlaceTracker.getUnrefinedBlocks() }
                if (toRefine.isEmpty()) break

                val refinedMap = runCatching {
                    app.container.performAiRefinementForOverlay(toRefine)
                }.getOrDefault(emptyMap())
                if (refinedMap.isEmpty()) break

                val updatedBlocks = synchronized(trackerLock) {
                    if (inPlaceTracker.applyRefinements(refinedMap)) {
                        inPlaceTracker.getDisplayBlocks()
                    } else {
                        null
                    }
                }
                if (updatedBlocks != null && updatedBlocks.isNotEmpty()) {
                    overlayController.showInPlaceOverlay(
                        blocks = updatedBlocks,
                        captureWidth = if (captureW > 0) captureW else lastCaptureW,
                        captureHeight = if (captureH > 0) captureH else lastCaptureH
                    )
                }
            }
        }
    }

    /**
     * Captures a crystal-clear, UN-DIMMED screenshot BEFORE opening the Gemini Circle overlay
     * (just like real Google Circle to Search!), so:
     * 1. Drawing a circle works even on moving videos or transient popups!
     * 2. Cropping on finger release takes 0ms and NEVER captures the dark circle scrim!
     */
    private fun prepareAndOpenCircleMode(forAskAi: Boolean) {
        serviceScope.launch {
            if (!captureManager.isRunning()) {
                overlayController.showErrorCard(
                    TranslationError.InvalidInput("ระบบจับภาพหน้าจอหยุดทำงานแล้ว กรุณากดเริ่มทำงานใหม่")
                )
                return@launch
            }
            isCircleModeActive = true
            overlayController.setFloatingButtonVisible(false)
            overlayController.dismissAiAnswerSheet()
            overlayController.dismissResultCard()
            if (overlayController.hasInPlaceBlocks()) {
                synchronized(trackerLock) { inPlaceTracker.clear() }
                overlayController.clearInPlaceOverlay()
                delay(55L)
            } else {
                delay(36L)
            }
            val cleanFrame = withContext(Dispatchers.Default) {
                captureManager.captureLatestFrame(allowCachedFallback = true)
            }
            var backdropCopy: Bitmap? = null
            synchronized(circleLock) {
                frozenCircleBitmap?.let { if (!it.isRecycled) it.recycle() }
                frozenCircleBitmap = if (cleanFrame != null && !cleanFrame.isLikelyProtected) {
                    backdropCopy = runCatching {
                        cleanFrame.bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    }.getOrNull()
                    cleanFrame.bitmap
                } else {
                    cleanFrame?.bitmap?.let { if (!it.isRecycled) it.recycle() }
                    null
                }
            }
            overlayController.showAreaSelector(forAskAi = forAskAi, frozenBackdrop = backdropCopy)
        }
    }

    private fun takeFrozenCircleBitmap(): Bitmap? = synchronized(circleLock) {
        val bmp = frozenCircleBitmap
        frozenCircleBitmap = null
        if (bmp != null && !bmp.isRecycled) bmp else null
    }

    private fun clearFrozenCircleBitmap() {
        synchronized(circleLock) {
            frozenCircleBitmap?.let { if (!it.isRecycled) it.recycle() }
            frozenCircleBitmap = null
        }
    }

    /**
     * Gemini-Style Screen Assistant ("โหมดหาคำตอบแบบ Gemini")!
     * Captures the current screen (or circled crop area from frozen clean frame), extracts OCR text + JPEG for Vision AI,
     * opens the interactive Liquid Glass Answer Sheet, and answers immediately.
     */
    private fun triggerAskAiFromScreen(cropRect: Rect?) {
        askAiJob?.cancel()
        askAiJob = serviceScope.launch {
            if (!captureManager.isRunning()) {
                overlayController.showErrorCard(
                    TranslationError.InvalidInput("ระบบจับภาพหน้าจอหยุดทำงานแล้ว กรุณากดเริ่มทำงานใหม่")
                )
                return@launch
            }

            app.container.runtimeState.setBusy(true)
            overlayController.setBusy(true)

            val excludeRects = overlayController.getOverlayExclusionRects()
            val preCapturedBmp = if (cropRect != null) takeFrozenCircleBitmap() else null
            val captured: ScreenCaptureManager.CapturedFrame? = if (preCapturedBmp != null) {
                ScreenCaptureManager.CapturedFrame(
                    bitmap = preCapturedBmp,
                    signature = FrameChangeDetector.FrameSignature(preCapturedBmp.width, preCapturedBmp.height, ByteArray(0), 1.0f),
                    isLikelyProtected = false
                )
            } else {
                var needsSettleDelay = false
                overlayController.dismissAiAnswerSheet()
                if (overlayController.hasInPlaceBlocks()) {
                    synchronized(trackerLock) { inPlaceTracker.clear() }
                    overlayController.clearInPlaceOverlay()
                    needsSettleDelay = true
                }
                if (needsSettleDelay) delay(36L) else delay(24L)
                captureManager.captureLatestFrame(allowCachedFallback = true)
            }

            if (captured == null) {
                app.container.runtimeState.setBusy(false)
                overlayController.setBusy(false)
                lastAskScreenText = ""
                lastAskImageBase64 = null
                askChatHistory.clear()
                overlayController.showAiAnswerSheet("", "พร้อมตอบคำถาม • พิมพ์ถามด้านล่างได้เลย")
                return@launch
            }

            var extractedText = ""
            var encodedImg: String? = null
            try {
                if (captured.isLikelyProtected) {
                    overlayController.showProtectedScreenNotice(true)
                    overlayController.showAiAnswerSheet(
                        "",
                        "หน้าจอถูกป้องกัน (FLAG_SECURE) — พิมพ์คำถามด้วยตนเองได้"
                    )
                    return@launch
                }

                val ocrResult = app.container.ocrEngine.recognize(
                    bitmap = captured.bitmap,
                    sourceLanguage = settingsSnapshot.sourceLanguage,
                    cropRect = cropRect,
                    smallTextBoost = settingsSnapshot.ocrSmallTextBoost,
                    minConfidence = settingsSnapshot.ocrMinConfidence,
                    suppressDuplicates = settingsSnapshot.ocrSuppressDuplicates,
                    fastMode = false,
                    excludeRects = if (cropRect == null) excludeRects else emptyList()
                )
                extractedText = ocrResult.fullOrderedText.trim()
                encodedImg = withContext(Dispatchers.Default) {
                    encodeBitmapToBase64Jpeg(captured.bitmap, cropRect)
                }
            } finally {
                if (!captured.bitmap.isRecycled) {
                    captured.bitmap.recycle()
                }
                app.container.runtimeState.setBusy(false)
                overlayController.setBusy(false)
            }

            lastAskScreenText = extractedText
            lastAskImageBase64 = encodedImg
            askChatHistory.clear()

            overlayController.showAiAnswerSheet(
                screenPreviewText = lastAskScreenText,
                statusLabel = "กำลังวิเคราะห์และหาคำตอบ..."
            )

            val defaultPreset = AiScreenAssistantEngine.PRESETS.first()
            executeAskAiTurn(
                prompt = defaultPreset.prompt,
                displayLabel = "${defaultPreset.icon} ${defaultPreset.shortLabel}"
            )
        }
    }

    private fun submitAskAiFollowUp(question: String) {
        val trimmed = question.trim()
        if (trimmed.isEmpty()) return
        val presetMatch = AiScreenAssistantEngine.PRESETS.firstOrNull { it.prompt == trimmed }
        val displayLabel = if (presetMatch != null) {
            "${presetMatch.icon} ${presetMatch.shortLabel}"
        } else {
            trimmed
        }
        askAiJob?.cancel()
        askAiJob = serviceScope.launch {
            executeAskAiTurn(prompt = trimmed, displayLabel = displayLabel)
        }
    }

    private suspend fun executeAskAiTurn(prompt: String, displayLabel: String) {
        overlayController.appendAiChatTurn(isUser = true, text = displayLabel)
        overlayController.setAiSheetStatus("AI กำลังคิดคำตอบ...")
        overlayController.setBusy(true)
        app.container.runtimeState.setBusy(true)
        try {
            val answer = app.container.performAskScreenAi(
                question = prompt,
                screenOcrText = lastAskScreenText,
                screenImageBase64 = lastAskImageBase64,
                history = askChatHistory.toList()
            )
            if (!answer.isError) {
                askChatHistory.add(AiScreenAssistantEngine.ChatTurn(isUser = true, text = prompt))
                askChatHistory.add(AiScreenAssistantEngine.ChatTurn(isUser = false, text = answer.answerText))
                if (askChatHistory.size > 12) {
                    repeat(askChatHistory.size - 12) { askChatHistory.removeAt(0) }
                }
            }
            val meta = "${answer.providerLabel} • ${answer.latencyMs}ms"
            overlayController.appendAiChatTurn(
                isUser = false,
                text = answer.answerText,
                providerLabel = meta
            )
            overlayController.setAiSheetStatus("${answer.providerLabel} • ถามต่อได้เลย")
        } finally {
            overlayController.setBusy(false)
            app.container.runtimeState.setBusy(false)
        }
    }

    private fun encodeBitmapToBase64Jpeg(bitmap: Bitmap, cropRect: Rect?): String? {
        return runCatching {
            val src = if (cropRect != null) {
                val left = cropRect.left.coerceIn(0, (bitmap.width - 1).coerceAtLeast(0))
                val top = cropRect.top.coerceIn(0, (bitmap.height - 1).coerceAtLeast(0))
                val w = (cropRect.right.coerceIn(left + 1, bitmap.width) - left).coerceAtLeast(1)
                val h = (cropRect.bottom.coerceIn(top + 1, bitmap.height) - top).coerceAtLeast(1)
                Bitmap.createBitmap(bitmap, left, top, w, h)
            } else {
                bitmap
            }
            val maxSide = 1024
            val scaled = if (src.width > maxSide || src.height > maxSide) {
                val scale = maxSide.toFloat() / maxOf(src.width, src.height).toFloat()
                val nw = (src.width * scale).toInt().coerceAtLeast(1)
                val nh = (src.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(src, nw, nh, true)
            } else {
                src
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 76, out)
            if (scaled !== src && scaled !== bitmap) scaled.recycle()
            if (src !== bitmap) src.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    private fun stopAllAndShutdown(toastMessage: String?) {
        liveLoopJob?.cancel()
        instantJob?.cancel()
        aiRefineJob?.cancel()
        instantWatchJob?.cancel()
        askAiJob?.cancel()
        isCircleModeActive = false
        clearFrozenCircleBitmap()
        synchronized(trackerLock) { inPlaceTracker.clear() }
        overlayController.removeAllOverlays()
        captureManager.stop()
        app.container.runtimeState.updateServiceStatus(ServiceStatus.STOPPED)
        app.container.runtimeState.setBusy(false)
        app.container.runtimeState.setProtectedScreenNotice(null)
        if (!toastMessage.isNullOrBlank()) {
            Toast.makeText(this, toastMessage, Toast.LENGTH_SHORT).show()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundSafely(mode: CaptureMode): Boolean = try {
        startForegroundInternal(mode)
        true
    } catch (t: Throwable) {
        Log.e(TAG, "startForeground failed", t)
        false
    }

    private fun startForegroundInternal(mode: CaptureMode) {
        val notification = buildNotification(mode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(mode: CaptureMode) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(mode))
    }

    private fun buildNotification(mode: CaptureMode): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenTranslatorForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val toggleLivePendingIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ScreenTranslatorForegroundService::class.java).apply { action = ACTION_TOGGLE_LIVE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = if (mode == CaptureMode.LIVE) {
            getString(R.string.notification_title_live)
        } else {
            getString(R.string.notification_title_instant)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(getString(R.string.notification_text_active))
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.notification_action_toggle_live), toggleLivePendingIntent)
            .addAction(0, getString(R.string.notification_action_stop), stopPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val TAG = "ScreenTranslatorSvc"
        private const val CHANNEL_ID = "screen_translator_service_channel"
        private const val NOTIFICATION_ID = 1042

        /** After the last detected scroll, wait this long (page holding still) before baselining / running OCR. */
        private const val SCROLL_SETTLE_MS = 260L
        /** Page-wide change (fraction of un-covered fine cells) that drops flat-background (chat / web) patches. */
        private const val DOC_BIG_CHANGE_DIFF = 0.20f
        /** Stricter limit for patches over video / artwork so playing video never blinks subtitles away. */
        private const val VIDEO_BIG_CHANGE_DIFF = 0.36f
        /** Poll interval of the INSTANT-mode patch watcher. */
        private const val INSTANT_WATCH_INTERVAL_MS = 110L

        const val ACTION_START = "com.aiscreentranslator.action.START"
        const val ACTION_STOP = "com.aiscreentranslator.action.STOP"
        const val ACTION_SWITCH_MODE = "com.aiscreentranslator.action.SWITCH_MODE"
        const val ACTION_TOGGLE_LIVE = "com.aiscreentranslator.action.TOGGLE_LIVE"
        const val ACTION_ASK_AI = "com.aiscreentranslator.action.ASK_AI"
        const val ACTION_CIRCLE_ASK_AI = "com.aiscreentranslator.action.CIRCLE_ASK_AI"
        const val ACTION_TRANSLATE_NOW = "com.aiscreentranslator.action.TRANSLATE_NOW"
        const val ACTION_SHOW_BUBBLE = "com.aiscreentranslator.action.SHOW_BUBBLE"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_PROJECTION_DATA = "extra_projection_data"
        private const val EXTRA_MODE = "extra_mode"
        private const val EXTRA_OPEN_ASK_AI = "extra_open_ask_ai"
        private const val EXTRA_OPEN_CIRCLE_AI = "extra_open_circle_ai"

        fun startWithProjection(
            context: Context,
            resultCode: Int,
            projectionData: Intent,
            mode: CaptureMode,
            openAskAiImmediately: Boolean = false,
            openCircleAiImmediately: Boolean = false
        ) {
            val intent = Intent(context, ScreenTranslatorForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, projectionData)
                putExtra(EXTRA_MODE, mode.name)
                putExtra(EXTRA_OPEN_ASK_AI, openAskAiImmediately)
                putExtra(EXTRA_OPEN_CIRCLE_AI, openCircleAiImmediately)
            }
            context.startForegroundService(intent)
        }

        fun triggerAskAi(context: Context) {
            val intent = Intent(context, ScreenTranslatorForegroundService::class.java).apply {
                action = ACTION_ASK_AI
            }
            context.startService(intent)
        }

        fun triggerCircleAskAi(context: Context) {
            val intent = Intent(context, ScreenTranslatorForegroundService::class.java).apply {
                action = ACTION_CIRCLE_ASK_AI
            }
            context.startService(intent)
        }

        /** Translates the current screen right now (the caller should move its own UI to the background). */
        fun translateNow(context: Context) {
            val intent = Intent(context, ScreenTranslatorForegroundService::class.java).apply {
                action = ACTION_TRANSLATE_NOW
            }
            context.startService(intent)
        }

        /** Re-creates the floating droplet button at its default on-screen position. */
        fun showFloatingButton(context: Context) {
            val intent = Intent(context, ScreenTranslatorForegroundService::class.java).apply {
                action = ACTION_SHOW_BUBBLE
            }
            context.startService(intent)
        }

        fun switchMode(context: Context, mode: CaptureMode) {
            val intent = Intent(context, ScreenTranslatorForegroundService::class.java).apply {
                action = ACTION_SWITCH_MODE
                putExtra(EXTRA_MODE, mode.name)
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ScreenTranslatorForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
