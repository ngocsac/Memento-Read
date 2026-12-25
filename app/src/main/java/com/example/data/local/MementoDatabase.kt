package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.BookDao
import com.example.data.local.dao.BookPageDao
import com.example.data.local.dao.PageHighlightDao
import com.example.data.local.dao.ReadingProgressDao
import com.example.data.local.entity.BookEntity
import com.example.data.local.entity.BookPageEntity
import com.example.data.local.entity.PageHighlightEntity
import com.example.data.local.entity.ReadingProgressEntity

/**
 * Cơ sở dữ liệu cục bộ SQLite duy nhất của MEMENTO READ.
 *
 * Nguyên tắc bảo toàn dữ liệu tuyệt đối:
 * - KHÔNG dùng fallbackToDestructiveMigration().
 * - Mọi thay đổi lược đồ đều có Migration rõ ràng (MIGRATION_1_2).
 * - Giữ nguyên toàn bộ cột cũ của book_pages (kể cả ocr_text/ocr_status để không mất dữ liệu bản cũ).
 */
@Database(
    entities = [
        BookEntity::class,
        BookPageEntity::class,
        ReadingProgressEntity::class,
        PageHighlightEntity::class
    ],
    version = MementoDatabase.CURRENT_VERSION,
    exportSchema = false
)
@TypeConverters(MementoConverters::class)
abstract class MementoDatabase : RoomDatabase() {

    abstract fun bookDao(): BookDao
    abstract fun bookPageDao(): BookPageDao
    abstract fun readingProgressDao(): ReadingProgressDao
    abstract fun pageHighlightDao(): PageHighlightDao

    companion object {
        const val DATABASE_NAME = "memento_read.db"
        const val CURRENT_VERSION = 3

        /**
         * Nâng cấp an toàn từ lược đồ v1 lên v2:
         * bổ sung created_at và processing_info vào book_pages với giá trị mặc định,
         * giữ nguyên 100% sách, tiến độ đọc và đường dẫn PDF cũ.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE book_pages ADD COLUMN created_at INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE book_pages ADD COLUMN processing_info TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        /**
         * Nâng cấp an toàn từ lược đồ v2 lên v3:
         * bổ sung bảng page_highlights để lưu vĩnh viễn các đoạn tô sáng yêu thích trên trang PDF.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `page_highlights` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `book_id` INTEGER NOT NULL,
                        `page_id` INTEGER NOT NULL,
                        `color_hex` TEXT NOT NULL,
                        `points_json` TEXT NOT NULL,
                        `stroke_width_ratio` REAL NOT NULL DEFAULT 0.032,
                        `created_at` INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY(`book_id`) REFERENCES `books`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`page_id`) REFERENCES `book_pages`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_page_highlights_book_id` ON `page_highlights` (`book_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_page_highlights_page_id` ON `page_highlights` (`page_id`)")
            }
        }

        @Volatile
        private var instance: MementoDatabase? = null

        fun getInstance(context: Context): MementoDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MementoDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { db -> instance = db }
            }
        }

        /**
         * Đóng và xóa tham chiếu singleton khi phục hồi dữ liệu từ tệp backup.
         */
        fun closeAndReset() {
            synchronized(this) {
                runCatching { instance?.close() }
                instance = null
            }
        }
    }
}
