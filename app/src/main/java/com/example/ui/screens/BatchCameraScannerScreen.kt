package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.core.scan.DocumentDetector
import com.example.core.scan.LiveQuadStabilizer
import com.example.core.scan.LiveQuadStabilizer.StabilizerPhase
import com.example.core.scan.PointF2D
import com.example.core.scan.Quad
import com.example.core.scan.YuvFrame
import com.example.data.model.ScanEnhanceMode
import com.example.data.storage.PageImageStorage
import com.example.ui.common.labelRes
import com.example.ui.state.BatchScanState
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlinx.coroutines.delay

private const val MAX_BATCH_PICK_IMAGES = 40
private val ScannerBgColor = Color(0xFF101613)
private val ScannerEdgeActive = Color(0xFFA7E3BB)
private val ScannerEdgeSearching = Color(0xFF8FB89D)
private val ScannerEdgeHolding = Color(0xFFE7CE8A)
private val ScannerTextLight = Color(0xFFF3EFE8)

/**
 * Máy quét trang sách hàng loạt trực tiếp bằng CameraX + lõi thuần Kotlin:
 * - Chuyền trực tiếp cả Y + U + V planes vào DocumentDetector (maxSide = 384, Workspace tái sử dụng).
 * - Ổn định khung qua LiveQuadStabilizer (dự đoán optical shift, deadband, kẹp góc, targetSteadyMs = 650ms).
 * - Tự động chuyển trạng thái SEARCHING → ACQUIRING → LOCKED / HOLDING.
 */
