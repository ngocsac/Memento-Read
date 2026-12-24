package com.example.data.local.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.local.entity.BookPageEntity
import kotlinx.coroutines.flow.Flow

data class BookPageCountTuple(
    @ColumnInfo(name = "book_id")
    val bookId: Long,
    @ColumnInfo(name = "page_count")
    val pageCount: Int
)

@Dao
interface BookPageDao {

    @Query("SELECT * FROM book_pages WHERE book_id = :bookId ORDER BY page_number ASC")
    fun observePagesForBook(bookId: Long): Flow<List<BookPageEntity>>

    @Query("SELECT * FROM book_pages WHERE book_id = :bookId ORDER BY page_number ASC")
    suspend fun getPagesForBook(bookId: Long): List<BookPageEntity>

    @Query("SELECT * FROM book_pages ORDER BY book_id ASC, page_number ASC")
    suspend fun getAllPages(): List<BookPageEntity>

    @Query("SELECT * FROM book_pages WHERE id = :pageId LIMIT 1")
    suspend fun getPageById(pageId: Long): BookPageEntity?

    @Query("SELECT COUNT(*) FROM book_pages WHERE book_id = :bookId")
    fun observePageCountForBook(bookId: Long): Flow<Int>

    @Query("SELECT book_id, COUNT(*) AS page_count FROM book_pages GROUP BY book_id")
    fun observeAllPageCounts(): Flow<List<BookPageCountTuple>>

    @Query("SELECT COALESCE(MAX(page_number), 0) FROM book_pages WHERE book_id = :bookId")
    suspend fun getMaxPageNumber(bookId: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPage(page: BookPageEntity): Long

    @Update
    suspend fun updatePage(page: BookPageEntity)

    @Query("UPDATE book_pages SET page_number = :newPageNumber WHERE id = :pageId")
    suspend fun updatePageNumber(pageId: Long, newPageNumber: Int)

    @Query(
        """
        UPDATE book_pages
        SET original_scan_path = NULL,
            processed_image_path = :newPdfPath,
            created_at = :createdAt,
            processing_info = :processingInfo
        WHERE id = :pageId
        """
    )
    suspend fun replacePagePdf(
        pageId: Long,
        newPdfPath: String,
        createdAt: Long,
        processingInfo: String
    )

    @Query("DELETE FROM book_pages WHERE id = :pageId")
    suspend fun deletePageById(pageId: Long)

    @Query("DELETE FROM book_pages WHERE id IN (:pageIds)")
    suspend fun deletePagesByIds(pageIds: List<Long>)

    @Query("DELETE FROM book_pages WHERE book_id = :bookId")
    suspend fun deletePagesForBook(bookId: Long)
}
