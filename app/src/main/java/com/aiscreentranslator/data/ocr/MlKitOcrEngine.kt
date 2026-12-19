package com.aiscreentranslator.data.ocr

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import com.aiscreentranslator.domain.model.BoundingBoxRect
import com.aiscreentranslator.domain.model.OcrBlock
import com.aiscreentranslator.domain.model.OcrResult
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.ocr.OcrPostProcessor
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * High-speed, Landscape-Aware on-device OCR Engine powered by Google ML Kit Text Recognition v2.
 * - Preserves crisp resolution in BOTH Portrait and Landscape (caps longest side at 1600px so 2400x1080 -> 1600x720, NEVER crushing height to 324px!)
 * - Samples the REAL perimeter background color around every detected text box for seamless borderless text replacement
 * - Tightens line bounding boxes by trimming low-confidence stray edge elements
 * - Filters status-bar clock/battery chrome and tiny artwork specks
 */
interface ScreenOcrEngine {
    suspend fun recognize(
        bitmap: Bitmap,
        sourceLanguage: SourceLanguage,
        cropRect: Rect? = null,
        smallTextBoost: Boolean = true,
        minConfidence: Float = 0.45f,
        suppressDuplicates: Boolean = true,
        fastMode: Boolean = false,
        excludeRects: List<Rect> = emptyList()
    ): OcrResult

    fun close()
}

class MlKitOcrEngine : ScreenOcrEngine {

    private val latinRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val chineseRecognizer: TextRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    override suspend fun recognize(
        bitmap: Bitmap,
        sourceLanguage: SourceLanguage,
        cropRect: Rect?,
        smallTextBoost: Boolean,
        minConfidence: Float,
        suppressDuplicates: Boolean,
        fastMode: Boolean,
        excludeRects: List<Rect>
    ): OcrResult = withContext(Dispatchers.Default) {
        val startMs = System.currentTimeMillis()
        var workingBitmap: Bitmap? = null
        var createdWorkingBitmap = false

        try {
            val safeCrop = cropRect?.let { clampRect(bitmap, it) }
            val offsetX = safeCrop?.left ?: 0
            val offsetY = safeCrop?.top ?: 0

            val cropped = if (safeCrop != null) {
                Bitmap.createBitmap(bitmap, safeCrop.left, safeCrop.top, safeCrop.width(), safeCrop.height())
                    .also { createdWorkingBitmap = true }
            } else {
                bitmap
            }

            var scaleX = 1f
            var scaleY = 1f
            val maxSide = max(cropped.width, cropped.height)
            val prepared = when {
                // Landscape-safe sharp scaling: cap LONGEST side at 1920px so bold/italic comic lettering & Chinese strokes stay crisp!
                fastMode && safeCrop == null && maxSide > 1440 -> {
                    val ratio = 1440f / maxSide.toFloat()
                    val targetW = (cropped.width * ratio).roundToInt().coerceAtLeast(1)
                    val targetH = (cropped.height * ratio).roundToInt().coerceAtLeast(1)
                    val scaled = Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
                    scaleX = targetW.toFloat() / cropped.width.toFloat()
                    scaleY = targetH.toFloat() / cropped.height.toFloat()
                    if (createdWorkingBitmap && cropped != bitmap) cropped.recycle()
                    createdWorkingBitmap = true
                    scaled
                }
                smallTextBoost && (min(cropped.width, cropped.height) < 640 || safeCrop != null) -> {
                    val boosted = enhanceForSmallText(cropped)
                    scaleX = boosted.width.toFloat() / cropped.width.toFloat().coerceAtLeast(1f)
                    scaleY = boosted.height.toFloat() / cropped.height.toFloat().coerceAtLeast(1f)
                    if (createdWorkingBitmap && cropped != bitmap) cropped.recycle()
                    createdWorkingBitmap = true
                    boosted
                }
                else -> cropped
            }
            workingBitmap = prepared

            val inputImage = InputImage.fromBitmap(prepared, 0)
            val isLandscape = bitmap.width > bitmap.height
            val minStatusBarY = if (safeCrop == null && !isLandscape) (bitmap.height * 0.036f).roundToInt() else 0

            val rawBlocks: List<OcrBlock> = when (sourceLanguage) {
                SourceLanguage.ENGLISH -> {
                    val result = latinRecognizer.process(inputImage).await()
                    extractBlocks(bitmap, result, SourceLanguage.ENGLISH, scaleX, scaleY, offsetX, offsetY, minStatusBarY, excludeRects)
                }

                SourceLanguage.CHINESE_SIMPLIFIED,
                SourceLanguage.CHINESE_TRADITIONAL -> {
                    val result = chineseRecognizer.process(inputImage).await()
                    extractBlocks(bitmap, result, sourceLanguage, scaleX, scaleY, offsetX, offsetY, minStatusBarY, excludeRects)
                }

                SourceLanguage.AUTO,
                SourceLanguage.JAPANESE,
                SourceLanguage.KOREAN,
                SourceLanguage.THAI -> {
                    // Always run Chinese + Latin recognizers IN PARALLEL on multi-core ARM64!
                    // Running Chinese-only in fastMode previously missed stylized/small English words!
                    coroutineScope {
                        val zhDeferred = async {
                            runCatching { chineseRecognizer.process(inputImage).await() }.getOrNull()
                        }
                        val enDeferred = async {
                            runCatching { latinRecognizer.process(inputImage).await() }.getOrNull()
                        }
                        val zhBlocks = zhDeferred.await()?.let {
                            extractBlocks(bitmap, it, SourceLanguage.CHINESE_SIMPLIFIED, scaleX, scaleY, offsetX, offsetY, minStatusBarY, excludeRects)
                        }.orEmpty()
                        val enBlocks = enDeferred.await()?.let {
                            extractBlocks(bitmap, it, SourceLanguage.ENGLISH, scaleX, scaleY, offsetX, offsetY, minStatusBarY, excludeRects)
                        }.orEmpty()
                        zhBlocks + enBlocks
                    }
                }
            }

            val elapsed = System.currentTimeMillis() - startMs
            OcrPostProcessor.processBlocks(
                rawBlocks = rawBlocks,
                minConfidence = minConfidence,
                suppressDuplicates = suppressDuplicates,
                processingTimeMs = elapsed,
                allowThaiSource = sourceLanguage == SourceLanguage.THAI
            )
        } finally {
            if (createdWorkingBitmap && workingBitmap != null && workingBitmap != bitmap && !workingBitmap.isRecycled) {
                workingBitmap.recycle()
            }
        }
    }

