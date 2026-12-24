package com.example.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.data.model.OcrStatus

/**
 * Thực thể từng trang sách số hóa PDF.
 *
 * Bảo toàn toàn bộ cột lược đồ v1 (original_scan_path, processed_image_path, ocr_text, ocr_status)
 * và bổ sung created_at + processing_info qua Room MIGRATION_1_2 không phá hủy dữ liệu.
 * Trong đó processed_image_path lưu đường dẫn tệp PDF chính thức của trang.
 */
@Entity(
    tableName = "book_pages",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["book_id"]),
        Index(value = ["book_id", "page_number"], unique = true)
    ]
)
data class BookPageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "book_id")
    val bookId: Long,
    @ColumnInfo(name = "page_number")
    val pageNumber: Int,
    @ColumnInfo(name = "original_scan_path")
    val originalScanPath: String? = null,
    @ColumnInfo(name = "processed_image_path")
    val processedImagePath: String? = null,
    @ColumnInfo(name = "ocr_text")
    val ocrText: String = "",
    @ColumnInfo(name = "ocr_status")
    val ocrStatus: OcrStatus = OcrStatus.NONE,
    @ColumnInfo(name = "created_at", defaultValue = "0")
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "processing_info", defaultValue = "")
    val processingInfo: String = ""
)
