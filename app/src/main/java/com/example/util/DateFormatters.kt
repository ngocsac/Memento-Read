package com.example.util

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object DateFormatters {
    private val vietnameseLocale: Locale = Locale.forLanguageTag("vi-VN")

    fun formatShortDate(timestampMillis: Long): String {
        val formatter = SimpleDateFormat("dd/MM/yyyy", vietnameseLocale)
        return formatter.format(Date(timestampMillis))
    }

    fun formatDateTime(timestampMillis: Long): String {
        val formatter = SimpleDateFormat("HH:mm, dd/MM/yyyy", vietnameseLocale)
        return formatter.format(Date(timestampMillis))
    }

    fun formatBackupDate(timestampMillis: Long = System.currentTimeMillis()): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        return formatter.format(Date(timestampMillis))
    }

    fun currentYear(nowMillis: Long = System.currentTimeMillis()): Int {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = nowMillis
        return calendar.get(Calendar.YEAR)
    }

    fun isInYear(timestampMillis: Long, year: Int): Boolean {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = timestampMillis
        return calendar.get(Calendar.YEAR) == year
    }
}
