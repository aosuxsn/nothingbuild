package com.aiscreentranslator.service.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.aiscreentranslator.domain.model.FloatingButtonStyle
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Interactive iOS-27 Liquid Glass Floating AI Droplet + Polynomial Metaball (`smin`) Quick Menu!
 *
 * Features ported directly from `liquid_glass.html`:
 * - True polynomial smooth-min (`smin`) liquid glass merging & splitting when opening/closing quick menu!
 * - Contact ripple wave flashes automatically at the liquid neck when the menu splits from or fuses into the droplet!
 * - Real damped spring physics (`k=260, c=18.5`) with organic elastic bounce + drag velocity jelly stretch!
 * - Auto-direction: opens right when docked on left edge, opens left when docked on right edge (zero clipping!).
 * - Zero idle CPU wakeups: choreographer ticks ONLY during active spring/jelly/ripple motion, then rests at 0 FPS.
 */
class LiquidFloatingMenuView(
    context: Context,
    private val actions: List<QuickAction>,
    private val onRequestWindowGeometry: (widthPx: Int, heightPx: Int, deltaX: Int) -> Unit,
    private val onDragStart: () -> Unit,
    private val onDragMove: (totalDx: Int, totalDy: Int) -> Unit,
    private val onDragFinished: () -> Unit,
    private val isDockedOnRightHalf: () -> Boolean
) : View(context) {

    data class QuickAction(
        val id: String,
        val icon: OverlayVectorIcon,
        val label: String,
        val accentColor: Int,
        val onClick: () -> Unit
    )

    private val density = context.resources.displayMetrics.density
    private val padPx = (18f * density).toInt()
    private val menuGapPx = (14f * density)
    private val menuWidthPx = (312f * density)
    private val menuHeightPx = (56f * density)

    private var bubbleSizePx: Float = 58f * density
    private var isDark: Boolean = true
    private var frost: Float = 0.20f
    private var bubbleLabel: String = "AI"
    private var accentColor: Int = Color.parseColor("#38BDF8")
    private var buttonStyle: FloatingButtonStyle = FloatingButtonStyle.LIQUID_ORB
    private var isBusy: Boolean = false
    private var isLiveActive: Boolean = false

    // Spring-driven menu expansion state (0f = merged into droplet, 1f = cleanly split into liquid pill bar)
    private var isExpanded: Boolean = false
    private var expandToLeft: Boolean = false
    private var windowIsWide: Boolean = false
    private var expandPos: Float = 0f
    private var expandVel: Float = 0f
    private var prevLinked: Boolean = true

    // Spring-driven jelly squash-and-stretch on bubble
    private var jellyPos: Float = 0f
    private var jellyVel: Float = 0f
    private var dragStretchX: Float = 1f
    private var dragStretchY: Float = 1f
    private var pressScale: Float = 1f

    // Liquid contact / tap ripple state
    private var rippleX: Float = 0f
    private var rippleY: Float = 0f
    private var rippleStartMs: Long = -10_000L
    private var animTimeSec: Float = 0f
    private var lastTickMs: Long = 0L
    private var animating: Boolean = false

    // Touch tracking
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var lastMoveMs = 0L
    private var dragging = false
    private var touchedBubble = false
    private var pressedActionIndex = -1

    // Geometry rects computed every draw (supports up to 6 actions cleanly!)
    private val bubbleRect = RectF()
    private val arcRect = RectF()
    private val starPath = Path()
    private val styleOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val menuRect = RectF()
    private val actionRects = Array(6) { RectF() }

    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var metaballShader: RuntimeShader? = null

    private val emblemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val emblemRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val subLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val pillHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    init {
        setWillNotDraw(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            metaballShader = runCatching { RuntimeShader(LiquidGlassRenderer.LIQUID_METABALL_AGSL) }.getOrNull()
        }
    }

    fun getCollapsedWindowSizePx(): Int = (bubbleSizePx + 2 * padPx).toInt()

    fun getExpandedWindowWidthPx(): Int = (bubbleSizePx + menuGapPx + getEffectiveMenuWidthPx() + 2 * padPx).toInt()

    fun getWindowHeightPx(): Int = (max(bubbleSizePx, menuHeightPx) + 2 * padPx).toInt()

    fun isMenuExpanded(): Boolean = isExpanded

    fun setCustomButtonDesign(style: FloatingButtonStyle, accentArgb: Int) {
        if (buttonStyle != style || accentColor != accentArgb) {
            buttonStyle = style
            accentColor = accentArgb
            invalidate()
        }
    }

    fun updateAppearance(
        sizeDp: Int,
        dark: Boolean,
        frostValue: Float,
        opacity: Float
    ) {
        val nextSize = (sizeDp.coerceIn(48, 76) * density)
        val sizeChanged = abs(nextSize - bubbleSizePx) > 0.5f
        bubbleSizePx = nextSize
        isDark = dark
        frost = frostValue.coerceIn(0f, 1f)
        alpha = opacity.coerceIn(0.55f, 1f)
        if (sizeChanged && !windowIsWide) {
            onRequestWindowGeometry(getCollapsedWindowSizePx(), getWindowHeightPx(), 0)
        }
        invalidate()
    }

    fun updateState(label: String, accent: Int, busy: Boolean, liveActive: Boolean = (label == "LIVE")) {
        val changed = bubbleLabel != label || accentColor != accent || isBusy != busy || isLiveActive != liveActive
        bubbleLabel = label
        accentColor = accent
        isBusy = busy
        isLiveActive = liveActive
        if (busy) {
            triggerRippleAtBubble()
            startAnimationLoop()
        }
        if (changed) invalidate()
    }

    fun toggleMenu() {
        if (isExpanded) collapseMenu() else expandMenu()
    }

    fun expandMenu() {
        if (isExpanded) return
        isExpanded = true
        expandToLeft = isDockedOnRightHalf()
        if (!windowIsWide) {
            val oldW = getCollapsedWindowSizePx()
            val newW = getExpandedWindowWidthPx()
            val shiftX = if (expandToLeft) -(newW - oldW) else 0
            windowIsWide = true
            onRequestWindowGeometry(newW, getWindowHeightPx(), shiftX)
        }
        expandVel += 2.2f
        kickJelly(0.9f)
        triggerRippleAtBubble()
        startAnimationLoop()
    }

    fun collapseMenu() {
        if (!isExpanded && !windowIsWide) return
        isExpanded = false
        expandVel -= 1.8f
        kickJelly(-0.7f)
        startAnimationLoop()
    }

    fun triggerEdgeSnapJelly() {
        dragStretchX = 1f
        dragStretchY = 1f
        kickJelly(1.25f)
        triggerRippleAtBubble()
        startAnimationLoop()
    }

    /**
     * Returns the exact screen-space Rect currently covered by the visible droplet (and menu if open)
     * so ML Kit OCR excludes ONLY our floating UI!
     */
    fun getVisibleScreenRect(): Rect? {
        if (visibility != VISIBLE || width <= 0 || height <= 0) return null
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        computeGeometry(width.toFloat(), height.toFloat())
        val union = RectF(bubbleRect)
        if (expandPos > 0.05f && menuRect.width() > 2f) {
            union.union(menuRect)
        }
        val pad = (6f * density).toInt()
        return Rect(
            loc[0] + union.left.toInt() - pad,
            loc[1] + union.top.toInt() - pad,
            loc[0] + union.right.toInt() + pad,
            loc[1] + union.bottom.toInt() + pad
        )
    }

    private fun kickJelly(impulse: Float) {
        jellyVel += impulse * 11f
    }

    private fun triggerRippleAtBubble() {
        computeGeometry(width.toFloat().coerceAtLeast(getCollapsedWindowSizePx().toFloat()), height.toFloat().coerceAtLeast(getWindowHeightPx().toFloat()))
        rippleX = bubbleRect.centerX()
        rippleY = bubbleRect.centerY()
        rippleStartMs = SystemClock.uptimeMillis()
    }

    private fun triggerRippleAt(x: Float, y: Float) {
        rippleX = x
        rippleY = y
        rippleStartMs = SystemClock.uptimeMillis()
    }

    private fun startAnimationLoop() {
        if (animating) return
        animating = true
        lastTickMs = SystemClock.uptimeMillis()
        postOnAnimation(frameRunnable)
    }

    private val frameRunnable = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val dt = min(0.032f, max(0.001f, (now - lastTickMs) / 1000f))
            lastTickMs = now
            animTimeSec += dt

            val targetExpand = if (isExpanded) 1f else 0f
            // 4-substep damped spring integration (matching liquid_glass.html line 1266!)
            val subDt = dt / 4f
            for (i in 0 until 4) {
                val accE = -260f * (expandPos - targetExpand) - 19f * expandVel
                expandVel += accE * subDt
                expandPos += expandVel * subDt

                val accJ = -320f * jellyPos - 15f * jellyVel
                jellyVel += accJ * subDt
                jellyPos += jellyVel * subDt
            }
            expandPos = expandPos.coerceIn(0f, 1.12f)
            jellyPos = jellyPos.coerceIn(-0.22f, 0.22f)

            // Smoothly relax drag stretch back to 1.0 when not dragging
            if (!dragging) {
                val relax = min(1f, dt * 16f)
                dragStretchX += (1f - dragStretchX) * relax
                dragStretchY += (1f - dragStretchY) * relax
            }

            // Detect liquid neck snap/fuse moment -> fire contact ripple right at the metaball bridge!
            val isLinkedNow = expandPos < 0.62f
            if (isLinkedNow != prevLinked && width > 0) {
                computeGeometry(width.toFloat(), height.toFloat())
                val neckX = (bubbleRect.centerX() + menuRect.centerX()) * 0.5f
                val neckY = bubbleRect.centerY()
                triggerRippleAt(neckX, neckY)
                if (isLinkedNow) {
                    kickJelly(0.85f) // juicy fuse wobble when menu sucks back into bubble!
                }
            }
            prevLinked = isLinkedNow

            val rippleActive = (now - rippleStartMs) < 1250L
            val expandSettled = abs(expandPos - targetExpand) < 0.004f && abs(expandVel) < 0.02f
            val jellySettled = abs(jellyPos) < 0.003f && abs(jellyVel) < 0.02f
            val stretchSettled = abs(dragStretchX - 1f) < 0.004f && abs(dragStretchY - 1f) < 0.004f

            if (expandSettled) {
                expandPos = targetExpand
                expandVel = 0f
                // Once collapsed completely, compact the WindowManager overlay back to droplet-only!
                if (!isExpanded && windowIsWide) {
                    val oldW = getExpandedWindowWidthPx()
                    val newW = getCollapsedWindowSizePx()
                    val shiftBackX = if (expandToLeft) (oldW - newW) else 0
                    windowIsWide = false
                    onRequestWindowGeometry(newW, getWindowHeightPx(), shiftBackX)
                }
            }
            if (jellySettled) {
                jellyPos = 0f
                jellyVel = 0f
            }

            invalidate()

            if (!expandSettled || !jellySettled || !stretchSettled || rippleActive || dragging || isBusy) {
                postOnAnimation(this)
            } else {
                animating = false
            }
        }
    }

    private fun computeGeometry(w: Float, h: Float) {
        val cy = h / 2f
        val bubbleCx = if (windowIsWide && expandToLeft) {
            w - padPx - bubbleSizePx / 2f
        } else {
            padPx + bubbleSizePx / 2f
        }

        // Combine press scale + spring jelly wobble + drag velocity stretch
        val sx = pressScale * dragStretchX * (1f + jellyPos)
        val sy = pressScale * dragStretchY * (1f - jellyPos)
        val bHalfW = (bubbleSizePx / 2f) * sx
        val bHalfH = (bubbleSizePx / 2f) * sy
        bubbleRect.set(bubbleCx - bHalfW, cy - bHalfH, bubbleCx + bHalfW, cy + bHalfH)

        if (expandPos > 0.01f && windowIsWide) {
            val pClamped = expandPos.coerceIn(0f, 1f)
            val effectiveMenuW = getEffectiveMenuWidthPx()
            val mW = bubbleSizePx * 0.62f + (effectiveMenuW - bubbleSizePx * 0.62f) * pClamped
            val mH = bubbleSizePx * 0.72f + (menuHeightPx - bubbleSizePx * 0.72f) * pClamped
            val fullDist = bubbleSizePx / 2f + menuGapPx + effectiveMenuW / 2f
            val dist = fullDist * expandPos
            val menuCx = if (expandToLeft) bubbleCx - dist else bubbleCx + dist
            menuRect.set(menuCx - mW / 2f, cy - mH / 2f, menuCx + mW / 2f, cy + mH / 2f)

            val count = min(actions.size, actionRects.size)
            val innerInset = 6f * density
            val usableW = (menuRect.width() - innerInset * 2f).coerceAtLeast(1f)
            val slotW = usableW / count.coerceAtLeast(1)
            for (i in 0 until count) {
                val sl = menuRect.left + innerInset + i * slotW
                actionRects[i].set(sl, menuRect.top, sl + slotW, menuRect.bottom)
            }
        } else {
            menuRect.setEmpty()
        }
    }

    private fun getEffectiveMenuWidthPx(): Float {
        val screenW = resources.displayMetrics.widthPixels.toFloat()
        val maxFit = (screenW - bubbleSizePx - menuGapPx - 2 * padPx - 4f * density).coerceAtLeast(226f * density)
        return min(menuWidthPx, maxFit)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        computeGeometry(w, h)
        val now = SystemClock.uptimeMillis()
        val rippleAge = if (rippleStartMs > 0L) (now - rippleStartMs) / 1000f else -1f

        val bubbleRad = min(bubbleRect.width(), bubbleRect.height()) / 2f
        val menuRad = if (!menuRect.isEmpty) min(menuRect.height() / 2f, 28f * density) else 0f

        // 1. Render fused crystal-clear optical iOS-27 liquid glass droplet + metaball menu bridge
        val shader = metaballShader
        // Any AGSL problem (driver quirk, bad uniform) must NEVER crash the app: fall back to the Canvas renderer.
        var drewWithShader = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
            drewWithShader = try {
                val (ar, ag, ab) = LiquidGlassRenderer.colorToRgbFloat3(accentColor)
                shader.setFloatUniform("uBubble", bubbleRect.centerX(), bubbleRect.centerY(), bubbleRect.width() / 2f, bubbleRect.height() / 2f)
                if (!menuRect.isEmpty) {
                    shader.setFloatUniform("uMenu", menuRect.centerX(), menuRect.centerY(), menuRect.width() / 2f, menuRect.height() / 2f)
                } else {
                    shader.setFloatUniform("uMenu", bubbleRect.centerX(), bubbleRect.centerY(), 0f, 0f)
                }
                shader.setFloatUniform("uBubbleRad", bubbleRad)
                shader.setFloatUniform("uMenuRad", menuRad)
                // k = 36dp with 14dp gap (14 > 36/3 = 12): lush liquid stretch while moving, crisp snap split when open!
                shader.setFloatUniform("uBlendK", 36f * density)
                shader.setFloatUniform("uDark", if (isDark) 1f else 0f)
                shader.setFloatUniform("uFrost", frost)
                shader.setFloatUniform("uTime", animTimeSec)
                shader.setFloatUniform("uAccent", ar, ag, ab)
                shader.setFloatUniform("uRipple", rippleX, rippleY, if (rippleAge in 0f..1.35f) rippleAge else -1f)
                shader.setFloatUniform("uDensity", density)
                shaderPaint.shader = shader
                canvas.drawRect(0f, 0f, w, h, shaderPaint)
                true
            } catch (t: Throwable) {
                Log.e("LiquidFloatingMenu", "AGSL droplet shader failed; switching to Canvas fallback", t)
                shaderPaint.shader = null
                metaballShader = null
                false
            }
        }
        if (!drewWithShader) {
            LiquidGlassRenderer.drawMetaballFallback(
                canvas = canvas,
                bubbleRect = bubbleRect,
                menuRect = if (!menuRect.isEmpty) menuRect else null,
                bubbleRadius = bubbleRad,
                menuRadius = menuRad,
                density = density,
                isDark = isDark,
                frost = frost,
                accentColor = accentColor,
                rippleX = rippleX,
                rippleY = rippleY,
                rippleAgeSec = rippleAge
            )
        }

        // 2. Sleek optical vector emblem inside the crystal glass droplet (Gemini 4-point star + live indicator!)
        val primaryInk = if (isDark) Color.WHITE else Color.rgb(11, 27, 51)
        drawDropletEmblem(canvas, bubbleRect, primaryInk)

        // 3. Draw spacious liquid glass quick-action icons & crisp labels inside the emerged capsule
        val menuAlpha = ((expandPos - 0.28f) / 0.52f).coerceIn(0f, 1f)
        if (!menuRect.isEmpty && menuAlpha > 0.02f) {
            val count = min(actions.size, actionRects.size)
            val alphaInt = (menuAlpha * 255f).toInt()
            for (i in 0 until count) {
                val act = actions[i]
                val slot = actionRects[i]
                val cx = slot.centerX()
                val cy = slot.centerY()
                val isActionActive = (act.id == "live" && isLiveActive)

                if (pressedActionIndex == i || isActionActive) {
                    pillHighlightPaint.color = Color.argb(
                        (menuAlpha * if (pressedActionIndex == i) 82f else 52f).toInt(),
                        Color.red(act.accentColor),
                        Color.green(act.accentColor),
                        Color.blue(act.accentColor)
                    )
                    val hiRect = RectF(slot.left + 2f * density, slot.top + 4f * density, slot.right - 2f * density, slot.bottom - 4f * density)
                    canvas.drawRoundRect(hiRect, 18f * density, 18f * density, pillHighlightPaint)
                }

                // Luminous translucent glass micro-droplet badge with crisp hairline rim
                val iconY = cy - 8.5f * density
                val badgeR = 11.5f * density
                dotPaint.color = Color.argb(
                    (menuAlpha * if (isDark) 215f else 228f).toInt(),
                    Color.red(act.accentColor),
                    Color.green(act.accentColor),
                    Color.blue(act.accentColor)
                )
                canvas.drawCircle(cx, iconY, badgeR, dotPaint)

                badgeStrokePaint.color = Color.argb((menuAlpha * 195f).toInt(), 255, 255, 255)
                canvas.drawCircle(cx, iconY, badgeR, badgeStrokePaint)

                CustomVectorIcons.drawIcon(
                    canvas = canvas,
                    icon = act.icon,
                    cx = cx,
                    cy = iconY,
                    radius = badgeR * 0.62f,
                    color = Color.argb(alphaInt, 255, 255, 255),
                    strokeWidthPx = 1.85f * density
                )

                subLabelPaint.color = Color.argb(alphaInt, Color.red(primaryInk), Color.green(primaryInk), Color.blue(primaryInk))
                subLabelPaint.textSize = 9.5f * density
                if (isDark) {
                    subLabelPaint.setShadowLayer(2f * density, 0f, 0.8f * density, Color.argb(140, 0, 0, 0))
                } else {
                    subLabelPaint.clearShadowLayer()
                }
                val lblY = (cy + 13.5f * density) - (subLabelPaint.descent() + subLabelPaint.ascent()) / 2f
                canvas.drawText(act.label, cx, lblY, subLabelPaint)
            }
        }
    }

    /**
     * Draws a crisp, jewelry-grade crystal emblem inside the Liquid Glass droplet:
     * - Idle: Luminous 4-point Gemini AI star + subtle micro sparkle
     * - Live: Crisp emerald-cyan glowing live status orb + ultra-clean "LIVE" micro pill
     * - Busy: Smooth orbital liquid arc sweeping around the inner glass bezel
     */
    private fun drawDropletEmblem(canvas: Canvas, rect: RectF, primaryInk: Int) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val r = min(rect.width(), rect.height()) / 2f

        // Custom-crafted button style frame decoration
        val accentR = Color.red(accentColor)
        val accentG = Color.green(accentColor)
        val accentB = Color.blue(accentColor)
        when (buttonStyle) {
            FloatingButtonStyle.LIQUID_ORB -> {
                styleOutlinePaint.strokeWidth = 1.6f * density
                styleOutlinePaint.color = Color.argb(140, accentR, accentG, accentB)
                canvas.drawCircle(cx, cy, r * 0.86f, styleOutlinePaint)
            }
            FloatingButtonStyle.GLASS_PILL -> {
                styleOutlinePaint.strokeWidth = 2.0f * density
                styleOutlinePaint.color = Color.argb(185, accentR, accentG, accentB)
                arcRect.set(cx - r * 0.86f, cy - r * 0.68f, cx + r * 0.86f, cy + r * 0.68f)
                canvas.drawRoundRect(arcRect, r * 0.68f, r * 0.68f, styleOutlinePaint)
            }
            FloatingButtonStyle.MINIMAL_RING -> {
                styleOutlinePaint.strokeWidth = 2.4f * density
                styleOutlinePaint.color = Color.argb(225, accentR, accentG, accentB)
                canvas.drawCircle(cx, cy, r * 0.82f, styleOutlinePaint)
                styleOutlinePaint.strokeWidth = 1.0f * density
                styleOutlinePaint.color = Color.argb(115, 255, 255, 255)
                canvas.drawCircle(cx, cy, r * 0.66f, styleOutlinePaint)
            }
            FloatingButtonStyle.CYBER_FRAME -> {
                styleOutlinePaint.strokeWidth = 2.0f * density
                styleOutlinePaint.color = Color.argb(220, accentR, accentG, accentB)
                val b = r * 0.72f
                val corner = r * 0.28f
                canvas.drawLine(cx - b, cy - b, cx - b + corner, cy - b, styleOutlinePaint)
                canvas.drawLine(cx - b, cy - b, cx - b, cy - b + corner, styleOutlinePaint)
                canvas.drawLine(cx + b, cy - b, cx + b - corner, cy - b, styleOutlinePaint)
                canvas.drawLine(cx + b, cy - b, cx + b, cy - b + corner, styleOutlinePaint)
                canvas.drawLine(cx - b, cy + b, cx - b + corner, cy + b, styleOutlinePaint)
                canvas.drawLine(cx - b, cy + b, cx - b, cy + b - corner, styleOutlinePaint)
                canvas.drawLine(cx + b, cy + b, cx + b - corner, cy + b, styleOutlinePaint)
                canvas.drawLine(cx + b, cy + b, cx + b, cy + b - corner, styleOutlinePaint)
            }
        }

        if (isBusy) {
            emblemRingPaint.color = Color.argb(235, 255, 255, 255)
            emblemRingPaint.strokeWidth = 2.4f * density
            val arcInset = r * 0.36f
            arcRect.set(cx - arcInset, cy - arcInset, cx + arcInset, cy + arcInset)
            val startDeg = (animTimeSec * 300f) % 360f
            canvas.drawArc(arcRect, startDeg, 130f, false, emblemRingPaint)
            emblemRingPaint.color = Color.argb(195, accentR, accentG, accentB)
            canvas.drawArc(arcRect, startDeg + 180f, 95f, false, emblemRingPaint)
            return
        }

        if (isLiveActive) {
            val dotCy = cy - r * 0.25f
            emblemPaint.color = Color.argb(90, 52, 211, 153)
            canvas.drawCircle(cx, dotCy, 6.5f * density, emblemPaint)
            emblemPaint.color = Color.rgb(52, 211, 153)
            canvas.drawCircle(cx, dotCy, 3.6f * density, emblemPaint)
            emblemPaint.color = Color.argb(220, 255, 255, 255)
            canvas.drawCircle(cx - 1.0f * density, dotCy - 1.0f * density, 1.2f * density, emblemPaint)

            labelPaint.color = primaryInk
            labelPaint.textSize = (r * 0.37f).coerceIn(9.5f * density, 12.5f * density)
            labelPaint.letterSpacing = 0.08f
            labelPaint.setShadowLayer(2.5f * density, 0f, 1f * density, Color.argb(175, 0, 8, 28))
            val textY = (cy + r * 0.25f) - (labelPaint.descent() + labelPaint.ascent()) / 2f
            canvas.drawText("LIVE", cx, textY, labelPaint)
            labelPaint.letterSpacing = 0f
        } else {
            val starR = r * 0.40f
            emblemPaint.color = primaryInk
            emblemPaint.setShadowLayer(3.5f * density, 0f, 1f * density, Color.argb(if (isDark) 170 else 65, 0, 14, 48))
            drawCrystalStar(canvas, cx - r * 0.04f, cy + r * 0.02f, starR)
            emblemPaint.clearShadowLayer()

            emblemPaint.color = accentColor
            drawCrystalStar(canvas, cx + r * 0.28f, cy - r * 0.26f, r * 0.16f)
        }
    }

    private fun drawCrystalStar(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val inner = r * 0.22f
        starPath.reset()
        starPath.moveTo(cx, cy - r)
        starPath.quadTo(cx + inner * 0.4f, cy - inner * 0.4f, cx + r, cy)
        starPath.quadTo(cx + inner * 0.4f, cy + inner * 0.4f, cx, cy + r)
        starPath.quadTo(cx - inner * 0.4f, cy + inner * 0.4f, cx - r, cy)
        starPath.quadTo(cx - inner * 0.4f, cy - inner * 0.4f, cx, cy - r)
        starPath.close()
        canvas.drawPath(starPath, emblemPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                computeGeometry(width.toFloat(), height.toFloat())
                downRawX = event.rawX
                downRawY = event.rawY
                lastRawX = event.rawX
                lastRawY = event.rawY
                lastMoveMs = SystemClock.uptimeMillis()
                dragging = false
                pressedActionIndex = -1

                val hitBubblePad = RectF(bubbleRect).apply { inset(-6f * density, -6f * density) }
                touchedBubble = hitBubblePad.contains(x, y)

                if (touchedBubble) {
                    pressScale = 0.92f
                    kickJelly(0.45f)
                    triggerRippleAt(x, y)
                    startAnimationLoop()
                    return true
                }

                val menuHit = RectF(menuRect).apply { inset(-8f * density, -10f * density) }
                if (isExpanded && !menuRect.isEmpty && menuHit.contains(x, y)) {
                    val count = min(actions.size, actionRects.size)
                    for (i in 0 until count) {
                        val slotHit = RectF(actionRects[i]).apply { inset(-3f * density, -10f * density) }
                        if (slotHit.contains(x, y)) {
                            pressedActionIndex = i
                            triggerRippleAt(x, y)
                            startAnimationLoop()
                            return true
                        }
                    }
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (touchedBubble) {
                    val totalDx = event.rawX - downRawX
                    val totalDy = event.rawY - downRawY
                    if (!dragging && hypot(totalDx.toDouble(), totalDy.toDouble()) > 8f * density) {
                        dragging = true
                        pressScale = 0.97f
                        if (isExpanded) collapseMenu()
                        onDragStart()
                    }
                    if (dragging) {
                        val now = SystemClock.uptimeMillis()
                        val dtSec = max(0.008f, (now - lastMoveMs) / 1000f)
                        val stepDx = event.rawX - lastRawX
                        val stepDy = event.rawY - lastRawY
                        val vx = stepDx / dtSec
                        val vy = stepDy / dtSec
                        // Exact liquid_glass.html velocity squash-and-stretch while dragging!
                        val q = min(0.16f, hypot(vx.toDouble(), vy.toDouble()).toFloat() / 6200f)
                        val dir = if (abs(vx) >= abs(vy)) 1f else -1f
                        dragStretchX = 1f + q * dir
                        dragStretchY = 1f - q * dir
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                        lastMoveMs = now

                        onDragMove(totalDx.toInt(), totalDy.toInt())
                        startAnimationLoop()
                    }
                    return true
                }
                return pressedActionIndex >= 0
            }

            MotionEvent.ACTION_UP -> {
                pressScale = 1f
                if (touchedBubble) {
                    if (!dragging) {
                        toggleMenu()
                    } else {
                        dragging = false
                        onDragFinished()
                    }
                    touchedBubble = false
                    return true
                }
                if (pressedActionIndex >= 0) {
                    val idx = pressedActionIndex
                    pressedActionIndex = -1
                    val releaseHit = RectF(actionRects[idx]).apply { inset(-10f * density, -16f * density) }
                    if (idx in actions.indices && releaseHit.contains(x, y)) {
                        collapseMenu()
                        actions[idx].onClick()
                    }
                    invalidate()
                    return true
                }
                return false
            }

            MotionEvent.ACTION_CANCEL -> {
                pressScale = 1f
                dragging = false
                touchedBubble = false
                pressedActionIndex = -1
                startAnimationLoop()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
