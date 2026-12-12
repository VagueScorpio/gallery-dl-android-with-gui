package com.gallerydl.android.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.gallerydl.android.data.GalleryRepository
import com.gallerydl.android.model.AppSettings
import com.gallerydl.android.model.ConfigValidationResult
import com.gallerydl.android.model.CookieProfile
import com.gallerydl.android.model.DownloadedMediaItem
import com.gallerydl.android.model.ProbeResult
import com.gallerydl.android.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppTab {
    DOWNLOAD,
    QUEUE,
    GALLERY,
    SETTINGS,
}

class GalleryDlViewModel(
    private val repository: GalleryRepository,
) : ViewModel() {

    val jobs = repository.jobs
    val media = repository.media
    val credentials = repository.credentials
    val cookieProfiles = repository.cookieProfiles
    val settings = repository.settings
    val engineInfo = repository.engineInfo

    private val _selectedTab = MutableStateFlow(AppTab.DOWNLOAD)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

    private val _batchInput = MutableStateFlow("")
    val batchInput: StateFlow<String> = _batchInput.asStateFlow()

    private val _probeResult = MutableStateFlow<ProbeResult?>(null)
    val probeResult: StateFlow<ProbeResult?> = _probeResult.asStateFlow()

    private val _isProbing = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = _isProbing.asStateFlow()

    private val _pendingSharedUrls = MutableStateFlow<List<String>>(emptyList())
    val pendingSharedUrls: StateFlow<List<String>> = _pendingSharedUrls.asStateFlow()

    private val _configValidation = MutableStateFlow<ConfigValidationResult?>(null)
    val configValidation: StateFlow<ConfigValidationResult?> = _configValidation.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var probeJob: Job? = null

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
    }

    fun onUrlInputChange(value: String) {
        _urlInput.value = value
        probeJob?.cancel()
        val trimmed = value.trim()
        if (trimmed.length < 8 || !trimmed.contains("://")) {
            _probeResult.value = null
            _isProbing.value = false
            return
        }
        probeJob = viewModelScope.launch {
            _isProbing.value = true
            delay(300L)
            _probeResult.value = repository.probeUrl(trimmed)
            _isProbing.value = false
        }
    }

    fun onBatchInputChange(value: String) {
        _batchInput.value = value
    }

    fun enqueueSingleUrl() {
        val raw = _urlInput.value.trim()
        val urls = Formatters.extractUrlsFromText(raw)
        if (urls.isEmpty()) {
            emitMessage("Enter a valid URL starting with http:// or https://")
            return
        }
        viewModelScope.launch {
            val count = repository.enqueueUrls(urls)
            _urlInput.value = ""
            _probeResult.value = null
            emitMessage("Queued $count download job${if (count == 1) "" else "s"}")
            _selectedTab.value = AppTab.QUEUE
        }
    }

    fun enqueueBatchInput() {
        val urls = Formatters.extractUrlsFromText(_batchInput.value)
        if (urls.isEmpty()) {
            emitMessage("No valid URLs found in batch input")
            return
        }
        viewModelScope.launch {
            val count = repository.enqueueUrls(urls)
            _batchInput.value = ""
            emitMessage("Queued $count batch URL${if (count == 1) "" else "s"}")
            _selectedTab.value = AppTab.QUEUE
        }
    }

    fun importBatchFile(context: Context, uri: Uri) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (text.isNullOrBlank()) {
                emitMessage("Could not read URLs from selected file")
                return@launch
            }
            val urls = Formatters.extractUrlsFromText(text)
            if (urls.isEmpty()) {
                emitMessage("No URLs found in the imported file")
                return@launch
            }
            _batchInput.value = urls.joinToString("\n")
            emitMessage("Loaded ${urls.size} URL(s) into batch queue — tap Enqueue Batch to start")
        }
    }

    fun handleSharedText(sharedText: String) {
        val urls = Formatters.extractUrlsFromText(sharedText)
        if (urls.isEmpty()) {
            emitMessage("No downloadable URL found in shared text")
            return
        }
        if (settings.value.autoEnqueueSharedUrls) {
            viewModelScope.launch {
                val count = repository.enqueueUrls(urls)
                emitMessage("Auto-queued $count shared URL${if (count == 1) "" else "s"}")
                _selectedTab.value = AppTab.QUEUE
            }
        } else {
            _pendingSharedUrls.value = urls
            if (urls.size == 1) {
                onUrlInputChange(urls.first())
            } else {
                _batchInput.value = urls.joinToString("\n")
            }
            _selectedTab.value = AppTab.DOWNLOAD
        }
    }

    fun enqueuePendingSharedUrls() {
        val urls = _pendingSharedUrls.value
        _pendingSharedUrls.value = emptyList()
        if (urls.isEmpty()) return
        viewModelScope.launch {
            val count = repository.enqueueUrls(urls)
            _urlInput.value = ""
            _probeResult.value = null
            emitMessage("Queued $count shared URL${if (count == 1) "" else "s"}")
            _selectedTab.value = AppTab.QUEUE
        }
    }

    fun dismissPendingSharedUrls() {
        _pendingSharedUrls.value = emptyList()
    }

    // ---- Queue actions ----

    fun pauseJob(jobId: String) = repository.pauseJob(jobId)
    fun resumeJob(jobId: String) = repository.resumeJob(jobId)
    fun cancelJob(jobId: String) = repository.cancelJob(jobId)
    fun retryJob(jobId: String) = repository.retryJob(jobId)
    fun deleteJob(jobId: String) = repository.deleteJob(jobId)
    fun clearFinishedJobs() {
        repository.clearFinishedJobs()
        emitMessage("Cleared finished jobs from history")
    }

    // ---- Media actions ----

    fun deleteMedia(item: DownloadedMediaItem) {
        repository.deleteMedia(item, deleteLocalFile = true)
        emitMessage("Deleted ${item.fileName}")
    }

    // ---- Credentials ----

    fun saveCredential(site: String, username: String, password: String) {
        if (site.isBlank()) {
            emitMessage("Enter a site name (e.g. pixiv, deviantart, danbooru)")
            return
        }
        repository.saveCredential(site, username, password)
        emitMessage("Saved login for ${site.trim().lowercase()}")
    }

    fun deleteCredential(site: String) {
        repository.deleteCredential(site)
        emitMessage("Removed login for $site")
    }

    // ---- Cookies ----

    fun importCookieFile(context: Context, uri: Uri) {
        viewModelScope.launch {
            val displayName = resolveDisplayName(context, uri) ?: "cookies.txt"
            val profile = repository.importCookieFromUri(uri, displayName)
            if (profile != null) {
                emitMessage("Imported ${profile.name} (${profile.cookieCount} cookies, ${profile.domainCount} domains)")
            } else {
                emitMessage("Failed to import cookies file")
            }
        }
    }

    fun importPastedCookies(name: String, rawText: String) {
        if (rawText.isBlank()) {
            emitMessage("Paste Netscape cookies.txt content first")
            return
        }
        viewModelScope.launch {
            val profile = repository.importCookieText(name, rawText, activate = true)
            emitMessage("Saved ${profile.name} (${profile.cookieCount} cookies)")
        }
    }

    fun setActiveCookieProfile(profileId: String?) = repository.setActiveCookieProfile(profileId)

    fun deleteCookieProfile(profile: CookieProfile) {
        repository.deleteCookieProfile(profile)
        emitMessage("Deleted cookie profile ${profile.name}")
    }

    // ---- Settings & Config ----

    fun updateSettings(transform: (AppSettings) -> AppSettings) = repository.updateSettings(transform)

    fun validateAndFormatConfig(rawJson: String, onFormatted: (String) -> Unit) {
        viewModelScope.launch {
            val res = repository.validateConfig(rawJson)
            _configValidation.value = res
            if (res.valid) {
                if (res.formatted.isNotBlank()) onFormatted(res.formatted)
                emitMessage("Valid gallery-dl.conf JSON")
            } else {
                emitMessage("Invalid JSON: ${res.error}")
            }
        }
    }

    fun saveRawConfig(rawJson: String) {
        viewModelScope.launch {
            val res = repository.validateConfig(rawJson)
            _configValidation.value = res
            if (!res.valid) {
                emitMessage("Fix JSON error before saving: ${res.error}")
                return@launch
            }
            val finalJson = res.formatted.ifBlank { rawJson }
            repository.updateSettings { it.copy(rawConfigJson = finalJson) }
            emitMessage("Saved gallery-dl.conf")
        }
    }

    fun resetRawConfig(): String {
        val defaultJson = AppSettings.DEFAULT_CONFIG_JSON
        repository.updateSettings { it.copy(rawConfigJson = defaultJson) }
        _configValidation.value = ConfigValidationResult(valid = true, formatted = defaultJson)
        emitMessage("Reset gallery-dl.conf to defaults")
        return defaultJson
    }

    fun clearDuplicateArchive() {
        val ok = repository.clearDuplicateArchive()
        emitMessage(if (ok) "Cleared duplicate download archive" else "Could not clear archive")
    }

    fun archiveSizeBytes(): Long = repository.settingsStore.archiveSizeBytes()

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun emitMessage(message: String) {
        _messages.tryEmit(message)
    }

    class Factory(private val repository: GalleryRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return GalleryDlViewModel(repository) as T
        }
    }
}
