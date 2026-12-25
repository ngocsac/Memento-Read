package com.example.ui.state

import com.example.core.scan.Quad
import com.example.data.backup.BackupInspectResult
import com.example.data.backup.BackupSummary
import com.example.data.backup.RestoreSummary
import com.example.data.local.entity.BookPageEntity
import com.example.data.local.entity.BookWithProgress
import com.example.data.local.entity.PageHighlightEntity
import com.example.data.model.BookSource
import com.example.data.model.ReadingStats
import com.example.data.model.ReadingStatus
import com.example.data.model.ScanEnhanceMode
import com.example.data.pdf.ExportMode
import com.example.data.pdf.ExportSummary
import java.io.File

enum class MainTab {
    LIBRARY,
    CONTINUE,
    STATS
}

sealed interface AppDestination {
    data object Home : AppDestination
    data class BookDetail(val bookId: Long) : AppDestination
    data class BookForm(val editingBookId: Long? = null) : AppDestination
    data class BatchCameraScanner(val bookId: Long) : AppDestination
    data class BatchReview(val bookId: Long) : AppDestination
    data class PageScanner(
        val bookId: Long,
        val replacePageId: Long? = null,
        val replacePageNumber: Int? = null
    ) : AppDestination

    data class PdfReader(val bookId: Long, val initialPageId: Long? = null) : AppDestination
    data class DocumentsToPdf(val bookId: Long) : AppDestination
    data class PageList(val bookId: Long) : AppDestination
}

data class BatchPageDraft(
    val id: String,
    val rawFile: File,
    val procFile: File,
    val quad: Quad? = null,
    val rotationDegrees: Int = 0,
    val brightness: Int = 0,
    val contrast: Float = 1f,
    val processedVersion: Int = 0
)

data class BatchScanState(
    val bookId: Long,
    val drafts: List<BatchPageDraft> = emptyList(),
    val enhanceMode: ScanEnhanceMode = ScanEnhanceMode.SHARP_DOC,
    val normalizeA4: Boolean = true,
    val autoFlattenShadowRemoval: Boolean = true,
    val editingDraftId: String? = null,
    val isAutoCapture: Boolean = false,
    val isConverting: Boolean = false,
    val convertedCount: Int = 0
) {
    val totalCount: Int get() = drafts.size
    val editingDraft: BatchPageDraft?
        get() = editingDraftId?.let { target -> drafts.firstOrNull { it.id == target } }
    val editingDraftIndex: Int
        get() = editingDraftId?.let { target -> drafts.indexOfFirst { it.id == target } } ?: -1
}

enum class LibraryFilter {
    ALL,
    READING,
    UNREAD,
    COMPLETED
}

sealed interface LibraryLoadState {
    data object Loading : LibraryLoadState
    data class Error(val messageRes: Int) : LibraryLoadState
    data class Success(val books: List<BookWithProgress>) : LibraryLoadState
}

data class BookFormState(
    val editingBookId: Long? = null,
    val title: String = "",
    val author: String = "",
    val description: String = "",
    val source: BookSource = BookSource.PAPER,
    val readingStatus: ReadingStatus = ReadingStatus.UNREAD,
    val totalPagesText: String = "",
    val currentPageText: String = "1",
    val coverPath: String? = null,
    val titleErrorRes: Int? = null,
    val authorErrorRes: Int? = null,
    val totalPagesErrorRes: Int? = null,
    val currentPageErrorRes: Int? = null,
    val isSaving: Boolean = false
) {
    val isEditMode: Boolean get() = editingBookId != null
}

sealed interface ExportPdfState {
    data object Idle : ExportPdfState
    data class Configuring(
        val bookId: Long,
        val bookTitle: String,
        val totalPages: Int,
        val selectedPageIds: Set<Long>,
        val mode: ExportMode,
        val rangeFromText: String,
        val rangeToText: String,
        val fileNameInput: String,
        val errorMessage: String? = null
    ) : ExportPdfState

    data class Exporting(
        val fileName: String,
        val current: Int,
        val total: Int
    ) : ExportPdfState

