package com.example.data.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.StatFs
import androidx.core.content.FileProvider
import com.example.core.pdf.FastPdfWriter
import com.example.core.scan.Quad
import com.example.core.scan.ScanFilter
import com.example.data.model.ScanEnhanceMode
import com.example.data.pdf.DocumentScanEngine
import com.example.data.pdf.PdfPageRenderer
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Kết quả xuất một trang sách thành tệp PDF 1.4 nén trực tiếp (/DCTDecode) đã qua xác minh toàn vẹn.
 */
data class SavedPdfPage(
    val pdfPath: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int
)

/**
 * Cặp tệp lưu tạm trên đĩa cho mỗi trang đang quét:
 * - `{uuid}_raw.jpg`: ảnh gốc đã xoay EXIF, nén JPEG quality 88.
 * - `{uuid}_proc.jpg`: ảnh đã làm phẳng + khử bóng + lọc.
 * Chỉ được xóa SAU KHI PDF đã được xác minh toàn vẹn và bản ghi DB đã lưu thành công.
 */
data class DraftDiskFiles(
    val uuid: String,
    val rawFile: File,
    val procFile: File,
    val detectedQuad: Quad? = null
)

interface PageImageStorage {
    suspend fun stageUriToDraftFiles(uri: Uri): DraftDiskFiles
    suspend fun finalizeCapturedCameraFile(tempCaptureFile: File): DraftDiskFiles
    suspend fun loadOrientedBitmap(
        file: File,
        maxDimensionPx: Int = DocumentScanEngine.RAW_DECODE_MAX_DIM
    ): Bitmap

    suspend fun loadPreviewBitmap(
        file: File,
        maxDimensionPx: Int = DocumentScanEngine.PREVIEW_MAX_DIM
    ): Bitmap

    suspend fun processDraftToProc(
        rawFile: File,
        procFile: File,
        quad: Quad?,
        rotationDegrees: Int,
        filter: ScanFilter,
        normalizeA4: Boolean,
        autoFlattenShadowRemoval: Boolean = true,
        brightness: Int = 0,
        contrast: Float = 1f
    ): Triple<Quad, Int, Int>

    suspend fun exportProcJpegToPdf(
        bookId: Long,
        procFile: File,
        normalizeA4: Boolean
    ): SavedPdfPage

    suspend fun exportBatchToSinglePdf(
        bookId: Long,
        procFiles: List<File>,
        normalizeA4: Boolean
    ): SavedPdfPage

    suspend fun processAndSavePdf(
        bookId: Long,
        sourceBitmap: Bitmap,
        quad: Quad,
        enhanceMode: ScanEnhanceMode,
        normalizeA4: Boolean = true,
        autoFlattenShadowRemoval: Boolean = true,
        brightness: Int = 0,
        contrast: Float = 1f
    ): SavedPdfPage

    fun verifyPdfIntegrity(file: File): Boolean
    fun hasSufficientSpace(bytesNeeded: Long): Boolean
    fun getTotalStorageBytes(): Long
    fun cleanupOrphanTempFiles(): Int

    suspend fun saveBookCoverFromUri(uri: Uri): String
    fun deleteBookCoverFile(path: String?)

    fun createTempCameraCaptureFile(): File
    fun uriForTempCaptureFile(file: File): Uri
    fun deleteDraftFiles(rawFile: File?, procFile: File?)
    fun deleteTempFile(file: File?)
    fun deletePageFile(path: String?)
    fun deleteBookDirectory(bookId: Long)
    fun getFileSizeBytes(path: String?): Long
}

