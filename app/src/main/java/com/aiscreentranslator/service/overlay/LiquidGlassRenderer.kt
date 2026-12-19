package com.aiscreentranslator.service.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import android.util.Log
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Native Optical Liquid Glass + True Polynomial Smooth-Minimum (`smin`) Metaball Renderer,
 * faithfully ported from `liquid_glass.html` (iOS 27 optical shader):
 * - Android 13–16 (API 33+): Real hardware AGSL `RuntimeShader` with exact `smin(boxA, boxB, k)` SDF,
 *   Fresnel directional specular rim (-35°), internal bezel sheen, iridescent rainbow edge dispersion,
 *   bottom caustic bounce, diagonal shimmer sweep, and expanding contact/tap liquid ripple wave!
 * - Android 10–12 (API 29–32): High-fidelity geometric Bezier metaball bridge + directional SweepGradient
 *   Fresnel rim + iridescent chromatic stroke + inner glass glaze + caustic bounce fallback!
 */
object LiquidGlassRenderer {

    /**
     * AGSL Shader: Two-shape Liquid Glass Metaball (`uBubble` + `uMenu` fused by polynomial `smin(..., uBlendK)`).
     * Outputs premultiplied `half4(rgb * a, a)` over transparent overlay surfaces.
     */
    const val LIQUID_METABALL_AGSL = """
        uniform float4 uBubble;      // cx, cy, halfW, halfH
        uniform float4 uMenu;        // cx, cy, halfW, halfH (halfW <= 0 means hidden/merged)
        uniform float  uBubbleRad;   // corner radius of bubble
        uniform float  uMenuRad;     // corner radius of menu
        uniform float  uBlendK;      // polynomial smooth-min blend radius (px)
        uniform float  uDark;        // 1.0 = dark liquid glass, 0.0 = light liquid glass
        uniform float  uFrost;       // 0.0..1.0 glass opacity/frost
        uniform float  uTime;        // animation phase (seconds)
        uniform float3 uAccent;      // RGB accent tint (0..1)
        uniform float3 uRipple;      // rippleX, rippleY, elapsedSeconds (< 0 = inactive)
        uniform float  uDensity;     // display density

        float sdRoundBox(float2 p, float4 r, float q) {
            float rad = min(q, min(r.z, r.w));
            float2 d = abs(p - r.xy) - r.zw + rad;
            return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - rad;
        }

        float smin(float a, float b, float k) {
            float kk = max(k, 0.001);
            float h = max(kk - abs(a - b), 0.0) / kk;
            return min(a, b) - h * h * h * kk / 6.0;
        }

        float sceneSd(float2 p) {
            float db = sdRoundBox(p, uBubble, uBubbleRad);
            if (uMenu.z <= 1.0 || uMenu.w <= 1.0) {
                return db;
            }
            float dm = sdRoundBox(p, uMenu, uMenuRad);
            return smin(db, dm, uBlendK);
        }

        half4 main(float2 fragCoord) {
            float2 p = fragCoord;
            float d = sceneSd(p);

            // Crisp optical elevation shadow + faint edge glow that fades to 0 well inside window bounds
            float dShad = sceneSd(p - float2(0.0, 3.2 * uDensity));
            float dTight = sceneSd(p - float2(0.0, 1.0 * uDensity));
            float outMask = smoothstep(-0.6, 0.8, d);
            float shadowFade = 1.0 - smoothstep(3.5 * uDensity, 12.5 * uDensity, d);
            float shadowA = (mix(0.16, 0.34, uDark) * (1.0 - smoothstep(-1.2 * uDensity, 9.5 * uDensity, dShad)) +
                             mix(0.08, 0.20, uDark) * (1.0 - smoothstep(-0.6 * uDensity, 3.0 * uDensity, dTight))) * outMask * shadowFade;
            float haloA = 0.14 * exp(-max(d, 0.0) / (5.0 * uDensity)) * outMask * shadowFade;

            float3 haloCol = mix(float3(0.65, 0.85, 1.0), uAccent, 0.55);
            float3 outRgb = mix(float3(0.02, 0.04, 0.10), haloCol, clamp(haloA / max(shadowA + haloA, 0.001), 0.0, 1.0));
            float outAlpha = clamp(shadowA + haloA, 0.0, 0.50);

            // Inside the fused crystal liquid glass silhouette
            float insideMask = 1.0 - smoothstep(-0.75, 0.85, d);
            if (insideMask <= 0.001) {
                return half4(outRgb * outAlpha, outAlpha);
            }

            float eps = max(1.0, uDensity * 0.75);
            float2 grad = float2(
                sceneSd(p + float2(eps, 0.0)) - sceneSd(p - float2(eps, 0.0)),
                sceneSd(p + float2(0.0, eps)) - sceneSd(p - float2(0.0, eps))
            );
            float2 n = grad / max(length(grad), 0.0001);
            float depth = max(-d, 0.0) / max(uDensity, 0.5); // depth in dp from outer boundary

            // True liquid_glass.html curved lens bezel profile (Snell refraction curve, bezel = 12dp)
            float s = clamp(depth / 12.0, 0.0, 1.0);
            float lensCurve = sqrt(s * max(0.0, 2.0 - s));
            float bezelMask = 1.0 - smoothstep(0.65, 1.0, s);

            // Ultra-clear glass core (translucent dark crystal or pure water glass — NEVER muddy purple sticker!)
            float topGrad = clamp((p.y - (uBubble.y - uBubble.w)) / max(uBubble.w * 2.0, 1.0), 0.0, 1.0);
            float3 darkCore = mix(float3(0.07, 0.10, 0.20), float3(0.03, 0.04, 0.09), topGrad);
            float3 lightCore = mix(float3(1.0, 1.0, 1.0), float3(0.88, 0.94, 1.0), topGrad);
            float3 body = mix(lightCore, darkCore, uDark);

            // Subtle internal edge refraction tint (concentrated in lens ring, keeping center crystal clear!)
            float ringAccent = bezelMask * (1.0 - s * 0.65) * mix(0.28, 0.42, uDark);
            body = mix(body, uAccent, ringAccent);

            // Dark refractive inner groove right behind rim (makes clear glass pop sharply on BOTH pure white & pure black!)
            float innerGroove = exp(-pow((depth - 3.6) / 1.9, 2.0)) * (0.28 + 0.24 * max(n.y, 0.0));
            body = mix(body, float3(0.02, 0.03, 0.08), innerGroove * mix(0.45, 0.65, uDark));

            // Razor-sharp liquid_glass.html Fresnel directional specular rim (-35 deg light source!)
            float rel = atan(n.x, -n.y) + 0.610865;
            float cc = pow(abs(cos(rel)), 2.5);
            float sn = sin(rel) * sin(rel);
            float rimSharp = (0.20 + 0.95 * cc - 0.03 * sn) * exp(-pow(depth / 1.25, 2.0));
            float rimSoft = (0.65 * cc - 0.08 * sn) * exp(-pow(depth / 5.2, 2.0)) * 0.34;

            body = mix(body, float3(1.0), clamp(rimSharp, 0.0, 1.0) * 0.96);
            body = mix(body, rimSoft > 0.0 ? float3(1.0) : float3(0.02, 0.04, 0.09), clamp(abs(rimSoft), 0.0, 0.65));

            // Crisp prismatic chromatic aberration tightly hugging the 1.6dp glass rim (authentic iOS 27 optics!)
            float rimPrism = exp(-pow((depth - 1.1) / 1.35, 2.0));
            float ang = atan(n.y, n.x) / 6.2831853;
            float3 prism = 0.5 + 0.5 * cos(6.2831853 * (ang + float3(0.0, 0.33, 0.67)) + uTime * 0.85);
            body += rimPrism * prism * mix(0.32, 0.44, uDark);

            // Glossy top-left curved water meniscus crescent highlight (signature iOS 27 liquid droplet glint!)
            float topArc = exp(-pow((depth - 2.4) / 2.2, 2.0)) * pow(max(dot(-n, float2(0.42, 0.91)), 0.0), 4.0);
            body += float3(1.0) * topArc * mix(0.85, 0.72, uDark);

            // Bottom-right internal caustic bounce light (refraction exiting opposite side of glass sphere!)
            float caustic = pow(max(dot(n, float2(0.42, 0.91)), 0.0), 3.2) * exp(-pow((depth - 4.2) / 2.8, 2.0));
            body += mix(float3(0.75, 0.94, 1.0), uAccent + float3(0.35), 0.55) * caustic * 0.68;

            // Subtle diagonal glass specular sweep
            float sw = mod(uTime * 0.35, 3.6) * 2.0 - 1.4;
            float sweepLine = exp(-pow((((p.x - uBubble.x) / max(uBubble.z * 2.4, 1.0)) + ((p.y - uBubble.y) / max(uBubble.w * 2.2, 1.0)) - sw) * 4.2, 2.0));
            body += float3(1.0) * sweepLine * 0.16;

            // Expanding liquid tap / metaball-snap ripple wave
            if (uRipple.z >= 0.0 && uRipple.z < 1.35) {
                float rd = length(p - uRipple.xy) / max(uDensity, 0.5);
                float wave = (exp(-pow((rd - uRipple.z * 195.0) / 10.0, 2.0)) +
                              0.55 * exp(-pow((rd - uRipple.z * 195.0 + 28.0) / 8.5, 2.0))) * exp(-uRipple.z * 2.7);
                body += mix(float3(1.0), uAccent + float3(0.4), 0.45) * wave * 0.72;
            }

            // Crystal-clear transparency in center, dense glassy refraction on bezel & specular highlights!
            float coreAlpha = clamp(mix(0.24, 0.36, uDark) + uFrost * 0.34, 0.22, 0.80);
            float bezelAlpha = (1.0 - lensCurve) * 0.22;
            float glassAlpha = clamp(coreAlpha + bezelAlpha + rimSharp * 0.60 + topArc * 0.42 + rimPrism * 0.24 + caustic * 0.24, 0.0, 0.98);

            float finalAlpha = mix(outAlpha, glassAlpha, insideMask);
            float3 finalRgb = mix(outRgb, clamp(body, 0.0, 1.0), insideMask);
            return half4(finalRgb * finalAlpha, finalAlpha);
        }
    """

