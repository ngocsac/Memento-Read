package com.example.data.model

/**
 * Thống kê tổng hợp được tính trực tiếp từ dữ liệu thực trong SQLite.
 */
data class ReadingStats(
    val totalBooks: Int = 0,
    val totalDigitizedPages: Int = 0,
    val unreadCount: Int = 0,
    val readingCount: Int = 0,
    val completedCount: Int = 0,
    val completedThisYear: Int = 0,
    val currentYear: Int = 2026,
    val yearlyGoalBooks: Int = YEARLY_GOAL_BOOKS,
    val dailyGoalMinutes: Int = DAILY_GOAL_MINUTES
) {
    val yearlyProgressRatio: Float
        get() = if (yearlyGoalBooks <= 0) 0f
        else (completedThisYear.toFloat() / yearlyGoalBooks.toFloat()).coerceIn(0f, 1f)

    val remainingBooksThisYear: Int
        get() = (yearlyGoalBooks - completedThisYear).coerceAtLeast(0)

    companion object {
        const val YEARLY_GOAL_BOOKS = 5
        const val DAILY_GOAL_MINUTES = 10
    }
}
