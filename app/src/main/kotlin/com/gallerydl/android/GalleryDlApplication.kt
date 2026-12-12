package com.gallerydl.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.gallerydl.android.data.GalleryDlDatabase
import com.gallerydl.android.data.GalleryRepository
import com.gallerydl.android.data.SettingsStore
import com.gallerydl.android.engine.GalleryDlEngine
import com.gallerydl.android.storage.MediaStoreExporter

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val database = GalleryDlDatabase(appContext)
    val settingsStore = SettingsStore(appContext)
    val engine = GalleryDlEngine()
    val exporter = MediaStoreExporter(appContext)
    val repository = GalleryRepository(
        context = appContext,
        db = database,
        settingsStore = settingsStore,
        engine = engine,
        exporter = exporter,
    )
}

class GalleryDlApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(this))
        }
        createNotificationChannels()
        container = AppContainer(this)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val downloadChannel = NotificationChannel(
                CHANNEL_DOWNLOADS,
                "Active Downloads",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Live progress for background gallery downloads"
            }
            val completionChannel = NotificationChannel(
                CHANNEL_COMPLETION,
                "Completed Downloads",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Summary notifications when gallery download jobs finish"
            }
            manager.createNotificationChannel(downloadChannel)
            manager.createNotificationChannel(completionChannel)
        }
    }

    companion object {
        const val CHANNEL_DOWNLOADS = "gallery_dl_downloads"
        const val CHANNEL_COMPLETION = "gallery_dl_completion"
    }
}
