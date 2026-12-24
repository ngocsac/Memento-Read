package com.example.data.pdf

import android.graphics.Bitmap
import android.graphics.Matrix
import com.example.core.scan.DetectionResult
import com.example.core.scan.DocumentDetector
import com.example.core.scan.PerspectiveWarper
import com.example.core.scan.Quad
import com.example.core.scan.ScanFilter
import com.example.core.scan.YuvFrame
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Cầu nối Android mỏng bao bọc lõi thuần Kotlin (DocumentDetector, PerspectiveWarper).
 */
object DocumentScanEngine {

    const val STATIC_DETECT_MAX_DIM = 480
    const val RAW_DECODE_MAX_DIM = 2400
    const val PREVIEW_MAX_DIM = 1280
    const val RAW_CACHE_JPEG_QUALITY = 88

    private val staticDetector = DocumentDetector()

    fun bitmapToYuv420Scaled(source: Bitmap, maxDim: Int = STATIC_DETECT_MAX_DIM): YuvFrame {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val scale = min(1f, maxDim.toFloat() / max(srcW, srcH).toFloat())
        val rawW = (srcW * scale).roundToInt().coerceAtLeast(32)
        val rawH = (srcH * scale).roundToInt().coerceAtLeast(32)
        val w = if (rawW % 2 == 0) rawW else rawW + 1
        val h = if (rawH % 2 == 0) rawH else rawH + 1

        val scaled = if (w != srcW || h != srcH) {
            Bitmap.createScaledBitmap(source, w, h, true)
        } else {
            source
        }

        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== source) scaled.recycle()

        val yPlane = ByteArray(w * h)
        val uvW = w / 2
        val uvH = h / 2
        val uPlane = ByteArray(uvW * uvH)
        val vPlane = ByteArray(uvW * uvH)

        for (y in 0 until h) {
            val rowOff = y * w
            val uvRowOff = (y / 2) * uvW
            for (x in 0 until w) {
                val c = pixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF

                val yVal = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yPlane[rowOff + x] = yVal.coerceIn(0, 255).toByte()

                if ((x and 1) == 0 && (y and 1) == 0) {
                    val uVal = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val vVal = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    val uvIdx = uvRowOff + (x shr 1)
                    uPlane[uvIdx] = uVal.coerceIn(0, 255).toByte()
                    vPlane[uvIdx] = vVal.coerceIn(0, 255).toByte()
                }
            }
        }

        return YuvFrame(
            width = w,
            height = h,
            yPlane = yPlane,
            yRowStride = w,
            yPixelStride = 1,
            uPlane = uPlane,
            vPlane = vPlane,
            uvRowStride = uvW,
            uvPixelStride = 1,
            rotationDegrees = 0
        )
    }

    fun detectCorners(bitmap: Bitmap): DetectionResult {
        val frame = bitmapToYuv420Scaled(bitmap, STATIC_DETECT_MAX_DIM)
        val workspace = DocumentDetector.Workspace()
        return staticDetector.detect(frame, workspace)
    }

    fun rotateBitmapClockwise(source: Bitmap, degrees: Int): Bitmap {
        val norm = ((degrees % 360) + 360) % 360
        if (norm == 0) return source
        val matrix = Matrix().apply { postRotate(norm.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun toPixelImage(bitmap: Bitmap): PerspectiveWarper.PixelImage {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return PerspectiveWarper.PixelImage(w, h, pixels)
    }

    fun toBitmap(image: PerspectiveWarper.PixelImage): Bitmap {
        val bmp = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(image.pixels, 0, image.width, 0, 0, image.width, image.height)
        return bmp
    }

    fun warpFilterAndWriteJpeg(
        sourceBitmap: Bitmap,
        quad: Quad,
        filter: ScanFilter,
        normalizeA4: Boolean,
        outputFile: File,
        removeShadow: Boolean = true,
        brightness: Int = 0,
        contrast: Float = 1f,
        maxOutputSide: Int = PerspectiveWarper.DEFAULT_MAX_OUTPUT_SIDE
    ): Pair<Int, Int> {
        val srcImage = toPixelImage(sourceBitmap)
        val warped = PerspectiveWarper.warpQuad(
            src = srcImage,
            quad = quad,
            normalizeA4 = normalizeA4,
            maxOutputSide = maxOutputSide
        )
        val filtered = PerspectiveWarper.applyFilter(
            image = warped,
            filter = filter,
            removeShadow = removeShadow,
            brightness = brightness,
            contrast = contrast
        )
        val outBmp = toBitmap(filtered)
        return try {
            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { fos ->
                if (!outBmp.compress(Bitmap.CompressFormat.JPEG, filter.jpegQuality, fos)) {
                    throw IllegalStateException("Không thể nén ảnh trang sách.")
                }
                fos.fd.sync()
            }
            filtered.width to filtered.height
        } finally {
            outBmp.recycle()
        }
    }

    fun warpAndFilterPreview(
        sourceBitmap: Bitmap,
        quad: Quad,
        filter: ScanFilter,
        normalizeA4: Boolean,
        removeShadow: Boolean = true,
        brightness: Int = 0,
        contrast: Float = 1f,
        maxPreviewSide: Int = PREVIEW_MAX_DIM
    ): Bitmap {
        val srcImage = toPixelImage(sourceBitmap)
        val warped = PerspectiveWarper.warpQuad(
            src = srcImage,
            quad = quad,
            normalizeA4 = normalizeA4,
            maxOutputSide = maxPreviewSide
        )
        val filtered = PerspectiveWarper.applyFilter(
            image = warped,
            filter = filter,
            removeShadow = removeShadow,
            brightness = brightness,
            contrast = contrast
        )
        return toBitmap(filtered)
    }
}
