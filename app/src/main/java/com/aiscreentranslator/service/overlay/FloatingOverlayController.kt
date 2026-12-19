package com.aiscreentranslator.service.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.aiscreentranslator.domain.model.AppSettings
import com.aiscreentranslator.domain.model.AppThemeMode
import com.aiscreentranslator.domain.model.BoundingBoxRect
import com.aiscreentranslator.domain.model.CaptureMode
import com.aiscreentranslator.domain.model.LiveSubtitleItem
import com.aiscreentranslator.domain.model.OverlayBgMode
import com.aiscreentranslator.domain.model.OverlayDisplayStyle
import com.aiscreentranslator.domain.model.OverlayFontFamily
import com.aiscreentranslator.domain.model.OverlayTextStyleConfig
import com.aiscreentranslator.domain.model.OverlayTextStylePreset
import com.aiscreentranslator.domain.model.TranslatedOverlayBlock
import com.aiscreentranslator.domain.model.TranslationError
import com.aiscreentranslator.domain.model.TranslationResult

/**
 * Manages all native Android WindowManager overlays in unified iOS-27 Liquid Glass + Metaball style:
 * 1. Draggable Liquid Glass AI Droplet + Polynomial Metaball (`smin`) Expanding Quick Menu (`LiquidFloatingMenuView`)
 * 2. Area Selection Overlay (drag-to-crop)
 * 3. Pixel-Exact Borderless In-Place Text Replacement Overlay (`InPlaceTextOverlayView`)
 * 4. Liquid Glass Translation Result & Error Floating Cards (`LiquidGlassSurfaceLayout`)
 * 5. Liquid Glass Live Subtitle Capsule (draggable, zero-flicker, Pause/Close droplets)
 * 6. Liquid Glass Protected Screen (FLAG_SECURE) Notice Banner
 */
