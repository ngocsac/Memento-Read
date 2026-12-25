package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.MementoDatabase
import com.example.data.local.dao.BookDao
import com.example.data.local.dao.BookPageDao
import com.example.data.local.dao.PageHighlightDao
import com.example.data.local.dao.ReadingProgressDao
import com.example.data.local.entity.BookEntity
import com.example.data.local.entity.BookPageEntity
import com.example.data.local.entity.BookWithProgress
import com.example.data.local.entity.DraftHighlightStroke
import com.example.data.local.entity.HighlightPathCodec
import com.example.data.local.entity.PageHighlightEntity
import com.example.data.local.entity.ReadingProgressEntity
import com.example.data.model.BookSource
import com.example.data.model.OcrStatus
import com.example.data.model.ReadingMode
import com.example.data.model.ReadingStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Đường dẫn hiệu lực của trang sách: ưu tiên tệp PDF đã xử lý, tương thích ngược ảnh cũ nếu có.
 */
fun BookPageEntity.effectiveFilePath(): String? =
    processedImagePath?.takeIf { it.isNotBlank() } ?: originalScanPath?.takeIf { it.isNotBlank() }

fun BookPageEntity.isPdfPage(): Boolean =
    effectiveFilePath()?.endsWith(".pdf", ignoreCase = true) == true

interface BookRepository {
    fun observeAllBooks(): Flow<List<BookWithProgress>>
    fun observeBookById(bookId: Long): Flow<BookWithProgress?>
    fun observePageCount(bookId: Long): Flow<Int>
    fun observeAllPageCounts(): Flow<Map<Long, Int>>
    fun observePages(bookId: Long): Flow<List<BookPageEntity>>
    suspend fun getPagesForBook(bookId: Long): List<BookPageEntity>

    suspend fun addBook(
        title: String,
        author: String,
        description: String,
        source: BookSource,
        readingStatus: ReadingStatus,
        totalPages: Int,
        initialPage: Int,
        coverPath: String? = null
    ): Long

    suspend fun updateBook(
        bookId: Long,
        title: String,
        author: String,
        description: String,
        source: BookSource,
        readingStatus: ReadingStatus,
        totalPages: Int,
        currentPage: Int
    )

    suspend fun updateBookCover(bookId: Long, coverPath: String?): String?
    suspend fun updateReadingStatus(bookId: Long, newStatus: ReadingStatus)
    suspend fun updateCurrentPage(bookId: Long, page: Int)
    suspend fun deleteBook(bookId: Long)

    // Quản lý các trang sách PDF đã xử lý
    suspend fun addPdfPage(bookId: Long, pdfPath: String, processingInfo: String = ""): Long
    suspend fun replacePdfPage(
        bookId: Long,
        pageId: Long,
        newPdfPath: String,
        processingInfo: String = ""
    ): List<String>

    suspend fun deletePageAndRenumber(bookId: Long, pageId: Long): List<String>
    suspend fun deletePagesAndRenumber(bookId: Long, pageIds: List<Long>): List<String>
    suspend fun movePage(bookId: Long, pageId: Long, direction: Int): Boolean

    // Tô sáng (highlight) yêu thích — chỉ hỗ trợ lưu thêm, không có xóa/gỡ lưu
    fun observeHighlightsForBook(bookId: Long): Flow<List<PageHighlightEntity>>
    suspend fun savePageHighlights(
        bookId: Long,
        pageId: Long,
        drafts: List<DraftHighlightStroke>
    ): Int
}

/**
 * Triển khai Repository hoàn toàn offline với Room SQLite.
 */