    /**
     * AGSL Shader: Single Rounded Liquid Glass Panel (for Live Subtitle Bar, Result Card, Gemini Sheet, Error Card).
     */
    const val LIQUID_PANEL_AGSL = """
        uniform float4 uRect;        // cx, cy, halfW, halfH
        uniform float  uRadius;      // corner radius (px)
        uniform float  uDark;        // 1.0 = dark, 0.0 = light
        uniform float  uFrost;       // 0.0..1.0
        uniform float  uTime;        // phase
        uniform float3 uAccent;      // accent RGB
        uniform float  uDensity;     // density

        float sdRoundBox(float2 p, float4 r, float q) {
            float rad = min(q, min(r.z, r.w));
            float2 d = abs(p - r.xy) - r.zw + rad;
            return length(max(d, 0.0)) + min(max(d.x, d.y), 0.0) - rad;
        }

        half4 main(float2 fragCoord) {
            float2 p = fragCoord;
            float d = sdRoundBox(p, uRect, uRadius);

            float dShad = sdRoundBox(p - float2(0.0, 3.0 * uDensity), uRect, uRadius);
            float outMask = smoothstep(-0.6, 0.8, d);
            float shadowFade = 1.0 - smoothstep(2.5 * uDensity, 7.5 * uDensity, d);
            float shadowA = mix(0.16, 0.34, uDark) * (1.0 - smoothstep(-1.0 * uDensity, 6.8 * uDensity, dShad)) * outMask * shadowFade;
            float3 outRgb = float3(0.03, 0.06, 0.14);

            float insideMask = 1.0 - smoothstep(-0.75, 0.85, d);
            if (insideMask <= 0.001) {
                return half4(outRgb * shadowA, shadowA);
            }

            float eps = max(1.0, uDensity * 0.8);
            float2 grad = float2(
                sdRoundBox(p + float2(eps, 0.0), uRect, uRadius) - sdRoundBox(p - float2(eps, 0.0), uRect, uRadius),
                sdRoundBox(p + float2(0.0, eps), uRect, uRadius) - sdRoundBox(p - float2(0.0, eps), uRect, uRadius)
            );
            float2 n = grad / max(length(grad), 0.0001);
            float depth = max(-d, 0.0) / max(uDensity, 0.5);

            float ty = clamp((p.y - (uRect.y - uRect.w)) / max(uRect.w * 2.0, 1.0), 0.0, 1.0);
            float3 darkBody = mix(float3(0.08, 0.11, 0.21), float3(0.04, 0.06, 0.12), ty);
            float3 lightBody = mix(float3(0.99, 0.995, 1.0), float3(0.90, 0.94, 0.99), ty);
            float3 body = mix(lightBody, darkBody, uDark);

            // Soft top-corner iridescent accent wash
            float tx = clamp((p.x - (uRect.x - uRect.z)) / max(uRect.z * 2.0, 1.0), 0.0, 1.0);
            float cornerWash = exp(-((tx - 0.15) * (tx - 0.15) + ty * ty) * 2.4) * mix(0.14, 0.24, uDark);
            body = mix(body, uAccent, cornerWash);

            // Crisp Fresnel specular rim (-35 deg)
            float rel = atan(n.x, -n.y) + 0.610865;
            float cc = pow(abs(cos(rel)), 2.2);
            float sn = sin(rel) * sin(rel);
            float L = mix(0.88, 0.20, uDark);
            float hi = 0.95 * (0.65 + 0.44 * L);
            float rim = hi * (0.12 + 0.88 * cc - 0.02 * sn) * exp(-pow(depth / 1.85, 2.0));
            float sheen = 0.28 * (0.45 + 0.65 * L) * (0.85 * cc - 0.10 * sn) * exp(-pow(depth / 11.0, 2.0));

            body = mix(body, float3(1.0), clamp(rim, 0.0, 1.0) * 0.93);
            body = mix(body, sheen > 0.0 ? float3(1.0) : float3(0.03, 0.05, 0.10), clamp(abs(sheen) * 0.68, 0.0, 0.78));

            // Iridescent prismatic rim shimmer
            float rimI = exp(-pow(depth / 2.5, 2.0));
            float ang = atan(n.y, n.x) / 6.2831853;
            float3 prism = 0.5 + 0.5 * cos(6.2831853 * (ang + float3(0.0, 0.33, 0.67)) + uTime * 0.55);
            body += rimI * prism * mix(0.20, 0.28, uDark);

            // Top inner glass glaze
            float topGlaze = exp(-pow(depth / 6.2, 2.0)) * pow(max(-n.y, 0.0), 2.2);
            body += float3(1.0) * topGlaze * mix(0.36, 0.22, uDark);

            // Bottom internal caustic glow
            float caustic = pow(max(dot(n, float2(0.35, 0.94)), 0.0), 3.0) * exp(-pow((depth - 5.5) / 4.2, 2.0));
            body += mix(float3(0.85, 0.95, 1.0), uAccent + float3(0.3), 0.5) * caustic * 0.34;

            float baseA = clamp(mix(0.72, 0.78, uDark) + uFrost * 0.18, 0.68, 0.95);
            float glassA = clamp(baseA + rim * 0.26, 0.0, 0.98);
            float finalA = mix(shadowA, glassA, insideMask);
            float3 finalRgb = mix(outRgb, clamp(body, 0.0, 1.0), insideMask);
            return half4(finalRgb * finalA, finalA);
        }
    """

