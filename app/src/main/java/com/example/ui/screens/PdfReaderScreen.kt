package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.NavigateBefore
import androidx.compose.material.icons.automirrored.outlined.NavigateNext
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.entity.BookPageEntity
import com.example.data.local.entity.BookWithProgress
import com.example.data.pdf.PdfPageRenderer
import com.example.data.repository.effectiveFilePath
import kotlinx.coroutines.launch

/**
 * Trình đọc PDF tối giản (KHÔNG có OCR hay tìm kiếm văn bản):
 * - Bộ đệm LruCache 6 trang, preload ngầm trang trước/sau, gắn renderToken chống đè trang cũ.
 * - Các công cụ chỉnh sửa (nhảy trang/xóa trang) thu gọn vào nút "Chỉnh sửa".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfReaderScreen(
    bookWithProgress: BookWithProgress?,
    pages: List<BookPageEntity>,
    initialPageId: Long?,
    onBack: () -> Unit,
    onCurrentPageChange: (Long, Int) -> Unit,
    onRequestDeletePage: (BookPageEntity) -> Unit,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val bookId = bookWithProgress?.book?.id
    val initialIndex = remember(pages.size, initialPageId) {
        when {
            pages.isEmpty() -> 0
            initialPageId != null -> pages.indexOfFirst { it.id == initialPageId }.coerceAtLeast(0)
            else -> ((bookWithProgress?.progress?.currentPage ?: 1) - 1).coerceIn(0, pages.lastIndex)
        }
    }

    val pagerState = rememberPagerState(
        initialPage = initialIndex,
        pageCount = { pages.size }
    )
    val coroutineScope = rememberCoroutineScope()

    var currentPageZoom by remember(pagerState.currentPage) { mutableFloatStateOf(1f) }
    var showJumpDialog by remember { mutableStateOf(false) }
    var isEditToolsExpanded by remember { mutableStateOf(false) }

    val safeIndex = if (pages.isEmpty()) 0 else pagerState.currentPage.coerceIn(0, pages.lastIndex)
    val currentPageEntity = pages.getOrNull(safeIndex)
    val pagePaths = remember(pages) { pages.map { it.effectiveFilePath() } }

    LaunchedEffect(bookId, currentPageEntity?.pageNumber) {
        val number = currentPageEntity?.pageNumber ?: return@LaunchedEffect
        if (bookId != null) {
            onCurrentPageChange(bookId, number)
        }
    }

    LaunchedEffect(safeIndex, pagePaths) {
        if (pagePaths.isNotEmpty()) {
            PdfPageRenderer.preloadAdjacentPages(pagePaths, safeIndex, targetMaxWidthPx = 1800)
        }
    }

    if (showJumpDialog && pages.isNotEmpty()) {
        JumpToPageDialog(
            totalPages = pages.size,
            currentPage = safeIndex + 1,
            onJump = { targetPage ->
                showJumpDialog = false
                coroutineScope.launch {
                    pagerState.scrollToPage((targetPage - 1).coerceIn(0, pages.lastIndex))
                }
            },
            onDismiss = { showJumpDialog = false }
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    val label = if (pages.isNotEmpty()) {
                        stringResource(R.string.reader_page_badge, safeIndex + 1, pages.size)
                    } else {
                        bookWithProgress?.book?.title.orEmpty()
                    }
                    Surface(
                        onClick = { if (pages.isNotEmpty()) showJumpDialog = true },
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.testTag("reader_page_jump_badge")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (pages.isNotEmpty()) {
                                Icon(
                                    imageVector = Icons.Outlined.Pin,
                                    contentDescription = stringResource(R.string.reader_jump_cd),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("reader_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.detail_back_cd)
                        )
                    }
                },
                actions = {
                    if (pages.isNotEmpty()) {
                        TextButton(
                            onClick = { isEditToolsExpanded = !isEditToolsExpanded },
                            modifier = Modifier.testTag("reader_edit_toggle_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.reader_edit_btn))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        bottomBar = {
            if (pages.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .navigationBarsPadding()
                ) {
                    val progressRatio = ((safeIndex + 1).toFloat() / pages.size.toFloat()).coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progressRatio)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (safeIndex > 0) {
                                    coroutineScope.launch { pagerState.animateScrollToPage(safeIndex - 1) }
                                }
                            },
                            enabled = safeIndex > 0,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.testTag("reader_prev_page_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.NavigateBefore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(stringResource(R.string.reader_prev_page))
                        }

                        TextButton(
                            onClick = { showJumpDialog = true },
                            modifier = Modifier.testTag("reader_bottom_jump_button")
                        ) {
                            Text(
                                text = "${safeIndex + 1} / ${pages.size}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                if (safeIndex < pages.lastIndex) {
                                    coroutineScope.launch { pagerState.animateScrollToPage(safeIndex + 1) }
                                }
                            },
                            enabled = safeIndex < pages.lastIndex,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.testTag("reader_next_page_button")
                        ) {
                            Text(stringResource(R.string.reader_next_page))
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.NavigateNext,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        if (pages.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.reader_empty_pages),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    OutlinedButton(onClick = onBack) {
                        Text(stringResource(R.string.detail_back_cd))
                    }
                }
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AnimatedVisibility(visible = isEditToolsExpanded && currentPageEntity != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { showJumpDialog = true },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("reader_edit_jump_button")
                        ) {
                            Icon(Icons.Outlined.Pin, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.reader_jump_dialog_title))
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = { currentPageEntity?.let(onRequestDeletePage) },
                            modifier = Modifier.testTag("reader_delete_page_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = stringResource(R.string.detail_page_delete_cd),
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.reader_delete_page_confirm),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                HorizontalPager(
                    state = pagerState,
                    userScrollEnabled = currentPageZoom <= 1.03f,
                    beyondViewportPageCount = 1,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("reader_horizontal_pager")
                ) { pageIndex ->
                    val page = pages[pageIndex]
                    val isCurrent = pageIndex == pagerState.currentPage
                    ZoomablePdfPage(
                        page = page,
                        onZoomChanged = { zoom ->
                            if (isCurrent) currentPageZoom = zoom
                        }
                    )
                }

                if (currentPageZoom <= 1.03f) {
                    Surface(
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.88f),
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.reader_zoom_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomablePdfPage(
    page: BookPageEntity,
    onZoomChanged: (Float) -> Unit
) {
    val filePath = page.effectiveFilePath()
    var bitmap by remember(filePath) { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember(filePath) { mutableStateOf(true) }
    var activeToken by remember(filePath) { mutableLongStateOf(0L) }

    LaunchedEffect(filePath) {
        val token = PdfPageRenderer.nextRenderToken()
        activeToken = token
        isLoading = true
        val rendered = PdfPageRenderer.renderPage(
            path = filePath,
            targetMaxWidthPx = 1800,
            renderToken = token
        )
        if (activeToken == token) {
            bitmap = rendered
            isLoading = false
        }
    }

    var scale by remember(page.id) { mutableFloatStateOf(1f) }
    var offset by remember(page.id) { mutableStateOf(Offset.Zero) }

    val transformableState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextScale = (scale * zoomChange).coerceIn(1f, 4f)
        scale = nextScale
        offset = if (nextScale > 1.03f) {
            Offset(
                x = (offset.x + panChange.x).coerceIn(-1200f, 1200f),
                y = (offset.y + panChange.y).coerceIn(-1600f, 1600f)
            )
        } else {
            Offset.Zero
        }
        onZoomChanged(nextScale)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        when {
            isLoading -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp
                    )
                    Text(
                        text = stringResource(R.string.reader_opening_pdf),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            bitmap == null -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BrokenImage,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(34.dp)
                    )
                    Text(
                        text = stringResource(R.string.reader_file_missing),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }

            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(page.id) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1.05f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.2f
                                    }
                                    onZoomChanged(scale)
                                }
                            )
                        }
                        .transformable(
                            state = transformableState,
                            lockRotationOnZoomPan = true,
                            canPan = { scale > 1.03f }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y
                            )
                            .clip(RoundedCornerShape(4.dp))
                    ) {
                        Image(
                            bitmap = bitmap!!.asImageBitmap(),
                            contentDescription = stringResource(R.string.detail_page_thumb_cd, page.pageNumber),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun JumpToPageDialog(
    totalPages: Int,
    currentPage: Int,
    onJump: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    var inputText by remember { mutableStateOf(currentPage.toString()) }
    var showError by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.reader_jump_dialog_title),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            OutlinedTextField(
                value = inputText,
                onValueChange = { raw ->
                    inputText = raw.filter { ch -> ch.isDigit() }
                    showError = false
                },
                label = {
                    Text(stringResource(R.string.reader_jump_dialog_label, totalPages))
                },
                isError = showError,
                supportingText = if (showError) {
                    { Text(stringResource(R.string.reader_jump_error_range, totalPages)) }
                } else {
                    null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reader_jump_input")
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val number = inputText.toIntOrNull()
                    if (number != null && number in 1..totalPages) {
                        onJump(number)
                    } else {
                        showError = true
                    }
                },
                modifier = Modifier.testTag("reader_jump_confirm_button")
            ) {
                Text(stringResource(R.string.reader_jump_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.delete_dialog_cancel))
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    )
}
