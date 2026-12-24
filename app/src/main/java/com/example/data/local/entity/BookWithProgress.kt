package com.example.data.local.entity

import androidx.room.Embedded
import androidx.room.Relation

data class BookWithProgress(
    @Embedded
    val book: BookEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "book_id"
    )
    val progress: ReadingProgressEntity?
)