    /**
     * Pure Kotlin polynomial smooth-min (`smin`) mirroring `liquid_glass.html` line 1312,
     * exposed for JVM unit tests and geometry calculations!
     */
    fun smoothMin(a: Float, b: Float, k: Float): Float {
        val kk = k.coerceAtLeast(0.001f)
        val h = max(kk - abs(a - b), 0f) / kk
        return min(a, b) - h * h * h * kk / 6f
    }

    /**
     * Pure Kotlin rounded-box SDF mirroring `liquid_glass.html` line 1311.
     */
    fun sdRoundBox(px: Float, py: Float, cx: Float, cy: Float, halfW: Float, halfH: Float, radius: Float): Float {
        val q = min(radius, min(halfW, halfH))
        val dx = abs(px - cx) - halfW + q
        val dy = abs(py - cy) - halfH + q
        return hypot(max(dx, 0f).toDouble(), max(dy, 0f).toDouble()).toFloat() + min(max(dx, dy), 0f) - q
    }

    /**
     * Draws a high-fidelity optical Liquid Glass Metaball pair on Android 10–12 (Canvas fallback)
     * with a genuine curved liquid Bezier bridge when the two shapes are near each other!
     */
    fun drawMetaballFallback(
        canvas: Canvas,
        bubbleRect: RectF,
        menuRect: RectF?,
        bubbleRadius: Float,
        menuRadius: Float,
        density: Float,
        isDark: Boolean,
        frost: Float,
        accentColor: Int,
        rippleX: Float,
        rippleY: Float,
        rippleAgeSec: Float
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val combinedPath = Path()
        combinedPath.addRoundRect(bubbleRect, bubbleRadius, bubbleRadius, Path.Direction.CW)

        if (menuRect != null && menuRect.width() > 4f && menuRect.height() > 4f) {
            combinedPath.addRoundRect(menuRect, menuRadius, menuRadius, Path.Direction.CW)
            // Compute liquid metaball Bezier bridge connecting bubble and menu when close!
            val bridge = buildLiquidBridgePath(bubbleRect, menuRect, maxBridgeGap = 38f * density)
            if (bridge != null) {
                combinedPath.op(bridge, Path.Op.UNION)
            }
        }

        // 1. Soft elevation shadow
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = if (isDark) Color.argb(90, 6, 10, 26) else Color.argb(46, 16, 28, 60)
        }
        canvas.save()
        canvas.translate(0f, 3.5f * density)
        canvas.drawPath(combinedPath, shadowPaint)
        canvas.restore()