class LocalPageImageStorage(
    private val context: Context
) : PageImageStorage {

    private val pdfsRootDir: File
        get() = File(context.filesDir, PDFS_DIR_NAME)

    private val legacyScansRootDir: File
        get() = File(context.filesDir, LEGACY_SCANS_DIR_NAME)

    private val coversRootDir: File
        get() = File(context.filesDir, COVERS_DIR_NAME)

    private val cameraCacheDir: File
        get() = File(context.cacheDir, CAMERA_CACHE_DIR_NAME).apply { mkdirs() }

    private val draftCacheDir: File
        get() = File(context.cacheDir, DRAFT_CACHE_DIR_NAME).apply { mkdirs() }

    override suspend fun stageUriToDraftFiles(uri: Uri): DraftDiskFiles = withContext(Dispatchers.IO) {
        val tempIn = File(cameraCacheDir, "in_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Không thể mở ảnh đã chọn.")
            input.use { stream ->
                FileOutputStream(tempIn).use { out ->
                    stream.copyTo(out)
                }
            }
            writeNormalizedRawAndCreatePair(tempIn)
        } finally {
            tempIn.delete()
        }
    }

    override suspend fun finalizeCapturedCameraFile(tempCaptureFile: File): DraftDiskFiles =
        withContext(Dispatchers.IO) {
            try {
                writeNormalizedRawAndCreatePair(tempCaptureFile)
            } finally {
                deleteTempFile(tempCaptureFile)
            }
        }

    private fun writeNormalizedRawAndCreatePair(sourceFile: File): DraftDiskFiles {
        val uuid = UUID.randomUUID().toString()
        val rawFile = File(draftCacheDir, "${uuid}_raw.jpg")
        val procFile = File(draftCacheDir, "${uuid}_proc.jpg")

        val decoded = decodeOrientedScaled(sourceFile, DocumentScanEngine.RAW_DECODE_MAX_DIM)
        val staticQuad = try {
            FileOutputStream(rawFile).use { fos ->
                if (!decoded.compress(Bitmap.CompressFormat.JPEG, DocumentScanEngine.RAW_CACHE_JPEG_QUALITY, fos)) {
                    throw IllegalStateException("Không thể lưu ảnh chụp tạm.")
                }
                fos.fd.sync()
            }
            val detection = DocumentScanEngine.detectCorners(decoded)
            if (detection.isConfident) detection.quad else null
        } finally {
            decoded.recycle()
        }
        return DraftDiskFiles(
            uuid = uuid,
            rawFile = rawFile,
            procFile = procFile,
            detectedQuad = staticQuad
        )
    }

    override suspend fun loadOrientedBitmap(file: File, maxDimensionPx: Int): Bitmap =
        withContext(Dispatchers.IO) {
            decodeOrientedScaled(file, maxDimensionPx)
        }

    override suspend fun loadPreviewBitmap(file: File, maxDimensionPx: Int): Bitmap =
        withContext(Dispatchers.IO) {
            decodeOrientedScaled(file, maxDimensionPx)
        }

    override suspend fun processDraftToProc(
        rawFile: File,
        procFile: File,
        quad: Quad?,
        rotationDegrees: Int,
        filter: ScanFilter,
        normalizeA4: Boolean,
        autoFlattenShadowRemoval: Boolean,
        brightness: Int,
        contrast: Float
    ): Triple<Quad, Int, Int> = withContext(Dispatchers.Default) {
        val base = decodeOrientedScaled(rawFile, DocumentScanEngine.RAW_DECODE_MAX_DIM)
        val oriented = DocumentScanEngine.rotateBitmapClockwise(base, rotationDegrees)
        if (oriented !== base) base.recycle()

        try {
            val activeQuad = when {
                quad != null -> quad
                autoFlattenShadowRemoval -> DocumentScanEngine.detectCorners(oriented).quad
                else -> Quad.fullFrame()
            }
            val (outW, outH) = DocumentScanEngine.warpFilterAndWriteJpeg(
                sourceBitmap = oriented,
                quad = activeQuad,
                filter = filter,
                normalizeA4 = normalizeA4,
                outputFile = procFile,
                removeShadow = autoFlattenShadowRemoval,
                brightness = brightness,
                contrast = contrast
            )
            Triple(activeQuad, outW, outH)
        } finally {
            oriented.recycle()
        }
    }

    /**
     * Ghi PDF theo quy trình an toàn:
     * 1. Ghi vào tệp tạm `.pdf.tmp` + fsync.
     * 2. Xác minh tệp tạm tồn tại, kích thước > 0, cấu trúc PDF hợp lệ và mở được.
     * 3. Đổi tên nguyên tử sang tệp `.pdf` chính thức.
     * 4. Xác minh lại tệp đích. Nếu lỗi ở bất kỳ bước nào sẽ xóa tệp tạm và báo lỗi.
     * LƯU Ý: KHÔNG xóa `procFile` ở đây — chỉ xóa sau khi DB đã chèn/cập nhật thành công.
     */
    override suspend fun exportProcJpegToPdf(
        bookId: Long,
        procFile: File,
        normalizeA4: Boolean
    ): SavedPdfPage = withContext(Dispatchers.IO) {
        if (!procFile.exists() || procFile.length() == 0L) {
            throw IllegalStateException("Tệp ảnh xử lý không tồn tại.")
        }
        val estimatedBytes = (procFile.length() * 1.25).toLong() + 64 * 1024L
        if (!hasSufficientSpace(estimatedBytes)) {
            throw IllegalStateException("Bộ nhớ thiết bị sắp đầy, không thể tạo tệp PDF.")
        }
        val header = FastPdfWriter.parseJpegHeader(procFile)
            ?: throw IllegalStateException("Tệp ảnh xử lý không hợp lệ.")

        val dir = bookPdfDir(bookId)
        val baseName = "page_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val tmpFile = File(dir, "$baseName.pdf.tmp")
        val destination = File(dir, "$baseName.pdf")

        try {
            val sizeBytes = FastPdfWriter.writeSingleJpegFile(
                jpegFile = procFile,
                outputFile = tmpFile,
                normalizeA4 = normalizeA4
            )
            if (sizeBytes <= 0L || !verifyPdfIntegrity(tmpFile)) {
                throw IllegalStateException("Tệp PDF tạo ra không đạt kiểm tra toàn vẹn.")
            }
            moveAtomically(tmpFile, destination)
            if (!verifyPdfIntegrity(destination)) {
                destination.delete()
                throw IllegalStateException("Không thể xác minh tệp PDF sau khi lưu.")
            }
            SavedPdfPage(
                pdfPath = destination.absolutePath,
                sizeBytes = destination.length(),
                width = header.width,
                height = header.height
            )
        } catch (t: Throwable) {
            if (tmpFile.exists()) tmpFile.delete()
            throw t
        }
    }

    override suspend fun exportBatchToSinglePdf(
        bookId: Long,
        procFiles: List<File>,
        normalizeA4: Boolean
    ): SavedPdfPage = withContext(Dispatchers.IO) {
        require(procFiles.isNotEmpty()) { "Không có trang để xuất PDF." }
        val estimatedBytes = procFiles.sumOf { it.length() } + 256 * 1024L
        if (!hasSufficientSpace(estimatedBytes)) {
            throw IllegalStateException("Bộ nhớ thiết bị sắp đầy, không thể tạo tệp PDF.")
        }
        val dir = bookPdfDir(bookId)
        val baseName = "batch_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val tmpFile = File(dir, "$baseName.pdf.tmp")
        val destination = File(dir, "$baseName.pdf")
        try {
            val sizeBytes = FastPdfWriter.writeJpegFiles(
                jpegFiles = procFiles,
                outputFile = tmpFile,
                normalizeA4 = normalizeA4
            )
            if (sizeBytes <= 0L || !verifyPdfIntegrity(tmpFile)) {
                throw IllegalStateException("Tệp PDF gộp không đạt kiểm tra toàn vẹn.")
            }
            moveAtomically(tmpFile, destination)
            if (!verifyPdfIntegrity(destination)) {
                destination.delete()
                throw IllegalStateException("Không thể xác minh tệp PDF sau khi lưu.")
            }
            val firstHeader = FastPdfWriter.parseJpegHeader(procFiles.first())
            SavedPdfPage(
                pdfPath = destination.absolutePath,
                sizeBytes = destination.length(),
                width = firstHeader?.width ?: 0,
                height = firstHeader?.height ?: 0
            )
        } catch (t: Throwable) {
            if (tmpFile.exists()) tmpFile.delete()
            throw t
        }
    }

    override suspend fun processAndSavePdf(
        bookId: Long,
        sourceBitmap: Bitmap,
        quad: Quad,
        enhanceMode: ScanEnhanceMode,
        normalizeA4: Boolean,
        autoFlattenShadowRemoval: Boolean,
        brightness: Int,
        contrast: Float
    ): SavedPdfPage = withContext(Dispatchers.Default) {
        val tempProc = File(draftCacheDir, "tmp_${UUID.randomUUID()}_proc.jpg")
        try {
            DocumentScanEngine.warpFilterAndWriteJpeg(
                sourceBitmap = sourceBitmap,
                quad = quad,
                filter = enhanceMode.toScanFilter(),
                normalizeA4 = normalizeA4,
                outputFile = tempProc,
                removeShadow = autoFlattenShadowRemoval,
                brightness = brightness,
                contrast = contrast
            )
            exportProcJpegToPdf(bookId, tempProc, normalizeA4)
        } finally {
            tempProc.delete()
        }
    }

    override fun verifyPdfIntegrity(file: File): Boolean {
        if (!file.exists() || file.length() < 32L) return false
        if (!FastPdfWriter.hasValidPdfStructure(file)) return false
        return PdfPageRenderer.verifyPdfOpenable(file)
    }

    override fun hasSufficientSpace(bytesNeeded: Long): Boolean {
        val safetyMargin = 1024L * 1024L // Dự phòng tối thiểu 1 MB
        return runCatching {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.availableBytes >= bytesNeeded + safetyMargin
        }.getOrDefault(true)
    }

    override fun getTotalStorageBytes(): Long {
        return directorySizeBytes(pdfsRootDir) +
            directorySizeBytes(legacyScansRootDir) +
            directorySizeBytes(coversRootDir)
    }

    override suspend fun saveBookCoverFromUri(uri: Uri): String = withContext(Dispatchers.IO) {
        val tempIn = File(cameraCacheDir, "cover_in_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.tmp")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Không thể mở ảnh bìa đã chọn.")
            input.use { stream ->
                FileOutputStream(tempIn).use { out ->
                    stream.copyTo(out)
                }
            }
            val bitmap = decodeOrientedScaled(tempIn, maxDimensionPx = COVER_MAX_DIM_PX)
            try {
                coversRootDir.mkdirs()
                val dest = File(coversRootDir, "cover_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.jpg")
                FileOutputStream(dest).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 86, out)
                    out.fd.sync()
                }
                dest.absolutePath
            } finally {
                bitmap.recycle()
            }
        } finally {
            tempIn.delete()
        }
    }

    override fun deleteBookCoverFile(path: String?) {
        if (path.isNullOrBlank()) return
        val file = File(path)
        if (file.exists() && file.absolutePath.startsWith(coversRootDir.absolutePath)) {
            file.delete()
        }
    }

    /**
     * Dọn dẹp tệp tạm mồ côi khi khởi động ứng dụng.
     * Tuyệt đối KHÔNG chạm vào các tệp `.pdf` chính thức trong `book_pdfs/` hoặc ảnh trong `book_scans/`.
     */
    override fun cleanupOrphanTempFiles(): Int {
        var deleted = 0
        listOf(cameraCacheDir, draftCacheDir).forEach { dir ->
            dir.listFiles()?.forEach { f ->
                if (f.deleteRecursively()) deleted++
            }
        }
        val sharedExportsDir = File(context.cacheDir, SHARED_EXPORTS_DIR_NAME)
        if (sharedExportsDir.exists()) {
            val cutoff = System.currentTimeMillis() - 60L * 60L * 1000L
            sharedExportsDir.listFiles()?.forEach { f ->
                if (f.lastModified() < cutoff && f.deleteRecursively()) deleted++
            }
        }
        // Dọn tệp .tmp bỏ dở trong thư mục PDF mà KHÔNG bao giờ xóa .pdf thật
        if (pdfsRootDir.exists()) {
            pdfsRootDir.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".tmp", ignoreCase = true) }
                .forEach { tmp ->
                    if (tmp.delete()) deleted++
                }
        }
        return deleted
    }

    override fun createTempCameraCaptureFile(): File {
        return File(
            cameraCacheDir,
            "capture_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.jpg"
        )
    }

    override fun uriForTempCaptureFile(file: File): Uri {
        val authority = "${context.packageName}.fileprovider"
        return FileProvider.getUriForFile(context, authority, file)
    }

    override fun deleteDraftFiles(rawFile: File?, procFile: File?) {
        deleteTempFile(rawFile)
        deleteTempFile(procFile)
    }

    override fun deleteTempFile(file: File?) {
        if (file == null) return
        val inTemp = file.absolutePath.startsWith(cameraCacheDir.absolutePath) ||
            file.absolutePath.startsWith(draftCacheDir.absolutePath)
        if (file.exists() && inTemp) {
            file.delete()
        }
    }

    override fun deletePageFile(path: String?) {
        if (path.isNullOrBlank()) return
        PdfPageRenderer.invalidate(path)
        val file = File(path)
        val insidePrivateStorage = file.absolutePath.startsWith(pdfsRootDir.absolutePath) ||
            file.absolutePath.startsWith(legacyScansRootDir.absolutePath)
        if (file.exists() && insidePrivateStorage) {
            file.delete()
        }
    }

    override fun deleteBookDirectory(bookId: Long) {
        val pdfDir = File(pdfsRootDir, bookId.toString())
        if (pdfDir.exists()) pdfDir.deleteRecursively()
        val legacyDir = File(legacyScansRootDir, bookId.toString())
        if (legacyDir.exists()) legacyDir.deleteRecursively()
    }

    override fun getFileSizeBytes(path: String?): Long {
        if (path.isNullOrBlank()) return 0L
        val file = File(path)
        return if (file.exists()) file.length() else 0L
    }

    private fun moveAtomically(src: File, dst: File) {
        if (dst.exists()) dst.delete()
        if (src.renameTo(dst)) return
        FileInputStream(src).use { fis ->
            FileOutputStream(dst).use { fos ->
                fis.copyTo(fos)
                fos.fd.sync()
            }
        }
        src.delete()
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun bookPdfDir(bookId: Long): File =
        File(pdfsRootDir, bookId.toString()).apply { mkdirs() }

    private fun decodeOrientedScaled(file: File, maxDimensionPx: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("Tệp ảnh không hợp lệ.")
        }

        val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOptions)
            ?: throw IllegalStateException("Không thể giải mã tệp ảnh.")

        val orientation = readExifOrientation(file)
        val oriented = rotateByExif(decoded, orientation)
        if (oriented !== decoded) decoded.recycle()

        val longest = maxOf(oriented.width, oriented.height)
        return if (longest <= maxDimensionPx) {
            oriented
        } else {
            val ratio = maxDimensionPx.toFloat() / longest.toFloat()
            val scaled = Bitmap.createScaledBitmap(
                oriented,
                (oriented.width * ratio).toInt().coerceAtLeast(1),
                (oriented.height * ratio).toInt().coerceAtLeast(1),
                true
            )
            if (scaled !== oriented) oriented.recycle()
            scaled
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var inSampleSize = 1
        val longest = maxOf(width, height)
        while ((longest / inSampleSize) > maxDim * 2) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private fun readExifOrientation(file: File): Int = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun rotateByExif(bitmap: Bitmap, orientation: Int): Bitmap {
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return bitmap
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    companion object {
        const val PDFS_DIR_NAME = "book_pdfs"
        const val LEGACY_SCANS_DIR_NAME = "book_scans"
        const val COVERS_DIR_NAME = "book_covers"
        const val CAMERA_CACHE_DIR_NAME = "camera_captures"
        const val DRAFT_CACHE_DIR_NAME = "scan_drafts"
        const val SHARED_EXPORTS_DIR_NAME = "shared_exports"
        private const val COVER_MAX_DIM_PX = 800
    }
}

fun ScanEnhanceMode.toScanFilter(): ScanFilter = when (this) {
    ScanEnhanceMode.ORIGINAL -> ScanFilter.ORIGINAL
    ScanEnhanceMode.AUTO_CLEAN -> ScanFilter.AUTO_CLEAN
    ScanEnhanceMode.ENHANCED -> ScanFilter.ENHANCED
    ScanEnhanceMode.SHARP_DOC -> ScanFilter.SHARP_DOC
    ScanEnhanceMode.GRAYSCALE -> ScanFilter.GRAYSCALE
    ScanEnhanceMode.BLACK_WHITE -> ScanFilter.BLACK_WHITE
}

fun ScanFilter.toScanEnhanceMode(): ScanEnhanceMode = when (this) {
    ScanFilter.ORIGINAL -> ScanEnhanceMode.ORIGINAL
    ScanFilter.AUTO_CLEAN -> ScanEnhanceMode.AUTO_CLEAN
    ScanFilter.ENHANCED -> ScanEnhanceMode.ENHANCED
    ScanFilter.SHARP_DOC -> ScanEnhanceMode.SHARP_DOC
    ScanFilter.GRAYSCALE -> ScanEnhanceMode.GRAYSCALE
    ScanFilter.BLACK_WHITE -> ScanEnhanceMode.BLACK_WHITE
}
