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
import com.example.data.local.dao.ReadingProgressDao
import com.example.data.local.entity.BookEntity
import com.example.data.local.entity.BookPageEntity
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
        ReadingProgressEntity::class
    ],
    version = MementoDatabase.CURRENT_VERSION,
    exportSchema = false
)
@TypeConverters(MementoConverters::class)
abstract class MementoDatabase : RoomDatabase() {

    abstract fun bookDao(): BookDao
    abstract fun bookPageDao(): BookPageDao
    abstract fun readingProgressDao(): ReadingProgressDao

    companion object {
        const val DATABASE_NAME = "memento_read.db"
        const val CURRENT_VERSION = 2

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

        @Volatile
        private var instance: MementoDatabase? = null

        fun getInstance(context: Context): MementoDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MementoDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(MIGRATION_1_2)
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
