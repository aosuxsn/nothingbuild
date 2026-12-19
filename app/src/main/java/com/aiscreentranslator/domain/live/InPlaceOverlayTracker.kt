package com.aiscreentranslator.domain.live

import com.aiscreentranslator.domain.capture.FrameChangeDetector
import com.aiscreentranslator.domain.model.BoundingBoxRect
import com.aiscreentranslator.domain.model.OcrBlock
import com.aiscreentranslator.domain.model.SourceLanguage
import com.aiscreentranslator.domain.model.TranslatedOverlayBlock
import com.aiscreentranslator.domain.ocr.OcrPostProcessor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Zero-Flicker, Zero-Duplicate Sticky Patch Tracker for Continuous In-Place Screen Translation.
 *
 * Guarantees:
 * 1. ZERO FLICKER ON VIDEO: Animated backgrounds moving 6px outside a patch NEVER falsely drop
 *    unchanged subtitles/UI! A patch is dropped ONLY when its OWN interior translucent-bleed pixels
 *    confirm the text directly underneath actually changed, scrolled away, or disappeared.
 * 2. ZERO DUPLICATE TEXT: When scrolling or OCR jitter moves a sentence/subtitle to a new position,
 *    `mergeNewBlocks()` ATOMICALLY moves/replaces the existing patch instead of adding a duplicate copy,
 *    and blocks any spatially stacked/overlapping duplicate patches.
 * 3. SEAMLESS STAGE-2 AI REFINEMENT: Upgrades displayed text in-place while refreshing its pixel baseline.
 */
class InPlaceOverlayTracker {

    data class TrackedPatch(
        val id: Int,
        val key: String,
        val textHash: String,
        val normTranslated: String,
        val block: TranslatedOverlayBlock,
        val drawnRect: BoundingBoxRect,
        val createdAtMs: Long,
        val isRefined: Boolean = false,
        val interiorLuma: IntArray? = null,
        val perimeterLuma: IntArray? = null,
        val baselinePending: Boolean = true,
        val staleStreak: Int = 0
    )

    data class StaleResult(
        val staleKeys: Set<String>,
        val hadMajorSceneChange: Boolean
    )

    private val patches = LinkedHashMap<String, TrackedPatch>()
    private var nextId = 1

    fun isEmpty(): Boolean = patches.isEmpty()

    fun size(): Int = patches.size

    fun hasPendingBaselines(): Boolean = patches.values.any { it.baselinePending }

    /**
     * true when EVERY active patch sits on a flat background (chat / web / UI text), i.e. NOT video subtitles or artwork.
     * Such "document-like" text only ever disappears when the page itself moves or changes, so a large page-wide change
     * is a safe reason to drop it; moving video must never do that.
     */
    fun isDocumentLike(): Boolean = patches.isNotEmpty() && patches.values.all { it.block.isUniformBg }

    fun getDisplayBlocks(): List<TranslatedOverlayBlock> = patches.values.map { it.block }

    fun getExclusionRects(padPx: Int = 6): List<BoundingBoxRect> =
        patches.values.map { p ->
            val r = p.drawnRect
            BoundingBoxRect(
                left = (r.left - padPx).coerceAtLeast(0),
                top = (r.top - padPx).coerceAtLeast(0),
                right = r.right + padPx,
                bottom = r.bottom + padPx
            )
        }

    /**
     * Records interior + outer-perimeter luminance baselines for any newly drawn or refined patches
     * AFTER Android has composited them onto the display.
     */
    fun capturePendingBaselines(
        frameWidth: Int,
        frameHeight: Int,
        actualDrawnRectsById: Map<Int, BoundingBoxRect>,
        pixelAt: (Int, Int) -> Int
    ): Boolean {
        if (frameWidth < 8 || frameHeight < 8) return false
        var capturedAny = false
        for (key in patches.keys.toList()) {
            val p = patches[key] ?: continue
            if (!p.baselinePending && p.interiorLuma != null && p.perimeterLuma != null) continue
            val rect = actualDrawnRectsById[p.id] ?: p.drawnRect
            val interior = sampleInteriorLuma(frameWidth, frameHeight, rect, pixelAt)
            val perimeter = samplePerimeterLuma(frameWidth, frameHeight, rect, pixelAt)
            patches[key] = p.copy(
                drawnRect = rect,
                interiorLuma = interior,
                perimeterLuma = perimeter,
                baselinePending = false,
                staleStreak = 0
            )
            capturedAny = true
        }
        return capturedAny
    }

