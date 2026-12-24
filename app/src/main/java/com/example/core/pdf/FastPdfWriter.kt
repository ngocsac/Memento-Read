package com.example.core.pdf

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.max

/**
 * Thông số kích thước & kênh màu đọc trực tiếp từ header SOF marker của tệp JPEG.
 */
data class JpegHeaderInfo(
    val width: Int,
    val height: Int,
    val components: Int // 1 = DeviceGray, 3 = DeviceRGB
)

/**
 * Thông tin trang JPEG nhúng sẵn bên trong tệp PDF đơn trang tạo bởi FastPdfWriter,
 * cho phép ghép nhiều trang PDF lại thành 1 tệp mà KHÔNG giải nén lại ảnh (zero-loss, RAM ~ hằng số).
 */
data class EmbeddedJpegPageRef(
    val sourceFile: File,
    val streamDataOffset: Long,
    val streamDataLength: Long,
    val imageWidth: Int,
    val imageHeight: Int,
    val colorSpace: String,
    val mediaBoxW: Float,
    val mediaBoxH: Float,
    val drawW: Float,
    val drawH: Float,
    val offsetX: Float,
    val offsetY: Float
)

/**
 * Nguồn dữ liệu 1 trang để ghép vào PDF đầu ra.
 */
sealed interface MergePageSource {
    data class EmbeddedPdfStream(val ref: EmbeddedJpegPageRef) : MergePageSource
    data class JpegFilePage(
        val file: File,
        val mediaBoxW: Float? = null,
        val mediaBoxH: Float? = null,
        val normalizeA4: Boolean = true
    ) : MergePageSource
}

/**
 * Bộ ghi PDF 1.4 streaming siêu nhẹ, thuần Kotlin (Zero Dependency):
 * - Nhúng trực tiếp byte JPEG gốc bằng /Filter /DCTDecode qua BufferedOutputStream 64 KB.
 * - Hỗ trợ ghép trực tiếp các trang JPEG-in-PDF đã tồn tại (không mất chất lượng, giữ nguyên kích thước & tỷ lệ từng trang).
 * - Kiểm tra header/EOF cơ bản cho PDF đã lưu.
 */
object FastPdfWriter {

    const val A4_SHORT_PT = 595.28f
    const val A4_LONG_PT = 841.89f
    private const val STREAM_BUFFER_BYTES = 64 * 1024