    data class Success(val summary: ExportSummary) : ExportPdfState
}

sealed interface BackupUiState {
    data object Idle : BackupUiState
    data class ConfiguringBackup(
        val defaultFileName: String,
        val savedFolderLabel: String? = null,
        val errorMessage: String? = null
    ) : BackupUiState

    data class BackingUp(val statusText: String) : BackupUiState
    data class BackupDone(val summary: BackupSummary) : BackupUiState
    data class ConfirmingRestore(
        val inspectResult: BackupInspectResult,
        val errorMessage: String? = null
    ) : BackupUiState

    data class Restoring(val statusText: String) : BackupUiState
    data class RestoreDone(val summary: RestoreSummary) : BackupUiState
}

data class MementoUiState(
    val loadState: LibraryLoadState = LibraryLoadState.Loading,
    val activeTab: MainTab = MainTab.LIBRARY,
    val destination: AppDestination = AppDestination.Home,
    val libraryFilter: LibraryFilter = LibraryFilter.ALL,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val formState: BookFormState = BookFormState(),
    val bookPendingDeletion: BookWithProgress? = null,
    val pagePendingDeletion: BookPageEntity? = null,
    val pagesPendingBulkDeletion: List<BookPageEntity> = emptyList(),
    val pagePendingReplacement: BookPageEntity? = null,
    val isMultiSelectPages: Boolean = false,
    val selectedPageIds: Set<Long> = emptySet(),
    val stats: ReadingStats = ReadingStats(),
    val totalStorageBytes: Long = 0L,
    val pageCountsByBook: Map<Long, Int> = emptyMap(),
    val activeDetailPages: List<BookPageEntity> = emptyList(),
    val activeDetailHighlights: List<PageHighlightEntity> = emptyList(),
    val isStagingPages: Boolean = false,
    val batchScanState: BatchScanState? = null,
    val exportPdfState: ExportPdfState = ExportPdfState.Idle,
    val backupUiState: BackupUiState = BackupUiState.Idle
) {
    val allBooks: List<BookWithProgress>
        get() = (loadState as? LibraryLoadState.Success)?.books ?: emptyList()

    val filteredBooks: List<BookWithProgress>
        get() {
            val base = when (libraryFilter) {
                LibraryFilter.ALL -> allBooks
                LibraryFilter.READING -> allBooks.filter { it.book.readingStatus == ReadingStatus.READING }
                LibraryFilter.UNREAD -> allBooks.filter { it.book.readingStatus == ReadingStatus.UNREAD }
                LibraryFilter.COMPLETED -> allBooks.filter { it.book.readingStatus == ReadingStatus.COMPLETED }
            }
            val query = searchQuery.trim().lowercase()
            if (query.isEmpty()) return base
            return base.filter { item ->
                item.book.title.lowercase().contains(query) ||
                    item.book.author.lowercase().contains(query)
            }
        }

    val currentlyReadingBooks: List<BookWithProgress>
        get() = allBooks
            .filter { it.book.readingStatus == ReadingStatus.READING }
            .sortedByDescending { it.progress?.updatedAt ?: it.book.updatedAt }

    val readyToStartBooks: List<BookWithProgress>
        get() = allBooks
            .filter { it.book.readingStatus == ReadingStatus.UNREAD }
            .sortedByDescending { it.book.addedAt }

    val selectedDetailBook: BookWithProgress?
        get() {
            val bookId = when (val dest = destination) {
                is AppDestination.BookDetail -> dest.bookId
                is AppDestination.DocumentsToPdf -> dest.bookId
                is AppDestination.PageList -> dest.bookId
                is AppDestination.BatchCameraScanner -> dest.bookId
                is AppDestination.BatchReview -> dest.bookId
                is AppDestination.PageScanner -> dest.bookId
                is AppDestination.PdfReader -> dest.bookId
                else -> return null
            }
            return allBooks.firstOrNull { it.book.id == bookId }
        }
}

sealed interface UiEvent {
    data class ShowMessage(
        val messageRes: Int,
        val formatArg: String? = null,
        val formatIntArg: Int? = null
    ) : UiEvent
}
