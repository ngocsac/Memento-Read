package com.example.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.Locale

/**
 * Ba màu bút tô sáng (highlight) dành cho trình đọc PDF.
 */
enum class HighlightColor(val hex: String, val colorArgb: Long) {
    YELLOW("#FDE047", 0xFFFDE047),
    BLUE("#7DD3FC", 0xFF7DD3FC),
    PINK("#F9A8D4", 0xFFF9A8D4);

    companion object {
        fun fromHex(hex: String): HighlightColor =
            entries.firstOrNull { it.hex.equals(hex, ignoreCase = true) } ?: YELLOW
    }
}

/**
 * Một nét tô sáng chưa lưu (bản nháp trên bộ nhớ) trước khi người đọc bấm "Lưu".
 */
data class DraftHighlightStroke(
    val color: HighlightColor,
    val points: List<Pair<Float, Float>>,
    val strokeWidthRatio: Float = DEFAULT_STROKE_WIDTH_RATIO
) {
    companion object {
        const val DEFAULT_STROKE_WIDTH_RATIO = 0.032f
    }
}

/**
 * Bộ mã hóa thuần Kotlin cho danh sách tọa độ chuẩn hóa (0f..1f) sang JSON gọn nhẹ,
 * không phụ thuộc `org.json` để có thể kiểm thử trực tiếp trên JVM.
 */
object HighlightPathCodec {
    fun encode(points: List<Pair<Float, Float>>): String {
        if (points.isEmpty()) return "[]"
        val sb = StringBuilder(points.size * 16 + 2)
        sb.append('[')
        points.forEachIndexed { idx, (x, y) ->
            if (idx > 0) sb.append(',')
            val cx = x.coerceIn(0f, 1f)
            val cy = y.coerceIn(0f, 1f)
            sb.append('[')
            sb.append(String.format(Locale.US, "%.4f", cx))
            sb.append(',')
            sb.append(String.format(Locale.US, "%.4f", cy))
            sb.append(']')
        }
        sb.append(']')
        return sb.toString()
    }

    private val pairRegex = Regex("""\[\s*([0-9]+(?:\.[0-9]+)?)\s*,\s*([0-9]+(?:\.[0-9]+)?)\s*]""")

    fun decode(json: String): List<Pair<Float, Float>> {
        if (json.isBlank()) return emptyList()
        return pairRegex.findAll(json).mapNotNull { match ->
            val x = match.groupValues[1].toFloatOrNull() ?: return@mapNotNull null
            val y = match.groupValues[2].toFloatOrNull() ?: return@mapNotNull null
            x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
        }.toList()
    }
}

/**
 * Nét tô sáng (highlight) đã lưu vĩnh viễn cho một trang sách PDF.
 * Một khi đã lưu, ứng dụng không cung cấp thao tác xóa/gỡ lưu theo yêu cầu người dùng
 * (chỉ tự động dọn theo ForeignKey.CASCADE nếu chính trang hoặc cuốn sách bị xóa).
 */
@Entity(
    tableName = "page_highlights",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = BookPageEntity::class,
            parentColumns = ["id"],
            childColumns = ["page_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["book_id"]),
        Index(value = ["page_id"])
    ]
)
data class PageHighlightEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "book_id")
    val bookId: Long,
    @ColumnInfo(name = "page_id")
    val pageId: Long,
    @ColumnInfo(name = "color_hex")
    val colorHex: String,
    @ColumnInfo(name = "points_json")
    val pointsJson: String,
    @ColumnInfo(name = "stroke_width_ratio", defaultValue = "0.032")
    val strokeWidthRatio: Float = DraftHighlightStroke.DEFAULT_STROKE_WIDTH_RATIO,
    @ColumnInfo(name = "created_at", defaultValue = "0")
    val createdAt: Long = System.currentTimeMillis()
)
