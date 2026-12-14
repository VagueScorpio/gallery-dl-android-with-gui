package com.gallerydl.android.data

import android.content.Context
import com.gallerydl.android.model.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class SettingsStore(context: Context) {

    // Non-sensitive toggles & network defaults (included in backup allowlist)
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    // Sensitive raw gallery-dl.conf JSON (intentionally excluded from cloud backup & device transfer)
    private val privateConfigPrefs = context.getSharedPreferences(PRIVATE_CONFIG_PREFS_NAME, Context.MODE_PRIVATE)
    val archiveFile: File = File(context.filesDir, "gallery_dl_archive.sqlite3")
    val cookiesDir: File = File(context.filesDir, "cookies").apply { mkdirs() }
    val stagingRootDir: File = File(context.filesDir, "downloads").apply { mkdirs() }

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun loadSettings(): AppSettings {
        // One-time migration: move legacy raw_config_json out of backed-up gallery_dl_settings.xml
        val legacyConfig = prefs.getString(KEY_RAW_CONFIG, null)
        if (legacyConfig != null) {
            if (!privateConfigPrefs.contains(KEY_RAW_CONFIG)) {
                privateConfigPrefs.edit().putString(KEY_RAW_CONFIG, legacyConfig).apply()
            }
            prefs.edit().remove(KEY_RAW_CONFIG).apply()
        }

        val rawConfig = privateConfigPrefs.getString(KEY_RAW_CONFIG, AppSettings.DEFAULT_CONFIG_JSON)
            ?: AppSettings.DEFAULT_CONFIG_JSON

        return AppSettings(
            exportToPublicGallery = prefs.getBoolean(KEY_EXPORT_PUBLIC, true),
            useDuplicateArchive = prefs.getBoolean(KEY_USE_ARCHIVE, true),
            autoEnqueueSharedUrls = prefs.getBoolean(KEY_AUTO_ENQUEUE_SHARE, false),
            rateLimit = sanitizeHeader(prefs.getString(KEY_RATE_LIMIT, "") ?: ""),
            retries = prefs.getInt(KEY_RETRIES, 4).coerceIn(0, 20),
            userAgent = sanitizeHeader(prefs.getString(KEY_USER_AGENT, "") ?: ""),
            rawConfigJson = rawConfig,
        )
    }

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val rawUpdated = transform(_settings.value)
        val updated = rawUpdated.copy(
            rateLimit = sanitizeHeader(rawUpdated.rateLimit),
            retries = rawUpdated.retries.coerceIn(0, 20),
            userAgent = sanitizeHeader(rawUpdated.userAgent),
        )
        prefs.edit()
            .putBoolean(KEY_EXPORT_PUBLIC, updated.exportToPublicGallery)
            .putBoolean(KEY_USE_ARCHIVE, updated.useDuplicateArchive)
            .putBoolean(KEY_AUTO_ENQUEUE_SHARE, updated.autoEnqueueSharedUrls)
            .putString(KEY_RATE_LIMIT, updated.rateLimit)
            .putInt(KEY_RETRIES, updated.retries)
            .putString(KEY_USER_AGENT, updated.userAgent)
            .remove(KEY_RAW_CONFIG)
            .apply()
        privateConfigPrefs.edit()
            .putString(KEY_RAW_CONFIG, updated.rawConfigJson)
            .apply()
        _settings.value = updated
    }

    private fun sanitizeHeader(value: String): String {
        return value.replace(CONTROL_CHARS_REGEX, "").trim()
    }

    fun clearArchive(): Boolean {
        val sidecars = listOf("", "-journal", "-wal", "-shm").map { suffix ->
            File(archiveFile.parentFile, archiveFile.name + suffix)
        }
        var ok = true
        sidecars.forEach { f ->
            if (f.exists() && !f.delete()) {
                ok = false
            }
        }
        return ok
    }

    fun archiveSizeBytes(): Long = if (archiveFile.exists()) archiveFile.length() else 0L

    companion object {
        private const val PREFS_NAME = "gallery_dl_settings"
        private const val PRIVATE_CONFIG_PREFS_NAME = "gallery_dl_config_private"
        private const val KEY_EXPORT_PUBLIC = "export_public"
        private const val KEY_USE_ARCHIVE = "use_archive"
        private const val KEY_AUTO_ENQUEUE_SHARE = "auto_enqueue_share"
        private const val KEY_RATE_LIMIT = "rate_limit"
        private const val KEY_RETRIES = "retries"
        private const val KEY_USER_AGENT = "user_agent"
        private const val KEY_RAW_CONFIG = "raw_config_json"
        private val CONTROL_CHARS_REGEX = Regex("[\\x00-\\x1F\\x7F]")
    }
}
