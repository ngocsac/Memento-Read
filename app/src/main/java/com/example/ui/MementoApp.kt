package com.example.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FabPosition
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.local.entity.BookPageEntity
import com.example.data.pdf.PdfExporter
import com.example.data.storage.PageImageStorage
import com.example.ui.components.BackupRestoreDialogHost
import com.example.ui.components.BulkDeletePagesConfirmDialog
import com.example.ui.components.DeleteBookConfirmDialog
import com.example.ui.components.DeletePageConfirmDialog
import com.example.ui.components.ExportPdfDialogHost
import com.example.ui.components.ReplacePageSourceDialog
import com.example.ui.screens.BatchCameraScannerScreen
import com.example.ui.screens.BatchReviewScreen
import com.example.ui.screens.BookDetailScreen
import com.example.ui.screens.BookFormScreen
import com.example.ui.screens.ContinueReadingScreen
import com.example.ui.screens.DocumentsToPdfScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.PageListScreen
import com.example.ui.screens.PageScannerScreen
import com.example.ui.screens.PdfReaderScreen
import com.example.ui.screens.StatisticsScreen
import com.example.ui.state.AppDestination
import com.example.ui.state.MainTab
import com.example.ui.state.UiEvent
import com.example.ui.viewmodel.MementoViewModel
import java.io.File