class FloatingOverlayController(
    private val context: Context,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onInstantTranslateClicked()
        fun onAreaSelected(rect: Rect)
        fun onAskAiScreenClicked()
        fun onAskAiAreaSelected(rect: Rect)
        fun onAskAiQuestionSubmitted(question: String)
        fun onAskAiRecaptureClicked()
        fun onPrepareCircleCapture(forAskAi: Boolean)
        fun onCircleCancelled()
        fun onToggleLiveModeClicked()
        fun onToggleLivePauseClicked()
        fun onRetranslateClicked(originalText: String)
        fun onClearContextClicked()
        fun onStopServiceClicked()
        fun onTextStyleUpdated(config: OverlayTextStyleConfig) {}
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density

    /**
     * Runs [block] on the main thread. Any exception thrown while building / updating an overlay is logged
     * instead of propagating to the main looper (which would kill the whole app process — the exact
     * "app closes by itself when I use it" symptom). One broken overlay must never take the app down.
     */
    private fun postSafe(block: () -> Unit) {
        mainHandler.post {
            try {
                block()
            } catch (t: Throwable) {
                Log.e(TAG, "Overlay operation failed (ignored to keep app alive)", t)
            }
        }
    }

    private var liquidFloatingView: LiquidFloatingMenuView? = null
    private var floatingParams: WindowManager.LayoutParams? = null
    private var dragAnchorX: Int = 0
    private var dragAnchorY: Int = 0

    private var circleSelectionView: GeminiCircleOverlayView? = null
    private var inPlaceOverlayView: InPlaceTextOverlayView? = null
    private var inPlaceParams: WindowManager.LayoutParams? = null
    private var resultCardView: View? = null
    private var aiAnswerSheetView: LiquidGlassSurfaceLayout? = null
    private var aiSheetStatusBadge: TextView? = null
    private var aiSheetContextPreview: TextView? = null
    private var aiSheetChatContainer: LinearLayout? = null
    private var aiSheetScrollView: ScrollView? = null
    private var liveOverlayView: LiquidGlassSurfaceLayout? = null
    private var liveOverlayParams: WindowManager.LayoutParams? = null
    private var liveContentContainer: LinearLayout? = null
    private var liveSubtitleTextView: TextView? = null
    private var livePauseButton: VectorIconView? = null
    private var textStylePanelView: LiquidGlassSurfaceLayout? = null
    private var protectedBannerView: View? = null

    private var currentSettings: AppSettings = AppSettings()
    private var currentMode: CaptureMode = CaptureMode.INSTANT
    private var isBusyState: Boolean = false
    private var isLivePaused: Boolean = false

    private fun isDarkGlass(): Boolean =
        currentSettings.themeMode != AppThemeMode.LIQUID_GLASS_LIGHT

    fun updateSettings(settings: AppSettings) {
        currentSettings = settings
        postSafe {
            val dark = isDarkGlass()
            applyFloatingBubbleAppearance()
            applyLiveOverlayAppearance()
            inPlaceOverlayView?.setOverlayAppearance(
                opacity = settings.liveOverlayOpacity,
                dark = dark
            )
            inPlaceOverlayView?.setTextStyleConfig(settings.overlayTextStyle)
            applyLiveSubtitleTextStyle()
            (resultCardView as? LiquidGlassSurfaceLayout)?.updateStyle(
                dark = dark,
                frostValue = settings.glassFrost
            )
            aiAnswerSheetView?.updateStyle(
                dark = dark,
                frostValue = settings.glassFrost
            )
        }
    }

    fun updateMode(mode: CaptureMode) {
        currentMode = mode
        postSafe {
            updateBubbleVisualState()
            if (mode == CaptureMode.LIVE &&
                currentSettings.overlayDisplayStyle == OverlayDisplayStyle.SUBTITLE_BAR
            ) {
                showLiveSubtitleOverlay()
            } else {
                hideLiveSubtitleOverlay()
            }
        }
    }

    fun setBusy(busy: Boolean) {
        isBusyState = busy
        postSafe { updateBubbleVisualState() }
    }

    fun setLivePaused(paused: Boolean) {
        isLivePaused = paused
        postSafe {
            livePauseButton?.update(if (paused) OverlayVectorIcon.LIVE_PLAY else OverlayVectorIcon.LIVE_PAUSE, Color.WHITE)
        }
    }

    /**
     * Never hides the floating bubble or subtitle bar (zero flicker!). Only used if an explicit
     * manual re-scan needs a clean screen beneath existing in-place patches.
     */
    fun setOverlaysVisibleForCapture(visible: Boolean) {
        val visibility = if (visible) View.VISIBLE else View.INVISIBLE
        inPlaceOverlayView?.visibility = visibility
    }

    fun getInPlaceDrawnRectsInCapture(): Map<Int, BoundingBoxRect> =
        inPlaceOverlayView?.getDrawnRectsInCapture().orEmpty()

    fun hasInPlaceBlocks(): Boolean = inPlaceOverlayView?.hasBlocks() == true

    fun isInPlaceRenderSettled(minAgeMs: Long = 32L): Boolean =
        inPlaceOverlayView?.isRenderSettled(minAgeMs) == true

    /**
     * Displays translated text boxes directly ON TOP OF original OCR coordinates with 0px notch/status-bar offset!
     * Uses exact physical screen dimensions + `fitInsetsTypes = 0` so Android 11–16 / Xiaomi HyperOS / Samsung One UI
     * never inset or shift the overlay window.
     */
    fun showInPlaceOverlay(
        blocks: List<TranslatedOverlayBlock>,
        captureWidth: Int = 0,
        captureHeight: Int = 0
    ) {
        postSafe {
            val (realW, realH) = resolveRealScreenSize()
            if (inPlaceOverlayView == null) {
                val view = InPlaceTextOverlayView(context).apply {
                    setOverlayAppearance(
                        opacity = currentSettings.liveOverlayOpacity,
                        dark = isDarkGlass()
                    )
                }
                val params = WindowManager.LayoutParams(
                    realW,
                    realH,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = 0
                    y = 0
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        fitInsetsTypes = 0
                        fitInsetsSides = 0
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
                inPlaceOverlayView = view
                inPlaceParams = params
                runCatching { windowManager.addView(view, params) }
            } else {
                inPlaceParams?.let { params ->
                    if (params.width != realW || params.height != realH || params.x != 0 || params.y != 0) {
                        params.width = realW
                        params.height = realH
                        params.x = 0
                        params.y = 0
                        inPlaceOverlayView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
                    }
                }
            }
            if (inPlaceOverlayView?.visibility != View.VISIBLE) {
                inPlaceOverlayView?.visibility = View.VISIBLE
            }
            inPlaceOverlayView?.setTranslatedBlocks(blocks, captureWidth, captureHeight)
        }
    }

    fun clearInPlaceOverlay() {
        postSafe {
            inPlaceOverlayView?.clearBlocks()
        }
    }

    fun hideInPlaceOverlay() {
        postSafe {
            inPlaceOverlayView?.let { view ->
                runCatching { windowManager.removeView(view) }
            }
            inPlaceOverlayView = null
            inPlaceParams = null
        }
    }

    private fun resolveRealScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width().coerceAtLeast(1) to b.height().coerceAtLeast(1)
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
        }
    }

    /**
     * Shows the interactive iOS-27 Liquid Glass Floating AI Droplet + Polynomial Metaball (`smin`) Quick Menu!
     */
    fun showFloatingButton() {
        postSafe { showFloatingButtonNow() }
    }

    /**
     * Removes the droplet (if present) and re-creates it at its default, always-on-screen position.
     * Powers the "Show floating button" action so the user can always bring the button back.
     */
    fun resetFloatingButton() {
        postSafe {
            liquidFloatingView?.let { runCatching { windowManager.removeView(it) } }
            liquidFloatingView = null
            floatingParams = null
            showFloatingButtonNow()
        }
    }

    /** Builds and attaches the droplet window. MUST be called on the main thread. */
    private fun showFloatingButtonNow() {
        if (liquidFloatingView != null) return

        val quickActions = listOf(
            LiquidFloatingMenuView.QuickAction("instant", OverlayVectorIcon.TRANSLATE_BOLT, "แปลจอ", Color.parseColor("#0A84FF")) {
                callbacks.onInstantTranslateClicked()
            },
            LiquidFloatingMenuView.QuickAction("circle_ai", OverlayVectorIcon.CIRCLE_LASSO, "วง AI", Color.parseColor("#8B5CF6")) {
                callbacks.onPrepareCircleCapture(forAskAi = true)
            },
            LiquidFloatingMenuView.QuickAction("ask_ai", OverlayVectorIcon.AI_SPARK, "ถามจอ", Color.parseColor("#6366F1")) {
                callbacks.onAskAiScreenClicked()
            },
            LiquidFloatingMenuView.QuickAction("live", OverlayVectorIcon.LIVE_REC, "Live", Color.parseColor("#A855F7")) {
                callbacks.onToggleLiveModeClicked()
            },
            LiquidFloatingMenuView.QuickAction("style", OverlayVectorIcon.STYLE_TEXT, "แต่ง", Color.parseColor("#0EA5E9")) {
                toggleTextStyleQuickPanel()
            },
            LiquidFloatingMenuView.QuickAction("stop", OverlayVectorIcon.CLOSE_X, "ปิด", Color.parseColor("#EF4444")) {
                callbacks.onStopServiceClicked()
            }
        )

        // NOTE (crash fix): the window params are read through the nullable [floatingParams] field.
        // The view may ask for a window resize (`onRequestWindowGeometry`) while it is still being
        // configured below — BEFORE the params exist. The old `lateinit var params` threw
        // UninitializedPropertyAccessException right there on every start (default size 56dp != the
        // view's built-in 58dp), killing the app and leaving nothing on screen.
        val floatingView = LiquidFloatingMenuView(
            context = context,
            actions = quickActions,
            onRequestWindowGeometry = { widthPx, heightPx, deltaX ->
                val params = floatingParams
                if (params != null) {
                    val (realW, _) = resolveRealScreenSize()
                    params.width = widthPx
                    params.height = heightPx
                    params.x = (params.x + deltaX).coerceIn(0, (realW - widthPx).coerceAtLeast(0))
                    liquidFloatingView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
                }
            },
            onDragStart = {
                floatingParams?.let { params ->
                    dragAnchorX = params.x
                    dragAnchorY = params.y
                }
            },
            onDragMove = { totalDx, totalDy ->
                floatingParams?.let { params ->
                    val (realW, realH) = resolveRealScreenSize()
                    params.x = (dragAnchorX + totalDx).coerceIn(-dp(6), (realW - params.width + dp(6)).coerceAtLeast(0))
                    params.y = (dragAnchorY + totalDy).coerceIn(dp(16), (realH - params.height).coerceAtLeast(dp(16)))
                    liquidFloatingView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
                }
            },
            onDragFinished = {
                floatingParams?.let { snapBubbleToEdge(it) }
            },
            isDockedOnRightHalf = {
                val params = floatingParams
                if (params == null) {
                    false
                } else {
                    val (realW, _) = resolveRealScreenSize()
                    val bubbleCenterX = params.x + params.width / 2
                    bubbleCenterX > realW / 2
                }
            }
        )

        // Apply size/theme first so the window below is created with the final droplet size.
        floatingView.updateAppearance(
            sizeDp = currentSettings.floatingButtonSizeDp,
            dark = isDarkGlass(),
            frostValue = currentSettings.glassFrost,
            opacity = currentSettings.floatingButtonOpacity
        )

        val (_, realH) = resolveRealScreenSize()
        val windowH = floatingView.getWindowHeightPx()
        val params = WindowManager.LayoutParams(
            floatingView.getCollapsedWindowSizePx(),
            windowH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(6)
            y = dp(240).coerceAtMost((realH - windowH - dp(24)).coerceAtLeast(dp(16)))
        }

        liquidFloatingView = floatingView
        floatingParams = params
        updateBubbleVisualState()

        val added = runCatching { windowManager.addView(floatingView, params) }
        if (added.isFailure) {
            // Previously swallowed silently -> "nothing shows on screen" with no clue why. Tell the user.
            Log.e(TAG, "Unable to add floating button window", added.exceptionOrNull())
            liquidFloatingView = null
            floatingParams = null
            Toast.makeText(
                context,
                "ไม่สามารถแสดงปุ่มลอยได้ — ตรวจสอบสิทธิ์ \"แสดงทับแอปอื่น\" ในตั้งค่า",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun setFloatingButtonVisible(visible: Boolean) {
        postSafe {
            liquidFloatingView?.visibility = if (visible) View.VISIBLE else View.GONE
        }
    }

    /**
     * Opens the 100% GPU-accelerated Google Gemini "Circle to Ask / Circle to Translate" overlay!
     * Uses the EXACT HyperOS/MIUI-proven touch flags (`FLAG_NOT_FOCUSABLE | FLAG_LAYOUT_IN_SCREEN`, NO `FLAG_LAYOUT_NO_LIMITS`),
     * explicit `realW x realH` pixel bounds, hides the floating bubble during circling so touches never collide,
     * and draws the frozen screen directly inside the canvas for true Google Circle to Search spotlight feedback!
     */
    fun showAreaSelector(forAskAi: Boolean = false, frozenBackdrop: Bitmap? = null) {
        postSafe {
            hideAreaSelector(restoreBubble = false)
            liquidFloatingView?.collapseMenu()
            liquidFloatingView?.visibility = View.GONE
            val initialMode = if (forAskAi) {
                GeminiCircleOverlayView.CircleActionMode.ASK_AI
            } else {
                GeminiCircleOverlayView.CircleActionMode.TRANSLATE
            }
            val selector = GeminiCircleOverlayView(
                context = context,
                initialMode = initialMode,
                isDark = isDarkGlass(),
                backdropBitmap = frozenBackdrop,
                onCircleSelected = { rect, chosenMode ->
                    hideAreaSelector(restoreBubble = true)
                    mainHandler.postDelayed({
                        if (chosenMode == GeminiCircleOverlayView.CircleActionMode.ASK_AI) {
                            callbacks.onAskAiAreaSelected(rect)
                        } else {
                            callbacks.onAreaSelected(rect)
                        }
                    }, 24L)
                },
                onCancelled = {
                    hideAreaSelector(restoreBubble = true)
                    callbacks.onCircleCancelled()
                }
            )
            val (realW, realH) = resolveRealScreenSize()
            val params = WindowManager.LayoutParams(
                realW,
                realH,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    fitInsetsTypes = 0
                    fitInsetsSides = 0
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            circleSelectionView = selector
            val added = runCatching { windowManager.addView(selector, params) }
            if (added.isFailure) {
                circleSelectionView = null
                frozenBackdrop?.let { if (!it.isRecycled) it.recycle() }
                liquidFloatingView?.visibility = View.VISIBLE
                Toast.makeText(
                    context,
                    "ไม่สามารถเปิดโหมดวงกลมได้: ${added.exceptionOrNull()?.localizedMessage ?: "Overlay error"}",
                    Toast.LENGTH_SHORT
                ).show()
                callbacks.onCircleCancelled()
            }
        }
    }

    fun hideAreaSelector(restoreBubble: Boolean = true) {
        postSafe {
            circleSelectionView?.let { view ->
                runCatching { windowManager.removeView(view) }
            }
            circleSelectionView = null
            if (restoreBubble) {
                liquidFloatingView?.visibility = View.VISIBLE
            }
        }
    }

    fun showTranslationResultCard(result: TranslationResult) {
        postSafe {
            dismissResultCard()
            val card = buildResultCardView(result)
            val (realW, _) = resolveRealScreenSize()
            val cardW = minOf((realW * 0.92f).toInt(), dp(480))
            val params = WindowManager.LayoutParams(
                cardW,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }
            resultCardView = card
            runCatching { windowManager.addView(card, params) }
            card.playLiquidAppear()
        }
    }

    fun showErrorCard(error: TranslationError) {
        postSafe {
            dismissResultCard()
            val dark = isDarkGlass()
            val container = LiquidGlassSurfaceLayout(
                context = context,
                cornerDp = 28f,
                accentColor = Color.parseColor("#EF4444"),
                isDark = dark,
                frost = currentSettings.glassFrost
            ).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(22), dp(20), dp(22), dp(22))
            }
            val title = TextView(context).apply {
                text = "แจ้งเตือนระบบแปลภาษา"
                setTextColor(if (dark) Color.parseColor("#FCA5A5") else Color.parseColor("#DC2626"))
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            }
            val message = TextView(context).apply {
                text = error.userMessage
                setTextColor(if (dark) Color.WHITE else Color.rgb(11, 27, 51))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(0, dp(8), 0, dp(14))
            }
            val closeBtn = createLiquidActionPill("ปิดหน้าต่าง", "#475569") { dismissResultCard() }

            container.addView(title)
            container.addView(message)
            container.addView(closeBtn)

            val (realW, _) = resolveRealScreenSize()
            val params = WindowManager.LayoutParams(
                minOf((realW * 0.90f).toInt(), dp(440)),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
            }
            resultCardView = container
            runCatching { windowManager.addView(container, params) }
            container.playLiquidAppear()
        }
    }

    fun dismissResultCard() {
        postSafe {
            resultCardView?.let { view ->
                runCatching { windowManager.removeView(view) }
            }
            resultCardView = null
        }
    }

    /**
     * Shows the interactive Floating iOS-27 Liquid Glass Gemini-Style Answer Sheet on top of ANY app!
     * Supports quick solve/explain/summarize chips, live multi-turn follow-up typing, area re-crop, and 1-tap copy.
     */
    fun showAiAnswerSheet(screenPreviewText: String, statusLabel: String = "กำลังวิเคราะห์หน้าจอ...") {
        postSafe {
            dismissResultCard()
            if (aiAnswerSheetView != null) {
                updateAiSheetContext(screenPreviewText, statusLabel)
                return@postSafe
            }

            val dark = isDarkGlass()
            val primaryInk = if (dark) Color.WHITE else Color.rgb(11, 27, 51)
            val secondaryInk = if (dark) Color.parseColor("#CBD5E1") else Color.parseColor("#475569")

            val sheet = LiquidGlassSurfaceLayout(
                context = context,
                cornerDp = 30f,
                accentColor = Color.parseColor("#6366F1"),
                isDark = dark,
                frost = currentSettings.glassFrost
            ).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(18), dp(20), dp(18))
            }

            // Header Row: Gemini Spark Title + Status + Area Crop + Recapture + Close
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleTv = TextView(context).apply {
                text = "ถาม AI • หาคำตอบ"
                setTextColor(if (dark) Color.parseColor("#A5B4FC") else Color.parseColor("#4F46E5"))
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            }
            val statusTv = TextView(context).apply {
                text = statusLabel
                setTextColor(secondaryInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            }
            aiSheetStatusBadge = statusTv
            titleCol.addView(titleTv)
            titleCol.addView(statusTv)

            val cropBtn = createLiquidVectorChip(OverlayVectorIcon.CIRCLE_LASSO, "#8B5CF6") {
                dismissAiAnswerSheet()
            dismissTextStyleQuickPanel()
                callbacks.onPrepareCircleCapture(forAskAi = true)
            }
            val recaptureBtn = createLiquidMiniChip("⟳", "#6366F1") {
                callbacks.onAskAiRecaptureClicked()
            }
            val closeBtn = createLiquidVectorChip(OverlayVectorIcon.CLOSE_X, "#475569") {
                dismissAiAnswerSheet()
            }
            header.addView(titleCol)
            header.addView(cropBtn)
            header.addView(recaptureBtn)
            header.addView(closeBtn)
            sheet.addView(header)

            // Compact Screen Context Preview Pill
            val previewTv = TextView(context).apply {
                text = formatContextSnippet(screenPreviewText)
                setTextColor(secondaryInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(if (dark) Color.argb(95, 30, 41, 70) else Color.argb(120, 232, 240, 255))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
            aiSheetContextPreview = previewTv
            sheet.addView(previewTv)

            // Quick Gemini Preset Chips
            val presetScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
            val presetRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            com.aiscreentranslator.data.ai.AiScreenAssistantEngine.PRESETS.forEach { preset ->
                val chipColor = when (preset.id) {
                    "solve" -> "#6366F1"
                    "explain" -> "#0A84FF"
                    "summary" -> "#0EA5E9"
                    "steps" -> "#8B5CF6"
                    else -> "#10B981"
                }
                presetRow.addView(createLiquidMiniChip("${preset.icon} ${preset.shortLabel}", chipColor) {
                    callbacks.onAskAiQuestionSubmitted(preset.prompt)
                })
            }
            presetScroll.addView(presetRow)
            sheet.addView(presetScroll)

            // Multi-Turn Chat Scrollable Area
            val (_, realH) = resolveRealScreenSize()
            val chatHeight = (realH * 0.30f).toInt().coerceIn(dp(150), dp(290))
            val scroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    chatHeight
                ).apply { topMargin = dp(8) }
            }
            val chatList = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(2), 0, dp(4))
            }
            scroll.addView(chatList)
            aiSheetScrollView = scroll
            aiSheetChatContainer = chatList
            sheet.addView(scroll)

            // Interactive Follow-Up Input Bar (EditText + Liquid Send Pill)
            val inputRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
            val editText = android.widget.EditText(context).apply {
                hint = "ถามเพิ่มเติมเกี่ยวกับหน้าจอนี้..."
                setHintTextColor(secondaryInk)
                setTextColor(primaryInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                isSingleLine = true
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(if (dark) Color.argb(130, 15, 23, 42) else Color.argb(180, 244, 248, 255))
                    setStroke(dp(1), Color.argb(if (dark) 110 else 190, 255, 255, 255))
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            val submitInput: () -> Unit = {
                val q = editText.text?.toString()?.trim().orEmpty()
                if (q.isNotEmpty()) {
                    editText.setText("")
                    callbacks.onAskAiQuestionSubmitted(q)
                }
            }
            editText.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                ) {
                    submitInput()
                    true
                } else false
            }
            val sendBtn = createLiquidActionPill("ส่ง", "#6366F1") { submitInput() }
            inputRow.addView(editText)
            inputRow.addView(sendBtn)
            sheet.addView(inputRow)

            val (realW, _) = resolveRealScreenSize()
            val sheetW = minOf((realW * 0.94f).toInt(), dp(480))
            val params = WindowManager.LayoutParams(
                sheetW,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(18)
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }

            aiAnswerSheetView = sheet
            runCatching { windowManager.addView(sheet, params) }
            sheet.playLiquidAppear()
        }
    }

    fun updateAiSheetContext(screenPreviewText: String, statusLabel: String) {
        postSafe {
            aiSheetContextPreview?.text = formatContextSnippet(screenPreviewText)
            aiSheetStatusBadge?.text = statusLabel
        }
    }

    fun setAiSheetStatus(statusLabel: String) {
        postSafe {
            aiSheetStatusBadge?.text = statusLabel
        }
    }

    fun appendAiChatTurn(isUser: Boolean, text: String, providerLabel: String = "") {
        postSafe {
            val container = aiSheetChatContainer ?: return@postSafe
            val dark = isDarkGlass()
            val primaryInk = if (dark) Color.WHITE else Color.rgb(11, 27, 51)
            val secondaryInk = if (dark) Color.parseColor("#CBD5E1") else Color.parseColor("#475569")

            val wrapper = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
                gravity = if (isUser) Gravity.END else Gravity.START
            }

            if (isUser) {
                val bubble = TextView(context).apply {
                    this.text = text
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setTypeface(Typeface.DEFAULT_BOLD)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(16).toFloat()
                        setColor(Color.argb(215, 99, 102, 241))
                        setStroke(dp(1), Color.argb(150, 255, 255, 255))
                    }
                }
                wrapper.addView(bubble)
            } else {
                val answerBox = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        setColor(if (dark) Color.argb(135, 20, 28, 52) else Color.argb(190, 242, 247, 255))
                        setStroke(dp(1), Color.argb(if (dark) 110 else 200, 255, 255, 255))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                if (providerLabel.isNotBlank()) {
                    val badge = TextView(context).apply {
                        this.text = providerLabel
                        setTextColor(if (dark) Color.parseColor("#38BDF8") else Color.parseColor("#0A84FF"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        setTypeface(Typeface.DEFAULT_BOLD)
                    }
                    answerBox.addView(badge)
                }
                val bodyTv = TextView(context).apply {
                    this.text = text
                    setTextColor(primaryInk)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setPadding(0, dp(3), 0, dp(6))
                    setTextIsSelectable(true)
                }
                answerBox.addView(bodyTv)
                val copyRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                }
                copyRow.addView(createLiquidMiniChip("คัดลอก", "#0A84FF") {
                    copyToClipboard(text)
                })
                answerBox.addView(copyRow)
                wrapper.addView(answerBox)
            }

            container.addView(wrapper)
            aiSheetScrollView?.post {
                aiSheetScrollView?.fullScroll(View.FOCUS_DOWN)
            }
        }
    }

    fun dismissAiAnswerSheet() {
        postSafe {
            aiAnswerSheetView?.let { view ->
                runCatching { windowManager.removeView(view) }
            }
            aiAnswerSheetView = null
            aiSheetStatusBadge = null
            aiSheetContextPreview = null
            aiSheetChatContainer = null
            aiSheetScrollView = null
        }
    }

    private fun formatContextSnippet(raw: String): String {
        val clean = raw.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        return if (clean.isEmpty()) {
            "พร้อมวิเคราะห์ภาพหน้าจอ — แตะปุ่มด้านล่างหรือพิมพ์คำถามได้เลย"
        } else {
            "จากหน้าจอ: ${clean.take(120)}"
        }
    }

    /**
     * Returns exact screen bounding rects of our own overlays (Floating Liquid Droplet, Subtitle Capsule, Result Card, Gemini Sheet)
     * so ML Kit OCR NEVER reads our own UI!
     */
    fun getOverlayExclusionRects(): List<Rect> {
        val rects = mutableListOf<Rect>()
        liquidFloatingView?.getVisibleScreenRect()?.let { rects.add(it) }
        val pad = dp(8)
        listOfNotNull(liveOverlayView, resultCardView, aiAnswerSheetView).forEach { view ->
            if (view.visibility == View.VISIBLE && view.width > 0 && view.height > 0) {
                val loc = IntArray(2)
                view.getLocationOnScreen(loc)
                rects.add(Rect(loc[0] - pad, loc[1] - pad, loc[0] + view.width + pad, loc[1] + view.height + pad))
            }
        }
        return rects
    }

    /**
     * Re-aligns all overlays cleanly when rotating between Portrait and Landscape (e.g., Bilibili / Games).
     */
    fun onConfigurationChanged() {
        postSafe {
            val (realW, realH) = resolveRealScreenSize()
            inPlaceOverlayView?.clearBlocks()
            inPlaceParams?.let { params ->
                params.width = realW
                params.height = realH
                params.x = 0
                params.y = 0
                inPlaceOverlayView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
            }
            floatingParams?.let { params ->
                liquidFloatingView?.collapseMenu()
                val collapsed = liquidFloatingView?.getCollapsedWindowSizePx() ?: dp(currentSettings.floatingButtonSizeDp + 28)
                params.width = collapsed
                params.height = liquidFloatingView?.getWindowHeightPx() ?: collapsed
                params.x = params.x.coerceIn(0, (realW - params.width).coerceAtLeast(0))
                params.y = params.y.coerceIn(dp(20), (realH - params.height).coerceAtLeast(dp(20)))
                liquidFloatingView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
            }
            liveOverlayParams?.let { params ->
                val isLandscape = realW > realH
                params.width = if (isLandscape) {
                    minOf((realW * 0.68f).toInt(), dp(600))
                } else {
                    (realW * 0.90f).toInt()
                }
                params.y = if (isLandscape) {
                    (realH * 0.22f).toInt().coerceAtLeast(dp(72))
                } else {
                    dp(20)
                }
                liveOverlayView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
            }
        }
    }

    fun showLiveSubtitleOverlay() {
        postSafe {
            if (liveOverlayView != null) return@postSafe
            val dark = isDarkGlass()

            // Ultra-sleek iOS-27 Liquid Glass Subtitle Capsule (max 2 lines, positioned cleanly above video subtitles!)
            val root = LiquidGlassSurfaceLayout(
                context = context,
                cornerDp = 24f,
                accentColor = Color.parseColor("#38BDF8"),
                isDark = dark,
                frost = currentSettings.glassFrost
            ).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), dp(11), dp(14), dp(13))
            }

            val content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val subTextView = TextView(context).apply {
                text = "รอคำพูดซับไตเติล..."
                setTextColor(if (dark) Color.parseColor("#CBD5E1") else Color.parseColor("#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            content.addView(subTextView)
            liveContentContainer = content
            liveSubtitleTextView = subTextView

            // Glossy Liquid Glass circular micro-droplet controls
            val controls = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), 0, 0, 0)
            }
            val pauseBtn = createLiquidVectorChip(if (isLivePaused) OverlayVectorIcon.LIVE_PLAY else OverlayVectorIcon.LIVE_PAUSE, "#0A84FF") {
                callbacks.onToggleLivePauseClicked()
            }
            livePauseButton = pauseBtn
            val closeBtn = createLiquidVectorChip(OverlayVectorIcon.CLOSE_X, "#EF4444") {
                callbacks.onToggleLiveModeClicked()
            }
            controls.addView(pauseBtn)
            controls.addView(closeBtn)

            root.addView(content)
            root.addView(controls)

            val (realW, realH) = resolveRealScreenSize()
            val isLandscape = realW > realH
            val barWidth = if (isLandscape) {
                minOf((realW * 0.68f).toInt(), dp(600))
            } else {
                (realW * 0.90f).toInt()
            }
            // In landscape, sit just ABOVE the 78%-98% bottom subtitle strip so OCR reads cleanly without EVER hiding!
            val defaultBottomY = if (isLandscape) {
                (realH * 0.22f).toInt().coerceAtLeast(dp(72))
            } else {
                dp(20)
            }

            val params = WindowManager.LayoutParams(
                barWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = defaultBottomY
            }

            attachVerticalDrag(content, root, params)
            liveOverlayView = root
            liveOverlayParams = params
            applyLiveOverlayAppearance()

            runCatching { windowManager.addView(root, params) }
            root.playLiquidAppear()
        }
    }

    fun updateLiveSubtitles(items: List<LiveSubtitleItem>, error: TranslationError?) {
        postSafe {
            val tv = liveSubtitleTextView ?: return@postSafe
            val dark = isDarkGlass()

            if (error != null) {
                val msg = "แจ้งเตือน: ${error.userMessage}"
                if (tv.text.toString() != msg) {
                    tv.text = msg
                    tv.setTextColor(if (dark) Color.parseColor("#FCA5A5") else Color.parseColor("#DC2626"))
                    tv.setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                }
                return@postSafe
            }

            val latest = items.lastOrNull()
            if (latest == null) {
                val waitingText = if (isLivePaused) "พักซับไตเติลชั่วคราว" else "กำลังรอประโยคซับไตเติล..."
                if (tv.text.toString() != waitingText) {
                    tv.text = waitingText
                    tv.setTextColor(if (dark) Color.parseColor("#CBD5E1") else Color.parseColor("#475569"))
                    tv.setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                }
                return@postSafe
            }

            val cleanTranslation = latest.translatedText.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
            if (tv.text.toString() != cleanTranslation) {
                tv.text = cleanTranslation
                tv.setTextColor(if (dark) Color.WHITE else Color.rgb(11, 27, 51))
                tv.setTypeface(Typeface.DEFAULT_BOLD)
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            }
        }
    }

    fun hideLiveSubtitleOverlay() {
        postSafe {
            liveOverlayView?.let { view ->
                runCatching { windowManager.removeView(view) }
            }
            liveOverlayView = null
            liveContentContainer = null
            liveSubtitleTextView = null
            livePauseButton = null
        }
    }

    fun showProtectedScreenNotice(show: Boolean) {
        postSafe {
            if (!show) {
                protectedBannerView?.let { runCatching { windowManager.removeView(it) } }
                protectedBannerView = null
                return@postSafe
            }
            if (protectedBannerView != null) return@postSafe

            val dark = isDarkGlass()
            val banner = LiquidGlassSurfaceLayout(
                context = context,
                cornerDp = 22f,
                accentColor = Color.parseColor("#F59E0B"),
                isDark = dark,
                frost = currentSettings.glassFrost
            ).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(18), dp(12), dp(18), dp(14))
            }
            val noticeText = TextView(context).apply {
                text = "หน้าจอนี้ถูกป้องกันการจับภาพ (FLAG_SECURE) — ระบบจะไม่ข้ามการป้องกันของแอปต้นทาง"
                setTextColor(if (dark) Color.parseColor("#FEF08A") else Color.parseColor("#92400E"))
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            }
            banner.addView(noticeText)

            val (realW, _) = resolveRealScreenSize()
            val params = WindowManager.LayoutParams(
                minOf((realW * 0.92f).toInt(), dp(480)),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(48)
            }
            protectedBannerView = banner
            runCatching { windowManager.addView(banner, params) }
            banner.playLiquidAppear()
        }
    }

    fun removeAllOverlays() {
        postSafe {
            hideAreaSelector()
            hideInPlaceOverlay()
            dismissResultCard()
            dismissAiAnswerSheet()
            hideLiveSubtitleOverlay()
            showProtectedScreenNotice(false)
            liquidFloatingView?.let { view ->
                runCatching { windowManager.removeView(view) }
            }
            liquidFloatingView = null
            floatingParams = null
        }
    }

    private fun buildResultCardView(result: TranslationResult): LiquidGlassSurfaceLayout {
        val dark = isDarkGlass()
        val primaryInk = if (dark) Color.WHITE else Color.rgb(11, 27, 51)
        val secondaryInk = if (dark) Color.parseColor("#CBD5E1") else Color.parseColor("#475569")
        val accentHex = if (dark) "#38BDF8" else "#0A84FF"

        val root = LiquidGlassSurfaceLayout(
            context = context,
            cornerDp = 30f,
            accentColor = Color.parseColor(accentHex),
            isDark = dark,
            frost = currentSettings.glassFrost
        ).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(22))
        }

        // Top metadata row
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val langStyleBadge = TextView(context).apply {
            val demoTag = if (result.isDemoResult) " • DEMO" else ""
            val mcpTag = if (result.mcpToolsUsed.isNotEmpty()) " • MCP" else ""
            text = "${result.detectedLanguage.nativeLabel} → ${result.targetLanguage.nativeLabel} • ${result.style.displayName}$mcpTag$demoTag"
            setTextColor(Color.parseColor(accentHex))
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeX = createLiquidVectorChip(OverlayVectorIcon.CLOSE_X, "#475569") { dismissResultCard() }
        header.addView(langStyleBadge)
        header.addView(closeX)
        root.addView(header)

        // Low-confidence / context notice
        result.confidenceWarning?.let { warning ->
            val warnView = TextView(context).apply {
                text = "ข้อควรระวัง: $warning"
                setTextColor(if (dark) Color.parseColor("#FDE047") else Color.parseColor("#B45309"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(6), 0, 0)
            }
            root.addView(warnView)
        }

        // Scrollable text content
        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
        }
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        if (currentSettings.showOriginalInOverlay) {
            val origLabel = TextView(context).apply {
                text = "Original"
                setTextColor(secondaryInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            }
            val origText = TextView(context).apply {
                text = result.originalText
                setTextColor(secondaryInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(2), 0, dp(10))
                setTextIsSelectable(true)
            }
            body.addView(origLabel)
            body.addView(origText)
        }

        val thaiLabel = TextView(context).apply {
            text = result.targetLanguage.nativeLabel
            setTextColor(Color.parseColor(accentHex))
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        }
        val thaiText = TextView(context).apply {
            text = result.translatedText
            setTextColor(primaryInk)
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            setPadding(0, dp(4), 0, dp(8))
            setTextIsSelectable(true)
        }
        body.addView(thaiLabel)
        body.addView(thaiText)

        result.toneNote?.let { note ->
            val noteView = TextView(context).apply {
                text = "หมายเหตุ: $note"
                setTextColor(if (dark) Color.parseColor("#A5B4FC") else Color.parseColor("#4F46E5"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, 0, 0, dp(8))
            }
            body.addView(noteView)
        }

        // Expandable Alternative Translations glass pocket
        val altContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (dark) Color.argb(120, 30, 41, 70) else Color.argb(150, 235, 243, 255))
                setStroke(dp(1), Color.argb(if (dark) 95 else 185, 255, 255, 255))
            }
        }
        if (result.alternatives.isNotEmpty()) {
            result.alternatives.forEachIndexed { i, alt ->
                val altItem = TextView(context).apply {
                    text = "${i + 1}. $alt"
                    setTextColor(primaryInk)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setPadding(0, dp(3), 0, dp(3))
                }
                altContainer.addView(altItem)
            }
        } else {
            val emptyAlt = TextView(context).apply {
                text = "ไม่มีคำแปลทางเลือกเพิ่มเติมสำหรับข้อความนี้"
                setTextColor(secondaryInk)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            }
            altContainer.addView(emptyAlt)
        }
        body.addView(altContainer)
        scroll.addView(body)

        val (_, realH) = resolveRealScreenSize()
        val maxBodyHeight = (realH * 0.44f).toInt()
        val scrollWrapper = FrameLayout(context).apply { addView(scroll) }
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(context.resources.displayMetrics.widthPixels, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.UNSPECIFIED
        )
        if (scroll.measuredHeight > maxBodyHeight) {
            scroll.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                maxBodyHeight
            )
        }
        root.addView(scrollWrapper)

        // Liquid Glass Action Pills row
        val actionsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        actionsRow.addView(createLiquidActionPill("คัดลอก", "#0A84FF") {
            copyToClipboard(result.translatedText)
        })
        actionsRow.addView(createLiquidActionPill("แปลใหม่", "#0EA5E9") {
            dismissResultCard()
            callbacks.onRetranslateClicked(result.originalText)
        })
        actionsRow.addView(createLiquidActionPill("ทางเลือก (${result.alternatives.size})", "#8B5CF6") {
            altContainer.visibility = if (altContainer.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        })
        actionsRow.addView(createLiquidActionPill("ล้างบริบท", "#475569") {
            callbacks.onClearContextClicked()
            Toast.makeText(context, "ล้างบริบทบทสนทนาแล้ว", Toast.LENGTH_SHORT).show()
        })

        actionsScroll.addView(actionsRow)
        root.addView(actionsScroll)
        return root
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachVerticalDrag(handle: View, overlayView: View, params: WindowManager.LayoutParams) {
        var initialY = 0
        var touchY = 0f
        handle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialY = params.y
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (touchY - event.rawY).toInt()
                    params.y = (initialY + dy).coerceAtLeast(dp(16))
                    runCatching { windowManager.updateViewLayout(overlayView, params) }
                    true
                }
                else -> false
            }
        }
    }

    private fun snapBubbleToEdge(params: WindowManager.LayoutParams) {
        val (realW, _) = resolveRealScreenSize()
        val view = liquidFloatingView ?: return
        val w = view.getCollapsedWindowSizePx()
        val targetX = if (params.x + w / 2 < realW / 2) dp(4) else (realW - w - dp(4)).coerceAtLeast(0)
        ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 320L
            interpolator = OvershootInterpolator(1.1f)
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                liquidFloatingView?.let { runCatching { windowManager.updateViewLayout(it, params) } }
            }
            start()
        }
        view.triggerEdgeSnapJelly()
    }

    private fun applyFloatingBubbleAppearance() {
        liquidFloatingView?.updateAppearance(
            sizeDp = currentSettings.floatingButtonSizeDp,
            dark = isDarkGlass(),
            frostValue = currentSettings.glassFrost,
            opacity = currentSettings.floatingButtonOpacity
        )
        liquidFloatingView?.setCustomButtonDesign(
            style = currentSettings.floatingButtonStyle,
            accentArgb = currentSettings.floatingButtonAccentColor
        )
        updateBubbleVisualState()
    }

    private fun applyLiveOverlayAppearance() {
        liveOverlayView?.let { bar ->
            bar.alpha = currentSettings.liveOverlayOpacity
            bar.updateStyle(
                dark = isDarkGlass(),
                frostValue = currentSettings.glassFrost,
                accent = if (currentMode == CaptureMode.LIVE) Color.parseColor("#8B5CF6") else Color.parseColor("#38BDF8")
            )
        }
    }

    private fun updateBubbleVisualState() {
        val view = liquidFloatingView ?: return
        val liveOn = currentMode == CaptureMode.LIVE
        val accent = when {
            isBusyState -> Color.parseColor("#38BDF8")
            liveOn -> Color.parseColor("#34D399")
            else -> currentSettings.floatingButtonAccentColor
        }
        val label = when {
            isBusyState -> "···"
            liveOn -> "LIVE"
            else -> "AI"
        }
        view.updateState(label = label, accent = accent, busy = isBusyState, liveActive = liveOn)
    }

    private fun applyLiveSubtitleTextStyle() {
        val tv = liveSubtitleTextView ?: return
        val cfg = currentSettings.overlayTextStyle
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, (15f * cfg.fontScale).coerceIn(11f, 26f))
        val tfStyle = if (cfg.isBold) Typeface.BOLD else Typeface.NORMAL
        val tf = when (cfg.fontFamily) {
            OverlayFontFamily.SANS_SERIF -> Typeface.create(Typeface.SANS_SERIF, tfStyle)
            OverlayFontFamily.ROUNDED -> Typeface.create("sans-serif-medium", tfStyle)
            OverlayFontFamily.SERIF -> Typeface.create(Typeface.SERIF, tfStyle)
            OverlayFontFamily.MONOSPACE -> Typeface.create(Typeface.MONOSPACE, tfStyle)
        }
        tv.typeface = tf
        val color = if (cfg.useCustomTextColor) cfg.textColorArgb else if (isDarkGlass()) Color.WHITE else Color.rgb(17, 24, 39)
        tv.setTextColor(color)
        if (cfg.shadowEnabled) {
            tv.setShadowLayer(2.4f * density, 0f, 1f * density, Color.argb(180, 0, 0, 0))
        } else {
            tv.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        }
    }

    fun toggleTextStyleQuickPanel() {
        postSafe {
            if (textStylePanelView != null) {
                dismissTextStyleQuickPanel()
            } else {
                showTextStyleQuickPanel()
            }
        }
    }

    fun dismissTextStyleQuickPanel() {
        postSafe {
            textStylePanelView?.let { v ->
                runCatching { windowManager.removeView(v) }
            }
            textStylePanelView = null
        }
    }

    private fun showTextStyleQuickPanel() {
        dismissTextStyleQuickPanel()
        val dark = isDarkGlass()
        val primaryInk = if (dark) Color.WHITE else Color.rgb(15, 23, 42)
        val secondaryInk = if (dark) Color.argb(200, 203, 213, 225) else Color.rgb(71, 85, 105)

        val panel = LiquidGlassSurfaceLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            updateStyle(dark = dark, frostValue = currentSettings.glassFrost, accent = currentSettings.floatingButtonAccentColor)
        }

        fun pushStyle(updated: OverlayTextStyleConfig) {
            currentSettings = currentSettings.copy(overlayTextStyle = updated)
            inPlaceOverlayView?.setTextStyleConfig(updated)
            applyLiveSubtitleTextStyle()
            callbacks.onTextStyleUpdated(updated)
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(context).apply {
            text = "แต่งข้อความแปลบนจอ"
            setTextColor(primaryInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val hideOverlayBtn = createLiquidActionPill("ซ่อนคำแปล", "#475569") {
            clearInPlaceOverlay()
            dismissResultCard()
            dismissAiAnswerSheet()
            dismissTextStyleQuickPanel()
        }
        val closeBtn = createLiquidVectorChip(OverlayVectorIcon.CLOSE_X, "#EF4444") {
            dismissTextStyleQuickPanel()
        }
        header.addView(titleTv)
        header.addView(hideOverlayBtn)
        header.addView(closeBtn)
        panel.addView(header)

        val presetScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val presetRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for (preset in OverlayTextStylePreset.entries) {
            presetRow.addView(createLiquidActionPill(preset.thaiLabel, "#0EA5E9") {
                pushStyle(preset.config)
                showTextStyleQuickPanel()
            })
        }
        presetScroll.addView(presetRow)
        panel.addView(presetScroll)

        val fontLabel = TextView(context).apply {
            text = "ขนาดตัวอักษร: ${(currentSettings.overlayTextStyle.fontScale * 100).toInt()}%"
            setTextColor(secondaryInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        val fontSeek = SeekBar(context).apply {
            max = 110
            progress = ((currentSettings.overlayTextStyle.fontScale - 0.70f) * 100f).toInt().coerceIn(0, 110)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val scale = (0.70f + p / 100f).coerceIn(0.70f, 1.80f)
                    fontLabel.text = "ขนาดตัวอักษร: ${(scale * 100).toInt()}%"
                    pushStyle(currentSettings.overlayTextStyle.copy(fontScale = scale))
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        panel.addView(fontLabel)
        panel.addView(fontSeek)

        val opacityLabel = TextView(context).apply {
            text = "ความทึบพื้นหลัง: ${(currentSettings.overlayTextStyle.bgOpacity * 100).toInt()}%"
            setTextColor(secondaryInk)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
        }
        val opacitySeek = SeekBar(context).apply {
            max = 100
            progress = (currentSettings.overlayTextStyle.bgOpacity * 100f).toInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val op = (p / 100f).coerceIn(0f, 1f)
                    opacityLabel.text = "ความทึบพื้นหลัง: $p%"
                    pushStyle(currentSettings.overlayTextStyle.copy(bgOpacity = op))
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        panel.addView(opacityLabel)
        panel.addView(opacitySeek)

        val colorRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        colorRow.addView(createLiquidActionPill("สีอัตโนมัติ", if (!currentSettings.overlayTextStyle.useCustomTextColor) "#0A84FF" else "#334155") {
            pushStyle(currentSettings.overlayTextStyle.copy(useCustomTextColor = false))
            showTextStyleQuickPanel()
        })
        val swatches = listOf(
            0xFFFFFFFF.toInt(),
            0xFF111827.toInt(),
            0xFFFFE066.toInt(),
            0xFF38BDF8.toInt(),
            0xFF34D399.toInt(),
            0xFFF472B6.toInt()
        )
        for (swatch in swatches) {
            val dot = View(context).apply {
                val sz = dp(26)
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginStart = dp(6) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(swatch)
                    val selected = currentSettings.overlayTextStyle.useCustomTextColor && currentSettings.overlayTextStyle.textColorArgb == swatch
                    setStroke(dp(if (selected) 2 else 1), if (selected) Color.parseColor("#38BDF8") else Color.argb(180, 255, 255, 255))
                }
                setOnClickListener {
                    pushStyle(currentSettings.overlayTextStyle.copy(useCustomTextColor = true, textColorArgb = swatch))
                    showTextStyleQuickPanel()
                }
            }
            colorRow.addView(dot)
        }
        panel.addView(colorRow)

        val toggleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            }
        }
        val st = currentSettings.overlayTextStyle
        toggleRow.addView(createLiquidActionPill(if (st.strokeEnabled) "ขอบอักษร: เปิด" else "ขอบอักษร: ปิด", if (st.strokeEnabled) "#0A84FF" else "#334155") {
            pushStyle(st.copy(strokeEnabled = !st.strokeEnabled))
            showTextStyleQuickPanel()
        })
        toggleRow.addView(createLiquidActionPill(if (st.isBold) "ตัวหนา: เปิด" else "ตัวหนา: ปิด", if (st.isBold) "#0A84FF" else "#334155") {
            pushStyle(st.copy(isBold = !st.isBold))
            showTextStyleQuickPanel()
        })
        toggleRow.addView(createLiquidActionPill(if (st.bgMode == OverlayBgMode.TRANSPARENT_OUTLINE) "พื้นใส: เปิด" else "พื้นใส: ปิด", if (st.bgMode == OverlayBgMode.TRANSPARENT_OUTLINE) "#8B5CF6" else "#334155") {
            val nextMode = if (st.bgMode == OverlayBgMode.TRANSPARENT_OUTLINE) OverlayBgMode.AUTO_SAMPLE else OverlayBgMode.TRANSPARENT_OUTLINE
            pushStyle(st.copy(bgMode = nextMode, strokeEnabled = nextMode == OverlayBgMode.TRANSPARENT_OUTLINE || st.strokeEnabled))
            showTextStyleQuickPanel()
        })
        panel.addView(toggleRow)

        val (realW, _) = resolveRealScreenSize()
        val params = WindowManager.LayoutParams(
            (realW * 0.90f).toInt().coerceAtMost(dp(360)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            // AUTO-REPAIR: disabled -- unresolved reference 'overlayWindowType' (was: overlayWindowType(),)
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(76)
        }
        textStylePanelView = panel
        runCatching { windowManager.addView(panel, params) }
    }

    private fun createLiquidVectorChip(icon: OverlayVectorIcon, colorHex: String, onClick: () -> Unit): VectorIconView {
        val base = Color.parseColor(colorHex)
        val dark = isDarkGlass()
        return VectorIconView(context, icon, Color.WHITE).apply {
            setPadding(dp(7), dp(7), dp(7), dp(7))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.argb(if (dark) 215 else 230, minOf(255, Color.red(base) + 32), minOf(255, Color.green(base) + 32), minOf(255, Color.blue(base) + 32)),
                    Color.argb(if (dark) 190 else 215, Color.red(base), Color.green(base), Color.blue(base))
                )
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), Color.argb(190, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                marginStart = dp(6)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createLiquidMiniChip(label: String, colorHex: String, onClick: () -> Unit): TextView {
        val base = Color.parseColor(colorHex)
        val dark = isDarkGlass()
        return TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.argb(if (dark) 210 else 225, minOf(255, Color.red(base) + 32), minOf(255, Color.green(base) + 32), minOf(255, Color.blue(base) + 32)),
                    Color.argb(if (dark) 185 else 210, Color.red(base), Color.green(base), Color.blue(base))
                )
            ).apply {
                cornerRadius = dp(99).toFloat()
                setStroke(dp(1), Color.argb(190, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
            setOnClickListener { v ->
                playJellyTap(v)
                onClick()
            }
        }
    }

    private fun createLiquidActionPill(label: String, colorHex: String, onClick: () -> Unit): TextView {
        val base = Color.parseColor(colorHex)
        return TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding(dp(15), dp(9), dp(15), dp(9))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.argb(232, minOf(255, Color.red(base) + 36), minOf(255, Color.green(base) + 36), minOf(255, Color.blue(base) + 36)),
                    Color.argb(218, Color.red(base), Color.green(base), Color.blue(base))
                )
            ).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.argb(210, 255, 255, 255))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
            setOnClickListener { v ->
                playJellyTap(v)
                onClick()
            }
        }
    }

    private fun playJellyTap(v: View) {
        v.animate().cancel()
        v.scaleX = 1.09f
        v.scaleY = 0.88f
        v.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(300L)
            .setInterpolator(OvershootInterpolator(2.0f))
            .start()
    }

    private fun copyToClipboard(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("AI Translation", text))
        Toast.makeText(context, "คัดลอกคำแปลแล้ว", Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    private companion object {
        private const val TAG = "FloatingOverlay"
    }
}
