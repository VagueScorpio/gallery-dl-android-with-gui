package com.gallerydl.android.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.gallerydl.android.model.CookieProfile
import com.gallerydl.android.model.DownloadJobItem
import com.gallerydl.android.model.DownloadedMediaItem
import com.gallerydl.android.model.JobStatus
import com.gallerydl.android.model.SiteCredential
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

class GalleryDlDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE download_jobs (
                id TEXT PRIMARY KEY,
                url TEXT NOT NULL,
                category TEXT NOT NULL DEFAULT '',
                subcategory TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL,
                downloaded_count INTEGER NOT NULL DEFAULT 0,
                skipped_count INTEGER NOT NULL DEFAULT 0,
                failed_count INTEGER NOT NULL DEFAULT 0,
                current_file TEXT NOT NULL DEFAULT '',
                error_message TEXT NOT NULL DEFAULT '',
                logs TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE downloaded_media (
                id TEXT PRIMARY KEY,
                job_id TEXT NOT NULL,
                file_path TEXT NOT NULL,
                public_uri TEXT NOT NULL DEFAULT '',
                file_name TEXT NOT NULL,
                category TEXT NOT NULL DEFAULT 'general',
                mime_type TEXT NOT NULL DEFAULT 'application/octet-stream',
                file_size INTEGER NOT NULL DEFAULT 0,
                source_url TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_media_created ON downloaded_media(created_at DESC)")
        db.execSQL(
            """
            CREATE TABLE site_credentials (
                site TEXT PRIMARY KEY,
                username TEXT NOT NULL DEFAULT '',
                password TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE cookie_profiles (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                file_path TEXT NOT NULL,
                domain_count INTEGER NOT NULL DEFAULT 0,
                cookie_count INTEGER NOT NULL DEFAULT 0,
                is_active INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Initial schema v1
    }

    // ---- Jobs ----

    private fun jobToContentValues(job: DownloadJobItem): ContentValues = ContentValues().apply {
        put("id", job.id)
        put("url", job.url.take(MAX_URL_CHARS))
        put("category", job.category.take(MAX_SHORT_TEXT_CHARS))
        put("subcategory", job.subcategory.take(MAX_SHORT_TEXT_CHARS))
        put("status", job.status.name)
        put("downloaded_count", job.downloadedCount)
        put("skipped_count", job.skippedCount)
        put("failed_count", job.failedCount)
        put("current_file", job.currentFile.take(MAX_SHORT_TEXT_CHARS))
        put("error_message", job.errorMessage.take(MAX_ERROR_CHARS))
        put("logs", encodeBoundedLogs(job.logs))
        put("created_at", job.createdAt)
        put("updated_at", job.updatedAt)
    }

    @Synchronized
    fun upsertJob(job: DownloadJobItem) {
        writableDatabase.insertWithOnConflict(
            "download_jobs",
            null,
            jobToContentValues(job),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    @Synchronized
    fun upsertJobs(jobs: List<DownloadJobItem>) {
        if (jobs.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            jobs.forEach { job ->
                db.insertWithOnConflict(
                    "download_jobs",
                    null,
                    jobToContentValues(job),
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun getAllJobs(): List<DownloadJobItem> {
        return runCatching { queryAllJobs(includeLogs = true) }
            .getOrElse {
                // Resilient fallback if a legacy row exceeded Android's 2 MB SQLite CursorWindow
                queryAllJobs(includeLogs = false)
            }
    }

    private fun queryAllJobs(includeLogs: Boolean): List<DownloadJobItem> {
        val result = mutableListOf<DownloadJobItem>()
        val sql = if (includeLogs) {
            "SELECT id, url, category, subcategory, status, downloaded_count, skipped_count, failed_count, current_file, error_message, logs, created_at, updated_at FROM download_jobs ORDER BY created_at DESC"
        } else {
            "SELECT id, url, category, subcategory, status, downloaded_count, skipped_count, failed_count, current_file, error_message, '' AS logs, created_at, updated_at FROM download_jobs ORDER BY created_at DESC"
        }
        readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) {
                val logsRaw = c.getString(c.getColumnIndexOrThrow("logs"))
                val logs = if (includeLogs) decodeLogs(logsRaw) else listOf("[app] Logs omitted due to oversized legacy row")
                result += DownloadJobItem(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    url = c.getString(c.getColumnIndexOrThrow("url")),
                    category = c.getString(c.getColumnIndexOrThrow("category")),
                    subcategory = c.getString(c.getColumnIndexOrThrow("subcategory")),
                    status = runCatching {
                        JobStatus.valueOf(c.getString(c.getColumnIndexOrThrow("status")))
                    }.getOrDefault(JobStatus.FAILED),
                    downloadedCount = c.getInt(c.getColumnIndexOrThrow("downloaded_count")),
                    skippedCount = c.getInt(c.getColumnIndexOrThrow("skipped_count")),
                    failedCount = c.getInt(c.getColumnIndexOrThrow("failed_count")),
                    currentFile = c.getString(c.getColumnIndexOrThrow("current_file")),
                    errorMessage = c.getString(c.getColumnIndexOrThrow("error_message")),
                    logs = logs,
                    createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
                    updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
                )
            }
        }
        return result
    }

    @Synchronized
    fun deleteJob(jobId: String) {
        writableDatabase.delete("download_jobs", "id = ?", arrayOf(jobId))
    }

    @Synchronized
    fun clearFinishedJobs() {
        writableDatabase.delete(
            "download_jobs",
            "status IN (?, ?, ?)",
            arrayOf(JobStatus.COMPLETED.name, JobStatus.FAILED.name, JobStatus.CANCELLED.name)
        )
    }

    @Synchronized
    fun resetInterruptedJobsToQueued() {
        val values = ContentValues().apply {
            put("status", JobStatus.QUEUED.name)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update(
            "download_jobs",
            values,
            "status IN (?, ?)",
            arrayOf(JobStatus.RUNNING.name, JobStatus.PAUSED.name)
        )
    }

    // ---- Media ----

    @Synchronized
    fun insertMedia(item: DownloadedMediaItem) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            // Prevent duplicate rows for the same file_path when a job is retried or re-downloaded
            db.delete("downloaded_media", "file_path = ?", arrayOf(item.filePath))
            val values = ContentValues().apply {
                put("id", item.id)
                put("job_id", item.jobId)
                put("file_path", item.filePath)
                put("public_uri", item.publicUri)
                put("file_name", item.fileName)
                put("category", item.category)
                put("mime_type", item.mimeType)
                put("file_size", item.fileSize)
                put("source_url", item.sourceUrl)
                put("created_at", item.createdAt)
            }
            db.insertWithOnConflict("downloaded_media", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun hasMediaForJob(jobId: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM downloaded_media WHERE job_id = ? LIMIT 1",
            arrayOf(jobId),
        ).use { c ->
            return c.moveToFirst()
        }
    }

    @Synchronized
    fun getAllMedia(): List<DownloadedMediaItem> {
        val result = mutableListOf<DownloadedMediaItem>()
        readableDatabase.rawQuery(
            "SELECT * FROM downloaded_media ORDER BY created_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                result += DownloadedMediaItem(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    jobId = c.getString(c.getColumnIndexOrThrow("job_id")),
                    filePath = c.getString(c.getColumnIndexOrThrow("file_path")),
                    publicUri = c.getString(c.getColumnIndexOrThrow("public_uri")),
                    fileName = c.getString(c.getColumnIndexOrThrow("file_name")),
                    category = c.getString(c.getColumnIndexOrThrow("category")),
                    mimeType = c.getString(c.getColumnIndexOrThrow("mime_type")),
                    fileSize = c.getLong(c.getColumnIndexOrThrow("file_size")),
                    sourceUrl = c.getString(c.getColumnIndexOrThrow("source_url")),
                    createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
                )
            }
        }
        return result
    }

    @Synchronized
    fun deleteMedia(mediaId: String) {
        writableDatabase.delete("downloaded_media", "id = ?", arrayOf(mediaId))
    }

    // ---- Credentials ----

    @Synchronized
    fun upsertCredential(credential: SiteCredential) {
        val values = ContentValues().apply {
            put("site", credential.site.trim().lowercase())
            put("username", credential.username.trim())
            put("password", CredentialCrypto.encrypt(credential.password))
        }
        writableDatabase.insertWithOnConflict("site_credentials", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getAllCredentials(): List<SiteCredential> {
        val result = mutableListOf<SiteCredential>()
        readableDatabase.rawQuery(
            "SELECT * FROM site_credentials ORDER BY site ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                result += SiteCredential(
                    site = c.getString(c.getColumnIndexOrThrow("site")),
                    username = c.getString(c.getColumnIndexOrThrow("username")),
                    password = CredentialCrypto.decrypt(c.getString(c.getColumnIndexOrThrow("password"))),
                )
            }
        }
        return result
    }

    @Synchronized
    fun deleteCredential(site: String) {
        writableDatabase.delete("site_credentials", "site = ?", arrayOf(site.trim().lowercase()))
    }

    // ---- Cookie Profiles ----

    @Synchronized
    fun upsertCookieProfile(profile: CookieProfile) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (profile.isActive) {
                val deactivate = ContentValues().apply { put("is_active", 0) }
                db.update("cookie_profiles", deactivate, null, null)
            }
            val values = ContentValues().apply {
                put("id", profile.id)
                put("name", profile.name)
                put("file_path", profile.filePath)
                put("domain_count", profile.domainCount)
                put("cookie_count", profile.cookieCount)
                put("is_active", if (profile.isActive) 1 else 0)
                put("updated_at", profile.updatedAt)
            }
            db.insertWithOnConflict("cookie_profiles", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun setActiveCookieProfile(profileId: String?) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val deactivate = ContentValues().apply { put("is_active", 0) }
            db.update("cookie_profiles", deactivate, null, null)
            if (!profileId.isNullOrBlank()) {
                val activate = ContentValues().apply { put("is_active", 1) }
                db.update("cookie_profiles", activate, "id = ?", arrayOf(profileId))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun getAllCookieProfiles(): List<CookieProfile> {
        val result = mutableListOf<CookieProfile>()
        readableDatabase.rawQuery(
            "SELECT * FROM cookie_profiles ORDER BY updated_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                result += CookieProfile(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    name = c.getString(c.getColumnIndexOrThrow("name")),
                    filePath = c.getString(c.getColumnIndexOrThrow("file_path")),
                    domainCount = c.getInt(c.getColumnIndexOrThrow("domain_count")),
                    cookieCount = c.getInt(c.getColumnIndexOrThrow("cookie_count")),
                    isActive = c.getInt(c.getColumnIndexOrThrow("is_active")) == 1,
                    updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
                )
            }
        }
        return result
    }

    @Synchronized
    fun deleteCookieProfile(profileId: String) {
        writableDatabase.delete("cookie_profiles", "id = ?", arrayOf(profileId))
    }

    private fun encodeBoundedLogs(logs: List<String>): String {
        if (logs.isEmpty()) return "[]"
        val recent = logs.takeLast(MAX_PERSISTED_LOGS)
        val kept = ArrayList<JsonPrimitive>(recent.size)
        var usedBytes = 2 // "[]"
        // Walk newest-to-oldest so the most recent log lines are always preserved within the byte budget
        for (i in recent.indices.reversed()) {
            val truncated = if (recent[i].length > MAX_LOG_ENTRY_CHARS) {
                recent[i].take(MAX_LOG_ENTRY_CHARS - 16) + "... [truncated]"
            } else {
                recent[i]
            }
            val prim = JsonPrimitive(truncated)
            val entryBytes = prim.toString().toByteArray(Charsets.UTF_8).size + 1
            if (usedBytes + entryBytes > MAX_PERSISTED_LOGS_BYTES && kept.isNotEmpty()) {
                break
            }
            kept.add(prim)
            usedBytes += entryBytes
        }
        kept.reverse()
        return JsonArray(kept).toString()
    }

    private fun decodeLogs(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        if (raw.startsWith("[")) {
            runCatching {
                val arr = Json.parseToJsonElement(raw) as? JsonArray
                if (arr != null) {
                    return arr.map { it.jsonPrimitive.content }
                }
            }
        }
        return raw.split("\n")
    }

    companion object {
        private const val DB_NAME = "gallery_dl_android.db"
        private const val DB_VERSION = 1
        private const val MAX_PERSISTED_LOGS = 200
        private const val MAX_LOG_ENTRY_CHARS = 2_048
        private const val MAX_PERSISTED_LOGS_BYTES = 64 * 1024 // 64 KB (well under 2 MB CursorWindow)
        private const val MAX_URL_CHARS = 8_192
        private const val MAX_ERROR_CHARS = 4_096
        private const val MAX_SHORT_TEXT_CHARS = 512
    }
}