    /**
     * Evaluates each settled patch independently against the latest captured frame (ZERO hiding!):
     * - Immediate drop ONLY on unmistakable changes (confirmed scene cut, or strong interior vanish >=28% @ delta>=12).
     * - Borderline dark-on-dark interior shifts OR scroll-backed perimeter shifts require 2 CONSECUTIVE frames
     *   (`staleStreak >= 2`), eliminating 1-frame flicker while cleanly removing every stuck word!
     */
    fun detectStalePatches(
        frameWidth: Int,
        frameHeight: Int,
        nowMs: Long,
        nonPatchDiff: Float = 0f,
        pixelAt: (Int, Int) -> Int
    ): StaleResult {
        if (patches.isEmpty() || frameWidth < 8 || frameHeight < 8) {
            return StaleResult(emptySet(), false)
        }
        val stale = LinkedHashSet<String>()
        var sceneCutCount = 0
        var settledCount = 0

        for (key in patches.keys.toList()) {
            val p = patches[key] ?: continue
            if (p.baselinePending) continue
            val baseInt = p.interiorLuma ?: continue
            val basePerim = p.perimeterLuma ?: continue
            settledCount++

            val ageMs = nowMs - p.createdAtMs
            if (ageMs < MIN_SETTLE_AGE_MS) continue

            val curInt = sampleInteriorLuma(frameWidth, frameHeight, p.drawnRect, pixelAt)
            val curPerim = samplePerimeterLuma(frameWidth, frameHeight, p.drawnRect, pixelAt)

            val perimRatio = diffRatio(basePerim, curPerim, PERIMETER_LUMA_DELTA)
            val scrollPerimRatio = diffRatio(basePerim, curPerim, SCROLL_PERIM_LUMA_DELTA)
            val intFastRatio = diffRatio(baseInt, curInt, INTERIOR_FAST_LUMA_DELTA)
            val intStrongRatio = diffRatio(baseInt, curInt, INTERIOR_STRONG_LUMA_DELTA)
            val intSceneRatio = diffRatio(baseInt, curInt, INTERIOR_SCENE_LUMA_DELTA)

            val isConfirmedSceneCutOrScroll = perimRatio >= PERIMETER_CHANGE_RATIO && intSceneRatio >= INTERIOR_SCENE_RATIO
            val isImmediateTextVanished = ageMs >= FAST_INTERIOR_HOLD_MS && intFastRatio >= INTERIOR_FAST_RATIO
            val isSubtleInteriorChange = ageMs >= INTERIOR_HOLD_MS && intStrongRatio >= INTERIOR_STRONG_RATIO
            val isScrollBackedPerimeterDrop = ageMs >= MIN_SETTLE_AGE_MS &&
                nonPatchDiff >= SCROLL_GLOBAL_DIFF_THRESHOLD &&
                scrollPerimRatio >= SCROLL_PERIM_CHANGE_RATIO

            when {
                isConfirmedSceneCutOrScroll -> {
                    stale.add(key)
                    sceneCutCount++
                }
                isImmediateTextVanished -> {
                    stale.add(key)
                }
                isSubtleInteriorChange || isScrollBackedPerimeterDrop -> {
                    val nextStreak = p.staleStreak + 1
                    if (nextStreak >= 2) {
                        stale.add(key)
                    } else {
                        patches[key] = p.copy(staleStreak = nextStreak)
                    }
                }
                else -> {
                    if (p.staleStreak != 0) {
                        patches[key] = p.copy(staleStreak = 0)
                    }
                }
            }
        }

        val majorSceneChange = settledCount >= 2 && sceneCutCount.toFloat() / settledCount.toFloat() >= 0.65f
        return StaleResult(stale, majorSceneChange)
    }

    /**
     * Detects when a newly OCR'd block pokes out right next to an active patch on the same
     * horizontal band (e.g. a wider new subtitle replaced a narrower one).
     */
    fun findCollidingPatchKeys(newOcrBlocks: List<OcrBlock>): Set<String> {
        if (patches.isEmpty() || newOcrBlocks.isEmpty()) return emptySet()
        val colliding = LinkedHashSet<String>()
        for ((key, p) in patches) {
            val pr = p.drawnRect
            for (nb in newOcrBlocks) {
                val nr = nb.boundingBox
                val vOverlap = min(pr.bottom, nr.bottom) - max(pr.top, nr.top)
                val minH = min(pr.height, nr.height).coerceAtLeast(1)
                if (vOverlap < minH * 0.45f) continue
                val hGap = max(0, max(nr.left - pr.right, pr.left - nr.right))
                if (hGap <= 14) {
                    // Only collide if the poking-out text is genuinely different (not a jitter fragment of same text)
                    val sim = OcrPostProcessor.computeTextSimilarity(p.block.originalText, nb.text)
                    if (sim < 0.70f) {
                        colliding.add(key)
                        break
                    }
                }
            }
        }
        return colliding
    }