    private data class TightLine(
        val text: String,
        val box: Rect,
        val confidence: Float
    )

    private fun extractBlocks(
        sourceBitmap: Bitmap,
        visionText: Text,
        defaultScript: SourceLanguage,
        scaleX: Float,
        scaleY: Float,
        offsetX: Int,
        offsetY: Int,
        minStatusBarY: Int,
        excludeRects: List<Rect>
    ): List<OcrBlock> {
        val output = mutableListOf<OcrBlock>()
        for (block in visionText.textBlocks) {
            if (block.boundingBox == null) continue
            val tightLines = block.lines.mapNotNull { buildTightLine(it) }
            if (tightLines.isEmpty()) continue

            // Split overly tall/loose ML Kit blocks into tight sub-groups so overlay patches match exact text size!
            val clusters = clusterTightLines(tightLines)
            for (cluster in clusters) {
                val leftPx = cluster.minOf { it.box.left }
                val topPx = cluster.minOf { it.box.top }
                val rightPx = cluster.maxOf { it.box.right }
                val bottomPx = cluster.maxOf { it.box.bottom }

                val screenBox = BoundingBoxRect(
                    left = (leftPx / scaleX).roundToInt() + offsetX,
                    top = (topPx / scaleY).roundToInt() + offsetY,
                    right = (rightPx / scaleX).roundToInt() + offsetX,
                    bottom = (bottomPx / scaleY).roundToInt() + offsetY
                )

                // Ignore status bar clock & tiny artwork specks (<12px)
                if (screenBox.bottom <= minStatusBarY) continue
                if (screenBox.height < 9 || screenBox.width < 9) continue

                // Exclude any OCR box overlapping our own Floating Bubble / Subtitle Bar / Active In-Place Patches!
                val cx = screenBox.centerX.roundToInt()
                val cy = screenBox.centerY.roundToInt()
                val boxArea = screenBox.area.coerceAtLeast(1)
                val hitsExcluded = excludeRects.any { ex ->
                    if (ex.contains(cx, cy)) {
                        true
                    } else {
                        val ix = (min(ex.right, screenBox.right) - max(ex.left, screenBox.left)).coerceAtLeast(0)
                        val iy = (min(ex.bottom, screenBox.bottom) - max(ex.top, screenBox.top)).coerceAtLeast(0)
                        (ix * iy).toFloat() / boxArea.toFloat() >= 0.38f
                    }
                }
                if (hitsExcluded) continue

                val lineTexts = cluster.map { it.text }
                val joinedText = lineTexts.joinToString("\n")
                val conf = cluster.map { it.confidence }.average().toFloat()

                // Reject very low-confidence tiny artwork specks while preserving stylized italic comic lettering!
                val hasCjk = joinedText.any { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF }
                val letterCount = joinedText.count { it.isLetter() }
                val wordCount = joinedText.split(Regex("\\s+")).count { tok -> tok.count { it.isLetter() } >= 2 }
                val minBlockConf = if (!hasCjk && (letterCount < 5 || wordCount <= 1)) 0.24f else 0.18f
                if (!hasCjk && conf < minBlockConf) continue

                val (bgColor, textColor, isUniform) = sampleBoxColors(sourceBitmap, screenBox)

                output.add(
                    OcrBlock(
                        text = joinedText,
                        boundingBox = screenBox,
                        confidence = conf,
                        scriptHint = defaultScript,
                        lines = lineTexts,
                        sampledBgColor = bgColor,
                        sampledTextColor = textColor,
                        isUniformBg = isUniform
                    )
                )
            }
        }
        return output
    }

