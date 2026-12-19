package com.aiscreentranslator.domain.capture

import kotlin.math.abs

/**
 * Lightweight luminance-grid frame change detector and protected/blank frame detector.
 * Runs in microseconds on a small grid (e.g. 24x24) before invoking ML Kit OCR,
 * drastically reducing CPU and battery consumption during Continuous Live Translation.
 */
class FrameChangeDetector {

    data class FrameSignature(
        val width: Int,
        val height: Int,
        val lumaSamples: ByteArray,
        val nonBlackRatio: Float,
        /**
         * Fine luminance grid ([fineCols] x [fineRows] cell AVERAGES, row-major). The coarse 24x24 grid above samples single
         * pixels, so text lines scrolling over a flat background are almost invisible to it. This finer grid averages many
         * pixels per cell and is what the in-place overlay uses to notice scrolling / page changes. Empty for legacy callers.
         */
        val fineSamples: ByteArray = ByteArray(0),
        val fineCols: Int = 0,
        val fineRows: Int = 0
    ) {
        val isLikelyProtectedOrBlank: Boolean
            get() = nonBlackRatio < 0.005f

        val hasFineGrid: Boolean
            get() = fineCols > 0 && fineRows > 0 && fineSamples.size == fineCols * fineRows
    }

    private var lastSignature: FrameSignature? = null

    /**
     * Computes a compact luminance signature from ARGB pixel buffer (works on both Android Bitmap pixels and JVM tests).
     */
    fun extractSignature(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        gridSize: Int = 24
    ): FrameSignature {
        if (width <= 0 || height <= 0 || argbPixels.isEmpty()) {
            return FrameSignature(0, 0, ByteArray(0), 0f)
        }
        val samples = ByteArray(gridSize * gridSize)
        var nonBlack = 0
        var idx = 0

        for (gy in 0 until gridSize) {
            val y = ((gy + 0.5f) * height / gridSize).toInt().coerceIn(0, height - 1)
            val rowOffset = y * width
            for (gx in 0 until gridSize) {
                val x = ((gx + 0.5f) * width / gridSize).toInt().coerceIn(0, width - 1)
                val pixelIdx = (rowOffset + x).coerceIn(0, argbPixels.size - 1)
                val pixel = argbPixels[pixelIdx]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                val luma = (0.299f * r + 0.587f * g + 0.114f * b).toInt().coerceIn(0, 255)
                samples[idx++] = luma.toByte()
                if (luma > 4) nonBlack++
            }
        }
        val ratio = nonBlack.toFloat() / samples.size.toFloat()
        val fineCols = minOf(FINE_COLS, width)
        val fineRows = minOf(FINE_ROWS, height)
        val fine = extractFineGrid(argbPixels, width, height, fineCols, fineRows)
        return FrameSignature(width, height, samples, ratio, fine, fineCols, fineRows)
    }

    /**
     * Area-averages luma into FINE_COLS x FINE_ROWS cells. EVERY pixel row is read (so a page scrolled by any number of pixels
     * changes the cell means smoothly instead of aliasing against thin text strokes); horizontally only every [FINE_X_STRIDE]-th
     * pixel is read, which is lossless for the vertical-scroll use case because the same columns are sampled in every frame.
     * ~0.65M pixel reads for a 1080x2400 frame.
     */
    private fun extractFineGrid(argbPixels: IntArray, width: Int, height: Int, cols: Int, rows: Int): ByteArray {
        val xStart = IntArray(cols) { fx -> fx * width / cols }
        val xEnd = IntArray(cols) { fx -> maxOf(xStart[fx] + 1, (fx + 1) * width / cols).coerceAtMost(width) }
        val xCount = IntArray(cols) { fx -> (xEnd[fx] - xStart[fx] + FINE_X_STRIDE - 1) / FINE_X_STRIDE }
        val cellSum = IntArray(cols * rows)
        val rowCount = IntArray(rows)
        val lastIdx = argbPixels.size - 1
        for (y in 0 until height) {
            val fy = (y.toLong() * rows / height).toInt().coerceIn(0, rows - 1)
            rowCount[fy]++
            val rowOffset = y * width
            val cellBase = fy * cols
            for (fx in 0 until cols) {
                var sum = 0
                var x = xStart[fx]
                val end = xEnd[fx]
                while (x < end) {
                    val p = argbPixels[minOf(rowOffset + x, lastIdx)]
                    sum += ((p shr 16) and 0xFF) + (((p shr 8) and 0xFF) shl 1) + (p and 0xFF)
                    x += FINE_X_STRIDE
                }
                cellSum[cellBase + fx] += sum
            }
        }
        val out = ByteArray(cols * rows)
        for (fy in 0 until rows) {
            val rc = rowCount[fy].coerceAtLeast(1)
            for (fx in 0 until cols) {
                val n = 4 * rc * xCount[fx].coerceAtLeast(1) // luma = (r + 2g + b) / 4
                out[fy * cols + fx] = (cellSum[fy * cols + fx] / n).coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /**
     * Computes visual difference ratio in [0.0, 1.0] compared to previous accepted frame.
     */
    fun computeDifference(previous: FrameSignature?, current: FrameSignature): Float {
        if (previous == null) return 1.0f
        if (previous.lumaSamples.size != current.lumaSamples.size || current.lumaSamples.isEmpty()) {
            return 1.0f
        }
        var changedCells = 0
        for (i in current.lumaSamples.indices) {
            val p = previous.lumaSamples[i].toInt() and 0xFF
            val c = current.lumaSamples[i].toInt() and 0xFF
            if (abs(c - p) >= 12) {
                changedCells++
            }
        }
        return changedCells.toFloat() / current.lumaSamples.size.toFloat()
    }

    /**
     * Returns true if the frame has changed beyond [threshold] since the last committed frame.
     */
    fun hasSignificantChange(current: FrameSignature, threshold: Float): Boolean {
        val diff = computeDifference(lastSignature, current)
        if (diff >= threshold) {
            lastSignature = current
            return true
        }
        return false
    }

    fun reset() {
        lastSignature = null
    }

    companion object {
        const val FINE_COLS = 40
        const val FINE_ROWS = 256
        private const val FINE_X_STRIDE = 4
    }
}