private data class NavDestinationItem(
    val tab: MainTab,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val primaryTabs = listOf(
    NavDestinationItem(
        tab = MainTab.LIBRARY,
        labelRes = R.string.nav_library,
        selectedIcon = Icons.Filled.Book,
        unselectedIcon = Icons.Outlined.Book,
        testTag = "nav_tab_library"
    ),
    NavDestinationItem(
        tab = MainTab.CONTINUE,
        labelRes = R.string.nav_continue,
        selectedIcon = Icons.AutoMirrored.Filled.MenuBook,
        unselectedIcon = Icons.AutoMirrored.Outlined.MenuBook,
        testTag = "nav_tab_continue"
    ),
    NavDestinationItem(
        tab = MainTab.STATS,
        labelRes = R.string.nav_stats,
        selectedIcon = Icons.Filled.BarChart,
        unselectedIcon = Icons.Outlined.BarChart,
        testTag = "nav_tab_stats"
    )
)

@Composable
fun MementoApp(
    viewModel: MementoViewModel,
    pageStorage: PageImageStorage,
    onRestoreCompleted: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    // Trạng thái tạm cho các SAF launcher (Xuất PDF, Sao lưu ZIP, Thay thế trang)
    var pendingBackupFileName by remember { mutableStateOf<String?>(null) }
    var pendingBackupPassword by remember { mutableStateOf<CharArray?>(null) }
    var pendingReplacePage by remember { mutableStateOf<BookPageEntity?>(null) }
    var pendingReplaceCameraFile by remember { mutableStateOf<File?>(null) }

    val exportPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            viewModel.startExportPdfToUri(context, uri)
        }
    }

    val backupZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val name = pendingBackupFileName
        val pwd = pendingBackupPassword
        pendingBackupFileName = null
        pendingBackupPassword = null
        if (uri != null && !name.isNullOrBlank()) {
            viewModel.startBackupToUri(uri, name, pwd)
        } else {
            pwd?.fill('\u0000')
        }
    }

    val restoreOpenLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.inspectRestoreBackupUri(uri)
        }
    }

    val backupFolderTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.saveBackupFolder(treeUri)
        }
    }

    val replaceGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val target = pendingReplacePage
        pendingReplacePage = null
        if (uri != null && target != null) {
            viewModel.startReplacePageFromUri(target, uri)
        }
    }

    val replaceCameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val target = pendingReplacePage
        val tempFile = pendingReplaceCameraFile
        pendingReplacePage = null
        pendingReplaceCameraFile = null
        if (success && target != null && tempFile != null && tempFile.exists() && tempFile.length() > 0L) {
            viewModel.startReplacePageFromCameraFile(target, tempFile)
        } else {
            pageStorage.deleteTempFile(tempFile)
        }
    }

    fun launchReplaceCamera(targetPage: BookPageEntity) {
        val tempFile = pageStorage.createTempCameraCaptureFile()
        pendingReplacePage = targetPage
        pendingReplaceCameraFile = tempFile
        val photoUri = runCatching { pageStorage.uriForTempCaptureFile(tempFile) }.getOrNull()
        if (photoUri == null) {
            pageStorage.deleteTempFile(tempFile)
            pendingReplacePage = null
            pendingReplaceCameraFile = null
            viewModel.notifyMessage(R.string.msg_camera_unavailable)
            return
        }
        try {
            replaceCameraLauncher.launch(photoUri)
        } catch (_: ActivityNotFoundException) {
            pageStorage.deleteTempFile(tempFile)
            pendingReplacePage = null
            pendingReplaceCameraFile = null
            viewModel.notifyMessage(R.string.msg_camera_unavailable)
        }
    }

    val replaceCameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val target = pendingReplacePage
        if (granted && target != null) {
            launchReplaceCamera(target)
        } else {
            pendingReplacePage = null
            viewModel.notifyMessage(R.string.msg_camera_permission_denied)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is UiEvent.ShowMessage -> {
                    val message = when {
                        event.formatIntArg != null && event.formatArg != null ->
                            context.getString(event.messageRes, event.formatIntArg, event.formatArg)
                        event.formatArg != null -> context.getString(event.messageRes, event.formatArg)
                        event.formatIntArg != null -> context.getString(event.messageRes, event.formatIntArg)
                        else -> context.getString(event.messageRes)
                    }
                    snackbarHostState.showSnackbar(message)
                }
            }
        }
    }

    uiState.bookPendingDeletion?.let { target ->
        DeleteBookConfirmDialog(
            bookTitle = target.book.title,
            onConfirm = viewModel::confirmDeleteBook,
            onDismiss = viewModel::cancelDeleteBook
        )
    }

    uiState.pagePendingDeletion?.let { targetPage ->
        DeletePageConfirmDialog(
            pageNumber = targetPage.pageNumber,
            onConfirm = viewModel::confirmDeletePage,
            onDismiss = viewModel::cancelDeletePage
        )
    }

    if (uiState.pagesPendingBulkDeletion.isNotEmpty()) {
        BulkDeletePagesConfirmDialog(
            count = uiState.pagesPendingBulkDeletion.size,
            onConfirm = viewModel::confirmBulkDeletePages,
            onDismiss = viewModel::cancelBulkDeletePages
        )
    }

    uiState.pagePendingReplacement?.let { targetPage ->
        ReplacePageSourceDialog(
            pageNumber = targetPage.pageNumber,
            onPickCamera = {
                viewModel.dismissReplacePageDialog()
                val hasPerm = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
                if (hasPerm) {
                    launchReplaceCamera(targetPage)
                } else {
                    pendingReplacePage = targetPage
                    replaceCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                }
            },
            onPickGallery = {
                viewModel.dismissReplacePageDialog()
                pendingReplacePage = targetPage
                replaceGalleryLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onDismiss = viewModel::dismissReplacePageDialog
        )
    }

    ExportPdfDialogHost(
        state = uiState.exportPdfState,
        onModeChange = viewModel::updateExportMode,
        onRangeChange = viewModel::updateExportRange,
        onFileNameChange = viewModel::updateExportFileName,
        onConfirmSaveLocation = { suggestedFileName ->
            val check = viewModel.resolvePagesForCurrentExport()
            check.onSuccess { (_, safeName) ->
                exportPdfLauncher.launch(safeName.ifBlank { suggestedFileName })
            }.onFailure { err ->
                viewModel.setExportConfigError(err.message ?: "Cấu hình xuất PDF không hợp lệ.")
            }
        },
        onCancelExport = viewModel::cancelActiveExport,
        onSharePdf = { summary ->
            val shareIntent = PdfExporter.createShareIntent(context, summary)
            if (shareIntent == null) {
                viewModel.notifyMessage(R.string.msg_error_generic)
            } else {
                try {
                    context.startActivity(shareIntent)
                } catch (_: ActivityNotFoundException) {
                    viewModel.notifyMessage(R.string.msg_error_generic)
                }
            }
        },
        onDismiss = viewModel::dismissExportPdfDialog
    )

    BackupRestoreDialogHost(
        state = uiState.backupUiState,
        onStartBackup = { fileName, password ->
            val clean = fileName.trim().ifEmpty { "MementoRead_Backup" }
            val zipName = if (clean.endsWith(".zip", ignoreCase = true)) clean else "$clean.zip"
            pendingBackupFileName = zipName
            pendingBackupPassword = password
            viewModel.dismissBackupDialog()
            backupZipLauncher.launch(zipName)
        },
        onStartBackupToSavedFolder = { fileName, password ->
            viewModel.startBackupToSavedFolder(fileName, password)
        },
        onPickBackupFolder = {
            backupFolderTreeLauncher.launch(null)
        },
        onClearBackupFolder = viewModel::clearBackupFolder,
        onConfirmRestore = viewModel::confirmRestoreBackup,
        onRestoreFinishedReload = {
            viewModel.dismissBackupDialog()
            onRestoreCompleted()
        },
        onDismiss = viewModel::dismissBackupDialog
    )

    when (val destination = uiState.destination) {
        is AppDestination.BookDetail -> {
            BookDetailScreen(
                bookWithProgress = uiState.selectedDetailBook,
                pages = uiState.activeDetailPages,
                isStagingPages = uiState.isStagingPages,
                onBack = viewModel::navigateBackFromDetail,
                onEdit = viewModel::openEditBookForm,
                onDelete = viewModel::requestDeleteBook,
                onStatusChange = viewModel::updateBookStatus,
                onPageChange = { id, page -> viewModel.updateCurrentPage(id, page, showToast = true) },
                onUpdateCoverFromUri = viewModel::updateBookCoverFromUri,
                onRemoveCover = viewModel::removeBookCover,
                onSelectUrisForBatch = viewModel::startBatchFromUris,
                onOpenBatchCamera = viewModel::openBatchCamera,
                onOpenPdfReader = viewModel::openPdfReader,
                onOpenPageList = viewModel::openPageList,
                onOpenExportPdf = viewModel::openExportPdfDialog,
                snackbarHostState = snackbarHostState,
                modifier = modifier
            )
        }

        is AppDestination.DocumentsToPdf -> {
            DocumentsToPdfScreen(
                activeBook = uiState.selectedDetailBook,
                allBooks = uiState.allBooks,
                pages = uiState.activeDetailPages,
                isStagingPages = uiState.isStagingPages,
                onBack = viewModel::navigateBackFromDocumentsToPdf,
                onSelectTargetBook = viewModel::selectDocumentsToPdfBook,
                onCreateNewScanDocument = viewModel::createNewScanDocument,
                onOpenBookDetail = viewModel::openBookDetail,
                onSelectUrisForBatch = viewModel::startBatchFromUris,
                onOpenBatchCamera = viewModel::openBatchCamera,
                onOpenPdfReader = viewModel::openPdfReader,
                onOpenPageList = viewModel::openPageList,
                onOpenExportPdf = viewModel::openExportPdfDialog,
                snackbarHostState = snackbarHostState,
                modifier = modifier
            )
        }

        is AppDestination.PageList -> {
            PageListScreen(
                bookWithProgress = uiState.selectedDetailBook,
                pages = uiState.activeDetailPages,
                isMultiSelect = uiState.isMultiSelectPages,
                selectedPageIds = uiState.selectedPageIds,
                onBack = viewModel::navigateBackFromPageList,
                onOpenPdfReader = viewModel::openPdfReader,
                onOpenExportPdf = viewModel::openExportPdfDialog,
                onToggleMultiSelect = viewModel::toggleMultiSelectPages,
                onTogglePageSelection = viewModel::togglePageSelection,
                onSelectAllPages = viewModel::selectAllDetailPages,
                onSelectClusterPages = viewModel::selectPageIds,
                onClearSelectedPages = viewModel::clearSelectedDetailPages,
                onRequestBulkDelete = viewModel::requestBulkDeleteSelectedPages,
                onRequestReplacePage = viewModel::requestReplacePage,
                onMovePageUp = viewModel::movePageUp,
                onMovePageDown = viewModel::movePageDown,
                onRequestDeletePage = viewModel::requestDeletePage,
                snackbarHostState = snackbarHostState,
                modifier = modifier
            )
        }

        is AppDestination.BatchCameraScanner -> {
            val batch = uiState.batchScanState
            if (batch != null) {
                BatchCameraScannerScreen(
                    batchState = batch,
                    pageStorage = pageStorage,
                    onToggleAutoCapture = viewModel::toggleBatchAutoCapture,
                    onToggleNormalizeA4 = viewModel::toggleNormalizeA4,
                    onToggleAutoFlattenShadowRemoval = viewModel::toggleAutoFlattenShadowRemoval,
                    onSelectEnhanceMode = viewModel::setBatchEnhanceMode,
                    onCreateCaptureFile = viewModel::createBatchCaptureFile,
                    onPageCaptured = viewModel::appendCapturedBatchFile,
                    onPickImagesInstead = viewModel::startBatchFromUris,
                    onOpenReview = viewModel::openBatchReview,
                    onDiscardAndClose = viewModel::discardBatchScan,
                    onNotifyMessage = viewModel::notifyMessage,
                    snackbarHostState = snackbarHostState,
                    modifier = modifier
                )
            } else {
                LaunchedEffect(Unit) { viewModel.navigateBackFromDetail() }
            }
        }

        is AppDestination.BatchReview -> {
            val batch = uiState.batchScanState
            if (batch != null) {
                BatchReviewScreen(
                    batchState = batch,
                    pageStorage = pageStorage,
                    onAddMoreScan = { viewModel.openBatchCamera(batch.bookId) },
                    onAddMoreImages = { uris -> viewModel.startBatchFromUris(batch.bookId, uris) },
                    onSelectEnhanceMode = viewModel::setBatchEnhanceMode,
                    onToggleNormalizeA4 = viewModel::toggleNormalizeA4,
                    onToggleAutoFlattenShadowRemoval = viewModel::toggleAutoFlattenShadowRemoval,
                    onEditDraft = viewModel::openEditBatchDraft,
                    onRemoveDraft = viewModel::removeBatchDraft,
                    onConvertAllToPdf = viewModel::convertBatchToPdf,
                    onDiscardAll = viewModel::discardBatchScan,
                    snackbarHostState = snackbarHostState,
                    modifier = modifier
                )
            } else {
                LaunchedEffect(Unit) { viewModel.navigateBackFromDetail() }
            }
        }

        is AppDestination.PageScanner -> {
            val batch = uiState.batchScanState
            val draft = batch?.editingDraft
            val replaceId = destination.replacePageId
            if (batch != null && draft != null) {
                PageScannerScreen(
                    draft = draft,
                    draftIndex = batch.editingDraftIndex,
                    totalCount = batch.totalCount,
                    initialEnhanceMode = batch.enhanceMode,
                    initialNormalizeA4 = batch.normalizeA4,
                    initialAutoFlattenShadowRemoval = batch.autoFlattenShadowRemoval,
                    replacePageNumber = destination.replacePageNumber,
                    isCommittingReplace = replaceId != null && batch.isConverting,
                    pageStorage = pageStorage,
                    onClose = viewModel::closeDraftEditor,
                    onSaveDraft = { draftId, quad, rot, mode, a4, shadow, brightness, contrast ->
                        if (replaceId != null) {
                            viewModel.commitReplacePageEdit(
                                replacePageId = replaceId,
                                draftId = draftId,
                                quad = quad,
                                rotationDegrees = rot,
                                enhanceMode = mode,
                                normalizeA4 = a4,
                                autoFlattenShadowRemoval = shadow,
                                brightness = brightness,
                                contrast = contrast
                            )
                        } else {
                            viewModel.saveBatchDraftEdit(
                                draftId = draftId,
                                quad = quad,
                                rotationDegrees = rot,
                                enhanceMode = mode,
                                normalizeA4 = a4,
                                autoFlattenShadowRemoval = shadow,
                                brightness = brightness,
                                contrast = contrast
                            )
                        }
                    },
                    snackbarHostState = snackbarHostState,
                    modifier = modifier
                )
            } else {
                LaunchedEffect(Unit) {
                    if (replaceId != null) viewModel.closeDraftEditor() else viewModel.openBatchReview()
                }
            }
        }

        is AppDestination.PdfReader -> {
            PdfReaderScreen(
                bookWithProgress = uiState.selectedDetailBook,
                pages = uiState.activeDetailPages,
                highlights = uiState.activeDetailHighlights,
                initialPageId = destination.initialPageId,
                onBack = viewModel::navigateBackFromReader,
                onCurrentPageChange = { id, page -> viewModel.updateCurrentPage(id, page, showToast = false) },
                onSaveHighlights = viewModel::savePageHighlights,
                onRequestDeletePage = viewModel::requestDeletePage,
                snackbarHostState = snackbarHostState,
                modifier = modifier
            )
        }

        is AppDestination.BookForm -> {
            BookFormScreen(
                formState = uiState.formState,
                onClose = viewModel::closeBookForm,
                onTitleChange = viewModel::onFormTitleChange,
                onAuthorChange = viewModel::onFormAuthorChange,
                onDescriptionChange = viewModel::onFormDescriptionChange,
                onSourceChange = viewModel::onFormSourceChange,
                onStatusChange = viewModel::onFormStatusChange,
                onTotalPagesChange = viewModel::onFormTotalPagesChange,
                onCurrentPageChange = viewModel::onFormCurrentPageChange,
                onPickCoverUri = viewModel::onFormPickCoverUri,
                onRemoveCover = viewModel::onFormRemoveCover,
                onSave = viewModel::saveBookForm,
                snackbarHostState = snackbarHostState,
                modifier = modifier
            )
        }

        AppDestination.Home -> {
            BoxWithConstraints(modifier = modifier.fillMaxSize()) {
                val useNavigationRail = maxWidth >= 840.dp

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    bottomBar = {
                        if (!useNavigationRail) {
                            MementoBottomBar(
                                activeTab = uiState.activeTab,
                                onSelectTab = viewModel::selectTab
                            )
                        }
                    },
                    floatingActionButtonPosition = FabPosition.Center,
                    floatingActionButton = {
                        if (uiState.activeTab == MainTab.LIBRARY) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                OutlinedButton(
                                    onClick = viewModel::openDocumentsToPdf,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                        contentColor = MaterialTheme.colorScheme.primary
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("fab_scan_book")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DocumentScanner,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "+ " + stringResource(R.string.library_scan_book),
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Button(
                                    onClick = viewModel::openAddBookForm,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("fab_add_book")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "+ " + stringResource(R.string.library_add_book),
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (useNavigationRail) {
                            MementoNavRail(
                                activeTab = uiState.activeTab,
                                onSelectTab = viewModel::selectTab
                            )
                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }

                        when (uiState.activeTab) {
                            MainTab.LIBRARY -> LibraryScreen(
                                uiState = uiState,
                                onAddBookClick = viewModel::openAddBookForm,
                                onBookClick = viewModel::openBookDetail,
                                onFilterChange = viewModel::setLibraryFilter,
                                onToggleSearch = viewModel::toggleSearch,
                                onSearchQueryChange = viewModel::updateSearchQuery,
                                onRetryLoad = viewModel::retryLoad,
                                modifier = Modifier.weight(1f)
                            )

                            MainTab.CONTINUE -> ContinueReadingScreen(
                                uiState = uiState,
                                onBookClick = viewModel::openBookDetail,
                                onStartReading = viewModel::startReading,
                                onGoToLibrary = { viewModel.selectTab(MainTab.LIBRARY) },
                                modifier = Modifier.weight(1f)
                            )

                            MainTab.STATS -> StatisticsScreen(
                                stats = uiState.stats,
                                totalStorageBytes = uiState.totalStorageBytes,
                                onBackupClick = viewModel::openBackupDialog,
                                onRestoreClick = {
                                    restoreOpenLauncher.launch(
                                        arrayOf("application/zip", "application/octet-stream")
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MementoBottomBar(
    activeTab: MainTab,
    onSelectTab: (MainTab) -> Unit
) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
        NavigationBar(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
            windowInsets = WindowInsets.navigationBars,
            tonalElevation = 0.dp
        ) {
            primaryTabs.forEach { item ->
                val selected = activeTab == item.tab
                NavigationBarItem(
                    selected = selected,
                    onClick = { onSelectTab(item.tab) },
                    icon = {
                        Icon(
                            imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                            contentDescription = stringResource(item.labelRes)
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(item.labelRes),
                            style = MaterialTheme.typography.labelMedium
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier.testTag(item.testTag)
                )
            }
        }
    }
}

@Composable
private fun MementoNavRail(
    activeTab: MainTab,
    onSelectTab: (MainTab) -> Unit
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxHeight()
    ) {
        primaryTabs.forEach { item ->
            val selected = activeTab == item.tab
            NavigationRailItem(
                selected = selected,
                onClick = { onSelectTab(item.tab) },
                icon = {
                    Icon(
                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                        contentDescription = stringResource(item.labelRes)
                    )
                },
                label = {
                    Text(
                        text = stringResource(item.labelRes),
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                modifier = Modifier.testTag(item.testTag)
            )
        }
    }
}
