package com.autoscan.app.imaging

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds the page-like quadrilateral in a camera frame.
 *
 * The main path works on a small grayscale copy and expects a bright sheet on a
 * darker background: Otsu split, largest bright region, outline to four corners.
 * When the sheet sits on a white or bright table, that split fails, so a second
 * path finds the border from its gradients instead: project edge pixels onto
 * many directions, pair two roughly perpendicular line families into a quad,
 * snap each side onto the nearby gradient ridge, then re-intersect the sides.
 * A rejected frame is saved uncropped by the caller, which is safer than a
 * wrong crop.
 */
object DocumentDetector {

    private const val MAX_ANALYSIS_WIDTH = 480
    private const val DIRECTIONS = 72
    private const val MIN_AREA_FRACTION = 0.12
    private const val MAX_AREA_FRACTION = 0.98
    private const val MIN_SIDE = 8f
    private const val MIN_CONFIDENCE = 0.45f
    private const val MIN_FILL = 0.55
    private const val SIMPLIFY_EPSILON = 2.5f
    private const val COS_50 = 0.6427876f
    private const val MIN_CONTRAST = 12

    // Edge fallback settings.
    private const val EDGE_ANGLE_STEP = 3
    private const val EDGE_ANGLE_COUNT = 61
    private const val PERPENDICULAR_STEP = 30
    private const val MAX_CANDIDATE_ANGLES = 10
    private const val EDGE_BIN = 2f
    private const val PEAK_MERGE_DISTANCE = 8f
    private const val MAX_PEAKS = 14
    private const val MIN_LINE_SEPARATION = 26f
    private const val MAX_PAIRS_PER_FAMILY = 8
    private const val MAX_EDGE_SAMPLES = 20000
    private const val MAX_EDGE_FRACTION = 0.35
    private const val MIN_EDGE_SAMPLES = 40
    private const val MIN_EDGE_GRADIENT = 4
    private const val MAX_EDGE_GRADIENT = 6
    private const val EDGE_STRENGTH_SCALE = 48.0
    private const val MIN_EDGE_CONFIDENCE = 0.5f
    private const val SIDE_SEARCH = 4
    private const val REFINE_PASSES = 2
    private const val MAX_SHORTLIST = 12
    private const val REFINE_TOP = 5
    private const val MAX_CONTAINMENT_SAMPLES = 1200
    private const val CHEAP_CONTAINMENT_SAMPLES = 200
    private const val MIN_SIDE_CONTRAST = 3
    private const val SIDE_CONTRAST_OFFSET = 4
    private const val MIN_COHERENT_SIDES = 3

    fun detect(image: GrayImage): Detection? {
        val srcW = image.width
        val srcH = image.height
        if (srcW < 8 || srcH < 8) return null
        if (image.pixels.size.toLong() < srcW.toLong() * srcH.toLong()) return null

        val analysisW: Int
        val analysisH: Int
        if (srcW > MAX_ANALYSIS_WIDTH) {
            analysisW = MAX_ANALYSIS_WIDTH
            analysisH = max(8, (srcH.toDouble() * MAX_ANALYSIS_WIDTH / srcW).roundToInt())
        } else {
            analysisW = srcW
            analysisH = srcH
        }
        val count = analysisW * analysisH
        val lum = if (analysisW == srcW && analysisH == srcH) {
            IntArray(count) { image.pixels[it].toInt() and 0xFF }
        } else {
            downscale(image, analysisW, analysisH)
        }

        var low = 255
        var high = 0
        for (value in lum) {
            if (value < low) low = value
            if (value > high) high = value
        }
        if (high - low < MIN_CONTRAST) return null

        val smooth = blur3(lum, analysisW, analysisH)
        val detected = detectBright(smooth, analysisW, analysisH, low, high)
            ?: detectByEdges(smooth, analysisW, analysisH)
            ?: return null

        val scaleX = srcW.toFloat() / analysisW
        val scaleY = srcH.toFloat() / analysisH
        return Detection(
            quad = Quad(
                scale(detected.quad.topLeft, scaleX, scaleY, srcW, srcH),
                scale(detected.quad.topRight, scaleX, scaleY, srcW, srcH),
                scale(detected.quad.bottomRight, scaleX, scaleY, srcW, srcH),
                scale(detected.quad.bottomLeft, scaleX, scaleY, srcW, srcH)
            ),
            confidence = detected.confidence
        )
    }

