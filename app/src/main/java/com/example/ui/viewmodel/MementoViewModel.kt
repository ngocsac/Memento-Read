package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.core.scan.Quad
import com.example.data.backup.LocalBackupManager
import com.example.data.local.entity.BookPageEntity
import com.example.data.local.entity.BookWithProgress
import com.example.data.local.entity.DraftHighlightStroke
import com.example.data.model.BookSource
import com.example.data.model.ReadingStats
import com.example.data.model.ReadingStatus
import com.example.data.model.ScanEnhanceMode
import com.example.data.pdf.CompactPdfWriter
import com.example.data.pdf.ExportMode
import com.example.data.pdf.PdfExporter
import com.example.data.repository.BookRepository
import com.example.data.storage.InMemoryScannerPreferences
import com.example.data.storage.PageImageStorage
import com.example.data.storage.ScannerConfig
import com.example.data.storage.ScannerPreferences
import com.example.data.storage.toScanFilter
import com.example.ui.components.MAX_MULTI_PICK_PAGES
import com.example.ui.state.AppDestination
import com.example.ui.state.BackupUiState
import com.example.ui.state.BatchPageDraft
import com.example.ui.state.BatchScanState
import com.example.ui.state.BookFormState
import com.example.ui.state.ExportPdfState
import com.example.ui.state.LibraryFilter
import com.example.ui.state.LibraryLoadState
import com.example.ui.state.MainTab
import com.example.ui.state.MementoUiState
import com.example.ui.state.UiEvent
import com.example.util.DateFormatters
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class MementoViewModel(
    private val repository: BookRepository,
    private val pageStorage: PageImageStorage? = null,
    private val scannerPreferences: ScannerPreferences = InMemoryScannerPreferences(),
    private val backupManager: LocalBackupManager? = null,
    private val clock: () -> Long = System::currentTimeMillis
) : ViewModel() {

    private var savedScannerConfig: ScannerConfig = scannerPreferences.load()

    private val _uiState = MutableStateFlow(MementoUiState())
    val uiState: StateFlow<MementoUiState> = _uiState.asStateFlow()

    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events: Flow<UiEvent> = _events.receiveAsFlow()

    private val activeDetailBookId = MutableStateFlow<Long?>(null)
    private var previousDestinationBeforeForm: AppDestination = AppDestination.Home
    private var previousDestinationBeforeBatch: AppDestination? = null
    private var previousDestinationBeforePageList: AppDestination? = null
    private var previousDestinationBeforeReader: AppDestination? = null
    private var formOriginalCoverPath: String? = null
    private val formTempCoverPaths = mutableSetOf<String>()
    private var activeExportJob: Job? = null

    init {
        cleanupOrphansAndRefreshStorage()
        observeBooks()
        observeAllPageCounts()
        observeActiveDetailPages()
        observeActiveDetailHighlights()
    }

    private fun cleanupOrphansAndRefreshStorage() {
        val storage = pageStorage ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { storage.cleanupOrphanTempFiles() }
            val bytes = runCatching { storage.getTotalStorageBytes() }.getOrDefault(0L)
            _uiState.update { it.copy(totalStorageBytes = bytes) }
        }
    }

    fun refreshStorageUsage() {
        val storage = pageStorage ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = runCatching { storage.getTotalStorageBytes() }.getOrDefault(0L)
            _uiState.update { it.copy(totalStorageBytes = bytes) }
        }
    }

    private fun newBatchState(
        bookId: Long,
        drafts: List<BatchPageDraft> = emptyList(),
        editingDraftId: String? = null
    ): BatchScanState {
        val cfg = savedScannerConfig
        return BatchScanState(
            bookId = bookId,
            drafts = drafts,
            enhanceMode = cfg.enhanceMode,
            normalizeA4 = cfg.normalizeA4,
            autoFlattenShadowRemoval = cfg.autoFlattenShadowRemoval,
            editingDraftId = editingDraftId,
            isAutoCapture = cfg.isAutoCapture
        )
    }

    private fun persistScannerConfig(updated: ScannerConfig) {
        savedScannerConfig = updated
        scannerPreferences.save(updated)
    }

    fun retryLoad() {
        _uiState.update { it.copy(loadState = LibraryLoadState.Loading) }
        observeBooks()
    }

    private fun observeBooks() {
        viewModelScope.launch {
            repository.observeAllBooks()
                .catch {
                    _uiState.update { state ->
                        state.copy(loadState = LibraryLoadState.Error(R.string.msg_error_load))
                    }
                }
                .collect { books ->
                    _uiState.update { state ->
                        val stats = computeStats(
                            books = books,
                            nowMillis = clock(),
                            totalDigitizedPages = state.pageCountsByBook.values.sum()
                        )
                        state.copy(
                            loadState = LibraryLoadState.Success(books),
                            stats = stats
                        )
                    }
                }
        }
    }

    private fun observeAllPageCounts() {
        viewModelScope.launch {
            repository.observeAllPageCounts()
                .catch { emit(emptyMap()) }
                .collect { counts ->
                    val totalPages = counts.values.sum()
                    _uiState.update { state ->
                        state.copy(
                            pageCountsByBook = counts,
                            stats = state.stats.copy(totalDigitizedPages = totalPages)
                        )
                    }
                }
        }
    }

    private fun observeActiveDetailPages() {
        viewModelScope.launch {
            activeDetailBookId
                .flatMapLatest { bookId ->
                    if (bookId == null) flowOf(emptyList())
                    else repository.observePages(bookId).catch { emit(emptyList()) }
                }
                .collect { pages ->
                    _uiState.update { state ->
                        val validIds = pages.mapTo(HashSet()) { it.id }
                        state.copy(
                            activeDetailPages = pages,
                            selectedPageIds = state.selectedPageIds.intersect(validIds)
                        )
                    }
                }
        }
    }

    private fun observeActiveDetailHighlights() {
        viewModelScope.launch {
            activeDetailBookId
                .flatMapLatest { bookId ->
                    if (bookId == null) flowOf(emptyList())
                    else repository.observeHighlightsForBook(bookId).catch { emit(emptyList()) }
                }
                .collect { highlights ->
                    _uiState.update { state ->
                        state.copy(activeDetailHighlights = highlights)
                    }
                }
        }
    }

    fun savePageHighlights(
        bookId: Long,
        pageId: Long,
        drafts: List<DraftHighlightStroke>,
        onSaved: () -> Unit = {}
    ) {
        if (drafts.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                repository.savePageHighlights(bookId, pageId, drafts)
            }.onSuccess { savedCount ->
                if (savedCount > 0) {
                    onSaved()
                    _events.send(
                        UiEvent.ShowMessage(
                            messageRes = R.string.reader_highlights_saved_msg,
                            formatIntArg = savedCount
                        )
                    )
                }
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.msg_error_generic))
            }
        }
    }

    fun selectTab(tab: MainTab) {
        activeDetailBookId.value = null
        _uiState.update {
            it.copy(
                activeTab = tab,
                destination = AppDestination.Home,
                isMultiSelectPages = false,
                selectedPageIds = emptySet()
            )
        }
        if (tab == MainTab.STATS) {
            refreshStorageUsage()
        }
    }

    fun setLibraryFilter(filter: LibraryFilter) {
        _uiState.update { it.copy(libraryFilter = filter) }
    }

    fun toggleSearch(active: Boolean) {
        _uiState.update {
            it.copy(
                isSearchActive = active,
                searchQuery = if (active) it.searchQuery else ""
            )
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun openBookDetail(bookId: Long) {
        activeDetailBookId.value = bookId
        _uiState.update {
            it.copy(
                destination = AppDestination.BookDetail(bookId),
                isMultiSelectPages = false,
                selectedPageIds = emptySet()
            )
        }
    }

    fun navigateBackFromDetail() {
        activeDetailBookId.value = null
        _uiState.update {
            it.copy(
                destination = AppDestination.Home,
                isMultiSelectPages = false,
                selectedPageIds = emptySet()
            )
        }
    }

    fun openDocumentsToPdf() {
        val existingScan = _uiState.value.allBooks
            .filter { it.book.source == BookSource.SCAN }
            .maxByOrNull { it.book.updatedAt }
        if (existingScan != null) {
            selectDocumentsToPdfBook(existingScan.book.id)
        } else {
            createNewScanDocument()
        }
    }

    fun selectDocumentsToPdfBook(bookId: Long) {
        activeDetailBookId.value = bookId
        _uiState.update {
            it.copy(
                destination = AppDestination.DocumentsToPdf(bookId),
                isMultiSelectPages = false,
                selectedPageIds = emptySet()
            )
        }
    }

    fun createNewScanDocument() {
        viewModelScope.launch {
            runCatching {
                val dateLabel = DateFormatters.formatShortDate(clock())
                repository.addBook(
                    title = "Tài liệu quét $dateLabel",
                    author = "Bản quét PDF",
                    description = "",
                    source = BookSource.SCAN,
                    readingStatus = ReadingStatus.UNREAD,
                    totalPages = 0,
                    initialPage = 1
                )
            }.onSuccess { newId ->
                activeDetailBookId.value = newId
                _uiState.update {
                    it.copy(
                        destination = AppDestination.DocumentsToPdf(newId),
                        isMultiSelectPages = false,
                        selectedPageIds = emptySet()
                    )
                }
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.msg_error_generic))
            }
        }
    }

    fun navigateBackFromDocumentsToPdf() {
        activeDetailBookId.value = null
        previousDestinationBeforeBatch = null
        _uiState.update {
            it.copy(
                destination = AppDestination.Home,
                isMultiSelectPages = false,
                selectedPageIds = emptySet()
            )
        }
    }

    fun openPageList(bookId: Long) {
        val currentDest = _uiState.value.destination
        if (currentDest is AppDestination.BookDetail || currentDest is AppDestination.DocumentsToPdf) {
            previousDestinationBeforePageList = currentDest
        }
        activeDetailBookId.value = bookId
        _uiState.update {
            it.copy(
                destination = AppDestination.PageList(bookId),
                isMultiSelectPages = false,
                selectedPageIds = emptySet()
            )
        }
    }

    fun navigateBackFromPageList() {
        val currentBookId = (_uiState.value.destination as? AppDestination.PageList)?.bookId
        val fallback = if (currentBookId != null) AppDestination.BookDetail(currentBookId) else AppDestination.Home
        val target = previousDestinationBeforePageList?.takeIf { dest ->
            when (dest) {
                is AppDestination.BookDetail -> dest.bookId == currentBookId
                is AppDestination.DocumentsToPdf -> dest.bookId == currentBookId
                else -> false
            }
        } ?: fallback
        previousDestinationBeforePageList = null
        if (target is AppDestination.BookDetail || target is AppDestination.DocumentsToPdf) {
            activeDetailBookId.value = currentBookId
        }
        _uiState.update {
            it.copy(
                destination = target,
                isMultiSelectPages = false,
                selectedPageIds = emptySet()
            )
        }
    }

    fun openPdfReader(bookId: Long, initialPageId: Long? = null) {
        val currentDest = _uiState.value.destination
        if (currentDest is AppDestination.BookDetail ||
            currentDest is AppDestination.DocumentsToPdf ||
            currentDest is AppDestination.PageList
        ) {
            previousDestinationBeforeReader = currentDest
        }
        activeDetailBookId.value = bookId
        _uiState.update {
            it.copy(destination = AppDestination.PdfReader(bookId, initialPageId))
        }
    }

    fun navigateBackFromReader() {
        val currentBookId = (uiState.value.destination as? AppDestination.PdfReader)?.bookId
        val target = previousDestinationBeforeReader?.takeIf { dest ->
            when (dest) {
                is AppDestination.BookDetail -> dest.bookId == currentBookId
                is AppDestination.DocumentsToPdf -> dest.bookId == currentBookId
                is AppDestination.PageList -> dest.bookId == currentBookId
                else -> false
            }
        } ?: currentBookId?.let { AppDestination.BookDetail(it) }
        previousDestinationBeforeReader = null
        if (target != null && currentBookId != null) {
            activeDetailBookId.value = currentBookId
            _uiState.update { it.copy(destination = target) }
        } else {
            navigateBackFromDetail()
        }
    }

    fun openAddBookForm() {
        previousDestinationBeforeForm = _uiState.value.destination
        formOriginalCoverPath = null
        formTempCoverPaths.clear()
        _uiState.update {
            it.copy(
                destination = AppDestination.BookForm(editingBookId = null),
                formState = BookFormState()
            )
        }
    }

    fun openEditBookForm(bookWithProgress: BookWithProgress) {
        previousDestinationBeforeForm = _uiState.value.destination
        val book = bookWithProgress.book
        val currentPage = bookWithProgress.progress?.currentPage ?: 1
        formOriginalCoverPath = book.coverPath
        formTempCoverPaths.clear()
        _uiState.update {
            it.copy(
                destination = AppDestination.BookForm(editingBookId = book.id),
                formState = BookFormState(
                    editingBookId = book.id,
                    title = book.title,
                    author = book.author,
                    description = book.description,
                    source = if (book.source == BookSource.EBOOK) BookSource.PAPER else book.source,
                    readingStatus = book.readingStatus,
                    totalPagesText = if (book.totalPages > 0) book.totalPages.toString() else "",
                    currentPageText = currentPage.toString(),
                    coverPath = book.coverPath
                )
            )
        }
    }

    fun closeBookForm() {
        val unusedTemp = formTempCoverPaths.toList()
        formTempCoverPaths.clear()
        formOriginalCoverPath = null
        if (unusedTemp.isNotEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
                unusedTemp.forEach { pageStorage?.deleteBookCoverFile(it) }
            }
        }
        val target = previousDestinationBeforeForm
        if (target is AppDestination.BookDetail) {
            activeDetailBookId.value = target.bookId
        }
        _uiState.update {
            it.copy(
                destination = target,
                formState = BookFormState()
            )
        }
    }

    fun onFormPickCoverUri(uri: Uri) {
        val storage = pageStorage ?: return
        viewModelScope.launch {
            runCatching {
                storage.saveBookCoverFromUri(uri)
            }.onSuccess { savedPath ->
                val previousPath = _uiState.value.formState.coverPath
                if (previousPath != null && previousPath != savedPath && previousPath in formTempCoverPaths) {
                    formTempCoverPaths.remove(previousPath)
                    storage.deleteBookCoverFile(previousPath)
                }
                formTempCoverPaths.add(savedPath)
                _uiState.update {
                    it.copy(formState = it.formState.copy(coverPath = savedPath))
                }
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.cover_error_msg))
            }
        }
    }

    fun onFormRemoveCover() {
        val previousPath = _uiState.value.formState.coverPath
        if (previousPath != null && previousPath in formTempCoverPaths) {
            formTempCoverPaths.remove(previousPath)
            viewModelScope.launch(Dispatchers.IO) {
                pageStorage?.deleteBookCoverFile(previousPath)
            }
        }
        _uiState.update {
            it.copy(formState = it.formState.copy(coverPath = null))
        }
    }

    fun updateBookCoverFromUri(bookId: Long, uri: Uri) {
        val storage = pageStorage ?: return
        viewModelScope.launch {
            runCatching {
                val savedPath = storage.saveBookCoverFromUri(uri)
                val oldPath = repository.updateBookCover(bookId, savedPath)
                if (oldPath != null && oldPath != savedPath) {
                    storage.deleteBookCoverFile(oldPath)
                }
                refreshStorageUsage()
            }.onSuccess {
                _events.send(UiEvent.ShowMessage(R.string.cover_updated_msg))
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.cover_error_msg))
            }
        }
    }

    fun removeBookCover(bookId: Long) {
        val storage = pageStorage ?: return
        viewModelScope.launch {
            runCatching {
                val oldPath = repository.updateBookCover(bookId, null)
                if (oldPath != null) {
                    storage.deleteBookCoverFile(oldPath)
                }
                refreshStorageUsage()
            }.onSuccess {
                _events.send(UiEvent.ShowMessage(R.string.cover_removed_msg))
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.msg_error_generic))
            }
        }
    }

    fun onFormTitleChange(value: String) {
        _uiState.update {
            it.copy(formState = it.formState.copy(title = value, titleErrorRes = null))
        }
    }

    fun onFormAuthorChange(value: String) {
        _uiState.update {
            it.copy(formState = it.formState.copy(author = value, authorErrorRes = null))
        }
    }

    fun onFormDescriptionChange(value: String) {
        _uiState.update {
            it.copy(formState = it.formState.copy(description = value))
        }
    }

    fun onFormSourceChange(source: BookSource) {
        _uiState.update {
            it.copy(formState = it.formState.copy(source = source))
        }
    }

    fun onFormStatusChange(status: ReadingStatus) {
        _uiState.update {
            it.copy(formState = it.formState.copy(readingStatus = status))
        }
    }

    fun onFormTotalPagesChange(value: String) {
        val digitsOnly = value.filter { ch -> ch.isDigit() }
        _uiState.update {
            it.copy(
                formState = it.formState.copy(
                    totalPagesText = digitsOnly,
                    totalPagesErrorRes = null,
                    currentPageErrorRes = null
                )
            )
        }
    }

    fun onFormCurrentPageChange(value: String) {
        val digitsOnly = value.filter { ch -> ch.isDigit() }
        _uiState.update {
            it.copy(
                formState = it.formState.copy(
                    currentPageText = digitsOnly,
                    currentPageErrorRes = null
                )
            )
        }
    }

    fun saveBookForm() {
        val form = _uiState.value.formState
        if (form.isSaving) return

        val trimmedTitle = form.title.trim()
        val trimmedAuthor = form.author.trim()
        val titleError = if (trimmedTitle.isEmpty()) R.string.form_error_title_required else null
        val authorError = if (trimmedAuthor.isEmpty()) R.string.form_error_author_required else null

        val totalPages = if (form.totalPagesText.isBlank()) 0 else form.totalPagesText.toIntOrNull()
        val totalPagesError = if (totalPages == null) R.string.form_error_invalid_number else null

        val currentPage = if (form.currentPageText.isBlank()) 1 else form.currentPageText.toIntOrNull()
        val currentPageError = when {
            currentPage == null || currentPage < 1 -> R.string.form_error_invalid_number
            totalPages != null && totalPages > 0 && currentPage > totalPages ->
                R.string.form_error_page_exceeds_total
            else -> null
        }

        if (titleError != null || authorError != null || totalPagesError != null || currentPageError != null) {
            _uiState.update {
                it.copy(
                    formState = form.copy(
                        titleErrorRes = titleError,
                        authorErrorRes = authorError,
                        totalPagesErrorRes = totalPagesError,
                        currentPageErrorRes = currentPageError
                    )
                )
            }
            return
        }

        val safeTotal = totalPages ?: 0
        val safePage = currentPage ?: 1

        _uiState.update { it.copy(formState = form.copy(isSaving = true)) }
        viewModelScope.launch {
            runCatching {
                val editingId = form.editingBookId
                val finalCoverPath = form.coverPath
                val previousOriginal = formOriginalCoverPath
                if (editingId == null) {
                    repository.addBook(
                        title = trimmedTitle,
                        author = trimmedAuthor,
                        description = form.description,
                        source = form.source,
                        readingStatus = form.readingStatus,
                        totalPages = safeTotal,
                        initialPage = safePage,
                        coverPath = finalCoverPath
                    )
                } else {
                    repository.updateBook(
                        bookId = editingId,
                        title = trimmedTitle,
                        author = trimmedAuthor,
                        description = form.description,
                        source = form.source,
                        readingStatus = form.readingStatus,
                        totalPages = safeTotal,
                        currentPage = safePage
                    )
                    if (finalCoverPath != previousOriginal) {
                        val oldCover = repository.updateBookCover(editingId, finalCoverPath)
                        if (oldCover != null && oldCover != finalCoverPath) {
                            pageStorage?.deleteBookCoverFile(oldCover)
                        }
                    }
                    editingId
                }
            }.onSuccess {
                val chosenCover = form.coverPath
                val leftovers = formTempCoverPaths.filter { it != chosenCover }
                formTempCoverPaths.clear()
                formOriginalCoverPath = null
                if (leftovers.isNotEmpty()) {
                    leftovers.forEach { pageStorage?.deleteBookCoverFile(it) }
                }
                refreshStorageUsage()
                val returnTarget = previousDestinationBeforeForm
                if (returnTarget is AppDestination.BookDetail) {
                    activeDetailBookId.value = returnTarget.bookId
                }
                _uiState.update {
                    it.copy(
                        destination = returnTarget,
                        formState = BookFormState()
                    )
                }
                if (form.isEditMode) {
                    _events.send(UiEvent.ShowMessage(R.string.msg_book_updated))
                } else {
                    _events.send(UiEvent.ShowMessage(R.string.msg_book_added, formatArg = trimmedTitle))
                }
            }.onFailure {
                _uiState.update { it.copy(formState = it.formState.copy(isSaving = false)) }
                _events.send(UiEvent.ShowMessage(R.string.msg_error_generic))
            }
        }
    }

    fun startReading(bookId: Long) {
        viewModelScope.launch {
            runCatching {
                repository.updateReadingStatus(bookId, ReadingStatus.READING)
            }.onSuccess {
                _events.send(UiEvent.ShowMessage(R.string.msg_started_reading))
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.msg_error_generic))
            }
        }
    }

    fun updateBookStatus(bookId: Long, status: ReadingStatus) {
        viewModelScope.launch {
            runCatching {
                repository.updateReadingStatus(bookId, status)
            }.onSuccess {
                _events.send(UiEvent.ShowMessage(R.string.msg_progress_saved))
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.msg_error_generic))
            }
        }
    }

    fun updateCurrentPage(bookId: Long, page: Int, showToast: Boolean = true) {
        viewModelScope.launch {
            runCatching {
                repository.updateCurrentPage(bookId, page)
            }.onSuccess {
                if (showToast) _events.send(UiEvent.ShowMessage(R.string.msg_progress_saved))
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.msg_error_generic))
            }
        }
    }

    fun requestDeleteBook(bookWithProgress: BookWithProgress) {
        _uiState.update { it.copy(bookPendingDeletion = bookWithProgress) }
    }

    fun cancelDeleteBook() {
        _uiState.update { it.copy(bookPendingDeletion = null) }
    }

    fun confirmDeleteBook() {
        val target = _uiState.value.bookPendingDeletion ?: return
        _uiState.update { it.copy(bookPendingDeletion = null) }
        viewModelScope.launch {
            runCatching {
                repository.deleteBook(target.book.id)
                pageStorage?.deleteBookDirectory(target.book.id)
                pageStorage?.deleteBookCoverFile(target.book.coverPath)
                refreshStorageUsage()
            }.onSuccess {
                val currentDestination = _uiState.value.destination
                val matchesTarget = when (currentDestination) {
                    is AppDestination.BookDetail -> currentDestination.bookId == target.book.id
                    is AppDestination.DocumentsToPdf -> currentDestination.bookId == target.book.id
                    is AppDestination.PageList -> currentDestination.bookId == target.book.id
                    is AppDestination.PdfReader -> currentDestination.bookId == target.book.id
                    is AppDestination.BatchCameraScanner -> currentDestination.bookId == target.book.id
                    is AppDestination.BatchReview -> currentDestination.bookId == target.book.id
                    is AppDestination.PageScanner -> currentDestination.bookId == target.book.id
                    else -> false
                }
                if (matchesTarget) {
                    _uiState.value.batchScanState?.takeIf { it.bookId == target.book.id }?.let { batch ->
                        batch.drafts.forEach { d -> pageStorage?.deleteDraftFiles(d.rawFile, d.procFile) }
                    }
                    activeDetailBookId.value = null
                    previousDestinationBeforeBatch = null
                    previousDestinationBeforePageList = null
                    previousDestinationBeforeReader = null
                    _uiState.update {
                        it.copy(
                            batchScanState = if (it.batchScanState?.bookId == target.book.id) null else it.batchScanState,
                            destination = AppDestination.Home,
                            isMultiSelectPages = false,
                            selectedPageIds = emptySet()
                        )
                    }
                }
                _events.send(UiEvent.ShowMessage(R.string.msg_book_deleted))
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.msg_error_generic))
            }
        }
    }

    // ---- Đa chọn trang sách (Xóa hàng loạt / Xuất PDF các trang chọn) ----

    fun toggleMultiSelectPages() {
        _uiState.update { state ->
            val next = !state.isMultiSelectPages
            state.copy(
                isMultiSelectPages = next,
                selectedPageIds = if (next) state.selectedPageIds else emptySet()
            )
        }
    }

    fun togglePageSelection(pageId: Long) {
        _uiState.update { state ->
            val updated = if (pageId in state.selectedPageIds) {
                state.selectedPageIds - pageId
            } else {
                state.selectedPageIds + pageId
            }
            state.copy(selectedPageIds = updated)
        }
    }

    fun selectAllDetailPages() {
        _uiState.update { state ->
            val allIds = state.activeDetailPages.mapTo(LinkedHashSet()) { it.id }
            state.copy(selectedPageIds = allIds)
        }
    }

    fun selectPageIds(ids: Set<Long>) {
        _uiState.update { state ->
            val validIds = state.activeDetailPages.mapTo(HashSet()) { it.id }
            state.copy(selectedPageIds = ids.intersect(validIds))
        }
    }

    fun clearSelectedDetailPages() {
        _uiState.update { it.copy(selectedPageIds = emptySet()) }
    }

    fun requestBulkDeleteSelectedPages() {
        val state = _uiState.value
        val targets = state.activeDetailPages.filter { it.id in state.selectedPageIds }
        if (targets.isEmpty()) return
        _uiState.update { it.copy(pagesPendingBulkDeletion = targets) }
    }

    fun cancelBulkDeletePages() {
        _uiState.update { it.copy(pagesPendingBulkDeletion = emptyList()) }
    }

    fun confirmBulkDeletePages() {
        val targets = _uiState.value.pagesPendingBulkDeletion
        if (targets.isEmpty()) return
        val bookId = targets.first().bookId
        val ids = targets.map { it.id }
        _uiState.update { it.copy(pagesPendingBulkDeletion = emptyList()) }

        viewModelScope.launch {
            runCatching {
                val pathsToDelete = repository.deletePagesAndRenumber(bookId, ids)
                pathsToDelete.forEach { path -> pageStorage?.deletePageFile(path) }
                refreshStorageUsage()
                ids.size
            }.onSuccess { count ->
                _uiState.update { it.copy(isMultiSelectPages = false, selectedPageIds = emptySet()) }
                _events.send(UiEvent.ShowMessage(R.string.msg_pages_deleted, formatIntArg = count))
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.msg_error_generic))
            }
        }
    }

    // ---- Thay thế 1 trang đã số hóa ----

    fun requestReplacePage(page: BookPageEntity) {
        _uiState.update { it.copy(pagePendingReplacement = page) }
    }

    fun dismissReplacePageDialog() {
        _uiState.update { it.copy(pagePendingReplacement = null) }
    }

    fun startReplacePageFromUri(page: BookPageEntity, uri: Uri) {
        val storage = pageStorage ?: return
        _uiState.update { it.copy(pagePendingReplacement = null, isStagingPages = true) }
        viewModelScope.launch {
            runCatching {
                storage.stageUriToDraftFiles(uri)
            }.onSuccess { pair ->
                val draft = BatchPageDraft(
                    id = pair.uuid,
                    rawFile = pair.rawFile,
                    procFile = pair.procFile,
                    quad = pair.detectedQuad
                )
                activeDetailBookId.value = page.bookId
                _uiState.update {
                    it.copy(
                        isStagingPages = false,
                        batchScanState = newBatchState(
                            bookId = page.bookId,
                            drafts = listOf(draft),
                            editingDraftId = draft.id
                        ),
                        destination = AppDestination.PageScanner(
                            bookId = page.bookId,
                            replacePageId = page.id,
                            replacePageNumber = page.pageNumber
                        )
                    )
                }
            }.onFailure {
                _uiState.update { it.copy(isStagingPages = false) }
                _events.send(UiEvent.ShowMessage(R.string.scanner_load_error))
            }
        }
    }

    fun startReplacePageFromCameraFile(page: BookPageEntity, tempFile: File) {
        val storage = pageStorage ?: return
        _uiState.update { it.copy(pagePendingReplacement = null, isStagingPages = true) }
        viewModelScope.launch {
            runCatching {
                storage.finalizeCapturedCameraFile(tempFile)
            }.onSuccess { pair ->
                val draft = BatchPageDraft(
                    id = pair.uuid,
                    rawFile = pair.rawFile,
                    procFile = pair.procFile,
                    quad = pair.detectedQuad
                )
                activeDetailBookId.value = page.bookId
                _uiState.update {
                    it.copy(
                        isStagingPages = false,
                        batchScanState = newBatchState(
                            bookId = page.bookId,
                            drafts = listOf(draft),
                            editingDraftId = draft.id
                        ),
                        destination = AppDestination.PageScanner(
                            bookId = page.bookId,
                            replacePageId = page.id,
                            replacePageNumber = page.pageNumber
                        )
                    )
                }
            }.onFailure {
                storage.deleteTempFile(tempFile)
                _uiState.update { it.copy(isStagingPages = false) }
                _events.send(UiEvent.ShowMessage(R.string.msg_camera_unavailable))
            }
        }
    }

    fun commitReplacePageEdit(
        replacePageId: Long,
        draftId: String,
        quad: Quad,
        rotationDegrees: Int,
        enhanceMode: ScanEnhanceMode,
        normalizeA4: Boolean,
        autoFlattenShadowRemoval: Boolean,
        brightness: Int,
        contrast: Float
    ) {
        val batch = _uiState.value.batchScanState ?: return
        val draft = batch.drafts.firstOrNull { it.id == draftId } ?: return
        val storage = pageStorage ?: return
        val bookId = batch.bookId

        persistScannerConfig(
            savedScannerConfig.copy(
                enhanceMode = enhanceMode,
                normalizeA4 = normalizeA4,
                autoFlattenShadowRemoval = autoFlattenShadowRemoval
            )
        )

        _uiState.update {
            it.copy(
                batchScanState = batch.copy(isConverting = true, convertedCount = 0)
            )
        }

        viewModelScope.launch {
            runCatching {
                storage.processDraftToProc(
                    rawFile = draft.rawFile,
                    procFile = draft.procFile,
                    quad = quad,
                    rotationDegrees = rotationDegrees,
                    filter = enhanceMode.toScanFilter(),
                    normalizeA4 = normalizeA4,
                    autoFlattenShadowRemoval = autoFlattenShadowRemoval,
                    brightness = brightness,
                    contrast = contrast
                )
                val saved = storage.exportProcJpegToPdf(
                    bookId = bookId,
                    procFile = draft.procFile,
                    normalizeA4 = normalizeA4
                )
                val processingInfo = "filter=${enhanceMode.name};a4=$normalizeA4;shadow=$autoFlattenShadowRemoval;b=$brightness;c=$contrast"
                val oldPaths = repository.replacePdfPage(
                    bookId = bookId,
                    pageId = replacePageId,
                    newPdfPath = saved.pdfPath,
                    processingInfo = processingInfo
                )
                // CHỈ xóa PDF cũ và tệp tạm SAU KHI PDF mới đã kiểm tra toàn vẹn & cập nhật DB thành công
                oldPaths.forEach { oldPath -> storage.deletePageFile(oldPath) }
                storage.deleteDraftFiles(draft.rawFile, draft.procFile)
                refreshStorageUsage()
                saved
            }.onSuccess { saved ->
                val returnDest = previousDestinationBeforePageList?.takeIf { dest ->
                    dest is AppDestination.DocumentsToPdf && dest.bookId == bookId
                } ?: AppDestination.BookDetail(bookId)
                activeDetailBookId.value = bookId
                _uiState.update {
                    it.copy(
                        batchScanState = null,
                        destination = if (_uiState.value.isMultiSelectPages || previousDestinationBeforePageList != null) {
                            AppDestination.PageList(bookId)
                        } else {
                            returnDest
                        }
                    )
                }
                _events.send(
                    UiEvent.ShowMessage(
                        messageRes = R.string.msg_pdf_page_replaced,
                        formatArg = CompactPdfWriter.formatFileSize(saved.sizeBytes)
                    )
                )
            }.onFailure { err ->
                _uiState.update {
                    it.copy(batchScanState = batch.copy(isConverting = false))
                }
                val msg = err.message
                if (!msg.isNullOrBlank()) {
                    _events.send(UiEvent.ShowMessage(R.string.msg_error_raw_text, formatArg = msg))
                } else {
                    _events.send(UiEvent.ShowMessage(R.string.msg_error_import_pages))
                }
            }
        }
    }

    // ---- Quy trình Quét Hàng Loạt lưu tạm đĩa ----

    fun openBatchCamera(bookId: Long) {
        val currentDest = _uiState.value.destination
        if (currentDest is AppDestination.DocumentsToPdf || currentDest is AppDestination.BookDetail) {
            previousDestinationBeforeBatch = currentDest
        }
        activeDetailBookId.value = bookId
        _uiState.update { state ->
            val currentBatch = state.batchScanState
            val nextBatch = if (currentBatch != null && currentBatch.bookId == bookId) {
                currentBatch.copy(editingDraftId = null)
            } else {
                currentBatch?.drafts?.forEach { pageStorage?.deleteDraftFiles(it.rawFile, it.procFile) }
                newBatchState(bookId = bookId)
            }
            state.copy(
                batchScanState = nextBatch,
                destination = AppDestination.BatchCameraScanner(bookId)
            )
        }
    }

    fun toggleBatchAutoCapture(enabled: Boolean) {
        persistScannerConfig(savedScannerConfig.copy(isAutoCapture = enabled))
        _uiState.update { state ->
            val batch = state.batchScanState ?: return@update state
            state.copy(batchScanState = batch.copy(isAutoCapture = enabled))
        }
    }

    fun toggleNormalizeA4(enabled: Boolean) {
        persistScannerConfig(savedScannerConfig.copy(normalizeA4 = enabled))
        _uiState.update { state ->
            val batch = state.batchScanState ?: return@update state
            state.copy(
                batchScanState = batch.copy(
                    normalizeA4 = enabled,
                    drafts = batch.drafts.map { it.copy(processedVersion = it.processedVersion + 1) }
                )
            )
        }
    }

    fun toggleAutoFlattenShadowRemoval(enabled: Boolean) {
        persistScannerConfig(savedScannerConfig.copy(autoFlattenShadowRemoval = enabled))
        _uiState.update { state ->
            val batch = state.batchScanState ?: return@update state
            state.copy(
                batchScanState = batch.copy(
                    autoFlattenShadowRemoval = enabled,
                    drafts = batch.drafts.map { it.copy(processedVersion = it.processedVersion + 1) }
                )
            )
        }
    }

    fun createBatchCaptureFile(): File? = pageStorage?.createTempCameraCaptureFile()

    fun appendCapturedBatchFile(file: File, initialQuad: Quad?) {
        val storage = pageStorage ?: return
        if (!file.exists() || file.length() == 0L) return

        viewModelScope.launch {
            runCatching {
                val pair = storage.finalizeCapturedCameraFile(file)
                BatchPageDraft(
                    id = pair.uuid,
                    rawFile = pair.rawFile,
                    procFile = pair.procFile,
                    quad = pair.detectedQuad ?: initialQuad
                )
            }.onSuccess { draft ->
                var newCount = 0
                _uiState.update { state ->
                    val batch = state.batchScanState ?: return@update state
                    val updated = batch.drafts + draft
                    newCount = updated.size
                    state.copy(batchScanState = batch.copy(drafts = updated))
                }
                if (newCount > 0) {
                    _events.send(UiEvent.ShowMessage(R.string.batch_scan_captured_toast, formatIntArg = newCount))
                }
            }.onFailure {
                storage.deleteTempFile(file)
                _events.send(UiEvent.ShowMessage(R.string.msg_camera_unavailable))
            }
        }
    }

    fun startBatchFromUris(bookId: Long, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val storage = pageStorage ?: return
        if (_uiState.value.isStagingPages) return

        val currentDest = _uiState.value.destination
        if (currentDest is AppDestination.DocumentsToPdf || currentDest is AppDestination.BookDetail) {
            previousDestinationBeforeBatch = currentDest
        }

        val safeUris = if (uris.size > MAX_MULTI_PICK_PAGES) {
            viewModelScope.launch {
                _events.send(
                    UiEvent.ShowMessage(
                        messageRes = R.string.msg_images_capped,
                        formatIntArg = MAX_MULTI_PICK_PAGES
                    )
                )
            }
            uris.take(MAX_MULTI_PICK_PAGES)
        } else {
            uris
        }

        activeDetailBookId.value = bookId
        _uiState.update { it.copy(isStagingPages = true) }
        viewModelScope.launch {
            val stagedDrafts = mutableListOf<BatchPageDraft>()
            runCatching {
                for (uri in safeUris) {
                    val pair = storage.stageUriToDraftFiles(uri)
                    stagedDrafts.add(
                        BatchPageDraft(
                            id = pair.uuid,
                            rawFile = pair.rawFile,
                            procFile = pair.procFile,
                            quad = pair.detectedQuad
                        )
                    )
                }
            }.onSuccess {
                if (stagedDrafts.isNotEmpty()) {
                    _uiState.update { state ->
                        val existing = state.batchScanState
                        val nextBatch = if (existing != null && existing.bookId == bookId) {
                            existing.copy(drafts = existing.drafts + stagedDrafts, editingDraftId = null)
                        } else {
                            existing?.drafts?.forEach { storage.deleteDraftFiles(it.rawFile, it.procFile) }
                            newBatchState(bookId = bookId, drafts = stagedDrafts)
                        }
                        state.copy(
                            isStagingPages = false,
                            batchScanState = nextBatch,
                            destination = AppDestination.BatchReview(bookId)
                        )
                    }
                } else {
                    _uiState.update { it.copy(isStagingPages = false) }
                }
            }.onFailure {
                stagedDrafts.forEach { d -> storage.deleteDraftFiles(d.rawFile, d.procFile) }
                _uiState.update { it.copy(isStagingPages = false) }
                _events.send(UiEvent.ShowMessage(R.string.scanner_load_error))
            }
        }
    }

    fun openBatchReview() {
        val batch = _uiState.value.batchScanState ?: return
        if (batch.drafts.isEmpty()) return
        activeDetailBookId.value = batch.bookId
        _uiState.update {
            it.copy(
                batchScanState = batch.copy(editingDraftId = null),
                destination = AppDestination.BatchReview(batch.bookId)
            )
        }
    }

    fun setBatchEnhanceMode(mode: ScanEnhanceMode) {
        persistScannerConfig(savedScannerConfig.copy(enhanceMode = mode))
        _uiState.update { state ->
            val batch = state.batchScanState ?: return@update state
            if (batch.enhanceMode == mode) return@update state
            state.copy(
                batchScanState = batch.copy(
                    enhanceMode = mode,
                    drafts = batch.drafts.map { it.copy(processedVersion = it.processedVersion + 1) }
                )
            )
        }
    }

    fun openEditBatchDraft(draftId: String) {
        val batch = _uiState.value.batchScanState ?: return
        if (batch.drafts.none { it.id == draftId }) return
        _uiState.update {
            it.copy(
                batchScanState = batch.copy(editingDraftId = draftId),
                destination = AppDestination.PageScanner(batch.bookId)
            )
        }
    }

    fun saveBatchDraftEdit(
        draftId: String,
        quad: Quad,
        rotationDegrees: Int,
        enhanceMode: ScanEnhanceMode,
        normalizeA4: Boolean,
        autoFlattenShadowRemoval: Boolean = savedScannerConfig.autoFlattenShadowRemoval,
        brightness: Int = 0,
        contrast: Float = 1f
    ) {
        persistScannerConfig(
            savedScannerConfig.copy(
                enhanceMode = enhanceMode,
                normalizeA4 = normalizeA4,
                autoFlattenShadowRemoval = autoFlattenShadowRemoval
            )
        )
        val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
        _uiState.update { state ->
            val batch = state.batchScanState ?: return@update state
            val globalChanged = batch.enhanceMode != enhanceMode ||
                batch.normalizeA4 != normalizeA4 ||
                batch.autoFlattenShadowRemoval != autoFlattenShadowRemoval
            val updatedDrafts = batch.drafts.map { item ->
                if (item.id == draftId) {
                    item.copy(
                        quad = quad,
                        rotationDegrees = normalizedRotation,
                        brightness = brightness,
                        contrast = contrast,
                        processedVersion = item.processedVersion + 1
                    )
                } else if (globalChanged) {
                    item.copy(processedVersion = item.processedVersion + 1)
                } else {
                    item
                }
            }
            state.copy(
                batchScanState = batch.copy(
                    drafts = updatedDrafts,
                    enhanceMode = enhanceMode,
                    normalizeA4 = normalizeA4,
                    autoFlattenShadowRemoval = autoFlattenShadowRemoval,
                    editingDraftId = null
                ),
                destination = AppDestination.BatchReview(batch.bookId)
            )
        }
    }

    fun closeDraftEditor() {
        val currentDest = _uiState.value.destination as? AppDestination.PageScanner
        val batch = _uiState.value.batchScanState
        if (currentDest?.replacePageId != null) {
            batch?.drafts?.forEach { pageStorage?.deleteDraftFiles(it.rawFile, it.procFile) }
            activeDetailBookId.value = currentDest.bookId
            _uiState.update {
                it.copy(
                    batchScanState = null,
                    destination = AppDestination.BookDetail(currentDest.bookId)
                )
            }
            return
        }
        if (batch == null) {
            navigateBackFromDetail()
            return
        }
        _uiState.update {
            it.copy(
                batchScanState = batch.copy(editingDraftId = null),
                destination = AppDestination.BatchReview(batch.bookId)
            )
        }
    }

    private fun resolvePostBatchDestination(bookId: Long): AppDestination {
        val target = previousDestinationBeforeBatch?.takeIf { dest ->
            when (dest) {
                is AppDestination.BookDetail -> dest.bookId == bookId
                is AppDestination.DocumentsToPdf -> dest.bookId == bookId
                else -> false
            }
        }
        previousDestinationBeforeBatch = null
        return target ?: AppDestination.BookDetail(bookId)
    }

    fun removeBatchDraft(draftId: String) {
        val batch = _uiState.value.batchScanState ?: return
        if (batch.isConverting) return
        val removed = batch.drafts.firstOrNull { it.id == draftId }
        pageStorage?.deleteDraftFiles(removed?.rawFile, removed?.procFile)
        val remaining = batch.drafts.filterNot { it.id == draftId }
        if (remaining.isEmpty()) {
            val returnTarget = resolvePostBatchDestination(batch.bookId)
            activeDetailBookId.value = batch.bookId
            _uiState.update {
                it.copy(
                    batchScanState = null,
                    destination = returnTarget
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    batchScanState = batch.copy(
                        drafts = remaining,
                        editingDraftId = if (batch.editingDraftId == draftId) null else batch.editingDraftId
                    )
                )
            }
        }
    }

    fun convertBatchToPdf() {
        val batch = _uiState.value.batchScanState ?: return
        val storage = pageStorage ?: return
        if (batch.isConverting || batch.drafts.isEmpty()) return

        val snapshotDrafts = batch.drafts
        val enhanceMode = batch.enhanceMode
        val filter = enhanceMode.toScanFilter()
        val normalizeA4 = batch.normalizeA4
        val autoFlattenShadowRemoval = batch.autoFlattenShadowRemoval
        val bookId = batch.bookId

        _uiState.update {
            it.copy(
                batchScanState = batch.copy(
                    isConverting = true,
                    convertedCount = 0
                )
            )
        }

        viewModelScope.launch {
            var savedCount = 0
            var totalBytes = 0L
            val failedDrafts = ArrayList<BatchPageDraft>()
            var lastErrorMsg: String? = null

            for ((index, draft) in snapshotDrafts.withIndex()) {
                runCatching {
                    storage.processDraftToProc(
                        rawFile = draft.rawFile,
                        procFile = draft.procFile,
                        quad = draft.quad,
                        rotationDegrees = draft.rotationDegrees,
                        filter = filter,
                        normalizeA4 = normalizeA4,
                        autoFlattenShadowRemoval = autoFlattenShadowRemoval,
                        brightness = draft.brightness,
                        contrast = draft.contrast
                    )
                    // Bước 1: Tạo PDF tạm -> xác minh %PDF- / %%EOF / PdfRenderer -> đổi tên chính thức
                    val saved = storage.exportProcJpegToPdf(
                        bookId = bookId,
                        procFile = draft.procFile,
                        normalizeA4 = normalizeA4
                    )
                    val info = "filter=${enhanceMode.name};a4=$normalizeA4;shadow=$autoFlattenShadowRemoval;b=${draft.brightness};c=${draft.contrast}"
                    // Bước 2: Lưu bản ghi vào SQLite; chỉ xóa ảnh tạm JPG KHI DB insert trả về ID > 0
                    val rowId = repository.addPdfPage(bookId, saved.pdfPath, processingInfo = info)
                    if (rowId <= 0L) {
                        storage.deletePageFile(saved.pdfPath)
                        throw IllegalStateException("Không thể ghi thông tin trang vào cơ sở dữ liệu.")
                    }
                    saved
                }.onSuccess { saved ->
                    savedCount++
                    totalBytes += saved.sizeBytes
                    storage.deleteDraftFiles(draft.rawFile, draft.procFile)
                }.onFailure { err ->
                    failedDrafts.add(draft)
                    lastErrorMsg = err.message
                }

                _uiState.update { state ->
                    val current = state.batchScanState ?: return@update state
                    state.copy(batchScanState = current.copy(convertedCount = index + 1))
                }
            }

            refreshStorageUsage()
            activeDetailBookId.value = bookId

            if (failedDrafts.isEmpty()) {
                val returnTarget = resolvePostBatchDestination(bookId)
                _uiState.update {
                    it.copy(
                        batchScanState = null,
                        destination = returnTarget
                    )
                }
                _events.send(
                    UiEvent.ShowMessage(
                        messageRes = R.string.msg_batch_pdf_saved,
                        formatIntArg = savedCount,
                        formatArg = CompactPdfWriter.formatFileSize(totalBytes)
                    )
                )
            } else {
                // Giữ lại các trang lỗi để người dùng thử lại thay vì làm mất ảnh gốc
                _uiState.update {
                    it.copy(
                        batchScanState = batch.copy(
                            drafts = failedDrafts,
                            isConverting = false,
                            convertedCount = 0
                        ),
                        destination = AppDestination.BatchReview(bookId)
                    )
                }
                val message = lastErrorMsg ?: "Một số trang chưa lưu được PDF. Ảnh tạm đã được giữ lại để thử lại."
                _events.send(UiEvent.ShowMessage(R.string.msg_error_raw_text, formatArg = message))
            }
        }
    }

    fun discardBatchScan() {
        val batch = _uiState.value.batchScanState
        batch?.drafts?.forEach { draft -> pageStorage?.deleteDraftFiles(draft.rawFile, draft.procFile) }
        val bookId = batch?.bookId
        val returnTarget = if (bookId != null) {
            activeDetailBookId.value = bookId
            resolvePostBatchDestination(bookId)
        } else {
            previousDestinationBeforeBatch = null
            AppDestination.Home
        }
        _uiState.update {
            it.copy(
                batchScanState = null,
                destination = returnTarget
            )
        }
    }

    fun movePageUp(bookId: Long, pageId: Long) {
        viewModelScope.launch {
            runCatching { repository.movePage(bookId, pageId, -1) }
                .onFailure { _events.send(UiEvent.ShowMessage(R.string.msg_error_generic)) }
        }
    }

    fun movePageDown(bookId: Long, pageId: Long) {
        viewModelScope.launch {
            runCatching { repository.movePage(bookId, pageId, 1) }
                .onFailure { _events.send(UiEvent.ShowMessage(R.string.msg_error_generic)) }
        }
    }

    fun requestDeletePage(page: BookPageEntity) {
        _uiState.update { it.copy(pagePendingDeletion = page) }
    }

    fun cancelDeletePage() {
        _uiState.update { it.copy(pagePendingDeletion = null) }
    }

    fun confirmDeletePage() {
        val target = _uiState.value.pagePendingDeletion ?: return
        _uiState.update { it.copy(pagePendingDeletion = null) }
        viewModelScope.launch {
            runCatching {
                val pathsToDelete = repository.deletePageAndRenumber(target.bookId, target.id)
                pathsToDelete.forEach { path -> pageStorage?.deletePageFile(path) }
                refreshStorageUsage()
            }.onSuccess {
                _events.send(UiEvent.ShowMessage(R.string.msg_page_deleted))
            }.onFailure {
                _events.send(UiEvent.ShowMessage(R.string.msg_error_generic))
            }
        }
    }

    // ---- Xuất PDF & Chia sẻ ----

    fun openExportPdfDialog(
        bookId: Long,
        bookTitle: String,
        preselectedPageIds: Set<Long> = emptySet()
    ) {
        val total = _uiState.value.activeDetailPages.size
        if (total <= 0) return
        val mode = if (preselectedPageIds.isNotEmpty()) ExportMode.SELECTED_PAGES else ExportMode.FULL_BOOK
        val defaultName = PdfExporter.defaultExportFileName(bookTitle)
        _uiState.update {
            it.copy(
                exportPdfState = ExportPdfState.Configuring(
                    bookId = bookId,
                    bookTitle = bookTitle,
                    totalPages = total,
                    selectedPageIds = preselectedPageIds,
                    mode = mode,
                    rangeFromText = "1",
                    rangeToText = total.toString(),
                    fileNameInput = defaultName.removeSuffix(".pdf")
                )
            )
        }
    }

    fun updateExportMode(mode: ExportMode) {
        _uiState.update { state ->
            val cfg = state.exportPdfState as? ExportPdfState.Configuring ?: return@update state
            state.copy(exportPdfState = cfg.copy(mode = mode, errorMessage = null))
        }
    }

    fun updateExportRange(fromText: String, toText: String) {
        _uiState.update { state ->
            val cfg = state.exportPdfState as? ExportPdfState.Configuring ?: return@update state
            state.copy(
                exportPdfState = cfg.copy(
                    rangeFromText = fromText.filter { it.isDigit() },
                    rangeToText = toText.filter { it.isDigit() },
                    errorMessage = null
                )
            )
        }
    }

    fun updateExportFileName(value: String) {
        _uiState.update { state ->
            val cfg = state.exportPdfState as? ExportPdfState.Configuring ?: return@update state
            state.copy(exportPdfState = cfg.copy(fileNameInput = value, errorMessage = null))
        }
    }

    fun setExportConfigError(message: String) {
        _uiState.update { state ->
            val cfg = state.exportPdfState as? ExportPdfState.Configuring ?: return@update state
            state.copy(exportPdfState = cfg.copy(errorMessage = message))
        }
    }

    fun resolvePagesForCurrentExport(): Result<Pair<List<BookPageEntity>, String>> {
        val cfg = _uiState.value.exportPdfState as? ExportPdfState.Configuring
            ?: return Result.failure(IllegalStateException("Không tìm thấy cấu hình xuất PDF."))
        val allPages = _uiState.value.activeDetailPages
        val selectedPages = when (cfg.mode) {
            ExportMode.FULL_BOOK -> allPages
            ExportMode.PAGE_RANGE -> {
                val range = PdfExporter.validatePageRange(cfg.rangeFromText, cfg.rangeToText, allPages.size)
                    .getOrElse { return Result.failure(it) }
                allPages.filter { it.pageNumber in range }
            }
            ExportMode.SELECTED_PAGES -> {
                val chosen = allPages.filter { it.id in cfg.selectedPageIds }
                if (chosen.isEmpty()) {
                    return Result.failure(IllegalArgumentException("Chưa chọn trang nào để xuất PDF."))
                }
                chosen
            }
        }
        val safeName = PdfExporter.sanitizeFileName(cfg.fileNameInput, fallback = "MementoRead_Book")
        return Result.success(selectedPages to safeName)
    }

    fun startExportPdfToUri(context: Context, destinationUri: Uri) {
        val resolved = resolvePagesForCurrentExport().getOrElse { err ->
            setExportConfigError(err.message ?: "Cấu hình xuất PDF không hợp lệ.")
            return
        }
        val (pages, fileName) = resolved
        activeExportJob?.cancel()
        _uiState.update {
            it.copy(
                exportPdfState = ExportPdfState.Exporting(
                    fileName = fileName,
                    current = 0,
                    total = pages.size
                )
            )
        }
        activeExportJob = viewModelScope.launch {
            try {
                val summary = PdfExporter.exportPagesToUri(
                    context = context.applicationContext,
                    pages = pages,
                    destinationUri = destinationUri,
                    requestedFileName = fileName,
                    onProgress = { cur, tot ->
                        _uiState.update { st ->
                            val curExp = st.exportPdfState as? ExportPdfState.Exporting ?: return@update st
                            st.copy(exportPdfState = curExp.copy(current = cur, total = tot))
                        }
                    }
                )
                _uiState.update { it.copy(exportPdfState = ExportPdfState.Success(summary)) }
            } catch (_: CancellationException) {
                _uiState.update { it.copy(exportPdfState = ExportPdfState.Idle) }
                _events.send(UiEvent.ShowMessage(R.string.msg_export_cancelled))
            } catch (t: Throwable) {
                _uiState.update { it.copy(exportPdfState = ExportPdfState.Idle) }
                _events.send(
                    UiEvent.ShowMessage(
                        R.string.msg_error_raw_text,
                        formatArg = t.message ?: "Không thể xuất tệp PDF."
                    )
                )
            }
        }
    }

    fun cancelActiveExport() {
        activeExportJob?.cancel()
        activeExportJob = null
        _uiState.update { it.copy(exportPdfState = ExportPdfState.Idle) }
    }

    fun dismissExportPdfDialog() {
        _uiState.update { it.copy(exportPdfState = ExportPdfState.Idle) }
    }

    // ---- Sao lưu & Phục hồi ZIP ----

    fun openBackupDialog() {
        val defaultName = "MementoRead_Backup_${DateFormatters.formatBackupDate(clock())}"
        val savedLabel = backupManager?.getSavedBackupFolderLabel()
        _uiState.update {
            it.copy(
                backupUiState = BackupUiState.ConfiguringBackup(
                    defaultFileName = defaultName,
                    savedFolderLabel = savedLabel
                )
            )
        }
    }

    fun saveBackupFolder(treeUri: Uri) {
        val manager = backupManager ?: return
        manager.saveBackupFolderUri(treeUri)
        val label = manager.getSavedBackupFolderLabel()
        _uiState.update { state ->
            val current = state.backupUiState
            if (current is BackupUiState.ConfiguringBackup) {
                state.copy(backupUiState = current.copy(savedFolderLabel = label))
            } else {
                state
            }
        }
        if (!label.isNullOrBlank()) {
            viewModelScope.launch {
                _events.send(UiEvent.ShowMessage(R.string.backup_folder_saved_msg, formatArg = label))
            }
        }
    }

    fun clearBackupFolder() {
        backupManager?.clearSavedBackupFolder()
        _uiState.update { state ->
            val current = state.backupUiState
            if (current is BackupUiState.ConfiguringBackup) {
                state.copy(backupUiState = current.copy(savedFolderLabel = null))
            } else {
                state
            }
        }
    }

    fun startBackupToSavedFolder(fileName: String, password: CharArray?) {
        val manager = backupManager ?: run {
            password?.fill('\u0000')
            return
        }
        val treeUri = manager.getSavedBackupFolderUri()
        if (treeUri == null) {
            password?.fill('\u0000')
            notifyMessage(R.string.backup_folder_write_error)
            return
        }
        val safeName = fileName.trim().ifEmpty {
            "MementoRead_Backup_${DateFormatters.formatBackupDate(clock())}"
        }.let { if (it.endsWith(".zip", ignoreCase = true)) it else "$it.zip" }

        val targetUri = manager.createZipDocumentInTree(treeUri, safeName)
        if (targetUri == null) {
            password?.fill('\u0000')
            notifyMessage(R.string.backup_folder_write_error)
            return
        }
        startBackupToUri(targetUri, safeName, password)
    }

    fun dismissBackupDialog() {
        val current = _uiState.value.backupUiState
        if (current is BackupUiState.ConfirmingRestore) {
            backupManager?.discardInspectStaging(current.inspectResult)
        }
        _uiState.update { it.copy(backupUiState = BackupUiState.Idle) }
    }

    fun startBackupToUri(destinationUri: Uri, fileName: String, password: CharArray?) {
        val manager = backupManager ?: return
        val safeName = fileName.trim().ifEmpty {
            "MementoRead_Backup_${DateFormatters.formatBackupDate(clock())}"
        }.let { if (it.endsWith(".zip", ignoreCase = true)) it else "$it.zip" }

        _uiState.update { it.copy(backupUiState = BackupUiState.BackingUp("Đang chuẩn bị sao lưu…")) }
        viewModelScope.launch {
            try {
                val summary = manager.createBackupToUri(
                    destinationUri = destinationUri,
                    fileName = safeName,
                    password = password,
                    onProgress = { status ->
                        _uiState.update { st ->
                            if (st.backupUiState is BackupUiState.BackingUp) {
                                st.copy(backupUiState = BackupUiState.BackingUp(status))
                            } else st
                        }
                    }
                )
                _uiState.update { it.copy(backupUiState = BackupUiState.BackupDone(summary)) }
            } catch (t: Throwable) {
                _uiState.update { it.copy(backupUiState = BackupUiState.Idle) }
                _events.send(
                    UiEvent.ShowMessage(
                        R.string.msg_error_raw_text,
                        formatArg = t.message ?: "Không thể tạo bản sao lưu."
                    )
                )
            } finally {
                password?.fill('\u0000')
            }
        }
    }

    fun inspectRestoreBackupUri(uri: Uri) {
        val manager = backupManager ?: return
        _uiState.update { it.copy(backupUiState = BackupUiState.Restoring("Đang đọc thông tin bản sao lưu…")) }
        viewModelScope.launch {
            try {
                val result = manager.inspectBackupFromUri(uri)
                _uiState.update { it.copy(backupUiState = BackupUiState.ConfirmingRestore(result)) }
            } catch (t: Throwable) {
                _uiState.update { it.copy(backupUiState = BackupUiState.Idle) }
                _events.send(
                    UiEvent.ShowMessage(
                        R.string.msg_error_raw_text,
                        formatArg = t.message ?: "Không thể đọc tệp sao lưu."
                    )
                )
            }
        }
    }

    fun confirmRestoreBackup(password: CharArray?) {
        val manager = backupManager ?: return
        val confirmState = _uiState.value.backupUiState as? BackupUiState.ConfirmingRestore ?: return
        val inspectResult = confirmState.inspectResult

        _uiState.update { it.copy(backupUiState = BackupUiState.Restoring("Đang kiểm tra toàn vẹn dữ liệu…")) }
        viewModelScope.launch {
            try {
                val summary = manager.restoreFromInspect(
                    inspectResult = inspectResult,
                    password = password,
                    onProgress = { status ->
                        _uiState.update { st ->
                            if (st.backupUiState is BackupUiState.Restoring) {
                                st.copy(backupUiState = BackupUiState.Restoring(status))
                            } else st
                        }
                    }
                )
                withContext(Dispatchers.IO) {
                    runCatching { manager.discardInspectStaging(inspectResult) }
                }
                _uiState.update { it.copy(backupUiState = BackupUiState.RestoreDone(summary)) }
            } catch (err: IllegalArgumentException) {
                _uiState.update {
                    it.copy(
                        backupUiState = BackupUiState.ConfirmingRestore(
                            inspectResult = inspectResult,
                            errorMessage = err.message
                        )
                    )
                }
            } catch (t: Throwable) {
                manager.discardInspectStaging(inspectResult)
                _uiState.update { it.copy(backupUiState = BackupUiState.Idle) }
                _events.send(
                    UiEvent.ShowMessage(
                        R.string.msg_error_raw_text,
                        formatArg = t.message ?: "Không thể phục hồi dữ liệu."
                    )
                )
            } finally {
                password?.fill('\u0000')
            }
        }
    }

    fun notifyMessage(messageRes: Int) {
        viewModelScope.launch {
            _events.send(UiEvent.ShowMessage(messageRes))
        }
    }

    companion object {
        fun computeStats(
            books: List<BookWithProgress>,
            nowMillis: Long,
            totalDigitizedPages: Int = 0
        ): ReadingStats {
            val year = DateFormatters.currentYear(nowMillis)
            var unread = 0
            var reading = 0
            var completed = 0
            var completedThisYear = 0

            books.forEach { item ->
                when (item.book.readingStatus) {
                    ReadingStatus.UNREAD -> unread++
                    ReadingStatus.READING -> reading++
                    ReadingStatus.COMPLETED -> {
                        completed++
                        val doneAt = item.book.completedAt
                        if (doneAt != null && DateFormatters.isInYear(doneAt, year)) {
                            completedThisYear++
                        }
                    }
                }
            }

            return ReadingStats(
                totalBooks = books.size,
                unreadCount = unread,
                readingCount = reading,
                completedCount = completed,
                completedThisYear = completedThisYear,
                currentYear = year,
                totalDigitizedPages = totalDigitizedPages
            )
        }
    }
}

class MementoViewModelFactory(
    private val repository: BookRepository,
    private val pageStorage: PageImageStorage,
    private val scannerPreferences: ScannerPreferences = InMemoryScannerPreferences(),
    private val backupManager: LocalBackupManager? = null
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(MementoViewModel::class.java)) {
            return MementoViewModel(repository, pageStorage, scannerPreferences, backupManager) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
    }
}
