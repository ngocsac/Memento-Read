package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.local.entity.BookEntity
import com.example.data.local.entity.BookWithProgress
import com.example.data.model.ReadingStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface BookDao {

    @Transaction
    @Query("SELECT * FROM books ORDER BY updated_at DESC, added_at DESC")
    fun observeAllBooksWithProgress(): Flow<List<BookWithProgress>>

    @Transaction
    @Query("SELECT * FROM books WHERE id = :bookId LIMIT 1")
    fun observeBookWithProgressById(bookId: Long): Flow<BookWithProgress?>

    @Transaction
    @Query(
        """
        SELECT * FROM books
        WHERE reading_status = :status
        ORDER BY updated_at DESC
        """
    )
    fun observeBooksByStatus(status: ReadingStatus): Flow<List<BookWithProgress>>

    @Query("SELECT * FROM books ORDER BY id ASC")
    suspend fun getAllBooks(): List<BookEntity>

    @Query("SELECT * FROM books WHERE id = :bookId LIMIT 1")
    suspend fun getBookById(bookId: Long): BookEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertBook(book: BookEntity): Long

    @Update
    suspend fun updateBook(book: BookEntity)

    @Query("UPDATE books SET cover_path = :coverPath, updated_at = :updatedAt WHERE id = :bookId")
    suspend fun updateBookCover(bookId: Long, coverPath: String?, updatedAt: Long)

    @Delete
    suspend fun deleteBook(book: BookEntity)

    @Query("DELETE FROM books WHERE id = :bookId")
    suspend fun deleteBookById(bookId: Long)
}
