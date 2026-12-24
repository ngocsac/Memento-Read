package com.example.data.pdf

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.StatFs
import androidx.core.content.FileProvider
import com.example.core.pdf.FastPdfWriter
import com.example.core.pdf.MergePageSource
import com.example.data.local.entity.BookPageEntity
import com.example.data.repository.effectiveFilePath
import com.example.data.storage.LocalPageImageStorage
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.Normalizer
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

enum class ExportMode {
    FULL_BOOK,
    PAGE_RANGE,
    SELECTED_PAGES
}

data class ExportSummary(
    val fileName: String,
    val pageCount: Int,
    val sizeBytes: Long,
    val savedUri: Uri? = null,
    val outputFile: File? = null,
    val shareCacheFile: File? = null
)

/**
 * Bộ xuất và chia sẻ sách PDF hoàn toàn ngoại tuyến:
 * - Zero-loss fast path: ghép trực tiếp luồng JPEG nhúng trong PDF bằng [FastPdfWriter.writeMergedPages] (RAM ~ 64KB).
 * - Fallback: với PDF định dạng cũ hoặc tệp ảnh, render từng trang qua [PdfPageRenderer] ra JPEG tạm, nhúng rồi xóa ngay.
 * - Hỗ trợ toàn bộ sách, khoảng trang, hoặc các trang đã chọn; giữ nguyên tỷ lệ và kích thước từng trang.
 * - Hỗ trợ hủy giữa chừng, kiểm tra dung lượng trống và xác minh %PDF- / %%EOF trước khi hoàn tất.
 */
object PdfExporter {

    private const val FALLBACK_RENDER_WIDTH_PX = 1800
    private const val FALLBACK_JPEG_QUALITY = 85
    private const val MAX_FILE_NAME_BASE_LEN = 80
    private val INVALID_FILE_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private val MULTI_SPACE_OR_UNDERSCORE = Regex("[\\s_]+")

    fun sanitizeFileName(raw: String, fallback: String = "MementoRead_Export"): String {
        val withoutExt = raw.trim().let { name ->
            if (name.endsWith(".pdf", ignoreCase = true)) name.dropLast(4) else name
        }
        val cleaned = withoutExt
            .replace(INVALID_FILE_CHARS, " ")
            .replace(MULTI_SPACE_OR_UNDERSCORE, " ")
            .trim(' ', '.', '-', '_')
            .take(MAX_FILE_NAME_BASE_LEN)
            .trim(' ', '.', '-', '_')

        val safeBase = if (cleaned.isNotEmpty()) cleaned else fallback
        return "$safeBase.pdf"
    }

    fun defaultExportFileName(bookTitle: String, suffix: String = ""): String {
        val base = Normalizer.normalize(bookTitle.trim(), Normalizer.Form.NFC)
        val combined = if (suffix.isBlank()) base else "${base}_$suffix"
        return sanitizeFileName(combined, fallback = "MementoRead_Book")
    }

