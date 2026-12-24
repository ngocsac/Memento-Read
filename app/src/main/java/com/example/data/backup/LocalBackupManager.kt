package com.example.data.backup

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import com.example.data.local.MementoDatabase
import com.example.data.model.ScanEnhanceMode
import com.example.data.pdf.PdfPageRenderer
import com.example.data.storage.LocalPageImageStorage
import com.example.data.storage.ScannerConfig
import com.example.data.storage.ScannerPreferences
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class BackupFileEntry(
    val path: String,
    val sizeBytes: Long,
    val sha256: String
)

data class BackupManifest(
    val format: String = FORMAT_ID,
    val backupVersion: Int = BACKUP_VERSION,
    val schemaVersion: Int = MementoDatabase.CURRENT_VERSION,
    val appVersionCode: Int = APP_VERSION_CODE,
    val createdAt: Long = System.currentTimeMillis(),
    val bookCount: Int = 0,
    val pageCount: Int = 0,
    val totalBytes: Long = 0L,
    val encrypted: Boolean = false,
    val saltHex: String = "",
    val ivHex: String = "",
    val iterations: Int = PBKDF2_ITERATIONS,
    val payloadSha256: String = "",
    val payloadSizeBytes: Long = 0L,
    val files: List<BackupFileEntry> = emptyList()
) {
    companion object {
        const val FORMAT_ID = "MEMENTO_READ_BACKUP"
        const val BACKUP_VERSION = 1
        const val APP_VERSION_CODE = 2
        const val PBKDF2_ITERATIONS = 100_000
    }
}

data class BackupSummary(
    val fileName: String,
    val bookCount: Int,
    val pageCount: Int,
    val sizeBytes: Long,
    val encrypted: Boolean
)

data class BackupInspectResult(
    val stagingZip: File,
    val manifest: BackupManifest
)

data class RestoreSummary(
    val bookCount: Int,
    val pageCount: Int,
    val restoredFileCount: Int,
    val restoredAt: Long
)

/**
 * Trình sao lưu & phục hồi ZIP hoàn toàn cục bộ, đảm bảo an toàn dữ liệu tuyệt đối:
 * - Sao lưu: checkpoint WAL -> snapshot SQLite -> toàn bộ PDF/ảnh legacy + scanner_prefs.json -> manifest.json kèm SHA-256.
 * - Tùy chọn mã hóa AES-256-GCM với khóa dẫn xuất PBKDF2WithHmacSHA256 (không bao giờ lưu mật khẩu).
 * - Đường dẫn tệp trong bản sao lưu luôn là đường dẫn tương đối (`pdfs/{bookId}/{file}`) để phục hồi chéo máy.
 * - Phục hồi: giải nén staging -> chặn Zip Slip -> kiểm tra SHA-256 & kích thước -> kiểm tra SQLite PRAGMA integrity_check
 *   -> xác nhận đủ mọi tệp PDF tham chiếu -> ĐÓNG Room -> sao lưu rollback -> hoán đổi -> remap đường dẫn -> xác minh lại.
 *   Nếu lỗi ở bất kỳ bước nào, tự động hoàn nguyên 100% dữ liệu cũ.
 */
