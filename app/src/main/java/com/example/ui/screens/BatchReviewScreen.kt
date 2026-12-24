package com.example.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PictureAsPdf
import com.example.ui.components.MAX_MULTI_PICK_PAGES
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.scan.PointF2D
import com.example.data.model.ScanEnhanceMode
import com.example.data.pdf.DocumentScanEngine
import com.example.data.storage.PageImageStorage
import com.example.ui.common.labelRes
import com.example.ui.state.BatchPageDraft
import com.example.ui.state.BatchScanState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Màn hình xem lại lô trang lưu tạm trên đĩa (`{uuid}_raw.jpg`), chọn 1 trong 6 bộ lọc
 * + chuẩn hóa khổ A4, chạm vào từng trang chỉnh 4 góc/xoay/sáng-tương phản và xuất PDF 1.4.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchReviewScreen(
    batchState: BatchScanState,
    pageStorage: PageImageStorage,
    onAddMoreScan: () -> Unit,
    onAddMoreImages: (List<Uri>) -> Unit = {},
    onSelectEnhanceMode: (ScanEnhanceMode) -> Unit,
    onToggleNormalizeA4: (Boolean) -> Unit,
    onToggleAutoFlattenShadowRemoval: (Boolean) -> Unit,
    onEditDraft: (String) -> Unit,
    onRemoveDraft: (String) -> Unit,
    onConvertAllToPdf: () -> Unit,
    onDiscardAll: () -> Unit,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier
) {
    var showDiscardDialog by remember { mutableStateOf(false) }

    val addMoreImagesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_MULTI_PICK_PAGES)
    ) { uris ->
        if (uris.isNotEmpty()) {
            onAddMoreImages(uris)
        }
    }

    fun handleBack() {
        if (!batchState.isConverting) {
            showDiscardDialog = true
        }
    }

    BackHandler(enabled = !batchState.isConverting, onBack = ::handleBack)

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(stringResource(R.string.batch_scan_discard_title)) },
            text = { Text(stringResource(R.string.batch_scan_discard_message, batchState.totalCount)) },
            confirmButton = {
                Button(
                    onClick = {
                        showDiscardDialog = false
                        onDiscardAll()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("batch_review_discard_confirm")
                ) {
                    Text(stringResource(R.string.batch_scan_discard_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDiscardDialog = false },
                    modifier = Modifier.testTag("batch_review_discard_cancel")
                ) {
                    Text(stringResource(R.string.delete_dialog_cancel))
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
                    Text(
                        text = stringResource(R.string.batch_review_title, batchState.totalCount),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = ::handleBack,
                        enabled = !batchState.isConverting,
                        modifier = Modifier.testTag("batch_review_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.form_close_cd)
                        )
                    }
                },
                actions = {
                    if (!batchState.isConverting) {
                        TextButton(
                            onClick = {
                                addMoreImagesLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.testTag("batch_review_add_more_images_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PhotoLibrary,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.batch_review_add_more_images))
                        }
                        TextButton(
                            onClick = onAddMoreScan,
                            modifier = Modifier.testTag("batch_review_add_more_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PhotoCamera,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.batch_review_add_more))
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .navigationBarsPadding()
            ) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (batchState.isConverting) {
                        val progress = if (batchState.totalCount > 0) {
                            (batchState.convertedCount.toFloat() / batchState.totalCount.toFloat())
                                .coerceIn(0f, 1f)
                        } else 0f
                        LinearProgressIndicator(
                            progress = { progress },
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = stringResource(
                                R.string.batch_review_converting,
                                (batchState.convertedCount + 1).coerceAtMost(batchState.totalCount),
                                batchState.totalCount
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        Button(
                            onClick = onConvertAllToPdf,
                            enabled = batchState.drafts.isNotEmpty(),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(vertical = 14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("batch_review_convert_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PictureAsPdf,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.batch_review_convert_btn, batchState.totalCount))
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.batch_review_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = batchState.normalizeA4,
                        onClick = { onToggleNormalizeA4(!batchState.normalizeA4) },
                        enabled = !batchState.isConverting,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Description,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = {
                            Text(
                                text = stringResource(R.string.scanner_a4_toggle),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ),
                        modifier = Modifier.testTag("batch_review_a4_toggle")
                    )

                    FilterChip(
                        selected = batchState.autoFlattenShadowRemoval,
                        onClick = { onToggleAutoFlattenShadowRemoval(!batchState.autoFlattenShadowRemoval) },
                        enabled = !batchState.isConverting,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.AutoFixHigh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = {
                            Text(
                                text = stringResource(R.string.scanner_auto_flatten_toggle),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ),
                        modifier = Modifier.testTag("batch_review_auto_flatten_toggle")
                    )

                    ScanEnhanceMode.entries.forEach { mode ->
                        val selected = batchState.enhanceMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectEnhanceMode(mode) },
                            enabled = !batchState.isConverting,
                            label = {
                                Text(
                                    text = stringResource(mode.labelRes()),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            modifier = Modifier.testTag("batch_review_mode_${mode.name.lowercase()}")
                        )
                    }
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 152.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                itemsIndexed(
                    items = batchState.drafts,
                    key = { _, item -> item.id }
                ) { index, draft ->
                    BatchDraftCard(
                        index = index + 1,
                        draft = draft,
                        pageStorage = pageStorage,
                        enabled = !batchState.isConverting,
                        onEdit = { onEditDraft(draft.id) },
                        onRemove = { onRemoveDraft(draft.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun BatchDraftCard(
    index: Int,
    draft: BatchPageDraft,
    pageStorage: PageImageStorage,
    enabled: Boolean,
    onEdit: () -> Unit,
    onRemove: () -> Unit
) {
    var thumbBitmap by remember(draft.id, draft.rotationDegrees) { mutableStateOf<Bitmap?>(null) }
    var previewQuad by remember(draft.id, draft.quad, draft.rotationDegrees) {
        mutableStateOf(draft.quad)
    }

    LaunchedEffect(draft.id, draft.rotationDegrees, draft.quad) {
        runCatching {
            val raw = pageStorage.loadPreviewBitmap(draft.rawFile, maxDimensionPx = 420)
            val rotated = DocumentScanEngine.rotateBitmapClockwise(raw, draft.rotationDegrees)
            if (rotated !== raw) raw.recycle()
            val quad = draft.quad ?: withContext(Dispatchers.Default) {
                DocumentScanEngine.detectCorners(rotated).quad
            }
            rotated to quad
        }.onSuccess { (bmp, detected) ->
            thumbBitmap = bmp
            previewQuad = detected
        }
    }

    val outlineColor = MaterialTheme.colorScheme.primary

    Surface(
        onClick = onEdit,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("batch_draft_card_$index")
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .background(Color(0xFF1A201D)),
                contentAlignment = Alignment.Center
            ) {
                val bmp = thumbBitmap
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = stringResource(R.string.batch_review_page_label, index),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp)
                    )
                    previewQuad?.let { quad ->
                        Canvas(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(4.dp)
                        ) {
                            val imgAspect = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
                            val boxAspect = size.width / size.height.coerceAtLeast(1f)
                            val drawW: Float
                            val drawH: Float
                            if (imgAspect > boxAspect) {
                                drawW = size.width
                                drawH = size.width / imgAspect
                            } else {
                                drawH = size.height
                                drawW = size.height * imgAspect
                            }
                            val ox = (size.width - drawW) * 0.5f
                            val oy = (size.height - drawH) * 0.5f

                            fun pt(p: PointF2D) = Offset(ox + p.x * drawW, oy + p.y * drawH)
                            val path = Path().apply {
                                val tl = pt(quad.topLeft)
                                val tr = pt(quad.topRight)
                                val br = pt(quad.bottomRight)
                                val bl = pt(quad.bottomLeft)
                                moveTo(tl.x, tl.y)
                                lineTo(tr.x, tr.y)
                                lineTo(br.x, br.y)
                                lineTo(bl.x, bl.y)
                                close()
                            }
                            drawPath(path, color = outlineColor.copy(alpha = 0.14f))
                            drawPath(path, color = Color(0xFFA7E3BB), style = Stroke(width = 3.5f))
                        }
                    }
                } else {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(22.dp)
                    )
                }

                if (enabled) {
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .testTag("batch_draft_remove_$index")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.62f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.batch_review_remove_item_cd),
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.batch_review_page_label, index),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Crop,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(R.string.batch_review_edit_corner),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}
