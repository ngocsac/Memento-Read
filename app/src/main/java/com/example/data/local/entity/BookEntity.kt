package com.example.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.data.model.BookSource
import com.example.data.model.ReadingStatus

@Entity(
    tableName = "books",
    indices = [
        Index(value = ["reading_status"]),
        Index(value = ["added_at"]),
        Index(value = ["updated_at"])
    ]
)
data class BookEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val title: String,
    val author: String,
    val description: String = "",
    @ColumnInfo(name = "cover_path")
    val coverPath: String? = null,
    val source: BookSource = BookSource.PAPER,
    @ColumnInfo(name = "reading_status")
    val readingStatus: ReadingStatus = ReadingStatus.UNREAD,
    @ColumnInfo(name = "total_pages")
    val totalPages: Int = 0,
    @ColumnInfo(name = "added_at")
    val addedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "completed_at")
    val completedAt: Long? = null
)
