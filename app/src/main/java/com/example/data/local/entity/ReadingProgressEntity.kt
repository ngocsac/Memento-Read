package com.example.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import com.example.data.model.ReadingMode

@Entity(
    tableName = "reading_progress",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class ReadingProgressEntity(
    @PrimaryKey
    @ColumnInfo(name = "book_id")
    val bookId: Long,
    @ColumnInfo(name = "current_page")
    val currentPage: Int = 1,
    @ColumnInfo(name = "reading_mode")
    val readingMode: ReadingMode = ReadingMode.SCAN_IMAGE,
    @ColumnInfo(name = "scroll_position")
    val scrollPosition: Float = 0f,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
