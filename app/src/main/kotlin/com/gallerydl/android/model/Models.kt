package com.gallerydl.android.model

import kotlinx.serialization.Serializable

enum class JobStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
    ;

    val isActive: Boolean
        get() = this == QUEUED || this == RUNNING || this == PAUSED

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED || this == CANCELLED
}

data class DownloadJobItem(
    val id: String,
    val url: String,
    val category: String = "",
    val subcategory: String = "",
    val status: JobStatus = JobStatus.QUEUED,
    val downloadedCount: Int = 0,
    val skippedCount: Int = 0,
    val failedCount: Int = 0,
    val currentFile: String = "",
    val bytesDownloaded: Long = 0L,
    val bytesTotal: Long = -1L,
    val bytesPerSecond: Long = 0L,
    val errorMessage: String = "",
    val logs: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

data class DownloadedMediaItem(
    val id: String,
    val jobId: String,
    val filePath: String,
    val publicUri: String = "",
    val fileName: String,
    val category: String,
    val mimeType: String,
    val fileSize: Long,
    val sourceUrl: String,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val isImage: Boolean get() = mimeType.startsWith("image/")
    val isVideo: Boolean get() = mimeType.startsWith("video/")
}

@Serializable
data class SiteCredential(
    val site: String,
    val username: String,
    val password: String,
)

data class CookieProfile(
    val id: String,
    val name: String,
    val filePath: String,
    val domainCount: Int,
    val cookieCount: Int,
    val isActive: Boolean,
    val updatedAt: Long = System.currentTimeMillis(),
)

data class EngineInfo(
    val galleryDlVersion: String = "loading...",
    val pythonVersion: String = "",
    val extractorCount: Int = 0,
    val extractors: List<String> = emptyList(),
)

data class ProbeResult(
    val supported: Boolean = false,
    val category: String = "",
    val subcategory: String = "",
    val extractor: String = "",
    val error: String = "",
)

data class ConfigValidationResult(
    val valid: Boolean,
    val formatted: String = "",
    val error: String = "",
)

data class JobExecutionResult(
    val status: JobStatus,
    val error: String = "",
    val category: String = "",
    val downloaded: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val files: List<String> = emptyList(),
)

data class AppSettings(
    val exportToPublicGallery: Boolean = true,
    val useDuplicateArchive: Boolean = true,
    val autoEnqueueSharedUrls: Boolean = false,
    val rateLimit: String = "",
    val retries: Int = 4,
    val userAgent: String = "",
    val rawConfigJson: String = DEFAULT_CONFIG_JSON,
) {
    companion object {
        val DEFAULT_CONFIG_JSON = """
            {
              "extractor": {
                "filename": "{filename}.{extension}",
                "sleep-request": 0.5
              },
              "downloader": {
                "part": true,
                "retries": 4
              }
            }
        """.trimIndent()
    }
}