    /**
     * Trims bogus low-confidence / gibberish edge elements from an ML Kit Text.Line so its bounding box
     * hugs ONLY the real text (never expanding over anime pillows or thumbs-down icons!).
     */
    private fun buildTightLine(line: Text.Line): TightLine? {
        val lineBox = line.boundingBox ?: return null
        val rawText = line.text.trim()
        if (rawText.isEmpty()) return null
        val lineConf = line.confidence.takeIf { it in 0f..1f } ?: estimateConfidenceFallback(rawText)

        val elements = line.elements.filter { it.text.trim().isNotEmpty() && it.boundingBox != null }
        if (elements.size <= 1) {
            return TightLine(rawText, lineBox, lineConf)
        }

        // Check if this line is primarily CJK; trim stray low-confidence or far-away edge noise so box stays dead-on!
        val totalCjk = rawText.count { it.code in 0x4E00..0x9FFF }
        val lineH = lineBox.height().coerceAtLeast(10)
        val filteredElements = elements.filterIndexed { idx, el ->
            val t = el.text.trim()
            val elConf = el.confidence.takeIf { it in 0f..1f } ?: lineConf
            val isFirst = idx == 0
            val isLast = idx == elements.lastIndex
            val isEdge = isFirst || isLast
            val edgeGap = when {
                isFirst && elements.size > 1 ->
                    (elements[1].boundingBox!!.left - el.boundingBox!!.right).coerceAtLeast(0)
                isLast && elements.size > 1 ->
                    (el.boundingBox!!.left - elements[elements.lastIndex - 1].boundingBox!!.right).coerceAtLeast(0)
                else -> 0
            }
            val isIsolatedEdgeNoise = isEdge && edgeGap > (lineH * 1.7f) &&
                (elConf < 0.68f || t.length <= 2 || (totalCjk >= 2 && t.none { it.code in 0x4E00..0x9FFF }))
            when {
                isIsolatedEdgeNoise -> false
                isEdge && elConf < 0.48f && t.length <= 2 -> false
                isEdge && totalCjk >= 3 && t.none { it.code in 0x4E00..0x9FFF } &&
                    (elConf < 0.65f || OcrPostProcessor.isSuspiciousAlphanumericSoup(t)) -> false
                else -> true
            }
        }

        if (filteredElements.isEmpty() || filteredElements.size == elements.size) {
            return TightLine(rawText, lineBox, lineConf)
        }

        val tightBox = Rect(
            filteredElements.minOf { it.boundingBox!!.left },
            filteredElements.minOf { it.boundingBox!!.top },
            filteredElements.maxOf { it.boundingBox!!.right },
            filteredElements.maxOf { it.boundingBox!!.bottom }
        )
        val rebuiltText = buildString {
            filteredElements.forEachIndexed { i, el ->
                if (i > 0) {
                    val prev = filteredElements[i - 1].text.lastOrNull()
                    val cur = el.text.firstOrNull()
                    val bothCjk = prev != null && cur != null &&
                        (prev.code in 0x4E00..0x9FFF || prev in "【】「」『』，。！？：；") &&
                        (cur.code in 0x4E00..0x9FFF || cur in "【】「」『』，。！？：；")
                    if (!bothCjk) append(' ')
                }
                append(el.text.trim())
            }
        }.trim()
        val confs = filteredElements.mapNotNull { e -> e.confidence.takeIf { it in 0f..1f } }
        val avgConf = if (confs.isNotEmpty()) confs.average().toFloat() else lineConf
        return if (rebuiltText.isEmpty()) null else TightLine(rebuiltText, tightBox, avgConf)
    }