    /**
     * Main path: the sheet is clearly brighter than its background.
     */
    private fun detectBright(
        smooth: IntArray,
        w: Int,
        h: Int,
        low: Int,
        high: Int
    ): Detection? {
        val count = w * h
        val threshold = otsuThreshold(smooth)
        if (threshold <= low || threshold >= high) {
            // The split would put almost the whole frame in one class.
            return null
        }

        val mask = BooleanArray(count) { smooth[it] > threshold }
        val component = largestComponent(mask, w, h) ?: return null
        if (component.pixels.size.toDouble() / count < MIN_AREA_FRACTION) return null
        if (component.pixels.size.toDouble() / count > MAX_AREA_FRACTION) return null
        // A sheet that runs off three sides cannot be cropped well.
        if (component.bordersTouched >= 3) return null

        val support = supportCorners(component.pixels, w, h) ?: return null
        var corners = simplifyClosed(support, SIMPLIFY_EPSILON)
        if (corners.size != 4) {
            corners = extremeCorners(component.pixels, w, h) ?: return null
        }

        val quad = orderedQuad(corners) ?: return null
        if (!isValidShape(quad, w, h, smooth, threshold)) return null

        val score = confidence(quad, w, h, smooth, threshold)
        if (score < MIN_CONFIDENCE) return null
        return Detection(quad, score)
    }

    /**
     * Fallback path: the sheet and its background are both bright, so the page
     * border shows only as a gradient step or a thin shadow. Finds the four
     * border lines directly from the gradient map.
     */
    private fun detectByEdges(smooth: IntArray, w: Int, h: Int): Detection? {
        if (w < 24 || h < 24) return null
        val count = w * h
        val mag = gradientMagnitude(smooth, w, h)

        var maxMag = 0
        for (value in mag) if (value > maxMag) maxMag = value
        if (maxMag < MIN_EDGE_GRADIENT) return null

        val threshold = min(
            max(otsuThreshold(mag), MIN_EDGE_GRADIENT),
            MAX_EDGE_GRADIENT
        )
        val edges = IntArray(count)
        var edgeCount = 0
        for (i in 0 until count) {
            if (mag[i] >= threshold) edges[edgeCount++] = i
        }
        if (edgeCount < MIN_EDGE_SAMPLES) return null
        // A page border is a small part of the frame. When almost every pixel
        // looks like an edge, the scene is texture or noise, not a sheet.
        if (edgeCount.toDouble() / count > MAX_EDGE_FRACTION) return null

        val stride = max(1, (edgeCount + MAX_EDGE_SAMPLES - 1) / MAX_EDGE_SAMPLES)
        val peaks = projectionPeaks(edges, edgeCount, stride, w, h)
        val angles = candidateAngles(peaks)
        if (angles.isEmpty()) return null

        val shortlist = ArrayList<Detection>(MAX_SHORTLIST + 1)
        val ranks = ArrayList<Float>(MAX_SHORTLIST + 1)
        for (angleIndex in angles) {
            val angle = Math.toRadians(angleIndex * EDGE_ANGLE_STEP.toDouble())
            val ax = cos(angle).toFloat()
            val ay = sin(angle).toFloat()
            val bx = -ay
            val by = ax

            val firstPairs = peakPairs(peaks[angleIndex])
            val secondPairs = peakPairs(peaks[angleIndex + PERPENDICULAR_STEP])
            for ((firstA, firstB) in firstPairs) {
                for ((secondA, secondB) in secondPairs) {
                    val corners = listOf(
                        PointF(firstA * ax + secondA * bx, firstA * ay + secondA * by),
                        PointF(firstB * ax + secondA * bx, firstB * ay + secondA * by),
                        PointF(firstB * ax + secondB * bx, firstB * ay + secondB * by),
                        PointF(firstA * ax + secondB * bx, firstA * ay + secondB * by)
                    )
                    val quad = orderedQuad(corners) ?: continue
                    if (!isValidEdgeShape(quad, w, h)) continue

                    val cheap = edgeConfidence(
                        quad, mag, smooth, w, h,
                        edges = edges, edgeCount = edgeCount, edgeStride = stride,
                        maxContainmentSamples = CHEAP_CONTAINMENT_SAMPLES
                    )
                    if (cheap < MIN_EDGE_CONFIDENCE) continue
                    val rank = cheap + 0.25f * polygonArea(quad.points).toFloat() / count
                    insertShortlist(shortlist, ranks, Detection(quad, cheap), rank)
                }
            }
        }
        if (shortlist.isEmpty()) return null

        var best: Detection? = null
        var bestScore = 0f
        for (candidate in shortlist.take(REFINE_TOP)) {
            val refined = refineEdgeQuad(candidate.quad, mag, w, h) ?: candidate.quad
            val score = edgeConfidence(
                refined, mag, smooth, w, h,
                edges = edges, edgeCount = edgeCount, edgeStride = stride
            )
            if (score > bestScore) {
                bestScore = score
                best = Detection(refined, score)
            }
        }
        if (bestScore < MIN_EDGE_CONFIDENCE) return null
        return best
    }

    private data class ProjectionPeak(val offset: Float, val score: Float)

    private data class EdgeLine(val nx: Float, val ny: Float, val r: Float)

    private fun insertShortlist(
        shortlist: ArrayList<Detection>,
        ranks: ArrayList<Float>,
        candidate: Detection,
        rank: Float
    ) {
        if (shortlist.size >= MAX_SHORTLIST && rank <= ranks.last()) return
        var index = ranks.size
        while (index > 0 && ranks[index - 1] < rank) index--
        ranks.add(index, rank)
        shortlist.add(index, candidate)
        if (shortlist.size > MAX_SHORTLIST) {
            ranks.removeAt(ranks.lastIndex)
            shortlist.removeAt(shortlist.lastIndex)
        }
    }