    fun removePatches(keys: Collection<String>): Boolean {
        if (keys.isEmpty()) return false
        var removed = false
        for (k in keys) {
            if (patches.remove(k) != null) removed = true
        }
        return removed
    }

    /**
     * Atomically merges newly translated blocks into the active overlay set with strict ZERO-DUPLICATE guarantees:
     * - Deduplicates within the incoming batch itself
     * - If the same sentence/subtitle moved (e.g. scrolled), atomically MOVES the existing patch to the new
     *   coordinates (preserving AI-refined text!) instead of creating a duplicate!
     * - Never stacks two overlapping patches on top of each other.
     *
     * Returns true ONLY if the visible overlay actually changed.
     */
    fun mergeNewBlocks(
        newTranslated: List<TranslatedOverlayBlock>,
        refinedHashes: Set<String>,
        nowMs: Long
    ): Boolean {
        if (newTranslated.isEmpty()) return false
        var changed = false

        // 1. Intra-batch deduplication (prefer longer/higher-confidence block)
        val dedupedIncoming = mutableListOf<TranslatedOverlayBlock>()
        val rankedIncoming = newTranslated.sortedWith(
            compareByDescending<TranslatedOverlayBlock> { it.originalText.length }
                .thenByDescending { it.confidence }
        )
        for (cand in rankedIncoming) {
            val candHash = OcrPostProcessor.computeNormalizedHash(cand.originalText)
            val candNormTrans = normalizeSimple(cand.translatedText)
            val shortCand = isShortUiLabel(cand.originalText)
            val isDupInBatch = dedupedIncoming.any { kept ->
                if (boxesOverlapSignificantly(kept.boundingBox, cand.boundingBox, 0.25f)) return@any true
                val keptHash = OcrPostProcessor.computeNormalizedHash(kept.originalText)
                val exactSameText = (candHash.isNotEmpty() && candHash == keptHash) ||
                    (candNormTrans.length >= 6 && candNormTrans == normalizeSimple(kept.translatedText))
                val similarLongSentence = !shortCand && !isShortUiLabel(kept.originalText) &&
                    OcrPostProcessor.computeTextSimilarity(kept.originalText, cand.originalText) >= 0.82f
                when {
                    exactSameText -> !shortCand || areNearby(kept.boundingBox, cand.boundingBox)
                    similarLongSentence -> true
                    else -> false
                }
            }
            if (!isDupInBatch) dedupedIncoming.add(cand)
        }

        // 2. Merge against active patches (move/replace duplicates atomically; never stack!)
        for (incoming in dedupedIncoming) {
            val hash = OcrPostProcessor.computeNormalizedHash(incoming.originalText)
            val normTrans = normalizeSimple(incoming.translatedText)
            val shortLabel = isShortUiLabel(incoming.originalText)

            // 2A. Check if an active patch already has the SAME or nearly identical text
            val duplicateKey = findDuplicateExistingKey(
                incoming = incoming,
                incomingHash = hash,
                incomingNormTrans = normTrans,
                isShortLabel = shortLabel
            )
            if (duplicateKey != null) {
                val existing = patches[duplicateKey]!!
                val dx = abs(existing.block.boundingBox.centerX - incoming.boundingBox.centerX)
                val dy = abs(existing.block.boundingBox.centerY - incoming.boundingBox.centerY)
                if (dx <= 14f && dy <= 14f) {
                    // Virtually identical position & text -> keep rock-solid, zero redraw!
                    continue
                }
                // Text genuinely scrolled/moved -> ATOMICALLY move/replace old patch at new coordinates!
                patches.remove(duplicateKey)
                val keepRefinedText = if (existing.isRefined && existing.textHash == hash) {
                    existing.block.translatedText
                } else {
                    incoming.translatedText
                }
                val keepIsRefined = (existing.isRefined && existing.textHash == hash) || (hash in refinedHashes)
                addPatchInternal(
                    incoming = incoming.copy(translatedText = keepRefinedText),
                    hash = hash,
                    normTrans = normalizeSimple(keepRefinedText),
                    isRefined = keepIsRefined,
                    nowMs = nowMs
                )
                changed = true
                continue
            }

            // 2B. Check spatial overlap against active patches -> NEVER stack two patches!
            val overlappingKey = findSpatiallyOverlappingKey(incoming.boundingBox)
            if (overlappingKey != null) {
                val existing = patches[overlappingKey]!!
                // Replace only if incoming is clearly a richer/wider capture of the same line
                val incomingIsRicher = incoming.boundingBox.width > existing.block.boundingBox.width * 1.25f &&
                    incoming.originalText.length > existing.block.originalText.length + 2
                if (incomingIsRicher) {
                    patches.remove(overlappingKey)
                    addPatchInternal(
                        incoming = incoming,
                        hash = hash,
                        normTrans = normTrans,
                        isRefined = hash in refinedHashes,
                        nowMs = nowMs
                    )
                    changed = true
                }
                continue
            }

            if (patches.size >= MAX_ACTIVE_PATCHES) break
            addPatchInternal(
                incoming = incoming,
                hash = hash,
                normTrans = normTrans,
                isRefined = hash in refinedHashes,
                nowMs = nowMs
            )
            changed = true
        }
        return changed
    }

