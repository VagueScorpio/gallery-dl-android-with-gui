package com.gallerydl.android.engine

import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.gallerydl.android.model.ConfigValidationResult
import com.gallerydl.android.model.EngineInfo
import com.gallerydl.android.model.JobExecutionResult
import com.gallerydl.android.model.JobStatus
import com.gallerydl.android.model.ProbeResult
import com.gallerydl.android.model.SiteCredential
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Callback interface invoked from Python (`android_bridge.py`) via Chaquopy.
 * Methods must remain public so Chaquopy's Java proxy can call them directly.
 */
interface DownloadProgressListener {
    fun onExtractorMatched(category: String, subcategory: String)
    fun onFileStart(filePath: String)
    fun onFileProgress(bytesTotal: Long, bytesDownloaded: Long, bytesPerSecond: Long)
    fun onFileSuccess(filePath: String, category: String, totalDownloaded: Int)
    fun onFileSkip(filePath: String, totalSkipped: Int)
    fun onLog(level: String, message: String)
}

class GalleryDlEngine {

    private val json = Json { ignoreUnknownKeys = true }

    private fun bridge(): PyObject = Python.getInstance().getModule("android_bridge")

    fun getEngineInfo(): EngineInfo {
        val raw = bridge().callAttr("get_engine_info").toString()
        val obj = json.parseToJsonElement(raw) as JsonObject
        val extractors = obj["extractors"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
        return EngineInfo(
            galleryDlVersion = obj["gallery_dl_version"]?.jsonPrimitive?.content ?: "unknown",
            pythonVersion = obj["python_version"]?.jsonPrimitive?.content ?: "",
            extractorCount = obj["extractor_count"]?.jsonPrimitive?.intOrNull ?: extractors.size,
            extractors = extractors,
        )
    }

    fun probeUrl(
        url: String,
        configJson: String?,
        cookiesPath: String?,
        credentials: List<SiteCredential>,
    ): ProbeResult {
        val raw = bridge().callAttr(
            "probe_url",
            url,
            configJson,
            cookiesPath,
            encodeCredentials(credentials),
        ).toString()
        val obj = json.parseToJsonElement(raw) as JsonObject
        return ProbeResult(
            supported = obj["supported"]?.jsonPrimitive?.booleanOrNull ?: false,
            category = obj["category"]?.jsonPrimitive?.content ?: "",
            subcategory = obj["subcategory"]?.jsonPrimitive?.content ?: "",
            extractor = obj["extractor"]?.jsonPrimitive?.content ?: "",
            error = obj["error"]?.jsonPrimitive?.content ?: "",
        )
    }

    fun parseBatchText(rawText: String): List<String> {
        val raw = bridge().callAttr("parse_batch_text", rawText).toString()
        return json.parseToJsonElement(raw).jsonArray.map { it.jsonPrimitive.content }
    }

    fun validateConfigJson(rawJson: String): ConfigValidationResult {
        val raw = bridge().callAttr("validate_config_json", rawJson).toString()
        val obj = json.parseToJsonElement(raw) as JsonObject
        return ConfigValidationResult(
            valid = obj["valid"]?.jsonPrimitive?.booleanOrNull ?: false,
            formatted = obj["formatted"]?.jsonPrimitive?.content ?: "",
            error = obj["error"]?.jsonPrimitive?.content ?: "",
        )
    }

    fun runDownloadJob(
        jobId: String,
        url: String,
        stagingDir: String,
        archivePath: String?,
        configJson: String?,
        cookiesPath: String?,
        credentials: List<SiteCredential>,
        rateLimit: String?,
        retries: Int,
        userAgent: String?,
        listener: DownloadProgressListener,
    ): JobExecutionResult {
        val raw = bridge().callAttr(
            "run_download_job",
            jobId,
            url,
            stagingDir,
            archivePath,
            configJson,
            cookiesPath,
            encodeCredentials(credentials),
            rateLimit,
            retries,
            userAgent,
            listener,
        ).toString()
        val obj = json.parseToJsonElement(raw) as JsonObject
        val statusStr = obj["status"]?.jsonPrimitive?.content ?: "FAILED"
        val status = runCatching { JobStatus.valueOf(statusStr) }.getOrDefault(JobStatus.FAILED)
        val files = obj["files"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
        return JobExecutionResult(
            status = status,
            error = obj["error"]?.jsonPrimitive?.content ?: "",
            category = obj["category"]?.jsonPrimitive?.content ?: "",
            downloaded = obj["downloaded"]?.jsonPrimitive?.intOrNull ?: 0,
            skipped = obj["skipped"]?.jsonPrimitive?.intOrNull ?: 0,
            failed = obj["failed"]?.jsonPrimitive?.intOrNull ?: 0,
            files = files,
        )
    }

    fun pauseJob(jobId: String): Boolean {
        return runCatching { bridge().callAttr("pause_job", jobId).toBoolean() }.getOrDefault(false)
    }

    fun resumeJob(jobId: String): Boolean {
        return runCatching { bridge().callAttr("resume_job", jobId).toBoolean() }.getOrDefault(false)
    }

    fun cancelJob(jobId: String): Boolean {
        return runCatching { bridge().callAttr("cancel_job", jobId).toBoolean() }.getOrDefault(false)
    }

    private fun encodeCredentials(credentials: List<SiteCredential>): String {
        if (credentials.isEmpty()) return "{}"
        val obj = buildJsonObject {
            credentials.forEach { cred ->
                if (cred.site.isNotBlank()) {
                    putJsonObject(cred.site.trim().lowercase()) {
                        put("username", cred.username)
                        put("password", cred.password)
                    }
                }
            }
        }
        return obj.toString()
    }
}
