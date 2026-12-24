package com.example.data.pdf

import java.util.Locale

/**
 * Tiện ích định dạng kích thước tệp PDF.
 * Việc tạo PDF 1.4 streaming (nhúng trực tiếp JPEG /DCTDecode) nằm trong [com.example.core.pdf.FastPdfWriter].
 */
object CompactPdfWriter {

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 KB"
        val kb = bytes / 1024.0
        return if (kb < 1024.0) {
            String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
        } else {
            String.format(Locale.US, "%.1f MB", kb / 1024.0)
        }
    }
}
