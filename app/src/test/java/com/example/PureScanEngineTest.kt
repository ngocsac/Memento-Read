package com.example

import com.example.core.pdf.FastPdfWriter
import com.example.core.pdf.MergePageSource
import com.example.core.scan.DetectionResult
import com.example.core.scan.DetectionStrategy
import com.example.core.scan.DocumentDetector
import com.example.core.scan.LiveQuadStabilizer
import com.example.core.scan.PerspectiveWarper
import com.example.core.scan.PointF2D
import com.example.core.scan.Quad
import com.example.core.scan.ScanFilter
import com.example.core.scan.YuvFrame
import com.example.data.local.entity.BookPageEntity
import com.example.data.local.entity.HighlightColor
import com.example.data.local.entity.HighlightPathCodec
import com.example.data.pdf.PdfExporter
import com.example.ui.screens.PageClusterHelper
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PureScanEngineTest {

    // ---------- Helper builders ----------

    private fun buildIvoryPageFrame(
        width: Int = 240,
        height: Int = 320,
        rowStridePadding: Int = 16,
        rotationDegrees: Int = 0,
        chromaOnly: Boolean = false
    ): YuvFrame {
        val yStride = width + rowStridePadding
        val yPlane = ByteArray(yStride * height)
        val uvW = width / 2
        val uvH = height / 2
        val uPlane = ByteArray(uvW * uvH)
        val vPlane = ByteArray(uvW * uvH)

        val bgY = if (chromaOnly) 150 else 44
        val pageY = if (chromaOnly) 150 else 232
        val bgU = if (chromaOnly) 85 else 108
        val bgV = if (chromaOnly) 170 else 148
        val pageU = if (chromaOnly) 152 else 124
        val pageV = if (chromaOnly) 105 else 132

        val x0 = (width * 0.16f).toInt()
        val x1 = (width * 0.84f).toInt()
        val y0 = (height * 0.14f).toInt()
        val y1 = (height * 0.86f).toInt()

        for (y in 0 until height) {
            val rOff = y * yStride
            for (x in 0 until width) {
                val inside = x in x0..x1 && y in y0..y1
                yPlane[rOff + x] = (if (inside) pageY else bgY).toByte()
            }
        }
        for (uy in 0 until uvH) {
            val sy = uy * 2
            for (ux in 0 until uvW) {
                val sx = ux * 2
                val inside = sx in x0..x1 && sy in y0..y1
                val idx = uy * uvW + ux
                uPlane[idx] = (if (inside) pageU else bgU).toByte()
                vPlane[idx] = (if (inside) pageV else bgV).toByte()
            }
        }

        return YuvFrame(
            width = width,
            height = height,
            yPlane = yPlane,
            yRowStride = yStride,
            yPixelStride = 1,
            uPlane = uPlane,
            vPlane = vPlane,
            uvRowStride = uvW,
            uvPixelStride = 1,
            rotationDegrees = rotationDegrees
        )
    }

    private fun buildSyntheticJpeg(
        marker: Int = 0xC0,
        width: Int,
        height: Int,
        components: Int,
        payloadBytes: ByteArray = byteArrayOf(0x01, 0x02, 0x03, 0x04)
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        baos.write(0xFF)
        baos.write(0xD8)
        baos.write(0xFF)
        baos.write(0xE0)
        baos.write(0x00)
        baos.write(0x04)
        baos.write(0xAA)
        baos.write(0xBB)
        val segLen = 8 + components * 3
        baos.write(0xFF)
        baos.write(marker)
        baos.write((segLen shr 8) and 0xFF)
        baos.write(segLen and 0xFF)
        baos.write(8)
        baos.write((height shr 8) and 0xFF)
        baos.write(height and 0xFF)
        baos.write((width shr 8) and 0xFF)
        baos.write(width and 0xFF)
        baos.write(components)
        for (c in 1..components) {
            baos.write(c)
            baos.write(0x11)
            baos.write(0x00)
        }
        baos.write(0xFF)
        baos.write(0xDA)
        baos.write(0x00)
        baos.write(0x02)
        baos.write(payloadBytes)
        baos.write(0xFF)
        baos.write(0xD9)
        return baos.toByteArray()
    }

    // ---------- 1. DocumentDetector tests ----------

    @Test
    fun `document detector finds ivory page at 0 and 90 deg rotation reusing workspace`() {
        val detector = DocumentDetector()
        val workspace = DocumentDetector.Workspace()

        val frame0 = buildIvoryPageFrame(rotationDegrees = 0)
        val res0 = detector.detect(frame0, workspace)
        assertTrue("Expected confident detection at 0 deg (got ${res0.confidence})", res0.isConfident)
        assertTrue(res0.confidence >= DocumentDetector.DEFAULT_MIN_CONFIDENCE)
        assertTrue(res0.quad.isConvex())
        assertTrue("Expected area in 0.18..0.72, got ${res0.quad.area()}", res0.quad.area() in 0.18f..0.72f)
        val reusedBuf = workspace.yBlur

        val frame90 = buildIvoryPageFrame(rotationDegrees = 90)
        val res90 = detector.detect(frame90, workspace)
        assertTrue("Expected confident detection at 90 deg (got ${res90.confidence})", res90.isConfident)
        assertTrue(res90.quad.isConvex())
        assertTrue("Workspace buffer should be reused without reallocation", workspace.yBlur === reusedBuf)
    }

    @Test
    fun `document detector handles chroma contrast page on equal-luma surface`() {
        val detector = DocumentDetector()
        val workspace = DocumentDetector.Workspace()
        val frame = buildIvoryPageFrame(chromaOnly = true)
        val res = detector.detect(frame, workspace)
        assertTrue("Expected chroma-assisted detection, got conf=${res.confidence}", res.isConfident)
        assertTrue(res.quad.area() in 0.18f..0.72f)
    }

    @Test
    fun `document detector rejects tiny frames and high-frequency uniform texture`() {
        val detector = DocumentDetector()
        val tiny = YuvFrame(16, 16, ByteArray(256), 16)
        assertFalse(detector.detect(tiny).isConfident)

        val w = 200
        val h = 200
        val yPlane = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val cell = ((x / 8) + (y / 8)) % 2
                yPlane[y * w + x] = (if (cell == 0) 40 else 210).toByte()
            }
        }
        val textureFrame = YuvFrame(w, h, yPlane, w)
        val res = detector.detect(textureFrame)
        assertTrue("Texture confidence should stay below confident lock or low", res.confidence < 0.72f)
    }

    @Test
    fun `document detector locks onto shadowed book page and snaps corners tightly`() {
        val w = 240
        val h = 320
        val yPlane = ByteArray(w * h)
        val x0 = 36
        val x1 = 204
        val y0 = 40
        val y1 = 280

        for (y in 0 until h) {
            for (x in 0 until w) {
                val inside = x in x0..x1 && y in y0..y1
                val lum = if (inside) {
                    val shadowDrop = ((x - x0) * 62) / (x1 - x0) + ((y - y0) * 56) / (y1 - y0)
                    val isText = (y in 80..240 && y % 20 in 0..2 && x in 56..184)
                    if (isText) 28 else (240 - shadowDrop)
                } else {
                    44
                }
                yPlane[y * w + x] = lum.coerceIn(0, 255).toByte()
            }
        }

        val detector = DocumentDetector()
        val workspace = DocumentDetector.Workspace()
        val res = detector.detect(YuvFrame(w, h, yPlane, w), workspace)
        assertTrue("Expected confident lock on shadowed book page, got conf=${res.confidence}", res.isConfident)

        val expTL = PointF2D(x0.toFloat() / w, y0.toFloat() / h)
        val expTR = PointF2D(x1.toFloat() / w, y0.toFloat() / h)
        val expBR = PointF2D(x1.toFloat() / w, y1.toFloat() / h)
        val expBL = PointF2D(x0.toFloat() / w, y1.toFloat() / h)

        assertTrue("TL corner should snap tightly, got ${res.quad.topLeft}", res.quad.topLeft.distanceTo(expTL) < 0.06f)
        assertTrue("TR corner should snap tightly, got ${res.quad.topRight}", res.quad.topRight.distanceTo(expTR) < 0.06f)
        assertTrue("BR corner should snap tightly, got ${res.quad.bottomRight}", res.quad.bottomRight.distanceTo(expBR) < 0.06f)
        assertTrue("BL corner should snap tightly, got ${res.quad.bottomLeft}", res.quad.bottomLeft.distanceTo(expBL) < 0.06f)
    }

    @Test
    fun `sharp doc with removeShadow produces pure white background while disabled keeps natural shading`() {
        val w = 160
        val h = 160
        val px = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val shadedPaper = 228 - ((x + y) * 76) / (w + h)
                val isText = (y in 36..124 && y % 22 in 0..2 && x in 24..136)
                val v = if (isText) 24 else shadedPaper
                px[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        val img = PerspectiveWarper.PixelImage(w, h, px)

        val whiteCleaned = PerspectiveWarper.applyFilter(img, ScanFilter.SHARP_DOC, removeShadow = true)
        val pureWhiteRatioOn = whiteCleaned.pixels.count { c -> (c and 0xFFFFFF) == 0xFFFFFF }.toFloat() / whiteCleaned.pixels.size
        assertTrue("SHARP_DOC with shadow removal must produce pure #FFFFFF background, got $pureWhiteRatioOn", pureWhiteRatioOn > 0.70f)

        val uncleaned = PerspectiveWarper.applyFilter(img, ScanFilter.SHARP_DOC, removeShadow = false)
        val pureWhiteRatioOff = uncleaned.pixels.count { c -> (c and 0xFFFFFF) == 0xFFFFFF }.toFloat() / uncleaned.pixels.size
        assertTrue("Disabling shadow removal should keep shaded paper tones, got off=$pureWhiteRatioOff vs on=$pureWhiteRatioOn", pureWhiteRatioOff < 0.25f)
    }

    @Test
    fun `optional brightness and contrast adjust pixels cleanly without altering defaults`() {
        val w = 32
        val h = 32
        val px = IntArray(w * h) { (0xFF shl 24) or (120 shl 16) or (120 shl 8) or 120 }
        val img = PerspectiveWarper.PixelImage(w, h, px)

        val defaultOut = PerspectiveWarper.applyFilter(img, ScanFilter.ORIGINAL, brightness = 0, contrast = 1f)
        assertTrue(defaultOut.pixels.contentEquals(img.pixels))

        val brighter = PerspectiveWarper.applyFilter(img, ScanFilter.ORIGINAL, brightness = 40, contrast = 1f)
        assertEquals(160, brighter.pixels[0] and 0xFF)

        val higherContrast = PerspectiveWarper.applyFilter(img, ScanFilter.ORIGINAL, brightness = 0, contrast = 1.5f)
        val valContrast = higherContrast.pixels[0] and 0xFF
        assertTrue("Expected contrast change from 120, got $valContrast", valContrast != 120)
    }

    @Test
    fun `document detector respects cropRect so live overlay matches cropped preview viewport`() {
        val fullW = 320
        val fullH = 320
        val yPlane = ByteArray(fullW * fullH) { 42 }
        val cropLeft = 40
        val cropWidth = 240
        val pageLeft = 80
        val pageRight = 240
        val pageTop = 48
        val pageBot = 272

        for (y in pageTop..pageBot) {
            for (x in pageLeft..pageRight) {
                yPlane[y * fullW + x] = 236.toByte()
            }
        }
        val frame = YuvFrame(
            width = fullW,
            height = fullH,
            yPlane = yPlane,
            yRowStride = fullW,
            cropLeft = cropLeft,
            cropTop = 0,
            cropWidth = cropWidth,
            cropHeight = fullH
        )
        val res = DocumentDetector().detect(frame, DocumentDetector.Workspace())
        assertTrue("Expected confident lock inside cropRect, got conf=${res.confidence}", res.isConfident)
        assertEquals(0.1667f, res.quad.topLeft.x, 0.04f)
        assertEquals(0.8333f, res.quad.topRight.x, 0.04f)
        assertEquals(0.15f, res.quad.topLeft.y, 0.04f)
        assertEquals(0.85f, res.quad.bottomRight.y, 0.04f)
    }

    @Test
    fun `magnetic edge detector snaps tightly to portrait A4 book page despite inner text lines and wood grain`() {
        val w = 240
        val h = 320
        val yPlane = ByteArray(w * h)
        val uvW = w / 2
        val uvH = h / 2
        val uPlane = ByteArray(uvW * uvH)
        val vPlane = ByteArray(uvW * uvH)

        val x0 = 46
        val x1 = 194
        val y0 = 56
        val y1 = 265

        for (y in 0 until h) {
            for (x in 0 until w) {
                val inside = x in x0..x1 && y in y0..y1
                val lum = if (inside) {
                    val isInnerFrame = (x in (x0 + 14)..(x1 - 14) && (y == y0 + 16 || y == y1 - 16)) ||
                        (y in (y0 + 16)..(y1 - 16) && (x == x0 + 14 || x == x1 - 14))
                    val isTextLine = y in (y0 + 30)..(y1 - 30) && y % 16 in 0..2 && x in (x0 + 22)..(x1 - 22)
                    if (isInnerFrame || isTextLine) 32 else 234
                } else {
                    66 + ((x * 5 + (y / 3) * 11) % 34)
                }
                yPlane[y * w + x] = lum.coerceIn(0, 255).toByte()
            }
        }
        for (uy in 0 until uvH) {
            val sy = uy * 2
            for (ux in 0 until uvW) {
                val sx = ux * 2
                val inside = sx in x0..x1 && sy in y0..y1
                val idx = uy * uvW + ux
                uPlane[idx] = (if (inside) 125 else 104).toByte()
                vPlane[idx] = (if (inside) 131 else 152).toByte()
            }
        }

        val detector = DocumentDetector()
        val res = detector.detect(
            YuvFrame(w, h, yPlane, w, 1, uPlane, vPlane, uvW, 1, 0),
            DocumentDetector.Workspace()
        )
        assertTrue("Expected confident magnetic lock on portrait A4 page, got conf=${res.confidence}", res.isConfident)

        val expTL = PointF2D(x0.toFloat() / w, y0.toFloat() / h)
        val expTR = PointF2D(x1.toFloat() / w, y0.toFloat() / h)
        val expBR = PointF2D(x1.toFloat() / w, y1.toFloat() / h)
        val expBL = PointF2D(x0.toFloat() / w, y1.toFloat() / h)

        assertTrue("TL corner drift too large: ${res.quad.topLeft} vs $expTL", res.quad.topLeft.distanceTo(expTL) < 0.04f)
        assertTrue("TR corner drift too large: ${res.quad.topRight} vs $expTR", res.quad.topRight.distanceTo(expTR) < 0.04f)
        assertTrue("BR corner drift too large: ${res.quad.bottomRight} vs $expBR", res.quad.bottomRight.distanceTo(expBR) < 0.04f)
        assertTrue("BL corner drift too large: ${res.quad.bottomLeft} vs $expBL", res.quad.bottomLeft.distanceTo(expBL) < 0.04f)
    }

    @Test
    fun `illumination balancing recovers faded glare text and deep shadow text while keeping white background`() {
        val w = 200
        val h = 160
        val px = IntArray(w * h)
        val glareTextCoords = ArrayList<Int>()
        val faintGlareTextCoords = ArrayList<Int>()
        val shadowTextCoords = ArrayList<Int>()
        val glarePaperCoords = ArrayList<Int>()

        for (y in 0 until h) {
            for (x in 0 until w) {
                val paper = when {
                    x <= 76 -> 252
                    x >= 124 -> 105
                    else -> {
                        val u = (x - 76).toFloat() / (124 - 76).toFloat()
                        val s = u * u * (3f - 2f * u)
                        (252f - s * 147f).toInt()
                    }
                }
                val isText = y in 28..132 && y % 20 in 0..2 && x in 18..182
                val isFaintZone = x in 20..50 && y in 28..68
                val lum = if (isText) {
                    when {
                        isFaintZone -> 220
                        x <= 76 -> 205
                        x >= 124 -> 22
                        else -> {
                            val u = (x - 76).toFloat() / (124 - 76).toFloat()
                            (205f - u * 183f).toInt()
                        }
                    }
                } else {
                    paper
                }
                val idx = y * w + x
                px[idx] = (0xFF shl 24) or (lum shl 16) or (lum shl 8) or lum
                if (isText && isFaintZone && y % 20 == 1) faintGlareTextCoords.add(idx)
                if (isText && x in 52..74 && y % 20 == 1) glareTextCoords.add(idx)
                if (isText && x in 128..176 && y % 20 == 1) shadowTextCoords.add(idx)
                if (!isText && x in 24..72 && y in 28..132 && y % 20 in 8..14) glarePaperCoords.add(idx)
            }
        }
        val img = PerspectiveWarper.PixelImage(w, h, px)

        for (filter in listOf(
            ScanFilter.SHARP_DOC,
            ScanFilter.AUTO_CLEAN,
            ScanFilter.ENHANCED,
            ScanFilter.GRAYSCALE,
            ScanFilter.BLACK_WHITE
        )) {
            val out = PerspectiveWarper.applyFilter(img, filter, removeShadow = true)
            val whiteRatio = out.pixels.count { c ->
                ((c shr 16) and 0xFF) >= 245 && ((c shr 8) and 0xFF) >= 245 && (c and 0xFF) >= 245
            }.toFloat() / out.pixels.size
            assertTrue("Filter $filter should keep crisp white paper (>0.65), got $whiteRatio", whiteRatio > 0.65f)

            val avgGlareText = glareTextCoords.map { out.pixels[it] and 0xFF }.average()
            val avgFaintGlareText = faintGlareTextCoords.map { out.pixels[it] and 0xFF }.average()
            val avgShadowText = shadowTextCoords.map { out.pixels[it] and 0xFF }.average()
            val avgGlarePaper = glarePaperCoords.map { out.pixels[it] and 0xFF }.average()

            val maxGlareText = if (filter == ScanFilter.ENHANCED) 130.0 else 110.0
            assertTrue(
                "Filter $filter erased glare text! avgGlareText=$avgGlareText (expected < $maxGlareText)",
                avgGlareText < maxGlareText
            )
            assertTrue(
                "Filter $filter erased ultra-faint glare text! avgFaintGlareText=$avgFaintGlareText (expected < 140.0)",
                avgFaintGlareText < 140.0
            )
            assertTrue(
                "Filter $filter lost shadow text! avgShadowText=$avgShadowText (expected < 70.0)",
                avgShadowText < 70.0
            )
            assertTrue(
                "Filter $filter darkened blank glare paper! avgGlarePaper=$avgGlarePaper (expected >= 245.0)",
                avgGlarePaper >= 245.0
            )
        }
    }

    @Test
    fun `parallel warp and filter handle large multi-band images without seams or artifacts`() {
        val w = 360
        val h = 480
        val px = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val shade = 240 - ((x + y) * 70) / (w + h)
                val isText = y in 60..420 && y % 24 in 0..2 && x in 48..312
                val v = if (isText) 28 else shade
                px[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        val src = PerspectiveWarper.PixelImage(w, h, px)
        val quad = Quad(
            PointF2D(0.06f, 0.05f),
            PointF2D(0.94f, 0.07f),
            PointF2D(0.92f, 0.95f),
            PointF2D(0.08f, 0.93f)
        )
        val warped = PerspectiveWarper.warpQuad(src, quad, normalizeA4 = true, maxOutputSide = 640)
        assertEquals(640, warped.height)
        assertEquals(PerspectiveWarper.A4_RATIO, warped.height.toFloat() / warped.width.toFloat(), 0.02f)

        val cleaned = PerspectiveWarper.applyFilter(warped, ScanFilter.SHARP_DOC, removeShadow = true)
        val whiteRatio = cleaned.pixels.count { (it and 0xFFFFFF) == 0xFFFFFF }.toFloat() / cleaned.pixels.size
        val darkRatio = cleaned.pixels.count { (it and 0xFF) < 60 }.toFloat() / cleaned.pixels.size
        assertTrue("Expected crisp white paper > 0.70, got $whiteRatio", whiteRatio > 0.70f)
        assertTrue("Expected readable dark text strokes > 0.05, got $darkRatio", darkRatio > 0.05f)
    }

    // ---------- 2. LiveQuadStabilizer tests ----------

    @Test
    fun `stabilizer transitions across SEARCHING ACQUIRING LOCKED HOLDING and triggers steady capture at 15 30 60 fps`() {
        val qBase = Quad(
            PointF2D(0.15f, 0.12f),
            PointF2D(0.85f, 0.12f),
            PointF2D(0.85f, 0.88f),
            PointF2D(0.15f, 0.88f)
        )
        val detGood = DetectionResult(
            qBase,
            confidence = 0.86f,
            isConfident = true,
            strategy = DetectionStrategy.CONNECTED_COMPONENTS
        )
        val detMiss = DetectionResult(
            Quad.defaultInset(),
            confidence = 0.2f,
            isConfident = false,
            strategy = DetectionStrategy.FALLBACK
        )

        for (stepMs in listOf(67L, 33L, 16L)) {
            val stab = LiveQuadStabilizer(targetSteadyMs = 650L, cooldownMs = 1_800L)
            var t = 1_000L
            var captureTime = -1L
            for (frame in 0 until 80) {
                val state = stab.update(detGood, t, autoCaptureEnabled = true)
                if (state.shouldAutoCapture) {
                    captureTime = t - 1_000L
                    break
                }
                t += stepMs
            }
            assertTrue("Expected capture near 650ms (+1 acquire frame) for step=$stepMs, got $captureTime", captureTime in 640L..760L)
        }

        val stab = LiveQuadStabilizer(targetSteadyMs = 650L, cooldownMs = 1_800L)
        val s0 = stab.update(detMiss, 0L, autoCaptureEnabled = true)
        assertEquals(LiveQuadStabilizer.StabilizerPhase.SEARCHING, s0.phase)

        val s1 = stab.update(detGood, 33L, autoCaptureEnabled = true)
        assertEquals(LiveQuadStabilizer.StabilizerPhase.ACQUIRING, s1.phase)

        var lockedState = s1
        var now = 66L
        repeat(10) {
            lockedState = stab.update(detGood, now, autoCaptureEnabled = true)
            now += 33L
        }
        assertEquals(LiveQuadStabilizer.StabilizerPhase.LOCKED, lockedState.phase)

        repeat(6) {
            val h = stab.update(detMiss, now, autoCaptureEnabled = true)
            assertEquals(LiveQuadStabilizer.StabilizerPhase.HOLDING, h.phase)
            assertNotNull(h.displayQuad)
            now += 33L
        }
        val dropped = stab.update(detMiss, now, autoCaptureEnabled = true)
        assertEquals(LiveQuadStabilizer.StabilizerPhase.SEARCHING, dropped.phase)
        assertNull(dropped.displayQuad)
    }

    @Test
    fun `stabilizer enforces outlier clamping switch confirmation frames and cooldown`() {
        val qA = Quad(
            PointF2D(0.10f, 0.10f), PointF2D(0.80f, 0.10f),
            PointF2D(0.80f, 0.80f), PointF2D(0.10f, 0.80f)
        )
        val qB = Quad(
            PointF2D(0.28f, 0.28f), PointF2D(0.95f, 0.28f),
            PointF2D(0.95f, 0.95f), PointF2D(0.28f, 0.95f)
        )

        val stab = LiveQuadStabilizer(requiredSwitchFrames = 3)
        stab.update(
            DetectionResult(qA, 0.80f, true, DetectionStrategy.CONNECTED_COMPONENTS),
            nowMs = 100L,
            autoCaptureEnabled = true
        )

        val qOutlier = qA.withCorner(1, PointF2D(0.98f, 0.02f))
        val clamped = stab.update(
            DetectionResult(qOutlier, 0.80f, true, DetectionStrategy.CONNECTED_COMPONENTS),
            nowMs = 133L,
            autoCaptureEnabled = true
        )
        assertTrue(
            "Outlier corner jump must be clamped",
            clamped.displayQuad!!.topRight.distanceTo(qA.topRight) <= 0.07f
        )

        val detB = DetectionResult(
            qB, 0.70f, true, DetectionStrategy.QUADRANT_FITTING
        )
        val sw1 = stab.update(detB, 166L, true)
        assertEquals(LiveQuadStabilizer.StabilizerPhase.HOLDING, sw1.phase)
        val sw2 = stab.update(detB, 200L, true)
        assertEquals(LiveQuadStabilizer.StabilizerPhase.HOLDING, sw2.phase)
        val sw3 = stab.update(detB, 233L, true)
        assertEquals(LiveQuadStabilizer.StabilizerPhase.ACQUIRING, sw3.phase)
        assertTrue(sw3.displayQuad!!.avgCornerShift(qB) < 0.01f)

        val detStrongMovingA = DetectionResult(
            qA, 0.85f, true, DetectionStrategy.CONNECTED_COMPONENTS,
            shiftX = 0.12f, shiftY = 0f
        )
        val ms1 = stab.update(detStrongMovingA, 266L, true)
        assertEquals(LiveQuadStabilizer.StabilizerPhase.HOLDING, ms1.phase)
        val ms2 = stab.update(detStrongMovingA, 300L, true)
        assertEquals(LiveQuadStabilizer.StabilizerPhase.ACQUIRING, ms2.phase)

        stab.markManualCapture(300L)
        val inCd = stab.update(detStrongMovingA, 600L, true)
        assertTrue(inCd.isInCooldown)
        assertFalse(inCd.shouldAutoCapture)
    }

    // ---------- 3. PerspectiveWarper & filters tests ----------

    @Test
    fun `homography maps output corners accurately and computeOutputSize honors A4 ratio`() {
        val quad = Quad(
            PointF2D(0.12f, 0.10f),
            PointF2D(0.86f, 0.14f),
            PointF2D(0.92f, 0.90f),
            PointF2D(0.08f, 0.86f)
        )
        val srcW = 1000
        val srcH = 1400
        val (dstW, dstH) = PerspectiveWarper.computeOutputSize(srcW, srcH, quad, normalizeA4 = true, maxOutputSide = 2000)
        assertEquals(2000, dstH)
        assertEquals(PerspectiveWarper.A4_RATIO, dstH.toFloat() / dstW.toFloat(), 0.01f)

        val landscapeQuad = Quad(
            PointF2D(0.05f, 0.25f), PointF2D(0.95f, 0.25f),
            PointF2D(0.95f, 0.75f), PointF2D(0.05f, 0.75f)
        )
        val (lw, lh) = PerspectiveWarper.computeOutputSize(1600, 1000, landscapeQuad, normalizeA4 = true, maxOutputSide = 2000)
        assertEquals(2000, lw)
        assertEquals(PerspectiveWarper.A4_RATIO, lw.toFloat() / lh.toFloat(), 0.01f)

        val h = PerspectiveWarper.solveHomography(dstW, dstH, quad, srcW, srcH)
        assertNotNull(h)
        h!!
        fun project(u: Double, v: Double): Pair<Double, Double> {
            val den = h[6] * u + h[7] * v + h[8]
            return ((h[0] * u + h[1] * v + h[2]) / den) to ((h[3] * u + h[4] * v + h[5]) / den)
        }
        val (tlx, tly) = project(0.0, 0.0)
        assertEquals((quad.topLeft.x * (srcW - 1)).toDouble(), tlx, 0.05)
        assertEquals((quad.topLeft.y * (srcH - 1)).toDouble(), tly, 0.05)
        val (brx, bry) = project((dstW - 1).toDouble(), (dstH - 1).toDouble())
        assertEquals((quad.bottomRight.x * (srcW - 1)).toDouble(), brx, 0.05)
        assertEquals((quad.bottomRight.y * (srcH - 1)).toDouble(), bry, 0.05)
    }

    @Test
    fun `filter specs match exact gains and shadow removal cleans all 6 modes`() {
        assertEquals(0, ScanFilter.ORIGINAL.unsharpGainQ8)
        assertEquals(82, ScanFilter.ORIGINAL.jpegQuality)
        assertEquals(108, ScanFilter.AUTO_CLEAN.unsharpGainQ8)
        assertEquals(82, ScanFilter.AUTO_CLEAN.jpegQuality)
        assertEquals(164, ScanFilter.ENHANCED.unsharpGainQ8)
        assertEquals(80, ScanFilter.ENHANCED.jpegQuality)
        assertEquals(236, ScanFilter.SHARP_DOC.unsharpGainQ8)
        assertEquals(80, ScanFilter.SHARP_DOC.jpegQuality)
        assertEquals(150, ScanFilter.GRAYSCALE.unsharpGainQ8)
        assertEquals(80, ScanFilter.GRAYSCALE.jpegQuality)
        assertEquals(180, ScanFilter.BLACK_WHITE.unsharpGainQ8)
        assertEquals(76, ScanFilter.BLACK_WHITE.jpegQuality)

        val w = 160
        val h = 160
        val px = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val shade = 240 - ((x + y) * 90) / (w + h)
                val isText = (y in 30..130 && y % 20 in 0..2 && x in 20..140)
                val v = if (isText) 25 else shade
                px[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        val src = PerspectiveWarper.PixelImage(w, h, px)

        val darkLum = IntArray(w * h) { 5 }
        val bgDark = PerspectiveWarper.estimateSeparablePaperBackground(darkLum, w, h)
        assertTrue(bgDark.all { it >= PerspectiveWarper.MIN_PAPER_BG })

        val orig = PerspectiveWarper.applyFilter(src, ScanFilter.ORIGINAL)
        assertTrue(orig.pixels.contentEquals(src.pixels))

        for (filter in listOf(ScanFilter.AUTO_CLEAN, ScanFilter.ENHANCED, ScanFilter.SHARP_DOC, ScanFilter.GRAYSCALE, ScanFilter.BLACK_WHITE)) {
            val res = PerspectiveWarper.applyFilter(src, filter)
            val whiteCount = res.pixels.count { c ->
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                r >= 245 && g >= 245 && b >= 245
            }
            val ratio = whiteCount.toFloat() / res.pixels.size.toFloat()
            assertTrue("Filter $filter should whiten shaded paper, got $ratio", ratio > 0.65f)

            if (filter == ScanFilter.BLACK_WHITE) {
                assertTrue(
                    "BLACK_WHITE must only emit 0 or 255",
                    res.pixels.all { c ->
                        val r = (c shr 16) and 0xFF
                        val g = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        (r == 0 || r == 255) && r == g && g == b
                    }
                )
            }
            if (filter == ScanFilter.GRAYSCALE || filter == ScanFilter.SHARP_DOC) {
                assertTrue(
                    "Filter $filter must output grayscale R==G==B",
                    res.pixels.all { c ->
                        val r = (c shr 16) and 0xFF
                        val g = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        r == g && g == b
                    }
                )
            }
        }
    }

    // ---------- 4. FastPdfWriter & Export tests ----------

    @Test
    fun `fast pdf writer parses SOF headers computes A4 layout and writes valid multi-page xref PDF`() {
        val rgbJpeg = buildSyntheticJpeg(marker = 0xC0, width = 1200, height = 1600, components = 3)
        val grayJpeg = buildSyntheticJpeg(marker = 0xC2, width = 1600, height = 1000, components = 1)

        val rgbInfo = FastPdfWriter.parseJpegHeader(rgbJpeg)
        assertNotNull(rgbInfo)
        assertEquals(1200, rgbInfo!!.width)
        assertEquals(1600, rgbInfo.height)
        assertEquals(3, rgbInfo.components)

        val grayInfo = FastPdfWriter.parseJpegHeader(grayJpeg)
        assertNotNull(grayInfo)
        assertEquals(1600, grayInfo!!.width)
        assertEquals(1000, grayInfo.height)
        assertEquals(1, grayInfo.components)

        assertNull(FastPdfWriter.parseJpegHeader(byteArrayOf(1, 2, 3, 4, 5)))

        val a4Portrait = FastPdfWriter.computePageLayout(1200, 1600, normalizeA4 = true)
        assertEquals(FastPdfWriter.A4_SHORT_PT, a4Portrait.pageW, 0.01f)
        assertEquals(FastPdfWriter.A4_LONG_PT, a4Portrait.pageH, 0.01f)

        val a4Landscape = FastPdfWriter.computePageLayout(1600, 1000, normalizeA4 = true)
        assertEquals(FastPdfWriter.A4_LONG_PT, a4Landscape.pageW, 0.01f)
        assertEquals(FastPdfWriter.A4_SHORT_PT, a4Landscape.pageH, 0.01f)

        val free = FastPdfWriter.computePageLayout(1200, 1600, normalizeA4 = false)
        assertEquals(FastPdfWriter.A4_LONG_PT, free.pageH, 0.01f)
        assertEquals(0f, free.offsetX, 0.001f)

        val tmpDir = java.nio.file.Files.createTempDirectory("fast_pdf_test").toFile()
        try {
            val f1 = File(tmpDir, "p1.jpg").apply { writeBytes(rgbJpeg) }
            val f2 = File(tmpDir, "p2.jpg").apply { writeBytes(grayJpeg) }
            val outPdf = File(tmpDir, "book.pdf")

            val written = FastPdfWriter.writeJpegFiles(listOf(f1, f2), outPdf, normalizeA4 = true)
            val pdfBytes = outPdf.readBytes()
            assertEquals(written, pdfBytes.size.toLong())

            val latin = String(pdfBytes, StandardCharsets.ISO_8859_1)
            assertTrue(latin.startsWith("%PDF-1.4\n"))
            assertTrue(latin.contains("/Count 2"))
            assertTrue(latin.contains("/Filter /DCTDecode"))
            assertTrue(latin.contains("/ColorSpace /DeviceRGB"))
            assertTrue(latin.contains("/ColorSpace /DeviceGray"))
            assertTrue(latin.trimEnd().endsWith("%%EOF"))

            val startXrefMatch = Regex("startxref\\n(\\d+)\\n%%EOF").find(latin)
            assertNotNull(startXrefMatch)
            val xrefOffset = startXrefMatch!!.groupValues[1].toInt()
            assertTrue(
                "startxref must point directly to xref header",
                latin.substring(xrefOffset).startsWith("xref\n0 9\n")
            )

            val entryRegex = Regex("(\\d{10}) 00000 n ")
            val objOffsets = entryRegex.findAll(latin.substring(xrefOffset)).map { it.groupValues[1].toInt() }.toList()
            assertEquals(8, objOffsets.size)
            for ((idx, off) in objOffsets.withIndex()) {
                val objId = idx + 1
                assertTrue(
                    "Object $objId offset $off must point to '$objId 0 obj'",
                    latin.substring(off).startsWith("$objId 0 obj\n")
                )
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `fast pdf writer zero-loss merges 10 single-page PDFs with mixed page sizes`() {
        val tmpDir = java.nio.file.Files.createTempDirectory("fast_pdf_merge_test").toFile()
        try {
            val refs = ArrayList<MergePageSource>()
            val progressEvents = ArrayList<Pair<Int, Int>>()

            for (i in 1..10) {
                val isLandscape = (i % 3 == 0)
                val w = if (isLandscape) 1600 else 1000
                val h = if (isLandscape) 1000 else 1400
                val comps = if (i % 2 == 0) 1 else 3
                val jpg = File(tmpDir, "src_$i.jpg").apply {
                    writeBytes(buildSyntheticJpeg(width = w, height = h, components = comps, payloadBytes = byteArrayOf(i.toByte(), 2, 3, 4)))
                }
                val singlePdf = File(tmpDir, "page_$i.pdf")
                FastPdfWriter.writeSingleJpegFile(jpg, singlePdf, normalizeA4 = (i % 2 == 0))
                val ref = FastPdfWriter.inspectSingleJpegPdf(singlePdf)
                assertNotNull("Expected inspectSingleJpegPdf to succeed for page $i", ref)
                refs.add(MergePageSource.EmbeddedPdfStream(ref!!))
            }

            val mergedPdf = File(tmpDir, "merged_10.pdf")
            mergedPdf.outputStream().use { os ->
                FastPdfWriter.writeMergedPages(
                    pages = refs,
                    outputStream = os,
                    onProgress = { cur, tot -> progressEvents.add(cur to tot) }
                )
            }

            assertTrue(FastPdfWriter.hasValidPdfStructure(mergedPdf))
            assertEquals(10, progressEvents.size)
            assertEquals(10 to 10, progressEvents.last())

            val latin = String(mergedPdf.readBytes(), StandardCharsets.ISO_8859_1)
            assertTrue(latin.contains("/Count 10"))
            assertTrue("Expected portrait MediaBox", latin.contains("/MediaBox [0 0 595.28 841.89]"))
            assertTrue("Expected landscape MediaBox", latin.contains("/MediaBox [0 0 841.89 595.28]"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `pdf exporter sanitizes file names and validates page ranges`() {
        assertEquals("Sách hay Tập 1.pdf", PdfExporter.sanitizeFileName("Sách/hay:Tập*1?"))
        assertEquals("fallback.pdf", PdfExporter.sanitizeFileName("   :::   ", fallback = "fallback"))
        assertEquals("abc.pdf", PdfExporter.sanitizeFileName("abc.PDF"))

        assertEquals(3..7, PdfExporter.validatePageRange("3", "7", 10).getOrNull())
        assertTrue(PdfExporter.validatePageRange("8", "3", 10).isFailure)
        assertTrue(PdfExporter.validatePageRange("0", "5", 10).isFailure)
        assertTrue(PdfExporter.validatePageRange("1", "11", 10).isFailure)
    }

    @Test
    fun `page cluster helper splits 260 pages into 6 clusters and filters accurately`() {
        assertTrue(PageClusterHelper.buildClusters(0).isEmpty())

        val clusters = PageClusterHelper.buildClusters(totalPages = 260, clusterSize = 50)
        assertEquals(6, clusters.size)
        assertEquals(1..50, clusters[0].startPage..clusters[0].endPage)
        assertEquals(51..100, clusters[1].startPage..clusters[1].endPage)
        assertEquals(251..260, clusters[5].startPage..clusters[5].endPage)

        val pages = (1..260).map { p ->
            BookPageEntity(
                id = p.toLong(),
                bookId = 1L,
                pageNumber = p,
                originalScanPath = null,
                processedImagePath = "/tmp/p$p.pdf"
            )
        }
        assertEquals(260, PageClusterHelper.filterPagesByCluster(pages, null).size)

        val lastClusterPages = PageClusterHelper.filterPagesByCluster(pages, clusters[5])
        assertEquals(10, lastClusterPages.size)
        assertEquals(251, lastClusterPages.first().pageNumber)
        assertEquals(260, lastClusterPages.last().pageNumber)
    }

    @Test
    fun `highlight path codec encodes decodes clamps and parses color hex safely`() {
        val rawPoints = listOf(-0.2f to 0.35f, 0.5f to 0.36f, 1.4f to 0.38f)
        val encoded = HighlightPathCodec.encode(rawPoints)
        val decoded = HighlightPathCodec.decode(encoded)
        assertEquals(3, decoded.size)
        assertEquals(0f, decoded[0].first, 0.001f)
        assertEquals(0.35f, decoded[0].second, 0.001f)
        assertEquals(0.5f, decoded[1].first, 0.001f)
        assertEquals(1f, decoded[2].first, 0.001f)
        assertTrue(HighlightPathCodec.decode("").isEmpty())
        assertTrue(HighlightPathCodec.decode("broken").isEmpty())

        assertEquals(HighlightColor.YELLOW, HighlightColor.fromHex("#FDE047"))
        assertEquals(HighlightColor.BLUE, HighlightColor.fromHex("#7dd3fc"))
        assertEquals(HighlightColor.PINK, HighlightColor.fromHex("#F9A8D4"))
        assertEquals(HighlightColor.YELLOW, HighlightColor.fromHex("#000000"))
    }
}
