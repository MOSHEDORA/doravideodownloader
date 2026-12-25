package com.cliptube.mobile.data

import androidx.compose.runtime.Immutable

@Immutable
data class ResolutionOption(
    val height: Int,
    val label: String,
    val fps: Int? = null,
    val estimatedSizeBytes: Long? = null,
    val estimatedSizeStr: String? = null
)

@Immutable
data class VideoInfo(
    val url: String,
    val title: String,
    val platform: String,
    val channel: String,
    val thumbnail: String?,
    val durationSec: Double?,
    val durationStr: String,
    val isAudioOnly: Boolean,
    val resolutions: List<ResolutionOption>
)

@Immutable
data class DownloadRequestSpec(
    val url: String,
    val title: String? = null,
    val channel: String? = null,
    val platform: String? = null,
    val durationSec: Double? = null,
    val mode: String = "video", // "video" | "audio"
    val height: Int? = null,
    val audioFormat: String = "mp3", // mp3, m4a, wav, flac, opus
    val audioBitrate: String = "192", // 320, 256, 192, 128
    val trim: Boolean = false,
    val startTimeSec: Double? = null,
    val endTimeSec: Double? = null,
    val source: String = "app", // "app" | "telegram" | "lan"
    val requestedBy: String = "phone"
)

enum class JobStatus { QUEUED, DOWNLOADING, PROCESSING, DONE, ERROR, CANCELLED }

@Immutable
data class DownloadJob(
    val id: String,
    val url: String,
    val title: String,
    val platform: String,
    val mode: String,
    val formatLabel: String,
    val rangeLabel: String,
    val source: String,
    val requestedBy: String,
    val status: JobStatus = JobStatus.QUEUED,
    val stage: String = "Queued",
    val progress: Float = 0f,
    val etaSeconds: Long? = null,
    val etaStr: String? = null,
    val filename: String? = null,
    val filePath: String? = null,
    val fileSizeBytes: Long = 0L,
    val fileSizeStr: String = "",
    val error: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Immutable
data class HistoryItem(
    val id: String,
    val filename: String,
    val filePath: String,
    val title: String,
    val platform: String,
    val mode: String,
    val formatLabel: String,
    val rangeLabel: String,
    val source: String,
    val fileSizeBytes: Long,
    val fileSizeStr: String,
    val createdAtMs: Long
)

enum class BotConnectionState { STOPPED, STARTING, ONLINE, CONFLICT, ERROR }

enum class TunnelState { STOPPED, CONNECTING, ONLINE, ERROR }

@Immutable
data class HostSnapshot(
    val engineReady: Boolean = false,
    val engineError: String? = null,
    val ytDlpVersion: String = "bundled",
    val serviceRunning: Boolean = false,
    val botState: BotConnectionState = BotConnectionState.STOPPED,
    val botStatusNote: String? = null,
    val lanRunning: Boolean = false,
    val lanUrl: String? = null,
    val lanPort: Int = 5050,
    val lanPinEnabled: Boolean = false,
    val tunnelState: TunnelState = TunnelState.STOPPED,
    val publicUrl: String? = null,
    val tunnelProvider: String? = null,
    val tunnelError: String? = null,
    val activeCount: Int = 0,
    val totalCompleted: Int = 0,
    val lastPollMs: Long = 0L
)

enum class LogLevel { INFO, OK, WARN, ERROR }

@Immutable
data class LogEntry(
    val timestampMs: Long = System.currentTimeMillis(),
    val tag: String,
    val message: String,
    val level: LogLevel = LogLevel.INFO
)
