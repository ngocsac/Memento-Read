package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.pdf.FastPdfWriter
import com.example.core.scan.DetectionResult
import com.example.core.scan.DetectionStrategy
import com.example.core.scan.DocumentDetector
import com.example.core.scan.LiveQuadStabilizer
import com.example.core.scan.PointF2D
import com.example.core.scan.Quad
import com.example.core.scan.ScanFilter
import com.example.core.scan.YuvFrame
import com.example.data.backup.LocalBackupManager
import com.example.data.local.MementoConverters
import com.example.data.local.MementoDatabase
import com.example.data.local.entity.BookPageEntity
import com.example.data.local.entity.DraftHighlightStroke
import com.example.data.local.entity.HighlightColor
import com.example.data.model.BookSource
import com.example.data.model.OcrStatus
import com.example.data.model.ReadingMode
import com.example.data.model.ReadingStatus
import com.example.data.model.ScanEnhanceMode
import com.example.data.pdf.DocumentScanEngine
import com.example.data.pdf.PdfExporter
import com.example.data.repository.OfflineBookRepository
import com.example.data.repository.effectiveFilePath
import com.example.data.repository.isPdfPage
import com.example.data.storage.LocalPageImageStorage
import com.example.data.storage.ScannerConfig
import com.example.data.storage.SharedPreferencesScannerPreferences
import com.example.ui.viewmodel.MementoViewModel
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MementoReadRobolectricTest {

    private lateinit var context: Context
    private lateinit var database: MementoDatabase
    private lateinit var repository: OfflineBookRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        registerFakeFreeSpace(context.filesDir)
        registerFakeFreeSpace(context.cacheDir)
        database = Room.inMemoryDatabaseBuilder(context, MementoDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = OfflineBookRepository(database)
    }

    private fun registerFakeFreeSpace(dir: File) {
        dir.mkdirs()
        // 512 MB giả lập trong Robolectric (ShadowStatFs mặc định trả về 0 byte)
        val blockSize = 4096
        val totalBlocks = 256 * 1024 // 1 GB
        val availBlocks = 128 * 1024 // 512 MB
        ShadowStatFs.registerStats(dir.absolutePath, totalBlocks, availBlocks, availBlocks)
    }

    @After
    fun teardown() {
        ShadowStatFs.reset()
        database.close()
        MementoDatabase.closeAndReset()
    }

    private fun writeValidTestJpeg(file: File, width: Int = 200, height: Int = 280) {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(Color.WHITE)
        FileOutputStream(file).use { fos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, fos)
        }
        bmp.recycle()
    }

    @Test
    fun `app name matches Memento Read`() {
        assertEquals("Memento Read", context.getString(R.string.app_name))
    }

    @Test
    fun `legacy OCR_TEXT and EBOOK_TEXT reading modes map safely to SCAN_IMAGE`() {
        val converter = MementoConverters()
        assertEquals(ReadingMode.SCAN_IMAGE, converter.toReadingMode("OCR_TEXT"))
        assertEquals(ReadingMode.SCAN_IMAGE, converter.toReadingMode("EBOOK_TEXT"))
        assertEquals(ReadingMode.SCAN_IMAGE, converter.toReadingMode("SCAN_IMAGE"))
    }

    @Test
    fun `room migration 1 to 2 preserves legacy rows and adds new columns`() {
        val dbName = "migration_test_v1_v2.db"
        context.deleteDatabase(dbName)

        // Create legacy v1 schema directly via SQLiteOpenHelper
        val v1Helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE books (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                title TEXT NOT NULL,
                                author TEXT NOT NULL,
                                description TEXT NOT NULL,
                                cover_path TEXT,
                                source TEXT NOT NULL,
                                reading_status TEXT NOT NULL,
                                total_pages INTEGER NOT NULL,
                                added_at INTEGER NOT NULL,
                                updated_at INTEGER NOT NULL,
                                completed_at INTEGER
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE INDEX index_books_reading_status ON books(reading_status)")
                        db.execSQL("CREATE INDEX index_books_added_at ON books(added_at)")
                        db.execSQL("CREATE INDEX index_books_updated_at ON books(updated_at)")
                        db.execSQL(
                            """
                            CREATE TABLE book_pages (
                                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                book_id INTEGER NOT NULL,
                                page_number INTEGER NOT NULL,
                                original_scan_path TEXT,
                                processed_image_path TEXT,
                                ocr_text TEXT NOT NULL,
                                ocr_status TEXT NOT NULL,
                                FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL("CREATE INDEX index_book_pages_book_id ON book_pages(book_id)")
                        db.execSQL("CREATE UNIQUE INDEX index_book_pages_book_id_page_number ON book_pages(book_id, page_number)")
                        db.execSQL(
                            """
                            CREATE TABLE reading_progress (
                                book_id INTEGER PRIMARY KEY NOT NULL,
                                current_page INTEGER NOT NULL,
                                reading_mode TEXT NOT NULL,
                                scroll_position REAL NOT NULL,
                                updated_at INTEGER NOT NULL,
                                FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
                            )
                            """.trimIndent()
                        )
                        db.execSQL("INSERT INTO books VALUES (1, 'Sách cũ v1', 'Tác giả cũ', '', '/old/cover.jpg', 'EBOOK', 'READING', 120, 1000, 2000, NULL)")
                        db.execSQL("INSERT INTO book_pages VALUES (10, 1, 1, '/old/orig.jpg', '/old/page1.pdf', 'old ocr', 'DONE')")
                        db.execSQL("INSERT INTO reading_progress VALUES (1, 12, 'OCR_TEXT', 0.5, 2000)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        v1Helper.writableDatabase.close()

        val migrated = Room.databaseBuilder(context, MementoDatabase::class.java, dbName)
            .addMigrations(MementoDatabase.MIGRATION_1_2, MementoDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        try {
            val bookCursor = migrated.openHelper.readableDatabase.query(
                "SELECT title, cover_path, source FROM books WHERE id = 1"
            )
            assertTrue(bookCursor.moveToFirst())
            assertEquals("Sách cũ v1", bookCursor.getString(0))
            assertEquals("/old/cover.jpg", bookCursor.getString(1))
            assertEquals("EBOOK", bookCursor.getString(2))
            bookCursor.close()

            val cursor = migrated.openHelper.readableDatabase.query(
                "SELECT page_number, original_scan_path, processed_image_path, ocr_text, created_at, processing_info FROM book_pages WHERE id = 10"
            )
            assertTrue(cursor.moveToFirst())
            assertEquals(1, cursor.getInt(0))
            assertEquals("/old/orig.jpg", cursor.getString(1))
            assertEquals("/old/page1.pdf", cursor.getString(2))
            assertEquals("old ocr", cursor.getString(3))
            assertEquals(0L, cursor.getLong(4))
            assertEquals("", cursor.getString(5))
            cursor.close()

            val converter = MementoConverters()
            val progCursor = migrated.openHelper.readableDatabase.query("SELECT reading_mode, scroll_position FROM reading_progress WHERE book_id = 1")
            assertTrue(progCursor.moveToFirst())
            assertEquals(ReadingMode.SCAN_IMAGE, converter.toReadingMode(progCursor.getString(0)))
            assertEquals(0.5f, progCursor.getFloat(1), 0.001f)
            progCursor.close()

            // Verify MIGRATION_2_3 created page_highlights cleanly
            val hlCursor = migrated.openHelper.readableDatabase.query("SELECT COUNT(*) FROM page_highlights")
            assertTrue(hlCursor.moveToFirst())
            assertEquals(0, hlCursor.getInt(0))
            hlCursor.close()
        } finally {
            migrated.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `saved pdf highlights persist permanently across queries and cascade on page delete`() = runTest {
        val bookId = repository.addBook(
            title = "Sách Tô Sáng",
            author = "Độc Giả",
            description = "",
            source = BookSource.PAPER,
            readingStatus = ReadingStatus.READING,
            totalPages = 2,
            initialPage = 1
        )
        val p1 = repository.addPdfPage(bookId, "/local/book_pdfs/hl_p1.pdf")
        val p2 = repository.addPdfPage(bookId, "/local/book_pdfs/hl_p2.pdf")

        val drafts = listOf(
            DraftHighlightStroke(HighlightColor.YELLOW, listOf(0.1f to 0.2f, 0.8f to 0.2f)),
            DraftHighlightStroke(HighlightColor.PINK, listOf(0.15f to 0.5f, 0.75f to 0.51f))
        )
        assertEquals(2, repository.savePageHighlights(bookId, p1, drafts))
        assertEquals(1, repository.savePageHighlights(bookId, p2, listOf(DraftHighlightStroke(HighlightColor.BLUE, listOf(0.2f to 0.3f, 0.6f to 0.3f)))))

        val allHighlights = repository.observeHighlightsForBook(bookId).first()
        assertEquals(3, allHighlights.size)
        assertEquals(HighlightColor.YELLOW.hex, allHighlights[0].colorHex)
        assertEquals(HighlightColor.PINK.hex, allHighlights[1].colorHex)
        assertEquals(HighlightColor.BLUE.hex, allHighlights[2].colorHex)

        // Cascade when page p1 is deleted
        repository.deletePageAndRenumber(bookId, p1)
        val afterDeleteP1 = repository.observeHighlightsForBook(bookId).first()
        assertEquals(1, afterDeleteP1.size)
        assertEquals(p2, afterDeleteP1.first().pageId)
    }

    @Test
    fun `add update mode page and delete cascade work with Room`() = runTest {
        val bookId = repository.addBook(
            title = "Tuổi trẻ đáng giá bao nhiêu",
            author = "Rosie Nguyễn",
            description = "Ghi chú đọc thử",
            source = BookSource.PAPER,
            readingStatus = ReadingStatus.UNREAD,
            totalPages = 285,
            initialPage = 1
        )

        val inserted = repository.observeBookById(bookId).first()
        assertNotNull(inserted)
        assertEquals("Tuổi trẻ đáng giá bao nhiêu", inserted?.book?.title)
        assertEquals(ReadingMode.SCAN_IMAGE, inserted?.progress?.readingMode)

        database.bookPageDao().upsertPage(
            BookPageEntity(
                bookId = bookId,
                pageNumber = 1,
                originalScanPath = null,
                processedImagePath = "/local/book_pdfs/1/page_1.pdf",
                ocrStatus = OcrStatus.NONE
            )
        )
        assertEquals(1, repository.observePageCount(bookId).first())

        repository.updateCurrentPage(bookId, 42)
        val afterProgress = repository.observeBookById(bookId).first()
        assertEquals(ReadingStatus.READING, afterProgress?.book?.readingStatus)
        assertEquals(42, afterProgress?.progress?.currentPage)

        repository.updateBook(
            bookId = bookId,
            title = "Tuổi trẻ đáng giá bao nhiêu (Tái bản)",
            author = "Rosie Nguyễn",
            description = "Bản in mới",
            source = BookSource.SCAN,
            readingStatus = ReadingStatus.COMPLETED,
            totalPages = 300,
            currentPage = 300
        )
        val updated = repository.observeBookById(bookId).first()
        assertEquals(ReadingStatus.COMPLETED, updated?.book?.readingStatus)
        assertNotNull(updated?.book?.completedAt)

        repository.deleteBook(bookId)
        assertNull(repository.observeBookById(bookId).first())
        assertNull(database.readingProgressDao().getProgress(bookId))
        assertEquals(0, repository.observePageCount(bookId).first())
    }

    @Test
    fun `pdf page add reorder replace bulk delete and renumber work cleanly`() = runTest {
        val bookId = repository.addBook(
            title = "Sách giấy scan PDF",
            author = "Tác giả X",
            description = "",
            source = BookSource.PAPER,
            readingStatus = ReadingStatus.READING,
            totalPages = 10,
            initialPage = 3
        )

        val p1 = repository.addPdfPage(bookId, "/local/book_pdfs/p1.pdf", processingInfo = "filter=SHARP_DOC")
        val p2 = repository.addPdfPage(bookId, "/local/book_pdfs/p2.pdf")
        val p3 = repository.addPdfPage(bookId, "/local/book_pdfs/p3.pdf")
        val p4 = repository.addPdfPage(bookId, "/local/book_pdfs/p4.pdf")
        assertEquals(4, repository.observeAllPageCounts().first()[bookId])

        // Replace p2
        val replacedOldPaths = repository.replacePdfPage(bookId, p2, "/local/book_pdfs/p2_new.pdf", "filter=GRAYSCALE")
        assertEquals(listOf("/local/book_pdfs/p2.pdf"), replacedOldPaths)
        val afterReplace = repository.observePages(bookId).first()
        assertEquals("/local/book_pdfs/p2_new.pdf", afterReplace.first { it.id == p2 }.processedImagePath)
        assertEquals("filter=GRAYSCALE", afterReplace.first { it.id == p2 }.processingInfo)
        assertEquals(2, afterReplace.first { it.id == p2 }.pageNumber)

        // Move p3 up
        assertTrue(repository.movePage(bookId, p3, -1))
        val afterMove = repository.observePages(bookId).first()
        assertEquals(listOf(p1, p3, p2, p4), afterMove.map { it.id })
        assertEquals(listOf(1, 2, 3, 4), afterMove.map { it.pageNumber })
        assertTrue(afterMove[0].isPdfPage())
        assertNull(afterMove[0].originalScanPath)
        assertEquals("/local/book_pdfs/p1.pdf", afterMove[0].effectiveFilePath())

        // Bulk delete p3 and p4
        val deletedPaths = repository.deletePagesAndRenumber(bookId, listOf(p3, p4))
        assertEquals(setOf("/local/book_pdfs/p3.pdf", "/local/book_pdfs/p4.pdf"), deletedPaths.toSet())
        val afterDelete = repository.observePages(bookId).first()
        assertEquals(2, afterDelete.size)
        assertEquals(listOf(1, 2), afterDelete.map { it.pageNumber })
        assertEquals(2, repository.observeBookById(bookId).first()?.progress?.currentPage)
    }

    @Test
    fun `exportProcJpegToPdf keeps draft jpg alive until caller verifies pdf and db insert`() = runTest {
        val storage = LocalPageImageStorage(context)
        val draftDir = File(context.cacheDir, "safe_delete_test").apply { mkdirs() }
        val procJpg = File(draftDir, "draft_proc.jpg")
        try {
            writeValidTestJpeg(procJpg)
            val saved = storage.exportProcJpegToPdf(bookId = 99L, procFile = procJpg, normalizeA4 = true)
            val pdfFile = File(saved.pdfPath)
            assertTrue("Saved PDF must exist", pdfFile.exists())
            assertTrue("Saved PDF must pass integrity check", storage.verifyPdfIntegrity(pdfFile))
            assertTrue("Draft JPG must NOT be deleted inside exportProcJpegToPdf", procJpg.exists())
        } finally {
            storage.deleteBookDirectory(99L)
            draftDir.deleteRecursively()
        }
    }

    @Test
    fun `pdf exporter merges 10 pages and exports page range 3 to 7`() = runTest {
        val tmpDir = File(context.cacheDir, "export_test_10").apply { mkdirs() }
        registerFakeFreeSpace(tmpDir)
        try {
            val entities = ArrayList<BookPageEntity>()
            for (i in 1..10) {
                val jpg = File(tmpDir, "p$i.jpg")
                val isLandscape = (i % 3 == 0)
                writeValidTestJpeg(jpg, width = if (isLandscape) 280 else 200, height = if (isLandscape) 200 else 280)
                val pdf = File(tmpDir, "p$i.pdf")
                FastPdfWriter.writeSingleJpegFile(jpg, pdf, normalizeA4 = true)
                entities.add(
                    BookPageEntity(
                        id = i.toLong(),
                        bookId = 1L,
                        pageNumber = i,
                        originalScanPath = null,
                        processedImagePath = pdf.absolutePath
                    )
                )
            }

            val fullOut = File(tmpDir, "full.pdf")
            val fullSummary = PdfExporter.exportPagesToFile(entities, fullOut, displayFileName = "Full.pdf")
            assertEquals(10, fullSummary.pageCount)
            assertTrue(FastPdfWriter.hasValidPdfStructure(fullOut))
            assertTrue(String(fullOut.readBytes(), StandardCharsets.ISO_8859_1).contains("/Count 10"))

            val rangeOut = File(tmpDir, "range_3_7.pdf")
            val rangeEntities = entities.filter { it.pageNumber in 3..7 }
            val rangeSummary = PdfExporter.exportPagesToFile(rangeEntities, rangeOut, displayFileName = "Range.pdf")
            assertEquals(5, rangeSummary.pageCount)
            assertTrue(FastPdfWriter.hasValidPdfStructure(rangeOut))
            assertTrue(String(rangeOut.readBytes(), StandardCharsets.ISO_8859_1).contains("/Count 5"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `backup and restore round trip works unencrypted encrypted rejects wrong password and corrupted zip`() = runTest {
        val prefs = SharedPreferencesScannerPreferences(context)
        prefs.save(ScannerConfig(isAutoCapture = true, normalizeA4 = false, enhanceMode = ScanEnhanceMode.GRAYSCALE, autoFlattenShadowRemoval = true))

        val storage = LocalPageImageStorage(context)
        val liveDb = MementoDatabase.getInstance(context)
        val liveRepo = OfflineBookRepository(liveDb)
        val backupMgr = LocalBackupManager(context, prefs)
        val tmpDir = File(context.cacheDir, "backup_test_dir").apply { mkdirs() }

        var bookId = 0L
        try {
            // Seed 1 book + 2 real PDF pages
            bookId = liveRepo.addBook("Sách Sao Lưu", "Tác giả Việt", "Ghi chú", BookSource.PAPER, ReadingStatus.READING, 2, 1)
            val tmpJpg = File(tmpDir, "seed.jpg")
            writeValidTestJpeg(tmpJpg)
            val p1 = storage.exportProcJpegToPdf(bookId, tmpJpg, normalizeA4 = true)
            val p2 = storage.exportProcJpegToPdf(bookId, tmpJpg, normalizeA4 = true)
            liveRepo.addPdfPage(bookId, p1.pdfPath, "filter=SHARP_DOC")
            liveRepo.addPdfPage(bookId, p2.pdfPath, "filter=GRAYSCALE")

            // 1. Unencrypted backup
            val plainZip = File(tmpDir, "plain.zip")
            val plainSummary = backupMgr.createBackupToFile(plainZip, "plain.zip", password = null)
            assertEquals(1, plainSummary.bookCount)
            assertEquals(2, plainSummary.pageCount)
            assertFalse(plainSummary.encrypted)

            // 2. Encrypted backup (AES-256-GCM)
            val encZip = File(tmpDir, "enc.zip")
            val encSummary = backupMgr.createBackupToFile(encZip, "enc.zip", password = "secret123".toCharArray())
            assertTrue(encSummary.encrypted)

            // 3. Wrong password must fail & keep live data untouched
            val inspectEnc = backupMgr.inspectBackupFile(encZip)
            assertTrue(inspectEnc.manifest.encrypted)
            var wrongPwdFailed = false
            try {
                backupMgr.restoreFromInspect(inspectEnc, password = "wrong_password".toCharArray())
            } catch (_: IllegalArgumentException) {
                wrongPwdFailed = true
            }
            assertTrue("Wrong password must be rejected", wrongPwdFailed)
            assertEquals(1, OfflineBookRepository(MementoDatabase.getInstance(context)).observeAllBooks().first().size)

            // 4. Corrupted ZIP must fail inspection
            val corruptZip = File(tmpDir, "corrupt.zip")
            ZipOutputStream(FileOutputStream(corruptZip)).use { zos ->
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write("{broken json".toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
            var corruptFailed = false
            try {
                backupMgr.inspectBackupFile(corruptZip)
            } catch (_: Throwable) {
                corruptFailed = true
            }
            assertTrue("Corrupted backup ZIP must be rejected", corruptFailed)

            // 5. Mutate live data, then restore from encrypted backup with correct password
            OfflineBookRepository(MementoDatabase.getInstance(context)).deleteBook(bookId)
            storage.deleteBookDirectory(bookId)
            assertEquals(0, OfflineBookRepository(MementoDatabase.getInstance(context)).observeAllBooks().first().size)

            val restoredSummary = backupMgr.restoreFromInspect(inspectEnc, password = "secret123".toCharArray())
            backupMgr.discardInspectStaging(inspectEnc)
            assertEquals(1, restoredSummary.bookCount)
            assertEquals(2, restoredSummary.pageCount)

            val restoredRepo = OfflineBookRepository(MementoDatabase.getInstance(context))
            val restoredBooks = restoredRepo.observeAllBooks().first()
            assertEquals(1, restoredBooks.size)
            assertEquals("Sách Sao Lưu", restoredBooks[0].book.title)
            val restoredPages = restoredRepo.getPagesForBook(restoredBooks[0].book.id)
            assertEquals(2, restoredPages.size)
            assertTrue(restoredPages.all { File(it.effectiveFilePath()!!).exists() })
            assertEquals(ScanEnhanceMode.GRAYSCALE, prefs.load().enhanceMode)
        } finally {
            if (bookId > 0L) {
                runCatching { OfflineBookRepository(MementoDatabase.getInstance(context)).deleteBook(bookId) }
                storage.deleteBookDirectory(bookId)
            }
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `book cover update returns old path and backup restore preserves custom cover file`() = runTest {
        val prefs = SharedPreferencesScannerPreferences(context)
        val storage = LocalPageImageStorage(context)
        val liveDb = MementoDatabase.getInstance(context)
        val liveRepo = OfflineBookRepository(liveDb)
        val backupMgr = LocalBackupManager(context, prefs)
        val coversDir = File(context.filesDir, LocalPageImageStorage.COVERS_DIR_NAME).apply { mkdirs() }
        val tmpDir = File(context.cacheDir, "cover_backup_test").apply { mkdirs() }

        var bookId = 0L
        try {
            val cover1 = File(coversDir, "cover_one.jpg")
            writeValidTestJpeg(cover1, width = 160, height = 240)
            val cover2 = File(coversDir, "cover_two.jpg")
            writeValidTestJpeg(cover2, width = 160, height = 240)

            bookId = liveRepo.addBook(
                title = "Sách Có Bìa",
                author = "Tác giả Bìa",
                description = "Kiểm tra ảnh bìa",
                source = BookSource.PAPER,
                readingStatus = ReadingStatus.UNREAD,
                totalPages = 0,
                initialPage = 1,
                coverPath = cover1.absolutePath
            )
            val initialBook = liveRepo.observeBookById(bookId).first()
            assertEquals(cover1.absolutePath, initialBook?.book?.coverPath)

            val oldReturned = liveRepo.updateBookCover(bookId, cover2.absolutePath)
            assertEquals(cover1.absolutePath, oldReturned)
            storage.deleteBookCoverFile(oldReturned)
            assertFalse(cover1.exists())
            assertTrue(cover2.exists())

            val zipFile = File(tmpDir, "with_cover.zip")
            backupMgr.createBackupToFile(zipFile, "with_cover.zip", password = null)

            // Xóa sạch sách và tệp bìa hiện tại rồi phục hồi từ ZIP
            liveRepo.deleteBook(bookId)
            storage.deleteBookCoverFile(cover2.absolutePath)
            assertFalse(cover2.exists())

            val inspect = backupMgr.inspectBackupFile(zipFile)
            val hasCoverEntry = inspect.manifest.files.any { it.path.startsWith("covers/") }
            assertTrue("Backup manifest must include covers/ entry", hasCoverEntry)

            backupMgr.restoreFromInspect(inspect, password = null)
            backupMgr.discardInspectStaging(inspect)

            val restoredRepo = OfflineBookRepository(MementoDatabase.getInstance(context))
            val restoredBooks = restoredRepo.observeAllBooks().first()
            val restoredBook = restoredBooks.firstOrNull { it.book.title == "Sách Có Bìa" }
            assertNotNull(restoredBook)
            val restoredCoverPath = restoredBook!!.book.coverPath
            assertNotNull(restoredCoverPath)
            assertTrue("Restored cover file must exist at $restoredCoverPath", File(restoredCoverPath!!).exists())
        } finally {
            if (bookId > 0L) {
                runCatching { OfflineBookRepository(MementoDatabase.getInstance(context)).deleteBook(bookId) }
            }
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `document detector warp shadow removal and compact pdf writer produce valid small pdf`() {
        val width = 400
        val height = 520
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(45, 38, 32))

        val pagePaint = Paint().apply {
            shader = LinearGradient(
                40f, 50f, 360f, 470f,
                Color.rgb(245, 240, 228),
                Color.rgb(140, 134, 122),
                Shader.TileMode.CLAMP
            )
        }
        val pagePath = Path().apply {
            moveTo(58f, 56f)
            lineTo(352f, 68f)
            lineTo(368f, 466f)
            lineTo(42f, 458f)
            close()
        }
        canvas.drawPath(pagePath, pagePaint)

        val textPaint = Paint().apply {
            color = Color.rgb(25, 25, 25)
            strokeWidth = 3f
        }
        for (y in 120..380 step 28) {
            canvas.drawLine(85f, y.toFloat(), 315f, y.toFloat(), textPaint)
        }

        val detection = DocumentScanEngine.detectCorners(bitmap)
        assertTrue("Expected confident quad detection, got conf=${detection.confidence}", detection.isConfident)
        assertTrue("Expected valid detected quad area", detection.quad.area() > 0.35f)
        detection.quad.asList().forEach { pt ->
            assertTrue(pt.x in 0f..1f)
            assertTrue(pt.y in 0f..1f)
        }

        val tmpDir = File(context.cacheDir, "robolectric_scan_test").apply { mkdirs() }
        try {
            val outJpeg = File(tmpDir, "proc_auto_clean.jpg")
            val outPdf = File(tmpDir, "page_auto_clean.pdf")
            val (pw, ph) = DocumentScanEngine.warpFilterAndWriteJpeg(
                sourceBitmap = bitmap,
                quad = detection.quad,
                filter = ScanFilter.AUTO_CLEAN,
                normalizeA4 = true,
                outputFile = outJpeg,
                maxOutputSide = 800
            )
            assertTrue(pw >= 240 && ph >= 240)
            assertTrue(outJpeg.exists() && outJpeg.length() > 500L)

            val pdfLen = FastPdfWriter.writeSingleJpegFile(outJpeg, outPdf, normalizeA4 = true)
            val pdfBytes = outPdf.readBytes()
            assertEquals(pdfLen, pdfBytes.size.toLong())

            val header = String(pdfBytes, 0, 8, StandardCharsets.US_ASCII)
            val tail = String(pdfBytes, pdfBytes.size - 16, 16, StandardCharsets.US_ASCII)
            val fullAscii = String(pdfBytes, StandardCharsets.ISO_8859_1)

            assertTrue("PDF must start with %PDF-1.4", header.startsWith("%PDF-1.4"))
            assertTrue("PDF must end with %%EOF", tail.contains("%%EOF"))
            assertTrue("FastPdfWriter must embed raw JPEG via DCTDecode", fullAscii.contains("/Filter /DCTDecode"))
            assertTrue("Compact JPEG-in-PDF should be well under 120KB for test page, got ${pdfBytes.size}", pdfBytes.size < 120_000)

            val bwJpeg = File(tmpDir, "proc_bw.jpg")
            val bwPdf = File(tmpDir, "page_bw.pdf")
            DocumentScanEngine.warpFilterAndWriteJpeg(
                sourceBitmap = bitmap,
                quad = detection.quad,
                filter = ScanFilter.BLACK_WHITE,
                normalizeA4 = false,
                outputFile = bwJpeg,
                maxOutputSide = 800
            )
            FastPdfWriter.writeSingleJpegFile(bwJpeg, bwPdf, normalizeA4 = false)
            assertTrue(String(bwPdf.readBytes(), 0, 8, StandardCharsets.US_ASCII).startsWith("%PDF-1.4"))

            val rotated = Quad.defaultInset().rotate90Clockwise()
            assertTrue(rotated.area() > 0.5f)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `yearly stats count only books completed in current year`() = runTest {
        val currentYearCal = Calendar.getInstance().apply {
            set(2026, Calendar.MARCH, 10, 12, 0, 0)
        }
        val previousYearCal = Calendar.getInstance().apply {
            set(2025, Calendar.NOVEMBER, 15, 12, 0, 0)
        }

        val repo2025 = OfflineBookRepository(database, clock = { previousYearCal.timeInMillis })
        repo2025.addBook(
            title = "Sách năm ngoái",
            author = "Tác giả A",
            description = "",
            source = BookSource.PAPER,
            readingStatus = ReadingStatus.COMPLETED,
            totalPages = 120,
            initialPage = 120
        )

        val repo2026 = OfflineBookRepository(database, clock = { currentYearCal.timeInMillis })
        repo2026.addBook(
            title = "Sách năm nay",
            author = "Tác giả B",
            description = "",
            source = BookSource.EBOOK,
            readingStatus = ReadingStatus.COMPLETED,
            totalPages = 200,
            initialPage = 200
        )
        repo2026.addBook(
            title = "Đang đọc dở",
            author = "Tác giả C",
            description = "",
            source = BookSource.PAPER,
            readingStatus = ReadingStatus.READING,
            totalPages = 180,
            initialPage = 50
        )

        val books = repository.observeAllBooks().first()
        val stats = MementoViewModel.computeStats(books, currentYearCal.timeInMillis, totalDigitizedPages = 7)
        assertEquals(3, stats.totalBooks)
        assertEquals(2, stats.completedCount)
        assertEquals(1, stats.completedThisYear)
        assertEquals(1, stats.readingCount)
        assertEquals(4, stats.remainingBooksThisYear)
        assertEquals(7, stats.totalDigitizedPages)
    }

    @Test
    fun `form validation rejects blank title and author`() = runTest {
        val viewModel = MementoViewModel(repository)
        viewModel.openAddBookForm()
        viewModel.saveBookForm()

        val form = viewModel.uiState.value.formState
        assertEquals(R.string.form_error_title_required, form.titleErrorRes)
        assertEquals(R.string.form_error_author_required, form.authorErrorRes)
        assertEquals(0, repository.observeAllBooks().first().size)
    }

    @Test
    fun `detectFromYPlane finds confident book quad for 0 and 90 degree rotation`() {
        val w = 160
        val h = 120
        val rowStride = w + 16
        val yBytes = ByteArray(rowStride * h) { 38.toByte() }

        for (y in 16..104) {
            for (x in 24..136) {
                yBytes[y * rowStride + x] = 235.toByte()
            }
        }

        val detector = DocumentDetector()
        val workspace = DocumentDetector.Workspace()

        val det0 = detector.detect(
            YuvFrame(w, h, yBytes, rowStride, 1, rotationDegrees = 0),
            workspace
        )
        assertTrue("Should detect page confidently at 0 deg", det0.isConfident)
        assertTrue("Quad area should match book ratio, got ${det0.quad.area()}", det0.quad.area() in 0.35f..0.75f)
        assertTrue(det0.quad.isConvex())

        val det90 = detector.detect(
            YuvFrame(w, h, yBytes, rowStride, 1, rotationDegrees = 90),
            workspace
        )
        assertTrue("Should detect page confidently at 90 deg", det90.isConfident)
        assertTrue("Rotated quad area should match book ratio, got ${det90.quad.area()}", det90.quad.area() in 0.35f..0.75f)
    }

    @Test
    fun `live quad stabilizer holds steady triggers auto capture and enforces cooldown`() {
        val tracker = LiveQuadStabilizer(targetSteadyMs = 650L, cooldownMs = 1_800L)
        val baseQuad = Quad(
            PointF2D(0.10f, 0.10f), PointF2D(0.90f, 0.10f),
            PointF2D(0.90f, 0.90f), PointF2D(0.10f, 0.90f)
        )
        val slightlyShiftedQuad = Quad(
            PointF2D(0.11f, 0.10f), PointF2D(0.89f, 0.11f),
            PointF2D(0.90f, 0.89f), PointF2D(0.11f, 0.90f)
        )
        val confidentDetection = DetectionResult(baseQuad, confidence = 0.9f, isConfident = true, strategy = DetectionStrategy.CONNECTED_COMPONENTS)
        val shiftedDetection = DetectionResult(slightlyShiftedQuad, confidence = 0.9f, isConfident = true, strategy = DetectionStrategy.CONNECTED_COMPONENTS)

        val s1 = tracker.update(confidentDetection, nowMs = 1_000L, autoCaptureEnabled = true)
        assertEquals(LiveQuadStabilizer.StabilizerPhase.ACQUIRING, s1.phase)
        assertEquals(0f, s1.stabilityScore, 0.001f)
        assertTrue(!s1.shouldAutoCapture)

        var now = 1_033L
        var captured = false
        repeat(30) {
            val s = tracker.update(shiftedDetection, nowMs = now, autoCaptureEnabled = true)
            if (s.shouldAutoCapture) {
                captured = true
                return@repeat
            }
            now += 33L
        }
        assertTrue("Expected auto-capture after 650ms steady hold", captured)

        val inCd = tracker.update(confidentDetection, nowMs = now + 200L, autoCaptureEnabled = true)
        assertTrue(inCd.isInCooldown)
        assertTrue(!inCd.shouldAutoCapture)
        assertEquals(0f, inCd.stabilityScore, 0.001f)

        tracker.markManualCapture(nowMs = now + 2_500L)
        val afterManual = tracker.update(confidentDetection, nowMs = now + 3_000L, autoCaptureEnabled = true)
        assertTrue(afterManual.isInCooldown)
        assertTrue(!afterManual.shouldAutoCapture)
    }

    @Test
    fun `scanner preferences default to manual A4 sharp doc white bg and persist across restarts`() {
        context.getSharedPreferences(SharedPreferencesScannerPreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val firstPrefs = SharedPreferencesScannerPreferences(context)
        val firstVm = MementoViewModel(repository = repository, scannerPreferences = firstPrefs)
        firstVm.openBatchCamera(bookId = 1L)

        val initialBatch = firstVm.uiState.value.batchScanState
        assertNotNull(initialBatch)
        assertEquals(false, initialBatch!!.isAutoCapture)
        assertEquals(true, initialBatch.normalizeA4)
        assertEquals(ScanEnhanceMode.SHARP_DOC, initialBatch.enhanceMode)
        assertEquals(true, initialBatch.autoFlattenShadowRemoval)

        firstVm.toggleBatchAutoCapture(true)
        firstVm.toggleNormalizeA4(false)
        firstVm.toggleAutoFlattenShadowRemoval(false)
        firstVm.setBatchEnhanceMode(ScanEnhanceMode.GRAYSCALE)

        val restartedPrefs = SharedPreferencesScannerPreferences(context)
        assertEquals(
            ScannerConfig(
                isAutoCapture = true,
                normalizeA4 = false,
                enhanceMode = ScanEnhanceMode.GRAYSCALE,
                autoFlattenShadowRemoval = false
            ),
            restartedPrefs.load()
        )
        val restartedVm = MementoViewModel(repository = repository, scannerPreferences = restartedPrefs)
        restartedVm.openBatchCamera(bookId = 2L)
        val restoredBatch = restartedVm.uiState.value.batchScanState
        assertNotNull(restoredBatch)
        assertEquals(true, restoredBatch!!.isAutoCapture)
        assertEquals(false, restoredBatch.normalizeA4)
        assertEquals(ScanEnhanceMode.GRAYSCALE, restoredBatch.enhanceMode)
        assertEquals(false, restoredBatch.autoFlattenShadowRemoval)
    }
}