    fun parseJpegHeader(jpegBytes: ByteArray): JpegHeaderInfo? {
        if (jpegBytes.size < 4) return null
        if ((jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) {
            return null
        }

        var pos = 2
        while (pos + 3 < jpegBytes.size) {
            while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and 0xFF) != 0xFF) {
                pos++
            }
            while (pos < jpegBytes.size && (jpegBytes[pos].toInt() and 0xFF) == 0xFF) {
                pos++
            }
            if (pos >= jpegBytes.size) break
            val marker = jpegBytes[pos].toInt() and 0xFF
            pos++

            if (marker == 0xDA || marker == 0xD9) break
            if (marker == 0x01 || marker in 0xD0..0xD7) continue

            if (pos + 1 >= jpegBytes.size) break
            val segLen = ((jpegBytes[pos].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 1].toInt() and 0xFF)
            if (segLen < 2 || pos + segLen > jpegBytes.size) break

            if (isSofMarker(marker)) {
                if (pos + 7 >= jpegBytes.size) return null
                val height = ((jpegBytes[pos + 3].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 4].toInt() and 0xFF)
                val width = ((jpegBytes[pos + 5].toInt() and 0xFF) shl 8) or (jpegBytes[pos + 6].toInt() and 0xFF)
                val components = jpegBytes[pos + 7].toInt() and 0xFF
                if (width <= 0 || height <= 0) return null
                return JpegHeaderInfo(width = width, height = height, components = components)
            }
            pos += segLen
        }
        return null
    }

    fun parseJpegHeader(file: File): JpegHeaderInfo? {
        if (!file.exists() || file.length() < 4L) return null
        val readLen = file.length().coerceAtMost(128 * 1024L).toInt()
        val buf = ByteArray(readLen)
        FileInputStream(file).use { fis ->
            var off = 0
            while (off < readLen) {
                val n = fis.read(buf, off, readLen - off)
                if (n <= 0) break
                off += n
            }
            val slice = if (off == readLen) buf else buf.copyOf(off)
            parseJpegHeader(slice)?.let { return it }
        }
        if (file.length() > 128 * 1024L) {
            return parseJpegHeader(file.readBytes())
        }
        return null
    }

    /**
     * Kiểm tra tính toàn vẹn cấu trúc cơ bản của tệp PDF (%PDF header, startxref, %%EOF, kích thước > 0).
     */
    fun hasValidPdfStructure(file: File): Boolean {
        if (!file.exists() || file.length() < 32L) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val headBuf = ByteArray(8)
                raf.readFully(headBuf)
                val head = String(headBuf, StandardCharsets.US_ASCII)
                if (!head.startsWith("%PDF-")) return@use false

                val tailLen = minOf(raf.length(), 1024L).toInt()
                raf.seek(raf.length() - tailLen)
                val tailBuf = ByteArray(tailLen)
                raf.readFully(tailBuf)
                val tail = String(tailBuf, StandardCharsets.US_ASCII)
                tail.contains("startxref") && tail.contains("%%EOF")
            }
        }.getOrDefault(false)
    }

    /**
     * Trích xuất metadata & byte offset luồng JPEG gốc từ PDF đơn trang do FastPdfWriter tạo ra
     * để ghép lại không mất chất lượng và không tốn RAM.
     * Trả về null nếu PDF là định dạng khác (sẽ được render dự phòng bằng PdfRenderer).
     */
    fun inspectSingleJpegPdf(file: File): EmbeddedJpegPageRef? {
        if (!hasValidPdfStructure(file)) return null
        return runCatching {
            val fileLen = file.length()
            val headRead = minOf(fileLen, 4096L).toInt()
            val tailRead = minOf(fileLen, 2048L).toInt()
            val headBytes = ByteArray(headRead)
            val tailBytes = ByteArray(tailRead)
            RandomAccessFile(file, "r").use { raf ->
                raf.readFully(headBytes)
                raf.seek(fileLen - tailRead)
                raf.readFully(tailBytes)
            }

            val head = String(headBytes, StandardCharsets.ISO_8859_1)
            val tail = String(tailBytes, StandardCharsets.ISO_8859_1)

            // Chỉ áp dụng fast zero-loss path cho PDF đúng 1 trang có /DCTDecode
            val countMatch = Regex("/Count\\s+(\\d+)").find(head) ?: return@runCatching null
            if (countMatch.groupValues[1].toIntOrNull() != 1) return@runCatching null
            if (!head.contains("/Filter /DCTDecode")) return@runCatching null

            val mediaMatch = Regex("/MediaBox\\s*\\[\\s*0\\s+0\\s+([\\d.]+)\\s+([\\d.]+)\\s*]").find(head)
                ?: return@runCatching null
            val mediaW = mediaMatch.groupValues[1].toFloatOrNull() ?: return@runCatching null
            val mediaH = mediaMatch.groupValues[2].toFloatOrNull() ?: return@runCatching null

            val width = Regex("/Width\\s+(\\d+)").find(head)?.groupValues?.get(1)?.toIntOrNull()
                ?: return@runCatching null
            val height = Regex("/Height\\s+(\\d+)").find(head)?.groupValues?.get(1)?.toIntOrNull()
                ?: return@runCatching null
            val colorSpace = when {
                head.contains("/ColorSpace /DeviceGray") -> "/DeviceGray"
                head.contains("/ColorSpace /DeviceRGB") -> "/DeviceRGB"
                else -> return@runCatching null
            }

            val imgObjHeaderIdx = head.indexOf("/Subtype /Image")
            if (imgObjHeaderIdx < 0) return@runCatching null
            val lenMatch = Regex("/Length\\s+(\\d+)").find(head, imgObjHeaderIdx) ?: return@runCatching null
            val streamLen = lenMatch.groupValues[1].toLongOrNull() ?: return@runCatching null
            val streamKeywordIdx = head.indexOf("stream\n", lenMatch.range.last)
            if (streamKeywordIdx < 0) return@runCatching null
            val dataStart = (streamKeywordIdx + 7).toLong()
            if (streamLen <= 0L || dataStart + streamLen >= fileLen) return@runCatching null

            // Kiểm tra byte đầu JPEG SOI (FF D8) để chắc chắn offset chính xác
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(dataStart)
                val b0 = raf.read()
                val b1 = raf.read()
                if (b0 != 0xFF || b1 != 0xD8) return@runCatching null
            }

            // Đọc ma trận cm từ content stream ở phần đuôi PDF (giữ nguyên căn lề & tỷ lệ)
            val cmMatch = Regex("([\\d.]+)\\s+0\\s+0\\s+([\\d.]+)\\s+([\\d.]+)\\s+([\\d.]+)\\s+cm").find(tail)
            val drawW = cmMatch?.groupValues?.get(1)?.toFloatOrNull() ?: mediaW
            val drawH = cmMatch?.groupValues?.get(2)?.toFloatOrNull() ?: mediaH
            val offX = cmMatch?.groupValues?.get(3)?.toFloatOrNull() ?: 0f
            val offY = cmMatch?.groupValues?.get(4)?.toFloatOrNull() ?: 0f

            EmbeddedJpegPageRef(
                sourceFile = file,
                streamDataOffset = dataStart,
                streamDataLength = streamLen,
                imageWidth = width,
                imageHeight = height,
                colorSpace = colorSpace,
                mediaBoxW = mediaW,
                mediaBoxH = mediaH,
                drawW = drawW,
                drawH = drawH,
                offsetX = offX,
                offsetY = offY
            )
        }.getOrNull()
    }

    /**
     * Ghép danh sách [MergePageSource] (hỗ trợ kích thước trang khác nhau) trực tiếp ra [outputStream].
     * Hoạt động theo kiểu streaming với bộ nhớ RAM gần như hằng số (~64KB buffer).
     */
    fun writeMergedPages(
        pages: List<MergePageSource>,
        outputStream: OutputStream,
        onProgress: ((current: Int, total: Int) -> Unit)? = null,
        checkCancelled: (() -> Unit)? = null
    ): Long {
        require(pages.isNotEmpty()) { "Cần ít nhất 1 trang để xuất PDF." }

        val pageCount = pages.size
        val totalObjects = 2 + pageCount * 3
        val offsets = LongArray(totalObjects + 1)
        val rawBuf = ByteArray(STREAM_BUFFER_BYTES)

        val cout = CountingOutputStream(BufferedOutputStream(outputStream, STREAM_BUFFER_BYTES))

        fun writeAscii(s: String) {
            cout.write(s.toByteArray(StandardCharsets.US_ASCII))
        }

        writeAscii("%PDF-1.4\n")
        cout.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))

        offsets[1] = cout.bytesWritten
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        offsets[2] = cout.bytesWritten
        val kidsRef = buildString {
            for (i in 0 until pageCount) {
                if (i > 0) append(' ')
                append(3 + i * 3)
                append(" 0 R")
            }
        }
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [$kidsRef] /Count $pageCount >>\nendobj\n")

        for (i in 0 until pageCount) {
            checkCancelled?.invoke()
            val pageObjId = 3 + i * 3
            val imgObjId = 4 + i * 3
            val cntObjId = 5 + i * 3

            val src = pages[i]
            val pageW: Float
            val pageH: Float
            val drawW: Float
            val drawH: Float
            val offX: Float
            val offY: Float
            val imgW: Int
            val imgH: Int
            val colorSpace: String
            val dataLen: Long

            when (src) {
                is MergePageSource.EmbeddedPdfStream -> {
                    val ref = src.ref
                    pageW = ref.mediaBoxW
                    pageH = ref.mediaBoxH
                    drawW = ref.drawW
                    drawH = ref.drawH
                    offX = ref.offsetX
                    offY = ref.offsetY
                    imgW = ref.imageWidth
                    imgH = ref.imageHeight
                    colorSpace = ref.colorSpace
                    dataLen = ref.streamDataLength
                }

                is MergePageSource.JpegFilePage -> {
                    val info = parseJpegHeader(src.file)
                        ?: throw IllegalArgumentException("Tệp JPEG không hợp lệ: ${src.file.name}")
                    val layout = if (src.mediaBoxW != null && src.mediaBoxH != null) {
                        val mw = src.mediaBoxW.coerceAtLeast(1f)
                        val mh = src.mediaBoxH.coerceAtLeast(1f)
                        val scale = minOf(mw / max(1, info.width), mh / max(1, info.height))
                        val dw = info.width * scale
                        val dh = info.height * scale
                        PageLayout(mw, mh, dw, dh, (mw - dw) * 0.5f, (mh - dh) * 0.5f)
                    } else {
                        computePageLayout(info.width, info.height, src.normalizeA4)
                    }
                    pageW = layout.pageW
                    pageH = layout.pageH
                    drawW = layout.drawW
                    drawH = layout.drawH
                    offX = layout.offsetX
                    offY = layout.offsetY
                    imgW = info.width
                    imgH = info.height
                    colorSpace = if (info.components == 1) "/DeviceGray" else "/DeviceRGB"
                    dataLen = src.file.length()
                }
            }

            val pwStr = formatPt(pageW)
            val phStr = formatPt(pageH)
            val sxStr = formatPt(drawW)
            val syStr = formatPt(drawH)
            val txStr = formatPt(offX)
            val tyStr = formatPt(offY)

            val contentBytes = "q\n$sxStr 0 0 $syStr $txStr $tyStr cm\n/Im0 Do\nQ\n"
                .toByteArray(StandardCharsets.US_ASCII)

            offsets[pageObjId] = cout.bytesWritten
            writeAscii(
                "$pageObjId 0 obj\n" +
                    "<< /Type /Page /Parent 2 0 R " +
                    "/MediaBox [0 0 $pwStr $phStr] " +
                    "/Resources << /XObject << /Im0 $imgObjId 0 R >> >> " +
                    "/Contents $cntObjId 0 R >>\nendobj\n"
            )

            offsets[imgObjId] = cout.bytesWritten
            writeAscii(
                "$imgObjId 0 obj\n" +
                    "<< /Type /XObject /Subtype /Image " +
                    "/Width $imgW /Height $imgH " +
                    "/ColorSpace $colorSpace /BitsPerComponent 8 " +
                    "/Filter /DCTDecode /Length $dataLen >>\nstream\n"
            )

            when (src) {
                is MergePageSource.EmbeddedPdfStream -> {
                    val ref = src.ref
                    RandomAccessFile(ref.sourceFile, "r").use { raf ->
                        raf.seek(ref.streamDataOffset)
                        var remaining = ref.streamDataLength
                        while (remaining > 0L) {
                            val toRead = minOf(remaining, rawBuf.size.toLong()).toInt()
                            val n = raf.read(rawBuf, 0, toRead)
                            if (n <= 0) throw IllegalStateException("Dữ liệu PDF nguồn bị cắt ngắn: ${ref.sourceFile.name}")
                            cout.write(rawBuf, 0, n)
                            remaining -= n.toLong()
                        }
                    }
                }

                is MergePageSource.JpegFilePage -> {
                    FileInputStream(src.file).use { fis ->
                        while (true) {
                            val read = fis.read(rawBuf)
                            if (read <= 0) break
                            cout.write(rawBuf, 0, read)
                        }
                    }
                }
            }

            writeAscii("\nendstream\nendobj\n")

            offsets[cntObjId] = cout.bytesWritten
            writeAscii("$cntObjId 0 obj\n<< /Length ${contentBytes.size} >>\nstream\n")
            cout.write(contentBytes)
            writeAscii("endstream\nendobj\n")

            onProgress?.invoke(i + 1, pageCount)
        }

        val xrefOffset = cout.bytesWritten
        writeAscii("xref\n0 ${totalObjects + 1}\n")
        writeAscii("0000000000 65535 f \n")
        for (objId in 1..totalObjects) {
            writeAscii(String.format(Locale.US, "%010d 00000 n \n", offsets[objId]))
        }

        writeAscii(
            "trailer\n<< /Size ${totalObjects + 1} /Root 1 0 R >>\n" +
                "startxref\n$xrefOffset\n%%EOF\n"
        )
        cout.flush()
        return cout.bytesWritten
    }

    private fun isSofMarker(marker: Int): Boolean =
        marker in 0xC0..0xC3 || marker in 0xC5..0xC7 || marker in 0xC9..0xCB || marker in 0xCD..0xCF

    fun writeJpegFiles(
        jpegFiles: List<File>,
        outputFile: File,
        normalizeA4: Boolean = true
    ): Long {
        require(jpegFiles.isNotEmpty()) { "Cần ít nhất 1 tệp JPEG để xuất PDF." }
        outputFile.parentFile?.mkdirs()

        val sources = jpegFiles.map { MergePageSource.JpegFilePage(it, normalizeA4 = normalizeA4) }
        FileOutputStream(outputFile).use { fos ->
            val written = writeMergedPages(sources, fos)
            fos.fd.sync()
            return written
        }
    }

    fun writeSingleJpegFile(
        jpegFile: File,
        outputFile: File,
        normalizeA4: Boolean = true
    ): Long = writeJpegFiles(listOf(jpegFile), outputFile, normalizeA4)

    fun writeSingleJpegBytes(
        jpegBytes: ByteArray,
        outputStream: OutputStream,
        normalizeA4: Boolean = true
    ): Long {
        val info = parseJpegHeader(jpegBytes)
            ?: throw IllegalArgumentException("Dữ liệu JPEG không hợp lệ.")
        val layout = computePageLayout(info.width, info.height, normalizeA4)
        val pwStr = formatPt(layout.pageW)
        val phStr = formatPt(layout.pageH)
        val sxStr = formatPt(layout.drawW)
        val syStr = formatPt(layout.drawH)
        val txStr = formatPt(layout.offsetX)
        val tyStr = formatPt(layout.offsetY)

        val contentBytes = "q\n$sxStr 0 0 $syStr $txStr $tyStr cm\n/Im0 Do\nQ\n"
            .toByteArray(StandardCharsets.US_ASCII)
        val colorSpace = if (info.components == 1) "/DeviceGray" else "/DeviceRGB"

        val cout = CountingOutputStream(BufferedOutputStream(outputStream, STREAM_BUFFER_BYTES))
        val offsets = LongArray(6)

        fun writeAscii(s: String) {
            cout.write(s.toByteArray(StandardCharsets.US_ASCII))
        }

        writeAscii("%PDF-1.4\n")
        cout.write(byteArrayOf('%'.code.toByte(), 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), '\n'.code.toByte()))

        offsets[1] = cout.bytesWritten
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        offsets[2] = cout.bytesWritten
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")

        offsets[3] = cout.bytesWritten
        writeAscii(
            "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $pwStr $phStr] " +
                "/Resources << /XObject << /Im0 4 0 R >> >> /Contents 5 0 R >>\nendobj\n"
        )

        offsets[4] = cout.bytesWritten
        writeAscii(
            "4 0 obj\n<< /Type /XObject /Subtype /Image /Width ${info.width} /Height ${info.height} " +
                "/ColorSpace $colorSpace /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpegBytes.size} >>\nstream\n"
        )
        cout.write(jpegBytes)
        writeAscii("\nendstream\nendobj\n")

        offsets[5] = cout.bytesWritten
        writeAscii("5 0 obj\n<< /Length ${contentBytes.size} >>\nstream\n")
        cout.write(contentBytes)
        writeAscii("endstream\nendobj\n")

        val xrefOffset = cout.bytesWritten
        writeAscii("xref\n0 6\n")
        writeAscii("0000000000 65535 f \n")
        for (i in 1..5) {
            writeAscii(String.format(Locale.US, "%010d 00000 n \n", offsets[i]))
        }
        writeAscii("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
        cout.flush()
        return cout.bytesWritten
    }

    data class PageLayout(
        val pageW: Float,
        val pageH: Float,
        val drawW: Float,
        val drawH: Float,
        val offsetX: Float,
        val offsetY: Float
    )

    internal fun computePageLayout(imgW: Int, imgH: Int, normalizeA4: Boolean): PageLayout {
        val w = max(1, imgW).toFloat()
        val h = max(1, imgH).toFloat()
        return if (normalizeA4) {
            val isLandscape = w > h
            val pageW = if (isLandscape) A4_LONG_PT else A4_SHORT_PT
            val pageH = if (isLandscape) A4_SHORT_PT else A4_LONG_PT
            val scale = minOf(pageW / w, pageH / h)
            val drawW = w * scale
            val drawH = h * scale
            val offsetX = (pageW - drawW) * 0.5f
            val offsetY = (pageH - drawH) * 0.5f
            PageLayout(pageW, pageH, drawW, drawH, offsetX, offsetY)
        } else {
            val scale = A4_LONG_PT / max(w, h)
            val pageW = max(1f, w * scale)
            val pageH = max(1f, h * scale)
            PageLayout(pageW, pageH, pageW, pageH, 0f, 0f)
        }
    }

    private fun formatPt(value: Float): String = String.format(Locale.US, "%.2f", value)

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len.toLong()
        }

        override fun flush() {
            delegate.flush()
        }

        override fun close() {
            delegate.close()
        }
    }
}