@Composable
fun BatchCameraScannerScreen(
    batchState: BatchScanState,
    pageStorage: PageImageStorage,
    onToggleAutoCapture: (Boolean) -> Unit,
    onToggleNormalizeA4: (Boolean) -> Unit,
    onToggleAutoFlattenShadowRemoval: (Boolean) -> Unit,
    onSelectEnhanceMode: (ScanEnhanceMode) -> Unit,
    onCreateCaptureFile: () -> File?,
    onPageCaptured: (File, Quad?) -> Unit,
    onPickImagesInstead: (Long, List<Uri>) -> Unit,
    onOpenReview: () -> Unit,
    onDiscardAndClose: () -> Unit,
    onNotifyMessage: (Int) -> Unit,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var isCapturing by remember { mutableStateOf(false) }
    var showShutterFlash by remember { mutableStateOf(false) }

    var displayQuad by remember { mutableStateOf<Quad?>(null) }
    var stabilizerPhase by remember { mutableStateOf(StabilizerPhase.SEARCHING) }
    var stabilityScore by remember { mutableFloatStateOf(0f) }
    var isInCooldown by remember { mutableStateOf(false) }
    var frameAspectRatio by remember { mutableFloatStateOf(0.75f) }

    var lastThumbBitmap by remember { mutableStateOf<Bitmap?>(null) }
    val lastDraftRawFile = batchState.drafts.lastOrNull()?.rawFile

    val latestAutoCapture by rememberUpdatedState(batchState.isAutoCapture)
    val latestIsCapturing by rememberUpdatedState(isCapturing)
    val latestDisplayQuad by rememberUpdatedState(displayQuad)

    val detector = remember { DocumentDetector() }
    val detectorWorkspace = remember { DocumentDetector.Workspace() }
    val stabilizer = remember { LiveQuadStabilizer() }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val imageCaptureRef = remember { mutableStateOf<ImageCapture?>(null) }
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }

    DisposableEffect(view) {
        val oldKeepScreenOn = view.keepScreenOn
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = oldKeepScreenOn
            analysisExecutor.shutdown()
        }
    }

    LaunchedEffect(lastDraftRawFile?.absolutePath) {
        if (lastDraftRawFile == null) {
            lastThumbBitmap = null
            return@LaunchedEffect
        }
        runCatching {
            pageStorage.loadPreviewBitmap(lastDraftRawFile, maxDimensionPx = 220)
        }.onSuccess { bmp ->
            lastThumbBitmap = bmp
        }
    }

    LaunchedEffect(showShutterFlash) {
        if (showShutterFlash) {
            delay(110L)
            showShutterFlash = false
        }
    }

    val flashAlpha by animateFloatAsState(
        targetValue = if (showShutterFlash) 0.7f else 0f,
        animationSpec = tween(durationMillis = 120),
        label = "shutterFlash"
    )

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_BATCH_PICK_IMAGES)
    ) { uris ->
        if (uris.isNotEmpty()) {
            onPickImagesInstead(batchState.bookId, uris)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    fun handleBackPressed() {
        if (batchState.drafts.isNotEmpty()) {
            showDiscardDialog = true
        } else {
            onDiscardAndClose()
        }
    }

    BackHandler(onBack = ::handleBackPressed)

    fun triggerCapture(isManual: Boolean) {
        val capture = imageCaptureRef.value ?: return
        if (isCapturing) return
        val outputFile = onCreateCaptureFile()
        if (outputFile == null) {
            onNotifyMessage(R.string.msg_camera_unavailable)
            return
        }

        val capturedQuad = latestDisplayQuad
        if (isManual) {
            stabilizer.markManualCapture(SystemClock.elapsedRealtime())
            stabilityScore = 0f
            isInCooldown = true
        }
        isCapturing = true
        val options = ImageCapture.OutputFileOptions.Builder(outputFile).build()
        capture.takePicture(
            options,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    isCapturing = false
                    showShutterFlash = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onPageCaptured(outputFile, capturedQuad)
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturing = false
                    outputFile.delete()
                    onNotifyMessage(R.string.msg_camera_unavailable)
                }
            }
        )
    }

    LaunchedEffect(flashMode) {
        imageCaptureRef.value?.flashMode = flashMode
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(stringResource(R.string.batch_scan_discard_title)) },
            text = { Text(stringResource(R.string.batch_scan_discard_message, batchState.totalCount)) },
            confirmButton = {
                Button(
                    onClick = {
                        showDiscardDialog = false
                        onDiscardAndClose()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("batch_discard_confirm_button")
                ) {
                    Text(stringResource(R.string.batch_scan_discard_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDiscardDialog = false },
                    modifier = Modifier.testTag("batch_discard_cancel_button")
                ) {
                    Text(stringResource(R.string.delete_dialog_cancel))
                }
            }
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ScannerBgColor)
    ) {
        when {
            !hasCameraPermission -> {
                CameraFallbackPanel(
                    title = stringResource(R.string.batch_scan_permission_title),
                    body = stringResource(R.string.batch_scan_permission_body),
                    primaryLabel = stringResource(R.string.batch_scan_grant_permission),
                    onPrimaryClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    onPickImages = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onClose = ::handleBackPressed
                )
            }

            cameraError -> {
                CameraFallbackPanel(
                    title = stringResource(R.string.detail_capture_camera),
                    body = stringResource(R.string.batch_scan_camera_error),
                    primaryLabel = stringResource(R.string.batch_scan_pick_instead),
                    onPrimaryClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onPickImages = null,
                    onClose = ::handleBackPressed
                )
            }

            else -> {
                BoxWithConstraints(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            val previewView = PreviewView(ctx).apply {
                                scaleType = PreviewView.ScaleType.FIT_CENTER
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            }

                            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                            cameraProviderFuture.addListener({
                                runCatching {
                                    val cameraProvider = cameraProviderFuture.get()
                                    val captureResolutionSelector = ResolutionSelector.Builder()
                                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                                        .build()
                                    val analysisResolutionSelector = ResolutionSelector.Builder()
                                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                                        .setResolutionStrategy(
                                            ResolutionStrategy(
                                                android.util.Size(960, 720),
                                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                                            )
                                        )
                                        .build()

                                    val preview = Preview.Builder()
                                        .setResolutionSelector(captureResolutionSelector)
                                        .build()
                                        .also {
                                            it.surfaceProvider = previewView.surfaceProvider
                                        }

                                    val imageCapture = ImageCapture.Builder()
                                        .setResolutionSelector(captureResolutionSelector)
                                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                                        .setFlashMode(flashMode)
                                        .build()
                                    imageCaptureRef.value = imageCapture

                                    val imageAnalysis = ImageAnalysis.Builder()
                                        .setResolutionSelector(analysisResolutionSelector)
                                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                                        .build()

                                    var yCache = ByteArray(0)
                                    var uCache = ByteArray(0)
                                    var vCache = ByteArray(0)

                                    imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                                        try {
                                            val planes = imageProxy.planes
                                            val yPlane = planes[0]
                                            val yBuf = yPlane.buffer.apply { rewind() }
                                            val yRem = yBuf.remaining()
                                            if (yCache.size < yRem) yCache = ByteArray(yRem)
                                            yBuf.get(yCache, 0, yRem)

                                            var uArr: ByteArray? = null
                                            var vArr: ByteArray? = null
                                            var uvRowStride = 0
                                            var uvPixelStride = 1
                                            if (planes.size >= 3) {
                                                val uPlane = planes[1]
                                                val vPlane = planes[2]
                                                if (uPlane.rowStride == vPlane.rowStride && uPlane.pixelStride == vPlane.pixelStride) {
                                                    val uBuf = uPlane.buffer.apply { rewind() }
                                                    val vBuf = vPlane.buffer.apply { rewind() }
                                                    val uRem = uBuf.remaining()
                                                    val vRem = vBuf.remaining()
                                                    if (uCache.size < uRem) uCache = ByteArray(uRem)
                                                    if (vCache.size < vRem) vCache = ByteArray(vRem)
                                                    uBuf.get(uCache, 0, uRem)
                                                    vBuf.get(vCache, 0, vRem)
                                                    uArr = uCache
                                                    vArr = vCache
                                                    uvRowStride = uPlane.rowStride
                                                    uvPixelStride = uPlane.pixelStride
                                                }
                                            }

                                            val rot = imageProxy.imageInfo.rotationDegrees
                                            val w = imageProxy.width
                                            val h = imageProxy.height
                                            val crop = imageProxy.cropRect
                                            val cropLeft = crop.left.coerceIn(0, (w - 1).coerceAtLeast(0))
                                            val cropTop = crop.top.coerceIn(0, (h - 1).coerceAtLeast(0))
                                            val cropW = crop.width().coerceIn(1, (w - cropLeft).coerceAtLeast(1))
                                            val cropH = crop.height().coerceIn(1, (h - cropTop).coerceAtLeast(1))
                                            val orientedAspect = if (rot == 90 || rot == 270) {
                                                cropH.toFloat() / cropW.toFloat().coerceAtLeast(1f)
                                            } else {
                                                cropW.toFloat() / cropH.toFloat().coerceAtLeast(1f)
                                            }

                                            val frame = YuvFrame(
                                                width = w,
                                                height = h,
                                                yPlane = yCache,
                                                yRowStride = yPlane.rowStride,
                                                yPixelStride = yPlane.pixelStride,
                                                uPlane = uArr,
                                                vPlane = vArr,
                                                uvRowStride = uvRowStride,
                                                uvPixelStride = uvPixelStride,
                                                rotationDegrees = rot,
                                                cropLeft = cropLeft,
                                                cropTop = cropTop,
                                                cropWidth = cropW,
                                                cropHeight = cropH
                                            )

                                            val detection = detector.detect(frame, detectorWorkspace)
                                            val nowMs = SystemClock.elapsedRealtime()
                                            val state = stabilizer.update(
                                                detection = detection,
                                                nowMs = nowMs,
                                                autoCaptureEnabled = latestAutoCapture && !latestIsCapturing
                                            )

                                            mainExecutor.execute {
                                                frameAspectRatio = orientedAspect
                                                displayQuad = state.displayQuad
                                                stabilizerPhase = state.phase
                                                stabilityScore = state.stabilityScore
                                                isInCooldown = state.isInCooldown
                                                if (state.shouldAutoCapture && latestAutoCapture && !latestIsCapturing) {
                                                    triggerCapture(isManual = false)
                                                }
                                            }
                                        } finally {
                                            imageProxy.close()
                                        }
                                    }

                                    cameraProvider.unbindAll()
                                    cameraProvider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        imageCapture,
                                        imageAnalysis
                                    )
                                }.onFailure {
                                    cameraError = true
                                }
                            }, mainExecutor)

                            previewView
                        }
                    )

                    LiveQuadOverlay(
                        quad = displayQuad,
                        phase = stabilizerPhase,
                        isAutoCapture = batchState.isAutoCapture,
                        frameAspectRatio = frameAspectRatio,
                        modifier = Modifier.fillMaxSize()
                    )

                    if (flashAlpha > 0.01f) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.White.copy(alpha = flashAlpha))
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(ScannerBgColor.copy(alpha = 0.68f))
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        IconButton(
                            onClick = ::handleBackPressed,
                            modifier = Modifier.testTag("batch_camera_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.form_close_cd),
                                tint = ScannerTextLight
                            )
                        }

                        AutoManualTogglePill(
                            isAuto = batchState.isAutoCapture,
                            onToggle = { enabled ->
                                onToggleAutoCapture(enabled)
                                stabilizer.reset()
                                detectorWorkspace.resetTemporal()
                                stabilityScore = 0f
                            }
                        )

                        IconButton(
                            onClick = {
                                flashMode = when (flashMode) {
                                    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                                    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                    else -> ImageCapture.FLASH_MODE_OFF
                                }
                            },
                            modifier = Modifier.testTag("batch_camera_flash_button")
                        ) {
                            val flashIcon = when (flashMode) {
                                ImageCapture.FLASH_MODE_ON -> Icons.Outlined.FlashOn
                                ImageCapture.FLASH_MODE_AUTO -> Icons.Outlined.FlashAuto
                                else -> Icons.Outlined.FlashOff
                            }
                            Icon(
                                imageVector = flashIcon,
                                contentDescription = stringResource(R.string.batch_scan_flash_cd),
                                tint = if (flashMode == ImageCapture.FLASH_MODE_OFF) ScannerTextLight else ScannerEdgeActive
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CameraPresetChip(
                            label = stringResource(R.string.scanner_a4_toggle),
                            icon = Icons.Outlined.Description,
                            selected = batchState.normalizeA4,
                            onClick = { onToggleNormalizeA4(!batchState.normalizeA4) },
                            testTag = "batch_camera_a4_chip"
                        )
                        CameraPresetChip(
                            label = stringResource(batchState.enhanceMode.labelRes()),
                            icon = Icons.Outlined.AutoAwesome,
                            selected = batchState.enhanceMode != ScanEnhanceMode.ORIGINAL,
                            onClick = {
                                val modes = ScanEnhanceMode.entries
                                val nextIdx = (modes.indexOf(batchState.enhanceMode) + 1) % modes.size
                                onSelectEnhanceMode(modes[nextIdx])
                            },
                            testTag = "batch_camera_filter_chip"
                        )
                        CameraPresetChip(
                            label = stringResource(R.string.batch_scan_auto_flatten_short),
                            icon = Icons.Outlined.AutoFixHigh,
                            selected = batchState.autoFlattenShadowRemoval,
                            onClick = { onToggleAutoFlattenShadowRemoval(!batchState.autoFlattenShadowRemoval) },
                            testTag = "batch_camera_auto_flatten_chip"
                        )
                    }

                    val hintRes = when {
                        isInCooldown && batchState.isAutoCapture -> R.string.batch_scan_hint_cooldown
                        !batchState.isAutoCapture && stabilizerPhase == StabilizerPhase.LOCKED ->
                            R.string.batch_scan_hint_locked_manual
                        !batchState.isAutoCapture && stabilizerPhase == StabilizerPhase.ACQUIRING ->
                            R.string.batch_scan_hint_acquiring
                        !batchState.isAutoCapture -> R.string.batch_scan_hint_manual
                        stabilizerPhase == StabilizerPhase.LOCKED && stabilityScore > 0.2f -> R.string.batch_scan_hint_steady
                        stabilizerPhase == StabilizerPhase.LOCKED -> R.string.batch_scan_hint_locked
                        stabilizerPhase == StabilizerPhase.HOLDING -> R.string.batch_scan_hint_holding
                        stabilizerPhase == StabilizerPhase.ACQUIRING -> R.string.batch_scan_hint_acquiring
                        else -> R.string.batch_scan_hint_searching
                    }
                    Surface(
                        color = Color.Black.copy(alpha = 0.56f),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = stringResource(hintRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                stabilizerPhase == StabilizerPhase.LOCKED -> ScannerEdgeActive
                                stabilizerPhase == StabilizerPhase.HOLDING -> ScannerEdgeHolding
                                else -> ScannerTextLight
                            },
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(ScannerBgColor.copy(alpha = 0.80f))
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable(enabled = batchState.drafts.isNotEmpty(), onClick = onOpenReview)
                            .testTag("batch_camera_thumb_stack"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (lastThumbBitmap != null) {
                            Image(
                                bitmap = lastThumbBitmap!!.asImageBitmap(),
                                contentDescription = stringResource(R.string.batch_review_title, batchState.totalCount),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp)
                                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = batchState.totalCount.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White
                                )
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.PhotoLibrary,
                                contentDescription = null,
                                tint = ScannerTextLight.copy(alpha = 0.65f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier.size(88.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.28f),
                                style = Stroke(width = 5f)
                            )
                            if (stabilityScore > 0.01f && batchState.isAutoCapture) {
                                drawArc(
                                    color = ScannerEdgeActive,
                                    startAngle = -90f,
                                    sweepAngle = 360f * stabilityScore,
                                    useCenter = false,
                                    style = Stroke(width = 7f, cap = StrokeCap.Round),
                                    topLeft = Offset(3.5f, 3.5f),
                                    size = Size(size.width - 7f, size.height - 7f)
                                )
                            }
                        }
                        Surface(
                            onClick = { triggerCapture(isManual = true) },
                            enabled = !isCapturing,
                            shape = CircleShape,
                            color = if (isCapturing) ScannerEdgeActive else Color.White,
                            modifier = Modifier
                                .size(68.dp)
                                .testTag("batch_camera_shutter_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (isCapturing) {
                                    CircularProgressIndicator(
                                        color = ScannerBgColor,
                                        strokeWidth = 3.dp,
                                        modifier = Modifier.size(28.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.PhotoCamera,
                                        contentDescription = stringResource(R.string.batch_scan_shutter_cd),
                                        tint = ScannerBgColor,
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = onOpenReview,
                        enabled = batchState.drafts.isNotEmpty() && !isCapturing,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ScannerEdgeActive,
                            contentColor = ScannerBgColor,
                            disabledContainerColor = Color.White.copy(alpha = 0.14f),
                            disabledContentColor = ScannerTextLight.copy(alpha = 0.45f)
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        modifier = Modifier.testTag("batch_camera_done_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.batch_scan_done_btn, batchState.totalCount),
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 112.dp)
        )
    }
}

@Composable
private fun AutoManualTogglePill(
    isAuto: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Surface(
        color = Color.Black.copy(alpha = 0.48f),
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToggleSegment(
                label = stringResource(R.string.batch_scan_mode_auto),
                icon = Icons.Outlined.AutoAwesome,
                selected = isAuto,
                onClick = { onToggle(true) },
                testTag = "batch_mode_auto_button"
            )
            ToggleSegment(
                label = stringResource(R.string.batch_scan_mode_manual),
                icon = Icons.Outlined.TouchApp,
                selected = !isAuto,
                onClick = { onToggle(false) },
                testTag = "batch_mode_manual_button"
            )
        }
    }
}

@Composable
private fun ToggleSegment(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) ScannerEdgeActive else Color.Transparent,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) ScannerBgColor else ScannerTextLight,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                ),
                color = if (selected) ScannerBgColor else ScannerTextLight
            )
        }
    }
}