        // 2. Translucent crystalline glass fill (crystal clear center, never muddy opaque sticker!)
        val bounds = RectF()
        combinedPath.computeBounds(bounds, true)
        val bodyAlpha = ((if (isDark) 118 else 128) + (frost * 72f).toInt()).coerceIn(96, 212)
        val topCol = if (isDark) Color.argb(bodyAlpha, 22, 32, 60) else Color.argb(bodyAlpha, 252, 254, 255)
        val botCol = if (isDark) Color.argb(bodyAlpha, 8, 12, 26) else Color.argb(bodyAlpha, 224, 236, 252)
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(bounds.left, bounds.top, bounds.left, bounds.bottom, topCol, botCol, Shader.TileMode.CLAMP)
        canvas.drawPath(combinedPath, paint)

        // 3. Subtle refractive accent ring near outer bezel
        paint.shader = RadialGradient(
            bubbleRect.centerX(),
            bubbleRect.centerY(),
            max(bubbleRect.width(), bubbleRect.height()) * 0.65f,
            intArrayOf(
                Color.TRANSPARENT,
                Color.argb(if (isDark) 82 else 48, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.45f, 0.85f, 1.0f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(combinedPath, paint)

        // 4. Crisp top-left meniscus specular crescent highlight
        canvas.save()
        canvas.clipPath(combinedPath)
        paint.shader = LinearGradient(
            bounds.left, bounds.top, bounds.left, bounds.top + bounds.height() * 0.42f,
            Color.argb(if (isDark) 135 else 200, 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(bounds, paint)

        // 5. Optional expanding tap/merge liquid ripple
        if (rippleAgeSec in 0f..1.1f) {
            val rPx = rippleAgeSec * 150f * density
            val waveAlpha = ((1f - rippleAgeSec / 1.1f) * 140f).toInt().coerceIn(0, 140)
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * density
            paint.color = Color.argb(waveAlpha, 255, 255, 255)
            canvas.drawCircle(rippleX, rippleY, rPx, paint)
        }
        canvas.restore()

        // 6. Iridescent + Fresnel directional glass rim
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.6f * density
        paint.shader = SweepGradient(
            bounds.centerX(),
            bounds.centerY(),
            intArrayOf(
                Color.argb(235, 255, 255, 255),
                Color.argb(140, 56, 194, 255),
                Color.argb(110, 184, 102, 255),
                Color.argb(225, 255, 255, 255),
                Color.argb(130, 255, 95, 158),
                Color.argb(235, 255, 255, 255)
            ),
            null
        )
        canvas.drawPath(combinedPath, paint)
    }

    /**
     * Constructs a smooth concave metaball neck (cubic Bezier bridge) between two horizontal rounded shapes
     * when their edge gap is within [maxBridgeGap].
     */
    fun buildLiquidBridgePath(a: RectF, b: RectF, maxBridgeGap: Float): Path? {
        val leftRect = if (a.centerX() <= b.centerX()) a else b
        val rightRect = if (a.centerX() <= b.centerX()) b else a
        val gap = rightRect.left - leftRect.right
        if (gap > maxBridgeGap) return null

        // Strength = 1.0 when touching/overlapping, smoothly pinches down to 0 at maxBridgeGap
        val t = (1f - (gap / maxBridgeGap).coerceIn(0f, 1f))
        val anchorLeftX = leftRect.centerX() + leftRect.width() * 0.22f
        val anchorRightX = rightRect.centerX() - rightRect.width() * 0.22f
        if (anchorRightX <= anchorLeftX) return null

        val cy = (leftRect.centerY() + rightRect.centerY()) / 2f
        val leftHalfH = leftRect.height() * 0.44f
        val rightHalfH = rightRect.height() * 0.44f
        val midX = (leftRect.right + rightRect.left) / 2f
        // Concave neck waist narrows gracefully as the droplets pull apart!
        val neckHalfH = min(leftHalfH, rightHalfH) * (0.28f + 0.68f * t * t)

        return Path().apply {
            moveTo(anchorLeftX, leftRect.centerY() - leftHalfH)
            cubicTo(
                midX, cy - neckHalfH,
                midX, cy - neckHalfH,
                anchorRightX, rightRect.centerY() - rightHalfH
            )
            lineTo(anchorRightX, rightRect.centerY() + rightHalfH)
            cubicTo(
                midX, cy + neckHalfH,
                midX, cy + neckHalfH,
                anchorLeftX, leftRect.centerY() + leftHalfH
            )
            close()
        }
    }

    fun colorToRgbFloat3(color: Int): Triple<Float, Float, Float> =
        Triple(Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f)
}

/**
 * Reusable Liquid Glass container View for all floating windows (Live Subtitle Capsule, Result Card,
 * Error Card, Protected Banner). Uses hardware AGSL `LIQUID_PANEL_AGSL` on Android 13–16 and crisp
 * optical Fresnel Canvas fallback on Android 10–12!
 */
class LiquidGlassSurfaceLayout(
    context: Context,
    private var cornerDp: Float = 24f,
    private var accentColor: Int = Color.parseColor("#38BDF8"),
    private var isDark: Boolean = true,
    private var frost: Float = 0.28f
) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private val insetPx = (6f * density).toInt()
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var panelShader: RuntimeShader? = null
    private val drawRect = RectF()
    private var animPhase: Float = 0.6f

    init {
        setWillNotDraw(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            panelShader = runCatching { RuntimeShader(LiquidGlassRenderer.LIQUID_PANEL_AGSL) }.getOrNull()
        }
    }

    fun updateStyle(
        dark: Boolean = isDark,
        frostValue: Float = frost,
        accent: Int = accentColor,
        cornerRadiusDp: Float = cornerDp
    ) {
        if (isDark != dark || frost != frostValue || accentColor != accent || cornerDp != cornerRadiusDp) {
            isDark = dark
            frost = frostValue.coerceIn(0f, 1f)
            accentColor = accent
            cornerDp = cornerRadiusDp
            invalidate()
        }
    }

    /**
     * Plays the authentic `liquid_glass.html` spring pop-in animation (`scale 0.91 -> 1.02 -> 1.0`).
     */
    fun playLiquidAppear() {
        scaleX = 0.91f
        scaleY = 0.91f
        alpha = 0f
        animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(320L)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.35f))
            .start()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) {
            super.onDraw(canvas)
            return
        }

        val margin = 7f * density
        drawRect.set(margin, margin * 0.7f, w - margin, h - margin * 1.25f)
        val radiusPx = min(cornerDp * density, min(drawRect.width(), drawRect.height()) / 2f)

        val shader = panelShader
        var drewWithShader = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
            drewWithShader = try {
                val (ar, ag, ab) = LiquidGlassRenderer.colorToRgbFloat3(accentColor)
                shader.setFloatUniform("uRect", drawRect.centerX(), drawRect.centerY(), drawRect.width() / 2f, drawRect.height() / 2f)
                shader.setFloatUniform("uRadius", radiusPx)
                shader.setFloatUniform("uDark", if (isDark) 1f else 0f)
                shader.setFloatUniform("uFrost", frost)
                shader.setFloatUniform("uTime", animPhase)
                shader.setFloatUniform("uAccent", ar, ag, ab)
                shader.setFloatUniform("uDensity", density)
                shaderPaint.shader = shader
                canvas.drawRect(0f, 0f, w, h, shaderPaint)
                true
            } catch (t: Throwable) {
                // Never let a GPU/AGSL quirk crash the overlay service: fall back to Canvas rendering.
                Log.e("LiquidGlassSurface", "AGSL panel shader failed; using Canvas fallback", t)
                shaderPaint.shader = null
                panelShader = null
                false
            }
        }
        if (!drewWithShader) {
            LiquidGlassRenderer.drawMetaballFallback(
                canvas = canvas,
                bubbleRect = drawRect,
                menuRect = null,
                bubbleRadius = radiusPx,
                menuRadius = radiusPx,
                density = density,
                isDark = isDark,
                frost = frost,
                accentColor = accentColor,
                rippleX = 0f,
                rippleY = 0f,
                rippleAgeSec = -1f
            )
        }
        super.onDraw(canvas)
    }

    fun extraShadowMarginPx(): Int = insetPx
}