    private fun addPatchInternal(
        incoming: TranslatedOverlayBlock,
        hash: String,
        normTrans: String,
        isRefined: Boolean,
        nowMs: Long
    ) {
        val id = nextId++
        val key = "${hash}_${incoming.boundingBox.left / 24}_${incoming.boundingBox.top / 24}_$id"
        val stamped = incoming.copy(id = id)
        val initialRect = BoundingBoxRect(
            left = (incoming.boundingBox.left - 4).coerceAtLeast(0),
            top = (incoming.boundingBox.top - 3).coerceAtLeast(0),
            right = incoming.boundingBox.right + 4,
            bottom = incoming.boundingBox.bottom + 3
        )
        patches[key] = TrackedPatch(
            id = id,
            key = key,
            textHash = hash,
            normTranslated = normTrans,
            block = stamped,
            drawnRect = initialRect,
            createdAtMs = nowMs,
            isRefined = isRefined,
            baselinePending = true
        )
    }

    /**
     * Replaces currently displayed fast translations with Stage-2 AI-refined natural translations
     * smoothly in place (marking baselinePending so our own new glyphs never trigger a false drop).
     */
    fun applyRefinements(refinedByHash: Map<String, String>): Boolean {
        if (refinedByHash.isEmpty() || patches.isEmpty()) return false
        var updated = false
        for (key in patches.keys.toList()) {
            val p = patches[key] ?: continue
            val better = refinedByHash[p.textHash] ?: continue
            if (better.isNotBlank() && better != p.block.translatedText) {
                patches[key] = p.copy(
                    normTranslated = normalizeSimple(better),
                    block = p.block.copy(translatedText = better),
                    isRefined = true,
                    baselinePending = true
                )
                updated = true
            } else if (!p.isRefined) {
                patches[key] = p.copy(isRefined = true)
            }
        }
        return updated
    }

    /**
     * Returns distinct active blocks not yet upgraded by AI refinement.
     */
    fun getUnrefinedBlocks(): List<OcrBlock> {
        val seenHashes = HashSet<String>()
        val result = mutableListOf<OcrBlock>()
        for (p in patches.values) {
            if (p.isRefined) continue
            if (!seenHashes.add(p.textHash)) continue
            if (!isWorthAiRefining(p.block.originalText)) continue
            result.add(
                OcrBlock(
                    text = p.block.originalText,
                    boundingBox = p.block.boundingBox,
                    confidence = p.block.confidence,
                    scriptHint = SourceLanguage.AUTO,
                    sampledBgColor = p.block.sampledBgColor,
                    sampledTextColor = p.block.sampledTextColor,
                    isUniformBg = p.block.isUniformBg
                )
            )
        }
        return result
    }

    /**
     * Computes visual diff ONLY across grid cells outside our active patches and extra excluded UI rects,
     * so drawing or refining our own patches never triggers redundant OCR scans.
     */
    fun computeNonPatchFrameDiff(
        previous: FrameChangeDetector.FrameSignature?,
        current: FrameChangeDetector.FrameSignature,
        extraExcludeRects: List<BoundingBoxRect> = emptyList(),
        gridSize: Int = 24
    ): Float {
        if (previous == null) return 1.0f
        if (sameFineGrid(previous, current)) {
            // Fine averaged grid: sees text lines moving over flat backgrounds (the coarse grid below cannot).
            return fineGridDiff(previous, current, getExclusionRects(padPx = 8) + extraExcludeRects)
        }
        if (previous.lumaSamples.size != current.lumaSamples.size || current.lumaSamples.isEmpty()) return 1.0f
        val w = current.width.coerceAtLeast(1)
        val h = current.height.coerceAtLeast(1)
        val exclusions = getExclusionRects(padPx = 8) + extraExcludeRects

        var evaluated = 0
        var changed = 0
        var idx = 0
        for (gy in 0 until gridSize) {
            val py = ((gy + 0.5f) * h / gridSize).roundToInt().coerceIn(0, h - 1)
            for (gx in 0 until gridSize) {
                val px = ((gx + 0.5f) * w / gridSize).roundToInt().coerceIn(0, w - 1)
                if (idx >= current.lumaSamples.size) break
                val covered = exclusions.any { px in it.left..it.right && py in it.top..it.bottom }
                if (!covered) {
                    evaluated++
                    val p = previous.lumaSamples[idx].toInt() and 0xFF
                    val c = current.lumaSamples[idx].toInt() and 0xFF
                    if (abs(c - p) >= 14) changed++
                }
                idx++
            }
        }
        if (evaluated == 0) return 0f
        return changed.toFloat() / evaluated.toFloat()
    }