    fun validatePageRange(fromText: String, toText: String, totalPages: Int): Result<IntRange> {
        if (totalPages <= 0) {
            return Result.failure(IllegalArgumentException("Sách chưa có trang nào để xuất."))
        }
        val from = fromText.trim().toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("Vui lòng nhập số trang bắt đầu hợp lệ."))
        val to = toText.trim().toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("Vui lòng nhập số trang kết thúc hợp lệ."))
        if (from < 1 || to < 1) {
            return Result.failure(IllegalArgumentException("Số trang phải lớn hơn hoặc bằng 1."))
        }
        if (from > to) {
            return Result.failure(IllegalArgumentException("Trang bắt đầu không được lớn hơn trang kết thúc."))
        }
        if (to > totalPages) {
            return Result.failure(IllegalArgumentException("Trang kết thúc vượt quá tổng số $totalPages trang."))
        }
        return Result.success(from..to)
    }

    suspend fun exportPagesToUri(
        context: Context,
        pages: List<BookPageEntity>,
        destinationUri: Uri,
        requestedFileName: String,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): ExportSummary = withContext(Dispatchers.IO) {
        require(pages.isNotEmpty()) { "Không có trang sách nào được chọn để xuất PDF." }
        val safeName = sanitizeFileName(requestedFileName)
        val shareDir = File(context.cacheDir, LocalPageImageStorage.SHARED_EXPORTS_DIR_NAME).apply { mkdirs() }
        val stagingFile = File(shareDir, "export_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}_$safeName")

        try {
            val fileSummary = exportPagesToFile(
                pages = pages,
                outputFile = stagingFile,
                tempWorkDir = File(shareDir, "tmp_${UUID.randomUUID().toString().take(6)}"),
                displayFileName = safeName,
                onProgress = onProgress
            )

            coroutineContext.ensureActive()

            val outStream = context.contentResolver.openOutputStream(destinationUri, "w")
                ?: throw IllegalStateException("Không thể ghi vào vị trí lưu đã chọn.")
            outStream.use { os ->
                FileInputStream(stagingFile).use { fis ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = fis.read(buf)
                        if (n <= 0) break
                        os.write(buf, 0, n)
                    }
                }
                os.flush()
            }

            fileSummary.copy(
                savedUri = destinationUri,
                outputFile = null,
                shareCacheFile = stagingFile
            )
        } catch (t: Throwable) {
            if (stagingFile.exists()) stagingFile.delete()
            throw t
        }
    }

    /**
     * Ghép danh sách [BookPageEntity] (theo đúng thứ tự truyền vào) thành 1 tệp PDF tại [outputFile].
     * Dùng tệp tạm `.tmp`, xác minh cấu trúc %PDF-/%%EOF rồi mới đổi tên nguyên tử sang [outputFile].
     */
    suspend fun exportPagesToFile(
        pages: List<BookPageEntity>,
        outputFile: File,
        tempWorkDir: File? = null,
        displayFileName: String = outputFile.name,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): ExportSummary = withContext(Dispatchers.IO) {
        val orderedPages = pages.mapNotNull { page ->
            val path = page.effectiveFilePath() ?: return@mapNotNull null
            val f = File(path)
            if (f.exists() && f.length() > 0L) page to f else null
        }
        if (orderedPages.isEmpty()) {
            throw IllegalStateException("Không tìm thấy tệp trang sách hợp lệ để xuất PDF.")
        }

        val estimatedBytes = orderedPages.sumOf { it.second.length() } + 256 * 1024L
        outputFile.parentFile?.mkdirs()
        if (!hasAvailableSpace(outputFile.parentFile, estimatedBytes)) {
            throw IllegalStateException("Dung lượng trống trên thiết bị không đủ để xuất tệp PDF.")
        }

        val fallbackDir = (tempWorkDir ?: File(outputFile.parentFile, ".pdf_export_tmp_${UUID.randomUUID().toString().take(6)}"))
        val tempFallbackFiles = ArrayList<File>()
        val tmpOutput = File(outputFile.parentFile, "${outputFile.name}.${UUID.randomUUID().toString().take(6)}.tmp")

        try {
            val sources = ArrayList<MergePageSource>(orderedPages.size)
            for ((idx, pair) in orderedPages.withIndex()) {
                coroutineContext.ensureActive()
                val (_, file) = pair

                if (file.extension.equals("pdf", ignoreCase = true)) {
                    val fastRef = FastPdfWriter.inspectSingleJpegPdf(file)
                    if (fastRef != null) {
                        sources.add(MergePageSource.EmbeddedPdfStream(fastRef))
                    } else {
                        // Nhánh dự phòng cho PDF cũ không phải đơn trang /DCTDecode
                        fallbackDir.mkdirs()
                        val pageCount = PdfPageRenderer.getPdfPageCount(file)
                        for (pIdx in 0 until pageCount) {
                            coroutineContext.ensureActive()
                            val bmp = PdfPageRenderer.renderPageForExport(file, pIdx, FALLBACK_RENDER_WIDTH_PX)
                                ?: throw IllegalStateException("Không thể đọc trang ${idx + 1} để xuất PDF.")
                            val tmpJpg = File(fallbackDir, "fb_${idx}_$pIdx.jpg")
                            try {
                                FileOutputStream(tmpJpg).use { fos ->
                                    bmp.compress(Bitmap.CompressFormat.JPEG, FALLBACK_JPEG_QUALITY, fos)
                                }
                            } finally {
                                bmp.recycle()
                            }
                            tempFallbackFiles.add(tmpJpg)
                            sources.add(MergePageSource.JpegFilePage(tmpJpg, normalizeA4 = true))
                        }
                    }
                } else {
                    // Hỗ trợ tệp ảnh cũ (nếu có dữ liệu legacy)
                    val jpgHeader = FastPdfWriter.parseJpegHeader(file)
                    if (jpgHeader != null) {
                        sources.add(MergePageSource.JpegFilePage(file, normalizeA4 = true))
                    } else {
                        fallbackDir.mkdirs()
                        val bmp = PdfPageRenderer.renderPageForExport(file, 0, FALLBACK_RENDER_WIDTH_PX)
                            ?: throw IllegalStateException("Không thể đọc ảnh trang ${idx + 1} để xuất PDF.")
                        val tmpJpg = File(fallbackDir, "img_$idx.jpg")
                        try {
                            FileOutputStream(tmpJpg).use { fos ->
                                bmp.compress(Bitmap.CompressFormat.JPEG, FALLBACK_JPEG_QUALITY, fos)
                            }
                        } finally {
                            bmp.recycle()
                        }
                        tempFallbackFiles.add(tmpJpg)
                        sources.add(MergePageSource.JpegFilePage(tmpJpg, normalizeA4 = true))
                    }
                }
            }

            coroutineContext.ensureActive()

            val currentCtx = coroutineContext
            val writtenBytes = FileOutputStream(tmpOutput).use { fos ->
                val bytes = FastPdfWriter.writeMergedPages(
                    pages = sources,
                    outputStream = fos,
                    onProgress = onProgress,
                    checkCancelled = {
                        currentCtx.ensureActive()
                    }
                )
                fos.fd.sync()
                bytes
            }

            if (writtenBytes <= 0L || !FastPdfWriter.hasValidPdfStructure(tmpOutput)) {
                throw IllegalStateException("Tệp PDF xuất ra không hợp lệ.")
            }

            if (outputFile.exists()) outputFile.delete()
            if (!tmpOutput.renameTo(outputFile)) {
                FileInputStream(tmpOutput).use { fis ->
                    FileOutputStream(outputFile).use { fos ->
                        fis.copyTo(fos)
                        fos.fd.sync()
                    }
                }
                tmpOutput.delete()
            }

            if (!FastPdfWriter.hasValidPdfStructure(outputFile)) {
                outputFile.delete()
                throw IllegalStateException("Không thể xác minh tệp PDF sau khi xuất.")
            }

            ExportSummary(
                fileName = displayFileName,
                pageCount = sources.size,
                sizeBytes = outputFile.length(),
                outputFile = outputFile
            )
        } catch (t: Throwable) {
            if (tmpOutput.exists()) tmpOutput.delete()
            throw t
        } finally {
            tempFallbackFiles.forEach { it.delete() }
            if (fallbackDir.exists()) fallbackDir.deleteRecursively()
        }
    }

    /**
     * Tạo Intent chia sẻ PDF chuẩn Android Sharesheet với quyền đọc tạm thời an toàn.
     */
    fun createShareIntent(context: Context, summary: ExportSummary): Intent? {
        val shareUri: Uri = when {
            summary.shareCacheFile != null && summary.shareCacheFile.exists() -> {
                val authority = "${context.packageName}.fileprovider"
                FileProvider.getUriForFile(context, authority, summary.shareCacheFile)
            }
            summary.savedUri != null -> summary.savedUri
            summary.outputFile != null && summary.outputFile.exists() -> {
                val authority = "${context.packageName}.fileprovider"
                FileProvider.getUriForFile(context, authority, summary.outputFile)
            }
            else -> return null
        }

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, shareUri)
            putExtra(Intent.EXTRA_TITLE, summary.fileName)
            putExtra(Intent.EXTRA_SUBJECT, summary.fileName)
            clipData = ClipData.newRawUri(summary.fileName, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Chia sẻ PDF").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun hasAvailableSpace(dir: File?, bytesNeeded: Long): Boolean {
        if (dir == null || !dir.exists()) return true
        val safetyMargin = 1024L * 1024L
        return runCatching {
            StatFs(dir.absolutePath).availableBytes >= bytesNeeded + safetyMargin
        }.getOrDefault(true)
    }
}
