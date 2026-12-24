package com.example.core.scan

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Lõi nhận diện 4 góc trang sách thuần Kotlin (zero dependency, chạy trực tiếp trên YUV_420_888).
 *
 * Giữ nguyên thuật toán đã được kiểm thử thực tế của MEMENTO READ.
 */
class DocumentDetector(
    val maxSide: Int = DEFAULT_MAX_SIDE,
    val minConfidence: Float = DEFAULT_MIN_CONFIDENCE
) {

    class Workspace {
        var w: Int = 0
        var h: Int = 0
        var size: Int = 0

        var yRaw: IntArray = IntArray(0)
        var yBlur: IntArray = IntArray(0)
        var uRaw: IntArray = IntArray(0)
        var vRaw: IntArray = IntArray(0)
        var uBlur: IntArray = IntArray(0)
        var vBlur: IntArray = IntArray(0)

        var gx: FloatArray = FloatArray(0)
        var gy: FloatArray = FloatArray(0)
        var mag: FloatArray = FloatArray(0)
        var nms: FloatArray = FloatArray(0)
        var edges: ByteArray = ByteArray(0)
        var visited: BooleanArray = BooleanArray(0)
        var brightMask: BooleanArray = BooleanArray(0)
        var compLabels: IntArray = IntArray(0)
        var bfsQueue: IntArray = IntArray(0)
        var hist: IntArray = IntArray(256)

        var rowProjH: FloatArray = FloatArray(0)
        var colProjV: FloatArray = FloatArray(0)
        var projProfile: FloatArray = FloatArray(0)
        var paperProb: FloatArray = FloatArray(0)
        var integralY: IntArray = IntArray(0)
        var integralCap: Int = 0
        var lumaSig: FloatArray = FloatArray(SIG_GRID_SIZE)
        var prevLumaSig: FloatArray = FloatArray(SIG_GRID_SIZE)
        var hasPrevSig: Boolean = false

        fun ensureCapacity(width: Int, height: Int) {
            val needed = width * height
            val neededIntegral = (width + 1) * (height + 1)
            w = width
            h = height
            if (needed > size) {
                size = needed
                yRaw = IntArray(needed)
                yBlur = IntArray(needed)
                uRaw = IntArray(needed)
                vRaw = IntArray(needed)
                uBlur = IntArray(needed)
                vBlur = IntArray(needed)
                gx = FloatArray(needed)
                gy = FloatArray(needed)
                mag = FloatArray(needed)
                nms = FloatArray(needed)
                edges = ByteArray(needed)
                visited = BooleanArray(needed)
                brightMask = BooleanArray(needed)
                compLabels = IntArray(needed)
                bfsQueue = IntArray(needed)
                paperProb = FloatArray(needed)
            }
            if (neededIntegral > integralCap) {
                integralCap = neededIntegral
                integralY = IntArray(neededIntegral)
            }
            if (rowProjH.size < height) rowProjH = FloatArray(height)
            if (colProjV.size < width) colProjV = FloatArray(width)
            if (projProfile.size < max(width, height)) projProfile = FloatArray(max(width, height))
        }

        fun resetTemporal() {
            hasPrevSig = false
        }
    }

    private val defaultWorkspace = Workspace()

    fun detect(frame: YuvFrame, workspace: Workspace = defaultWorkspace): DetectionResult {
        val effW = frame.cropWidth.coerceIn(0, frame.width - frame.cropLeft.coerceAtLeast(0))
        val effH = frame.cropHeight.coerceIn(0, frame.height - frame.cropTop.coerceAtLeast(0))
        if (effW < 32 || effH < 32) {
            return DetectionResult(Quad.defaultInset(), 0f, false, DetectionStrategy.FALLBACK)
        }

        val hasChroma = frame.uPlane != null && frame.vPlane != null && frame.uvRowStride > 0
        downsampleAndRotate(frame, workspace, hasChroma)

        val w = workspace.w
        val h = workspace.h
        val n = w * h

        gaussianBlur3x3(workspace.yRaw, workspace.yBlur, w, h)
        if (hasChroma) {
            gaussianBlur3x3(workspace.uRaw, workspace.uBlur, w, h)
            gaussianBlur3x3(workspace.vRaw, workspace.vBlur, w, h)
        }

        val (shiftX, shiftY) = computeGlobalShift(workspace, w, h)

        computeSobelAndNms(workspace, w, h, hasChroma)
        applyAdaptiveHysteresis(workspace, w, h, n)

        val paperModelValid = computePaperLikelihoodMap(workspace, w, h, hasChroma)

        val candidates = ArrayList<DetectionCandidate>(16)

        if (paperModelValid) {
            proposePaperColorQuad(workspace, w, h, candidates)
        }
        proposeConnectedComponentsQuad(workspace, w, h, hasChroma, candidates)
        proposeOrientationProjectionQuad(workspace, w, h, candidates)
        proposeQuadrantHalfPlaneQuad(workspace, w, h, candidates)
        proposeCenterRayCastQuad(workspace, w, h, hasChroma, candidates)
        proposeAdaptiveLocalThresholdQuad(workspace, w, h, hasChroma, candidates)

        val deduped = deduplicate(candidates, tol = DEDUP_TOLERANCE)
        var bestQuad: Quad = Quad.defaultInset(0.04f)
        var bestScore = 0f
        var bestStrategy = DetectionStrategy.FALLBACK

        val textureDensity = computeInteriorEdgeDensity(workspace, w, h)

        for (cand in deduped) {
            val score = scoreCandidate(workspace, w, h, hasChroma, cand.quad, cand.strategy, textureDensity, paperModelValid)
            if (score > bestScore) {
                bestScore = score
                bestQuad = cand.quad
                bestStrategy = cand.strategy
            }
        }

        if (bestScore >= minConfidence * 0.72f) {
            val snapped = refineQuadToEdges(workspace, w, h, bestQuad, paperModelValid)
            if (snapped != null) {
                val snappedScore = scoreCandidate(workspace, w, h, hasChroma, snapped, bestStrategy, textureDensity, paperModelValid)
                val oldTrans = if (paperModelValid) measurePaperBoundaryTransition(workspace, w, h, bestQuad) else 0f
                val newTrans = if (paperModelValid) measurePaperBoundaryTransition(workspace, w, h, snapped) else 0f
                val betterBoundary = newTrans >= oldTrans + 0.04f
                if (snappedScore >= bestScore - 0.025f || (betterBoundary && snappedScore >= bestScore - 0.06f)) {
                    bestQuad = snapped
                    bestScore = max(bestScore, snappedScore)
                }
            }
        }

        val finalConf = bestScore.coerceIn(0f, 1f)
        val confident = finalConf >= minConfidence
        return DetectionResult(
            quad = if (confident) bestQuad.orderedAndClamped() else Quad.defaultInset(0.04f),
            confidence = finalConf,
            isConfident = confident,
            strategy = if (confident) bestStrategy else DetectionStrategy.FALLBACK,
            shiftX = shiftX,
            shiftY = shiftY,
            lumaSignature = workspace.lumaSig.copyOf()
        )
    }

    private fun downsampleAndRotate(frame: YuvFrame, ws: Workspace, hasChroma: Boolean) {
        val cropX = frame.cropLeft.coerceIn(0, (frame.width - 1).coerceAtLeast(0))
        val cropY = frame.cropTop.coerceIn(0, (frame.height - 1).coerceAtLeast(0))
        val srcW = frame.cropWidth.coerceIn(1, (frame.width - cropX).coerceAtLeast(1))
        val srcH = frame.cropHeight.coerceIn(1, (frame.height - cropY).coerceAtLeast(1))
        val scale = min(1f, maxSide.toFloat() / max(srcW, srcH).toFloat())
        val unrotW = (srcW * scale).roundToInt().coerceAtLeast(32)
        val unrotH = (srcH * scale).roundToInt().coerceAtLeast(32)
        val rot = ((frame.rotationDegrees % 360) + 360) % 360
        val dstW = if (rot == 90 || rot == 270) unrotH else unrotW
        val dstH = if (rot == 90 || rot == 270) unrotW else unrotH

        ws.ensureCapacity(dstW, dstH)

        val yPlane = frame.yPlane
        val yRowStride = frame.yRowStride
        val yPixStride = frame.yPixelStride
        val uPlane = frame.uPlane
        val vPlane = frame.vPlane
        val uvRowStride = frame.uvRowStride
        val uvPixStride = frame.uvPixelStride

        val blockW = max(1f, srcW.toFloat() / unrotW.toFloat())
        val blockH = max(1f, srcH.toFloat() / unrotH.toFloat())
        val cropBottom = cropY + srcH
        val cropRight = cropX + srcW

        for (uy in 0 until unrotH) {
            val sy0 = (cropY + (uy * blockH).toInt()).coerceIn(cropY, cropBottom - 1)
            val sy1 = min(cropBottom, (cropY + ((uy + 1) * blockH).toInt()).coerceAtLeast(sy0 + 1))
            val syMid = (sy0 + sy1) shr 1
            val stepY = max(1, (sy1 - sy0) / 2)

            for (ux in 0 until unrotW) {
                val sx0 = (cropX + (ux * blockW).toInt()).coerceIn(cropX, cropRight - 1)
                val sx1 = min(cropRight, (cropX + ((ux + 1) * blockW).toInt()).coerceAtLeast(sx0 + 1))
                val sxMid = (sx0 + sx1) shr 1
                val stepX = max(1, (sx1 - sx0) / 2)

                var ySum = 0
                var yCnt = 0
                var sy = sy0
                while (sy < sy1) {
                    val rOff = sy * yRowStride
                    var sx = sx0
                    while (sx < sx1) {
                        val idx = rOff + sx * yPixStride
                        if (idx in yPlane.indices) {
                            ySum += yPlane[idx].toInt() and 0xFF
                            yCnt++
                        }
                        sx += stepX
                    }
                    sy += stepY
                }
                val yVal = if (yCnt > 0) ySum / yCnt else 0

                val dstIdx = when (rot) {
                    90 -> ux * unrotH + (unrotH - 1 - uy)
                    180 -> (unrotH - 1 - uy) * unrotW + (unrotW - 1 - ux)
                    270 -> (unrotW - 1 - ux) * unrotH + uy
                    else -> uy * unrotW + ux
                }
                ws.yRaw[dstIdx] = yVal

                if (hasChroma && uPlane != null && vPlane != null) {
                    val cOff = (syMid shr 1) * uvRowStride + (sxMid shr 1) * uvPixStride
                    ws.uRaw[dstIdx] = if (cOff in uPlane.indices) uPlane[cOff].toInt() and 0xFF else 128
                    ws.vRaw[dstIdx] = if (cOff in vPlane.indices) vPlane[cOff].toInt() and 0xFF else 128
                }
            }
        }
    }

    private fun gaussianBlur3x3(src: IntArray, dst: IntArray, w: Int, h: Int) {
        for (y in 0 until h) {
            val y0 = max(0, y - 1) * w
            val y1 = y * w
            val y2 = min(h - 1, y + 1) * w
            for (x in 0 until w) {
                val x0 = max(0, x - 1)
                val x2 = min(w - 1, x + 1)
                val sum = src[y0 + x0] + (src[y0 + x] shl 1) + src[y0 + x2] +
                    (src[y1 + x0] shl 1) + (src[y1 + x] shl 2) + (src[y1 + x2] shl 1) +
                    src[y2 + x0] + (src[y2 + x] shl 1) + src[y2 + x2]
                dst[y1 + x] = sum shr 4
            }
        }
    }

    private fun computeGlobalShift(ws: Workspace, w: Int, h: Int): Pair<Float, Float> {
        val gW = SIG_W
        val gH = SIG_H
        val cellW = w.toFloat() / gW
        val cellH = h.toFloat() / gH
        for (gy in 0 until gH) {
            val y0 = (gy * cellH).toInt().coerceIn(0, h - 1)
            val y1 = ((gy + 1) * cellH).toInt().coerceIn(y0 + 1, h)
            for (gx in 0 until gW) {
                val x0 = (gx * cellW).toInt().coerceIn(0, w - 1)
                val x1 = ((gx + 1) * cellW).toInt().coerceIn(x0 + 1, w)
                var sum = 0f
                var cnt = 0
                var y = y0
                while (y < y1) {
                    val row = y * w
                    var x = x0
                    while (x < x1) {
                        sum += ws.yBlur[row + x]
                        cnt++
                        x += 2
                    }
                    y += 2
                }
                ws.lumaSig[gy * gW + gx] = if (cnt > 0) sum / cnt else 0f
            }
        }

        var bestDx = 0
        var bestDy = 0
        if (ws.hasPrevSig) {
            var bestSad = Float.MAX_VALUE
            for (dy in -1..1) {
                for (dx in -1..1) {
                    var sad = 0f
                    var cnt = 0
                    for (gy in 1 until gH - 1) {
                        val py = gy - dy
                        for (gx in 1 until gW - 1) {
                            val px = gx - dx
                            sad += abs(ws.lumaSig[gy * gW + gx] - ws.prevLumaSig[py * gW + px])
                            cnt++
                        }
                    }
                    val avg = sad / max(1, cnt)
                    val penalty = if (dx == 0 && dy == 0) 0f else 1.5f
                    if (avg + penalty < bestSad) {
                        bestSad = avg + penalty
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }
        }
        System.arraycopy(ws.lumaSig, 0, ws.prevLumaSig, 0, SIG_GRID_SIZE)
        ws.hasPrevSig = true

        return Pair(bestDx.toFloat() / gW, bestDy.toFloat() / gH)
    }

    private fun computeSobelAndNms(ws: Workspace, w: Int, h: Int, hasChroma: Boolean) {
        val y = ws.yBlur
        val u = ws.uBlur
        val v = ws.vBlur
        val gxArr = ws.gx
        val gyArr = ws.gy
        val mag = ws.mag
        val nms = ws.nms

        val n = w * h
        for (i in 0 until n) {
            mag[i] = 0f
            nms[i] = 0f
            gxArr[i] = 0f
            gyArr[i] = 0f
        }

        for (py in 1 until h - 1) {
            val r0 = (py - 1) * w
            val r1 = py * w
            val r2 = (py + 1) * w
            for (px in 1 until w - 1) {
                val i = r1 + px
                val yGx = (-y[r0 + px - 1] + y[r0 + px + 1]) +
                    ((-y[r1 + px - 1] + y[r1 + px + 1]) shl 1) +
                    (-y[r2 + px - 1] + y[r2 + px + 1])
                val yGy = (-y[r0 + px - 1] - (y[r0 + px] shl 1) - y[r0 + px + 1]) +
                    (y[r2 + px - 1] + (y[r2 + px] shl 1) + y[r2 + px + 1])

                var totalGx = yGx.toFloat()
                var totalGy = yGy.toFloat()
                var m = hypot(totalGx, totalGy)

                if (hasChroma) {
                    val uGx = (u[r1 + px + 1] - u[r1 + px - 1]) * 2.2f
                    val uGy = (u[r2 + px] - u[r0 + px]) * 2.2f
                    val vGx = (v[r1 + px + 1] - v[r1 + px - 1]) * 2.2f
                    val vGy = (v[r2 + px] - v[r0 + px]) * 2.2f
                    val cMag = hypot(uGx, uGy) + hypot(vGx, vGy)
                    if (cMag > 0f) {
                        m += cMag * CHROMA_EDGE_WEIGHT
                        if (abs(totalGx) + abs(totalGy) < cMag * 0.6f) {
                            totalGx = uGx + vGx
                            totalGy = uGy + vGy
                        }
                    }
                }

                gxArr[i] = totalGx
                gyArr[i] = totalGy
                mag[i] = m
            }
        }

        for (py in 1 until h - 1) {
            val r = py * w
            for (px in 1 until w - 1) {
                val i = r + px
                val m = mag[i]
                if (m < 8f) continue
                val ax = abs(gxArr[i])
                val ay = abs(gyArr[i])
                val m1: Float
                val m2: Float
                when {
                    ax > ay * 2.414f -> {
                        m1 = mag[i - 1]
                        m2 = mag[i + 1]
                    }
                    ay > ax * 2.414f -> {
                        m1 = mag[i - w]
                        m2 = mag[i + w]
                    }
                    (gxArr[i] >= 0f) == (gyArr[i] >= 0f) -> {
                        m1 = mag[i - w - 1]
                        m2 = mag[i + w + 1]
                    }
                    else -> {
                        m1 = mag[i - w + 1]
                        m2 = mag[i + w - 1]
                    }
                }
                if (m >= m1 && m >= m2) {
                    nms[i] = m
                }
            }
        }
    }

    private fun applyAdaptiveHysteresis(ws: Workspace, w: Int, h: Int, n: Int) {
        val nms = ws.nms
        val edges = ws.edges
        val hist = ws.hist
        hist.fill(0)

        var maxMag = 1f
        for (i in 0 until n) {
            val m = nms[i]
            if (m > maxMag) maxMag = m
            if (m > 0f) {
                val bin = (m * 0.25f).toInt().coerceIn(0, 255)
                hist[bin]++
            }
        }

        var nonZero = 0
        for (b in 2..255) nonZero += hist[b]
        var high = (maxMag * 0.28f).coerceIn(28f, 180f)
        if (nonZero > 40) {
            val target = (nonZero * 0.80f).toInt()
            var acc = 0
            for (b in 2..255) {
                acc += hist[b]
                if (acc >= target) {
                    val p80 = b * 4f
                    high = max(high * 0.65f, p80).coerceIn(24f, 190f)
                    break
                }
            }
        }
        val low = high * 0.42f

        val q = ws.bfsQueue
        var qHead = 0
        var qTail = 0
        for (i in 0 until n) {
            val m = nms[i]
            when {
                m >= high -> {
                    edges[i] = 2
                    if (qTail < q.size) q[qTail++] = i
                }
                m >= low -> edges[i] = 1
                else -> edges[i] = 0
            }
        }

        while (qHead < qTail) {
            val idx = q[qHead++]
            val x = idx % w
            val y = idx / w
            if (x == 0 || x == w - 1 || y == 0 || y == h - 1) continue
            for (dy in -1..1) {
                val nr = (y + dy) * w
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val ni = nr + x + dx
                    if (edges[ni].toInt() == 1) {
                        edges[ni] = 2
                        if (qTail < q.size) q[qTail++] = ni
                    }
                }
            }
        }
    }

    private fun proposeConnectedComponentsQuad(
        ws: Workspace,
        w: Int,
        h: Int,
        hasChroma: Boolean,
        out: MutableList<DetectionCandidate>
    ) {
        val n = w * h
        val y = ws.yBlur
        val u = ws.uBlur
        val v = ws.vBlur
        val hist = ws.hist

        val band = max(2, min(w, h) / 36)
        hist.fill(0)
        var bCnt = 0
        var uSum = 0L
        var vSum = 0L
        for (x in 0 until w step 2) {
            for (yy in 0 until band) {
                val i1 = yy * w + x
                val i2 = (h - 1 - yy) * w + x
                hist[y[i1]]++; hist[y[i2]]++; bCnt += 2
                if (hasChroma) { uSum += u[i1] + u[i2]; vSum += v[i1] + v[i2] }
            }
        }
        for (yy in 0 until h step 2) {
            for (x in 0 until band) {
                val i1 = yy * w + x
                val i2 = yy * w + (w - 1 - x)
                hist[y[i1]]++; hist[y[i2]]++; bCnt += 2
                if (hasChroma) { uSum += u[i1] + u[i2]; vSum += v[i1] + v[i2] }
            }
        }
        var acc = 0
        var borderMed = 60
        for (bin in 0..255) {
            acc += hist[bin]
            if (acc >= bCnt / 2) { borderMed = bin; break }
        }
        val bgU = if (hasChroma && bCnt > 0) (uSum / bCnt).toInt() else 128
        val bgV = if (hasChroma && bCnt > 0) (vSum / bCnt).toInt() else 128

        hist.fill(0)
        for (i in 0 until n) hist[y[i]]++
        var pAcc = 0
        var p85 = 210
        val pTarget = (n * 0.85f).toInt()
        for (bin in 0..255) {
            pAcc += hist[bin]
            if (pAcc >= pTarget) { p85 = bin; break }
        }
        val contrast = p85 - borderMed
        val thresh = (borderMed + contrast * 0.44f).toInt().coerceIn(50, 225)
        val useChromaMask = hasChroma && contrast < 42

        val mask = ws.brightMask
        val labels = ws.compLabels
        var maskCnt = 0
        for (i in 0 until n) {
            labels[i] = 0
            val lumHit = contrast >= 20 && y[i] >= thresh
            val chromaHit = useChromaMask && (abs(u[i] - bgU) + abs(v[i] - bgV) > 26)
            val hit = lumHit || chromaHit
            mask[i] = hit
            if (hit) maskCnt++
        }
        val coverage = maskCnt.toFloat() / n.toFloat()
        if (coverage < 0.08f || coverage > 0.96f) return

        val q = ws.bfsQueue
        var bestLabel = 0
        var bestSize = 0
        var curLabel = 0
        val minComp = (n * 0.08f).toInt()

        for (i in 0 until n) {
            if (!mask[i] || labels[i] != 0) continue
            curLabel++
            var head = 0
            var tail = 0
            labels[i] = curLabel
            q[tail++] = i
            while (head < tail) {
                val idx = q[head++]
                val px = idx % w
                val py = idx / w
                if (px > 0) {
                    val ni = idx - 1
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
                if (px < w - 1) {
                    val ni = idx + 1
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
                if (py > 0) {
                    val ni = idx - w
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
                if (py < h - 1) {
                    val ni = idx + w
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
            }
            if (tail > bestSize && tail >= minComp) {
                bestSize = tail
                bestLabel = curLabel
            }
        }
        if (bestLabel == 0) return

        val borderPts = ArrayList<PointF2D>(min(w + h, 1024))
        for (py in 1 until h - 1) {
            val r = py * w
            for (px in 1 until w - 1) {
                val i = r + px
                if (labels[i] != bestLabel) continue
                if (labels[i - 1] != bestLabel || labels[i + 1] != bestLabel ||
                    labels[i - w] != bestLabel || labels[i + w] != bestLabel
                ) {
                    borderPts.add(PointF2D(px.toFloat() / w, py.toFloat() / h))
                }
            }
        }
        if (borderPts.size < 16) return

        val hull = convexHull(borderPts)
        if (hull.size < 4) return
        val quad = simplifyHullToQuad(hull) ?: return
        if (quad.isReasonablePageShape() && quad.area() in 0.12f..0.94f) {
            out.add(DetectionCandidate(quad.orderedAndClamped(), 0f, DetectionStrategy.CONNECTED_COMPONENTS))
        }
    }

    private fun proposeOrientationProjectionQuad(
        ws: Workspace,
        w: Int,
        h: Int,
        out: MutableList<DetectionCandidate>
    ) {
        val edges = ws.edges
        val gx = ws.gx
        val gy = ws.gy
        val rowH = ws.rowProjH
        val colV = ws.colProjV
        for (y in 0 until h) rowH[y] = 0f
        for (x in 0 until w) colV[x] = 0f

        for (py in 2 until h - 2) {
            val r = py * w
            for (px in 2 until w - 2) {
                val i = r + px
                if (edges[i].toInt() != 2) continue
                val ax = abs(gx[i])
                val ay = abs(gy[i])
                if (ay > ax * 1.45f) rowH[py] += ws.mag[i]
                if (ax > ay * 1.45f) colV[px] += ws.mag[i]
            }
        }

        val topIdx = pickOuterPeak(rowH, 2, (h * 0.36f).toInt(), fromStart = true)
        val botIdx = pickOuterPeak(rowH, (h * 0.64f).toInt(), h - 2, fromStart = false)
        val leftIdx = pickOuterPeak(colV, 2, (w * 0.36f).toInt(), fromStart = true)
        val rightIdx = pickOuterPeak(colV, (w * 0.64f).toInt(), w - 2, fromStart = false)

        if (topIdx < 0 || botIdx < 0 || leftIdx < 0 || rightIdx < 0) return

        val l = leftIdx.toFloat() / w
        val r = rightIdx.toFloat() / w
        val t = topIdx.toFloat() / h
        val b = botIdx.toFloat() / h
        val quad = Quad(PointF2D(l, t), PointF2D(r, t), PointF2D(r, b), PointF2D(l, b)).orderedAndClamped()
        if (quad.isReasonablePageShape() && quad.area() in 0.14f..0.94f) {
            out.add(DetectionCandidate(quad, 0f, DetectionStrategy.ORIENTATION_PROJECTION))
        }
    }

    private fun pickOuterPeak(profile: FloatArray, start: Int, end: Int, fromStart: Boolean): Int {
        if (end <= start + 2) return -1
        var maxVal = 0f
        for (i in start until end) {
            val smooth = profile[i] + (profile.getOrElse(i - 1) { 0f } + profile.getOrElse(i + 1) { 0f }) * 0.5f
            if (smooth > maxVal) maxVal = smooth
        }
        if (maxVal < 60f) return -1

        val stepThresh = maxVal * 0.58f
        if (fromStart) {
            for (i in start until end) {
                val smooth = profile[i] + (profile.getOrElse(i - 1) { 0f } + profile.getOrElse(i + 1) { 0f }) * 0.5f
                if (smooth >= stepThresh) return i
            }
        } else {
            for (i in (end - 1) downTo start) {
                val smooth = profile[i] + (profile.getOrElse(i - 1) { 0f } + profile.getOrElse(i + 1) { 0f }) * 0.5f
                if (smooth >= stepThresh) return i
            }
        }
        return -1
    }

    private fun proposeQuadrantHalfPlaneQuad(
        ws: Workspace,
        w: Int,
        h: Int,
        out: MutableList<DetectionCandidate>
    ) {
        val topPts = ArrayList<PointF2D>(64)
        val botPts = ArrayList<PointF2D>(64)
        val leftPts = ArrayList<PointF2D>(64)
        val rightPts = ArrayList<PointF2D>(64)

        val edges = ws.edges
        val gx = ws.gx
        val gy = ws.gy
        val midX = w * 0.5f
        val midY = h * 0.5f

        val stepX = max(2, w / 36)
        for (px in (w / 10) until (w - w / 10) step stepX) {
            for (py in 2 until (h * 0.44f).toInt()) {
                val i = py * w + px
                if (edges[i].toInt() == 2 && abs(gy[i]) > abs(gx[i]) * 0.85f) {
                    topPts.add(PointF2D(px.toFloat() / w, py.toFloat() / h))
                    break
                }
            }
            for (py in (h - 3) downTo (h * 0.56f).toInt()) {
                val i = py * w + px
                if (edges[i].toInt() == 2 && abs(gy[i]) > abs(gx[i]) * 0.85f) {
                    botPts.add(PointF2D(px.toFloat() / w, py.toFloat() / h))
                    break
                }
            }
        }

        val stepY = max(2, h / 36)
        for (py in (h / 10) until (h - h / 10) step stepY) {
            for (px in 2 until (w * 0.44f).toInt()) {
                val i = py * w + px
                if (edges[i].toInt() == 2 && abs(gx[i]) > abs(gy[i]) * 0.85f) {
                    leftPts.add(PointF2D(px.toFloat() / w, py.toFloat() / h))
                    break
                }
            }
            for (px in (w - 3) downTo (w * 0.56f).toInt()) {
                val i = py * w + px
                if (edges[i].toInt() == 2 && abs(gx[i]) > abs(gy[i]) * 0.85f) {
                    rightPts.add(PointF2D(px.toFloat() / w, py.toFloat() / h))
                    break
                }
            }
        }

        if (topPts.size < 6 || botPts.size < 6 || leftPts.size < 6 || rightPts.size < 6) return

        val topLine = fitRobustLine(topPts, isHorizontal = true) ?: return
        val botLine = fitRobustLine(botPts, isHorizontal = true) ?: return
        val leftLine = fitRobustLine(leftPts, isHorizontal = false) ?: return
        val rightLine = fitRobustLine(rightPts, isHorizontal = false) ?: return

        val tl = intersectLines(topLine, leftLine) ?: return
        val tr = intersectLines(topLine, rightLine) ?: return
        val br = intersectLines(botLine, rightLine) ?: return
        val bl = intersectLines(botLine, leftLine) ?: return

        if (listOf(tl, tr, br, bl).any { it.x !in -0.15f..1.15f || it.y !in -0.15f..1.15f }) return
        if ((tl.x > midX / w && tr.x > midX / w) || (tl.y > midY / h && bl.y > midY / h)) return

        val quad = Quad(tl, tr, br, bl).orderedAndClamped()
        if (quad.isReasonablePageShape() && quad.area() in 0.14f..0.94f) {
            out.add(DetectionCandidate(quad, 0f, DetectionStrategy.QUADRANT_FITTING))
        }
    }

    private fun proposeCenterRayCastQuad(
        ws: Workspace,
        w: Int,
        h: Int,
        hasChroma: Boolean,
        out: MutableList<DetectionCandidate>
    ) {
        val cx = w * 0.5f
        val cy = h * 0.5f
        val y = ws.yBlur
        val u = ws.uBlur
        val v = ws.vBlur

        var refYSum = 0f; var refUSum = 0f; var refVSum = 0f; var refCnt = 0
        val rHalf = max(4, min(w, h) / 24)
        for (py in (cy.toInt() - rHalf)..(cy.toInt() + rHalf)) {
            if (py !in 0 until h) continue
            for (px in (cx.toInt() - rHalf)..(cx.toInt() + rHalf)) {
                if (px !in 0 until w) continue
                val i = py * w + px
                refYSum += y[i]
                if (hasChroma) { refUSum += u[i]; refVSum += v[i] }
                refCnt++
            }
        }
        if (refCnt == 0) return
        val refY = refYSum / refCnt
        val refU = refUSum / refCnt
        val refV = refVSum / refCnt

        val topPts = ArrayList<PointF2D>(16)
        val botPts = ArrayList<PointF2D>(16)
        val leftPts = ArrayList<PointF2D>(16)
        val rightPts = ArrayList<PointF2D>(16)

        val numRays = 48
        val maxDist = hypot(cx, cy)
        val startR = min(w, h) * 0.14f

        for (ri in 0 until numRays) {
            val angle = (ri * 2.0 * PI / numRays)
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()

            var hitX = -1f
            var hitY = -1f
            var r = startR
            var outRun = 0
            while (r < maxDist) {
                val px = (cx + cosA * r).toInt()
                val py = (cy + sinA * r).toInt()
                if (px !in 2 until (w - 2) || py !in 2 until (h - 2)) break
                val i = py * w + px
                val yDiff = abs(y[i] - refY)
                val cDiff = if (hasChroma) (abs(u[i] - refU) + abs(v[i] - refV)) * 0.9f else 0f
                val isOutsideColor = (yDiff + cDiff) > 46f
                val isStrongEdge = ws.edges[i].toInt() == 2 && (yDiff + cDiff) > 22f

                if (isOutsideColor || isStrongEdge) {
                    outRun++
                    if (outRun >= 2) {
                        hitX = (px - cosA).coerceIn(0f, w - 1f) / w
                        hitY = (py - sinA).coerceIn(0f, h - 1f) / h
                        break
                    }
                } else {
                    outRun = 0
                }
                r += 2f
            }
            if (hitX < 0f) continue
            val pt = PointF2D(hitX, hitY)
            when {
                abs(cosA) >= abs(sinA) && cosA < 0f -> leftPts.add(pt)
                abs(cosA) >= abs(sinA) && cosA > 0f -> rightPts.add(pt)
                sinA < 0f -> topPts.add(pt)
                else -> botPts.add(pt)
            }
        }

        if (topPts.size < 4 || botPts.size < 4 || leftPts.size < 4 || rightPts.size < 4) return

        val topLine = fitRobustLine(topPts, isHorizontal = true) ?: return
        val botLine = fitRobustLine(botPts, isHorizontal = true) ?: return
        val leftLine = fitRobustLine(leftPts, isHorizontal = false) ?: return
        val rightLine = fitRobustLine(rightPts, isHorizontal = false) ?: return

        val tl = intersectLines(topLine, leftLine) ?: return
        val tr = intersectLines(topLine, rightLine) ?: return
        val br = intersectLines(botLine, rightLine) ?: return
        val bl = intersectLines(botLine, leftLine) ?: return
        if (listOf(tl, tr, br, bl).any { it.x !in -0.15f..1.15f || it.y !in -0.15f..1.15f }) return

        val quad = Quad(tl, tr, br, bl).orderedAndClamped()
        if (quad.isReasonablePageShape() && quad.area() in 0.14f..0.94f) {
            out.add(DetectionCandidate(quad, 0f, DetectionStrategy.CENTER_RAY_CAST))
        }
    }

    private fun proposeAdaptiveLocalThresholdQuad(
        ws: Workspace,
        w: Int,
        h: Int,
        hasChroma: Boolean,
        out: MutableList<DetectionCandidate>
    ) {
        val n = w * h
        val y = ws.yBlur
        val integral = ws.integralY
        val iw = w + 1

        for (x in 0..w) integral[x] = 0
        for (py in 0 until h) {
            val srcOff = py * w
            val curOff = (py + 1) * iw
            val prevOff = py * iw
            var rowSum = 0
            integral[curOff] = 0
            for (px in 0 until w) {
                rowSum += y[srcOff + px]
                integral[curOff + px + 1] = integral[prevOff + px + 1] + rowSum
            }
        }

        val winR = (min(w, h) / 7).coerceIn(10, 42)
        val mask = ws.brightMask
        val labels = ws.compLabels
        var maskCnt = 0

        for (py in 0 until h) {
            val y0 = max(0, py - winR)
            val y1 = min(h, py + winR + 1)
            val r0 = y0 * iw
            val r1 = y1 * iw
            val rowOff = py * w
            val bh = y1 - y0
            for (px in 0 until w) {
                val x0 = max(0, px - winR)
                val x1 = min(w, px + winR + 1)
                val area = bh * (x1 - x0)
                val sum = integral[r1 + x1] - integral[r0 + x1] - integral[r1 + x0] + integral[r0 + x0]
                val localMean = sum / area
                val idx = rowOff + px
                val pxY = y[idx]
                labels[idx] = 0
                val isBrightRel = pxY > localMean - 8 && pxY > 56
                val hit = if (hasChroma) {
                    isBrightRel
                } else {
                    pxY > localMean - 6 && pxY > 52
                }
                mask[idx] = hit
                if (hit) maskCnt++
            }
        }

        val coverage = maskCnt.toFloat() / n.toFloat()
        if (coverage < 0.14f || coverage > 0.94f) return

        for (px in 0 until w) {
            mask[px] = false
            mask[(h - 1) * w + px] = false
        }
        for (py in 0 until h) {
            mask[py * w] = false
            mask[py * w + (w - 1)] = false
        }

        val q = ws.bfsQueue
        var bestLabel = 0
        var bestScore = -1f
        var curLabel = 0
        val minComp = (n * 0.12f).toInt()
        val cx = w * 0.5f
        val cy = h * 0.5f

        for (i in 0 until n) {
            if (!mask[i] || labels[i] != 0) continue
            curLabel++
            var head = 0
            var tail = 0
            var sumX = 0L
            var sumY = 0L
            var borderTouch = 0
            labels[i] = curLabel
            q[tail++] = i
            while (head < tail) {
                val idx = q[head++]
                val px = idx % w
                val py = idx / w
                sumX += px
                sumY += py
                if (px <= 2 || px >= w - 3 || py <= 2 || py >= h - 3) borderTouch++
                if (px > 0) {
                    val ni = idx - 1
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
                if (px < w - 1) {
                    val ni = idx + 1
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
                if (py > 0) {
                    val ni = idx - w
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
                if (py < h - 1) {
                    val ni = idx + w
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
            }
            if (tail >= minComp) {
                val avgX = sumX.toFloat() / tail
                val avgY = sumY.toFloat() / tail
                val distFromCenter = hypot((avgX - cx) / w, (avgY - cy) / h)
                val borderRatio = borderTouch.toFloat() / tail.toFloat()
                val compScore = (tail.toFloat() / n.toFloat()) * (1.2f - distFromCenter) - borderRatio * 1.5f
                if (compScore > bestScore) {
                    bestScore = compScore
                    bestLabel = curLabel
                }
            }
        }
        if (bestLabel == 0) return

        val borderPts = ArrayList<PointF2D>(min(w + h, 1024))
        for (py in 1 until h - 1) {
            val r = py * w
            for (px in 1 until w - 1) {
                val i = r + px
                if (labels[i] != bestLabel) continue
                if (labels[i - 1] != bestLabel || labels[i + 1] != bestLabel ||
                    labels[i - w] != bestLabel || labels[i + w] != bestLabel
                ) {
                    borderPts.add(PointF2D(px.toFloat() / w, py.toFloat() / h))
                }
            }
        }
        if (borderPts.size < 20) return
        val hull = convexHull(borderPts)
        if (hull.size < 4) return
        val quad = simplifyHullToQuad(hull) ?: return
        if (quad.isReasonablePageShape() && quad.area() in 0.14f..0.92f) {
            out.add(DetectionCandidate(quad.orderedAndClamped(), 0f, DetectionStrategy.ADAPTIVE_LOCAL_THRESHOLD))
        }
    }

    private fun computePaperLikelihoodMap(
        ws: Workspace,
        w: Int,
        h: Int,
        hasChroma: Boolean
    ): Boolean {
        val y = ws.yBlur
        val u = ws.uBlur
        val v = ws.vBlur
        val prob = ws.paperProb
        val hist = ws.hist
        val n = w * h

        val cx0 = (w * 0.28f).toInt().coerceIn(0, w - 1)
        val cx1 = (w * 0.72f).toInt().coerceIn(cx0 + 1, w)
        val cy0 = (h * 0.25f).toInt().coerceIn(0, h - 1)
        val cy1 = (h * 0.75f).toInt().coerceIn(cy0 + 1, h)
        hist.fill(0)
        var coreCnt = 0
        for (py in cy0 until cy1 step 2) {
            val r = py * w
            for (px in cx0 until cx1 step 2) {
                hist[y[r + px]]++
                coreCnt++
            }
        }
        if (coreCnt < 16) {
            for (i in 0 until n) prob[i] = 0f
            return false
        }
        var acc = 0
        var paperY = 200
        val p72Target = (coreCnt * 0.72f).toInt().coerceAtLeast(1)
        for (bin in 0..255) {
            acc += hist[bin]
            if (acc >= p72Target) {
                paperY = bin
                break
            }
        }

        var pUSum = 0L
        var pVSum = 0L
        var pCnt = 0
        if (hasChroma) {
            for (py in cy0 until cy1 step 2) {
                val r = py * w
                for (px in cx0 until cx1 step 2) {
                    val idx = r + px
                    if (y[idx] in (paperY - 24)..(paperY + 28)) {
                        pUSum += u[idx]
                        pVSum += v[idx]
                        pCnt++
                    }
                }
            }
        }
        val paperU = if (hasChroma && pCnt > 0) (pUSum.toFloat() / pCnt) else 128f
        val paperV = if (hasChroma && pCnt > 0) (pVSum.toFloat() / pCnt) else 128f

        val band = max(2, min(w, h) / 30)
        hist.fill(0)
        var bCnt = 0
        var bUSum = 0L
        var bVSum = 0L
        for (px in 0 until w step 2) {
            for (by in 0 until band) {
                val i1 = by * w + px
                val i2 = (h - 1 - by) * w + px
                hist[y[i1]]++; hist[y[i2]]++; bCnt += 2
                if (hasChroma) { bUSum += u[i1] + u[i2]; bVSum += v[i1] + v[i2] }
            }
        }
        for (py in 0 until h step 2) {
            for (bx in 0 until band) {
                val i1 = py * w + bx
                val i2 = py * w + (w - 1 - bx)
                hist[y[i1]]++; hist[y[i2]]++; bCnt += 2
                if (hasChroma) { bUSum += u[i1] + u[i2]; bVSum += v[i1] + v[i2] }
            }
        }
        var bAcc = 0
        var borderY = 60
        for (bin in 0..255) {
            bAcc += hist[bin]
            if (bAcc >= bCnt / 2) {
                borderY = bin
                break
            }
        }
        val borderU = if (hasChroma && bCnt > 0) (bUSum.toFloat() / bCnt) else 128f
        val borderV = if (hasChroma && bCnt > 0) (bVSum.toFloat() / bCnt) else 128f

        val lumaSep = abs(paperY - borderY).toFloat()
        val chromaSep = if (hasChroma) (abs(paperU - borderU) + abs(paperV - borderV)) else 0f

        if (lumaSep < 18f && chromaSep < 18f) {
            for (i in 0 until n) prob[i] = 0f
            return false
        }

        val chromaDominant = hasChroma && chromaSep >= 22f
        val paperDarkerThanBg = paperY < borderY - 22

        for (i in 0 until n) {
            val pyVal = y[i].toFloat()

            val lumProb = when {
                paperDarkerThanBg -> {
                    val mid = (paperY + borderY) * 0.5f
                    val span = max(18f, lumaSep * 0.45f)
                    ((mid + span * 0.4f - pyVal) / span).coerceIn(0f, 1f)
                }
                lumaSep >= 22f -> {
                    val lowCut = min(paperY - 46f, (borderY + paperY) * 0.5f - 8f)
                    val highCut = paperY + 20f
                    when {
                        pyVal >= highCut -> 1f
                        pyVal <= lowCut -> 0f
                        else -> ((pyVal - lowCut) / max(1f, highCut - lowCut)).coerceIn(0f, 1f)
                    }
                }
                else -> {
                    val d = abs(pyVal - paperY)
                    (1f - d / 56f).coerceIn(0f, 1f)
                }
            }

            if (hasChroma) {
                val cToPaper = abs(u[i] - paperU) + abs(v[i] - paperV)
                val cToBg = abs(u[i] - borderU) + abs(v[i] - borderV)
                val chromaProb = if (chromaDominant) {
                    val rel = cToBg / max(1f, cToPaper + cToBg)
                    val absMatch = (1f - cToPaper / max(32f, chromaSep * 1.15f)).coerceIn(0f, 1f)
                    (rel * 0.55f + absMatch * 0.45f).coerceIn(0f, 1f)
                } else {
                    (1f - cToPaper / 54f).coerceIn(0f, 1f)
                }

                prob[i] = if (lumaSep < 22f && chromaDominant) {
                    chromaProb * (0.45f + 0.55f * lumProb)
                } else if (chromaDominant) {
                    (lumProb * 0.58f + chromaProb * 0.42f).coerceIn(0f, 1f)
                } else {
                    (lumProb * 0.80f + chromaProb * 0.20f).coerceIn(0f, 1f)
                }
            } else {
                prob[i] = lumProb
            }
        }
        return true
    }

    private fun proposePaperColorQuad(
        ws: Workspace,
        w: Int,
        h: Int,
        out: MutableList<DetectionCandidate>
    ) {
        val n = w * h
        val prob = ws.paperProb
        val mask = ws.brightMask
        val labels = ws.compLabels

        var hitCnt = 0
        for (i in 0 until n) {
            labels[i] = 0
            val hit = prob[i] >= 0.50f
            mask[i] = hit
            if (hit) hitCnt++
        }
        val coverage = hitCnt.toFloat() / n.toFloat()
        if (coverage < 0.12f || coverage > 0.94f) return

        for (px in 0 until w) {
            mask[px] = false
            mask[(h - 1) * w + px] = false
        }
        for (py in 0 until h) {
            mask[py * w] = false
            mask[py * w + (w - 1)] = false
        }

        val q = ws.bfsQueue
        var bestLabel = 0
        var bestScore = -1f
        var curLabel = 0
        val minComp = (n * 0.10f).toInt()
        val cx = w * 0.5f
        val cy = h * 0.5f

        for (i in 0 until n) {
            if (!mask[i] || labels[i] != 0) continue
            curLabel++
            var head = 0
            var tail = 0
            var sumX = 0L
            var sumY = 0L
            labels[i] = curLabel
            q[tail++] = i
            while (head < tail) {
                val idx = q[head++]
                val px = idx % w
                val py = idx / w
                sumX += px
                sumY += py
                if (px > 0) {
                    val ni = idx - 1
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
                if (px < w - 1) {
                    val ni = idx + 1
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
                if (py > 0) {
                    val ni = idx - w
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
                if (py < h - 1) {
                    val ni = idx + w
                    if (mask[ni] && labels[ni] == 0) { labels[ni] = curLabel; q[tail++] = ni }
                }
            }
            if (tail >= minComp) {
                val avgX = sumX.toFloat() / tail
                val avgY = sumY.toFloat() / tail
                val centerDist = hypot((avgX - cx) / w, (avgY - cy) / h)
                val compScore = (tail.toFloat() / n.toFloat()) * (1.25f - centerDist)
                if (compScore > bestScore) {
                    bestScore = compScore
                    bestLabel = curLabel
                }
            }
        }
        if (bestLabel == 0) return

        val borderPts = ArrayList<PointF2D>(min(w + h, 1024))
        for (py in 1 until h - 1) {
            val r = py * w
            for (px in 1 until w - 1) {
                val i = r + px
                if (labels[i] != bestLabel) continue
                if (labels[i - 1] != bestLabel || labels[i + 1] != bestLabel ||
                    labels[i - w] != bestLabel || labels[i + w] != bestLabel
                ) {
                    borderPts.add(PointF2D(px.toFloat() / w, py.toFloat() / h))
                }
            }
        }
        if (borderPts.size < 20) return
        val hull = convexHull(borderPts)
        if (hull.size < 4) return
        val quad = simplifyHullToQuad(hull) ?: return
        if (quad.isReasonablePageShape() && quad.area() in 0.14f..0.94f) {
            out.add(DetectionCandidate(quad.orderedAndClamped(), 0f, DetectionStrategy.PAPER_COLOR_MODEL))
        }
    }

    private fun refineQuadToEdges(
        ws: Workspace,
        w: Int,
        h: Int,
        initial: Quad,
        paperModelValid: Boolean
    ): Quad? {
        var current = initial
        val wideRadius = (min(w, h) * 0.14f).roundToInt().coerceIn(10, 38)
        val pass1 = runMagneticEdgePass(
            ws = ws,
            w = w,
            h = h,
            source = current,
            searchRadius = wideRadius,
            samples = 28,
            usePaperTransition = paperModelValid,
            maxCornerShift = 0.16f,
            minShiftFrom = initial
        )
        if (pass1 != null) {
            current = pass1
        }

        val pass2 = runMagneticEdgePass(
            ws = ws,
            w = w,
            h = h,
            source = current,
            searchRadius = 5,
            samples = 30,
            usePaperTransition = paperModelValid,
            maxCornerShift = 0.08f,
            minShiftFrom = initial,
            maxTotalShift = 0.18f,
            subPixel = true
        )
        return pass2 ?: pass1
    }

    private fun runMagneticEdgePass(
        ws: Workspace,
        w: Int,
        h: Int,
        source: Quad,
        searchRadius: Int,
        samples: Int,
        usePaperTransition: Boolean,
        maxCornerShift: Float,
        minShiftFrom: Quad,
        maxTotalShift: Float = 0.20f,
        subPixel: Boolean = false
    ): Quad? {
        val center = source.center()
        val p = source.asList()
        val prob = ws.paperProb
        val fittedLines = ArrayList<Line2D>(4)

        fun samplePaper(fx: Float, fy: Float): Float {
            val ix = fx.roundToInt().coerceIn(0, w - 1)
            val iy = fy.roundToInt().coerceIn(0, h - 1)
            return prob[iy * w + ix]
        }

        fun edgeScoreAt(baseX: Float, baseY: Float, nx: Float, ny: Float, off: Int): Float {
            val px = (baseX + nx * off).roundToInt()
            val py = (baseY + ny * off).roundToInt()
            if (px !in 2 until (w - 3) || py !in 2 until (h - 3)) return -1e6f
            val idx = py * w + px
            val gAlign = abs(ws.gx[idx] * nx + ws.gy[idx] * ny)
            val gradScore = (ws.nms[idx] * 0.55f + gAlign * 0.45f) / 180f

            if (!usePaperTransition) {
                return gradScore - abs(off) * 0.002f
            }

            val inAvg = (
                samplePaper(baseX + nx * (off - 2), baseY + ny * (off - 2)) +
                    samplePaper(baseX + nx * (off - 4), baseY + ny * (off - 4)) +
                    samplePaper(baseX + nx * (off - 6), baseY + ny * (off - 6))
                ) / 3f
            val outAvg = (
                samplePaper(baseX + nx * (off + 2), baseY + ny * (off + 2)) +
                    samplePaper(baseX + nx * (off + 4), baseY + ny * (off + 4)) +
                    samplePaper(baseX + nx * (off + 6), baseY + ny * (off + 6))
                ) / 3f
            val signedTrans = inAvg - outAvg
            val distPenalty = abs(off) * 0.0018f
            return if (subPixel) {
                gradScore * 0.72f + signedTrans * 0.95f - distPenalty
            } else {
                signedTrans * 1.45f + gradScore.coerceAtMost(1.8f) * 0.35f - distPenalty
            }
        }

        val minAcceptableScore = if (usePaperTransition) 0.22f else 0.08f

        for (side in 0..3) {
            val a = p[side]
            val b = p[(side + 1) % 4]
            val dx = (b.x - a.x) * w
            val dy = (b.y - a.y) * h
            val lenPx = hypot(dx, dy).coerceAtLeast(1f)
            var nx = -dy / lenPx
            var ny = dx / lenPx
            val midX = (a.x + b.x) * 0.5f - center.x
            val midY = (a.y + b.y) * 0.5f - center.y
            if (nx * midX + ny * midY < 0f) {
                nx = -nx
                ny = -ny
            }

            val isHorizontal = abs(dx) >= abs(dy)
            val snappedPts = ArrayList<PointF2D>(samples)

            for (k in 2 until samples - 1) {
                val t = k.toFloat() / samples.toFloat()
                val baseX = (a.x + (b.x - a.x) * t) * (w - 1)
                val baseY = (a.y + (b.y - a.y) * t) * (h - 1)

                var bestScore = minAcceptableScore
                var bestOff = 0
                var found = false
                for (off in -searchRadius..searchRadius) {
                    val s = edgeScoreAt(baseX, baseY, nx, ny, off)
                    if (s > bestScore) {
                        bestScore = s
                        bestOff = off
                        found = true
                    }
                }
                if (found) {
                    var refinedOff = bestOff.toFloat()
                    if (subPixel && bestOff in (-searchRadius + 1) until searchRadius) {
                        val sL = edgeScoreAt(baseX, baseY, nx, ny, bestOff - 1)
                        val sC = bestScore
                        val sR = edgeScoreAt(baseX, baseY, nx, ny, bestOff + 1)
                        val denom = (sL - 2f * sC + sR)
                        if (abs(denom) > 1e-4f && sL > -1e5f && sR > -1e5f) {
                            refinedOff = (bestOff + 0.5f * (sL - sR) / denom)
                                .coerceIn((bestOff - 0.5f), (bestOff + 0.5f))
                        }
                    }
                    val sx = (baseX + nx * refinedOff).coerceIn(0f, (w - 1).toFloat()) / (w - 1)
                    val sy = (baseY + ny * refinedOff).coerceIn(0f, (h - 1).toFloat()) / (h - 1)
                    snappedPts.add(PointF2D(sx, sy))
                }
            }

            if (snappedPts.size < 8) return null
            val line = fitRobustLine(snappedPts, isHorizontal = isHorizontal) ?: return null
            fittedLines.add(line)
        }

        val tl = intersectLines(fittedLines[3], fittedLines[0]) ?: return null
        val tr = intersectLines(fittedLines[0], fittedLines[1]) ?: return null
        val br = intersectLines(fittedLines[1], fittedLines[2]) ?: return null
        val bl = intersectLines(fittedLines[2], fittedLines[3]) ?: return null

        if (listOf(tl, tr, br, bl).any { it.x !in -0.06f..1.06f || it.y !in -0.06f..1.06f }) return null
        val candidate = Quad(tl, tr, br, bl).orderedAndClamped()
        if (!candidate.isReasonablePageShape() || candidate.area() !in 0.14f..0.95f) return null
        if (candidate.maxCornerShift(source) > maxCornerShift) return null
        if (candidate.maxCornerShift(minShiftFrom) > maxTotalShift) return null
        return candidate
    }

    private fun measurePaperBoundaryTransition(
        ws: Workspace,
        w: Int,
        h: Int,
        quad: Quad
    ): Float {
        val center = quad.center()
        val p = quad.asList()
        val prob = ws.paperProb
        var sumTrans = 0f
        var count = 0
        for (s in 0..3) {
            val a = p[s]
            val b = p[(s + 1) % 4]
            val dx = (b.x - a.x) * w
            val dy = (b.y - a.y) * h
            val lenPx = hypot(dx, dy).coerceAtLeast(1f)
            var nx = -dy / lenPx
            var ny = dx / lenPx
            val midX = (a.x + b.x) * 0.5f - center.x
            val midY = (a.y + b.y) * 0.5f - center.y
            if (nx * midX + ny * midY < 0f) {
                nx = -nx
                ny = -ny
            }
            for (k in 1..7) {
                val t = k / 8f
                val mx = (a.x + (b.x - a.x) * t) * (w - 1)
                val my = (a.y + (b.y - a.y) * t) * (h - 1)
                val inX = (mx - nx * 4f).roundToInt().coerceIn(0, w - 1)
                val inY = (my - ny * 4f).roundToInt().coerceIn(0, h - 1)
                val outX = (mx + nx * 4f).roundToInt().coerceIn(0, w - 1)
                val outY = (my + ny * 4f).roundToInt().coerceIn(0, h - 1)
                sumTrans += prob[inY * w + inX] - prob[outY * w + outX]
                count++
            }
        }
        return if (count > 0) (sumTrans / count).coerceIn(0f, 1f) else 0f
    }

    private fun deduplicate(candidates: List<DetectionCandidate>, tol: Float): List<DetectionCandidate> {
        val unique = ArrayList<DetectionCandidate>(candidates.size)
        for (cand in candidates) {
            if (unique.none { it.quad.isDuplicateOf(cand.quad, tol) }) {
                unique.add(cand)
            }
        }
        return unique
    }

    private fun computeInteriorEdgeDensity(ws: Workspace, w: Int, h: Int): Float {
        var edgeCnt = 0
        var total = 0
        val y0 = (h * 0.25f).toInt()
        val y1 = (h * 0.75f).toInt()
        val x0 = (w * 0.25f).toInt()
        val x1 = (w * 0.75f).toInt()
        for (py in y0 until y1 step 2) {
            val r = py * w
            for (px in x0 until x1 step 2) {
                total++
                if (ws.edges[r + px].toInt() == 2) edgeCnt++
            }
        }
        return if (total > 0) edgeCnt.toFloat() / total.toFloat() else 0f
    }

    private fun scoreCandidate(
        ws: Workspace,
        w: Int,
        h: Int,
        hasChroma: Boolean,
        quad: Quad,
        strategy: DetectionStrategy,
        interiorTextureDensity: Float,
        paperModelValid: Boolean = false
    ): Float {
        val area = quad.area()
        if (area < 0.12f || area > 0.95f || !quad.isConvex()) return 0f

        val areaScore = when {
            area in 0.18f..0.72f -> 1f
            area in 0.14f..0.18f -> 0.55f + (area - 0.14f) / 0.04f * 0.45f
            area in 0.72f..0.90f -> 1f - (area - 0.72f) / 0.18f * 0.35f
            else -> 0.4f
        }

        val p = quad.asList()
        var supportedSamples = 0
        var totalSamples = 0
        var sideBalanceMin = 1f
        for (s in 0..3) {
            val a = p[s]
            val b = p[(s + 1) % 4]
            var sideHit = 0
            val steps = 20
            for (k in 1 until steps) {
                val t = k.toFloat() / steps.toFloat()
                val px = ((a.x + (b.x - a.x) * t) * (w - 1)).roundToInt().coerceIn(2, w - 3)
                val py = ((a.y + (b.y - a.y) * t) * (h - 1)).roundToInt().coerceIn(2, h - 3)
                var hit = false
                for (dy in -2..2) {
                    val row = (py + dy) * w
                    for (dx in -2..2) {
                        if (ws.edges[row + px + dx].toInt() >= 1) {
                            hit = true
                            break
                        }
                    }
                    if (hit) break
                }
                if (hit) sideHit++
            }
            supportedSamples += sideHit
            totalSamples += (steps - 1)
            val ratio = sideHit.toFloat() / (steps - 1).toFloat()
            if (ratio < sideBalanceMin) sideBalanceMin = ratio
        }
        val edgeSupport = (supportedSamples.toFloat() / max(1, totalSamples).toFloat()).coerceIn(0f, 1f)

        val contrastScore = measureBoundaryContrast(ws, w, h, hasChroma, quad)
        val boundaryQuality = if (paperModelValid) {
            val paperTrans = measurePaperBoundaryTransition(ws, w, h, quad)
            (contrastScore * 0.52f + paperTrans * 0.48f).coerceIn(0f, 1f)
        } else {
            contrastScore
        }

        val rectScore = measureRectangularity(quad)

        val texturePenalty = when {
            interiorTextureDensity > 0.18f && edgeSupport < 0.65f -> 0.40f
            interiorTextureDensity > 0.18f -> ((interiorTextureDensity - 0.14f) * 2.4f).coerceIn(0.20f, 0.48f)
            interiorTextureDensity > 0.12f && edgeSupport < 0.55f -> 0.18f
            else -> 0f
        }

        val topW = p[0].distanceTo(p[1])
        val botW = p[3].distanceTo(p[2])
        val leftH = p[0].distanceTo(p[3])
        val rightH = p[1].distanceTo(p[2])
        val avgW = (topW + botW) * 0.5f
        val avgH = (leftH + rightH) * 0.5f
        val aspect = avgW / avgH.coerceAtLeast(1e-4f)
        val bookAspectBonus = when {
            aspect in 0.63f..0.79f -> 0.065f
            aspect in 0.56f..0.86f -> 0.040f
            aspect in 1.20f..1.72f -> 0.025f
            else -> 0f
        }

        val strategyBonus = when (strategy) {
            DetectionStrategy.PAPER_COLOR_MODEL -> 0.055f
            DetectionStrategy.CONNECTED_COMPONENTS -> 0.04f
            DetectionStrategy.ADAPTIVE_LOCAL_THRESHOLD -> 0.045f
            DetectionStrategy.QUADRANT_FITTING -> 0.03f
            DetectionStrategy.CENTER_RAY_CAST -> 0.02f
            else -> 0f
        }

        val rawScore = 0.21f * areaScore +
            0.32f * edgeSupport +
            0.26f * boundaryQuality +
            0.12f * sideBalanceMin +
            0.09f * rectScore +
            strategyBonus +
            bookAspectBonus -
            texturePenalty

        return rawScore.coerceIn(0f, 1f)
    }

    private fun measureBoundaryContrast(
        ws: Workspace,
        w: Int,
        h: Int,
        hasChroma: Boolean,
        quad: Quad
    ): Float {
        val c = quad.center()
        val p = quad.asList()
        var diffSum = 0f
        var count = 0
        for (s in 0..3) {
            val a = p[s]
            val b = p[(s + 1) % 4]
            for (k in listOf(0.25f, 0.5f, 0.75f)) {
                val mx = a.x + (b.x - a.x) * k
                val my = a.y + (b.y - a.y) * k
                val vx = mx - c.x
                val vy = my - c.y
                val vLen = hypot(vx, vy).coerceAtLeast(1e-4f)
                val nx = vx / vLen * 0.045f
                val ny = vy / vLen * 0.045f

                val inX = ((mx - nx) * (w - 1)).roundToInt().coerceIn(0, w - 1)
                val inY = ((my - ny) * (h - 1)).roundToInt().coerceIn(0, h - 1)
                val outX = ((mx + nx) * (w - 1)).roundToInt().coerceIn(0, w - 1)
                val outY = ((my + ny) * (h - 1)).roundToInt().coerceIn(0, h - 1)

                val iIn = inY * w + inX
                val iOut = outY * w + outX
                var delta = abs(ws.yBlur[iIn] - ws.yBlur[iOut]).toFloat()
                if (hasChroma) {
                    delta += (abs(ws.uBlur[iIn] - ws.uBlur[iOut]) + abs(ws.vBlur[iIn] - ws.vBlur[iOut])) * 0.6f
                }
                diffSum += delta
                count++
            }
        }
        val avgDiff = if (count > 0) diffSum / count else 0f
        return ((avgDiff - 10f) / 70f).coerceIn(0f, 1f)
    }

    private fun measureRectangularity(quad: Quad): Float {
        val p = quad.asList()
        var devSum = 0f
        for (i in 0..3) {
            val prev = p[(i + 3) % 4]
            val cur = p[i]
            val next = p[(i + 1) % 4]
            val vx1 = prev.x - cur.x
            val vy1 = prev.y - cur.y
            val vx2 = next.x - cur.x
            val vy2 = next.y - cur.y
            val d = (hypot(vx1, vy1) * hypot(vx2, vy2)).coerceAtLeast(1e-5f)
            val cosTheta = (vx1 * vx2 + vy1 * vy2) / d
            devSum += abs(cosTheta)
        }
        return (1f - devSum * 0.35f).coerceIn(0f, 1f)
    }

    private data class Line2D(val a: Float, val b: Float, val c: Float)

    private fun fitRobustLine(points: List<PointF2D>, isHorizontal: Boolean): Line2D? {
        if (points.size < 4) return null
        val initial = fitLeastSquares(points, isHorizontal) ?: return null
        val residuals = points.map { pt ->
            val denom = hypot(initial.a, initial.b).coerceAtLeast(1e-5f)
            abs(initial.a * pt.x + initial.b * pt.y + initial.c) / denom
        }
        val sortedRes = residuals.sorted()
        val med = sortedRes[sortedRes.size / 2].coerceAtLeast(0.012f)
        val inliers = points.filterIndexed { idx, _ -> residuals[idx] <= med * 2.5f }
        return if (inliers.size >= 4) fitLeastSquares(inliers, isHorizontal) ?: initial else initial
    }

    private fun fitLeastSquares(points: List<PointF2D>, isHorizontal: Boolean): Line2D? {
        val n = points.size.toFloat()
        if (isHorizontal) {
            var sx = 0f; var sy = 0f; var sxx = 0f; var sxy = 0f
            for (p in points) {
                sx += p.x; sy += p.y; sxx += p.x * p.x; sxy += p.x * p.y
            }
            val denom = n * sxx - sx * sx
            if (abs(denom) < 1e-6f) return null
            val m = (n * sxy - sx * sy) / denom
            val b = (sy - m * sx) / n
            return Line2D(m, -1f, b)
        } else {
            var sy = 0f; var sx = 0f; var syy = 0f; var syx = 0f
            for (p in points) {
                sy += p.y; sx += p.x; syy += p.y * p.y; syx += p.y * p.x
            }
            val denom = n * syy - sy * sy
            if (abs(denom) < 1e-6f) return null
            val m = (n * syx - sy * sx) / denom
            val b = (sx - m * sy) / n
            return Line2D(-1f, m, b)
        }
    }

    private fun intersectLines(l1: Line2D, l2: Line2D): PointF2D? {
        val det = l1.a * l2.b - l2.a * l1.b
        if (abs(det) < 1e-5f) return null
        val x = (l1.b * l2.c - l2.b * l1.c) / det
        val y = (l2.a * l1.c - l1.a * l2.c) / det
        return PointF2D(x, y)
    }

    private fun convexHull(pts: List<PointF2D>): List<PointF2D> {
        val sorted = pts.distinct().sortedWith(compareBy({ it.x }, { it.y }))
        if (sorted.size <= 3) return sorted

        fun cross(o: PointF2D, a: PointF2D, b: PointF2D): Float =
            (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

        val lower = ArrayList<PointF2D>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) {
                lower.removeAt(lower.size - 1)
            }
            lower.add(p)
        }
        val upper = ArrayList<PointF2D>()
        for (i in sorted.lastIndex downTo 0) {
            val p = sorted[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) {
                upper.removeAt(upper.size - 1)
            }
            upper.add(p)
        }
        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        lower.addAll(upper)
        return lower
    }

    private fun simplifyHullToQuad(hull: List<PointF2D>): Quad? {
        if (hull.size < 4) return null
        if (hull.size == 4) return Quad(hull[0], hull[1], hull[2], hull[3]).orderedAndClamped()

        val poly = hull.toMutableList()
        while (poly.size > 4) {
            var removeIdx = 0
            var minTriArea = Float.MAX_VALUE
            val sz = poly.size
            for (i in 0 until sz) {
                val a = poly[(i + sz - 1) % sz]
                val b = poly[i]
                val c = poly[(i + 1) % sz]
                val triArea = abs((b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x))
                if (triArea < minTriArea) {
                    minTriArea = triArea
                    removeIdx = i
                }
            }
            poly.removeAt(removeIdx)
        }
        return Quad(poly[0], poly[1], poly[2], poly[3]).orderedAndClamped()
    }

    companion object {
        const val DEFAULT_MAX_SIDE = 384
        const val DEFAULT_MIN_CONFIDENCE = 0.44f
        private const val CHROMA_EDGE_WEIGHT = 0.65f
        private const val DEDUP_TOLERANCE = 0.02f
        private const val SIG_W = 8
        private const val SIG_H = 8
        private const val SIG_GRID_SIZE = SIG_W * SIG_H
    }
}
