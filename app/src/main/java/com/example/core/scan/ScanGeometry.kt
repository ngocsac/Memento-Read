package com.example.core.scan

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Tọa độ điểm chuẩn hóa [0f..1f] thuần Kotlin (không phụ thuộc Android SDK).
 */
data class PointF2D(val x: Float, val y: Float) {
    fun clamped(): PointF2D = PointF2D(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
    fun distanceTo(other: PointF2D): Float = hypot(x - other.x, y - other.y)
    operator fun plus(other: PointF2D): PointF2D = PointF2D(x + other.x, y + other.y)
    operator fun minus(other: PointF2D): PointF2D = PointF2D(x - other.x, y - other.y)
    operator fun times(scalar: Float): PointF2D = PointF2D(x * scalar, y * scalar)
}

/**
 * Bốn góc trang sách theo thứ tự chiều kim đồng hồ: Trên-Trái, Trên-Phải, Dưới-Phải, Dưới-Trái.
 */
data class Quad(
    val topLeft: PointF2D,
    val topRight: PointF2D,
    val bottomRight: PointF2D,
    val bottomLeft: PointF2D
) {
    fun asList(): List<PointF2D> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    operator fun get(index: Int): PointF2D = when (index) {
        0 -> topLeft
        1 -> topRight
        2 -> bottomRight
        else -> bottomLeft
    }

    fun withCorner(index: Int, point: PointF2D): Quad {
        val c = point.clamped()
        return when (index) {
            0 -> copy(topLeft = c)
            1 -> copy(topRight = c)
            2 -> copy(bottomRight = c)
            3 -> copy(bottomLeft = c)
            else -> this
        }
    }

    fun area(): Float {
        val p0 = topLeft; val p1 = topRight; val p2 = bottomRight; val p3 = bottomLeft
        val s = (p0.x * p1.y - p1.x * p0.y) +
            (p1.x * p2.y - p2.x * p1.y) +
            (p2.x * p3.y - p3.x * p2.y) +
            (p3.x * p0.y - p0.x * p3.y)
        return abs(s) * 0.5f
    }

    fun center(): PointF2D = PointF2D(
        x = (topLeft.x + topRight.x + bottomRight.x + bottomLeft.x) * 0.25f,
        y = (topLeft.y + topRight.y + bottomRight.y + bottomLeft.y) * 0.25f
    )

    fun isConvex(): Boolean {
        val p = asList()
        var pos = false
        var neg = false
        for (i in 0..3) {
            val a = p[i]
            val b = p[(i + 1) % 4]
            val c = p[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (cross > 0.0004f) pos = true
            if (cross < -0.0004f) neg = true
            if (pos && neg) return false
        }
        return true
    }

    fun orderedAndClamped(): Quad {
        val pts = asList().map { it.clamped() }
        val cx = (pts[0].x + pts[1].x + pts[2].x + pts[3].x) * 0.25f
        val cy = (pts[0].y + pts[1].y + pts[2].y + pts[3].y) * 0.25f
        val sortedCw = pts.sortedBy { pt -> kotlin.math.atan2((pt.y - cy).toDouble(), (pt.x - cx).toDouble()) }
        var tlIdx = 0
        var minSum = Float.MAX_VALUE
        for (i in 0..3) {
            val s = sortedCw[i].x + sortedCw[i].y
            if (s < minSum) {
                minSum = s
                tlIdx = i
            }
        }
        val tl = sortedCw[tlIdx]
        val tr = sortedCw[(tlIdx + 1) % 4]
        val br = sortedCw[(tlIdx + 2) % 4]
        val bl = sortedCw[(tlIdx + 3) % 4]
        val candidate = Quad(tl, tr, br, bl)
        return if (candidate.area() < 0.02f) defaultInset() else candidate
    }

    fun maxCornerShift(other: Quad): Float {
        return max(
            max(topLeft.distanceTo(other.topLeft), topRight.distanceTo(other.topRight)),
            max(bottomRight.distanceTo(other.bottomRight), bottomLeft.distanceTo(other.bottomLeft))
        )
    }

    fun avgCornerShift(other: Quad): Float = (
        topLeft.distanceTo(other.topLeft) +
            topRight.distanceTo(other.topRight) +
            bottomRight.distanceTo(other.bottomRight) +
            bottomLeft.distanceTo(other.bottomLeft)
        ) * 0.25f

    fun isDuplicateOf(other: Quad, tolerance: Float): Boolean = maxCornerShift(other) <= tolerance

    fun translated(dx: Float, dy: Float): Quad = Quad(
        topLeft = PointF2D(topLeft.x + dx, topLeft.y + dy).clamped(),
        topRight = PointF2D(topRight.x + dx, topRight.y + dy).clamped(),
        bottomRight = PointF2D(bottomRight.x + dx, bottomRight.y + dy).clamped(),
        bottomLeft = PointF2D(bottomLeft.x + dx, bottomLeft.y + dy).clamped()
    )

    fun lerpTowards(target: Quad, factor: Float): Quad {
        val f = factor.coerceIn(0f, 1f)
        fun mix(a: PointF2D, b: PointF2D) = PointF2D(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
        return Quad(
            mix(topLeft, target.topLeft),
            mix(topRight, target.topRight),
            mix(bottomRight, target.bottomRight),
            mix(bottomLeft, target.bottomLeft)
        ).orderedAndClamped()
    }

    fun rotate90Clockwise(): Quad = Quad(
        topLeft = PointF2D(1f - bottomLeft.y, bottomLeft.x),
        topRight = PointF2D(1f - topLeft.y, topLeft.x),
        bottomRight = PointF2D(1f - topRight.y, topRight.x),
        bottomLeft = PointF2D(1f - bottomRight.y, bottomRight.x)
    ).orderedAndClamped()

    fun isReasonablePageShape(minSideLen: Float = 0.14f, minAngleCosLimit: Float = 0.72f): Boolean {
        if (!isConvex()) return false
        val p = asList()
        for (i in 0..3) {
            val len = p[i].distanceTo(p[(i + 1) % 4])
            if (len < minSideLen) return false
        }
        for (i in 0..3) {
            val prev = p[(i + 3) % 4]
            val cur = p[i]
            val next = p[(i + 1) % 4]
            val vx1 = prev.x - cur.x
            val vy1 = prev.y - cur.y
            val vx2 = next.x - cur.x
            val vy2 = next.y - cur.y
            val denom = (hypot(vx1, vy1) * hypot(vx2, vy2)).coerceAtLeast(1e-5f)
            val cosTheta = (vx1 * vx2 + vy1 * vy2) / denom
            if (abs(cosTheta) > minAngleCosLimit) return false
        }
        val topW = topLeft.distanceTo(topRight)
        val botW = bottomLeft.distanceTo(bottomRight)
        val leftH = topLeft.distanceTo(bottomLeft)
        val rightH = topRight.distanceTo(bottomRight)
        val wRatio = max(topW, botW) / min(topW, botW).coerceAtLeast(1e-4f)
        val hRatio = max(leftH, rightH) / min(leftH, rightH).coerceAtLeast(1e-4f)
        if (wRatio > 2.4f || hRatio > 2.4f) return false
        return true
    }

    companion object {
        fun fullFrame(): Quad = Quad(
            PointF2D(0f, 0f), PointF2D(1f, 0f), PointF2D(1f, 1f), PointF2D(0f, 1f)
        )

        fun defaultInset(margin: Float = 0.04f): Quad = Quad(
            PointF2D(margin, margin),
            PointF2D(1f - margin, margin),
            PointF2D(1f - margin, 1f - margin),
            PointF2D(margin, 1f - margin)
        )
    }
}

/**
 * 6 bộ lọc tài liệu chuẩn kèm hệ số tăng nét dấu phẩy tĩnh (gain / 256) và chất lượng JPEG tối ưu.
 */
enum class ScanFilter(
    val unsharpGainQ8: Int,
    val jpegQuality: Int
) {
    ORIGINAL(unsharpGainQ8 = 0, jpegQuality = 82),
    AUTO_CLEAN(unsharpGainQ8 = 108, jpegQuality = 82),
    ENHANCED(unsharpGainQ8 = 164, jpegQuality = 80),
    SHARP_DOC(unsharpGainQ8 = 236, jpegQuality = 80),
    GRAYSCALE(unsharpGainQ8 = 150, jpegQuality = 80),
    BLACK_WHITE(unsharpGainQ8 = 180, jpegQuality = 76)
}

enum class DetectionStrategy {
    CONNECTED_COMPONENTS,
    PAPER_COLOR_MODEL,
    ADAPTIVE_LOCAL_THRESHOLD,
    ORIENTATION_PROJECTION,
    QUADRANT_FITTING,
    CENTER_RAY_CAST,
    FALLBACK
}

data class DetectionCandidate(
    val quad: Quad,
    val confidence: Float,
    val strategy: DetectionStrategy
)

data class DetectionResult(
    val quad: Quad,
    val confidence: Float,
    val isConfident: Boolean,
    val strategy: DetectionStrategy,
    val shiftX: Float = 0f,
    val shiftY: Float = 0f,
    val lumaSignature: FloatArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DetectionResult) return false
        return quad == other.quad &&
            confidence == other.confidence &&
            isConfident == other.isConfident &&
            strategy == other.strategy
    }

    override fun hashCode(): Int {
        var result = quad.hashCode()
        result = 31 * result + confidence.hashCode()
        result = 31 * result + isConfident.hashCode()
        result = 31 * result + strategy.hashCode()
        return result
    }
}

/**
 * Khung hình YUV_420_888 trừu tượng thuần Kotlin (dễ kiểm thử JVM và dùng trực tiếp từ CameraX).
 */
class YuvFrame(
    val width: Int,
    val height: Int,
    val yPlane: ByteArray,
    val yRowStride: Int,
    val yPixelStride: Int = 1,
    val uPlane: ByteArray? = null,
    val vPlane: ByteArray? = null,
    val uvRowStride: Int = 0,
    val uvPixelStride: Int = 1,
    val rotationDegrees: Int = 0,
    val cropLeft: Int = 0,
    val cropTop: Int = 0,
    val cropWidth: Int = width,
    val cropHeight: Int = height
)