@Composable
private fun CameraPresetChip(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = if (selected) ScannerEdgeActive.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.44f),
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) ScannerEdgeActive else Color.White.copy(alpha = 0.24f)
        ),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) ScannerEdgeActive else ScannerTextLight.copy(alpha = 0.8f),
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                ),
                color = if (selected) ScannerEdgeActive else ScannerTextLight,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun LiveQuadOverlay(
    quad: Quad?,
    phase: StabilizerPhase,
    isAutoCapture: Boolean,
    frameAspectRatio: Float,
    modifier: Modifier = Modifier
) {
    val guideQuad = remember {
        Quad(
            topLeft = PointF2D(0.10f, 0.16f),
            topRight = PointF2D(0.90f, 0.16f),
            bottomRight = PointF2D(0.90f, 0.84f),
            bottomLeft = PointF2D(0.10f, 0.84f)
        )
    }
    val activeQuad = quad ?: guideQuad
    val isDetected = quad != null

    val animSpec = tween<Offset>(durationMillis = 45, easing = FastOutSlowInEasing)
    val tlNorm by animateOffsetAsState(
        targetValue = Offset(activeQuad.topLeft.x, activeQuad.topLeft.y),
        animationSpec = animSpec,
        label = "quadTL"
    )
    val trNorm by animateOffsetAsState(
        targetValue = Offset(activeQuad.topRight.x, activeQuad.topRight.y),
        animationSpec = animSpec,
        label = "quadTR"
    )
    val brNorm by animateOffsetAsState(
        targetValue = Offset(activeQuad.bottomRight.x, activeQuad.bottomRight.y),
        animationSpec = animSpec,
        label = "quadBR"
    )
    val blNorm by animateOffsetAsState(
        targetValue = Offset(activeQuad.bottomLeft.x, activeQuad.bottomLeft.y),
        animationSpec = animSpec,
        label = "quadBL"
    )

    val scanTransition = rememberInfiniteTransition(label = "qrScanLine")
    val scanProgress by scanTransition.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scanProgress"
    )

    val strokeColor = when {
        phase == StabilizerPhase.LOCKED -> ScannerEdgeActive
        phase == StabilizerPhase.HOLDING -> ScannerEdgeHolding
        isDetected -> ScannerEdgeSearching
        else -> Color.White.copy(alpha = 0.72f)
    }

    Canvas(modifier = modifier) {
        val viewW = size.width
        val viewH = size.height
        val viewAspect = viewW / viewH.coerceAtLeast(1f)
        val drawW: Float
        val drawH: Float
        if (frameAspectRatio > viewAspect) {
            drawW = viewW
            drawH = viewW / frameAspectRatio
        } else {
            drawH = viewH
            drawW = viewH * frameAspectRatio
        }
        val offsetX = (viewW - drawW) * 0.5f
        val offsetY = (viewH - drawH) * 0.5f

        fun toScreen(norm: Offset): Offset = Offset(
            x = offsetX + norm.x * drawW,
            y = offsetY + norm.y * drawH
        )

        val tl = toScreen(tlNorm)
        val tr = toScreen(trNorm)
        val br = toScreen(brNorm)
        val bl = toScreen(blNorm)

        val maskPath = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(0f, 0f, viewW, viewH))
            moveTo(tl.x, tl.y)
            lineTo(tr.x, tr.y)
            lineTo(br.x, br.y)
            lineTo(bl.x, bl.y)
            close()
        }
        drawPath(maskPath, color = Color.Black.copy(alpha = if (isDetected) 0.36f else 0.24f))

        val quadPath = Path().apply {
            moveTo(tl.x, tl.y)
            lineTo(tr.x, tr.y)
            lineTo(br.x, br.y)
            lineTo(bl.x, bl.y)
            close()
        }

        if (isDetected) {
            drawPath(
                path = quadPath,
                color = strokeColor.copy(alpha = if (phase == StabilizerPhase.LOCKED) 0.16f else 0.10f)
            )
            drawPath(
                path = quadPath,
                color = strokeColor,
                style = Stroke(width = if (phase == StabilizerPhase.LOCKED) 5.5f else 3.5f)
            )
        } else {
            val lx = tl.x + (bl.x - tl.x) * scanProgress
            val ly = tl.y + (bl.y - tl.y) * scanProgress
            val rx = tr.x + (br.x - tr.x) * scanProgress
            val ry = tr.y + (br.y - tr.y) * scanProgress
            drawLine(
                color = ScannerEdgeActive.copy(alpha = 0.52f),
                start = Offset(lx + 18f, ly),
                end = Offset(rx - 18f, ry),
                strokeWidth = 2.5f,
                cap = StrokeCap.Round
            )
        }

        val corners = listOf(tl, tr, br, bl)
        val bracketLen = if (isDetected) 46f else 54f
        val outerColor = if (phase == StabilizerPhase.LOCKED || (isDetected && !isAutoCapture)) {
            ScannerEdgeActive
        } else {
            strokeColor
        }
        for (i in 0..3) {
            val cur = corners[i]
            val prev = corners[(i + 3) % 4]
            val next = corners[(i + 1) % 4]
            val dPrev = hypot(prev.x - cur.x, prev.y - cur.y).coerceAtLeast(1f)
            val dNext = hypot(next.x - cur.x, next.y - cur.y).coerceAtLeast(1f)
            val segPrev = bracketLen.coerceAtMost(dPrev * 0.36f)
            val segNext = bracketLen.coerceAtMost(dNext * 0.36f)
            val p1 = Offset(
                cur.x + (prev.x - cur.x) / dPrev * segPrev,
                cur.y + (prev.y - cur.y) / dPrev * segPrev
            )
            val p2 = Offset(
                cur.x + (next.x - cur.x) / dNext * segNext,
                cur.y + (next.y - cur.y) / dNext * segNext
            )
            drawLine(color = outerColor, start = cur, end = p1, strokeWidth = 10f, cap = StrokeCap.Round)
            drawLine(color = outerColor, start = cur, end = p2, strokeWidth = 10f, cap = StrokeCap.Round)
            drawLine(color = Color.White, start = cur, end = p1, strokeWidth = 4.5f, cap = StrokeCap.Round)
            drawLine(color = Color.White, start = cur, end = p2, strokeWidth = 4.5f, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun CameraFallbackPanel(
    title: String,
    body: String,
    primaryLabel: String,
    onPrimaryClick: () -> Unit,
    onPickImages: (() -> Unit)?,
    onClose: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("batch_fallback_close_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.form_close_cd),
                    tint = ScannerTextLight
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Column(
            modifier = Modifier.widthIn(max = 380.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = ScannerEdgeActive.copy(alpha = 0.16f),
                modifier = Modifier.size(72.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoCamera,
                        contentDescription = null,
                        tint = ScannerEdgeActive,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = ScannerTextLight,
                textAlign = TextAlign.Center
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = ScannerTextLight.copy(alpha = 0.78f),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Button(
                onClick = onPrimaryClick,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ScannerEdgeActive,
                    contentColor = ScannerBgColor
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("batch_fallback_primary_button")
            ) {
                Text(primaryLabel)
            }
            if (onPickImages != null) {
                OutlinedButton(
                    onClick = onPickImages,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ScannerTextLight.copy(alpha = 0.35f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ScannerTextLight),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("batch_fallback_gallery_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.batch_scan_pick_instead))
                }
            }
        }
        Spacer(modifier = Modifier.weight(1.2f))
    }
}
