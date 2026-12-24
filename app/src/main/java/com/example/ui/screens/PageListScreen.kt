package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.entity.BookPageEntity
import com.example.data.local.entity.BookWithProgress
import com.example.data.pdf.CompactPdfWriter
import com.example.data.pdf.PdfPageRenderer
import com.example.data.repository.effectiveFilePath
import java.io.File
import kotlinx.coroutines.launch

/**
 * Hỗ trợ phân cụm trang (mặc định 50 trang/cụm) cho sách dày vài trăm trang.
 */
object PageClusterHelper {
    const val CLUSTER_SIZE = 50

    data class PageCluster(
        val index: Int,
        val startPage: Int,
        val endPage: Int
    )

    fun buildClusters(totalPages: Int, clusterSize: Int = CLUSTER_SIZE): List<PageCluster> {
        if (totalPages <= 0 || clusterSize <= 0) return emptyList()
        val result = ArrayList<PageCluster>()
        var start = 1
        var idx = 0
        while (start <= totalPages) {
            val end = (start + clusterSize - 1).coerceAtMost(totalPages)
            result.add(PageCluster(index = idx, startPage = start, endPage = end))
            start = end + 1
            idx++
        }
        return result
    }

    fun filterPagesByCluster(
        pages: List<BookPageEntity>,
        cluster: PageCluster?
    ): List<BookPageEntity> {
        if (cluster == null) return pages
        return pages.filter { it.pageNumber in cluster.startPage..cluster.endPage }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageListScreen(
    bookWithProgress: BookWithProgress?,
    pages: List<BookPageEntity>,
    isMultiSelect: Boolean,
    selectedPageIds: Set<Long>,
    onBack: () -> Unit,
    onOpenPdfReader: (Long, Long?) -> Unit,
    onOpenExportPdf: (Long, String, Set<Long>) -> Unit,
    onToggleMultiSelect: () -> Unit,
    onTogglePageSelection: (Long) -> Unit,
    onSelectAllPages: () -> Unit,
    onSelectClusterPages: (Set<Long>) -> Unit,
    onClearSelectedPages: () -> Unit,
    onRequestBulkDelete: () -> Unit,
    onRequestReplacePage: (BookPageEntity) -> Unit,
    onMovePageUp: (Long, Long) -> Unit,
    onMovePageDown: (Long, Long) -> Unit,
    onRequestDeletePage: (BookPageEntity) -> Unit,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier
) {
    val book = bookWithProgress?.book
    val bookId = book?.id ?: 0L
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()

    val totalPdfBytes = remember(pages) {
        pages.sumOf { page ->
            val path = page.effectiveFilePath() ?: return@sumOf 0L
            File(path).takeIf { it.exists() }?.length() ?: 0L
        }
    }

    val clusters = remember(pages.size) { PageClusterHelper.buildClusters(pages.size) }
    // -1 = Tất cả, >= 0 là chỉ số cụm
    var selectedClusterIdx by remember { mutableIntStateOf(-1) }
    val activeCluster = clusters.getOrNull(selectedClusterIdx)

    val displayedPages by remember(pages, activeCluster) {
        derivedStateOf { PageClusterHelper.filterPagesByCluster(pages, activeCluster) }
    }

    var showJumpDialog by remember { mutableStateOf(false) }

    BackHandler {
        if (isMultiSelect) onToggleMultiSelect() else onBack()
    }

    if (showJumpDialog && pages.isNotEmpty()) {
        JumpToPageDialog(
            maxPage = pages.size,
            onDismiss = { showJumpDialog = false },
            onConfirmJump = { targetPage ->
                showJumpDialog = false
                // Chuyển về cụm chứa trang đích nếu đang lọc cụm khác
                val targetClusterIdx = clusters.indexOfFirst { targetPage in it.startPage..it.endPage }
                if (selectedClusterIdx != -1 && targetClusterIdx != -1 && targetClusterIdx != selectedClusterIdx) {
                    selectedClusterIdx = targetClusterIdx
                }
                scope.launch {
                    val targetList = if (selectedClusterIdx == -1) {
                        pages
                    } else {
                        PageClusterHelper.filterPagesByCluster(pages, clusters.getOrNull(selectedClusterIdx))
                    }
                    val idx = targetList.indexOfFirst { it.pageNumber == targetPage }.coerceAtLeast(0)
                    gridState.animateScrollToItem(idx)
                }
            }
        )
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.page_list_title),
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (pages.isNotEmpty()) {
                            Text(
                                text = stringResource(
                                    R.string.page_list_subtitle,
                                    pages.size,
                                    CompactPdfWriter.formatFileSize(totalPdfBytes)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("page_list_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.detail_back_cd)
                        )
                    }
                },
                actions = {
                    if (pages.isNotEmpty()) {
                        IconButton(
                            onClick = { showJumpDialog = true },
                            modifier = Modifier.testTag("page_list_jump_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MyLocation,
                                contentDescription = stringResource(R.string.page_list_jump_cd)
                            )
                        }
                        IconButton(
                            onClick = onToggleMultiSelect,
                            modifier = Modifier.testTag("page_list_multiselect_toggle")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Checklist,
                                contentDescription = stringResource(R.string.detail_multi_select),
                                tint = if (isMultiSelect) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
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
            if (isMultiSelect) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                ) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.page_list_selected_summary,
                                        selectedPageIds.size,
                                        pages.size
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (activeCluster != null) {
                                        TextButton(
                                            onClick = {
                                                onSelectClusterPages(displayedPages.mapTo(LinkedHashSet()) { it.id })
                                            },
                                            modifier = Modifier.testTag("page_list_select_cluster_btn")
                                        ) {
                                            Text(stringResource(R.string.page_list_select_cluster))
                                        }
                                    }
                                    TextButton(
                                        onClick = {
                                            if (selectedPageIds.size == pages.size && pages.isNotEmpty()) {
                                                onClearSelectedPages()
                                            } else {
                                                onSelectAllPages()
                                            }
                                        },
                                        modifier = Modifier.testTag("page_list_select_all_btn")
                                    ) {
                                        Text(
                                            stringResource(
                                                if (selectedPageIds.size == pages.size && pages.isNotEmpty()) {
                                                    R.string.page_list_clear_selection
                                                } else {
                                                    R.string.detail_multi_select_all
                                                }
                                            )
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = {
                                        if (book != null) {
                                            onOpenExportPdf(book.id, book.title, selectedPageIds)
                                        }
                                    },
                                    enabled = selectedPageIds.isNotEmpty(),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("page_list_export_selected_btn")
                                ) {
                                    Text(stringResource(R.string.detail_multi_export_btn, selectedPageIds.size))
                                }
                                OutlinedButton(
                                    onClick = onRequestBulkDelete,
                                    enabled = selectedPageIds.isNotEmpty(),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error
                                    ),
                                    border = BorderStroke(
                                        1.dp,
                                        MaterialTheme.colorScheme.error.copy(alpha = if (selectedPageIds.isNotEmpty()) 0.6f else 0.25f)
                                    ),
                                    modifier = Modifier
                                        .weight(0.9f)
                                        .testTag("page_list_bulk_delete_btn")
                                ) {
                                    Text(stringResource(R.string.detail_multi_delete_btn, selectedPageIds.size))
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (pages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PictureAsPdf,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = stringResource(R.string.page_list_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                return@Scaffold
            }

            // Thanh lọc cụm (hiện khi có hơn 1 cụm, i.e. > 50 trang)
            if (clusters.size > 1) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("page_list_cluster_row"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        val selected = selectedClusterIdx == -1
                        FilterChip(
                            selected = selected,
                            onClick = { selectedClusterIdx = -1 },
                            label = { Text(stringResource(R.string.page_list_cluster_all)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            modifier = Modifier.testTag("cluster_chip_all")
                        )
                    }
                    itemsIndexed(clusters) { _, cluster ->
                        val selected = selectedClusterIdx == cluster.index
                        FilterChip(
                            selected = selected,
                            onClick = { selectedClusterIdx = cluster.index },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.page_list_cluster_range,
                                        cluster.startPage,
                                        cluster.endPage
                                    )
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            modifier = Modifier.testTag("cluster_chip_${cluster.index}")
                        )
                    }
                }
            }

            // Lưới gọn 3-4 cột chỉ kết xuất các ô đang hiển thị (mượt kể cả 500+ trang)
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                state = gridState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("page_list_grid"),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = if (isMultiSelect) 24.dp else 32.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(
                    items = displayedPages,
                    key = { it.id }
                ) { page ->
                    val globalIndex = page.pageNumber - 1
                    PageGridTile(
                        page = page,
                        canMoveUp = globalIndex > 0,
                        canMoveDown = globalIndex < pages.lastIndex,
                        isMultiSelect = isMultiSelect,
                        isSelected = page.id in selectedPageIds,
                        onClick = {
                            if (isMultiSelect) {
                                onTogglePageSelection(page.id)
                            } else {
                                onOpenPdfReader(bookId, page.id)
                            }
                        },
                        onReplace = { onRequestReplacePage(page) },
                        onMoveUp = { onMovePageUp(bookId, page.id) },
                        onMoveDown = { onMovePageDown(bookId, page.id) },
                        onDelete = { onRequestDeletePage(page) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PageGridTile(
    page: BookPageEntity,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    isMultiSelect: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onReplace: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit
) {
    val filePath = page.effectiveFilePath()
    val sizeLabel = remember(filePath) {
        val bytes = filePath?.let { File(it) }?.takeIf { it.exists() }?.length() ?: 0L
        if (bytes > 0L) CompactPdfWriter.formatFileSize(bytes) else ""
    }
    var thumbBitmap by remember(filePath) { mutableStateOf<Bitmap?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(filePath) {
        thumbBitmap = PdfPageRenderer.renderPage(filePath, targetMaxWidthPx = 220)
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("page_grid_tile_${page.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f)
                    .background(Color.White)
                    .clip(RoundedCornerShape(topStart = 9.dp, topEnd = 9.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (thumbBitmap != null) {
                    Image(
                        bitmap = thumbBitmap!!.asImageBitmap(),
                        contentDescription = stringResource(R.string.detail_page_thumb_cd, page.pageNumber),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.BrokenImage,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                }

                if (isMultiSelect) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primary
                                else Color.Black.copy(alpha = 0.35f)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 0.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.detail_page_item_title, page.pageNumber),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (sizeLabel.isNotEmpty()) {
                        Text(
                            text = sizeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }

                if (!isMultiSelect) {
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.testTag("page_tile_menu_${page.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MoreVert,
                                contentDescription = stringResource(R.string.page_list_more_cd, page.pageNumber),
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.page_list_action_open)) },
                                leadingIcon = {
                                    Icon(Icons.Outlined.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    menuExpanded = false
                                    onClick()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.page_list_action_replace)) },
                                leadingIcon = {
                                    Icon(Icons.Outlined.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    menuExpanded = false
                                    onReplace()
                                }
                            )
                            if (canMoveUp) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.page_list_action_move_up)) },
                                    leadingIcon = {
                                        Icon(Icons.Outlined.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onMoveUp()
                                    }
                                )
                            }
                            if (canMoveDown) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.page_list_action_move_down)) },
                                    leadingIcon = {
                                        Icon(Icons.Outlined.ArrowDownward, contentDescription = null, modifier = Modifier.size(18.dp))
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onMoveDown()
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.page_list_action_delete),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onDelete()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JumpToPageDialog(
    maxPage: Int,
    onDismiss: () -> Unit,
    onConfirmJump: (Int) -> Unit
) {
    var text by remember { mutableStateOf("") }
    var hasError by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.reader_jump_dialog_title),
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it.filter { ch -> ch.isDigit() }
                        hasError = false
                    },
                    label = { Text(stringResource(R.string.reader_jump_dialog_label, maxPage)) },
                    singleLine = true,
                    isError = hasError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("page_list_jump_input")
                )
                if (hasError) {
                    Text(
                        text = stringResource(R.string.reader_jump_error_range, maxPage),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val value = text.toIntOrNull()
                    if (value != null && value in 1..maxPage) {
                        onConfirmJump(value)
                    } else {
                        hasError = true
                    }
                },
                modifier = Modifier.testTag("page_list_jump_confirm")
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
