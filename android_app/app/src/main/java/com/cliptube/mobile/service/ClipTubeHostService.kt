package com.cliptube.mobile.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.cliptube.mobile.ClipTubeApp
import com.cliptube.mobile.MainActivity
import com.cliptube.mobile.data.BotConnectionState
import com.cliptube.mobile.data.LogLevel
import com.cliptube.mobile.data.TunnelState
import com.cliptube.mobile.engine.LanWebServer
import com.cliptube.mobile.engine.PublicTunnelManager
import com.cliptube.mobile.engine.TelegramBotEngine
import com.cliptube.mobile.engine.UrlUtils
import com.cliptube.mobile.state.HostState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ClipTubeHostService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var botEngine: TelegramBotEngine? = null
    private var lanServer: LanWebServer? = null
    private var publicTunnel: PublicTunnelManager? = null
    private var isStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopHost()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_LAN -> {
                restartLanServer()
                restartTunnelIfNeeded()
                return START_STICKY
            }
            ACTION_REFRESH_TUNNEL -> {
                restartTunnelIfNeeded()
                return START_STICKY
            }
            else -> {
                startHost()
                return START_STICKY
            }
        }
    }

    private fun startHost() {
        val notification = buildNotification("Starting D-Downloader…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }

        if (isStarted) return
        isStarted = true
        val app = ClipTubeApp.instance

        acquireLocks()
        HostState.updateSnapshot { it.copy(serviceRunning = true) }
        HostState.log("Host", "Foreground host service started.", LogLevel.OK)

        serviceScope.launch {
            app.downloadEngine.ensureInitialized()
        }

        botEngine = TelegramBotEngine(this, app.settings, app.downloadEngine).also { it.start() }
        startLanServerIfEnabled()
        restartTunnelIfNeeded()

        serviceScope.launch {
            while (isActive && isStarted) {
                refreshLanAddress()
                updateNotification()
                delay(4000L)
            }
        }
    }

    private fun startLanServerIfEnabled() {
        val app = ClipTubeApp.instance
        if (!app.settings.lanEnabled && !app.settings.internetTunnelEnabled) {
            HostState.updateSnapshot { it.copy(lanRunning = false, lanUrl = null, lanPinEnabled = false) }
            return
        }
        val port = app.settings.lanPort
        try {
            lanServer = LanWebServer(port, app.settings, app.downloadEngine).apply {
                start(5000, false)
            }
            val ip = UrlUtils.getLocalIpv4(this)
            val url = if (app.settings.lanEnabled) ip?.let { "http://$it:$port" } else null
            HostState.updateSnapshot {
                it.copy(
                    lanRunning = true,
                    lanPort = port,
                    lanUrl = url,
                    lanPinEnabled = app.settings.lanPin.isNotEmpty()
                )
            }
            HostState.log("Server", "Dashboard server listening on port $port", LogLevel.OK)
        } catch (e: Throwable) {
            HostState.updateSnapshot { it.copy(lanRunning = false, lanUrl = null) }
            HostState.log("Server", "Failed to start port $port: ${e.message}", LogLevel.ERROR)
        }
    }

    private fun restartTunnelIfNeeded() {
        val app = ClipTubeApp.instance
        publicTunnel?.stop()
        publicTunnel = null
        if (app.settings.internetTunnelEnabled) {
            publicTunnel = PublicTunnelManager { app.settings.lanPort }.also { it.start() }
        } else {
            HostState.updateSnapshot {
                it.copy(tunnelState = TunnelState.STOPPED, publicUrl = null, tunnelProvider = null, tunnelError = null)
            }
        }
    }

    private fun restartLanServer() {
        runCatching { lanServer?.stop() }
        lanServer = null
        startLanServerIfEnabled()
        updateNotification()
    }

    private fun refreshLanAddress() {
        val app = ClipTubeApp.instance
        if (lanServer != null) {
            val ip = UrlUtils.getLocalIpv4(this)
            val port = app.settings.lanPort
            val url = if (app.settings.lanEnabled) ip?.let { "http://$it:$port" } else null
            HostState.updateSnapshot {
                it.copy(
                    lanRunning = true,
                    lanUrl = url,
                    lanPort = port,
                    lanPinEnabled = app.settings.lanPin.isNotEmpty()
                )
            }
        }
    }

    private fun stopHost() {
        isStarted = false
        publicTunnel?.stop()
        publicTunnel = null
        botEngine?.stop()
        botEngine = null
        runCatching { lanServer?.stop() }
        lanServer = null
        releaseLocks()
        HostState.updateSnapshot {
            it.copy(
                serviceRunning = false,
                botState = BotConnectionState.STOPPED,
                botStatusNote = null,
                tunnelState = TunnelState.STOPPED,
                publicUrl = null,
                lanRunning = false,
                lanUrl = null
            )
        }
        HostState.log("Host", "Foreground service stopped.")
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "D-Downloader:HostWakeLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "D-Downloader:HostWifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
    }

    private fun updateNotification() {
        val snap = HostState.snapshot.value
        val botText = when (snap.botState) {
            BotConnectionState.ONLINE -> "Telegram online"
            BotConnectionState.STARTING -> "Telegram connecting…"
            BotConnectionState.CONFLICT -> "Telegram 409 conflict"
            BotConnectionState.ERROR -> "Telegram error"
            BotConnectionState.STOPPED -> "Telegram stopped"
        }
        val remoteText = when {
            snap.publicUrl != null -> " • Internet live"
            snap.tunnelState == TunnelState.CONNECTING -> " • Tunnel connecting…"
            snap.lanUrl != null -> " • Wi-Fi ready"
            else -> ""
        }
        val jobsText = if (snap.activeCount > 0) " • ${snap.activeCount} downloading" else ""
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm?.notify(NOTIF_ID, buildNotification("$botText$remoteText$jobsText"))
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, ClipTubeHostService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, ClipTubeApp.CHANNEL_HOST)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("D-Downloader Running")
            .setContentText(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .setColor(0xFFFF4655.toInt())
            .build()
    }

    override fun onDestroy() {
        stopHost()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 5050
        const val ACTION_START = "com.cliptube.mobile.action.START"
        const val ACTION_STOP = "com.cliptube.mobile.action.STOP"
        const val ACTION_REFRESH_LAN = "com.cliptube.mobile.action.REFRESH_LAN"
        const val ACTION_REFRESH_TUNNEL = "com.cliptube.mobile.action.REFRESH_TUNNEL"

        fun start(context: Context) {
            val intent = Intent(context, ClipTubeHostService::class.java).apply { action = ACTION_START }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ClipTubeHostService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }

        fun refreshLan(context: Context) {
            if (!HostState.snapshot.value.serviceRunning) return
            val intent = Intent(context, ClipTubeHostService::class.java).apply { action = ACTION_REFRESH_LAN }
            context.startService(intent)
        }

        fun refreshTunnel(context: Context) {
            if (!HostState.snapshot.value.serviceRunning) return
            val intent = Intent(context, ClipTubeHostService::class.java).apply { action = ACTION_REFRESH_TUNNEL }
            context.startService(intent)
        }
    }
}