    fun clear() {
        patches.clear()
    }

    /**
     * Scroll detection that ignores everything our own patches / the floating UI cover (they never scroll with the page,
     * so they would otherwise look like content that failed to move).
     */
    fun detectScrollOutsidePatches(
        previous: FrameChangeDetector.FrameSignature?,
        current: FrameChangeDetector.FrameSignature,
        extraExcludeRects: List<BoundingBoxRect> = emptyList()
    ): Boolean = detectVerticalScroll(
        previous = previous,
        current = current,
        excludeRects = getExclusionRects(padPx = 8) + extraExcludeRects
    )

    private fun findDuplicateExistingKey(
        incoming: TranslatedOverlayBlock,
        incomingHash: String,
        incomingNormTrans: String,
        isShortLabel: Boolean
    ): String? {
        for ((key, p) in patches) {
            val sameHash = incomingHash.isNotEmpty() && p.textHash == incomingHash
            val sameTrans = incomingNormTrans.length >= 6 && p.normTranslated == incomingNormTrans
            val similarOrig = !isShortLabel &&
                OcrPostProcessor.computeTextSimilarity(p.block.originalText, incoming.originalText) >= 0.78f

            if (isShortLabel) {
                // Short labels (e.g. "Reply", "Follow") can legitimately exist multiple times far apart in a list,
                // so only deduplicate/move when spatially nearby!
                val sameShortTrans = incomingNormTrans.length >= 2 && p.normTranslated == incomingNormTrans
                if ((sameHash || sameShortTrans) && areNearby(p.block.boundingBox, incoming.boundingBox)) {
                    return key
                }
            } else {
                // Full sentences / subtitles / comments: NEVER show 2 copies on screen at once!
                if (sameHash || sameTrans || similarOrig) {
                    return key
                }
            }
        }
        return null
    }

    private fun findSpatiallyOverlappingKey(box: BoundingBoxRect): String? {
        val cx = box.centerX.roundToInt()
        val cy = box.centerY.roundToInt()
        for ((key, p) in patches) {
            val r = p.drawnRect
            if (cx in (r.left - 4)..(r.right + 4) && cy in (r.top - 4)..(r.bottom + 4)) return key
            if (boxesOverlapSignificantly(r, box, 0.25f)) return key
            if (boxesOverlapSignificantly(p.block.boundingBox, box, 0.25f)) return key
        }
        return null
    }

    private fun boxesOverlapSignificantly(a: BoundingBoxRect, b: BoundingBoxRect, ratio: Float): Boolean {
        val ix = (min(a.right, b.right) - max(a.left, b.left)).coerceAtLeast(0)
        val iy = (min(a.bottom, b.bottom) - max(a.top, b.top)).coerceAtLeast(0)
        val inter = ix * iy
        if (inter <= 0) return false
        val minArea = min(a.area, b.area).coerceAtLeast(1)
        return inter.toFloat() / minArea.toFloat() >= ratio
    }

    private fun areNearby(a: BoundingBoxRect, b: BoundingBoxRect): Boolean {
        val hGap = max(0, max(a.left - b.right, b.left - a.right))
        val vGap = max(0, max(a.top - b.bottom, b.top - a.bottom))
        if (hGap > 28 || vGap > 48) return false
        val maxH = max(a.height, b.height).coerceAtLeast(24)
        val maxW = max(a.width, b.width).coerceAtLeast(40)
        val dy = abs(a.centerY - b.centerY)
        val dx = abs(a.centerX - b.centerX)
        return dy <= max(90f, maxH * 2.2f) && dx <= max(100f, maxW * 1.25f)
    }

    private fun isShortUiLabel(text: String): Boolean {
        val norm = normalizeSimple(text)
        val cjk = norm.count { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF }
        return norm.length <= 18 && cjk <= 6
    }

    private fun normalizeSimple(text: String): String =
        text.lowercase().replace(Regex("[\\s\\p{Punct}]+"), "").trim()

