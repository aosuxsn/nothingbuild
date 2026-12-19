package com.aiscreentranslator.service.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * Custom-crafted pure vector Canvas icons for all floating overlay buttons, chips, and controls.
 * Zero emojis or system font glyphs — sharp, uniform, resolution-independent at any DPI.
 */
enum class OverlayVectorIcon {
    TRANSLATE_BOLT,
    CIRCLE_LASSO,
    AI_SPARK,
    LIVE_REC,
    LIVE_PLAY,
    LIVE_PAUSE,
    STYLE_TEXT,
    OPACITY_LENS,
    CLOSE_X,
    COPY_DOCS,
    CAMERA_FRAME,
    LOCK_SHIELD,
    ALERT_TRIANGLE,
    TIP_SPARK,
    PALETTE_SLIDERS
}

object CustomVectorIcons {

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val reusablePath = Path()
    private val reusableRect = RectF()

    fun drawIcon(
        canvas: Canvas,
        icon: OverlayVectorIcon,
        cx: Float,
        cy: Float,
        radius: Float,
        color: Int,
        strokeWidthPx: Float = (radius * 0.22f).coerceAtLeast(2.2f)
    ) {
        strokePaint.color = color
        strokePaint.strokeWidth = strokeWidthPx
        strokePaint.pathEffect = null
        fillPaint.color = color
        reusablePath.reset()

        val r = radius
        when (icon) {
            OverlayVectorIcon.TRANSLATE_BOLT -> {
                // Crisp geometric flash bolt (custom polygon, no emoji)
                reusablePath.moveTo(cx + r * 0.14f, cy - r * 0.92f)
                reusablePath.lineTo(cx - r * 0.56f, cy + r * 0.08f)
                reusablePath.lineTo(cx - r * 0.04f, cy + r * 0.08f)
                reusablePath.lineTo(cx - r * 0.18f, cy + r * 0.92f)
                reusablePath.lineTo(cx + r * 0.56f, cy - r * 0.10f)
                reusablePath.lineTo(cx + r * 0.04f, cy - r * 0.10f)
                reusablePath.close()
                canvas.drawPath(reusablePath, fillPaint)
            }

            OverlayVectorIcon.CIRCLE_LASSO -> {
                // Precision dashed circle with crosshair ticks
                strokePaint.pathEffect = DashPathEffect(floatArrayOf(r * 0.52f, r * 0.34f), 0f)
                canvas.drawCircle(cx, cy, r * 0.72f, strokePaint)
                strokePaint.pathEffect = null
                val tick = r * 0.24f
                canvas.drawLine(cx - r * 0.96f, cy, cx - r * 0.96f + tick, cy, strokePaint)
                canvas.drawLine(cx + r * 0.96f - tick, cy, cx + r * 0.96f, cy, strokePaint)
                canvas.drawCircle(cx, cy, r * 0.16f, fillPaint)
            }

            OverlayVectorIcon.AI_SPARK -> {
                // Custom 4-point geometric crystal star + secondary micro-spark
                val inner = r * 0.24f
                val outer = r * 0.88f
                reusablePath.moveTo(cx, cy - outer)
                // AUTO-REPAIR: disabled -- unresolved reference 'quadraticCurveTo' (was: reusablePath.quadraticCurveTo(cx + inner * 0.35f, cy - inner * 0.35f, cx + outer, cy))
                // AUTO-REPAIR: disabled -- unresolved reference 'quadraticCurveTo' (was: reusablePath.quadraticCurveTo(cx + inner * 0.35f, cy + inner * 0.35f, cx, cy + outer))
                // AUTO-REPAIR: disabled -- unresolved reference 'quadraticCurveTo' (was: reusablePath.quadraticCurveTo(cx - inner * 0.35f, cy + inner * 0.35f, cx - outer, cy))
                // AUTO-REPAIR: disabled -- unresolved reference 'quadraticCurveTo' (was: reusablePath.quadraticCurveTo(cx - inner * 0.35f, cy - inner * 0.35f, cx, cy - outer))
                reusablePath.close()
                canvas.drawPath(reusablePath, fillPaint)
                canvas.drawCircle(cx + r * 0.62f, cy - r * 0.62f, r * 0.14f, fillPaint)
            }

            OverlayVectorIcon.LIVE_REC -> {
                // Concentric radar ring + solid core dot
                canvas.drawCircle(cx, cy, r * 0.78f, strokePaint)
                canvas.drawCircle(cx, cy, r * 0.36f, fillPaint)
            }

            OverlayVectorIcon.LIVE_PLAY -> {
                // Clean geometric play triangle
                reusablePath.moveTo(cx - r * 0.36f, cy - r * 0.64f)
                reusablePath.lineTo(cx + r * 0.64f, cy)
                reusablePath.lineTo(cx - r * 0.36f, cy + r * 0.64f)
                reusablePath.close()
                canvas.drawPath(reusablePath, fillPaint)
            }

            OverlayVectorIcon.LIVE_PAUSE -> {
                // Dual rounded vertical bars
                val barW = r * 0.28f
                val barH = r * 0.66f
                reusableRect.set(cx - r * 0.46f, cy - barH, cx - r * 0.46f + barW, cy + barH)
                canvas.drawRoundRect(reusableRect, barW * 0.45f, barW * 0.45f, fillPaint)
                reusableRect.set(cx + r * 0.46f - barW, cy - barH, cx + r * 0.46f, cy + barH)
                canvas.drawRoundRect(reusableRect, barW * 0.45f, barW * 0.45f, fillPaint)
            }

            OverlayVectorIcon.STYLE_TEXT -> {
                // Custom geometric "A" + underline accent bar for text styling
                reusablePath.moveTo(cx - r * 0.56f, cy + r * 0.46f)
                reusablePath.lineTo(cx, cy - r * 0.76f)
                reusablePath.lineTo(cx + r * 0.56f, cy + r * 0.46f)
                canvas.drawPath(reusablePath, strokePaint)
                canvas.drawLine(cx - r * 0.34f, cy + r * 0.08f, cx + r * 0.34f, cy + r * 0.08f, strokePaint)
                // Underline style bar
                reusableRect.set(cx - r * 0.74f, cy + r * 0.66f, cx + r * 0.74f, cy + r * 0.90f)
                canvas.drawRoundRect(reusableRect, r * 0.12f, r * 0.12f, fillPaint)
            }

            OverlayVectorIcon.OPACITY_LENS -> {
                // Geometric contrast lens (circle + filled right semicircle)
                canvas.drawCircle(cx, cy, r * 0.74f, strokePaint)
                reusableRect.set(cx - r * 0.74f, cy - r * 0.74f, cx + r * 0.74f, cy + r * 0.74f)
                canvas.drawArc(reusableRect, -90f, 180f, true, fillPaint)
            }

            OverlayVectorIcon.CLOSE_X -> {
                val d = r * 0.56f
                canvas.drawLine(cx - d, cy - d, cx + d, cy + d, strokePaint)
                canvas.drawLine(cx + d, cy - d, cx - d, cy + d, strokePaint)
            }

            OverlayVectorIcon.COPY_DOCS -> {
                reusableRect.set(cx - r * 0.58f, cy - r * 0.70f, cx + r * 0.22f, cy + r * 0.32f)
                canvas.drawRoundRect(reusableRect, r * 0.16f, r * 0.16f, strokePaint)
                reusableRect.set(cx - r * 0.18f, cy - r * 0.30f, cx + r * 0.62f, cy + r * 0.72f)
                canvas.drawRoundRect(reusableRect, r * 0.16f, r * 0.16f, strokePaint)
            }

            OverlayVectorIcon.CAMERA_FRAME -> {
                val b = r * 0.74f
                val corner = r * 0.34f
                // 4 corner brackets
                canvas.drawLine(cx - b, cy - b, cx - b + corner, cy - b, strokePaint)
                canvas.drawLine(cx - b, cy - b, cx - b, cy - b + corner, strokePaint)
                canvas.drawLine(cx + b, cy - b, cx + b - corner, cy - b, strokePaint)
                canvas.drawLine(cx + b, cy - b, cx + b, cy - b + corner, strokePaint)
                canvas.drawLine(cx - b, cy + b, cx - b + corner, cy + b, strokePaint)
                canvas.drawLine(cx - b, cy + b, cx - b, cy + b - corner, strokePaint)
                canvas.drawLine(cx + b, cy + b, cx + b - corner, cy + b, strokePaint)
                canvas.drawLine(cx + b, cy + b, cx + b, cy + b - corner, strokePaint)
                canvas.drawCircle(cx, cy, r * 0.24f, fillPaint)
            }

            OverlayVectorIcon.LOCK_SHIELD -> {
                reusableRect.set(cx - r * 0.42f, cy - r * 0.80f, cx + r * 0.42f, cy - r * 0.02f)
                canvas.drawArc(reusableRect, 180f, 180f, false, strokePaint)
                reusableRect.set(cx - r * 0.62f, cy - r * 0.18f, cx + r * 0.62f, cy + r * 0.76f)
                canvas.drawRoundRect(reusableRect, r * 0.18f, r * 0.18f, strokePaint)
                canvas.drawCircle(cx, cy + r * 0.28f, r * 0.13f, fillPaint)
            }

            OverlayVectorIcon.ALERT_TRIANGLE -> {
                reusablePath.moveTo(cx, cy - r * 0.76f)
                reusablePath.lineTo(cx + r * 0.78f, cy + r * 0.68f)
                reusablePath.lineTo(cx - r * 0.78f, cy + r * 0.68f)
                reusablePath.close()
                canvas.drawPath(reusablePath, strokePaint)
                canvas.drawLine(cx, cy - r * 0.22f, cx, cy + r * 0.22f, strokePaint)
                canvas.drawCircle(cx, cy + r * 0.46f, r * 0.09f, fillPaint)
            }

            OverlayVectorIcon.TIP_SPARK -> {
                canvas.drawCircle(cx, cy - r * 0.14f, r * 0.54f, strokePaint)
                canvas.drawLine(cx - r * 0.26f, cy + r * 0.62f, cx + r * 0.26f, cy + r * 0.62f, strokePaint)
                canvas.drawLine(cx - r * 0.18f, cy + r * 0.84f, cx + r * 0.18f, cy + r * 0.84f, strokePaint)
            }

            OverlayVectorIcon.PALETTE_SLIDERS -> {
                val y1 = cy - r * 0.48f
                val y2 = cy
                val y3 = cy + r * 0.48f
                canvas.drawLine(cx - r * 0.76f, y1, cx + r * 0.76f, y1, strokePaint)
                canvas.drawLine(cx - r * 0.76f, y2, cx + r * 0.76f, y2, strokePaint)
                canvas.drawLine(cx - r * 0.76f, y3, cx + r * 0.76f, y3, strokePaint)
                canvas.drawCircle(cx - r * 0.26f, y1, r * 0.18f, fillPaint)
                canvas.drawCircle(cx + r * 0.32f, y2, r * 0.18f, fillPaint)
                canvas.drawCircle(cx - r * 0.10f, y3, r * 0.18f, fillPaint)
            }
        }
    }
}

/**
 * Lightweight custom View that draws a crisp [OverlayVectorIcon] inside a circular or pill surface.
 */
class VectorIconView(
    context: Context,
    var icon: OverlayVectorIcon,
    var iconColor: Int = Color.WHITE
) : View(context) {

    fun update(newIcon: OverlayVectorIcon, newColor: Int = iconColor) {
        if (icon != newIcon || iconColor != newColor) {
            icon = newIcon
            iconColor = newColor
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width - paddingLeft - paddingRight
        val h = height - paddingTop - paddingBottom
        if (w <= 0 || h <= 0) return
        val cx = paddingLeft + w / 2f
        val cy = paddingTop + h / 2f
        val r = (minOf(w, h) * 0.42f).coerceAtLeast(4f)
        CustomVectorIcons.drawIcon(canvas, icon, cx, cy, r, iconColor)
    }
}
