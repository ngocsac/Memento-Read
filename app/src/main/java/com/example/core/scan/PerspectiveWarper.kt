package com.example.core.scan

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Bộ làm phẳng phối cảnh, khử bóng gáy sách và tăng nét chữ thuần Kotlin (zero dependency).
 * Bổ sung tùy chỉnh thủ công độ sáng (brightness) và tương phản (contrast) mặc định trung tính (0, 1.0f).
 */
object PerspectiveWarper {

    const val DEFAULT_MAX_OUTPUT_SIDE = 2000
    const val A4_RATIO = 1.4142135f
    const val MIN_PAPER_BG = 28

    private val workerCount: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
    private val threadCounter = AtomicInteger(1)
    private val scanExecutor by lazy {
        Executors.newFixedThreadPool(workerCount) { runnable ->
            Thread(runnable, "MementoScanWorker-${threadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
    }

    private fun parallelForRange(
        start: Int,
        endExclusive: Int,
        minTotalItems: Int = 256,
        block: (rangeStart: Int, rangeEnd: Int) -> Unit
    ) {
        val total = endExclusive - start
        if (total <= 0) return
        if (total < minTotalItems || workerCount <= 1) {
            block(start, endExclusive)
            return
        }
        val bands = min(workerCount, max(1, total / 64))
        if (bands <= 1) {
            block(start, endExclusive)
            return
        }
        val latch = CountDownLatch(bands - 1)
        val firstError = AtomicReference<Throwable?>(null)
        val chunk = (total + bands - 1) / bands

        for (b in 0 until bands - 1) {
            val s = start + b * chunk
            val e = min(endExclusive, s + chunk)
            if (s >= e) {
                latch.countDown()
                continue
            }
            scanExecutor.execute {
                try {
                    if (firstError.get() == null) {
                        block(s, e)
                    }
                } catch (t: Throwable) {
                    firstError.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
        }

        val lastStart = start + (bands - 1) * chunk
        if (lastStart < endExclusive) {
            try {
                block(lastStart, endExclusive)
            } catch (t: Throwable) {
                firstError.compareAndSet(null, t)
            }
        }
        latch.await()
        firstError.get()?.let { throw it }
    }

    class PixelImage(
        val width: Int,
        val height: Int,
        val pixels: IntArray
    )

    fun computeOutputSize(
        srcWidth: Int,
        srcHeight: Int,
        quad: Quad,
        normalizeA4: Boolean = false,
        maxOutputSide: Int = DEFAULT_MAX_OUTPUT_SIDE
    ): Pair<Int, Int> {
        val q = quad.orderedAndClamped()
        val sw = srcWidth.toFloat()
        val sh = srcHeight.toFloat()

        val topW = hypot((q.topRight.x - q.topLeft.x) * sw, (q.topRight.y - q.topLeft.y) * sh)
        val botW = hypot((q.bottomRight.x - q.bottomLeft.x) * sw, (q.bottomRight.y - q.bottomLeft.y) * sh)
        val leftH = hypot((q.bottomLeft.x - q.topLeft.x) * sw, (q.bottomLeft.y - q.topLeft.y) * sh)
        val rightH = hypot((q.bottomRight.x - q.topRight.x) * sw, (q.bottomRight.y - q.topRight.y) * sh)

        val avgW = max(topW, botW).coerceAtLeast(100f)
        val avgH = max(leftH, rightH).coerceAtLeast(100f)

        val targetAspectW: Float
        val targetAspectH: Float
        if (normalizeA4) {
            if (avgW > avgH) {
                targetAspectW = maxOutputSide.toFloat()
                targetAspectH = maxOutputSide.toFloat() / A4_RATIO
            } else {
                targetAspectH = maxOutputSide.toFloat()
                targetAspectW = maxOutputSide.toFloat() / A4_RATIO
            }
        } else {
            val scale = min(1f, maxOutputSide.toFloat() / max(avgW, avgH))
            targetAspectW = avgW * scale
            targetAspectH = avgH * scale
        }

        val dstW = targetAspectW.roundToInt().coerceAtLeast(160)
        val dstH = targetAspectH.roundToInt().coerceAtLeast(160)
        return dstW to dstH
    }

    fun solveHomography(
        dstW: Int,
        dstH: Int,
        srcQuad: Quad,
        srcWidth: Int,
        srcHeight: Int
    ): DoubleArray? {
        val q = srcQuad.orderedAndClamped()
        val dw = (dstW - 1).coerceAtLeast(1).toDouble()
        val dh = (dstH - 1).coerceAtLeast(1).toDouble()
        val sw = (srcWidth - 1).coerceAtLeast(1).toDouble()
        val sh = (srcHeight - 1).coerceAtLeast(1).toDouble()

        val u = doubleArrayOf(0.0, dw, dw, 0.0)
        val v = doubleArrayOf(0.0, 0.0, dh, dh)
        val x = doubleArrayOf(q.topLeft.x * sw, q.topRight.x * sw, q.bottomRight.x * sw, q.bottomLeft.x * sw)
        val y = doubleArrayOf(q.topLeft.y * sh, q.topRight.y * sh, q.bottomRight.y * sh, q.bottomLeft.y * sh)

        val a = Array(8) { DoubleArray(9) }
        for (i in 0..3) {
            val ui = u[i]; val vi = v[i]
            val xi = x[i]; val yi = y[i]
            val r1 = a[i * 2]
            r1[0] = ui; r1[1] = vi; r1[2] = 1.0
            r1[6] = -ui * xi; r1[7] = -vi * xi; r1[8] = xi

            val r2 = a[i * 2 + 1]
            r2[3] = ui; r2[4] = vi; r2[5] = 1.0
            r2[6] = -ui * yi; r2[7] = -vi * yi; r2[8] = yi
        }

        for (col in 0 until 8) {
            var pivotRow = col
            var maxAbs = abs(a[col][col])
            for (r in col + 1 until 8) {
                val cand = abs(a[r][col])
                if (cand > maxAbs) {
                    maxAbs = cand
                    pivotRow = r
                }
            }
            if (maxAbs < 1e-10) return null
            if (pivotRow != col) {
                val tmp = a[col]; a[col] = a[pivotRow]; a[pivotRow] = tmp
            }

            val pivot = a[col][col]
            for (c in col until 9) a[col][c] /= pivot

            for (r in 0 until 8) {
                if (r == col) continue
                val factor = a[r][col]
                if (factor == 0.0) continue
                for (c in col until 9) {
                    a[r][c] -= factor * a[col][c]
                }
            }
        }

        return doubleArrayOf(
            a[0][8], a[1][8], a[2][8],
            a[3][8], a[4][8], a[5][8],
            a[6][8], a[7][8], 1.0
        )
    }

    fun warpQuad(
        src: PixelImage,
        quad: Quad,
        normalizeA4: Boolean = false,
        maxOutputSide: Int = DEFAULT_MAX_OUTPUT_SIDE
    ): PixelImage {
        val (dstW, dstH) = computeOutputSize(src.width, src.height, quad, normalizeA4, maxOutputSide)
        val h = solveHomography(dstW, dstH, quad, src.width, src.height)
            ?: return PixelImage(src.width, src.height, src.pixels.copyOf())

        val h0 = h[0]; val h1 = h[1]; val h2 = h[2]
        val h3 = h[3]; val h4 = h[4]; val h5 = h[5]
        val h6 = h[6]; val h7 = h[7]; val h8 = h[8]

        val sw = src.width
        val sh = src.height
        val maxX = sw - 1
        val maxY = sh - 1
        val srcPx = src.pixels
        val dstPx = IntArray(dstW * dstH)

        parallelForRange(0, dstH) { yStart, yEnd ->
            for (y in yStart until yEnd) {
                var numX = h1 * y + h2
                var numY = h4 * y + h5
                var den = h7 * y + h8
                val rowOff = y * dstW

                for (x in 0 until dstW) {
                    val invD = if (abs(den) > 1e-9) 1.0 / den else 1.0
                    val sxF = numX * invD
                    val syF = numY * invD

                    val sxFix = (sxF * 256.0).toInt().coerceIn(0, maxX shl 8)
                    val syFix = (syF * 256.0).toInt().coerceIn(0, maxY shl 8)

                    val x0 = sxFix shr 8
                    val y0 = syFix shr 8
                    val x1 = if (x0 < maxX) x0 + 1 else x0
                    val y1 = if (y0 < maxY) y0 + 1 else y0

                    val fx = sxFix and 0xFF
                    val fy = syFix and 0xFF
                    val ix = 256 - fx
                    val iy = 256 - fy

                    val w00 = (ix * iy) shr 8
                    val w10 = (fx * iy) shr 8
                    val w01 = (ix * fy) shr 8
                    val w11 = (fx * fy) shr 8

                    val r0Off = y0 * sw
                    val r1Off = y1 * sw
                    val c00 = srcPx[r0Off + x0]
                    val c10 = srcPx[r0Off + x1]
                    val c01 = srcPx[r1Off + x0]
                    val c11 = srcPx[r1Off + x1]

                    val r = (((c00 shr 16) and 0xFF) * w00 +
                        ((c10 shr 16) and 0xFF) * w10 +
                        ((c01 shr 16) and 0xFF) * w01 +
                        ((c11 shr 16) and 0xFF) * w11) shr 8
                    val g = (((c00 shr 8) and 0xFF) * w00 +
                        ((c10 shr 8) and 0xFF) * w10 +
                        ((c01 shr 8) and 0xFF) * w01 +
                        ((c11 shr 8) and 0xFF) * w11) shr 8
                    val b = ((c00 and 0xFF) * w00 +
                        (c10 and 0xFF) * w10 +
                        (c01 and 0xFF) * w01 +
                        (c11 and 0xFF) * w11) shr 8

                    dstPx[rowOff + x] = (0xFF shl 24) or
                        (r.coerceIn(0, 255) shl 16) or
                        (g.coerceIn(0, 255) shl 8) or
                        b.coerceIn(0, 255)

                    numX += h0
                    numY += h3
                    den += h6
                }
            }
        }
        return PixelImage(dstW, dstH, dstPx)
    }

    fun applyFilter(
        image: PixelImage,
        filter: ScanFilter,
        removeShadow: Boolean = true,
        brightness: Int = 0,
        contrast: Float = 1f
    ): PixelImage {
        val base = when {
            filter == ScanFilter.ORIGINAL -> PixelImage(image.width, image.height, image.pixels.copyOf())
            else -> applyBaseFilter(image, filter, removeShadow)
        }
        return if (brightness == 0 && abs(contrast - 1f) < 0.01f) {
            base
        } else {
            applyBrightnessContrast(base, brightness, contrast)
        }
    }

    private fun applyBrightnessContrast(image: PixelImage, brightness: Int, contrast: Float): PixelImage {
        val b = brightness.coerceIn(-100, 100)
        val c = contrast.coerceIn(0.5f, 1.8f)
        val lut = IntArray(256) { v ->
            (((v - 128) * c + 128f) + b).roundToInt().coerceIn(0, 255)
        }
        val px = image.pixels
        parallelForRange(0, image.height) { yStart, yEnd ->
            val s = yStart * image.width
            val e = yEnd * image.width
            for (i in s until e) {
                val col = px[i]
                val r = lut[(col shr 16) and 0xFF]
                val g = lut[(col shr 8) and 0xFF]
                val bl = lut[col and 0xFF]
                px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
            }
        }
        return image
    }

    private fun applyBaseFilter(
        image: PixelImage,
        filter: ScanFilter,
        removeShadow: Boolean
    ): PixelImage {
        val w = image.width
        val h = image.height
        val src = image.pixels
        val n = w * h

        val lum = IntArray(n)
        parallelForRange(0, h) { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val rowOff = y * w
                for (x in 0 until w) {
                    val i = rowOff + x
                    val c = src[i]
                    lum[i] = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                }
            }
        }

        if (!removeShadow) {
            val sharp = applyUnsharpMaskQ8(lum, w, h, filter.unsharpGainQ8 / 2)
            val out = IntArray(n)
            for (i in 0 until n) {
                val c = src[i]
                when (filter) {
                    ScanFilter.GRAYSCALE, ScanFilter.SHARP_DOC -> {
                        val v = sharp[i].coerceIn(0, 255)
                        out[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                    }
                    ScanFilter.BLACK_WHITE -> {
                        val bw = if (sharp[i] >= 140) 255 else 0
                        out[i] = (0xFF shl 24) or (bw shl 16) or (bw shl 8) or bw
                    }
                    else -> {
                        val origY = max(lum[i], 1)
                        val scale = (sharp[i] * 256) / origY
                        val r = ((((c shr 16) and 0xFF) * scale) shr 8).coerceIn(0, 255)
                        val g = ((((c shr 8) and 0xFF) * scale) shr 8).coerceIn(0, 255)
                        val b = (((c and 0xFF) * scale) shr 8).coerceIn(0, 255)
                        out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
            return PixelImage(w, h, out)
        }

        val bg = estimateSeparablePaperBackground(lum, w, h)
        val normLum = IntArray(n)
        parallelForRange(0, h) { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val rowOff = y * w
                for (x in 0 until w) {
                    val i = rowOff + x
                    val denom = max(bg[i], SAFE_ILLUM_FLOOR)
                    normLum[i] = ((lum[i] * 255) / denom).coerceIn(0, 255)
                }
            }
        }

        val sharp = applyUnsharpMaskQ8(normLum, w, h, filter.unsharpGainQ8)
        val winR = (min(w, h) / 28).coerceIn(6, 26)
        val localMean = computeSeparableBoxMean(normLum, w, h, winR)
        val localMad = computeSeparableBoxMad(normLum, localMean, w, h, winR)
        val out = IntArray(n)

        parallelForRange(0, h) { yStart, yEnd ->
            val startIdx = yStart * w
            val endIdx = yEnd * w
            when (filter) {
                ScanFilter.ORIGINAL -> Unit

                ScanFilter.AUTO_CLEAN -> {
                    for (i in startIdx until endIdx) {
                        val v = sharp[i]
                        val absInk = ((232f - v) / (232f - 76f)).coerceIn(0f, 1f)
                        val adaptiveInk = computeGlareSafeInk(v, localMean[i], localMad[i])
                        val ink = max(absInk, adaptiveInk * 1.02f).coerceIn(0f, 1f)
                        val targetY = if (ink <= 0.04f) {
                            255
                        } else {
                            ((1f - smoothStep(ink)) * 255f).roundToInt().coerceIn(0, 255)
                        }

                        val c = src[i]
                        val rO = (c shr 16) and 0xFF
                        val gO = (c shr 8) and 0xFF
                        val bO = c and 0xFF
                        val sat = max(rO, max(gO, bO)) - min(rO, min(gO, bO))
                        if (sat > 34 && targetY < 246) {
                            val origY = max(lum[i], 1)
                            val scale = ((targetY * 256) / origY).coerceIn(128, 512)
                            val r = ((rO * scale) shr 8).coerceIn(0, 255)
                            val g = ((gO * scale) shr 8).coerceIn(0, 255)
                            val b = ((bO * scale) shr 8).coerceIn(0, 255)
                            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        } else {
                            out[i] = (0xFF shl 24) or (targetY shl 16) or (targetY shl 8) or targetY
                        }
                    }
                }

                ScanFilter.ENHANCED -> {
                    for (i in startIdx until endIdx) {
                        val v = sharp[i]
                        val absInk = ((230f - v) / (230f - 72f)).coerceIn(0f, 1f)
                        val adaptiveInk = computeGlareSafeInk(v, localMean[i], localMad[i])
                        val ink = max(absInk, adaptiveInk * 1.04f).coerceIn(0f, 1f)
                        val targetY = if (ink <= 0.045f) {
                            255
                        } else {
                            ((1f - smoothStep(ink)) * 255f).roundToInt().coerceIn(0, 255)
                        }

                        val c = src[i]
                        val bgVal = max(bg[i], SAFE_ILLUM_FLOOR)
                        val gainRgb = (248f / bgVal.toFloat()).coerceIn(0.88f, 1.92f)
                        val r = (((c shr 16) and 0xFF) * gainRgb).roundToInt().coerceIn(0, 255)
                        val g = (((c shr 8) and 0xFF) * gainRgb).roundToInt().coerceIn(0, 255)
                        val b = ((c and 0xFF) * gainRgb).roundToInt().coerceIn(0, 255)
                        val sat = max(r, max(g, b)) - min(r, min(g, b))
                        if (sat > 26 && targetY < 248) {
                            val blendLum = ((targetY - ((r * 77 + g * 150 + b * 29) shr 8)) * 0.42f).toInt()
                            val rF = (r + blendLum).coerceIn(0, 255)
                            val gF = (g + blendLum).coerceIn(0, 255)
                            val bF = (b + blendLum).coerceIn(0, 255)
                            out[i] = (0xFF shl 24) or (rF shl 16) or (gF shl 8) or bF
                        } else {
                            out[i] = (0xFF shl 24) or (targetY shl 16) or (targetY shl 8) or targetY
                        }
                    }
                }

                ScanFilter.SHARP_DOC -> {
                    for (i in startIdx until endIdx) {
                        val v = sharp[i]
                        val absInk = ((226f - v) / (226f - 86f)).coerceIn(0f, 1f)
                        val adaptiveInk = computeGlareSafeInk(v, localMean[i], localMad[i])
                        val combinedInk = max(absInk, adaptiveInk * 1.08f).coerceIn(0f, 1f)
                        val q = when {
                            combinedInk <= 0.055f -> 255
                            combinedInk >= 0.88f -> 0
                            else -> {
                                val t = (combinedInk - 0.055f) / (0.88f - 0.055f)
                                val curved = smoothStep(t)
                                ((1f - curved) * 255f).roundToInt().coerceIn(0, 255)
                            }
                        }
                        out[i] = (0xFF shl 24) or (q shl 16) or (q shl 8) or q
                    }
                }

                ScanFilter.GRAYSCALE -> {
                    for (i in startIdx until endIdx) {
                        val v = sharp[i]
                        val absInk = ((236f - v) / (236f - 58f)).coerceIn(0f, 1f)
                        val adaptiveInk = computeGlareSafeInk(v, localMean[i], localMad[i])
                        val ink = max(absInk, adaptiveInk * 1.02f).coerceIn(0f, 1f)
                        val g = if (ink <= 0.035f) {
                            255
                        } else {
                            ((1f - ink) * 255f).roundToInt().coerceIn(0, 255)
                        }
                        out[i] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
                    }
                }

                ScanFilter.BLACK_WHITE -> {
                    for (i in startIdx until endIdx) {
                        val v = sharp[i].toFloat()
                        val m = localMean[i].toFloat()
                        val mad = localMad[i].toFloat()
                        val sauvolaThresh = m * (1f + 0.11f * (mad / 48f - 1f))
                        val isWhite = v >= 126f && v >= sauvolaThresh
                        val bw = if (isWhite) 255 else 0
                        out[i] = (0xFF shl 24) or (bw shl 16) or (bw shl 8) or bw
                    }
                }
            }
        }

        return PixelImage(w, h, out)
    }

    private fun smoothStep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun computeGlareSafeInk(pixelVal: Int, meanVal: Int, madVal: Int): Float {
        val localDrop = (meanVal - pixelVal).toFloat()
        if (localDrop <= 11f) return 0f
        val gate = ((localDrop - 11f) / 13f).coerceIn(0f, 1f)
        val noiseFloor = max(6.5f, madVal * 0.68f)
        val denom = max(16f, madVal * 2.15f + 10f)
        val ratio = ((localDrop - noiseFloor) / denom).coerceIn(0f, 1f)
        return (ratio * gate).coerceIn(0f, 1f)
    }

    internal fun computeSeparableBoxMean(src: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val r = radius.coerceIn(1, max(1, min(w, h) / 2))
        val horiz = IntArray(w * h)
        parallelForRange(0, h) { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val rowOff = y * w
                var sum = 0
                var count = 0
                val initEnd = min(w - 1, r)
                for (x in 0..initEnd) {
                    sum += src[rowOff + x]
                    count++
                }
                for (x in 0 until w) {
                    horiz[rowOff + x] = sum / count
                    val removeX = x - r
                    if (removeX >= 0) {
                        sum -= src[rowOff + removeX]
                        count--
                    }
                    val addX = x + r + 1
                    if (addX < w) {
                        sum += src[rowOff + addX]
                        count++
                    }
                }
            }
        }

        val out = IntArray(w * h)
        val initYEnd = min(h - 1, r)
        parallelForRange(0, w) { xStart, xEnd ->
            val bandW = xEnd - xStart
            val colSums = IntArray(bandW)
            var yCount = 0
            for (y in 0..initYEnd) {
                val rowOff = y * w + xStart
                for (bx in 0 until bandW) colSums[bx] += horiz[rowOff + bx]
                yCount++
            }
            for (y in 0 until h) {
                val dstOff = y * w + xStart
                for (bx in 0 until bandW) {
                    out[dstOff + bx] = colSums[bx] / yCount
                }
                val removeY = y - r
                if (removeY >= 0) {
                    val rOff = removeY * w + xStart
                    for (bx in 0 until bandW) colSums[bx] -= horiz[rOff + bx]
                    yCount--
                }
                val addY = y + r + 1
                if (addY < h) {
                    val aOff = addY * w + xStart
                    for (bx in 0 until bandW) colSums[bx] += horiz[aOff + bx]
                    yCount++
                }
            }
        }
        return out
    }

    internal fun computeSeparableBoxMad(src: IntArray, mean: IntArray, w: Int, h: Int, radius: Int): IntArray {
        val absDev = IntArray(src.size)
        parallelForRange(0, h) { yStart, yEnd ->
            val s = yStart * w
            val e = yEnd * w
            for (i in s until e) {
                absDev[i] = abs(src[i] - mean[i])
            }
        }
        return computeSeparableBoxMean(absDev, w, h, radius)
    }

    private const val SAFE_ILLUM_FLOOR = 38

    internal fun estimateSeparablePaperBackground(lum: IntArray, w: Int, h: Int): IntArray {
        val gridW = (w / 8).coerceIn(8, 128)
        val gridH = (h / 8).coerceIn(8, 128)
        val cellW = w.toFloat() / gridW
        val cellH = h.toFloat() / gridH
        val rawGrid = IntArray(gridW * gridH)
        val hist = IntArray(256)

        for (gy in 0 until gridH) {
            val y0 = (gy * cellH).toInt().coerceIn(0, h - 1)
            val y1 = ((gy + 1) * cellH).toInt().coerceIn(y0 + 1, h)
            val stepY = max(1, (y1 - y0) / 4)
            for (gx in 0 until gridW) {
                val x0 = (gx * cellW).toInt().coerceIn(0, w - 1)
                val x1 = ((gx + 1) * cellW).toInt().coerceIn(x0 + 1, w)
                val stepX = max(1, (x1 - x0) / 4)

                hist.fill(0)
                var total = 0
                var y = y0
                while (y < y1) {
                    val rowOff = y * w
                    var x = x0
                    while (x < x1) {
                        hist[lum[rowOff + x]]++
                        total++
                        x += stepX
                    }
                    y += stepY
                }
                val target = (total * 0.90f).toInt().coerceAtLeast(1)
                var acc = 0
                var p90 = 230
                for (bin in 0..255) {
                    acc += hist[bin]
                    if (acc >= target) {
                        p90 = bin
                        break
                    }
                }
                rawGrid[gy * gridW + gx] = max(p90, MIN_PAPER_BG)
            }
        }

        val horiz = IntArray(gridW * gridH)
        for (gy in 0 until gridH) {
            val r = gy * gridW
            for (gx in 0 until gridW) {
                val vL = rawGrid[r + max(0, gx - 1)]
                val vC = rawGrid[r + gx]
                val vR = rawGrid[r + min(gridW - 1, gx + 1)]
                horiz[r + gx] = (vL + (vC shl 1) + vR) shr 2
            }
        }
        val smooth = IntArray(gridW * gridH)
        for (gy in 0 until gridH) {
            val r0 = max(0, gy - 1) * gridW
            val r1 = gy * gridW
            val r2 = min(gridH - 1, gy + 1) * gridW
            for (gx in 0 until gridW) {
                smooth[r1 + gx] = max(MIN_PAPER_BG, (horiz[r0 + gx] + (horiz[r1 + gx] shl 1) + horiz[r2 + gx]) shr 2)
            }
        }

        val xIdx0 = IntArray(w)
        val xIdx1 = IntArray(w)
        val xW1 = IntArray(w)
        val xW0 = IntArray(w)
        for (x in 0 until w) {
            val fx = ((x + 0.5f) * gridW / w - 0.5f).coerceIn(0f, (gridW - 1).toFloat())
            val i0 = fx.toInt()
            val i1 = min(gridW - 1, i0 + 1)
            val w1 = ((fx - i0) * 256f).roundToInt().coerceIn(0, 256)
            xIdx0[x] = i0
            xIdx1[x] = i1
            xW1[x] = w1
            xW0[x] = 256 - w1
        }

        val out = IntArray(w * h)
        val rowEnv = IntArray(gridW)
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * gridH / h - 0.5f).coerceIn(0f, (gridH - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = min(gridH - 1, y0 + 1)
            val yW1 = ((fy - y0) * 256f).roundToInt().coerceIn(0, 256)
            val yW0 = 256 - yW1
            val r0 = y0 * gridW
            val r1 = y1 * gridW

            for (gx in 0 until gridW) {
                rowEnv[gx] = (smooth[r0 + gx] * yW0 + smooth[r1 + gx] * yW1) shr 8
            }

            val dstOff = y * w
            for (x in 0 until w) {
                val bgVal = (rowEnv[xIdx0[x]] * xW0[x] + rowEnv[xIdx1[x]] * xW1[x]) shr 8
                out[dstOff + x] = max(bgVal, MIN_PAPER_BG)
            }
        }
        return out
    }

    internal fun applyUnsharpMaskQ8(src: IntArray, w: Int, h: Int, gainQ8: Int): IntArray {
        if (gainQ8 <= 0) return src
        val dst = IntArray(src.size)
        System.arraycopy(src, 0, dst, 0, src.size)
        parallelForRange(1, h - 1) { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val rowOff = y * w
                for (x in 1 until w - 1) {
                    val idx = rowOff + x
                    val c = src[idx]
                    val avg = (src[idx - 1] + src[idx + 1] + src[idx - w] + src[idx + w]) shr 2
                    val delta = c - avg
                    val sharp = c + ((delta * gainQ8) shr 8)
                    dst[idx] = sharp.coerceIn(0, 255)
                }
            }
        }
        return dst
    }
}
