package com.example.ui.common

import androidx.annotation.StringRes
import com.example.R
import com.example.data.model.BookSource
import com.example.data.model.ReadingStatus
import com.example.data.model.ScanEnhanceMode

@StringRes
fun BookSource.labelRes(): Int = when (this) {
    BookSource.PAPER -> R.string.source_paper
    BookSource.EBOOK -> R.string.source_legacy_ebook
    BookSource.SCAN -> R.string.source_scan
    BookSource.OTHER -> R.string.source_other
}

@StringRes
fun ReadingStatus.labelRes(): Int = when (this) {
    ReadingStatus.UNREAD -> R.string.status_unread
    ReadingStatus.READING -> R.string.status_reading
    ReadingStatus.COMPLETED -> R.string.status_completed
}

@StringRes
fun ScanEnhanceMode.labelRes(): Int = when (this) {
    ScanEnhanceMode.ORIGINAL -> R.string.scanner_mode_original
    ScanEnhanceMode.AUTO_CLEAN -> R.string.scanner_mode_auto_clean
    ScanEnhanceMode.ENHANCED -> R.string.scanner_mode_enhanced
    ScanEnhanceMode.SHARP_DOC -> R.string.scanner_mode_sharp_doc
    ScanEnhanceMode.GRAYSCALE -> R.string.scanner_mode_grayscale
    ScanEnhanceMode.BLACK_WHITE -> R.string.scanner_mode_black_white
}
