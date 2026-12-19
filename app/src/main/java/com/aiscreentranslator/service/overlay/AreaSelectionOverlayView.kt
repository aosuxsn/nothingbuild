package com.aiscreentranslator.service.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen interactive area selection overlay allowing users to drag a glowing Electric Blue
 * bounding box over a specific screen region (e.g., chat bubble or RPG dialogue box) for OCR.
 */
@SuppressLint("ViewConstructor")
class AreaSelectionOverlayView(
    context: Context,
    private val onAreaSelected: (Rect) -> Unit,
    private val onCancelled: () -> Unit
) : View(context) {

    private var startX = 0f
    private var startY = 0f
    private var currentX = 0f
    private var currentY = 0f
    private var isDragging = false

    private val dimPaint = Paint().apply {
        color = Color.argb(150, 7, 10, 16)
        style = Paint.Style.FILL
    }

    private val clearPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 47, 128, 255)
        style = Paint.Style.STROKE
        strokeWidth = 18f
    }

    private val hintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 15, 23, 42)
        style = Paint.Style.FILL
    }

    private val hintTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 40f
        textAlign = Paint.Align.CENTER
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)

        // Top instructional banner
        val bannerRect = RectF(width * 0.1f, 96f, width * 0.9f, 200f)
        canvas.drawRoundRect(bannerRect, 28f, 28f, hintBgPaint)
        canvas.drawText(
            "ลากครอบพื้นที่ข้อความที่ต้องการแปล (แตะสั้นเพื่อยกเลิก)",
            width / 2f,
            162f,
            hintTextPaint
        )

        if (isDragging) {
            val rect = RectF(
                min(startX, currentX),
                min(startY, currentY),
                max(startX, currentX),
                max(startY, currentY)
            )
            if (rect.width() > 12f && rect.height() > 12f) {
                canvas.drawRoundRect(rect, 16f, 16f, clearPaint)
                canvas.drawRoundRect(rect, 16f, 16f, glowPaint)
                canvas.drawRoundRect(rect, 16f, 16f, borderPaint)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.rawX
                startY = event.rawY
                currentX = event.rawX
                currentY = event.rawY
                isDragging = true
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                currentX = event.rawX
                currentY = event.rawY
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP -> {
                isDragging = false
                val dx = abs(currentX - startX)
                val dy = abs(currentY - startY)
                if (dx < 36f || dy < 36f) {
                    onCancelled()
                } else {
                    val selected = Rect(
                        min(startX, currentX).toInt(),
                        min(startY, currentY).toInt(),
                        max(startX, currentX).toInt(),
                        max(startY, currentY).toInt()
                    )
                    onAreaSelected(selected)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                onCancelled()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