    private fun gradientMagnitude(smooth: IntArray, w: Int, h: Int): IntArray {
        val mag = IntArray(smooth.size)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                val tl = smooth[i - w - 1]
                val tc = smooth[i - w]
                val tr = smooth[i - w + 1]
                val ml = smooth[i - 1]
                val mr = smooth[i + 1]
                val bl = smooth[i + w - 1]
                val bc = smooth[i + w]
                val br = smooth[i + w + 1]
                val gx = (tr + 2 * mr + br) - (tl + 2 * ml + bl)
                val gy = (bl + 2 * bc + br) - (tl + 2 * tc + tr)
                val magnitude = sqrt((gx * gx + gy * gy).toDouble()) / 4.0
                mag[i] = magnitude.roundToInt().coerceAtMost(255)
            }
        }
        return mag
    }

    /**
     * Projects edge pixels onto the normal of each angle, then keeps the
     * strongest separated peaks. A peak is a line with that orientation.
     */
    private fun projectionPeaks(
        edges: IntArray,
        edgeCount: Int,
        stride: Int,
        w: Int,
        h: Int
    ): List<List<ProjectionPeak>> {
        val result = ArrayList<List<ProjectionPeak>>(EDGE_ANGLE_COUNT)
        for (k in 0 until EDGE_ANGLE_COUNT) {
            val angle = Math.toRadians(k * EDGE_ANGLE_STEP.toDouble())
            val cosA = cos(angle)
            val sinA = sin(angle)
            val rMin = minOf(0.0, w * cosA, h * sinA, w * cosA + h * sinA)
            val rMax = maxOf(0.0, w * cosA, h * sinA, w * cosA + h * sinA)
            val binStart = (rMin - EDGE_BIN).toFloat()
            val bins = ((rMax - binStart) / EDGE_BIN).toInt() + 2
            val histogram = IntArray(bins)

            var index = 0
            while (index < edgeCount) {
                val p = edges[index]
                val x = p % w
                val y = p / w
                val r = x * cosA + y * sinA
                val bin = ((r - binStart) / EDGE_BIN).roundToInt()
                if (bin in 0 until bins) histogram[bin]++
                index += stride
            }
            result.add(findPeaks(histogram, binStart))
        }
        return result
    }

    private fun findPeaks(histogram: IntArray, binStart: Float): List<ProjectionPeak> {
        var maxValue = 0
        for (value in histogram) if (value > maxValue) maxValue = value
        if (maxValue < 6) return emptyList()

        val minValue = max(3, (maxValue * 0.1f).roundToInt())
        val raw = ArrayList<ProjectionPeak>()
        for (i in 1 until histogram.lastIndex) {
            val value = histogram[i]
            if (value < minValue) continue
            if (value < histogram[i - 1] || value < histogram[i + 1]) continue
            raw.add(ProjectionPeak(binStart + i * EDGE_BIN, value.toFloat()))
        }
        if (raw.isEmpty()) return emptyList()
        raw.sortByDescending { it.score }

        val selected = ArrayList<ProjectionPeak>(MAX_PEAKS)
        for (peak in raw) {
            if (selected.all { abs(it.offset - peak.offset) >= PEAK_MERGE_DISTANCE }) {
                selected.add(peak)
            }
            if (selected.size >= MAX_PEAKS) break
        }
        return selected
    }

    private fun candidateAngles(
        peaks: List<List<ProjectionPeak>>
    ): List<Int> {
        val scored = ArrayList<Pair<Int, Float>>()
        for (index in 0..(EDGE_ANGLE_COUNT - 1 - PERPENDICULAR_STEP)) {
            val first = peaks[index]
            val second = peaks[index + PERPENDICULAR_STEP]
            if (first.size < 2 || second.size < 2) continue
            val score = first[0].score + first[1].score +
                second[0].score + second[1].score
            scored.add(index to score)
        }
        scored.sortByDescending { it.second }
        return scored.take(MAX_CANDIDATE_ANGLES).map { it.first }
    }

    /**
     * Pair of line offsets at least [MIN_LINE_SEPARATION] apart. Wider pairs
     * first, because a page border is usually the widest strong rectangle.
     */
    private fun peakPairs(peaks: List<ProjectionPeak>): List<Pair<Float, Float>> {
        val pairs = ArrayList<Pair<Float, Float>>()
        for (i in peaks.indices) {
            for (j in i + 1 until peaks.size) {
                val a = peaks[i].offset
                val b = peaks[j].offset
                if (abs(a - b) >= MIN_LINE_SEPARATION) pairs.add(a to b)
            }
        }
        if (pairs.isEmpty()) return pairs
        pairs.sortByDescending { abs(it.first - it.second) }
        return         if (pairs.size > MAX_PAIRS_PER_FAMILY) {
            pairs.subList(0, MAX_PAIRS_PER_FAMILY)
        } else {
            pairs
        }
    }

    private fun isValidEdgeShape(quad: Quad, w: Int, h: Int): Boolean {
        val points = quad.points
        for (point in points) {
            if (point.x < 0f || point.y < 0f ||
                point.x > (w - 1).toFloat() || point.y > (h - 1).toFloat()
            ) {
                return false
            }
        }
        if (!isValidQuadShape(quad, w, h)) return false

        var borderSides = 0
        for (side in 0 until 4) {
            val a = points[side]
            val b = points[(side + 1) % 4]
            val near = (a.y < 1.5f && b.y < 1.5f) ||
                (a.y > h - 2.5f && b.y > h - 2.5f) ||
                (a.x < 1.5f && b.x < 1.5f) ||
                (a.x > w - 2.5f && b.x > w - 2.5f)
            if (near) borderSides++
        }
        return borderSides < 3
    }

    /**
     * Slides each side onto the strongest nearby gradient ridge, then rebuilds
     * the corners. Two passes are enough to settle a mild perspective skew.
     */
    private fun refineEdgeQuad(quad: Quad, mag: IntArray, w: Int, h: Int): Quad? {
        var current = quad
        repeat(REFINE_PASSES) {
            val points = current.points
            val lines = ArrayList<EdgeLine>(4)
            for (side in 0 until 4) {
                val a = points[side]
                val b = points[(side + 1) % 4]
                lines.add(fitSide(a, b, mag, w, h) ?: lineThrough(a, b) ?: return current)
            }
            val corners = ArrayList<PointF>(4)
            for (index in 0 until 4) {
                val corner = intersect(lines[(index + 3) % 4], lines[index])
                    ?: return current
                corners.add(corner)
            }
            val next = orderedQuad(corners) ?: return current
            if (!isValidEdgeShape(next, w, h)) return current
            current = next
        }
        return current
    }

    private fun fitSide(
        a: PointF,
        b: PointF,
        mag: IntArray,
        w: Int,
        h: Int
    ): EdgeLine? {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val length = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (length < MIN_SIDE) return null
        val ux = dx / length
        val uy = dy / length
        val nx = -uy
        val ny = ux

        val stations = max(12, length.roundToInt())
        var sumX = 0.0
        var sumY = 0.0
        var sumXX = 0.0
        var sumXY = 0.0
        var sumYY = 0.0
        var used = 0

        for (station in 0..stations) {
            val t = station / stations.toFloat()
            val cx = a.x + dx * t
            val cy = a.y + dy * t
            var bestValue = -1
            var bestX = cx
            var bestY = cy
            for (offset in -SIDE_SEARCH..SIDE_SEARCH) {
                val px = cx + nx * offset
                val py = cy + ny * offset
                val value = gradientAt(mag, w, h, px, py)
                if (value > bestValue) {
                    bestValue = value
                    bestX = px
                    bestY = py
                }
            }
            if (bestValue < MIN_EDGE_GRADIENT) continue
            val x = bestX.toDouble()
            val y = bestY.toDouble()
            sumX += x
            sumY += y
            sumXX += x * x
            sumXY += x * y
            sumYY += y * y
            used++
        }

        if (used < max(10, stations / 4)) return null
        val meanX = sumX / used
        val meanY = sumY / used
        val cxx = sumXX / used - meanX * meanX
        val cxy = sumXY / used - meanX * meanY
        val cyy = sumYY / used - meanY * meanY
        val theta = 0.5 * atan2(2.0 * cxy, cxx - cyy)
        val dirX = cos(theta)
        val dirY = sin(theta)
        if (abs(dirX * ux + dirY * uy) < 0.85) return null

        val lnx = (-dirY).toFloat()
        val lny = dirX.toFloat()
        return EdgeLine(lnx, lny, lnx * meanX.toFloat() + lny * meanY.toFloat())
    }

    private fun lineThrough(a: PointF, b: PointF): EdgeLine? {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val length = hypot(dx.toDouble(), dy.toDouble())
        if (length < 1e-3) return null
        val nx = (-dy / length).toFloat()
        val ny = (dx / length).toFloat()
        return EdgeLine(nx, ny, nx * a.x + ny * a.y)
    }

    private fun intersect(a: EdgeLine, b: EdgeLine): PointF? {
        val det = a.nx * b.ny - a.ny * b.nx
        if (abs(det) < 0.05f) return null
        val x = (a.r * b.ny - b.r * a.ny) / det
        val y = (a.nx * b.r - b.nx * a.r) / det
        if (!x.isFinite() || !y.isFinite()) return null
        return PointF(x, y)
    }

    private fun edgeConfidence(
        quad: Quad,
        mag: IntArray,
        smooth: IntArray,
        w: Int,
        h: Int,
        edges: IntArray? = null,
        edgeCount: Int = 0,
        edgeStride: Int = 1,
        maxContainmentSamples: Int = MAX_CONTAINMENT_SAMPLES
    ): Float {
        val squareness = squarenessScore(quad)
        val areaFraction = polygonArea(quad.points) / (w.toDouble() * h)
        val areaScore = ((areaFraction - MIN_AREA_FRACTION) / 0.25).coerceIn(0.0, 1.0)

        var support = 0.0
        var covered = 0
        var samples = 0
        val points = quad.points
        for (side in 0 until 4) {
            val a = points[side]
            val b = points[(side + 1) % 4]
            for (step in 1..15) {
                val t = step / 16f
                val x = a.x + (b.x - a.x) * t
                val y = a.y + (b.y - a.y) * t
                val magnitude = gradientAt(mag, w, h, x, y)
                support += (magnitude / EDGE_STRENGTH_SCALE).coerceIn(0.0, 1.0)
                if (magnitude >= MIN_EDGE_GRADIENT) covered++
                samples++
            }
        }
        if (samples == 0) return 0f
        val meanSupport = support / samples
        val coverage = covered.toDouble() / samples

        val containment = if (edges == null) {
            0.5
        } else {
            containmentFraction(
                quad, edges, edgeCount, edgeStride, w, h, maxContainmentSamples
            )
        }
        val contrast = contrastStats(quad, smooth, w, h)
        if (contrast.coherentSides < MIN_COHERENT_SIDES) return 0f

        val total = (
            0.15 * squareness +
                0.15 * areaScore +
                0.15 * meanSupport +
                0.10 * coverage +
                0.35 * containment +
                0.10 * contrast.score
            ).toFloat().coerceIn(0f, 1f)
        return total
    }

    private fun containmentFraction(
        quad: Quad,
        edges: IntArray,
        edgeCount: Int,
        edgeStride: Int,
        w: Int,
        h: Int,
        maxSamples: Int
    ): Double {
        val step = max(edgeStride, edgeCount / maxSamples)
        val polygon = quad.points
        var inside = 0
        var total = 0
        var index = 0
        while (index < edgeCount) {
            val p = edges[index]
            val x = (p % w).toFloat()
            val y = (p / w).toFloat()
            if (pointInside(polygon, x, y)) inside++
            total++
            index += max(1, step)
        }
        return if (total == 0) 0.0 else inside.toDouble() / total
    }

    private class ContrastStats(val score: Double, val coherentSides: Int)

    /**
     * Page borders separate two slightly different bright regions. Text lines
     * and clutter change sign along a side, so a coherent inside/outside sign
     * supports a real border. A quad with fewer than three coherent sides is
     * not accepted at all.
     */
    private fun contrastStats(
        quad: Quad,
        smooth: IntArray,
        w: Int,
        h: Int
    ): ContrastStats {
        val points = quad.points
        var scoreSum = 0.0
        var coherentSides = 0
        for (side in 0 until 4) {
            val a = points[side]
            val b = points[(side + 1) % 4]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val length = hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (length < 1e-3f) continue
            val nx = -dy / length
            val ny = dx / length
            var deltaSum = 0.0
            var absSum = 0.0
            var visible = 0
            var samples = 0
            for (step in 2..13) {
                val t = step / 15f
                val cx = a.x + dx * t
                val cy = a.y + dy * t
                val inside = sampleBilinear(
                    smooth, w, h,
                    cx + nx * SIDE_CONTRAST_OFFSET,
                    cy + ny * SIDE_CONTRAST_OFFSET
                )
                val outside = sampleBilinear(
                    smooth, w, h,
                    cx - nx * SIDE_CONTRAST_OFFSET,
                    cy - ny * SIDE_CONTRAST_OFFSET
                )
                val delta = (inside - outside).toDouble()
                deltaSum += delta
                absSum += abs(delta)
                if (abs(delta) >= MIN_SIDE_CONTRAST) visible++
                samples++
            }
            if (samples == 0) continue
            val coherence = if (absSum < 1.0) 0.0 else (abs(deltaSum) / absSum).coerceIn(0.0, 1.0)
            val visibility = visible.toDouble() / samples
            if (coherence >= 0.55 && visibility >= 0.5) coherentSides++
            scoreSum += 0.7 * coherence + 0.3 * visibility
        }
        return ContrastStats(scoreSum / 4.0, coherentSides)
    }

    private fun pointInside(polygon: List<PointF>, x: Float, y: Float): Boolean {
        var inside = false
        var j = polygon.lastIndex
        for (i in polygon.indices) {
            val xi = polygon[i].x
            val yi = polygon[i].y
            val xj = polygon[j].x
            val yj = polygon[j].y
            val crosses = (yi > y) != (yj > y)
            if (crosses && x < (xj - xi) * (y - yi) / (yj - yi) + xi) {
                inside = !inside
            }
            j = i
        }
        return inside
    }

    private fun sampleBilinear(
        image: IntArray,
        w: Int,
        h: Int,
        x: Float,
        y: Float
    ): Int {
        val clampedX = x.coerceIn(0f, (w - 1).toFloat())
        val clampedY = y.coerceIn(0f, (h - 1).toFloat())
        val x0 = clampedX.toInt().coerceIn(0, w - 1)
        val y0 = clampedY.toInt().coerceIn(0, h - 1)
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val fx = clampedX - x0
        val fy = clampedY - y0
        val top = image[y0 * w + x0] + (image[y0 * w + x1] - image[y0 * w + x0]) * fx
        val bottom = image[y1 * w + x0] + (image[y1 * w + x1] - image[y1 * w + x0]) * fx
        return (top + (bottom - top) * fy).roundToInt()
    }

    private fun gradientAt(mag: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val px = x.roundToInt().coerceIn(0, w - 1)
        val py = y.roundToInt().coerceIn(0, h - 1)
        return mag[py * w + px]
    }

    private fun scale(p: PointF, sx: Float, sy: Float, w: Int, h: Int): PointF =
        PointF(
            (p.x * sx).coerceIn(0f, (w - 1).toFloat()),
            (p.y * sy).coerceIn(0f, (h - 1).toFloat())
        )

    private fun downscale(image: GrayImage, outW: Int, outH: Int): IntArray {
        val srcW = image.width
        val srcH = image.height
        val out = IntArray(outW * outH)
        for (y in 0 until outH) {
            val y0 = y * srcH / outH
            val y1 = max(y0 + 1, (y + 1) * srcH / outH)
            for (x in 0 until outW) {
                val x0 = x * srcW / outW
                val x1 = max(x0 + 1, (x + 1) * srcW / outW)
                var sum = 0
                var n = 0
                for (yy in y0 until y1) {
                    val row = yy * srcW
                    for (xx in x0 until x1) {
                        sum += image.pixels[row + xx].toInt() and 0xFF
                        n++
                    }
                }
                out[y * outW + x] = sum / n
            }
        }
        return out
    }

    private fun blur3(src: IntArray, w: Int, h: Int): IntArray {
        val out = IntArray(src.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0
                var n = 0
                val y0 = max(0, y - 1)
                val y1 = min(h - 1, y + 1)
                val x0 = max(0, x - 1)
                val x1 = min(w - 1, x + 1)
                for (yy in y0..y1) {
                    val row = yy * w
                    for (xx in x0..x1) {
                        sum += src[row + xx]
                        n++
                    }
                }
                out[y * w + x] = sum / n
            }
        }
        return out
    }

    private fun otsuThreshold(values: IntArray): Int {
        val histogram = IntArray(256)
        for (value in values) histogram[value]++
        val total = values.size.toDouble()
        var sumAll = 0.0
        for (i in 0..255) sumAll += i * histogram[i]

        var sumBackground = 0.0
        var weightBackground = 0
        var bestVariance = -1.0
        var bestThreshold = 127
        for (t in 0..255) {
            weightBackground += histogram[t]
            if (weightBackground == 0) continue
            val weightForeground = values.size - weightBackground
            if (weightForeground == 0) break
            sumBackground += t * histogram[t]
            val meanBackground = sumBackground / weightBackground
            val meanForeground = (sumAll - sumBackground) / weightForeground
            val between = weightBackground.toDouble() * weightForeground *
                (meanBackground - meanForeground) * (meanBackground - meanForeground)
            if (between > bestVariance) {
                bestVariance = between
                bestThreshold = t
            }
        }
        return bestThreshold
    }

    private class Component(
        val pixels: IntArray,
        val bordersTouched: Int
    )

    private fun largestComponent(mask: BooleanArray, w: Int, h: Int): Component? {
        val visited = BooleanArray(mask.size)
        val stack = IntArray(mask.size)
        val scratch = IntArray(mask.size)
        var bestCount = 0
        var bestPixels: IntArray? = null
        var bestBorders = 0

        for (start in mask.indices) {
            if (!mask[start] || visited[start]) continue
            var top = 0
            stack[top++] = start
            visited[start] = true
            var compCount = 0
            var left = false
            var right = false
            var upper = false
            var lower = false

            while (top > 0) {
                val p = stack[--top]
                scratch[compCount++] = p
                val x = p % w
                val y = p / w
                if (x == 0) left = true
                if (x == w - 1) right = true
                if (y == 0) upper = true
                if (y == h - 1) lower = true

                val y0 = max(0, y - 1)
                val y1 = min(h - 1, y + 1)
                val x0 = max(0, x - 1)
                val x1 = min(w - 1, x + 1)
                for (yy in y0..y1) {
                    val row = yy * w
                    for (xx in x0..x1) {
                        val q = row + xx
                        if (mask[q] && !visited[q]) {
                            visited[q] = true
                            stack[top++] = q
                        }
                    }
                }
            }

            if (compCount > bestCount) {
                bestCount = compCount
                bestPixels = scratch.copyOf(compCount)
                bestBorders = (if (left) 1 else 0) + (if (right) 1 else 0) +
                    (if (upper) 1 else 0) + (if (lower) 1 else 0)
            }
        }
        val pixels = bestPixels ?: return null
        return Component(pixels, bestBorders)
    }

    /**
     * Extreme points of the region for directions around the full circle. For a
     * convex sheet these points are exactly its four corners, in outline order.
     */
    private fun supportCorners(pixels: IntArray, w: Int, h: Int): List<PointF>? {
        if (pixels.isEmpty()) return null
        val result = ArrayList<PointF>(DIRECTIONS)
        var previous = -1
        for (k in 0 until DIRECTIONS) {
            val angle = 2.0 * Math.PI * k / DIRECTIONS + 0.031
            val dx = cos(angle)
            val dy = sin(angle)
            var bestValue = -Double.MAX_VALUE
            var bestPixel = -1
            for (p in pixels) {
                val value = (p % w) * dx + (p / w) * dy
                if (value > bestValue) {
                    bestValue = value
                    bestPixel = p
                }
            }
            if (bestPixel != previous) {
                result.add(PointF((bestPixel % w).toFloat(), (bestPixel / w).toFloat()))
                previous = bestPixel
            }
        }
        if (result.size > 1 && result.first() == result.last()) {
            result.removeAt(result.size - 1)
        }
        return if (result.size >= 3) result else null
    }

    private fun simplifyClosed(points: List<PointF>, epsilon: Float): List<PointF> {
        if (points.size <= 4) return points
        var farIndex = 0
        var farDistance = -1.0
        for (i in points.indices) {
            val dx = points[i].x - points[0].x
            val dy = points[i].y - points[0].y
            val d = dx.toDouble() * dx + dy.toDouble() * dy
            if (d > farDistance) {
                farDistance = d
                farIndex = i
            }
        }
        if (farIndex <= 0) return points

        val firstHalf = simplifyOpen(points.subList(0, farIndex + 1), epsilon)
        val secondHalf = simplifyOpen(
            points.subList(farIndex, points.size) + points[0],
            epsilon
        )
        val merged = ArrayList<PointF>(firstHalf.size + secondHalf.size - 2)
        merged.addAll(firstHalf.dropLast(1))
        merged.addAll(secondHalf.dropLast(1))
        return if (merged.size >= 3) merged else points
    }

    private fun simplifyOpen(chain: List<PointF>, epsilon: Float): List<PointF> {
        if (chain.size < 3) return chain
        val first = chain.first()
        val last = chain.last()
        var maxDistance = 0f
        var index = -1
        for (i in 1 until chain.lastIndex) {
            val d = perpendicularDistance(chain[i], first, last)
            if (d > maxDistance) {
                maxDistance = d
                index = i
            }
        }
        if (index < 0 || maxDistance <= epsilon) return listOf(first, last)
        val left = simplifyOpen(chain.subList(0, index + 1), epsilon)
        val right = simplifyOpen(chain.subList(index, chain.size), epsilon)
        return left.dropLast(1) + right
    }

    private fun perpendicularDistance(p: PointF, a: PointF, b: PointF): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val length = hypot(dx, dy)
        if (length < 0.0001f) return distance(p, a)
        return abs((p.x - a.x) * dy - (p.y - a.y) * dx) / length
    }

    private fun extremeCorners(pixels: IntArray, w: Int, h: Int): List<PointF>? {
        var minSum = Int.MAX_VALUE
        var maxSum = Int.MIN_VALUE
        var minDiff = Int.MAX_VALUE
        var maxDiff = Int.MIN_VALUE
        var pMinSum = -1
        var pMaxSum = -1
        var pMinDiff = -1
        var pMaxDiff = -1

        for (p in pixels) {
            val x = p % w
            val y = p / w
            val sum = x + y
            val diff = x - y
            if (sum < minSum) {
                minSum = sum
                pMinSum = p
            }
            if (sum > maxSum) {
                maxSum = sum
                pMaxSum = p
            }
            if (diff < minDiff) {
                minDiff = diff
                pMinDiff = p
            }
            if (diff > maxDiff) {
                maxDiff = diff
                pMaxDiff = p
            }
        }

        val corners = intArrayOf(pMinSum, pMaxDiff, pMaxSum, pMinDiff)
            .distinct()
            .map { PointF((it % w).toFloat(), (it / w).toFloat()) }
        return if (corners.size == 4) corners else null
    }

    private fun isValidShape(
        quad: Quad,
        w: Int,
        h: Int,
        smooth: IntArray,
        threshold: Int
    ): Boolean {
        if (!isValidQuadShape(quad, w, h)) return false
        return brightFraction(quad, smooth, w, h, threshold) >= MIN_FILL
    }

    private fun isValidQuadShape(quad: Quad, w: Int, h: Int): Boolean {
        val points = quad.points
        val areaFraction = polygonArea(points) / (w.toDouble() * h)
        if (areaFraction < MIN_AREA_FRACTION || areaFraction > MAX_AREA_FRACTION) return false

        val top = distance(quad.topLeft, quad.topRight)
        val right = distance(quad.topRight, quad.bottomRight)
        val bottom = distance(quad.bottomLeft, quad.bottomRight)
        val left = distance(quad.topLeft, quad.bottomLeft)
        if (min(min(top, bottom), min(left, right)) < MIN_SIDE) return false

        val width = (top + bottom) / 2f
        val height = (left + right) / 2f
        if (height < 0.001f) return false
        val aspect = width / height
        if (aspect < 0.25f || aspect > 4.0f) return false

        if (angleAt(quad.bottomLeft, quad.topLeft, quad.topRight) !in 50.0..130.0) return false
        if (angleAt(quad.topLeft, quad.topRight, quad.bottomRight) !in 50.0..130.0) return false
        if (angleAt(quad.topRight, quad.bottomRight, quad.bottomLeft) !in 50.0..130.0) return false
        if (angleAt(quad.bottomRight, quad.bottomLeft, quad.topLeft) !in 50.0..130.0) return false
        return true
    }

    private fun angleAt(previous: PointF, corner: PointF, next: PointF): Double {
        val ax = previous.x - corner.x
        val ay = previous.y - corner.y
        val bx = next.x - corner.x
        val by = next.y - corner.y
        val la = hypot(ax, ay)
        val lb = hypot(bx, by)
        if (la < 0.001f || lb < 0.001f) return 0.0
        val cosine = ((ax * bx + ay * by) / (la * lb)).toDouble().coerceIn(-1.0, 1.0)
        return Math.toDegrees(acos(cosine))
    }

    private fun brightFraction(
        quad: Quad,
        smooth: IntArray,
        w: Int,
        h: Int,
        threshold: Int
    ): Double {
        var bright = 0
        var total = 0
        for (yi in 1..6) {
            val v = yi / 7f
            for (xi in 1..6) {
                val u = xi / 7f
                val topX = quad.topLeft.x + (quad.topRight.x - quad.topLeft.x) * u
                val topY = quad.topLeft.y + (quad.topRight.y - quad.topLeft.y) * u
                val bottomX = quad.bottomLeft.x + (quad.bottomRight.x - quad.bottomLeft.x) * u
                val bottomY = quad.bottomLeft.y + (quad.bottomRight.y - quad.bottomLeft.y) * u
                val px = (topX + (bottomX - topX) * v).roundToInt().coerceIn(0, w - 1)
                val py = (topY + (bottomY - topY) * v).roundToInt().coerceIn(0, h - 1)
                if (smooth[py * w + px] > threshold) bright++
                total++
            }
        }
        return if (total == 0) 0.0 else bright.toDouble() / total
    }

    private fun squarenessScore(quad: Quad): Double {
        val angles = listOf(
            angleAt(quad.bottomLeft, quad.topLeft, quad.topRight),
            angleAt(quad.topLeft, quad.topRight, quad.bottomRight),
            angleAt(quad.topRight, quad.bottomRight, quad.bottomLeft),
            angleAt(quad.bottomRight, quad.bottomLeft, quad.topLeft)
        )
        var squareness = 0.0
        for (angle in angles) {
            val cosine = abs(cos(Math.toRadians(angle))).toFloat()
            squareness += ((COS_50 - cosine) / COS_50).coerceIn(0f, 1f)
        }
        return squareness / angles.size
    }

    private fun confidence(
        quad: Quad,
        w: Int,
        h: Int,
        smooth: IntArray,
        threshold: Int
    ): Float {
        val squareness = squarenessScore(quad)
        val areaFraction = polygonArea(quad.points) / (w.toDouble() * h)
        val areaScore = ((areaFraction - MIN_AREA_FRACTION) / 0.18).coerceIn(0.0, 1.0)
        val fill = brightFraction(quad, smooth, w, h, threshold)
        val edge = edgeScore(quad, smooth, w, h)

        return (0.5 * squareness + 0.2 * areaScore + 0.2 * fill + 0.1 * edge)
            .toFloat()
            .coerceIn(0f, 1f)
    }

    private fun edgeScore(quad: Quad, smooth: IntArray, w: Int, h: Int): Double {
        var sum = 0.0
        var samples = 0
        val points = quad.points
        for (side in 0 until 4) {
            val a = points[side]
            val b = points[(side + 1) % 4]
            for (step in 1..8) {
                val t = step / 9f
                val x = (a.x + (b.x - a.x) * t).roundToInt()
                val y = (a.y + (b.y - a.y) * t).roundToInt()
                if (x < 1 || y < 1 || x > w - 2 || y > h - 2) continue
                val gx = smooth[y * w + x + 1] - smooth[y * w + x - 1]
                val gy = smooth[(y + 1) * w + x] - smooth[(y - 1) * w + x]
                val magnitude = sqrt((gx * gx + gy * gy).toDouble())
                sum += (magnitude / 180.0).coerceIn(0.0, 1.0)
                samples++
            }
        }
        return if (samples == 0) 0.0 else sum / samples
    }

    private val Quad.points: List<PointF>
        get() = listOf(topLeft, topRight, bottomRight, bottomLeft)
}
