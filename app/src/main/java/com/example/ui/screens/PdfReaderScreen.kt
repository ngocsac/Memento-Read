package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.NavigateBefore
import androidx.compose.material.icons.automirrored.outlined.NavigateNext
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.entity.BookPageEntity
import com.example.data.local.entity.BookWithProgress
import com.example.data.local.entity.DraftHighlightStroke
import com.example.data.local.entity.HighlightColor
import com.example.data.local.entity.HighlightPathCodec
import com.example.data.local.entity.PageHighlightEntity
import com.example.data.pdf.PdfPageRenderer
import com.example.data.repository.effectiveFilePath
import kotlin.math.hypot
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
    highlights: List<PageHighlightEntity>,
    initialPageId: Long?,
    onBack: () -> Unit,
    onCurrentPageChange: (Long, Int) -> Unit,
    onSaveHighlights: (Long, Long, List<DraftHighlightStroke>, () -> Unit) -> Unit,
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
    var activeHighlightColor by remember { mutableStateOf<HighlightColor?>(null) }
    val draftHighlightsByPage = remember { mutableStateMapOf<Long, List<DraftHighlightStroke>>() }

    val safeIndex = if (pages.isEmpty()) 0 else pagerState.currentPage.coerceIn(0, pages.lastIndex)
    val currentPageEntity = pages.getOrNull(safeIndex)
    val currentPageId = currentPageEntity?.id
    val pagePaths = remember(pages) { pages.map { it.effectiveFilePath() } }

    val highlightsByPage = remember(highlights) {
        highlights.groupBy { it.pageId }
    }
    val currentSavedCount = currentPageId?.let { highlightsByPage[it]?.size ?: 0 } ?: 0
    val currentDrafts = currentPageId?.let { draftHighlightsByPage[it].orEmpty() }.orEmpty()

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
                    HighlightToolbar(
                        selectedColor = activeHighlightColor,
                        savedCount = currentSavedCount,
                        draftCount = currentDrafts.size,
                        onToggleColor = { color ->
                            activeHighlightColor = if (activeHighlightColor == color) null else color
                        },
                        onUndoDraft = {
                            val pid = currentPageId ?: return@HighlightToolbar
                            val existing = draftHighlightsByPage[pid].orEmpty()
                            if (existing.isNotEmpty()) {
                                val next = existing.dropLast(1)
                                if (next.isEmpty()) draftHighlightsByPage.remove(pid)
                                else draftHighlightsByPage[pid] = next
                            }
                        },
                        onSaveDrafts = {
                            val bId = bookId ?: return@HighlightToolbar
                            val pId = currentPageId ?: return@HighlightToolbar
                            val toSave = draftHighlightsByPage[pId].orEmpty()
                            if (toSave.isNotEmpty()) {
                                onSaveHighlights(bId, pId, toSave) {
                                    draftHighlightsByPage.remove(pId)
                                    activeHighlightColor = null
                                }
                            }
                        }
                    )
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
                    userScrollEnabled = currentPageZoom <= 1.03f && activeHighlightColor == null,
                    beyondViewportPageCount = 1,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("reader_horizontal_pager")
                ) { pageIndex ->
                    val page = pages[pageIndex]
                    val isCurrent = pageIndex == pagerState.currentPage
                    val savedForPage = highlightsByPage[page.id].orEmpty()
                    val draftsForPage = draftHighlightsByPage[page.id].orEmpty()
                    ZoomablePdfPage(
                        page = page,
                        savedHighlights = savedForPage,
                        draftHighlights = draftsForPage,
                        activeHighlightColor = if (isCurrent) activeHighlightColor else null,
                        onAddDraftStroke = { stroke ->
                            val existing = draftHighlightsByPage[page.id].orEmpty()
                            draftHighlightsByPage[page.id] = existing + stroke
                        },
                        onZoomChanged = { zoom ->
                            if (isCurrent) currentPageZoom = zoom
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun HighlightToolbar(
    selectedColor: HighlightColor?,
    savedCount: Int,
    draftCount: Int,
    onToggleColor: (HighlightColor) -> Unit,
    onUndoDraft: () -> Unit,
    onSaveDrafts: () -> Unit
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.BorderColor,
            contentDescription = stringResource(R.string.reader_highlight_label),
            tint = if (selectedColor != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = stringResource(R.string.reader_highlight_label),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        HighlightColor.entries.forEach { color ->
            val labelRes = when (color) {
                HighlightColor.YELLOW -> R.string.reader_highlight_yellow
                HighlightColor.BLUE -> R.string.reader_highlight_blue
                HighlightColor.PINK -> R.string.reader_highlight_pink
            }
            val colorLabel = stringResource(labelRes)
            val cd = stringResource(R.string.reader_highlight_color_cd, colorLabel)
            val isSelected = selectedColor == color
            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = { onToggleColor(color) })
                    .semantics { contentDescription = cd }
                    .testTag("highlight_color_${color.name.lowercase()}"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isSelected) 32.dp else 26.dp)
                        .clip(CircleShape)
                        .background(Color(color.colorArgb))
                        .border(
                            width = if (isSelected) 2.5.dp else 1.dp,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Outlined.Check,
                            contentDescription = null,
                            tint = Color(0xFF1A2A20),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        if (draftCount > 0) {
            IconButton(
                onClick = onUndoDraft,
                modifier = Modifier.testTag("highlight_undo_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Undo,
                    contentDescription = stringResource(R.string.reader_highlight_undo),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            Button(
                onClick = onSaveDrafts,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                modifier = Modifier.testTag("highlight_save_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.reader_highlight_save),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1
                )
            }
        } else if (savedCount > 0) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.testTag("highlight_saved_count_badge")
            ) {
                Text(
                    text = stringResource(R.string.reader_highlight_saved_count, savedCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun ZoomablePdfPage(
    page: BookPageEntity,
    savedHighlights: List<PageHighlightEntity>,
    draftHighlights: List<DraftHighlightStroke>,
    activeHighlightColor: HighlightColor?,
    onAddDraftStroke: (DraftHighlightStroke) -> Unit,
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

    val decodedSaved = remember(savedHighlights) {
        savedHighlights.map { entity ->
            Triple(
                Color(HighlightColor.fromHex(entity.colorHex).colorArgb),
                HighlightPathCodec.decode(entity.pointsJson),
                entity.strokeWidthRatio
            )
        }
    }

    var scale by remember(page.id) { mutableFloatStateOf(1f) }
    var offset by remember(page.id) { mutableStateOf(Offset.Zero) }
    var activeStrokePoints by remember(page.id, activeHighlightColor) {
        mutableStateOf<List<Pair<Float, Float>>>(emptyList())
    }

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
                val bmp = bitmap!!
                val imgAspect = if (bmp.height > 0) bmp.width.toFloat() / bmp.height.toFloat() else 0.707f
                val containerModifier = Modifier
                    .fillMaxSize()
                    .let { mod ->
                        if (activeHighlightColor == null) {
                            mod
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
                                )
                        } else {
                            mod
                        }
                    }

                BoxWithConstraints(
                    modifier = containerModifier,
                    contentAlignment = Alignment.Center
                ) {
                    val containerAspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else imgAspect
                    val (fitW, fitH) = if (containerAspect > imgAspect) {
                        (maxHeight * imgAspect) to maxHeight
                    } else {
                        maxWidth to (maxWidth / imgAspect)
                    }

                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .size(width = fitW, height = fitH)
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y
                            )
                            .clip(RoundedCornerShape(4.dp))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .let { boxMod ->
                                    if (activeHighlightColor != null) {
                                        boxMod.pointerInput(page.id, activeHighlightColor) {
                                            detectDragGestures(
                                                onDragStart = { startOffset ->
                                                    val nx = (startOffset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                    val ny = (startOffset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                    activeStrokePoints = listOf(nx to ny)
                                                },
                                                onDrag = { change, _ ->
                                                    change.consume()
                                                    val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                    val ny = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                                    val prev = activeStrokePoints.lastOrNull()
                                                    if (prev == null || hypot(nx - prev.first, ny - prev.second) >= 0.005f) {
                                                        activeStrokePoints = activeStrokePoints + (nx to ny)
                                                    }
                                                },
                                                onDragEnd = {
                                                    val pts = activeStrokePoints
                                                    activeStrokePoints = emptyList()
                                                    if (pts.isNotEmpty()) {
                                                        val finalized = if (pts.size == 1) {
                                                            val p = pts.first()
                                                            listOf(p, (p.first + 0.004f).coerceAtMost(1f) to p.second)
                                                        } else {
                                                            pts
                                                        }
                                                        onAddDraftStroke(
                                                            DraftHighlightStroke(
                                                                color = activeHighlightColor,
                                                                points = finalized
                                                            )
                                                        )
                                                    }
                                                },
                                                onDragCancel = {
                                                    activeStrokePoints = emptyList()
                                                }
                                            )
                                        }
                                    } else {
                                        boxMod
                                    }
                                }
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = stringResource(R.string.detail_page_thumb_cd, page.pageNumber),
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier.fillMaxSize()
                            )

                            Canvas(modifier = Modifier.fillMaxSize()) {
                                fun drawHighlightPolyline(
                                    color: Color,
                                    points: List<Pair<Float, Float>>,
                                    widthRatio: Float
                                ) {
                                    if (points.isEmpty()) return
                                    val strokePx = (size.height * widthRatio).coerceAtLeast(6f)
                                    val path = Path().apply {
                                        val first = points.first()
                                        moveTo(first.first * size.width, first.second * size.height)
                                        if (points.size == 1) {
                                            lineTo((first.first + 0.004f) * size.width, first.second * size.height)
                                        } else {
                                            for (i in 1 until points.size) {
                                                val pt = points[i]
                                                lineTo(pt.first * size.width, pt.second * size.height)
                                            }
                                        }
                                    }
                                    drawPath(
                                        path = path,
                                        color = color.copy(alpha = 0.38f),
                                        style = Stroke(
                                            width = strokePx,
                                            cap = StrokeCap.Round,
                                            join = StrokeJoin.Round
                                        )
                                    )
                                }

                                decodedSaved.forEach { (color, pts, ratio) ->
                                    drawHighlightPolyline(color, pts, ratio)
                                }
                                draftHighlights.forEach { draft ->
                                    drawHighlightPolyline(
                                        Color(draft.color.colorArgb),
                                        draft.points,
                                        draft.strokeWidthRatio
                                    )
                                }
                                if (activeHighlightColor != null && activeStrokePoints.isNotEmpty()) {
                                    drawHighlightPolyline(
                                        Color(activeHighlightColor.colorArgb),
                                        activeStrokePoints,
                                        DraftHighlightStroke.DEFAULT_STROKE_WIDTH_RATIO
                                    )
                                }
                            }
                        }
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
