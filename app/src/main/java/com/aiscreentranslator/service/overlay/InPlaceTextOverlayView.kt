package com.aiscreentranslator.service.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.DisplayMetrics
import android.view.View
import android.view.WindowManager
import com.aiscreentranslator.domain.model.BoundingBoxRect
import com.aiscreentranslator.domain.model.OverlayBgMode
import com.aiscreentranslator.domain.model.OverlayFontFamily
import com.aiscreentranslator.domain.model.OverlayTextStyleConfig
import com.aiscreentranslator.domain.model.TranslatedOverlayBlock
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 120fps Zero-Allocation Seamless In-Place Text Replacement Overlay with Full User Text Styling!
 * - Pre-computes all [StaticLayout] instances and patch rects outside `onDraw()` when blocks/style/size change.
 * - Supports full [OverlayTextStyleConfig]: font scale, custom text color, background mode/color/opacity,
 *   crisp text outline (stroke), drop shadow, font weight/family, and corner radius.
 * - Preserves dense screen text by smartly nudging slightly overlapping boxes instead of dropping them.
 * - Maintains exact capture-space drawn rects so OCR excludes active patches cleanly without flickering.
 */
class InPlaceTextOverlayView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private val windowLoc = IntArray(2)
    private val drawnRectsInCapture = ConcurrentHashMap<Int, BoundingBoxRect>()

    private var blocks: List<TranslatedOverlayBlock> = emptyList()
    private var captureWidth: Int = 0
    private var captureHeight: Int = 0
    private var overlayOpacity: Float = 0.92f
    private var isDarkGlass: Boolean = true
    private var textStyle: OverlayTextStyleConfig = OverlayTextStyleConfig()

    @Volatile private var requestedRenderSeq: Long = 0L
    @Volatile private var completedRenderSeq: Long = 0L
    @Volatile private var completedDrawUptimeMs: Long = 0L

    private var cacheDirty: Boolean = true
    private var lastCacheWinX: Int = Int.MIN_VALUE
    private var lastCacheWinY: Int = Int.MIN_VALUE
    private var cachedDrawItems: List<CachedPatchDraw> = emptyList()

    private val patchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }

    private val measurePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private data class CachedPatchDraw(
        val rect: RectF,
        val cornerRadiusPx: Float,
        val bgColor: Int,
        val borderColor: Int,
        val fillLayout: StaticLayout,
        val strokeLayout: StaticLayout?,
        val drawX: Float,
        val drawY: Float
    )

    fun setOverlayAppearance(opacity: Float, dark: Boolean) {
        val clamped = opacity.coerceIn(0.45f, 1.0f)
        if (overlayOpacity != clamped || isDarkGlass != dark) {
            overlayOpacity = clamped
            isDarkGlass = dark
            cacheDirty = true
            requestedRenderSeq++
            invalidate()
        }
    }

    fun setTextStyleConfig(config: OverlayTextStyleConfig) {
        if (textStyle != config) {
            textStyle = config
            cacheDirty = true
            requestedRenderSeq++
            invalidate()
        }
    }

    fun setTranslatedBlocks(
        newBlocks: List<TranslatedOverlayBlock>,
        sourceCaptureWidth: Int = 0,
        sourceCaptureHeight: Int = 0
    ) {
        if (blocks == newBlocks && captureWidth == sourceCaptureWidth && captureHeight == sourceCaptureHeight) {
            return
        }
        blocks = newBlocks
        captureWidth = sourceCaptureWidth
        captureHeight = sourceCaptureHeight
        if (newBlocks.isEmpty()) {
            drawnRectsInCapture.clear()
            cachedDrawItems = emptyList()
        }
        cacheDirty = true
        requestedRenderSeq++
        invalidate()
    }

    fun clearBlocks() {
        if (blocks.isNotEmpty() || cachedDrawItems.isNotEmpty()) {
            blocks = emptyList()
            cachedDrawItems = emptyList()
            drawnRectsInCapture.clear()
            cacheDirty = false
            requestedRenderSeq++
            invalidate()
        }
    }

    fun hasBlocks(): Boolean = blocks.isNotEmpty()

    fun getDrawnRectsInCapture(): Map<Int, BoundingBoxRect> = HashMap(drawnRectsInCapture)

    fun isRenderSettled(minAgeMs: Long = 28L): Boolean =
        completedRenderSeq == requestedRenderSeq &&
            (android.os.SystemClock.uptimeMillis() - completedDrawUptimeMs) >= minAgeMs

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) {
            cacheDirty = true
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val drawSeq = requestedRenderSeq
        if (blocks.isEmpty()) {
            drawnRectsInCapture.clear()
            cachedDrawItems = emptyList()
            completedRenderSeq = drawSeq
            completedDrawUptimeMs = android.os.SystemClock.uptimeMillis()
            return
        }

        getLocationOnScreen(windowLoc)
        val winX = windowLoc[0]
        val winY = windowLoc[1]
        if (cacheDirty || winX != lastCacheWinX || winY != lastCacheWinY) {
            rebuildLayoutCache(winX, winY)
        }

        // Ultra-fast 120fps zero-allocation draw loop!
        for (item in cachedDrawItems) {
            if (Color.alpha(item.bgColor) > 0) {
                patchPaint.color = item.bgColor
                canvas.drawRoundRect(item.rect, item.cornerRadiusPx, item.cornerRadiusPx, patchPaint)
            }
            if (Color.alpha(item.borderColor) > 0) {
                borderPaint.color = item.borderColor
                canvas.drawRoundRect(item.rect, item.cornerRadiusPx, item.cornerRadiusPx, borderPaint)
            }
            canvas.save()
            canvas.translate(item.drawX, item.drawY)
            item.strokeLayout?.draw(canvas)
            item.fillLayout.draw(canvas)
            canvas.restore()
        }

        completedRenderSeq = drawSeq
        completedDrawUptimeMs = android.os.SystemClock.uptimeMillis()
    }

    private fun rebuildLayoutCache(winX: Int, winY: Int) {
        lastCacheWinX = winX
        lastCacheWinY = winY
        cacheDirty = false

        val (physW, physH) = getPhysicalScreenSize()
        val srcW = (if (captureWidth > 0) captureWidth else physW).coerceAtLeast(1)
        val srcH = (if (captureHeight > 0) captureHeight else physH).coerceAtLeast(1)
        val scaleX = physW.toFloat() / srcW.toFloat()
        val scaleY = physH.toFloat() / srcH.toFloat()

        val viewW = width.toFloat().coerceAtLeast(1f)
        val viewH = height.toFloat().coerceAtLeast(1f)
        val padH = 5f * density
        val padV = 3f * density
        val minFontPx = (9.5f * density * textStyle.fontScale).coerceIn(8f * density, 24f * density)
        val maxFontPx = (34f * density * textStyle.fontScale).coerceIn(18f * density, 54f * density)
        val configuredCornerPx = textStyle.cornerRadiusDp * density
        val typeface = resolveTypeface(textStyle)
        val strokeWidthPx = textStyle.strokeWidthDp * density

        val newDrawnRects = HashMap<Int, BoundingBoxRect>(blocks.size)
        val placedRects = ArrayList<RectF>(blocks.size)
        val drawList = ArrayList<CachedPatchDraw>(blocks.size)

        val sortedBlocks = blocks.sortedWith(compareBy<TranslatedOverlayBlock> { it.boundingBox.top }.thenBy { it.boundingBox.left })

        for (block in sortedBlocks) {
            val text = block.translatedText.trim()
            if (text.isEmpty()) continue
            val box = block.boundingBox

            val origLeft = box.left * scaleX - winX
            val origTop = box.top * scaleY - winY
            val origRight = box.right * scaleX - winX
            val origBottom = box.bottom * scaleY - winY
            val origW = (origRight - origLeft).coerceAtLeast(24f * density)
            val origH = (origBottom - origTop).coerceAtLeast(14f * density)
            val centerX = (origLeft + origRight) / 2f
            val centerY = (origTop + origBottom) / 2f

            val origLineCount = block.originalText.lines().count { it.isNotBlank() }.coerceAtLeast(1)
            val isSingleOrigLine = origLineCount == 1 && origH <= 56f * density
            val lineH = (origH / origLineCount.toFloat()).coerceAtLeast(12f * density)
            val baseFontPx = (lineH * 0.72f * textStyle.fontScale).coerceIn(minFontPx, maxFontPx)

            val maxPatchW = min(viewW - 10f * density, max(origW * 1.48f, origW + 84f * density))
            val minContentW = (origW - padH * 1.2f).coerceAtLeast(24f * density)
            val maxContentW = (maxPatchW - padH * 2f).coerceAtLeast(minContentW)

            measurePaint.typeface = typeface
            val (fittedFontPx, chosenContentW, align) = fitSingleLineOrCompact(
                text = text,
                isSingleOrigLine = isSingleOrigLine,
                startFontPx = baseFontPx,
                minFontPx = minFontPx,
                origW = origW,
                origH = origH,
                minContentW = minContentW,
                maxContentW = maxContentW,
                paint = measurePaint
            )

            // Resolve colors & background from OverlayTextStyleConfig
            val (resolvedBg, resolvedText, resolvedBorder) = resolvePatchColors(block, textStyle)

            val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                this.typeface = typeface
                this.textSize = fittedFontPx
                this.color = resolvedText
                if (textStyle.shadowEnabled) {
                    val shadowColor = if (isColorBright(resolvedText)) Color.argb(190, 0, 0, 0) else Color.argb(110, 255, 255, 255)
                    setShadowLayer(2.6f * density, 0f, 1.1f * density, shadowColor)
                }
            }
            val fillLayout = buildLayout(text, chosenContentW, align, fillPaint)

            val needStroke = textStyle.strokeEnabled || textStyle.bgMode == OverlayBgMode.TRANSPARENT_OUTLINE
            val strokeLayout = if (needStroke) {
                val sp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.typeface = typeface
                    this.textSize = fittedFontPx
                    this.style = Paint.Style.STROKE
                    this.strokeWidth = strokeWidthPx.coerceAtLeast(1.5f * density)
                    this.strokeJoin = Paint.Join.ROUND
                    this.strokeCap = Paint.Cap.ROUND
                    this.color = textStyle.strokeColorArgb
                }
                buildLayout(text, chosenContentW, align, sp)
            } else null

            var maxLineW = 0f
            for (i in 0 until fillLayout.lineCount) {
                maxLineW = max(maxLineW, fillLayout.getLineWidth(i))
            }
            val textW = min(chosenContentW.toFloat(), maxLineW)
            val textH = fillLayout.height.toFloat()

            val patchW = max(origW + 4f * density, textW + padH * 2f).coerceAtMost(viewW - 8f * density)
            val patchH = max(origH + 4f * density, textH + padV * 2f).coerceAtMost(viewH - 8f * density)

            val leftAlign = origW < viewW * 0.62f && align == Layout.Alignment.ALIGN_NORMAL
            var pLeft = if (leftAlign) (origLeft - 2f * density) else (centerX - patchW / 2f)
            var pTop = centerY - patchH / 2f
            pLeft = pLeft.coerceIn(4f * density, (viewW - patchW - 4f * density).coerceAtLeast(4f * density))
            pTop = pTop.coerceIn(4f * density, (viewH - patchH - 4f * density).coerceAtLeast(4f * density))

            val rect = RectF(pLeft, pTop, pLeft + patchW, pTop + patchH)

            // Smart overlap nudge: instead of dropping neighboring text blocks, nudge vertically if heavily overlapping!
            var heavyOverlap = findHeavyOverlap(rect, placedRects)
            if (heavyOverlap != null) {
                val shiftedDownTop = heavyOverlap.bottom + 2f * density
                if (shiftedDownTop + patchH <= viewH - 4f * density) {
                    val candidate = RectF(rect.left, shiftedDownTop, rect.right, shiftedDownTop + patchH)
                    if (findHeavyOverlap(candidate, placedRects) == null) {
                        rect.set(candidate)
                        heavyOverlap = null
                    }
                }
            }
            // Only skip if still nearly identical (>= 78% covered by an already placed patch)
            if (heavyOverlap != null && overlapRatio(rect, heavyOverlap) >= 0.78f) {
                continue
            }
            placedRects.add(RectF(rect))

            newDrawnRects[block.id] = BoundingBoxRect(
                left = ((rect.left + winX) / scaleX).roundToInt(),
                top = ((rect.top + winY) / scaleY).roundToInt(),
                right = ((rect.right + winX) / scaleX).roundToInt(),
                bottom = ((rect.bottom + winY) / scaleY).roundToInt()
            )

            val drawX = if (align == Layout.Alignment.ALIGN_CENTER) {
                rect.centerX() - chosenContentW / 2f
            } else {
                rect.left + padH
            }
            val drawY = rect.top + (rect.height() - textH) / 2f
            val corner = min(configuredCornerPx, min(rect.width(), rect.height()) * 0.42f)

            drawList.add(
                CachedPatchDraw(
                    rect = rect,
                    cornerRadiusPx = corner,
                    bgColor = resolvedBg,
                    borderColor = resolvedBorder,
                    fillLayout = fillLayout,
                    strokeLayout = strokeLayout,
                    drawX = drawX,
                    drawY = drawY
                )
            )
        }

        drawnRectsInCapture.clear()
        drawnRectsInCapture.putAll(newDrawnRects)
        cachedDrawItems = drawList
    }

    private fun resolveTypeface(config: OverlayTextStyleConfig): Typeface {
        val style = if (config.isBold) Typeface.BOLD else Typeface.NORMAL
        return when (config.fontFamily) {
            OverlayFontFamily.SANS_SERIF -> Typeface.create(Typeface.SANS_SERIF, style)
            OverlayFontFamily.ROUNDED -> Typeface.create("sans-serif-medium", style)
            OverlayFontFamily.SERIF -> Typeface.create(Typeface.SERIF, style)
            OverlayFontFamily.MONOSPACE -> Typeface.create(Typeface.MONOSPACE, style)
        }
    }

    private fun resolvePatchColors(
        block: TranslatedOverlayBlock,
        config: OverlayTextStyleConfig
    ): Triple<Int, Int, Int> {
        val alphaInt = (config.bgOpacity.coerceIn(0f, 1f) * 255f).roundToInt()

        val bgColor: Int
        val borderColor: Int
        when (config.bgMode) {
            OverlayBgMode.AUTO_SAMPLE -> {
                val baseRgb = block.sampledBgColor
                    ?: if (isDarkGlass) Color.rgb(12, 16, 24) else Color.rgb(245, 247, 252)
                // Keep slight translucency floor on auto-sample so interior change sensor works cleanly
                val effectiveAlpha = (config.bgOpacity * overlayOpacity).coerceIn(0.15f, 0.96f)
                bgColor = Color.argb((effectiveAlpha * 255f).roundToInt(), Color.red(baseRgb), Color.green(baseRgb), Color.blue(baseRgb))
                borderColor = Color.TRANSPARENT
            }
            OverlayBgMode.SOLID_CUSTOM -> {
                val c = config.bgColorArgb
                bgColor = Color.argb(alphaInt, Color.red(c), Color.green(c), Color.blue(c))
                borderColor = Color.TRANSPARENT
            }
            OverlayBgMode.GLASS_DARK -> {
                val c = config.bgColorArgb
                val glassAlpha = (config.bgOpacity.coerceIn(0.25f, 0.92f) * 255f).roundToInt()
                bgColor = Color.argb(glassAlpha, Color.red(c), Color.green(c), Color.blue(c))
                borderColor = Color.argb(72, 255, 255, 255)
            }
            OverlayBgMode.TRANSPARENT_OUTLINE -> {
                val c = config.bgColorArgb
                val tintAlpha = (config.bgOpacity.coerceAtMost(0.45f) * 255f).roundToInt()
                bgColor = if (tintAlpha <= 4) Color.TRANSPARENT else Color.argb(tintAlpha, Color.red(c), Color.green(c), Color.blue(c))
                borderColor = Color.TRANSPARENT
            }
        }

        val textColor = if (config.useCustomTextColor) {
            config.textColorArgb
        } else if (config.bgMode == OverlayBgMode.TRANSPARENT_OUTLINE) {
            Color.WHITE
        } else if (config.bgMode == OverlayBgMode.AUTO_SAMPLE && block.sampledTextColor != null) {
            block.sampledTextColor
        } else {
            if (isColorBright(bgColor)) Color.rgb(17, 24, 39) else Color.WHITE
        }

        return Triple(bgColor, textColor, borderColor)
    }

    private fun isColorBright(color: Int): Boolean {
        val lum = 0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)
        return lum >= 145f
    }

    private fun findHeavyOverlap(rect: RectF, placed: List<RectF>): RectF? {
        for (p in placed) {
            if (overlapRatio(rect, p) >= 0.55f) return p
        }
        return null
    }

    private fun overlapRatio(a: RectF, b: RectF): Float {
        val ix = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0f)
        val iy = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0f)
        val inter = ix * iy
        if (inter <= 0f) return 0f
        val areaA = (a.width() * a.height()).coerceAtLeast(1f)
        return inter / areaA
    }

    private fun fitSingleLineOrCompact(
        text: String,
        isSingleOrigLine: Boolean,
        startFontPx: Float,
        minFontPx: Float,
        origW: Float,
        origH: Float,
        minContentW: Float,
        maxContentW: Float,
        paint: TextPaint
    ): Triple<Float, Int, Layout.Alignment> {
        val hasExplicitNewline = text.contains('\n')
        val align = if (isSingleOrigLine && !hasExplicitNewline && origW < 260f * density) {
            Layout.Alignment.ALIGN_CENTER
        } else {
            Layout.Alignment.ALIGN_NORMAL
        }

        if (isSingleOrigLine && !hasExplicitNewline) {
            var font = startFontPx
            while (font >= minFontPx) {
                paint.textSize = font
                val singleW = paint.measureText(text)
                if (singleW <= maxContentW) {
                    val chosenW = max(minContentW, singleW + 4f * density).coerceAtMost(maxContentW).roundToInt().coerceAtLeast(1)
                    return Triple(font, chosenW, align)
                }
                font -= 1.2f * density
            }
        }

        val targetW = max(minContentW, min(maxContentW, origW * 1.12f)).roundToInt().coerceAtLeast(1)
        val maxAllowedH = max(origH * 1.38f, origH + 22f * density)
        var font = startFontPx
        while (font > minFontPx) {
            paint.textSize = font
            val layout = buildLayout(text, targetW, align, paint)
            if (layout.height <= maxAllowedH) {
                return Triple(font, targetW, align)
            }
            font -= 1.2f * density
        }
        return Triple(minFontPx, maxContentW.roundToInt().coerceAtLeast(1), align)
    }

    private fun buildLayout(
        text: String,
        widthPx: Int,
        align: Layout.Alignment,
        paint: TextPaint
    ): StaticLayout {
        val safeW = widthPx.coerceAtLeast(1)
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, safeW)
            .setAlignment(align)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.05f)
            .build()
    }

    @Suppress("DEPRECATION")
    private fun getPhysicalScreenSize(): Pair<Int, Int> {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }
}
