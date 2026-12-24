package com.example.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.CropFree
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.scan.PointF2D
import com.example.core.scan.Quad
import com.example.data.model.ScanEnhanceMode
import com.example.data.pdf.CompactPdfWriter
import com.example.data.pdf.DocumentScanEngine
import com.example.data.storage.PageImageStorage
import com.example.data.storage.toScanFilter
import com.example.ui.common.labelRes
import com.example.ui.state.BatchPageDraft
import java.io.ByteArrayOutputStream
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Màn hình tinh chỉnh 4 góc, xoay 90°, chọn 6 bộ lọc tài liệu, chuẩn A4,
 * thanh trượt độ sáng/tương phản tùy chọn và hỗ trợ chế độ thay thế 1 trang PDF hiện có.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageScannerScreen(
    draft: BatchPageDraft,
    draftIndex: Int,
    totalCount: Int,
    initialEnhanceMode: ScanEnhanceMode,
    initialNormalizeA4: Boolean,
    initialAutoFlattenShadowRemoval: Boolean = true,
    replacePageNumber: Int? = null,
    isCommittingReplace: Boolean = false,
    pageStorage: PageImageStorage,
    onClose: () -> Unit,
    onSaveDraft: (
        draftId: String,
        quad: Quad,
        rotationDegrees: Int,
        enhanceMode: ScanEnhanceMode,
        normalizeA4: Boolean,
        autoFlattenShadowRemoval: Boolean,
        brightness: Int,
        contrast: Float
    ) -> Unit,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier
) {
    BackHandler(enabled = !isCommittingReplace, onBack = onClose)

    var sourceBitmap by remember(draft.id) { mutableStateOf<Bitmap?>(null) }
    var loadError by remember(draft.id) { mutableStateOf(false) }
    var detectedQuad by remember(draft.id) { mutableStateOf(Quad.defaultInset()) }
    var quad by remember(draft.id) { mutableStateOf(draft.quad ?: Quad.defaultInset()) }
    var rotationDegrees by remember(draft.id) { mutableIntStateOf(draft.rotationDegrees) }
    var enhanceMode by remember(draft.id) { mutableStateOf(initialEnhanceMode) }
    var normalizeA4 by remember(draft.id) { mutableStateOf(initialNormalizeA4) }
    var autoFlattenShadowRemoval by remember(draft.id) { mutableStateOf(initialAutoFlattenShadowRemoval) }
    var brightness by remember(draft.id) { mutableIntStateOf(draft.brightness) }
    var contrast by remember(draft.id) { mutableFloatStateOf(draft.contrast) }
    var showToneSliders by remember(draft.id) {
        mutableStateOf(draft.brightness != 0 || draft.contrast != 1f)
    }
    var isPreviewStep by remember(draft.id) { mutableStateOf(false) }

    var previewBitmap by remember(draft.id) { mutableStateOf<Bitmap?>(null) }
    var previewBytesEstimate by remember(draft.id) { mutableLongStateOf(0L) }
    var previewWidth by remember(draft.id) { mutableIntStateOf(0) }
    var previewHeight by remember(draft.id) { mutableIntStateOf(0) }
    var isGeneratingPreview by remember { mutableStateOf(false) }

    val primarySaveLabel = if (replacePageNumber != null) {
        stringResource(R.string.scanner_replace_pdf_btn)
    } else {
        stringResource(R.string.scanner_save_next_btn)
    }

    LaunchedEffect(draft.id) {
        loadError = false
        sourceBitmap = null
        previewBitmap = null
        isPreviewStep = false
        rotationDegrees = draft.rotationDegrees
        brightness = draft.brightness
        contrast = draft.contrast
        runCatching {
            val base = pageStorage.loadPreviewBitmap(draft.rawFile, DocumentScanEngine.PREVIEW_MAX_DIM)
            val rotated = DocumentScanEngine.rotateBitmapClockwise(base, draft.rotationDegrees)
            if (rotated !== base) base.recycle()
            val detection = withContext(Dispatchers.Default) {
                DocumentScanEngine.detectCorners(rotated)
            }
            rotated to detection.quad
        }.onSuccess { (bmp, autoQuad) ->
            sourceBitmap = bmp
            detectedQuad = autoQuad
            quad = draft.quad ?: autoQuad
        }.onFailure {
            loadError = true
        }
    }

    LaunchedEffect(
        isPreviewStep,
        enhanceMode,
        normalizeA4,
        autoFlattenShadowRemoval,
        brightness,
        contrast,
        sourceBitmap,
        quad
    ) {
        val src = sourceBitmap ?: return@LaunchedEffect
        if (!isPreviewStep) return@LaunchedEffect
        isGeneratingPreview = true
        val filter = enhanceMode.toScanFilter()
        val result = withContext(Dispatchers.Default) {
            val bmp = DocumentScanEngine.warpAndFilterPreview(
                sourceBitmap = src,
                quad = quad,
                filter = filter,
                normalizeA4 = normalizeA4,
                removeShadow = autoFlattenShadowRemoval,
                brightness = brightness,
                contrast = contrast,
                maxPreviewSide = DocumentScanEngine.PREVIEW_MAX_DIM
            )
            val jpegEstimate = ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, filter.jpegQuality, out)
                out.size().toLong() + 650L
            }
            Triple(bmp, jpegEstimate, bmp.width to bmp.height)
        }
        previewBitmap = result.first
        previewBytesEstimate = result.second
        previewWidth = result.third.first
        previewHeight = result.third.second
        isGeneratingPreview = false
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    val title = when {
                        replacePageNumber != null -> stringResource(R.string.scanner_title_replace, replacePageNumber)
                        totalCount > 1 && draftIndex >= 0 -> stringResource(R.string.scanner_title_queue, draftIndex + 1, totalCount)
                        else -> stringResource(R.string.scanner_title)
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onClose,
                        enabled = !isCommittingReplace,
                        modifier = Modifier.testTag("scanner_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.form_close_cd)
                        )
                    }
                },
                actions = {
                    if (!isPreviewStep && sourceBitmap != null && !isCommittingReplace) {
                        IconButton(
                            onClick = {
                                val src = sourceBitmap ?: return@IconButton
                                val rotated = DocumentScanEngine.rotateBitmapClockwise(src, 90)
                                sourceBitmap = rotated
                                rotationDegrees = (rotationDegrees + 90) % 360
                                quad = quad.rotate90Clockwise()
                                detectedQuad = detectedQuad.rotate90Clockwise()
                            },
                            modifier = Modifier.testTag("scanner_rotate_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.RotateRight,
                                contentDescription = stringResource(R.string.scanner_rotate_cd)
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .navigationBarsPadding()
            ) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = normalizeA4,
                            onClick = { normalizeA4 = !normalizeA4 },
                            enabled = !isCommittingReplace,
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
                            modifier = Modifier.testTag("scanner_a4_toggle")
                        )

                        FilterChip(
                            selected = autoFlattenShadowRemoval,
                            onClick = { autoFlattenShadowRemoval = !autoFlattenShadowRemoval },
                            enabled = !isCommittingReplace,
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
                            modifier = Modifier.testTag("scanner_auto_flatten_toggle")
                        )

                        FilterChip(
                            selected = showToneSliders || brightness != 0 || contrast != 1f,
                            onClick = { showToneSliders = !showToneSliders },
                            enabled = !isCommittingReplace,
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Tune,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.scanner_adjust_tone_toggle),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer
                            ),
                            modifier = Modifier.testTag("scanner_tone_toggle")
                        )

                        ScanEnhanceMode.entries.forEach { mode ->
                            val selected = enhanceMode == mode
                            FilterChip(
                                selected = selected,
                                onClick = { enhanceMode = mode },
                                enabled = !isCommittingReplace,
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
                                modifier = Modifier.testTag("scanner_mode_${mode.name.lowercase()}")
                            )
                        }
                    }

                    AnimatedVisibility(visible = showToneSliders) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = stringResource(R.string.scanner_brightness_label, brightness),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(
                                    onClick = {
                                        brightness = 0
                                        contrast = 1f
                                    },
                                    enabled = (brightness != 0 || contrast != 1f) && !isCommittingReplace,
                                    modifier = Modifier.testTag("scanner_reset_tone_button")
                                ) {
                                    Text(
                                        text = stringResource(R.string.scanner_reset_tone),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                            Slider(
                                value = brightness.toFloat(),
                                onValueChange = { brightness = it.roundToInt() },
                                valueRange = -100f..100f,
                                enabled = !isCommittingReplace,
                                modifier = Modifier.testTag("scanner_brightness_slider")
                            )
                            Text(
                                text = stringResource(R.string.scanner_contrast_label, contrast),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Slider(
                                value = contrast,
                                onValueChange = { contrast = ((it * 20f).roundToInt() / 20f) },
                                valueRange = 0.5f..1.8f,
                                enabled = !isCommittingReplace,
                                modifier = Modifier.testTag("scanner_contrast_slider")
                            )
                        }
                    }

                    if (!isPreviewStep) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = { quad = detectedQuad },
                                enabled = sourceBitmap != null && !isCommittingReplace,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = Modifier.testTag("scanner_auto_detect_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AutoFixHigh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.scanner_auto_detect),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }

                            OutlinedButton(
                                onClick = { quad = Quad.fullFrame() },
                                enabled = sourceBitmap != null && !isCommittingReplace,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = Modifier.testTag("scanner_full_frame_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CropFree,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.scanner_reset_full),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }

                            Spacer(modifier = Modifier.weight(1f))

                            Button(
                                onClick = { isPreviewStep = true },
                                enabled = sourceBitmap != null && !isCommittingReplace,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                modifier = Modifier.testTag("scanner_preview_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Crop,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.scanner_preview_btn))
                            }
                        }

                        Button(
                            onClick = {
                                onSaveDraft(
                                    draft.id,
                                    quad,
                                    rotationDegrees,
                                    enhanceMode,
                                    normalizeA4,
                                    autoFlattenShadowRemoval,
                                    brightness,
                                    contrast
                                )
                            },
                            enabled = sourceBitmap != null && !isCommittingReplace,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(vertical = 12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("scanner_apply_button")
                        ) {
                            if (isCommittingReplace) {
                                CircularProgressIndicator(
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.scanner_processing))
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(primarySaveLabel)
                            }
                        }
                    } else {
                        if (previewBytesEstimate > 0L && !isGeneratingPreview) {
                            Text(
                                text = stringResource(
                                    R.string.scanner_preview_info,
                                    CompactPdfWriter.formatFileSize(previewBytesEstimate),
                                    previewWidth,
                                    previewHeight
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { isPreviewStep = false },
                                enabled = !isCommittingReplace,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(vertical = 12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("scanner_back_adjust_button")
                            ) {
                                Text(stringResource(R.string.scanner_back_adjust_btn))
                            }

                            Button(
                                onClick = {
                                    onSaveDraft(
                                        draft.id,
                                        quad,
                                        rotationDegrees,
                                        enhanceMode,
                                        normalizeA4,
                                        autoFlattenShadowRemoval,
                                        brightness,
                                        contrast
                                    )
                                },
                                enabled = sourceBitmap != null && !isGeneratingPreview && !isCommittingReplace,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(vertical = 12.dp),
                                modifier = Modifier
                                    .weight(1.4f)
                                    .testTag("scanner_save_pdf_button")
                            ) {
                                if (isCommittingReplace) {
                                    CircularProgressIndicator(
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.scanner_processing))
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(primarySaveLabel)
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Color(0xFF171D1A)),
            contentAlignment = Alignment.Center
        ) {
            when {
                loadError -> {
                    Text(
                        text = stringResource(R.string.scanner_load_error),
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color(0xFFEAE4D9),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(24.dp)
                    )
                }

                sourceBitmap == null -> {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primaryContainer)
                }

                isPreviewStep && isGeneratingPreview -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primaryContainer)
                        Text(
                            text = stringResource(R.string.scanner_processing),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFEAE4D9),
                            textAlign = TextAlign.Center
                        )
                    }
                }

                isPreviewStep && previewBitmap != null -> {
                    val bmp = previewBitmap!!
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(4.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .padding(16.dp)
                            .fillMaxSize()
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = stringResource(R.string.scanner_preview_btn),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                else -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Text(
                            text = stringResource(R.string.scanner_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFDDE3DE),
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 10.dp)
                        )
                        CornerAdjustmentCanvas(
                            bitmap = sourceBitmap!!,
                            quad = quad,
                            onQuadChange = { quad = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CornerAdjustmentCanvas(
    bitmap: Bitmap,
    quad: Quad,
    onQuadChange: (Quad) -> Unit,
    modifier: Modifier = Modifier
) {
    val lineColor = Color(0xFFA7E3BB)
    val accentColor = MaterialTheme.colorScheme.primary
    val handleRadiusPx = with(LocalDensity.current) { 14.dp.toPx() }
    val touchRadiusPx = with(LocalDensity.current) { 56.dp.toPx() }
    val edgeTouchRadiusPx = with(LocalDensity.current) { 38.dp.toPx() }
    val loupeRadiusPx = with(LocalDensity.current) { 46.dp.toPx() }
    val loupeOffsetYPx = with(LocalDensity.current) { 86.dp.toPx() }

    val latestQuad by rememberUpdatedState(quad)
    val latestOnQuadChange by rememberUpdatedState(onQuadChange)
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }

    var activeTarget by remember { mutableIntStateOf(-1) }
    var dragOriginQuad by remember { mutableStateOf(quad) }
    var dragOriginPointer by remember { mutableStateOf(Offset.Zero) }
    var activeCornerScreenPos by remember { mutableStateOf<Offset?>(null) }

    BoxWithConstraints(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        val boxW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val boxH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val imgAspect = bitmap.width.toFloat() / bitmap.height.toFloat()
        val boxAspect = boxW / boxH

        val drawW: Float
        val drawH: Float
        if (imgAspect > boxAspect) {
            drawW = boxW
            drawH = boxW / imgAspect
        } else {
            drawH = boxH
            drawW = boxH * imgAspect
        }
        val offsetX = (boxW - drawW) * 0.5f
        val offsetY = (boxH - drawH) * 0.5f

        fun toScreen(p: PointF2D): Offset = Offset(
            x = offsetX + p.x * drawW,
            y = offsetY + p.y * drawH
        )

        fun toNormalized(o: Offset): PointF2D = PointF2D(
            x = ((o.x - offsetX) / drawW).coerceIn(0f, 1f),
            y = ((o.y - offsetY) / drawH).coerceIn(0f, 1f)
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(bitmap, drawW, drawH, offsetX, offsetY) {
                    detectDragGestures(
                        onDragStart = { start ->
                            val curQuad = latestQuad
                            val corners = curQuad.asList().map(::toScreen)
                            var bestIdx = -1
                            var bestDist = touchRadiusPx
                            corners.forEachIndexed { idx, pt ->
                                val d = hypot(start.x - pt.x, start.y - pt.y)
                                if (d < bestDist) {
                                    bestDist = d
                                    bestIdx = idx
                                }
                            }
                            if (bestIdx == -1) {
                                val midpoints = listOf(
                                    Offset((corners[0].x + corners[1].x) * 0.5f, (corners[0].y + corners[1].y) * 0.5f),
                                    Offset((corners[1].x + corners[2].x) * 0.5f, (corners[1].y + corners[2].y) * 0.5f),
                                    Offset((corners[2].x + corners[3].x) * 0.5f, (corners[2].y + corners[3].y) * 0.5f),
                                    Offset((corners[3].x + corners[0].x) * 0.5f, (corners[3].y + corners[0].y) * 0.5f)
                                )
                                var bestEdgeDist = edgeTouchRadiusPx
                                midpoints.forEachIndexed { idx, mid ->
                                    val d = hypot(start.x - mid.x, start.y - mid.y)
                                    if (d < bestEdgeDist) {
                                        bestEdgeDist = d
                                        bestIdx = 4 + idx
                                    }
                                }
                            }
                            activeTarget = bestIdx
                            dragOriginQuad = curQuad
                            dragOriginPointer = start
                            activeCornerScreenPos = if (bestIdx in 0..3) corners[bestIdx] else null
                        },
                        onDragEnd = {
                            activeTarget = -1
                            activeCornerScreenPos = null
                        },
                        onDragCancel = {
                            activeTarget = -1
                            activeCornerScreenPos = null
                        },
                        onDrag = { change, _ ->
                            val target = activeTarget
                            if (target in 0..3) {
                                change.consume()
                                val originCorner = toScreen(dragOriginQuad[target])
                                val moved = Offset(
                                    x = originCorner.x + (change.position.x - dragOriginPointer.x),
                                    y = originCorner.y + (change.position.y - dragOriginPointer.y)
                                )
                                val np = toNormalized(moved)
                                val updated = latestQuad.withCorner(target, np)
                                latestOnQuadChange(updated)
                                activeCornerScreenPos = toScreen(np)
                            } else if (target in 4..7) {
                                change.consume()
                                val dxNorm = (change.position.x - dragOriginPointer.x) / drawW
                                val dyNorm = (change.position.y - dragOriginPointer.y) / drawH
                                val updated = when (target) {
                                    4 -> dragOriginQuad.copy(
                                        topLeft = PointF2D(dragOriginQuad.topLeft.x + dxNorm, dragOriginQuad.topLeft.y + dyNorm).clamped(),
                                        topRight = PointF2D(dragOriginQuad.topRight.x + dxNorm, dragOriginQuad.topRight.y + dyNorm).clamped()
                                    )
                                    5 -> dragOriginQuad.copy(
                                        topRight = PointF2D(dragOriginQuad.topRight.x + dxNorm, dragOriginQuad.topRight.y + dyNorm).clamped(),
                                        bottomRight = PointF2D(dragOriginQuad.bottomRight.x + dxNorm, dragOriginQuad.bottomRight.y + dyNorm).clamped()
                                    )
                                    6 -> dragOriginQuad.copy(
                                        bottomRight = PointF2D(dragOriginQuad.bottomRight.x + dxNorm, dragOriginQuad.bottomRight.y + dyNorm).clamped(),
                                        bottomLeft = PointF2D(dragOriginQuad.bottomLeft.x + dxNorm, dragOriginQuad.bottomLeft.y + dyNorm).clamped()
                                    )
                                    else -> dragOriginQuad.copy(
                                        bottomLeft = PointF2D(dragOriginQuad.bottomLeft.x + dxNorm, dragOriginQuad.bottomLeft.y + dyNorm).clamped(),
                                        topLeft = PointF2D(dragOriginQuad.topLeft.x + dxNorm, dragOriginQuad.topLeft.y + dyNorm).clamped()
                                    )
                                }
                                latestOnQuadChange(updated)
                                activeCornerScreenPos = null
                            }
                        }
                    )
                }
        ) {
            Image(
                bitmap = imageBitmap,
                contentDescription = stringResource(R.string.scanner_title),
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                val tl = toScreen(quad.topLeft)
                val tr = toScreen(quad.topRight)
                val br = toScreen(quad.bottomRight)
                val bl = toScreen(quad.bottomLeft)

                val maskPath = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(offsetX, offsetY, offsetX + drawW, offsetY + drawH))
                    moveTo(tl.x, tl.y)
                    lineTo(tr.x, tr.y)
                    lineTo(br.x, br.y)
                    lineTo(bl.x, bl.y)
                    close()
                }
                drawPath(path = maskPath, color = Color.Black.copy(alpha = 0.42f))

                val quadPath = Path().apply {
                    moveTo(tl.x, tl.y)
                    lineTo(tr.x, tr.y)
                    lineTo(br.x, br.y)
                    lineTo(bl.x, bl.y)
                    close()
                }

                for (t in listOf(1f / 3f, 2f / 3f)) {
                    val topMid = Offset(tl.x + (tr.x - tl.x) * t, tl.y + (tr.y - tl.y) * t)
                    val botMid = Offset(bl.x + (br.x - bl.x) * t, bl.y + (br.y - bl.y) * t)
                    val leftMid = Offset(tl.x + (bl.x - tl.x) * t, tl.y + (bl.y - tl.y) * t)
                    val rightMid = Offset(tr.x + (br.x - tr.x) * t, tr.y + (br.y - tr.y) * t)
                    drawLine(lineColor.copy(alpha = 0.36f), topMid, botMid, strokeWidth = 1.5f)
                    drawLine(lineColor.copy(alpha = 0.36f), leftMid, rightMid, strokeWidth = 1.5f)
                }

                drawPath(
                    path = quadPath,
                    color = lineColor,
                    style = Stroke(width = 4.5f, cap = StrokeCap.Round)
                )

                val edgeMids = listOf(
                    Offset((tl.x + tr.x) * 0.5f, (tl.y + tr.y) * 0.5f),
                    Offset((tr.x + br.x) * 0.5f, (tr.y + br.y) * 0.5f),
                    Offset((br.x + bl.x) * 0.5f, (br.y + bl.y) * 0.5f),
                    Offset((bl.x + tl.x) * 0.5f, (bl.y + tl.y) * 0.5f)
                )
                edgeMids.forEachIndexed { idx, mid ->
                    val isDraggingEdge = activeTarget == 4 + idx
                    drawCircle(
                        color = if (isDraggingEdge) lineColor else Color.White.copy(alpha = 0.85f),
                        radius = if (isDraggingEdge) handleRadiusPx * 0.72f else handleRadiusPx * 0.52f,
                        center = mid
                    )
                    drawCircle(
                        color = accentColor,
                        radius = if (isDraggingEdge) handleRadiusPx * 0.72f else handleRadiusPx * 0.52f,
                        center = mid,
                        style = Stroke(width = 3f)
                    )
                }

                listOf(tl, tr, br, bl).forEachIndexed { idx, pt ->
                    val isDragging = idx == activeTarget
                    drawCircle(
                        color = if (isDragging) lineColor else accentColor,
                        radius = if (isDragging) handleRadiusPx * 1.25f else handleRadiusPx,
                        center = pt
                    )
                    drawCircle(
                        color = Color.White,
                        radius = if (isDragging) handleRadiusPx * 0.90f else handleRadiusPx * 0.70f,
                        center = pt,
                        style = Stroke(width = 4.5f)
                    )
                }

                val cornerPos = activeCornerScreenPos
                if (activeTarget in 0..3 && cornerPos != null) {
                    val normPt = quad[activeTarget]
                    val loupeCenterX = cornerPos.x.coerceIn(loupeRadiusPx + 12f, boxW - loupeRadiusPx - 12f)
                    val preferAbove = cornerPos.y - loupeOffsetYPx > loupeRadiusPx + 12f
                    val loupeCenterY = if (preferAbove) {
                        cornerPos.y - loupeOffsetYPx
                    } else {
                        (cornerPos.y + loupeOffsetYPx).coerceAtMost(boxH - loupeRadiusPx - 12f)
                    }
                    val loupeCenter = Offset(loupeCenterX, loupeCenterY)

                    val srcPatchHalf = (minOf(bitmap.width, bitmap.height) * 0.075f).toInt().coerceIn(28, 120)
                    val srcCx = (normPt.x * (bitmap.width - 1)).toInt()
                    val srcCy = (normPt.y * (bitmap.height - 1)).toInt()
                    val srcLeft = (srcCx - srcPatchHalf).coerceIn(0, (bitmap.width - 2).coerceAtLeast(0))
                    val srcTop = (srcCy - srcPatchHalf).coerceIn(0, (bitmap.height - 2).coerceAtLeast(0))
                    val srcRight = (srcCx + srcPatchHalf).coerceIn(srcLeft + 1, bitmap.width)
                    val srcBottom = (srcCy + srcPatchHalf).coerceIn(srcTop + 1, bitmap.height)

                    val clipPath = Path().apply {
                        addOval(
                            Rect(
                                loupeCenter.x - loupeRadiusPx,
                                loupeCenter.y - loupeRadiusPx,
                                loupeCenter.x + loupeRadiusPx,
                                loupeCenter.y + loupeRadiusPx
                            )
                        )
                    }
                    drawCircle(color = Color.Black.copy(alpha = 0.85f), radius = loupeRadiusPx + 4f, center = loupeCenter)
                    drawContext.canvas.save()
                    drawContext.canvas.clipPath(clipPath)
                    drawImage(
                        image = imageBitmap,
                        srcOffset = IntOffset(srcLeft, srcTop),
                        srcSize = IntSize(srcRight - srcLeft, srcBottom - srcTop),
                        dstOffset = IntOffset(
                            (loupeCenter.x - loupeRadiusPx).toInt(),
                            (loupeCenter.y - loupeRadiusPx).toInt()
                        ),
                        dstSize = IntSize(
                            (loupeRadiusPx * 2f).toInt(),
                            (loupeRadiusPx * 2f).toInt()
                        )
                    )
                    drawLine(
                        color = lineColor,
                        start = Offset(loupeCenter.x - 16f, loupeCenter.y),
                        end = Offset(loupeCenter.x + 16f, loupeCenter.y),
                        strokeWidth = 2.5f
                    )
                    drawLine(
                        color = lineColor,
                        start = Offset(loupeCenter.x, loupeCenter.y - 16f),
                        end = Offset(loupeCenter.x, loupeCenter.y + 16f),
                        strokeWidth = 2.5f
                    )
                    drawContext.canvas.restore()
                    drawCircle(
                        color = Color.White,
                        radius = loupeRadiusPx,
                        center = loupeCenter,
                        style = Stroke(width = 4.5f)
                    )
                    drawCircle(
                        color = lineColor,
                        radius = loupeRadiusPx + 2.5f,
                        center = loupeCenter,
                        style = Stroke(width = 2f)
                    )
                }
            }
        }
    }
}