class OfflineBookRepository(
    private val database: MementoDatabase,
    private val bookDao: BookDao = database.bookDao(),
    private val bookPageDao: BookPageDao = database.bookPageDao(),
    private val readingProgressDao: ReadingProgressDao = database.readingProgressDao(),
    private val pageHighlightDao: PageHighlightDao = database.pageHighlightDao(),
    private val clock: () -> Long = System::currentTimeMillis
) : BookRepository {

    override fun observeAllBooks(): Flow<List<BookWithProgress>> =
        bookDao.observeAllBooksWithProgress()

    override fun observeBookById(bookId: Long): Flow<BookWithProgress?> =
        bookDao.observeBookWithProgressById(bookId)

    override fun observePageCount(bookId: Long): Flow<Int> =
        bookPageDao.observePageCountForBook(bookId)

    override fun observeAllPageCounts(): Flow<Map<Long, Int>> =
        bookPageDao.observeAllPageCounts().map { rows ->
            rows.associate { it.bookId to it.pageCount }
        }

    override fun observePages(bookId: Long): Flow<List<BookPageEntity>> =
        bookPageDao.observePagesForBook(bookId)

    override suspend fun getPagesForBook(bookId: Long): List<BookPageEntity> =
        bookPageDao.getPagesForBook(bookId)

    override suspend fun addBook(
        title: String,
        author: String,
        description: String,
        source: BookSource,
        readingStatus: ReadingStatus,
        totalPages: Int,
        initialPage: Int,
        coverPath: String?
    ): Long {
        val now = clock()
        val safeTotal = totalPages.coerceAtLeast(0)
        val safePage = normalizePage(initialPage, safeTotal)

        return database.withTransaction {
            val entity = BookEntity(
                title = title.trim(),
                author = author.trim(),
                description = description.trim(),
                coverPath = coverPath?.takeIf { it.isNotBlank() },
                source = source,
                readingStatus = readingStatus,
                totalPages = safeTotal,
                addedAt = now,
                updatedAt = now,
                completedAt = if (readingStatus == ReadingStatus.COMPLETED) now else null
            )
            val newId = bookDao.insertBook(entity)
            readingProgressDao.upsertProgress(
                ReadingProgressEntity(
                    bookId = newId,
                    currentPage = safePage,
                    readingMode = ReadingMode.SCAN_IMAGE,
                    scrollPosition = computeScrollRatio(safePage, safeTotal),
                    updatedAt = now
                )
            )
            newId
        }
    }

    override suspend fun updateBook(
        bookId: Long,
        title: String,
        author: String,
        description: String,
        source: BookSource,
        readingStatus: ReadingStatus,
        totalPages: Int,
        currentPage: Int
    ) {
        val now = clock()
        val safeTotal = totalPages.coerceAtLeast(0)
        val safePage = normalizePage(currentPage, safeTotal)

        database.withTransaction {
            val existing = bookDao.getBookById(bookId) ?: return@withTransaction
            val completedAt = when (readingStatus) {
                ReadingStatus.COMPLETED -> existing.completedAt ?: now
                else -> null
            }
            bookDao.updateBook(
                existing.copy(
                    title = title.trim(),
                    author = author.trim(),
                    description = description.trim(),
                    source = source,
                    readingStatus = readingStatus,
                    totalPages = safeTotal,
                    updatedAt = now,
                    completedAt = completedAt
                )
            )

            val updatedProgress = ReadingProgressEntity(
                bookId = bookId,
                currentPage = safePage,
                readingMode = ReadingMode.SCAN_IMAGE,
                scrollPosition = computeScrollRatio(safePage, safeTotal),
                updatedAt = now
            )
            readingProgressDao.upsertProgress(updatedProgress)
        }
    }

    override suspend fun updateBookCover(bookId: Long, coverPath: String?): String? {
        val now = clock()
        return database.withTransaction {
            val existing = bookDao.getBookById(bookId) ?: return@withTransaction null
            val oldCover = existing.coverPath?.takeIf { it.isNotBlank() && it != coverPath }
            bookDao.updateBookCover(
                bookId = bookId,
                coverPath = coverPath?.takeIf { it.isNotBlank() },
                updatedAt = now
            )
            oldCover
        }
    }

    override suspend fun updateReadingStatus(bookId: Long, newStatus: ReadingStatus) {
        val now = clock()
        database.withTransaction {
            val existing = bookDao.getBookById(bookId) ?: return@withTransaction
            val completedAt = when (newStatus) {
                ReadingStatus.COMPLETED -> existing.completedAt ?: now
                else -> null
            }
            bookDao.updateBook(
                existing.copy(
                    readingStatus = newStatus,
                    updatedAt = now,
                    completedAt = completedAt
                )
            )
            val existingProgress = readingProgressDao.getProgress(bookId)
            val page = when {
                newStatus == ReadingStatus.COMPLETED && existing.totalPages > 0 -> existing.totalPages
                existingProgress != null -> normalizePage(existingProgress.currentPage, existing.totalPages)
                else -> 1
            }
            readingProgressDao.upsertProgress(
                ReadingProgressEntity(
                    bookId = bookId,
                    currentPage = page,
                    readingMode = ReadingMode.SCAN_IMAGE,
                    scrollPosition = computeScrollRatio(page, existing.totalPages),
                    updatedAt = now
                )
            )
        }
    }

    override suspend fun updateCurrentPage(bookId: Long, page: Int) {
        val now = clock()
        database.withTransaction {
            val existing = bookDao.getBookById(bookId) ?: return@withTransaction
            val safePage = normalizePage(page, existing.totalPages)
            readingProgressDao.upsertProgress(
                ReadingProgressEntity(
                    bookId = bookId,
                    currentPage = safePage,
                    readingMode = ReadingMode.SCAN_IMAGE,
                    scrollPosition = computeScrollRatio(safePage, existing.totalPages),
                    updatedAt = now
                )
            )
            val nextStatus = if (existing.readingStatus == ReadingStatus.UNREAD && safePage > 1) {
                ReadingStatus.READING
            } else {
                existing.readingStatus
            }
            bookDao.updateBook(
                existing.copy(
                    readingStatus = nextStatus,
                    updatedAt = now
                )
            )
        }
    }

    override suspend fun deleteBook(bookId: Long) {
        bookDao.deleteBookById(bookId)
    }

    override suspend fun addPdfPage(
        bookId: Long,
        pdfPath: String,
        processingInfo: String
    ): Long {
        val now = clock()
        return database.withTransaction {
            val existingBook = bookDao.getBookById(bookId) ?: return@withTransaction 0L
            val nextPageNumber = bookPageDao.getMaxPageNumber(bookId) + 1
            val insertedId = bookPageDao.upsertPage(
                BookPageEntity(
                    bookId = bookId,
                    pageNumber = nextPageNumber,
                    originalScanPath = null,
                    processedImagePath = pdfPath,
                    ocrText = "",
                    ocrStatus = OcrStatus.NONE,
                    createdAt = now,
                    processingInfo = processingInfo
                )
            )
            bookDao.updateBook(existingBook.copy(updatedAt = now))
            insertedId
        }
    }

    override suspend fun replacePdfPage(
        bookId: Long,
        pageId: Long,
        newPdfPath: String,
        processingInfo: String
    ): List<String> {
        val now = clock()
        return database.withTransaction {
            val existingPage = bookPageDao.getPageById(pageId) ?: return@withTransaction emptyList()
            if (existingPage.bookId != bookId) return@withTransaction emptyList()
            val oldFiles = listOfNotNull(
                existingPage.originalScanPath?.takeIf { it.isNotBlank() && it != newPdfPath },
                existingPage.processedImagePath?.takeIf { it.isNotBlank() && it != newPdfPath }
            ).distinct()

            bookPageDao.replacePagePdf(
                pageId = pageId,
                newPdfPath = newPdfPath,
                createdAt = now,
                processingInfo = processingInfo
            )
            val existingBook = bookDao.getBookById(bookId)
            if (existingBook != null) {
                bookDao.updateBook(existingBook.copy(updatedAt = now))
            }
            oldFiles
        }
    }

    override suspend fun deletePageAndRenumber(bookId: Long, pageId: Long): List<String> =
        deletePagesAndRenumber(bookId, listOf(pageId))

    override suspend fun deletePagesAndRenumber(bookId: Long, pageIds: List<Long>): List<String> {
        val uniqueIds = pageIds.distinct()
        if (uniqueIds.isEmpty()) return emptyList()
        val now = clock()
        return database.withTransaction {
            val targets = bookPageDao.getPagesForBook(bookId).filter { it.id in uniqueIds }
            if (targets.isEmpty()) return@withTransaction emptyList()

            val filesToDelete = targets.flatMap { target ->
                listOfNotNull(
                    target.originalScanPath?.takeIf { it.isNotBlank() },
                    target.processedImagePath?.takeIf { it.isNotBlank() }
                )
            }.distinct()

            bookPageDao.deletePagesByIds(targets.map { it.id })

            val remaining = bookPageDao.getPagesForBook(bookId)
            remaining.forEachIndexed { index, page ->
                val expectedNumber = index + 1
                if (page.pageNumber != expectedNumber) {
                    bookPageDao.updatePageNumber(page.id, expectedNumber)
                }
            }

            val existingBook = bookDao.getBookById(bookId)
            if (existingBook != null) {
                bookDao.updateBook(existingBook.copy(updatedAt = now))
                val progress = readingProgressDao.getProgress(bookId)
                if (progress != null && remaining.isNotEmpty() && progress.currentPage > remaining.size) {
                    readingProgressDao.upsertProgress(
                        progress.copy(
                            currentPage = remaining.size,
                            scrollPosition = computeScrollRatio(remaining.size, existingBook.totalPages),
                            updatedAt = now
                        )
                    )
                }
            }

            filesToDelete
        }
    }

    override suspend fun movePage(bookId: Long, pageId: Long, direction: Int): Boolean {
        if (direction == 0) return false
        val now = clock()
        return database.withTransaction {
            val pages = bookPageDao.getPagesForBook(bookId)
            val currentIndex = pages.indexOfFirst { it.id == pageId }
            if (currentIndex == -1) return@withTransaction false
            val targetIndex = currentIndex + if (direction > 0) 1 else -1
            if (targetIndex !in pages.indices) return@withTransaction false

            val currentPage = pages[currentIndex]
            val swapPage = pages[targetIndex]

            bookPageDao.updatePageNumber(currentPage.id, TEMP_PAGE_NUMBER)
            bookPageDao.updatePageNumber(swapPage.id, currentPage.pageNumber)
            bookPageDao.updatePageNumber(currentPage.id, swapPage.pageNumber)

            val existingBook = bookDao.getBookById(bookId)
            if (existingBook != null) {
                bookDao.updateBook(existingBook.copy(updatedAt = now))
            }
            true
        }
    }

    override fun observeHighlightsForBook(bookId: Long): Flow<List<PageHighlightEntity>> =
        pageHighlightDao.observeHighlightsForBook(bookId)

    override suspend fun savePageHighlights(
        bookId: Long,
        pageId: Long,
        drafts: List<DraftHighlightStroke>
    ): Int {
        val validDrafts = drafts.filter { it.points.isNotEmpty() }
        if (validDrafts.isEmpty()) return 0
        val now = clock()
        val entities = validDrafts.map { draft ->
            PageHighlightEntity(
                bookId = bookId,
                pageId = pageId,
                colorHex = draft.color.hex,
                pointsJson = HighlightPathCodec.encode(draft.points),
                strokeWidthRatio = draft.strokeWidthRatio,
                createdAt = now
            )
        }
        return pageHighlightDao.insertHighlights(entities).size
    }

    private fun normalizePage(page: Int, totalPages: Int): Int {
        val clampedMin = page.coerceAtLeast(1)
        return if (totalPages > 0) clampedMin.coerceAtMost(totalPages) else clampedMin
    }

    private fun computeScrollRatio(currentPage: Int, totalPages: Int): Float {
        if (totalPages <= 0) return 0f
        return (currentPage.toFloat() / totalPages.toFloat()).coerceIn(0f, 1f)
    }

    companion object {
        private const val TEMP_PAGE_NUMBER = -1
    }
}
