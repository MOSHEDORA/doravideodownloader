package com.cliptube.mobile

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.cliptube.mobile.data.AppSettings
import com.cliptube.mobile.engine.DownloadEngine
import kotlin.concurrent.thread

class ClipTubeApp : Application() {
    lateinit var settings: AppSettings
        private set
    lateinit var downloadEngine: DownloadEngine
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = AppSettings(this)
        downloadEngine = DownloadEngine(this, settings)
        createNotificationChannel()
        // Pre-initialize embedded yt-dlp & FFmpeg off the main thread, then auto-update yt-dlp if stale
        thread(name = "ClipTubeEngineInit", isDaemon = true) {
            if (downloadEngine.ensureInitialized()) {
                runCatching { downloadEngine.updateYtDlp() }
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_HOST,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_HOST = "cliptube_host_channel"

        @Volatile
        lateinit var instance: ClipTubeApp
            private set
    }
}
