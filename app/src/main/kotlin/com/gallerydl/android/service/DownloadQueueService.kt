package com.gallerydl.android.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.gallerydl.android.GalleryDlApplication
import com.gallerydl.android.MainActivity
import com.gallerydl.android.engine.DownloadProgressListener
import com.gallerydl.android.model.DownloadJobItem
import com.gallerydl.android.model.JobStatus
import com.gallerydl.android.util.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class DownloadQueueService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueLock = Any()
    private val wakeLockGuard = Any()
    private var workerJob: Job? = null
    private val currentJobId = AtomicReference<String?>(null)
    private val timedOutBySystem = AtomicBoolean(false)
    private val lastStartId = AtomicInteger(-1)
    private var wakeLock: PowerManager.WakeLock? = null

    private val repo get() = (application as GalleryDlApplication).container.repository
    private val notificationManager by lazy {
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId.set(startId)

        when (intent?.action) {
            ACTION_PAUSE -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID) ?: currentJobId.get()
                if (id != null) {
                    repo.pauseJob(id) { refreshNotificationForJob(id) }
                }
            }
            ACTION_RESUME -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID) ?: currentJobId.get()
                if (id != null) {
                    repo.resumeJob(id) { refreshNotificationForJob(id) }
                }
            }
            ACTION_CANCEL -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID) ?: currentJobId.get()
                if (id != null) {
                    repo.cancelJob(id)
                }
            }
            else -> {
                ensureForeground()
                startQueueProcessorIfNeeded()
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Required on Android 15+ (API 35+, Pixel & Samsung One UI 7+) for dataSync foreground
     * services: cancel Python immediately so _config_lock is released, re-queue the job, and stop.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service reached OS dataSync timeout; cancelling worker and stopping gracefully")
        timedOutBySystem.set(true)
        currentJobId.get()?.let { id ->
            repo.engine.cancelJob(id)
            repo.updateJobInMemoryAndDb(id, persist = true) {
                it.copy(
                    status = JobStatus.QUEUED,
                    bytesPerSecond = 0L,
                    updatedAt = System.currentTimeMillis(),
                    logs = (it.logs + "[app] Paused by Android background time limit — tap Retry/Resume to continue").takeLast(200),
                )
            }
        }
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun ensureForeground() {
        val notification = buildProgressNotification(
            title = "GalleryDL Queue",
            content = "Preparing download queue...",
            jobId = null,
            isPaused = false,
            progressPercent = -1,
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID_PROGRESS,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            } else {
                startForeground(NOTIFICATION_ID_PROGRESS, notification)
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed to enter foreground state", err)
        }
    }

    private fun acquireWakeLock() {
        synchronized(wakeLockGuard) {
            runCatching {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                if (wakeLock == null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GalleryDL::DownloadQueue")
                        .apply { setReferenceCounted(false) }
                }
                // Safe 30-minute rolling timeout refreshed per file so WakeLock never expires mid-gallery or leaks
                wakeLock?.acquire(30L * 60L * 1000L)
            }
        }
    }

    private fun releaseWakeLock() {
        synchronized(wakeLockGuard) {
            runCatching {
                if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
            }
        }
    }

    private fun startQueueProcessorIfNeeded() {
        synchronized(queueLock) {
            if (workerJob?.isActive == true) return
            workerJob = serviceScope.launch {
                var completedJobsInRun = 0
                var totalDownloadedFiles = 0

                try {
                    while (true) {
                        val nextJob = repo.getNextQueuedJob()
                        if (nextJob == null) {
                            val shouldStop = synchronized(queueLock) {
                                val idToStop = lastStartId.get()
                                if (repo.getNextQueuedJob() != null) {
                                    false
                                } else {
                                    workerJob = null
                                    if (completedJobsInRun > 0) {
                                        postSummaryNotification(completedJobsInRun, totalDownloadedFiles)
                                    }
                                    stopForeground(STOP_FOREGROUND_REMOVE)
                                    if (idToStop >= 0) stopSelf(idToStop) else stopSelf()
                                    true
                                }
                            }
                            if (shouldStop) break else continue
                        }
                        currentJobId.set(nextJob.id)
                        acquireWakeLock()
                        val downloaded = try {
                            executeSingleJob(nextJob)
                        } finally {
                            releaseWakeLock()
                        }
                        totalDownloadedFiles += downloaded
                        completedJobsInRun++
                        currentJobId.set(null)
                    }
                } finally {
                    synchronized(queueLock) {
                        if (workerJob === coroutineContext[Job]) {
                            workerJob = null
                        }
                    }
                    releaseWakeLock()
                }
            }
        }
    }

    private fun executeSingleJob(initialJob: DownloadJobItem): Int {
        val jobId = initialJob.id
        var runningJob = repo.updateJobInMemoryAndDb(jobId, persist = true) {
            it.copy(
                status = JobStatus.RUNNING,
                errorMessage = "",
                updatedAt = System.currentTimeMillis(),
                logs = (it.logs + "[app] Starting download: ${it.url}").takeLast(200),
            )
        } ?: initialJob

        updateNotification(runningJob)

        val settings = repo.settings.value
        val stagingDir = File(repo.settingsStore.stagingRootDir, jobId).apply { mkdirs() }
        val archivePath = if (settings.useDuplicateArchive) {
            repo.settingsStore.archiveFile.absolutePath
        } else {
            null
        }

        var lastNotifyMs = 0L

        val listener = object : DownloadProgressListener {
            override fun onExtractorMatched(category: String, subcategory: String) {
                runningJob = repo.updateJobInMemoryAndDb(jobId, persist = true) {
                    it.copy(
                        category = category,
                        subcategory = subcategory,
                        updatedAt = System.currentTimeMillis(),
                    )
                } ?: runningJob
                updateNotification(runningJob)
            }

            override fun onFileStart(filePath: String) {
                acquireWakeLock()
                val fileName = File(filePath).name
                runningJob = repo.updateJobInMemoryAndDb(jobId, persist = false) {
                    it.copy(
                        currentFile = fileName,
                        bytesDownloaded = 0L,
                        bytesTotal = -1L,
                        updatedAt = System.currentTimeMillis(),
                    )
                } ?: runningJob
                val now = System.currentTimeMillis()
                if (now - lastNotifyMs >= 500L) {
                    lastNotifyMs = now
                    updateNotification(runningJob)
                }
            }

            override fun onFileProgress(bytesTotal: Long, bytesDownloaded: Long, bytesPerSecond: Long) {
                runningJob = repo.updateJobInMemoryAndDb(jobId, persist = false) {
                    it.copy(
                        bytesTotal = bytesTotal,
                        bytesDownloaded = bytesDownloaded,
                        bytesPerSecond = bytesPerSecond,
                        updatedAt = System.currentTimeMillis(),
                    )
                } ?: runningJob
                val now = System.currentTimeMillis()
                if (now - lastNotifyMs >= 650L) {
                    lastNotifyMs = now
                    updateNotification(runningJob)
                }
            }

            override fun onFileSuccess(filePath: String, category: String, totalDownloaded: Int) {
                acquireWakeLock()
                repo.recordDownloadedFile(runningJob, filePath, category)
                val fileName = File(filePath).name
                runningJob = repo.updateJobInMemoryAndDb(jobId, persist = true) {
                    it.copy(
                        category = category.ifBlank { it.category },
                        downloadedCount = totalDownloaded,
                        currentFile = fileName,
                        bytesDownloaded = 0L,
                        bytesTotal = -1L,
                        updatedAt = System.currentTimeMillis(),
                        logs = (it.logs + "[ok] $fileName").takeLast(200),
                    )
                } ?: runningJob
                updateNotification(runningJob)
            }

            override fun onFileSkip(filePath: String, totalSkipped: Int) {
                val fileName = File(filePath).name
                runningJob = repo.updateJobInMemoryAndDb(jobId, persist = true) {
                    it.copy(
                        skippedCount = totalSkipped,
                        currentFile = fileName,
                        updatedAt = System.currentTimeMillis(),
                        logs = (it.logs + "[skip] $fileName").takeLast(200),
                    )
                } ?: runningJob
            }

            override fun onLog(level: String, message: String) {
                val bounded = if (message.length > MAX_LOG_ENTRY_CHARS) {
                    message.take(MAX_LOG_ENTRY_CHARS - 16) + "... [truncated]"
                } else {
                    message
                }
                runningJob = repo.updateJobInMemoryAndDb(jobId, persist = false) {
                    it.copy(
                        logs = (it.logs + "[$level] $bounded").takeLast(200),
                        updatedAt = System.currentTimeMillis(),
                    )
                } ?: runningJob
            }
        }

        return try {
            val result = repo.engine.runDownloadJob(
                jobId = jobId,
                url = initialJob.url,
                stagingDir = stagingDir.absolutePath,
                archivePath = archivePath,
                configJson = settings.rawConfigJson,
                cookiesPath = repo.activeCookiesPath(),
                credentials = repo.credentials.value,
                rateLimit = settings.rateLimit.ifBlank { null },
                retries = settings.retries,
                userAgent = settings.userAgent.ifBlank { null },
                listener = listener,
            )

            val timedOut = timedOutBySystem.getAndSet(false)
            val finalStatus = if (timedOut && result.status == JobStatus.CANCELLED) {
                JobStatus.QUEUED
            } else {
                result.status
            }
            val finalLog = when (finalStatus) {
                JobStatus.COMPLETED -> "[done] Downloaded ${result.downloaded}, skipped ${result.skipped}"
                JobStatus.QUEUED -> "[app] Re-queued after Android background service timeout"
                JobStatus.CANCELLED -> "[cancelled] Stopped after ${result.downloaded} file(s)"
                else -> "[error] ${result.error.ifBlank { "Download failed" }}"
            }

            repo.updateJobInMemoryAndDb(jobId, persist = true) {
                it.copy(
                    category = result.category.ifBlank { it.category },
                    status = finalStatus,
                    downloadedCount = maxOf(it.downloadedCount, result.downloaded),
                    skippedCount = maxOf(it.skippedCount, result.skipped),
                    failedCount = result.failed,
                    bytesPerSecond = 0L,
                    bytesDownloaded = 0L,
                    bytesTotal = -1L,
                    errorMessage = result.error,
                    updatedAt = System.currentTimeMillis(),
                    logs = (it.logs + finalLog).takeLast(200),
                )
            }
            result.downloaded
        } finally {
            repo.cleanupStagingIfJobDeleted(jobId)
        }
    }

    private fun refreshNotificationForJob(jobId: String) {
        val job = repo.jobs.value.firstOrNull { it.id == jobId } ?: return
        updateNotification(job)
    }

    private fun updateNotification(job: DownloadJobItem) {
        val siteLabel = job.category.ifBlank { "Gallery" }
        val statusPrefix = if (job.status == JobStatus.PAUSED) "Paused · " else ""
        val title = "$statusPrefix$siteLabel (${job.downloadedCount} saved)"
        val speed = Formatters.formatSpeed(job.bytesPerSecond)
        val filePart = job.currentFile.ifBlank { job.url }
        val content = buildString {
            append(filePart)
            if (speed.isNotEmpty()) {
                append(" · ")
                append(speed)
            }
            if (job.skippedCount > 0) {
                append(" · ${job.skippedCount} skipped")
            }
        }
        val pct = if (job.bytesTotal > 0L) {
            ((job.bytesDownloaded * 100L) / job.bytesTotal).toInt().coerceIn(0, 100)
        } else {
            -1
        }
        val notification = buildProgressNotification(
            title = title,
            content = content,
            jobId = job.id,
            isPaused = job.status == JobStatus.PAUSED,
            progressPercent = pct,
        )
        notificationManager.notify(NOTIFICATION_ID_PROGRESS, notification)
    }

    private fun buildProgressNotification(
        title: String,
        content: String,
        jobId: String?,
        isPaused: Boolean,
        progressPercent: Int,
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, GalleryDlApplication.CHANNEL_DOWNLOADS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(content)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (progressPercent in 0..100) {
            builder.setProgress(100, progressPercent, false)
        } else {
            builder.setProgress(0, 0, !isPaused)
        }

        if (jobId != null) {
            val toggleAction = if (isPaused) ACTION_RESUME else ACTION_PAUSE
            val toggleLabel = if (isPaused) "Resume" else "Pause"
            val togglePending = PendingIntent.getService(
                this,
                1,
                Intent(this, DownloadQueueService::class.java).apply {
                    action = toggleAction
                    putExtra(EXTRA_JOB_ID, jobId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val cancelPending = PendingIntent.getService(
                this,
                2,
                Intent(this, DownloadQueueService::class.java).apply {
                    action = ACTION_CANCEL
                    putExtra(EXTRA_JOB_ID, jobId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, toggleLabel, togglePending)
            builder.addAction(0, "Cancel", cancelPending)
        }
        return builder.build()
    }

    private fun postSummaryNotification(jobsCount: Int, filesCount: Int) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, GalleryDlApplication.CHANNEL_COMPLETION)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("GalleryDL downloads finished")
            .setContentText("Processed $jobsCount job(s) · $filesCount new file(s) saved")
            .setContentIntent(openPending)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID_SUMMARY, notification)
    }

    override fun onDestroy() {
        currentJobId.get()?.let { id ->
            repo.engine.cancelJob(id)
        }
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DownloadQueueService"
        const val ACTION_START_QUEUE = "com.gallerydl.android.action.START_QUEUE"
        const val ACTION_PAUSE = "com.gallerydl.android.action.PAUSE"
        const val ACTION_RESUME = "com.gallerydl.android.action.RESUME"
        const val ACTION_CANCEL = "com.gallerydl.android.action.CANCEL"
        const val EXTRA_JOB_ID = "extra_job_id"

        private const val NOTIFICATION_ID_PROGRESS = 1001
        private const val NOTIFICATION_ID_SUMMARY = 1002
        private const val MAX_LOG_ENTRY_CHARS = 2_048

        fun startQueue(context: Context): Boolean {
            val intent = Intent(context, DownloadQueueService::class.java).apply {
                action = ACTION_START_QUEUE
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is ForegroundServiceStartNotAllowedException
                ) {
                    Log.w(TAG, "ForegroundServiceStartNotAllowedException on OEM background transition", e)
                } else {
                    Log.e(TAG, "Could not start DownloadQueueService", e)
                }
                false
            }
        }
    }
}