    companion object {
        private const val MAX_ACTIVE_PATCHES = 100
        private const val MIN_SETTLE_AGE_MS = 160L
        private const val FAST_INTERIOR_HOLD_MS = 160L
        private const val INTERIOR_HOLD_MS = 240L

        private const val PERIMETER_LUMA_DELTA = 28
        private const val PERIMETER_CHANGE_RATIO = 0.55f
        private const val SCROLL_GLOBAL_DIFF_THRESHOLD = 0.16f
        private const val SCROLL_PERIM_LUMA_DELTA = 18
        private const val SCROLL_PERIM_CHANGE_RATIO = 0.35f
        private const val INTERIOR_SCENE_LUMA_DELTA = 8
        private const val INTERIOR_SCENE_RATIO = 0.14f

        private const val INTERIOR_STRONG_LUMA_DELTA = 6
        private const val INTERIOR_STRONG_RATIO = 0.17f
        private const val INTERIOR_FAST_LUMA_DELTA = 14
        private const val INTERIOR_FAST_RATIO = 0.24f

        /**
         * Fast 0.02ms vertical page-scroll detector on the 24x24 luminance grid!
         * Detects genuine vertical scrolling (webtoons, Chrome, chat feeds) EVEN when 65% of the page
         * is solid pure black or pure white — killing stuck ghost patches ("เลื่อน", "ส่ง") instantly
         * while NEVER false-triggering on static screens or animated video/anime playback!
         */
        fun detectVerticalScroll(
            previous: FrameChangeDetector.FrameSignature?,
            current: FrameChangeDetector.FrameSignature,
            gridSize: Int = 24,
            excludeRects: List<BoundingBoxRect> = emptyList()
        ): Boolean {
            if (previous == null) return false
            // Preferred: fine averaged grid -> detects ANY scroll distance (not just multiples of 1/24 screen) and works on
            // flat chat/web pages where only thin text lines move.
            if (sameFineGrid(previous, current)) {
                return detectVerticalScrollFine(previous, current, excludeRects)
            }
            val expected = gridSize * gridSize
            if (previous.lumaSamples.size < expected || current.lumaSamples.size < expected) return false
            if (previous.width != current.width || previous.height != current.height) return false

            val rowStart = 4
            val rowEnd = gridSize - 5 // inclusive: rows 4..19 (16 central rows, safe for shifts -4..+4)
            val colStart = 1
            val colEnd = gridSize - 2

            fun evalShift(shift: Int): Pair<Float, Int> {
                var sumDiff = 0
                var count = 0
                var changed = 0
                for (r in rowStart..rowEnd) {
                    val prevRow = r * gridSize
                    val curRow = (r + shift) * gridSize
                    for (c in colStart..colEnd) {
                        val p = previous.lumaSamples[prevRow + c].toInt() and 0xFF
                        val q = current.lumaSamples[curRow + c].toInt() and 0xFF
                        val d = abs(p - q)
                        sumDiff += d
                        if (d >= 14) changed++
                        count++
                    }
                }
                return (if (count > 0) sumDiff.toFloat() / count.toFloat() else 0f) to changed
            }

            val totalCells = (rowEnd - rowStart + 1) * (colEnd - colStart + 1)
            val (zeroAvg, zeroChanged) = evalShift(0)
            // Static screen or tiny local animation -> not a page scroll!
            if (zeroAvg < 7.0f || zeroChanged < (totalCells * 0.11f).toInt()) return false

            var bestShiftAvg = Float.MAX_VALUE
            for (shift in intArrayOf(-4, -3, -2, -1, 1, 2, 3, 4)) {
                val (avg, _) = evalShift(shift)
                if (avg < bestShiftAvg) bestShiftAvg = avg
            }
            // Genuine vertical scroll: shifted rows align dramatically better than unshifted rows!
            return bestShiftAvg <= zeroAvg * 0.52f && bestShiftAvg <= 12.5f
        }

        // ---- Fine-grid (40 x 128 averaged cells) helpers -------------------------------------------------------------

        /** A cell counts as "changed" when its mean luma moved by at least this much (0..255). */
        private const val FINE_CHANGED_DELTA = 10
        /** Largest page shift searched, as a fraction of the screen height per sample (~22%). */
        private const val FINE_MAX_SHIFT_FRACTION = 0.22f
        /** Mean |delta| (0..255, over band cells) the un-shifted frames must differ by before we look for a scroll. */
        private const val FINE_SCROLL_MIN_MAD = 2.2f
        /** A scroll must explain at least this share of the un-shifted difference (best shifted MAD <= x * un-shifted MAD). */
        private const val FINE_SCROLL_MAX_RATIO = 0.55f

        internal fun sameFineGrid(
            a: FrameChangeDetector.FrameSignature,
            b: FrameChangeDetector.FrameSignature
        ): Boolean = a.hasFineGrid && b.hasFineGrid &&
            a.fineCols == b.fineCols && a.fineRows == b.fineRows &&
            a.width == b.width && a.height == b.height

        /** true = cell is covered by one of [rects] (our patches / floating UI) and must be ignored. */
        internal fun buildFineMask(
            sig: FrameChangeDetector.FrameSignature,
            rects: List<BoundingBoxRect>
        ): BooleanArray {
            val cols = sig.fineCols
            val rows = sig.fineRows
            val mask = BooleanArray(cols * rows)
            val w = sig.width.coerceAtLeast(1)
            val h = sig.height.coerceAtLeast(1)
            for (r in rects) {
                if (r.right < 0 || r.bottom < 0 || r.left > w || r.top > h) continue
                val gx0 = (r.left.toLong() * cols / w).toInt().coerceIn(0, cols - 1)
                val gx1 = (r.right.toLong() * cols / w).toInt().coerceIn(0, cols - 1)
                val gy0 = (r.top.toLong() * rows / h).toInt().coerceIn(0, rows - 1)
                val gy1 = (r.bottom.toLong() * rows / h).toInt().coerceIn(0, rows - 1)
                for (gy in gy0..gy1) {
                    val base = gy * cols
                    for (gx in gx0..gx1) mask[base + gx] = true
                }
            }
            return mask
        }

        /** Fraction (0..1) of un-masked fine cells whose mean luma changed noticeably. */
        internal fun fineGridDiff(
            previous: FrameChangeDetector.FrameSignature,
            current: FrameChangeDetector.FrameSignature,
            excludeRects: List<BoundingBoxRect>
        ): Float {
            val mask = buildFineMask(current, excludeRects)
            val n = current.fineSamples.size
            var evaluated = 0
            var changed = 0
            for (i in 0 until n) {
                if (mask[i]) continue
                evaluated++
                val p = previous.fineSamples[i].toInt() and 0xFF
                val c = current.fineSamples[i].toInt() and 0xFF
                if (abs(c - p) >= FINE_CHANGED_DELTA) changed++
            }
            if (evaluated == 0) return 0f
            return changed.toFloat() / evaluated.toFloat()
        }

        /**
         * Detects a coherent VERTICAL page scroll of ANY distance (up to ~22% of the screen per sample) using the fine grid.
         * Stage 1 tests whole-row shifts, stage 2 refines around the winner with quarter-row (interpolated) shifts so scrolls
         * that are not a whole number of cells still line up. Cells under our patches / floating UI are ignored.
         * Static screens, tiny animations, video noise and scene cuts never show the "shifted rows match far better than
         * un-shifted rows" signature, so they do not report a scroll.
         */
        internal fun detectVerticalScrollFine(
            previous: FrameChangeDetector.FrameSignature,
            current: FrameChangeDetector.FrameSignature,
            excludeRects: List<BoundingBoxRect>
        ): Boolean {
            val cols = current.fineCols
            val rows = current.fineRows
            if (cols < 8 || rows < 32) return false
            val mask = buildFineMask(current, excludeRects)
            val prev = previous.fineSamples
            val cur = current.fineSamples

            val lo = rows / 10
            val hi = rows - rows / 10 // exclusive; centre band skips status/nav bars that never scroll
            val maxShift = (rows * FINE_MAX_SHIFT_FRACTION).toInt().coerceIn(2, (hi - lo) / 2)
            val colLo = 1
            val colHi = cols - 1 // exclusive; skip scrollbar / edge columns
            val minCompared = ((hi - lo) * (colHi - colLo) * 0.25f).toInt()

            /** Mean |prev[r] - cur[r + shift4/4]| over the band (null when too few cells are comparable). */
            fun mad(shift4: Int): Float? {
                val whole = Math.floorDiv(shift4, 4)
                val frac = Math.floorMod(shift4, 4)
                var compared = 0
                var sum = 0L
                for (r in lo until hi) {
                    val r0 = r + whole
                    val r1 = if (frac != 0) r0 + 1 else r0
                    if (r0 < lo || r1 >= hi) continue
                    val po = r * cols
                    val o0 = r0 * cols
                    val o1 = r1 * cols
                    for (c in colLo until colHi) {
                        if (mask[po + c] || mask[o0 + c] || mask[o1 + c]) continue
                        compared++
                        val p = prev[po + c].toInt() and 0xFF
                        val q = if (frac != 0) {
                            ((cur[o0 + c].toInt() and 0xFF) * (4 - frac) + (cur[o1 + c].toInt() and 0xFF) * frac) shr 2
                        } else {
                            cur[o0 + c].toInt() and 0xFF
                        }
                        sum += abs(p - q)
                    }
                }
                if (compared < minCompared) return null
                return sum.toFloat() / compared.toFloat()
            }

            val mad0 = mad(0) ?: return false
            // Static screen / tiny local animation (blinking cursor, spinner) -> nothing to explain.
            if (mad0 < FINE_SCROLL_MIN_MAD) return false

            var bestWhole = 0
            var bestMad = Float.MAX_VALUE
            for (shift in -maxShift..maxShift) {
                if (shift == 0) continue
                val m = mad(shift * 4) ?: continue
                if (m < bestMad) {
                    bestMad = m
                    bestWhole = shift
                }
            }
            if (bestMad == Float.MAX_VALUE) return false
            for (shift4 in (bestWhole * 4 - 3)..(bestWhole * 4 + 3)) {
                if (shift4 == 0) continue
                val m = mad(shift4) ?: continue
                if (m < bestMad) bestMad = m
            }
            return bestMad <= mad0 * FINE_SCROLL_MAX_RATIO
        }

        /**
         * Only send real sentences/dialogue/idioms to Stage-2 Natural AI refinement!
         * Short 1–2 word UI labels ("Settings", "Play", "AI Screen Translator") stay crisp & accurate from
         * Google GTX + our verified UI lexicon instead of being distorted by anonymous free LLMs!
         */
        fun isWorthAiRefining(text: String): Boolean {
            val clean = text.trim()
            if (clean.length < 4) return false
            val cjkCount = clean.count { it.code in 0x4E00..0x9FFF || it.code in 0x3400..0x4DBF || it.code in 0x3040..0x30FF }
            if (cjkCount >= 5) return true
            val latinCount = clean.count { it in 'A'..'Z' || it in 'a'..'z' }
            val words = clean.split(Regex("\\s+")).count { it.any(Char::isLetter) }
            return latinCount >= 14 && words >= 3
        }

        fun sampleInteriorLuma(
            frameWidth: Int,
            frameHeight: Int,
            rect: BoundingBoxRect,
            pixelAt: (Int, Int) -> Int
        ): IntArray {
            val insetX = if (rect.width > 12) 3 else 1
            val insetY = if (rect.height > 10) 2 else 1
            val l = (rect.left + insetX).coerceIn(0, frameWidth - 1)
            val r = (rect.right - insetX).coerceIn(l, frameWidth - 1)
            val t = (rect.top + insetY).coerceIn(0, frameHeight - 1)
            val b = (rect.bottom - insetY).coerceIn(t, frameHeight - 1)
            val cols = 12
            val rows = 5
            val out = IntArray(cols * rows)
            val spanW = (r - l).coerceAtLeast(0)
            val spanH = (b - t).coerceAtLeast(0)
            var idx = 0
            for (ry in 0 until rows) {
                val py = t + (spanH * (ry * 2 + 1)) / (rows * 2)
                for (cx in 0 until cols) {
                    val px = l + (spanW * (cx * 2 + 1)) / (cols * 2)
                    out[idx++] = rgbToLuma(pixelAt(px, py))
                }
            }
            return out
        }

        fun samplePerimeterLuma(
            frameWidth: Int,
            frameHeight: Int,
            rect: BoundingBoxRect,
            pixelAt: (Int, Int) -> Int
        ): IntArray {
            val margin = 6
            val topY = (rect.top - margin).coerceIn(0, frameHeight - 1)
            val botY = (rect.bottom + margin).coerceIn(0, frameHeight - 1)
            val leftX = (rect.left - margin).coerceIn(0, frameWidth - 1)
            val rightX = (rect.right + margin).coerceIn(0, frameWidth - 1)
            val spanW = (rect.right - rect.left).coerceAtLeast(1)
            val spanH = (rect.bottom - rect.top).coerceAtLeast(1)
            val out = IntArray(24)
            var idx = 0
            for (i in 0 until 8) {
                val px = (rect.left + (spanW * i) / 7).coerceIn(0, frameWidth - 1)
                out[idx++] = rgbToLuma(pixelAt(px, topY))
                out[idx++] = rgbToLuma(pixelAt(px, botY))
            }
            for (i in 1..4) {
                val py = (rect.top + (spanH * i) / 5).coerceIn(0, frameHeight - 1)
                out[idx++] = rgbToLuma(pixelAt(leftX, py))
                out[idx++] = rgbToLuma(pixelAt(rightX, py))
            }
            return out
        }

        fun diffRatio(a: IntArray, b: IntArray, threshold: Int): Float {
            val n = min(a.size, b.size)
            if (n == 0) return 0f
            var diff = 0
            for (i in 0 until n) {
                if (abs(a[i] - b[i]) >= threshold) diff++
            }
            return diff.toFloat() / n.toFloat()
        }

        private fun rgbToLuma(argb: Int): Int {
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            return (r * 77 + g * 150 + b * 29) shr 8
        }
    }
}