    /**
     * Samples the outer perimeter pixels immediately surrounding [box] in [bitmap] to determine:
     * 1. Median RGB background color (so the patch seamlessly blends into speech bubbles, menus, video bars)
     * 2. Optimal high-contrast text color (White on dark backgrounds, Deep Charcoal on light backgrounds)
     * 3. Whether the background is uniform (low color variance) vs textured/video scene
     */
    private fun sampleBoxColors(bitmap: Bitmap, box: BoundingBoxRect): Triple<Int, Int, Boolean> {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 4 || h < 4) return Triple(Color.rgb(16, 20, 30), Color.WHITE, false)

        val margin = 6
        val topY = (box.top - margin).coerceIn(0, h - 1)
        val botY = (box.bottom + margin).coerceIn(0, h - 1)
        val leftX = (box.left - margin).coerceIn(0, w - 1)
        val rightX = (box.right + margin).coerceIn(0, w - 1)

        val rs = IntArray(24)
        val gs = IntArray(24)
        val bs = IntArray(24)
        var count = 0
        var pureDarkHits = 0
        var pureLightHits = 0

        fun samplePixel(px: Int, py: Int) {
            if (count >= 24) return
            val c = bitmap.getPixel(px.coerceIn(0, w - 1), py.coerceIn(0, h - 1))
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val luma = (r * 77 + g * 150 + b * 29) shr 8
            if (luma <= 20) pureDarkHits++
            if (luma >= 234) pureLightHits++
            rs[count] = r
            gs[count] = g
            bs[count] = b
            count++
        }

        // Sample 8 points along top & bottom edges + 4 points along left & right edges
        val spanW = (box.right - box.left).coerceAtLeast(1)
        val spanH = (box.bottom - box.top).coerceAtLeast(1)
        for (i in 0 until 8) {
            val x = box.left + (spanW * i) / 7
            samplePixel(x, topY)
            samplePixel(x, botY)
        }
        for (i in 1..4) {
            val y = box.top + (spanH * i) / 5
            samplePixel(leftX, y)
            samplePixel(rightX, y)
        }

        if (count == 0) return Triple(Color.rgb(10, 12, 18), Color.WHITE, false)

        val sortedR = rs.copyOf(count).apply { sort() }
        val sortedG = gs.copyOf(count).apply { sort() }
        val sortedB = bs.copyOf(count).apply { sort() }
        val mid = count / 2
        val q1 = count / 4
        val q3 = (count * 3 / 4).coerceAtMost(count - 1)