class LocalBackupManager(
    private val context: Context,
    private val scannerPreferences: ScannerPreferences
) {

    private val pdfsRootDir: File
        get() = File(context.filesDir, LocalPageImageStorage.PDFS_DIR_NAME)

    private val legacyScansRootDir: File
        get() = File(context.filesDir, LocalPageImageStorage.LEGACY_SCANS_DIR_NAME)

    private val coversRootDir: File
        get() = File(context.filesDir, LocalPageImageStorage.COVERS_DIR_NAME)

    private val stagingRootDir: File
        get() = File(context.cacheDir, "backup_restore_staging")

    private val backupPrefs by lazy {
        context.getSharedPreferences(BACKUP_PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getSavedBackupFolderUri(): Uri? {
        val raw = backupPrefs.getString(KEY_BACKUP_TREE_URI, null) ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun saveBackupFolderUri(treeUri: Uri, label: String? = null) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        }
        backupPrefs.edit()
            .putString(KEY_BACKUP_TREE_URI, treeUri.toString())
            .putString(KEY_BACKUP_TREE_LABEL, label?.takeIf { it.isNotBlank() } ?: formatFolderLabel(treeUri))
            .apply()
    }

    fun getSavedBackupFolderLabel(): String? =
        backupPrefs.getString(KEY_BACKUP_TREE_LABEL, null)

    fun clearSavedBackupFolder() {
        backupPrefs.edit()
            .remove(KEY_BACKUP_TREE_URI)
            .remove(KEY_BACKUP_TREE_LABEL)
            .apply()
    }

    /**
     * Tạo tệp ZIP sao lưu trực tiếp trong thư mục đã ghim (hỗ trợ thư mục máy qua OpenDocumentTree).
     */
    fun createZipDocumentInTree(treeUri: Uri, fileName: String): Uri? {
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val safeName = if (fileName.endsWith(".zip", ignoreCase = true)) fileName else "$fileName.zip"
            DocumentsContract.createDocument(
                context.contentResolver,
                parentDocUri,
                "application/zip",
                safeName
            )
        }.getOrNull()
    }

    private fun formatFolderLabel(uri: Uri): String {
        val path = uri.lastPathSegment ?: return uri.authority ?: "Thư mục đã chọn"
        return path.substringAfterLast(':').ifBlank { path }
    }

    suspend fun createBackupToUri(
        destinationUri: Uri,
        fileName: String,
        password: CharArray? = null,
        onProgress: (String) -> Unit = {}
    ): BackupSummary = withContext(Dispatchers.IO) {
        val workDir = createWorkDir("export")
        val tempZip = File(workDir, "backup.zip")
        try {
            val summary = createBackupToFile(
                outputFile = tempZip,
                displayFileName = fileName,
                password = password,
                onProgress = onProgress
            )
            onProgress("Đang ghi tệp sao lưu...")
            val out = context.contentResolver.openOutputStream(destinationUri, "w")
                ?: throw IllegalStateException("Không thể mở vị trí lưu bản sao lưu.")
            out.use { os ->
                FileInputStream(tempZip).use { fis ->
                    fis.copyTo(os, BUFFER_SIZE)
                }
                os.flush()
            }
            summary
        } finally {
            workDir.deleteRecursively()
        }
    }

    suspend fun createBackupToFile(
        outputFile: File,
        displayFileName: String = outputFile.name,
        password: CharArray? = null,
        onProgress: (String) -> Unit = {}
    ): BackupSummary = withContext(Dispatchers.IO) {
        val useEncryption = password != null && password.isNotEmpty()
        val workDir = createWorkDir("build")
        val innerZip = File(workDir, "inner_payload.zip")
        val tmpOut = File(outputFile.parentFile ?: workDir, "${outputFile.name}.${UUID.randomUUID().toString().take(6)}.tmp")
        outputFile.parentFile?.mkdirs()

        try {
            onProgress("Đang chuẩn bị cơ sở dữ liệu...")
            val dbFile = context.getDatabasePath(MementoDatabase.DATABASE_NAME)
            val snapshotDb = File(workDir, MementoDatabase.DATABASE_NAME)

            // Đảm bảo dữ liệu mới nhất đã được checkpoint từ WAL vào tệp DB chính
            val liveDb = MementoDatabase.getInstance(context)
            runCatching {
                liveDb.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { c ->
                    c.moveToFirst()
                }
            }

            if (!dbFile.exists() || dbFile.length() == 0L) {
                throw IllegalStateException("Chưa tìm thấy cơ sở dữ liệu để sao lưu.")
            }
            copyFile(dbFile, snapshotDb)
            // Mở snapshot để đếm chính xác và kiểm tra không có tệp PDF nào bị thiếu
            val (bookCount, pageCount, referencedFiles) = inspectDatabaseReferences(snapshotDb)

            val entriesToPack = LinkedHashMap<String, File>()
            entriesToPack[DB_ENTRY_PATH] = snapshotDb

            // Xác minh mọi tệp tham chiếu trong DB đều tồn tại trên máy
            val missingFiles = ArrayList<String>()
            referencedFiles.forEach { rawPath ->
                val resolved = resolveExistingLocalFile(rawPath)
                if (resolved == null || !resolved.exists() || resolved.length() == 0L) {
                    missingFiles.add(File(rawPath).name)
                } else {
                    val relPath = toRelativeBackupPath(resolved)
                    entriesToPack[relPath] = resolved
                }
            }
            if (missingFiles.isNotEmpty()) {
                val sample = missingFiles.take(3).joinToString(", ")
                throw IllegalStateException("Thiếu ${missingFiles.size} tệp trang sách trên máy ($sample). Không thể tạo bản sao lưu thiếu dữ liệu.")
            }

            // Đóng gói thêm mọi tệp có trong book_pdfs/, book_scans/ và book_covers/ (tránh sót tệp)
            collectDirectoryFiles(pdfsRootDir, PDF_ENTRY_PREFIX, entriesToPack)
            collectDirectoryFiles(legacyScansRootDir, LEGACY_ENTRY_PREFIX, entriesToPack)
            collectDirectoryFiles(coversRootDir, COVER_ENTRY_PREFIX, entriesToPack)

            // Lưu cấu hình scanner
            val prefsFile = File(workDir, PREFS_ENTRY_NAME)
            prefsFile.writeText(serializeScannerConfig(scannerPreferences.load()), StandardCharsets.UTF_8)
            entriesToPack[PREFS_ENTRY_NAME] = prefsFile

            onProgress("Đang tính mã kiểm tra toàn vẹn SHA-256...")
            val manifestEntries = ArrayList<BackupFileEntry>(entriesToPack.size)
            var totalDataBytes = 0L
            entriesToPack.forEach { (relPath, file) ->
                val size = file.length()
                val sha = computeSha256(file)
                manifestEntries.add(BackupFileEntry(relPath, size, sha))
                totalDataBytes += size
            }

            val createdAt = System.currentTimeMillis()
            val innerManifest = BackupManifest(
                format = BackupManifest.FORMAT_ID,
                backupVersion = BackupManifest.BACKUP_VERSION,
                schemaVersion = MementoDatabase.CURRENT_VERSION,
                appVersionCode = BackupManifest.APP_VERSION_CODE,
                createdAt = createdAt,
                bookCount = bookCount,
                pageCount = pageCount,
                totalBytes = totalDataBytes,
                encrypted = false,
                files = manifestEntries
            )

            onProgress("Đang nén ${entriesToPack.size} tệp vào gói sao lưu...")
            val targetZip = if (useEncryption) innerZip else tmpOut
            ZipOutputStream(BufferedOutputStream(FileOutputStream(targetZip), BUFFER_SIZE)).use { zos ->
                writeZipBytes(zos, MANIFEST_ENTRY_NAME, serializeManifest(innerManifest).toByteArray(StandardCharsets.UTF_8))
                entriesToPack.forEach { (relPath, file) ->
                    writeZipFile(zos, relPath, file)
                }
            }

            if (useEncryption) {
                onProgress("Đang mã hóa AES-256-GCM...")
                val payloadEnc = File(workDir, ENCRYPTED_PAYLOAD_NAME)
                val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
                val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
                encryptFileAesGcm(innerZip, payloadEnc, password, salt, iv, BackupManifest.PBKDF2_ITERATIONS)

                val outerManifest = BackupManifest(
                    format = BackupManifest.FORMAT_ID,
                    backupVersion = BackupManifest.BACKUP_VERSION,
                    schemaVersion = MementoDatabase.CURRENT_VERSION,
                    appVersionCode = BackupManifest.APP_VERSION_CODE,
                    createdAt = createdAt,
                    bookCount = bookCount,
                    pageCount = pageCount,
                    totalBytes = totalDataBytes,
                    encrypted = true,
                    saltHex = salt.toHex(),
                    ivHex = iv.toHex(),
                    iterations = BackupManifest.PBKDF2_ITERATIONS,
                    payloadSha256 = computeSha256(payloadEnc),
                    payloadSizeBytes = payloadEnc.length(),
                    files = emptyList()
                )
                ZipOutputStream(BufferedOutputStream(FileOutputStream(tmpOut), BUFFER_SIZE)).use { zos ->
                    writeZipBytes(zos, MANIFEST_ENTRY_NAME, serializeManifest(outerManifest).toByteArray(StandardCharsets.UTF_8))
                    writeZipFile(zos, ENCRYPTED_PAYLOAD_NAME, payloadEnc)
                }
            }

            if (!tmpOut.exists() || tmpOut.length() == 0L) {
                throw IllegalStateException("Tệp sao lưu tạo ra trống.")
            }

            if (outputFile.exists()) outputFile.delete()
            if (!tmpOut.renameTo(outputFile)) {
                copyFile(tmpOut, outputFile)
                tmpOut.delete()
            }

            BackupSummary(
                fileName = displayFileName,
                bookCount = bookCount,
                pageCount = pageCount,
                sizeBytes = outputFile.length(),
                encrypted = useEncryption
            )
        } catch (t: Throwable) {
            if (tmpOut.exists()) tmpOut.delete()
            throw t
        } finally {
            workDir.deleteRecursively()
        }
    }

    /**
     * Sao chép tệp ZIP người dùng chọn vào staging và đọc manifest.json để hiển thị xác nhận trước khi phục hồi.
     */
    suspend fun inspectBackupFromUri(uri: Uri): BackupInspectResult = withContext(Dispatchers.IO) {
        val workDir = createWorkDir("inspect")
        val stagedZip = File(workDir, "selected_backup.zip")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Không thể đọc tệp sao lưu đã chọn.")
            input.use { stream ->
                FileOutputStream(stagedZip).use { out ->
                    stream.copyTo(out, BUFFER_SIZE)
                }
            }
            inspectBackupFile(stagedZip, copyToStaging = false)
        } catch (t: Throwable) {
            workDir.deleteRecursively()
            throw t
        }
    }

    suspend fun inspectBackupFile(
        zipFile: File,
        copyToStaging: Boolean = true
    ): BackupInspectResult = withContext(Dispatchers.IO) {
        if (!zipFile.exists() || zipFile.length() == 0L) {
            throw IllegalStateException("Tệp sao lưu không tồn tại hoặc trống.")
        }
        val targetZip = if (copyToStaging) {
            val workDir = createWorkDir("inspect")
            File(workDir, "selected_backup.zip").also { copyFile(zipFile, it) }
        } else {
            zipFile
        }

        val manifestJson = readSingleZipEntryText(targetZip, MANIFEST_ENTRY_NAME)
            ?: throw IllegalStateException("Tệp này không phải bản sao lưu MEMENTO READ hợp lệ (thiếu manifest.json).")
        val manifest = parseManifest(manifestJson)
        validateManifestHeader(manifest)

        BackupInspectResult(stagingZip = targetZip, manifest = manifest)
    }

    /**
     * Phục hồi dữ liệu an toàn với bước xác minh toàn vẹn trước khi thay thế và cơ chế rollback tự động khi lỗi.
     */
    suspend fun restoreFromInspect(
        inspectResult: BackupInspectResult,
        password: CharArray? = null,
        onProgress: (String) -> Unit = {}
    ): RestoreSummary = withContext(Dispatchers.IO) {
        val workDir = createWorkDir("restore")
        val extractedDir = File(workDir, "extracted").apply { mkdirs() }
        val rollbackDir = File(context.filesDir.parentFile ?: context.filesDir, "memento_restore_rollback_${UUID.randomUUID().toString().take(6)}")
        val liveDbFile = context.getDatabasePath(MementoDatabase.DATABASE_NAME)
        val liveWalFile = File("${liveDbFile.absolutePath}-wal")
        val liveShmFile = File("${liveDbFile.absolutePath}-shm")

        var swappedLiveData = false
        try {
            val outerManifest = inspectResult.manifest
            validateManifestHeader(outerManifest)

            val payloadZip: File = if (outerManifest.encrypted) {
                if (password == null || password.isEmpty()) {
                    throw IllegalArgumentException("Bản sao lưu được mã hóa. Vui lòng nhập mật khẩu để mở khóa.")
                }
                onProgress("Đang giải mã gói sao lưu...")
                val encFile = File(workDir, ENCRYPTED_PAYLOAD_NAME)
                val found = extractSingleZipEntry(inspectResult.stagingZip, ENCRYPTED_PAYLOAD_NAME, encFile)
                if (!found) {
                    throw IllegalStateException("Thiếu dữ liệu mã hóa payload.enc trong tệp sao lưu.")
                }
                if (outerManifest.payloadSizeBytes > 0L && encFile.length() != outerManifest.payloadSizeBytes) {
                    throw IllegalStateException("Kích thước gói mã hóa không khớp. Tệp sao lưu có thể bị hỏng.")
                }
                if (outerManifest.payloadSha256.isNotBlank() &&
                    !computeSha256(encFile).equals(outerManifest.payloadSha256, ignoreCase = true)
                ) {
                    throw IllegalStateException("Mã kiểm tra SHA-256 của gói mã hóa không khớp. Tệp sao lưu có thể bị chỉnh sửa.")
                }
                val decryptedZip = File(workDir, "decrypted.zip")
                val salt = outerManifest.saltHex.hexToBytes()
                val iv = outerManifest.ivHex.hexToBytes()
                try {
                    decryptFileAesGcm(encFile, decryptedZip, password, salt, iv, outerManifest.iterations)
                } catch (_: AEADBadTagException) {
                    throw IllegalArgumentException("Mật khẩu không đúng hoặc tệp sao lưu đã bị hỏng.")
                }
                decryptedZip
            } else {
                inspectResult.stagingZip
            }

            onProgress("Đang giải nén và kiểm tra đường dẫn an toàn...")
            unzipSafely(payloadZip, extractedDir)

            val innerManifestFile = File(extractedDir, MANIFEST_ENTRY_NAME)
            if (!innerManifestFile.exists()) {
                throw IllegalStateException("Thiếu manifest.json bên trong bản sao lưu.")
            }
            val manifest = parseManifest(innerManifestFile.readText(StandardCharsets.UTF_8))
            validateManifestHeader(manifest)
            if (manifest.files.isEmpty()) {
                throw IllegalStateException("Bản sao lưu không chứa danh sách tệp hợp lệ.")
            }

            onProgress("Đang xác minh mã kiểm tra SHA-256 từng tệp...")
            val extractedCanonical = extractedDir.canonicalPath + File.separator
            manifest.files.forEach { entry ->
                val targetFile = File(extractedDir, entry.path)
                if (!targetFile.canonicalPath.startsWith(extractedCanonical)) {
                    throw SecurityException("Phát hiện đường dẫn không an toàn trong tệp sao lưu.")
                }
                if (!targetFile.exists()) {
                    throw IllegalStateException("Thiếu tệp trong bản sao lưu: ${entry.path}")
                }
                if (targetFile.length() != entry.sizeBytes) {
                    throw IllegalStateException("Kích thước tệp không khớp: ${entry.path}")
                }
                val actualSha = computeSha256(targetFile)
                if (!actualSha.equals(entry.sha256, ignoreCase = true)) {
                    throw IllegalStateException("Tệp bị hỏng hoặc đã bị thay đổi (SHA-256 lỗi): ${entry.path}")
                }
            }

            onProgress("Đang kiểm tra tính toàn vẹn cơ sở dữ liệu SQLite...")
            val stagedDb = File(extractedDir, DB_ENTRY_PATH)
            if (!stagedDb.exists()) {
                throw IllegalStateException("Thiếu cơ sở dữ liệu bên trong bản sao lưu.")
            }
            val (dbBookCount, dbPageCount, referencedPaths) = inspectDatabaseReferences(stagedDb)
            if (dbBookCount != manifest.bookCount || dbPageCount != manifest.pageCount) {
                throw IllegalStateException("Số lượng sách/trang trong cơ sở dữ liệu không khớp manifest.")
            }

            // Đảm bảo MỌI tệp PDF tham chiếu trong DB đều có mặt trong bản sao lưu đã giải nén
            val missingInBackup = referencedPaths.filter { rawPath ->
                val rel = toRelativeBackupPathFromRaw(rawPath)
                val stagedRef = File(extractedDir, rel)
                !stagedRef.exists() || stagedRef.length() == 0L
            }
            if (missingInBackup.isNotEmpty()) {
                throw IllegalStateException("Bản sao lưu thiếu ${missingInBackup.size} tệp trang sách được tham chiếu trong cơ sở dữ liệu.")
            }

            // ĐÃ XÁC MINH 100% — bắt đầu hoán đổi nguyên tử kèm rollback
            onProgress("Đang phục hồi dữ liệu sách và tệp PDF...")
            PdfPageRenderer.clearCache()
            MementoDatabase.closeAndReset()

            rollbackDir.mkdirs()
            val rbDb = File(rollbackDir, MementoDatabase.DATABASE_NAME)
            val rbWal = File(rollbackDir, "${MementoDatabase.DATABASE_NAME}-wal")
            val rbShm = File(rollbackDir, "${MementoDatabase.DATABASE_NAME}-shm")
            val rbPdfs = File(rollbackDir, LocalPageImageStorage.PDFS_DIR_NAME)
            val rbLegacy = File(rollbackDir, LocalPageImageStorage.LEGACY_SCANS_DIR_NAME)
            val rbCovers = File(rollbackDir, LocalPageImageStorage.COVERS_DIR_NAME)

            swappedLiveData = true
            if (liveDbFile.exists()) moveOrCopy(liveDbFile, rbDb)
            if (liveWalFile.exists()) moveOrCopy(liveWalFile, rbWal)
            if (liveShmFile.exists()) moveOrCopy(liveShmFile, rbShm)
            if (pdfsRootDir.exists()) moveDirOrCopy(pdfsRootDir, rbPdfs)
            if (legacyScansRootDir.exists()) moveDirOrCopy(legacyScansRootDir, rbLegacy)
            if (coversRootDir.exists()) moveDirOrCopy(coversRootDir, rbCovers)

            // Ghi DB mới
            liveDbFile.parentFile?.mkdirs()
            copyFile(stagedDb, liveDbFile)

            // Ghi thư mục PDF, ảnh legacy và ảnh bìa mới (tương thích ngược bản v1.1 không có covers/)
            val stagedPdfsDir = File(extractedDir, PDF_ENTRY_PREFIX)
            pdfsRootDir.mkdirs()
            if (stagedPdfsDir.exists()) {
                copyDirectory(stagedPdfsDir, pdfsRootDir)
            }
            val stagedLegacyDir = File(extractedDir, LEGACY_ENTRY_PREFIX)
            if (stagedLegacyDir.exists()) {
                legacyScansRootDir.mkdirs()
                copyDirectory(stagedLegacyDir, legacyScansRootDir)
            }
            val stagedCoversDir = File(extractedDir, COVER_ENTRY_PREFIX)
            if (stagedCoversDir.exists()) {
                coversRootDir.mkdirs()
                copyDirectory(stagedCoversDir, coversRootDir)
            }

            // Cập nhật lại đường dẫn tuyệt đối theo thư mục ứng dụng trên thiết bị hiện tại
            remapPagePathsToCurrentDevice(liveDbFile)

            // Mở lại Room và kiểm tra số lượng khớp
            val reopened = MementoDatabase.getInstance(context)
            val verifyBooks = reopened.bookDao().getAllBooks().size
            val verifyPages = reopened.bookPageDao().getAllPages().size
            if (verifyBooks != manifest.bookCount || verifyPages != manifest.pageCount) {
                throw IllegalStateException("Xác minh sau phục hồi không khớp dữ liệu gốc.")
            }

            // Phục hồi cấu hình quét (tùy chọn, không làm hỏng dữ liệu sách nếu lỗi)
            val prefsFile = File(extractedDir, PREFS_ENTRY_NAME)
            if (prefsFile.exists()) {
                runCatching {
                    val cfg = deserializeScannerConfig(prefsFile.readText(StandardCharsets.UTF_8))
                    scannerPreferences.save(cfg)
                }
            }

            swappedLiveData = false
            val restoredFilesCount = manifest.files.count {
                it.path.startsWith("$PDF_ENTRY_PREFIX/") || it.path.startsWith("$LEGACY_ENTRY_PREFIX/")
            }
            RestoreSummary(
                bookCount = verifyBooks,
                pageCount = verifyPages,
                restoredFileCount = restoredFilesCount,
                restoredAt = System.currentTimeMillis()
            )
        } catch (t: Throwable) {
            if (swappedLiveData && rollbackDir.exists()) {
                // Hoàn nguyên toàn bộ dữ liệu cũ nếu gặp sự cố trong lúc thay thế
                runCatching { MementoDatabase.closeAndReset() }
                runCatching {
                    liveDbFile.delete()
                    liveWalFile.delete()
                    liveShmFile.delete()
                    pdfsRootDir.deleteRecursively()
                    legacyScansRootDir.deleteRecursively()
                    coversRootDir.deleteRecursively()

                    val rbDb = File(rollbackDir, MementoDatabase.DATABASE_NAME)
                    val rbWal = File(rollbackDir, "${MementoDatabase.DATABASE_NAME}-wal")
                    val rbShm = File(rollbackDir, "${MementoDatabase.DATABASE_NAME}-shm")
                    val rbPdfs = File(rollbackDir, LocalPageImageStorage.PDFS_DIR_NAME)
                    val rbLegacy = File(rollbackDir, LocalPageImageStorage.LEGACY_SCANS_DIR_NAME)
                    val rbCovers = File(rollbackDir, LocalPageImageStorage.COVERS_DIR_NAME)

                    if (rbDb.exists()) copyFile(rbDb, liveDbFile)
                    if (rbWal.exists()) copyFile(rbWal, liveWalFile)
                    if (rbShm.exists()) copyFile(rbShm, liveShmFile)
                    if (rbPdfs.exists()) copyDirectory(rbPdfs, pdfsRootDir)
                    if (rbLegacy.exists()) copyDirectory(rbLegacy, legacyScansRootDir)
                    if (rbCovers.exists()) copyDirectory(rbCovers, coversRootDir)
                }
            }
            throw t
        } finally {
            if (rollbackDir.exists()) rollbackDir.deleteRecursively()
            workDir.deleteRecursively()
        }
    }

    fun discardInspectStaging(inspectResult: BackupInspectResult?) {
        val parent = inspectResult?.stagingZip?.parentFile ?: return
        if (parent.canonicalPath.startsWith(stagingRootDir.canonicalPath)) {
            parent.deleteRecursively()
        }
    }

    private fun inspectDatabaseReferences(dbFile: File): Triple<Int, Int, List<String>> {
        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        return try {
            val integrity = db.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else ""
            }
            if (!integrity.equals("ok", ignoreCase = true)) {
                throw IllegalStateException("Cơ sở dữ liệu SQLite bị lỗi toàn vẹn ($integrity).")
            }

            val bookCount = db.rawQuery("SELECT COUNT(*) FROM books", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
            val pageCount = db.rawQuery("SELECT COUNT(*) FROM book_pages", null).use { c ->
                if (c.moveToFirst()) c.getInt(0) else 0
            }
            val refs = ArrayList<String>()
            db.rawQuery("SELECT processed_image_path, original_scan_path FROM book_pages", null).use { c ->
                while (c.moveToNext()) {
                    val proc = if (!c.isNull(0)) c.getString(0) else null
                    val orig = if (!c.isNull(1)) c.getString(1) else null
                    val effective = proc?.takeIf { it.isNotBlank() } ?: orig?.takeIf { it.isNotBlank() }
                    if (effective != null) refs.add(effective)
                }
            }
            Triple(bookCount, pageCount, refs)
        } finally {
            db.close()
        }
    }

    /**
     * Remap toàn bộ đường dẫn `processed_image_path` / `original_scan_path` sang `context.filesDir` của thiết bị hiện tại.
     */
    private fun remapPagePathsToCurrentDevice(dbFile: File) {
        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            db.beginTransaction()
            try {
                val updates = ArrayList<Triple<Long, String?, String?>>()
                db.rawQuery("SELECT id, processed_image_path, original_scan_path FROM book_pages", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val proc = if (!c.isNull(1)) c.getString(1) else null
                        val orig = if (!c.isNull(2)) c.getString(2) else null
                        updates.add(
                            Triple(
                                id,
                                remapSinglePath(proc),
                                remapSinglePath(orig)
                            )
                        )
                    }
                }
                updates.forEach { (id, newProc, newOrig) ->
                    val values = ContentValues().apply {
                        if (newProc != null) put("processed_image_path", newProc) else putNull("processed_image_path")
                        if (newOrig != null) put("original_scan_path", newOrig) else putNull("original_scan_path")
                    }
                    db.update("book_pages", values, "id = ?", arrayOf(id.toString()))
                }

                // Remap thêm cover_path của bảng books sang thư mục book_covers hiện tại
                val coverUpdates = ArrayList<Pair<Long, String?>>()
                db.rawQuery("SELECT id, cover_path FROM books", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val rawCover = if (!c.isNull(1)) c.getString(1) else null
                        if (!rawCover.isNullOrBlank()) {
                            coverUpdates.add(id to remapCoverPath(rawCover))
                        }
                    }
                }
                coverUpdates.forEach { (id, newCover) ->
                    val values = ContentValues().apply {
                        if (newCover != null) put("cover_path", newCover) else putNull("cover_path")
                    }
                    db.update("books", values, "id = ?", arrayOf(id.toString()))
                }

                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            db.close()
        }
    }

    private fun remapCoverPath(rawPath: String): String? {
        val normalized = rawPath.replace('\\', '/')
        val coverMarker = "/${LocalPageImageStorage.COVERS_DIR_NAME}/"
        val fileName = when {
            normalized.startsWith("$COVER_ENTRY_PREFIX/") -> normalized.removePrefix("$COVER_ENTRY_PREFIX/")
            normalized.contains(coverMarker) -> normalized.substringAfterLast(coverMarker)
            else -> File(normalized).name
        }
        val candidate = File(coversRootDir, fileName)
        return if (candidate.exists()) candidate.absolutePath else null
    }

    private fun remapSinglePath(rawPath: String?): String? {
        if (rawPath.isNullOrBlank()) return null
        val rel = toRelativeBackupPathFromRaw(rawPath)
        return when {
            rel.startsWith("$PDF_ENTRY_PREFIX/") -> {
                File(pdfsRootDir, rel.removePrefix("$PDF_ENTRY_PREFIX/")).absolutePath
            }
            rel.startsWith("$LEGACY_ENTRY_PREFIX/") -> {
                File(legacyScansRootDir, rel.removePrefix("$LEGACY_ENTRY_PREFIX/")).absolutePath
            }
            rel.startsWith("$COVER_ENTRY_PREFIX/") -> {
                File(coversRootDir, rel.removePrefix("$COVER_ENTRY_PREFIX/")).absolutePath
            }
            else -> rawPath
        }
    }

    private fun toRelativeBackupPath(file: File): String {
        val abs = file.canonicalPath
        val pdfRoot = pdfsRootDir.canonicalPath + File.separator
        val legacyRoot = legacyScansRootDir.canonicalPath + File.separator
        val coverRoot = coversRootDir.canonicalPath + File.separator
        return when {
            abs.startsWith(pdfRoot) -> "$PDF_ENTRY_PREFIX/" + abs.removePrefix(pdfRoot).replace(File.separatorChar, '/')
            abs.startsWith(legacyRoot) -> "$LEGACY_ENTRY_PREFIX/" + abs.removePrefix(legacyRoot).replace(File.separatorChar, '/')
            abs.startsWith(coverRoot) -> "$COVER_ENTRY_PREFIX/" + abs.removePrefix(coverRoot).replace(File.separatorChar, '/')
            else -> toRelativeBackupPathFromRaw(abs)
        }
    }

    private fun toRelativeBackupPathFromRaw(rawPath: String): String {
        val normalized = rawPath.replace('\\', '/')
        val pdfMarker = "/${LocalPageImageStorage.PDFS_DIR_NAME}/"
        val legacyMarker = "/${LocalPageImageStorage.LEGACY_SCANS_DIR_NAME}/"
        val coverMarker = "/${LocalPageImageStorage.COVERS_DIR_NAME}/"
        return when {
            normalized.startsWith("$PDF_ENTRY_PREFIX/") -> normalized
            normalized.startsWith("$LEGACY_ENTRY_PREFIX/") -> normalized
            normalized.startsWith("$COVER_ENTRY_PREFIX/") -> normalized
            normalized.contains(pdfMarker) -> "$PDF_ENTRY_PREFIX/" + normalized.substringAfterLast(pdfMarker)
            normalized.contains(legacyMarker) -> "$LEGACY_ENTRY_PREFIX/" + normalized.substringAfterLast(legacyMarker)
            normalized.contains(coverMarker) -> "$COVER_ENTRY_PREFIX/" + normalized.substringAfterLast(coverMarker)
            else -> "$PDF_ENTRY_PREFIX/${File(normalized).name}"
        }
    }

    private fun resolveExistingLocalFile(rawPath: String): File? {
        val direct = File(rawPath)
        if (direct.exists()) return direct
        val remapped = remapSinglePath(rawPath) ?: return null
        return File(remapped).takeIf { it.exists() }
    }

    private fun collectDirectoryFiles(rootDir: File, prefix: String, target: MutableMap<String, File>) {
        if (!rootDir.exists()) return
        val rootPath = rootDir.canonicalPath + File.separator
        rootDir.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".tmp", ignoreCase = true) }
            .forEach { file ->
                val rel = prefix + "/" + file.canonicalPath.removePrefix(rootPath).replace(File.separatorChar, '/')
                target.putIfAbsent(rel, file)
            }
    }

    private fun validateManifestHeader(manifest: BackupManifest) {
        if (manifest.format != BackupManifest.FORMAT_ID) {
            throw IllegalStateException("Định dạng tệp sao lưu không phải của MEMENTO READ.")
        }
        if (manifest.backupVersion > BackupManifest.BACKUP_VERSION) {
            throw IllegalStateException("Bản sao lưu được tạo từ phiên bản ứng dụng mới hơn. Vui lòng cập nhật ứng dụng.")
        }
        if (manifest.schemaVersion > MementoDatabase.CURRENT_VERSION) {
            throw IllegalStateException("Cơ sở dữ liệu trong bản sao lưu mới hơn phiên bản ứng dụng hiện tại.")
        }
    }

    private fun serializeManifest(manifest: BackupManifest): String {
        val obj = JSONObject().apply {
            put("format", manifest.format)
            put("backupVersion", manifest.backupVersion)
            put("schemaVersion", manifest.schemaVersion)
            put("appVersionCode", manifest.appVersionCode)
            put("createdAt", manifest.createdAt)
            put("bookCount", manifest.bookCount)
            put("pageCount", manifest.pageCount)
            put("totalBytes", manifest.totalBytes)
            put("encrypted", manifest.encrypted)
            if (manifest.encrypted) {
                put("saltHex", manifest.saltHex)
                put("ivHex", manifest.ivHex)
                put("iterations", manifest.iterations)
                put("payloadSha256", manifest.payloadSha256)
                put("payloadSizeBytes", manifest.payloadSizeBytes)
            }
            val arr = JSONArray()
            manifest.files.forEach { f ->
                arr.put(
                    JSONObject().apply {
                        put("path", f.path)
                        put("sizeBytes", f.sizeBytes)
                        put("sha256", f.sha256)
                    }
                )
            }
            put("files", arr)
        }
        return obj.toString(2)
    }

    private fun parseManifest(jsonText: String): BackupManifest {
        val obj = JSONObject(jsonText)
        val arr = obj.optJSONArray("files") ?: JSONArray()
        val files = ArrayList<BackupFileEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            files.add(
                BackupFileEntry(
                    path = item.getString("path"),
                    sizeBytes = item.getLong("sizeBytes"),
                    sha256 = item.getString("sha256")
                )
            )
        }
        return BackupManifest(
            format = obj.optString("format", ""),
            backupVersion = obj.optInt("backupVersion", 1),
            schemaVersion = obj.optInt("schemaVersion", 1),
            appVersionCode = obj.optInt("appVersionCode", 1),
            createdAt = obj.optLong("createdAt", 0L),
            bookCount = obj.optInt("bookCount", 0),
            pageCount = obj.optInt("pageCount", 0),
            totalBytes = obj.optLong("totalBytes", 0L),
            encrypted = obj.optBoolean("encrypted", false),
            saltHex = obj.optString("saltHex", ""),
            ivHex = obj.optString("ivHex", ""),
            iterations = obj.optInt("iterations", BackupManifest.PBKDF2_ITERATIONS),
            payloadSha256 = obj.optString("payloadSha256", ""),
            payloadSizeBytes = obj.optLong("payloadSizeBytes", 0L),
            files = files
        )
    }

    private fun serializeScannerConfig(config: ScannerConfig): String = JSONObject().apply {
        put("isAutoCapture", config.isAutoCapture)
        put("normalizeA4", config.normalizeA4)
        put("enhanceMode", config.enhanceMode.name)
        put("autoFlattenShadowRemoval", config.autoFlattenShadowRemoval)
    }.toString(2)

    private fun deserializeScannerConfig(jsonText: String): ScannerConfig {
        val obj = JSONObject(jsonText)
        val mode = runCatching {
            ScanEnhanceMode.valueOf(obj.optString("enhanceMode", ScannerConfig.DEFAULT_ENHANCE_MODE.name))
        }.getOrDefault(ScannerConfig.DEFAULT_ENHANCE_MODE)
        return ScannerConfig(
            isAutoCapture = obj.optBoolean("isAutoCapture", ScannerConfig.DEFAULT_AUTO_CAPTURE),
            normalizeA4 = obj.optBoolean("normalizeA4", ScannerConfig.DEFAULT_NORMALIZE_A4),
            enhanceMode = mode,
            autoFlattenShadowRemoval = obj.optBoolean(
                "autoFlattenShadowRemoval",
                ScannerConfig.DEFAULT_AUTO_FLATTEN_SHADOW_REMOVAL
            )
        )
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations.coerceAtLeast(10_000), 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val raw = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(raw, "AES")
    }

    private fun encryptFileAesGcm(
        input: File,
        output: File,
        password: CharArray,
        salt: ByteArray,
        iv: ByteArray,
        iterations: Int
    ) {
        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        FileInputStream(input).use { fis ->
            CipherOutputStream(BufferedOutputStream(FileOutputStream(output), BUFFER_SIZE), cipher).use { cos ->
                fis.copyTo(cos, BUFFER_SIZE)
            }
        }
    }

    private fun decryptFileAesGcm(
        input: File,
        output: File,
        password: CharArray,
        salt: ByteArray,
        iv: ByteArray,
        iterations: Int
    ) {
        val key = deriveKey(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        CipherInputStream(BufferedInputStream(FileInputStream(input), BUFFER_SIZE), cipher).use { cis ->
            FileOutputStream(output).use { fos ->
                val buf = ByteArray(BUFFER_SIZE)
                while (true) {
                    val n = try {
                        cis.read(buf)
                    } catch (e: java.io.IOException) {
                        if (e.cause is AEADBadTagException) throw e.cause as AEADBadTagException
                        throw e
                    }
                    if (n <= 0) break
                    fos.write(buf, 0, n)
                }
                fos.fd.sync()
            }
        }
    }

    private fun writeZipBytes(zos: ZipOutputStream, entryName: String, data: ByteArray) {
        val entry = ZipEntry(entryName)
        zos.putNextEntry(entry)
        zos.write(data)
        zos.closeEntry()
    }

    private fun writeZipFile(zos: ZipOutputStream, entryName: String, file: File) {
        val entry = ZipEntry(entryName)
        zos.putNextEntry(entry)
        FileInputStream(file).use { fis ->
            fis.copyTo(zos, BUFFER_SIZE)
        }
        zos.closeEntry()
    }

    private fun readSingleZipEntryText(zipFile: File, targetName: String): String? {
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile), BUFFER_SIZE)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == targetName) {
                    return zis.readBytes().toString(StandardCharsets.UTF_8)
                }
                zis.closeEntry()
            }
        }
        return null
    }

    private fun extractSingleZipEntry(zipFile: File, targetName: String, outputFile: File): Boolean {
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile), BUFFER_SIZE)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == targetName) {
                    FileOutputStream(outputFile).use { fos ->
                        zis.copyTo(fos, BUFFER_SIZE)
                        fos.fd.sync()
                    }
                    return true
                }
                zis.closeEntry()
            }
        }
        return false
    }

    private fun unzipSafely(zipFile: File, destDir: File) {
        val canonicalDest = destDir.canonicalPath + File.separator
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile), BUFFER_SIZE)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val outFile = File(destDir, entry.name)
                if (!outFile.canonicalPath.startsWith(canonicalDest)) {
                    throw SecurityException("Phát hiện đường dẫn Zip Slip không an toàn: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        zis.copyTo(fos, BUFFER_SIZE)
                        fos.fd.sync()
                    }
                }
                zis.closeEntry()
            }
        }
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(BUFFER_SIZE)
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().toHex()
    }

    private fun copyFile(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        FileInputStream(src).use { fis ->
            FileOutputStream(dst).use { fos ->
                fis.copyTo(fos, BUFFER_SIZE)
                fos.fd.sync()
            }
        }
    }

    private fun moveOrCopy(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        if (dst.exists()) dst.delete()
        if (!src.renameTo(dst)) {
            copyFile(src, dst)
            src.delete()
        }
    }

    private fun moveDirOrCopy(srcDir: File, dstDir: File) {
        dstDir.parentFile?.mkdirs()
        if (dstDir.exists()) dstDir.deleteRecursively()
        if (!srcDir.renameTo(dstDir)) {
            copyDirectory(srcDir, dstDir)
            srcDir.deleteRecursively()
        }
    }

    private fun copyDirectory(srcDir: File, dstDir: File) {
        val srcRoot = srcDir.canonicalPath
        srcDir.walkTopDown().forEach { srcFile ->
            val rel = srcFile.canonicalPath.removePrefix(srcRoot).trimStart(File.separatorChar)
            val target = if (rel.isEmpty()) dstDir else File(dstDir, rel)
            if (srcFile.isDirectory) {
                target.mkdirs()
            } else {
                copyFile(srcFile, target)
            }
        }
    }

    private fun createWorkDir(prefix: String): File =
        File(stagingRootDir, "${prefix}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}").apply {
            mkdirs()
        }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexToBytes(): ByteArray {
        val clean = trim()
        require(clean.length % 2 == 0) { "Dữ liệu mã hóa không hợp lệ." }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    companion object {
        const val MANIFEST_ENTRY_NAME = "manifest.json"
        const val DB_ENTRY_PATH = "database/${MementoDatabase.DATABASE_NAME}"
        const val PREFS_ENTRY_NAME = "scanner_prefs.json"
        const val PDF_ENTRY_PREFIX = "pdfs"
        const val LEGACY_ENTRY_PREFIX = "legacy_scans"
        const val COVER_ENTRY_PREFIX = "covers"
        const val ENCRYPTED_PAYLOAD_NAME = "payload.enc"
        const val BACKUP_PREFS_NAME = "memento_backup_prefs"
        private const val KEY_BACKUP_TREE_URI = "saved_backup_tree_uri"
        private const val KEY_BACKUP_TREE_LABEL = "saved_backup_tree_label"
        private const val BUFFER_SIZE = 64 * 1024
    }
}
