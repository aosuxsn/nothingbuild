package com.aiscreentranslator.domain.live

import com.aiscreentranslator.domain.capture.FrameChangeDetector
import com.aiscreentranslator.domain.model.BoundingBoxRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Scroll detection on the fine averaged luma grid: any scroll distance must be caught (the old 24x24 point grid only
 * saw multiples of ~1/24 of the screen), while static pages, tiny animations, video noise and our own patches must not
 * look like a scroll.
 */
class FineGridScrollDetectionTest {

    private val w = 360
    private val h = 800
    private val detector = FrameChangeDetector()

    private data class Theme(val bg: Int, val fg: Int)

    private val light = Theme(0xFFFFFFFF.toInt(), 0xFF202020.toInt())
    private val dark = Theme(0xFF101010.toInt(), 0xFFC0C0C0.toInt())

    private fun hash(a: Int, b: Int): Int {
        var x = a * 73856093 xor b * 19349663
        x = x xor (x ushr 13)
        x *= 0x5bd1e995.toInt()
        x = x xor (x ushr 15)
        return x
    }

    /** Endless "text page": a text line every 30px; glyph-like blocks of random darkness. */
    private fun contentPixel(x: Int, yAbs: Int, t: Theme): Int {
        val line = Math.floorDiv(yAbs, 30)
        val off = Math.floorMod(yAbs, 30)
        if ((hash(line, 99) and 0xFF) >= 6 * 25) return t.bg
        if (off !in 7..17) return t.bg
        val widthPx = 70 + (hash(line, 5) and 0xFF)
        if (x < 20 || x > 20 + widthPx) return t.bg
        val glyph = (x - 20) / 3
        return if ((hash(glyph + line * 31, off / 2) and 0xFF) < 180) t.fg else t.bg
    }

    private fun render(
        scrollY: Int,
        t: Theme,
        blink: Boolean = false,
        noise: Random? = null,
        noiseRect: BoundingBoxRect? = null,
        patch: BoundingBoxRect? = null
    ): IntArray {
        val px = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) px[y * w + x] = contentPixel(x, y + scrollY, t)
        // fixed app bar + nav bar (never scroll)
        for (y in 0 until 50) for (x in 0 until w) px[y * w + x] = 0xFF3355AA.toInt()
        for (y in h - 50 until h) for (x in 0 until w) px[y * w + x] = 0xFF222222.toInt()
        if (blink) for (y in 330 until 345) for (x in 170 until 177) px[y * w + x] = t.fg
        if (noise != null && noiseRect != null) {
            for (y in noiseRect.top until noiseRect.bottom) for (x in noiseRect.left until noiseRect.right) {
                val v = noise.nextInt(256)
                px[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        if (patch != null) {
            for (y in patch.top until patch.bottom) for (x in patch.left until patch.right) px[y * w + x] = 0xFF101010.toInt()
        }
        return px
    }

    private fun sig(px: IntArray) = detector.extractSignature(px, w, h)

    @Test
    fun signature_carriesFineGrid() {
        val s = sig(render(1000, light))
        assertTrue(s.hasFineGrid)
        assertEquals(s.fineCols * s.fineRows, s.fineSamples.size)
    }

    @Test
    fun staticPage_isNotAScroll() {
        val a = sig(render(1000, light))
        val b = sig(render(1000, light))
        assertFalse(InPlaceOverlayTracker.detectVerticalScroll(a, b))
    }

    @Test
    fun scroll_isDetected_forAnyDistanceAndDirection_lightAndDark() {
        for (theme in listOf(light, dark)) {
            val base = sig(render(1000, theme))
            // includes distances that are NOT a multiple of a grid row (the old detector missed those)
            for (dy in listOf(10, 13, 21, 37, 60, 100, 150, 220)) {
                assertTrue("down $dy", InPlaceOverlayTracker.detectVerticalScroll(base, sig(render(1000 + dy, theme))))
                assertTrue("up $dy", InPlaceOverlayTracker.detectVerticalScroll(base, sig(render(1000 - dy, theme))))
            }
        }
    }

    @Test
    fun blinkingCursor_sceneNoise_andFade_areNotAScroll() {
        val base = sig(render(1000, light))
        assertFalse(InPlaceOverlayTracker.detectVerticalScroll(base, sig(render(1000, light, blink = true))))

        val nr = BoundingBoxRect(30, 150, 330, 500)
        val n1 = sig(render(1000, light, noise = Random(1), noiseRect = nr))
        val n2 = sig(render(1000, light, noise = Random(2), noiseRect = nr))
        assertFalse(InPlaceOverlayTracker.detectVerticalScroll(n1, n2))

        val src = render(1000, light)
        val faded = IntArray(src.size) { i ->
            val p = src[i]
            val r = ((p shr 16) and 0xFF) * 7 / 10
            val g = ((p shr 8) and 0xFF) * 7 / 10
            val b = (p and 0xFF) * 7 / 10
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        assertFalse(InPlaceOverlayTracker.detectVerticalScroll(sig(src), sig(faded)))
    }

    @Test
    fun ourOwnPatches_areIgnored_whenPassedAsExcludeRects() {
        val patch = BoundingBoxRect(20, 360, 250, 440)
        val a = sig(render(1000, light, patch = patch))
        val scrolled = sig(render(1040, light, patch = patch))
        assertTrue(InPlaceOverlayTracker.detectVerticalScroll(a, scrolled, excludeRects = listOf(patch)))
        assertFalse(InPlaceOverlayTracker.detectVerticalScroll(a, sig(render(1000, light, patch = patch)), excludeRects = listOf(patch)))
    }

    @Test
    fun coarseSignatures_stillUseTheLegacyDetector() {
        val grid = 24
        fun makeSig(lumaAt: (Int, Int) -> Int): FrameChangeDetector.FrameSignature {
            val arr = ByteArray(grid * grid)
            for (r in 0 until grid) for (c in 0 until grid) arr[r * grid + c] = lumaAt(r, c).coerceIn(0, 255).toByte()
            return FrameChangeDetector.FrameSignature(1080, 2400, arr, 0.5f)
        }
        fun pageLuma(pageRow: Int, col: Int): Int = if (pageRow >= 14) 0 else ((pageRow * 47 + col * 29) % 180) + 40
        val before = makeSig { r, c -> pageLuma(r, c) }
        assertFalse(InPlaceOverlayTracker.detectVerticalScroll(before, makeSig { r, c -> pageLuma(r, c) }))
        assertTrue(InPlaceOverlayTracker.detectVerticalScroll(before, makeSig { r, c -> pageLuma(r + 2, c) }))
    }
}
