package com.gallerydl.android.data

import android.content.Context
import android.net.Uri
import com.gallerydl.android.engine.GalleryDlEngine
import com.gallerydl.android.model.AppSettings
import com.gallerydl.android.model.ConfigValidationResult
import com.gallerydl.android.model.CookieProfile
import com.gallerydl.android.model.DownloadJobItem
import com.gallerydl.android.model.DownloadedMediaItem
import com.gallerydl.android.model.EngineInfo
import com.gallerydl.android.model.JobStatus
import com.gallerydl.android.model.ProbeResult
import com.gallerydl.android.model.SiteCredential
import com.gallerydl.android.service.DownloadQueueService
import com.gallerydl.android.storage.MediaStoreExporter
import com.gallerydl.android.util.FileTooLargeException
import com.gallerydl.android.util.Formatters
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class GalleryRepository(
    private val context: Context,
    private val db: GalleryDlDatabase,
    val settingsStore: SettingsStore,
    val engine: GalleryDlEngine,
    val exporter: MediaStoreExporter,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobControlMutex = Mutex()

    private val _jobs = MutableStateFlow<List<DownloadJobItem>>(emptyList())
    val jobs: StateFlow<List<DownloadJobItem>> = _jobs.asStateFlow()

    private val _media = MutableStateFlow<List<DownloadedMediaItem>>(emptyList())
    val media: StateFlow<List<DownloadedMediaItem>> = _media.asStateFlow()

    private val _credentials = MutableStateFlow<List<SiteCredential>>(emptyList())
    val credentials: StateFlow<List<SiteCredential>> = _credentials.asStateFlow()

    private val _cookieProfiles = MutableStateFlow<List<CookieProfile>>(emptyList())
    val cookieProfiles: StateFlow<List<CookieProfile>> = _cookieProfiles.asStateFlow()

    private val _engineInfo = MutableStateFlow(EngineInfo())
    val engineInfo: StateFlow<EngineInfo> = _engineInfo.asStateFlow()

    val settings: StateFlow<AppSettings> = settingsStore.settings

    private val initialized = CompletableDeferred<Unit>()

    init {
        scope.launch {
            try {
                db.resetInterruptedJobsToQueued()
                reloadAll()
            } finally {
                initialized.complete(Unit)
            }
            if (getNextQueuedJob() != null) {
                DownloadQueueService.startQueue(context)
            }
            loadEngineInfo()
        }
    }

    private fun reloadAll() {
        _jobs.value = db.getAllJobs()
        _media.value = db.getAllMedia().filter { File(it.filePath).exists() || it.publicUri.isNotBlank() }
        _credentials.value = db.getAllCredentials()
        _cookieProfiles.value = db.getAllCookieProfiles()
    }

    private fun loadEngineInfo() {
        runCatching { engine.getEngineInfo() }
            .onSuccess { _engineInfo.value = it }
            .onFailure {
                _engineInfo.value = EngineInfo(galleryDlVersion = "Error: ${it.message}")
            }
    }

    private fun isPathInsideStaging(file: File): Boolean {
        return runCatching {
            val rootCanonical = settingsStore.stagingRootDir.canonicalPath
            val fileCanonical = file.canonicalPath
            fileCanonical.startsWith(rootCanonical + File.separator)
        }.getOrDefault(false)
    }

    fun activeCookiesPath(): String? {
        return _cookieProfiles.value.firstOrNull { it.isActive }?.filePath?.takeIf { File(it).isFile }
    }

    suspend fun probeUrl(url: String): ProbeResult = withContext(Dispatchers.IO) {
        runCatching {
            engine.probeUrl(
                url = url,
                configJson = settings.value.rawConfigJson,
                cookiesPath = activeCookiesPath(),
            )
        }.getOrElse {
            ProbeResult(supported = false, error = it.message ?: "Probe failed")
        }
    }

    suspend fun validateConfig(rawJson: String): ConfigValidationResult = withContext(Dispatchers.IO) {
        runCatching { engine.validateConfigJson(rawJson) }
            .getOrElse { ConfigValidationResult(valid = false, error = it.message ?: "Validation failed") }
    }

    suspend fun enqueueUrls(urls: List<String>): Int = withContext(Dispatchers.IO) {
        initialized.await()
        val cleaned = urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(Formatters.MAX_EXTRACTED_URLS)
        if (cleaned.isEmpty()) return@withContext 0

        val probes = runCatching {
            engine.probeUrls(cleaned, settings.value.rawConfigJson)
        }.getOrDefault(emptyMap())

        val now = System.currentTimeMillis()
        val newJobs = cleaned.mapIndexed { idx, url ->
            val probe = probes[url]
            DownloadJobItem(
                id = UUID.randomUUID().toString(),
                url = url,
                category = probe?.category ?: "",
                subcategory = probe?.subcategory ?: "",
                status = JobStatus.QUEUED,
                createdAt = now + idx,
                updatedAt = now + idx,
            )
        }
        db.upsertJobs(newJobs)
        // Merge into in-memory StateFlow so live progress fields of any RUNNING job are preserved
        _jobs.update { current ->
            (newJobs.reversed() + current).sortedByDescending { it.createdAt }
        }
        DownloadQueueService.startQueue(context)
        newJobs.size
    }

    fun getNextQueuedJob(): DownloadJobItem? {
        return _jobs.value
            .filter { it.status == JobStatus.QUEUED }
            .minByOrNull { it.createdAt }
    }

    fun updateJobInMemoryAndDb(
        jobId: String,
        persist: Boolean = true,
        transform: (DownloadJobItem) -> DownloadJobItem,
    ): DownloadJobItem? {
        var updatedItem: DownloadJobItem? = null
        _jobs.update { current ->
            current.map { item ->
                if (item.id == jobId) {
                    transform(item).also { updatedItem = it }
                } else {
                    item
                }
            }
        }
        if (persist) {
            updatedItem?.let { db.upsertJob(it) }
        }
        return updatedItem
    }

    fun recordDownloadedFile(job: DownloadJobItem, filePath: String, category: String): DownloadedMediaItem? {
        // Ignore late callbacks if the job was deleted while finishing
        if (_jobs.value.none { it.id == job.id }) return null
        val file = File(filePath)
        if (!file.exists() || !file.isFile || !isPathInsideStaging(file)) return null
        val mimeType = exporter.detectMimeType(file)
        val resolvedCategory = category.ifBlank { job.category.ifBlank { "general" } }
        val publicUri = if (settings.value.exportToPublicGallery) {
            exporter.exportToPublicStorage(file, resolvedCategory)
        } else {
            ""
        }
        val mediaItem = DownloadedMediaItem(
            id = UUID.randomUUID().toString(),
            jobId = job.id,
            filePath = file.absolutePath,
            publicUri = publicUri,
            fileName = file.name,
            category = resolvedCategory,
            mimeType = mimeType,
            fileSize = file.length(),
            sourceUrl = job.url,
            createdAt = System.currentTimeMillis(),
        )
        db.insertMedia(mediaItem)
        _media.update { current ->
            listOf(mediaItem) + current.filterNot { it.filePath == mediaItem.filePath }
        }
        return mediaItem
    }

    fun cleanupStagingIfJobDeleted(jobId: String) {
        if (_jobs.value.none { it.id == jobId } && !db.hasMediaForJob(jobId)) {
            runCatching { File(settingsStore.stagingRootDir, jobId).deleteRecursively() }
        }
    }

    fun pauseJob(jobId: String, onUpdated: (() -> Unit)? = null) {
        scope.launch {
            jobControlMutex.withLock {
                val target = _jobs.value.firstOrNull { it.id == jobId } ?: return@withLock
                if (target.status == JobStatus.RUNNING) {
                    engine.pauseJob(jobId)
                    updateJobInMemoryAndDb(jobId, persist = true) {
                        it.copy(
                            status = JobStatus.PAUSED,
                            bytesPerSecond = 0L,
                            updatedAt = System.currentTimeMillis(),
                            logs = (it.logs + "[app] Paused by user").takeLast(200),
                        )
                    }
                    onUpdated?.invoke()
                }
            }
        }
    }

    fun resumeJob(jobId: String, onUpdated: (() -> Unit)? = null) {
        scope.launch {
            var shouldRetry = false
            jobControlMutex.withLock {
                val target = _jobs.value.firstOrNull { it.id == jobId } ?: return@withLock
                when (target.status) {
                    JobStatus.PAUSED -> {
                        val resumedInPython = engine.resumeJob(jobId)
                        updateJobInMemoryAndDb(jobId, persist = true) {
                            it.copy(
                                status = if (resumedInPython) JobStatus.RUNNING else JobStatus.QUEUED,
                                updatedAt = System.currentTimeMillis(),
                                logs = (it.logs + "[app] Resumed").takeLast(200),
                            )
                        }
                        onUpdated?.invoke()
                        if (!resumedInPython) {
                            DownloadQueueService.startQueue(context)
                        }
                    }
                    JobStatus.FAILED, JobStatus.CANCELLED -> shouldRetry = true
                    else -> Unit
                }
            }
            if (shouldRetry) {
                retryJob(jobId)
            }
        }
    }

    fun cancelJob(jobId: String) {
        scope.launch {
            jobControlMutex.withLock {
                val target = _jobs.value.firstOrNull { it.id == jobId } ?: return@withLock
                if (!target.status.isActive) return@withLock
                if (target.status == JobStatus.RUNNING || target.status == JobStatus.PAUSED) {
                    engine.cancelJob(jobId)
                }
                updateJobInMemoryAndDb(jobId, persist = true) {
                    it.copy(
                        status = JobStatus.CANCELLED,
                        bytesPerSecond = 0L,
                        updatedAt = System.currentTimeMillis(),
                        logs = (it.logs + "[app] Cancelled by user").takeLast(200),
                    )
                }
            }
        }
    }

    fun retryJob(jobId: String) {
        scope.launch {
            jobControlMutex.withLock {
                val target = _jobs.value.firstOrNull { it.id == jobId } ?: return@withLock
                if (!target.status.isTerminal) return@withLock
                updateJobInMemoryAndDb(jobId, persist = true) {
                    it.copy(
                        status = JobStatus.QUEUED,
                        downloadedCount = 0,
                        skippedCount = 0,
                        failedCount = 0,
                        currentFile = "",
                        errorMessage = "",
                        bytesDownloaded = 0L,
                        bytesTotal = -1L,
                        bytesPerSecond = 0L,
                        updatedAt = System.currentTimeMillis(),
                        logs = (it.logs + "[app] Re-queued for retry").takeLast(200),
                    )
                }
                if (!DownloadQueueService.startQueue(context)) {
                    updateJobInMemoryAndDb(jobId, persist = true) {
                        it.copy(
                            logs = (it.logs + "[warn] Background service start restricted by OS — keep app open or retry").takeLast(200),
                        )
                    }
                }
            }
        }
    }

    fun deleteJob(jobId: String) {
        scope.launch {
            jobControlMutex.withLock {
                val target = _jobs.value.firstOrNull { it.id == jobId }
                val wasActiveInPython = target?.status == JobStatus.RUNNING || target?.status == JobStatus.PAUSED
                if (wasActiveInPython) {
                    engine.cancelJob(jobId)
                }
                db.deleteJob(jobId)
                _jobs.update { current -> current.filterNot { it.id == jobId } }
                // Defer staging cleanup for active jobs until executeSingleJob finishes in finally
                if (!wasActiveInPython && !db.hasMediaForJob(jobId)) {
                    runCatching { File(settingsStore.stagingRootDir, jobId).deleteRecursively() }
                }
            }
        }
    }

    fun clearFinishedJobs() {
        scope.launch {
            jobControlMutex.withLock {
                val finishedIds = _jobs.value.filter { it.status.isTerminal }.map { it.id }
                db.clearFinishedJobs()
                finishedIds.forEach { jobId ->
                    if (!db.hasMediaForJob(jobId)) {
                        runCatching { File(settingsStore.stagingRootDir, jobId).deleteRecursively() }
                    }
                }
                _jobs.update { current -> current.filter { it.status.isActive } }
            }
        }
    }

    // ---- Media management ----

    fun deleteMedia(item: DownloadedMediaItem, deleteLocalFile: Boolean = true) {
        scope.launch {
            if (deleteLocalFile) {
                val file = File(item.filePath)
                if (isPathInsideStaging(file)) {
                    runCatching { file.delete() }
                }
            }
            db.deleteMedia(item.id)
            _media.update { current -> current.filterNot { it.id == item.id } }
        }
    }

    // ---- Credentials ----

    suspend fun saveCredential(site: String, username: String, password: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            val normalized = site.trim().lowercase()
            if (!Formatters.isValidCredentialSiteName(normalized)) {
                return@withContext Result.failure(
                    IllegalArgumentException("Invalid or reserved site name '$site'")
                )
            }
            runCatching {
                db.upsertCredential(SiteCredential(normalized, username.trim(), password))
                _credentials.value = db.getAllCredentials()
            }
        }

    fun deleteCredential(site: String) {
        scope.launch {
            db.deleteCredential(site)
            _credentials.value = db.getAllCredentials()
        }
    }

    // ---- Cookies ----

    suspend fun importCookieText(name: String, rawText: String, activate: Boolean = true): CookieProfile =
        withContext(Dispatchers.IO) {
            if (rawText.toByteArray(Charsets.UTF_8).size > Formatters.MAX_COOKIE_FILE_BYTES) {
                throw FileTooLargeException(
                    "Cookies content exceeds maximum size (${Formatters.formatBytes(Formatters.MAX_COOKIE_FILE_BYTES.toLong())})"
                )
            }
            val id = UUID.randomUUID().toString()
            val safeName = name.trim().ifBlank { "cookies_${System.currentTimeMillis()}.txt" }
            val destFile = File(settingsStore.cookiesDir, "${id}.txt")
            destFile.writeText(rawText)
            val stats = Formatters.analyzeNetscapeCookies(rawText)
            val profile = CookieProfile(
                id = id,
                name = safeName,
                filePath = destFile.absolutePath,
                domainCount = stats.domainCount,
                cookieCount = stats.cookieCount,
                isActive = activate,
                updatedAt = System.currentTimeMillis(),
            )
            db.upsertCookieProfile(profile)
            _cookieProfiles.value = db.getAllCookieProfiles()
            profile
        }

    suspend fun importCookieFromUri(uri: Uri, displayName: String): CookieProfile? =
        withContext(Dispatchers.IO) {
            val text = context.contentResolver.openInputStream(uri)?.use { stream ->
                Formatters.readBoundedText(stream, Formatters.MAX_COOKIE_FILE_BYTES)
            } ?: return@withContext null
            importCookieText(displayName, text, activate = true)
        }

    fun setActiveCookieProfile(profileId: String?) {
        scope.launch {
            db.setActiveCookieProfile(profileId)
            _cookieProfiles.value = db.getAllCookieProfiles()
        }
    }

    fun deleteCookieProfile(profile: CookieProfile) {
        scope.launch {
            runCatching { File(profile.filePath).delete() }
            db.deleteCookieProfile(profile.id)
            _cookieProfiles.value = db.getAllCookieProfiles()
        }
    }

    // ---- Settings ----

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settingsStore.update(transform)
    }

    fun clearDuplicateArchive(): Boolean = settingsStore.clearArchive()
}
