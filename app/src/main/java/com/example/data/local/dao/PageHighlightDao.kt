package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.data.local.entity.PageHighlightEntity
import kotlinx.coroutines.flow.Flow

/**
 * DAO chỉ hỗ trợ đọc và lưu thêm các nét tô sáng yêu thích (không hỗ trợ xóa/gỡ lưu).
 */
@Dao
interface PageHighlightDao {
    @Query("SELECT * FROM page_highlights WHERE book_id = :bookId ORDER BY created_at ASC, id ASC")
    fun observeHighlightsForBook(bookId: Long): Flow<List<PageHighlightEntity>>

    @Query("SELECT * FROM page_highlights WHERE page_id = :pageId ORDER BY created_at ASC, id ASC")
    suspend fun getHighlightsForPage(pageId: Long): List<PageHighlightEntity>

    @Insert
    suspend fun insertHighlights(highlights: List<PageHighlightEntity>): List<Long>
}
