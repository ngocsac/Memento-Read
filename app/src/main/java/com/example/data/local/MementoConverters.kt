package com.example.data.local

import androidx.room.TypeConverter
import com.example.data.model.BookSource
import com.example.data.model.OcrStatus
import com.example.data.model.ReadingMode
import com.example.data.model.ReadingStatus

/**
 * Bộ chuyển đổi kiểu enum sang chuỗi an toàn cho Room SQLite.
 * Các giá trị OCR_TEXT / EBOOK_TEXT cũ tự động chuyển về SCAN_IMAGE để bảo toàn dữ liệu trên máy.
 */
class MementoConverters {

    @TypeConverter
    fun fromBookSource(value: BookSource): String = value.name

    @TypeConverter
    fun toBookSource(value: String): BookSource =
        BookSource.entries.firstOrNull { it.name == value } ?: BookSource.OTHER

    @TypeConverter
    fun fromReadingStatus(value: ReadingStatus): String = value.name

    @TypeConverter
    fun toReadingStatus(value: String): ReadingStatus =
        ReadingStatus.entries.firstOrNull { it.name == value } ?: ReadingStatus.UNREAD

    @TypeConverter
    fun fromOcrStatus(value: OcrStatus): String = value.name

    @TypeConverter
    fun toOcrStatus(value: String): OcrStatus =
        OcrStatus.entries.firstOrNull { it.name == value } ?: OcrStatus.NONE

    @TypeConverter
    fun fromReadingMode(value: ReadingMode): String = value.name

    @TypeConverter
    fun toReadingMode(value: String): ReadingMode = when (value) {
        "OCR_TEXT", "EBOOK_TEXT", "SCAN_IMAGE" -> ReadingMode.SCAN_IMAGE
        else -> ReadingMode.SCAN_IMAGE
    }
}