        // If >=45% of outer perimeter is pure black (manhwa/dark panel) or pure white (manga speech bubble),
        // ignore stray bright/dark adjacent-line fringes so the patch blends 100% seamlessly!
        val isPureDarkPanel = pureDarkHits * 100 >= count * 45
        val isPureLightBubble = pureLightHits * 100 >= count * 45
        val pickIdx = when {
            isPureDarkPanel -> q1
            isPureLightBubble -> q3
            else -> mid
        }
        val medR = sortedR[pickIdx]
        val medG = sortedG[pickIdx]
        val medB = sortedB[pickIdx]

        val spread = abs(sortedR[q3] - sortedR[q1]) + abs(sortedG[q3] - sortedG[q1]) + abs(sortedB[q3] - sortedB[q1])
        val isUniform = isPureDarkPanel || isPureLightBubble || spread <= 54

        val bgColor = Color.rgb(medR, medG, medB)
        val luminance = 0.299f * medR + 0.587f * medG + 0.114f * medB
        val textColor = if (luminance >= 145f) Color.rgb(17, 24, 39) else Color.WHITE

        return Triple(bgColor, textColor, isUniform)
    }

    /**
     * Groups ML Kit lines ONLY when they are vertically tight (gap <= 0.70 * lineHeight) and horizontally aligned.
     * Prevents giant loosely-merged boxes that cover thumbnails or buttons!
     */
    private fun clusterTightLines(lines: List<TightLine>): List<List<TightLine>> {
        if (lines.size <= 1) return listOf(lines)
        val sorted = lines.sortedBy { it.box.top }
        val clusters = mutableListOf<MutableList<TightLine>>()
        for (line in sorted) {
            val lb = line.box
            val lastCluster = clusters.lastOrNull()
            if (lastCluster == null) {
                clusters.add(mutableListOf(line))
            } else {
                val prev = lastCluster.last().box
                val lineH = (prev.height().coerceAtLeast(1) + lb.height().coerceAtLeast(1)) / 2f
                val vGap = lb.top - prev.bottom
                val hOverlap = (minOf(prev.right, lb.right) - maxOf(prev.left, lb.left))
                val minW = minOf(prev.width(), lb.width()).coerceAtLeast(1)
                if (vGap <= lineH * 0.70f && hOverlap > minW * 0.30f) {
                    lastCluster.add(line)
                } else {
                    clusters.add(mutableListOf(line))
                }
            }
        }
        return clusters
    }

    private fun estimateConfidenceFallback(text: String): Float {
        val clean = text.trim()
        if (clean.isEmpty()) return 0f
        val validChars = clean.count { it.isLetterOrDigit() || it.code in 0x4E00..0x9FFF || it.isWhitespace() }
        val ratio = validChars.toFloat() / clean.length.toFloat()
        return (0.45f + 0.45f * ratio).coerceIn(0.25f, 0.90f)
    }

    private fun clampRect(source: Bitmap, rect: Rect): Rect? {
        val left = rect.left.coerceIn(0, (source.width - 1).coerceAtLeast(0))
        val top = rect.top.coerceIn(0, (source.height - 1).coerceAtLeast(0))
        val right = rect.right.coerceIn(left + 1, source.width)
        val bottom = rect.bottom.coerceIn(top + 1, source.height)
        if ((right - left) < 4 || (bottom - top) < 4) return null
        return Rect(left, top, right, bottom)
    }

    private fun enhanceForSmallText(source: Bitmap): Bitmap {
        val scale = when {
            source.width < 400 -> 2.0f
            source.width < 800 -> 1.5f
            else -> 1.0f
        }
        val targetW = (source.width * scale).toInt().coerceAtMost(2048)
        val targetH = (source.height * scale).toInt().coerceAtMost(2048)

        val result = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val contrast = 1.15f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val cm = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        paint.colorFilter = ColorMatrixColorFilter(cm)
        canvas.drawBitmap(source, Rect(0, 0, source.width, source.height), Rect(0, 0, targetW, targetH), paint)
        return result
    }

    override fun close() {
        runCatching { latinRecognizer.close() }
        runCatching { chineseRecognizer.close() }
    }
}
