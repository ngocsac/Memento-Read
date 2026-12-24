package com.example.data.model

/**
 * Nguồn gốc cuốn sách trong tủ sách cá nhân.
 * Giữ EBOOK để tương thích ngược dữ liệu SQLite cũ (không hiển thị lựa chọn nhập sách điện tử mới).
 */
enum class BookSource {
    PAPER,
    EBOOK,
    SCAN,
    OTHER
}

/**
 * Trạng thái đọc của một cuốn sách.
 */
enum class ReadingStatus {
    UNREAD,
    READING,
    COMPLETED
}

/**
 * Giữ lại để tương thích lược đồ SQLite v1 hiện hữu trên thiết bị người dùng.
 * Tính năng OCR đã được gỡ bỏ hoàn toàn.
 */
enum class OcrStatus {
    NONE,
    PENDING,
    DONE,
    FAILED
}

/**
 * Giữ EBOOK_TEXT để tương thích dữ liệu cũ; mọi sách mới mặc định là SCAN_IMAGE (PDF).
 */
enum class ReadingMode {
    EBOOK_TEXT,
    SCAN_IMAGE
}

/**
 * 6 bộ lọc tài liệu tối ưu cho quét sách giấy & nén JPEG trực tiếp vào PDF 1.4.
 */
enum class ScanEnhanceMode {
    ORIGINAL,
    AUTO_CLEAN,
    ENHANCED,
    SHARP_DOC,
    GRAYSCALE,
    BLACK_WHITE
}
