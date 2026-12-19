package com.aiscreentranslator.service.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.aiscreentranslator.domain.model.BoundingBoxRect
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 100% Hardware-Accelerated (GPU) Google Gemini "Circle to Search / Circle to Ask" Freehand Overlay!
 *
 * Key reliability fixes in v2.3.0:
 * - Renders the pre-captured frozen screen directly inside the canvas (just like real Google Circle to Search!)
 *   so circling works smoothly on moving videos/webtoons and the spotlight cutout reveals crisp frozen pixels!
 * - ZERO `LAYER_TYPE_SOFTWARE`, ZERO CPU `BlurMaskFilter`, HyperOS-safe non-focusable touch window!
 * - NEVER silently auto-cancels on an accidental tiny tap: nudges user to drag a circle, with explicit top & bottom `✕` pills!
 * - Instant tactile finger halo + glowing Gemini gradient ribbon + twinkling 4-point sparkles (`✦`)
 */
@SuppressLint("ViewConstructor")
class GeminiCircleOverlayView(
    context: Context,
    initialMode: CircleActionMode = CircleActionMode.ASK_AI,
    private val isDark: Boolean = true,
    private var backdropBitmap: Bitmap? = null,
    private val onCircleSelected: (Rect, CircleActionMode) -> Unit,
    private val onCancelled: () -> Unit
) : View(context) {

    enum class CircleActionMode {
        ASK_AI,
        TRANSLATE
    }

    private data class Sparkle(
        val x: Float,
        val y: Float,
        val bornMs: Long,
        val maxRadiusPx: Float,
        val color: Int
    )

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density
    private val viewLoc = IntArray(2)
    private val fullViewRect = RectF()
    private val backdropPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private var currentMode: CircleActionMode = initialMode
    private var isDrawing = false
    private var isLockedOn = false
    private var lockProgress = 0f
    private var fingerX = -1000f
    private var fingerY = -1000f
    private var tapNudgeUntilMs = 0L

    private val strokePoints = mutableListOf<Pair<Float, Float>>()
    private val strokePath = Path()
    private val scrimPath = Path()
    private val sparkles = mutableListOf<Sparkle>()
    private var lastSparkleX = -1000f
    private var lastSparkleY = -1000f
    private var lockedRect: RectF? = null
    private var lockAnimator: ValueAnimator? = null
    private var lastTickMs = 0L

    // Interactive Top Liquid Glass Mode Pill + Bottom Thumb-Friendly Cancel Pill
    private val topPillRect = RectF()
    private val askTabRect = RectF()
    private val translateTabRect = RectF()
    private val cancelTabRect = RectF()
    private val bottomCancelRect = RectF()

    private val geminiColors = intArrayOf(
        Color.parseColor("#38BDF8"), // Sky Cyan
        Color.parseColor("#4285F4"), // Gemini Blue
        Color.parseColor("#8B5CF6"), // Gemini Indigo-Violet
        Color.parseColor("#E879F9"), // Radiant Pink-Magenta
        Color.parseColor("#38BDF8")
    )

    private val translateColors = intArrayOf(
        Color.parseColor("#0EA5E9"),
        Color.parseColor("#2F80FF"),
        Color.parseColor("#38BDF8"),
        Color.parseColor("#22D3EE")
    )

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(118, 6, 10, 24)
        style = Paint.Style.FILL
    }

    // Layered GPU-only edge aurora strokes (zero CPU BlurMaskFilter!)
    private val auroraOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(18f)
        alpha = 52
    }
    private val auroraMidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(8f)
        alpha = 115
    }
    private val auroraInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
        alpha = 215
    }

    // Layered GPU-only neon stroke (3 fast GPU passes = vibrant bloom at 120 FPS!)
    private val strokeBloomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(20f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val strokeMidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(9f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val strokeCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(245, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(3.2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fingerHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val bracketGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(12f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(4.2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
    }
    private val activeTabPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tabTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = dp(13f)
    }
    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(242, 241, 245, 249)
        textAlign = Paint.Align.CENTER
        textSize = dp(12.5f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val hintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 10, 15, 32)
        style = Paint.Style.FILL
    }

    // Only ticks while sparkles are alive (zero background CPU burn when waiting for finger!)
    private val sparkleTicker = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            if (sparkles.isNotEmpty() || isLockedOn) {
                invalidate()
                postOnAnimation(this)
            }
        }
    }

    init {
        isClickable = true
        isFocusable = true
        setWillNotDraw(false)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(sparkleTicker)
        lockAnimator?.cancel()
        backdropBitmap?.let { if (!it.isRecycled) it.recycle() }
        backdropBitmap = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateTopPillGeometry(w, h)
        rebuildShaders(w.toFloat(), h.toFloat())
    }

    private fun updateTopPillGeometry(w: Int, h: Int) {
        val pillW = min(w - dp(24f), dp(336f))
        val pillH = dp(46f)
        val topY = dp(44f)
        val leftX = (w - pillW) / 2f
        topPillRect.set(leftX, topY, leftX + pillW, topY + pillH)

        val pad = dp(4f)
        val closeW = dp(44f)
        val segAreaW = pillW - pad * 3f - closeW
        val segW = segAreaW / 2f

        askTabRect.set(leftX + pad, topY + pad, leftX + pad + segW, topY + pillH - pad)
        translateTabRect.set(askTabRect.right + pad * 0.5f, topY + pad, askTabRect.right + pad * 0.5f + segW, topY + pillH - pad)
        cancelTabRect.set(topPillRect.right - pad - closeW, topY + pad, topPillRect.right - pad, topY + pillH - pad)

        val botW = dp(136f)
        val botH = dp(40f)
        val botY = (h - dp(56f) - botH).coerceAtLeast(topPillRect.bottom + dp(60f))
        bottomCancelRect.set((w - botW) / 2f, botY, (w + botW) / 2f, botY + botH)
    }

    private fun rebuildShaders(w: Float, h: Float) {
        val palette = if (currentMode == CircleActionMode.ASK_AI) geminiColors else translateColors
        val strokeShader = LinearGradient(0f, 0f, w.coerceAtLeast(1f), h.coerceAtLeast(1f), palette, null, Shader.TileMode.CLAMP)
        auroraOuterPaint.shader = strokeShader
        auroraMidPaint.shader = strokeShader
        auroraInnerPaint.shader = strokeShader
        strokeBloomPaint.shader = strokeShader
        strokeMidPaint.shader = strokeShader
        bracketGlowPaint.shader = strokeShader
        bracketPaint.shader = strokeShader
        fingerHaloPaint.shader = strokeShader
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (topPillRect.isEmpty) {
            updateTopPillGeometry(width, height)
            rebuildShaders(w, h)
        }

        val now = SystemClock.uptimeMillis()

        // 0. Draw pre-captured frozen screen directly inside canvas so video/scroll freezes cleanly under Gemini spotlight!
        val bmp = backdropBitmap
        if (bmp != null && !bmp.isRecycled) {
            fullViewRect.set(0f, 0f, w, h)
            canvas.drawBitmap(bmp, null, fullViewRect, backdropPaint)
        }

        // 1. GPU-native translucent scrim with optional spotlight cutout (Path EVEN_ODD — ZERO software layer!)
        val lockR = lockedRect
        if (isLockedOn && lockR != null) {
            val radius = dp(18f)
            scrimPath.reset()
            scrimPath.fillType = Path.FillType.EVEN_ODD
            scrimPath.addRect(0f, 0f, w, h, Path.Direction.CW)
            scrimPath.addRoundRect(lockR, radius, radius, Path.Direction.CW)
            canvas.drawPath(scrimPath, scrimPaint)
            drawGeminiCornerBrackets(canvas, lockR, radius)
        } else {
            canvas.drawRect(0f, 0f, w, h, scrimPaint)
        }

        // 2. Crisp GPU Gemini 4-Color Edge Aurora Halo
        val inset = dp(4f)
        val edgeR = dp(26f)
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, edgeR, edgeR, auroraOuterPaint)
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, edgeR, edgeR, auroraMidPaint)
        canvas.drawRoundRect(inset, inset, w - inset, h - inset, edgeR, edgeR, auroraInnerPaint)

        // 3. Freehand Luminous Gemini Ribbon Stroke (120 FPS GPU!)
        if (!strokePath.isEmpty) {
            val fade = if (isLockedOn) (1f - lockProgress * 0.65f).coerceIn(0.25f, 1f) else 1f
            strokeBloomPaint.alpha = (88 * fade).toInt()
            strokeMidPaint.alpha = (242 * fade).toInt()
            strokeCorePaint.alpha = (248 * fade).toInt()
            canvas.drawPath(strokePath, strokeBloomPaint)
            canvas.drawPath(strokePath, strokeMidPaint)
            canvas.drawPath(strokePath, strokeCorePaint)
        }

        // 4. Instant tactile glowing halo right under user's finger while drawing
        if (isDrawing && fingerX >= 0f && fingerY >= 0f) {
            fingerHaloPaint.alpha = 110
            canvas.drawCircle(fingerX, fingerY, dp(18f), fingerHaloPaint)
            fingerHaloPaint.alpha = 235
            canvas.drawCircle(fingerX, fingerY, dp(6f), fingerHaloPaint)
        }

        // 5. Floating 4-Point Gemini Sparkles (`✦`)
        drawSparkles(canvas, now)

        // 6. Top Liquid Glass Mode Toggle Pill + Hint + Bottom Cancel Pill
        drawTopModeBar(canvas, now)
        drawBottomCancelPill(canvas)
    }

    private fun drawGeminiCornerBrackets(canvas: Canvas, rect: RectF, radius: Float) {
        val arm = min(dp(24f), min(rect.width(), rect.height()) * 0.30f)
        val p = Path()

        p.moveTo(rect.left, rect.top + arm)
        p.lineTo(rect.left, rect.top + radius)
        p.quadTo(rect.left, rect.top, rect.left + radius, rect.top)
        p.lineTo(rect.left + arm, rect.top)

        p.moveTo(rect.right - arm, rect.top)
        p.lineTo(rect.right - radius, rect.top)
        p.quadTo(rect.right, rect.top, rect.right, rect.top + radius)
        p.lineTo(rect.right, rect.top + arm)

        p.moveTo(rect.right, rect.bottom - arm)
        p.lineTo(rect.right, rect.bottom - radius)
        p.quadTo(rect.right, rect.bottom, rect.right - radius, rect.bottom)
        p.lineTo(rect.right - arm, rect.bottom)

        p.moveTo(rect.left + arm, rect.bottom)
        p.lineTo(rect.left + radius, rect.bottom)
        p.quadTo(rect.left, rect.bottom, rect.left, rect.bottom - radius)
        p.lineTo(rect.left, rect.bottom - arm)

        bracketGlowPaint.alpha = 85
        bracketPaint.alpha = 250
        canvas.drawPath(p, bracketGlowPaint)
        canvas.drawPath(p, bracketPaint)
    }

    private fun drawSparkles(canvas: Canvas, now: Long) {
        val iter = sparkles.iterator()
        while (iter.hasNext()) {
            val sp = iter.next()
            val age = (now - sp.bornMs).toFloat()
            val lifeMs = 580f
            if (age > lifeMs) {
                iter.remove()
                continue
            }
            val u = (age / lifeMs).coerceIn(0f, 1f)
            val scale = sin(u * Math.PI).toFloat()
            val r = sp.maxRadiusPx * scale
            if (r < 1f) continue
            sparklePaint.color = sp.color
            sparklePaint.alpha = ((1f - u) * 245).toInt().coerceIn(0, 255)
            drawFourPointStar(canvas, sp.x, sp.y, r)
        }
    }

    private fun drawFourPointStar(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val inner = r * 0.28f
        val star = Path().apply {
            moveTo(cx, cy - r)
            quadTo(cx + inner * 0.6f, cy - inner * 0.6f, cx + r, cy)
            quadTo(cx + inner * 0.6f, cy + inner * 0.6f, cx, cy + r)
            quadTo(cx - inner * 0.6f, cy + inner * 0.6f, cx - r, cy)
            quadTo(cx - inner * 0.6f, cy - inner * 0.6f, cx, cy - r)
            close()
        }
        canvas.drawPath(star, sparklePaint)
    }

    private fun drawTopModeBar(canvas: Canvas, now: Long) {
        val pillRadius = topPillRect.height() / 2f
        pillBgPaint.color = if (isDark) Color.argb(228, 15, 21, 40) else Color.argb(236, 245, 249, 255)
        pillStrokePaint.color = Color.argb(if (isDark) 140 else 220, 255, 255, 255)
        canvas.drawRoundRect(topPillRect, pillRadius, pillRadius, pillBgPaint)
        canvas.drawRoundRect(topPillRect, pillRadius, pillRadius, pillStrokePaint)

        val activeRect = if (currentMode == CircleActionMode.ASK_AI) askTabRect else translateTabRect
        val activePalette = if (currentMode == CircleActionMode.ASK_AI) {
            intArrayOf(Color.parseColor("#4285F4"), Color.parseColor("#8B5CF6"))
        } else {
            intArrayOf(Color.parseColor("#0A84FF"), Color.parseColor("#38BDF8"))
        }
        activeTabPaint.shader = LinearGradient(
            activeRect.left, activeRect.top, activeRect.right, activeRect.bottom,
            activePalette, null, Shader.TileMode.CLAMP
        )
        val tabRadius = activeRect.height() / 2f
        canvas.drawRoundRect(activeRect, tabRadius, tabRadius, activeTabPaint)

        val baselineOffset = -(tabTextPaint.descent() + tabTextPaint.ascent()) / 2f

        tabTextPaint.color = if (currentMode == CircleActionMode.ASK_AI) {
            Color.WHITE
        } else {
            if (isDark) Color.parseColor("#CBD5E1") else Color.parseColor("#334155")
        }
        canvas.drawText("วงถาม AI", askTabRect.centerX(), askTabRect.centerY() + baselineOffset, tabTextPaint)

        tabTextPaint.color = if (currentMode == CircleActionMode.TRANSLATE) {
            Color.WHITE
        } else {
            if (isDark) Color.parseColor("#CBD5E1") else Color.parseColor("#334155")
        }
        canvas.drawText("วงแปล", translateTabRect.centerX(), translateTabRect.centerY() + baselineOffset, tabTextPaint)

        tabTextPaint.color = if (isDark) Color.parseColor("#FCA5A5") else Color.parseColor("#DC2626")
        canvas.drawText("ปิด", cancelTabRect.centerX(), cancelTabRect.centerY() + baselineOffset, tabTextPaint)

        // Compact high-contrast caption pill below mode bar (highlights if user just tapped instead of dragging!)
        val showNudge = now < tapNudgeUntilMs
        val hint = when {
            showNudge -> "ลากนิ้วค้างแล้ววงรอบข้อความหรือรูปที่ต้องการ"
            currentMode == CircleActionMode.ASK_AI -> "ใช้นิ้ววงกลมหรือขีดเส้นใต้รอบสิ่งที่อยากให้ AI หาคำตอบ"
            else -> "ใช้นิ้ววงกลมหรือขีดเส้นใต้รอบข้อความที่ต้องการแปล"
        }
        hintBgPaint.color = if (showNudge) Color.argb(225, 79, 70, 229) else Color.argb(180, 10, 15, 32)
        val hintW = hintTextPaint.measureText(hint) + dp(24f)
        val hintTop = topPillRect.bottom + dp(8f)
        val hintRect = RectF(width / 2f - hintW / 2f, hintTop, width / 2f + hintW / 2f, hintTop + dp(26f))
        canvas.drawRoundRect(hintRect, dp(13f), dp(13f), hintBgPaint)
        val hintBase = hintRect.centerY() - (hintTextPaint.descent() + hintTextPaint.ascent()) / 2f
        canvas.drawText(hint, width / 2f, hintBase, hintTextPaint)
    }

    private fun drawBottomCancelPill(canvas: Canvas) {
        if (isLockedOn) return
        val r = bottomCancelRect.height() / 2f
        pillBgPaint.color = Color.argb(215, 16, 22, 42)
        pillStrokePaint.color = Color.argb(155, 255, 255, 255)
        canvas.drawRoundRect(bottomCancelRect, r, r, pillBgPaint)
        canvas.drawRoundRect(bottomCancelRect, r, r, pillStrokePaint)
        tabTextPaint.color = Color.parseColor("#FCA5A5")
        val base = bottomCancelRect.centerY() - (tabTextPaint.descent() + tabTextPaint.ascent()) / 2f
        canvas.drawText("ยกเลิก", bottomCancelRect.centerX(), base, tabTextPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isLockedOn) return true

        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (topPillRect.isEmpty && width > 0) updateTopPillGeometry(width, height)
                // Bottom Cancel pill hit check
                val hitBottomCancel = RectF(bottomCancelRect).apply { inset(-dp(10f), -dp(10f)) }
                if (hitBottomCancel.contains(x, y)) {
                    onCancelled()
                    return true
                }
                // Expand hit box slightly around top pill for easy thumb tap
                val hitPill = RectF(topPillRect.left - dp(6f), topPillRect.top - dp(8f), topPillRect.right + dp(6f), topPillRect.bottom + dp(8f))
                if (hitPill.contains(x, y)) {
                    when {
                        x >= cancelTabRect.left - dp(6f) -> onCancelled()
                        x <= askTabRect.right + dp(2f) -> {
                            currentMode = CircleActionMode.ASK_AI
                            rebuildShaders(width.toFloat(), height.toFloat())
                            invalidate()
                        }
                        else -> {
                            currentMode = CircleActionMode.TRANSLATE
                            rebuildShaders(width.toFloat(), height.toFloat())
                            invalidate()
                        }
                    }
                    return true
                }

                isDrawing = true
                fingerX = x
                fingerY = y
                strokePoints.clear()
                strokePath.reset()
                strokePoints.add(x to y)
                strokePath.moveTo(x, y)
                lastSparkleX = x
                lastSparkleY = y
                spawnSparkle(x, y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isDrawing) {
                    isDrawing = true
                    strokePoints.clear()
                    strokePath.reset()
                    strokePoints.add(x to y)
                    strokePath.moveTo(x, y)
                }
                fingerX = x
                fingerY = y
                // Process batched historical points for silky high-refresh circles!
                val historySize = event.historySize
                for (hIdx in 0 until historySize) {
                    appendStrokePoint(event.getHistoricalX(hIdx), event.getHistoricalY(hIdx))
                }
                appendStrokePoint(x, y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!isDrawing) return true
                isDrawing = false
                appendStrokePoint(x, y)
                strokePath.lineTo(x, y)

                val bbox = computeCircledCropRect(strokePoints, width, height, density)
                if (bbox == null) {
                    // NEVER silently close on an accidental tap! Reset stroke and show helpful drag nudge!
                    strokePoints.clear()
                    strokePath.reset()
                    tapNudgeUntilMs = SystemClock.uptimeMillis() + 1600L
                    spawnSparkle(x, y)
                    invalidate()
                } else {
                    beginLockOnAnimation(bbox)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                isDrawing = false
                strokePoints.clear()
                strokePath.reset()
                invalidate()
                return true
            }
        }
        return true
    }

    private fun appendStrokePoint(x: Float, y: Float) {
        val prev = strokePoints.lastOrNull()
        if (prev == null) {
            strokePoints.add(x to y)
            strokePath.moveTo(x, y)
            return
        }
        if (hypot(x - prev.first, y - prev.second) >= dp(1.5f)) {
            val midX = (prev.first + x) / 2f
            val midY = (prev.second + y) / 2f
            strokePath.quadTo(prev.first, prev.second, midX, midY)
            strokePoints.add(x to y)
            if (hypot(x - lastSparkleX, y - lastSparkleY) >= dp(24f)) {
                lastSparkleX = x
                lastSparkleY = y
                spawnSparkle(x, y)
            }
        }
    }

    private fun spawnSparkle(x: Float, y: Float) {
        val palette = if (currentMode == CircleActionMode.ASK_AI) geminiColors else translateColors
        val angle = sparkles.size * 1.9f
        val jitter = dp(10f)
        sparkles.add(
            Sparkle(
                x = x + cos(angle) * jitter,
                y = y + sin(angle) * jitter,
                bornMs = SystemClock.uptimeMillis(),
                maxRadiusPx = dp(6f + (sparkles.size % 3) * 2.5f),
                color = palette[sparkles.size % palette.size]
            )
        )
        if (sparkles.size > 32) sparkles.removeAt(0)
        val now = SystemClock.uptimeMillis()
        if (now - lastTickMs > 120L) {
            lastTickMs = now
            removeCallbacks(sparkleTicker)
            postOnAnimation(sparkleTicker)
        }
    }

    private fun beginLockOnAnimation(localBbox: BoundingBoxRect) {
        isLockedOn = true
        val rectF = RectF(localBbox.left.toFloat(), localBbox.top.toFloat(), localBbox.right.toFloat(), localBbox.bottom.toFloat())
        lockedRect = rectF

        spawnSparkle(rectF.left, rectF.top)
        spawnSparkle(rectF.right, rectF.top)
        spawnSparkle(rectF.right, rectF.bottom)
        spawnSparkle(rectF.left, rectF.bottom)

        // Convert view-local rect into exact physical screen coordinates (handles status-bar/cutout offset on ALL OEM ROMs!)
        getLocationOnScreen(viewLoc)
        val screenRect = Rect(
            (localBbox.left + viewLoc[0]).coerceAtLeast(0),
            (localBbox.top + viewLoc[1]).coerceAtLeast(0),
            (localBbox.right + viewLoc[0]).coerceAtLeast(1),
            (localBbox.bottom + viewLoc[1]).coerceAtLeast(1)
        )
        val chosenMode = currentMode

        lockAnimator?.cancel()
        lockAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 190L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                lockProgress = anim.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    onCircleSelected(screenRect, chosenMode)
                }
            })
            start()
        }
    }

    companion object {
        /**
         * Pure-Kotlin Circle / Lasso / Underline / Box bounding-box resolver!
         * - Freehand Circle / Loop / Box: wraps stroke tightly + breathing margin so edge letters aren't clipped.
         * - Horizontal Underline / Highlight (wide & thin): auto-expands vertically upward so the entire underlined text line is captured!
         * - Vertical Mark (tall & narrow): auto-expands horizontally for vertical text columns!
         * - Tiny accidental tap (< 14dp span): returns null (stays open with drag nudge!).
         */
        fun computeCircledCropRect(
            points: List<Pair<Float, Float>>,
            screenWidth: Int,
            screenHeight: Int,
            density: Float
        ): BoundingBoxRect? {
            if (points.size < 2 || screenWidth <= 0 || screenHeight <= 0) return null
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = Float.MIN_VALUE
            var maxY = Float.MIN_VALUE

            for ((px, py) in points) {
                if (px < minX) minX = px
                if (py < minY) minY = py
                if (px > maxX) maxX = px
                if (py > maxY) maxY = py
            }

            val rawW = maxX - minX
            val rawH = maxY - minY
            val minGestureSpan = 14f * density
            if (rawW < minGestureSpan && rawH < minGestureSpan) return null

            val padH = 12f * density
            val padV = 10f * density
            val isHorizontalUnderline = rawW >= 44f * density && rawH < 38f * density
            val isVerticalMark = rawH >= 44f * density && rawW < 38f * density

            val left = if (isVerticalMark) minX - 24f * density else minX - padH
            val right = if (isVerticalMark) maxX + 24f * density else maxX + padH
            val top = if (isHorizontalUnderline) minY - 42f * density else minY - padV
            val bottom = if (isHorizontalUnderline) maxY + 18f * density else maxY + padV

            val clampedL = left.roundToInt().coerceIn(0, (screenWidth - 2).coerceAtLeast(0))
            val clampedT = top.roundToInt().coerceIn(0, (screenHeight - 2).coerceAtLeast(0))
            val clampedR = right.roundToInt().coerceIn(clampedL + 1, screenWidth)
            val clampedB = bottom.roundToInt().coerceIn(clampedT + 1, screenHeight)
            return BoundingBoxRect(clampedL, clampedT, clampedR, clampedB)
        }
    }
}
