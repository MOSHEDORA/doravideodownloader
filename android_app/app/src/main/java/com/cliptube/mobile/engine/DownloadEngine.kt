package com.cliptube.mobile.engine

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.cliptube.mobile.data.AppSettings
import com.cliptube.mobile.data.DownloadJob
import com.cliptube.mobile.data.DownloadRequestSpec
import com.cliptube.mobile.data.HistoryItem
import com.cliptube.mobile.data.JobStatus
import com.cliptube.mobile.data.LogLevel
import com.cliptube.mobile.data.ResolutionOption
import com.cliptube.mobile.data.VideoInfo
import com.cliptube.mobile.state.HostState
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class DownloadEngine(
    private val context: Context,
    private val settings: AppSettings
) {
    private val initialized = AtomicBoolean(false)
    private val initLock = Any()
    private val executor = Executors.newFixedThreadPool(2)
    private val jobsMap = ConcurrentHashMap<String, DownloadJob>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val historyLock = Any()
    private val historyList = mutableListOf<HistoryItem>()

    val downloadsDir: File
        get() {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            return File(base, "ClipTubeDownloads").apply { mkdirs() }
        }

    private val historyFile: File
        get() = File(context.filesDir, "history.json")

    init {
        loadHistory()
    }

    fun ensureInitialized(): Boolean {
        if (initialized.get()) return true
        synchronized(initLock) {
            if (initialized.get()) return true
            return try {
                HostState.log("Engine", "Initializing embedded Python, yt-dlp & FFmpeg…")
                YoutubeDL.getInstance().init(context)
                FFmpeg.getInstance().init(context)
                val ver = runCatching { YoutubeDL.getInstance().version(context) }.getOrNull() ?: "bundled"
                initialized.set(true)
                HostState.updateSnapshot {
                    it.copy(engineReady = true, engineError = null, ytDlpVersion = ver)
                }
                HostState.log("Engine", "Ready — yt-dlp $ver + FFmpeg", LogLevel.OK)
                true
            } catch (e: Throwable) {
                val msg = e.message ?: e.javaClass.simpleName
                HostState.updateSnapshot {
                    it.copy(engineReady = false, engineError = msg)
                }
                HostState.log("Engine", "Init failed: $msg", LogLevel.ERROR)
                false
            }
        }
    }

    fun updateYtDlp(channel: YoutubeDL.UpdateChannel = YoutubeDL.UpdateChannel.STABLE): String {
        if (!ensureInitialized()) {
            throw IllegalStateException("Download engine is not initialized yet.")
        }
        HostState.log("Engine", "Checking yt-dlp updates…")
        val status = YoutubeDL.getInstance().updateYoutubeDL(context, channel)
        val ver = runCatching { YoutubeDL.getInstance().version(context) }.getOrNull() ?: "unknown"
        HostState.updateSnapshot { it.copy(ytDlpVersion = ver) }
        val resultText = "${status?.name ?: "UPDATED"} ($ver)"
        HostState.log("Engine", "yt-dlp update result: $resultText", LogLevel.OK)
        return resultText
    }

    private fun isYouTubeUrl(url: String): Boolean =
        UrlUtils.detectPlatform(url).equals("YouTube", ignoreCase = true)

    private fun applyCommonOptions(request: YoutubeDLRequest, playerClients: String? = null) {
        request.addOption("--no-playlist")
        request.addOption("--no-warnings")
        request.addOption("--no-check-certificates")
        request.addOption("--retries", "5")
        request.addOption("--fragment-retries", "5")
        request.addOption("--socket-timeout", "20")
        if (!playerClients.isNullOrBlank()) {
            request.addOption("--extractor-args", "youtube:player_client=$playerClients")
        }
        if (settings.hasCookiesTxt()) {
            request.addOption("--cookies", settings.cookiesFile.absolutePath)
        }
    }

    private fun shouldRetryError(msg: String): Boolean {
        val low = msg.lowercase(Locale.US)
        if (listOf("cancelled", "private video", "has been removed", "copyright").any { low.contains(it) }) {
            return false
        }
        return listOf(
            "403", "forbidden", "reload", "sign in to confirm", "not a bot",
            "player response", "cookies are no longer valid", "requested format is not available",
            "failed to extract", "nsig", "signature", "unable to extract", "http error"
        ).any { low.contains(it) }
    }

    fun fetchVideoInfo(rawUrl: String): VideoInfo {
        val url = UrlUtils.validateMediaUrl(rawUrl)
        if (!ensureInitialized()) {
            throw IllegalStateException("Download engine is still starting up. Try again in a moment.")
        }

        val clientAttempts: List<String?> = if (isYouTubeUrl(url)) {
            listOf("android_vr,mweb,web_safari", "mweb,web_safari,tv", null)
        } else {
            listOf(null)
        }

        var lastError: Throwable? = null
        var stdout = ""
        for ((idx, clients) in clientAttempts.withIndex()) {
            try {
                val request = YoutubeDLRequest(url)
                applyCommonOptions(request, playerClients = clients)
                request.addOption("--dump-single-json")
                request.addOption("--skip-download")
                val response = YoutubeDL.getInstance().execute(request, "info-${UUID.randomUUID().toString().take(8)}", null)
                val out = response.out?.trim().orEmpty()
                if (out.lineSequence().any { it.trimStart().startsWith("{") }) {
                    stdout = out
                    lastError = null
                    break
                }
                throw RuntimeException(response.err?.take(200).orEmpty().ifBlank { "No metadata returned." })
            } catch (e: Throwable) {
                lastError = e
                val msg = e.message.orEmpty()
                if (idx == clientAttempts.lastIndex || !shouldRetryError(msg)) {
                    break
                }
            }
        }
        if (lastError != null) throw lastError

        val jsonLine = stdout.lineSequence().lastOrNull { it.trimStart().startsWith("{") }
            ?: throw RuntimeException("Could not read media info.")

        val obj = JSONObject(jsonLine)
        val title = obj.optString("title").ifBlank { "Untitled Media" }
        val channel = obj.optString("uploader")
            .ifBlank { obj.optString("channel") }
            .ifBlank { obj.optString("extractor_key") }
        val platform = UrlUtils.detectPlatform(url)
        val thumbnail = obj.optString("thumbnail").takeIf { it.startsWith("http") }
        val durationSec = if (obj.has("duration") && !obj.isNull("duration")) obj.optDouble("duration") else null

        val formats = obj.optJSONArray("formats") ?: JSONArray()
        val bestAudioSize = estimateBestAudioSize(formats, durationSec)
        val byHeight = linkedMapOf<Int, ResolutionOption>()
        var hasVideo = false

        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            val vcodec = f.optString("vcodec", "none")
            val height = f.optInt("height", 0)
            if (vcodec == "none" || height <= 0) continue
            hasVideo = true
            val acodec = f.optString("acodec", "none")
            val fps = if (f.has("fps") && !f.isNull("fps")) f.optDouble("fps").toInt().takeIf { it > 0 } else null
            val rawSize = when {
                f.has("filesize") && !f.isNull("filesize") -> f.optLong("filesize")
                f.has("filesize_approx") && !f.isNull("filesize_approx") -> f.optLong("filesize_approx")
                durationSec != null && f.has("tbr") && !f.isNull("tbr") ->
                    ((f.optDouble("tbr") * 1000.0 / 8.0) * durationSec).toLong()
                else -> 0L
            }
            val totalEst = if (rawSize > 0L) {
                if (acodec == "none") rawSize + bestAudioSize else rawSize
            } else null

            val existing = byHeight[height]
            if (existing == null || (totalEst != null && (existing.estimatedSizeBytes == null || totalEst > existing.estimatedSizeBytes))) {
                val fpsBadge = if (fps != null && fps >= 50) " ${fps}fps" else ""
                byHeight[height] = ResolutionOption(
                    height = height,
                    label = "${height}p$fpsBadge",
                    fps = fps,
                    estimatedSizeBytes = totalEst,
                    estimatedSizeStr = totalEst?.let { UrlUtils.formatBytes(it) }?.takeIf { it.isNotEmpty() }
                )
            }
        }

        val sortedRes = byHeight.values.sortedByDescending { it.height }
        return VideoInfo(
            url = url,
            title = title,
            platform = platform,
            channel = channel,
            thumbnail = thumbnail,
            durationSec = durationSec,
            durationStr = UrlUtils.formatDuration(durationSec),
            isAudioOnly = !hasVideo,
            resolutions = sortedRes
        )
    }

    private fun estimateBestAudioSize(formats: JSONArray, durationSec: Double?): Long {
        var best = 0L
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            val vcodec = f.optString("vcodec", "none")
            val acodec = f.optString("acodec", "none")
            if (vcodec != "none" || acodec == "none") continue
            val sz = f.optLong("filesize", 0L).takeIf { it > 0 }
                ?: f.optLong("filesize_approx", 0L).takeIf { it > 0 }
                ?: if (durationSec != null && f.has("abr") && !f.isNull("abr")) {
                    ((f.optDouble("abr") * 1000.0 / 8.0) * durationSec).toLong()
                } else 0L
            if (sz > best) best = sz
        }
        return best
    }

    fun startJob(spec: DownloadRequestSpec): DownloadJob {
        val cleanUrl = UrlUtils.validateMediaUrl(spec.url)
        val id = UUID.randomUUID().toString().replace("-", "").take(10)
        val platform = spec.platform ?: UrlUtils.detectPlatform(cleanUrl)
        val mode = if (spec.mode.lowercase(Locale.US) == "audio") "audio" else "video"
        val formatLabel = if (mode == "audio") {
            "${spec.audioFormat.uppercase(Locale.US)} ${spec.audioBitrate}k"
        } else {
            if (spec.height != null && spec.height > 0) "${spec.height}p MP4" else "Best MP4"
        }
        val rangeLabel = if (spec.trim && spec.startTimeSec != null && spec.endTimeSec != null && spec.endTimeSec > spec.startTimeSec) {
            "${UrlUtils.formatDuration(spec.startTimeSec)} → ${UrlUtils.formatDuration(spec.endTimeSec)}"
        } else {
            "Full"
        }

        val job = DownloadJob(
            id = id,
            url = cleanUrl,
            title = spec.title?.takeIf { it.isNotBlank() } ?: platform,
            platform = platform,
            mode = mode,
            formatLabel = formatLabel,
            rangeLabel = rangeLabel,
            source = spec.source,
            requestedBy = spec.requestedBy,
            status = JobStatus.QUEUED,
            stage = "Queued…"
        )
        jobsMap[id] = job
        publishJobs()
        HostState.log("Job", "Queued [${sourceLabel(spec.source)}] $formatLabel • ${job.title.take(45)}")

        executor.submit { runJob(id, spec.copy(url = cleanUrl, mode = mode)) }
        return job
    }

    private fun sourceLabel(source: String): String = when (source) {
        "telegram" -> "TG"
        "lan" -> "LAN"
        else -> "APP"
    }

    fun getJob(jobId: String): DownloadJob? = jobsMap[jobId]

    fun listJobs(): List<DownloadJob> =
        jobsMap.values.sortedByDescending { it.createdAtMs }.take(25)

    fun listHistory(): List<HistoryItem> = synchronized(historyLock) { historyList.toList() }

    fun cancelJob(jobId: String): Boolean {
        val job = jobsMap[jobId] ?: return false
        if (job.status !in listOf(JobStatus.QUEUED, JobStatus.DOWNLOADING, JobStatus.PROCESSING)) {
            return false
        }
        cancelledIds.add(jobId)
        runCatching { YoutubeDL.getInstance().destroyProcessById("job-$jobId") }
        updateJob(jobId) {
            it.copy(status = JobStatus.CANCELLED, stage = "Cancelled", error = null)
        }
        HostState.log("Job", "Cancelled ${job.title.take(40)}", LogLevel.WARN)
        return true
    }

    fun resolveFile(filename: String): File? {
        if (filename.contains("..") || filename.contains("/") || filename.contains("\\")) return null
        val target = File(downloadsDir, filename)
        if (!target.canonicalPath.startsWith(downloadsDir.canonicalPath)) return null
        return target.takeIf { it.isFile }
    }

    fun deleteHistoryItem(filename: String): Boolean {
        val file = resolveFile(filename)
        val deletedFile = file?.delete() == true
        val removed = synchronized(historyLock) {
            val before = historyList.size
            historyList.removeAll { it.filename == filename }
            saveHistoryLocked()
            historyList.size < before
        }
        HostState.setHistory(listHistory())
        return deletedFile || removed
    }

    private fun runJob(jobId: String, spec: DownloadRequestSpec) {
        if (cancelledIds.remove(jobId)) return
        if (!ensureInitialized()) {
            updateJob(jobId) {
                it.copy(status = JobStatus.ERROR, stage = "Failed", error = "Download engine failed to initialize.")
            }
            return
        }

        val workDir = File(downloadsDir, ".tmp_$jobId").apply { mkdirs() }
        try {
            updateJob(jobId) {
                it.copy(status = JobStatus.DOWNLOADING, stage = "Fetching stream…", progress = 2f)
            }

            data class DownloadAttempt(val label: String, val playerClients: String?, val progressiveOnly: Boolean)

            val attempts = if (isYouTubeUrl(spec.url)) {
                listOf(
                    DownloadAttempt("android_vr/mweb", "android_vr,mweb,web_safari", false),
                    DownloadAttempt("mweb/tv", "mweb,web_safari,tv", false),
                    DownloadAttempt("default client", null, false),
                    DownloadAttempt("progressive MP4", "android_vr,mweb", true)
                )
            } else {
                listOf(DownloadAttempt("default", null, false))
            }

            var lastErr: Throwable? = null
            for ((idx, attempt) in attempts.withIndex()) {
                if (cancelledIds.contains(jobId)) break
                // Clean partial artifacts from any failed previous attempt
                workDir.listFiles()?.forEach { it.deleteRecursively() }

                if (idx > 0) {
                    HostState.log("Job", "Retrying with ${attempt.label} (${idx + 1}/${attempts.size})…", LogLevel.WARN)
                    updateJob(jobId) {
                        it.copy(
                            status = JobStatus.DOWNLOADING,
                            stage = "Retrying (${attempt.label})…",
                            progress = 2f,
                            etaSeconds = null,
                            etaStr = null
                        )
                    }
                }

                try {
                    val request = YoutubeDLRequest(spec.url)
                    applyCommonOptions(request, playerClients = attempt.playerClients)
                    request.addOption("--no-part")
                    request.addOption("--concurrent-fragments", "4")
                    request.addOption("-o", "${workDir.absolutePath}/%(title).80B [%(id)s].%(ext)s")

                    if (spec.trim && spec.startTimeSec != null && spec.endTimeSec != null && spec.endTimeSec > spec.startTimeSec) {
                        val startStr = UrlUtils.formatDuration(spec.startTimeSec)
                        val endStr = UrlUtils.formatDuration(spec.endTimeSec)
                        request.addOption("--download-sections", "*$startStr-$endStr")
                        request.addOption("--force-keyframes-at-cuts")
                    }

                    if (spec.mode == "audio") {
                        val af = spec.audioFormat.lowercase(Locale.US).takeIf { it in setOf("mp3", "m4a", "wav", "flac", "opus") } ?: "mp3"
                        request.addOption("-x")
                        request.addOption("--audio-format", af)
                        val q = when (spec.audioBitrate) {
                            "320", "256", "192", "128" -> "${spec.audioBitrate}K"
                            else -> "0"
                        }
                        request.addOption("--audio-quality", q)
                        request.addOption("--embed-metadata")
                        request.addOption("-f", "bestaudio[protocol^=https]/bestaudio/best")
                    } else {
                        val h = spec.height
                        val fmt = when {
                            attempt.progressiveOnly && h != null && h > 0 ->
                                "best[height<=$h][ext=mp4][protocol^=https]/best[height<=$h][ext=mp4]/best[height<=$h]/best"
                            attempt.progressiveOnly ->
                                "best[ext=mp4][protocol^=https]/best[ext=mp4]/best"
                            h != null && h > 0 ->
                                "bestvideo[height<=$h][ext=mp4][protocol^=https]+bestaudio[ext=m4a][protocol^=https]/bestvideo[height<=$h][protocol^=https]+bestaudio[protocol^=https]/bestvideo[height<=$h][ext=mp4]+bestaudio[ext=m4a]/bestvideo[height<=$h]+bestaudio/best[height<=$h]/best"
                            else ->
                                "bestvideo[ext=mp4][protocol^=https]+bestaudio[ext=m4a][protocol^=https]/bestvideo[protocol^=https]+bestaudio[protocol^=https]/bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best"
                        }
                        request.addOption("-f", fmt)
                        request.addOption("--merge-output-format", "mp4")
                        request.addOption("--remux-video", "mp4")
                    }

                    var lastProgressEmit = 0L
                    YoutubeDL.getInstance().execute(request, "job-$jobId") { progress, etaInSeconds, line ->
                        if (cancelledIds.contains(jobId)) return@execute
                        val now = System.currentTimeMillis()
                        if (now - lastProgressEmit >= 350L || progress >= 99f) {
                            lastProgressEmit = now
                            val p = progress.coerceIn(0f, 100f)
                            val isPost = line.contains("[Merger]") || line.contains("[ExtractAudio]") ||
                                line.contains("[VideoRemuxer]") || line.contains("[Metadata]")
                            val stage = when {
                                isPost -> "Processing with FFmpeg…"
                                p > 0f -> "Downloading…"
                                else -> "Connecting…"
                            }
                            updateJob(jobId) {
                                it.copy(
                                    status = if (isPost) JobStatus.PROCESSING else JobStatus.DOWNLOADING,
                                    stage = stage,
                                    progress = if (isPost) maxOf(p, 95f) else p,
                                    etaSeconds = etaInSeconds.takeIf { e -> e > 0 },
                                    etaStr = etaInSeconds.takeIf { e -> e > 0 }?.let { e -> UrlUtils.formatDuration(e.toDouble()) }
                                )
                            }
                        }
                    }

                    lastErr = null
                    break
                } catch (e: Throwable) {
                    lastErr = e
                    val msg = e.message.orEmpty()
                    if (cancelledIds.contains(jobId) || idx == attempts.lastIndex || !shouldRetryError(msg)) {
                        break
                    }
                }
            }

            if (cancelledIds.remove(jobId)) {
                workDir.deleteRecursively()
                return
            }
            if (lastErr != null) throw lastErr

            val outputFile = workDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && !it.name.endsWith(".temp") }
                ?.maxByOrNull { it.lastModified() }
                ?: throw RuntimeException("Download finished but no output file was created.")

            val safeName = uniqueFilename(outputFile.name)
            val finalFile = File(downloadsDir, safeName)
            if (!outputFile.renameTo(finalFile)) {
                outputFile.copyTo(finalFile, overwrite = true)
                outputFile.delete()
            }

            // Copy to public Downloads/D-Downloader so users can find it in Gallery / Files app too
            runCatching { exportToPublicDownloads(finalFile, spec.mode == "audio") }

            val sizeBytes = finalFile.length()
            val sizeStr = UrlUtils.formatBytes(sizeBytes)
            val cleanTitle = spec.title?.takeIf { it.isNotBlank() }
                ?: finalFile.nameWithoutExtension.replace(Regex("""\s*\[[^\]]{6,}]$"""), "").trim()

            val doneJob = updateJob(jobId) {
                it.copy(
                    title = cleanTitle,
                    status = JobStatus.DONE,
                    stage = "Complete",
                    progress = 100f,
                    etaSeconds = null,
                    etaStr = null,
                    filename = finalFile.name,
                    filePath = finalFile.absolutePath,
                    fileSizeBytes = sizeBytes,
                    fileSizeStr = sizeStr
                )
            }

            if (doneJob != null) {
                val item = HistoryItem(
                    id = jobId,
                    filename = finalFile.name,
                    filePath = finalFile.absolutePath,
                    title = cleanTitle,
                    platform = doneJob.platform,
                    mode = doneJob.mode,
                    formatLabel = doneJob.formatLabel,
                    rangeLabel = doneJob.rangeLabel,
                    source = doneJob.source,
                    fileSizeBytes = sizeBytes,
                    fileSizeStr = sizeStr,
                    createdAtMs = System.currentTimeMillis()
                )
                synchronized(historyLock) {
                    historyList.add(0, item)
                    if (historyList.size > 100) historyList.removeAt(historyList.lastIndex)
                    saveHistoryLocked()
                }
                HostState.setHistory(listHistory())
                HostState.updateSnapshot { it.copy(totalCompleted = it.totalCompleted + 1) }
                HostState.log("Job", "Done ($sizeStr): ${cleanTitle.take(45)}", LogLevel.OK)
            }
        } catch (e: Throwable) {
            if (cancelledIds.remove(jobId)) return
            val errMsg = (e.message ?: e.javaClass.simpleName).lineSequence().firstOrNull { it.isNotBlank() }
                ?: "Download failed."
            updateJob(jobId) {
                it.copy(status = JobStatus.ERROR, stage = "Failed", error = errMsg.take(260))
            }
            HostState.log("Job", "Error: ${errMsg.take(120)}", LogLevel.ERROR)
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun uniqueFilename(rawName: String): String {
        val cleaned = rawName.replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), "_").trim().ifEmpty { "media.mp4" }
        var candidate = File(downloadsDir, cleaned)
        if (!candidate.exists()) return cleaned
        val dot = cleaned.lastIndexOf('.')
        val stem = if (dot > 0) cleaned.substring(0, dot) else cleaned
        val ext = if (dot > 0) cleaned.substring(dot) else ""
        var counter = 2
        while (candidate.exists()) {
            candidate = File(downloadsDir, "${stem}_$counter$ext")
            counter++
        }
        return candidate.name
    }

    private fun exportToPublicDownloads(file: File, isAudio: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val mime = when (file.extension.lowercase(Locale.US)) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "opus" -> "audio/ogg"
            "webm" -> if (isAudio) "audio/webm" else "video/webm"
            "mkv" -> "video/x-matroska"
            else -> if (isAudio) "audio/*" else "video/mp4"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/D-Downloader")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
        resolver.openOutputStream(uri)?.use { out ->
            FileInputStream(file).use { input ->
                input.copyTo(out)
            }
        }
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }

    private fun updateJob(jobId: String, transform: (DownloadJob) -> DownloadJob): DownloadJob? {
        val current = jobsMap[jobId] ?: return null
        val updated = transform(current)
        jobsMap[jobId] = updated
        publishJobs()
        return updated
    }

    private fun publishJobs() {
        val sorted = listJobs()
        val active = sorted.count { it.status in listOf(JobStatus.QUEUED, JobStatus.DOWNLOADING, JobStatus.PROCESSING) }
        HostState.setJobs(sorted)
        HostState.updateSnapshot { it.copy(activeCount = active) }
    }

    private fun loadHistory() {
        synchronized(historyLock) {
            historyList.clear()
            if (!historyFile.isFile) return
            runCatching {
                val arr = JSONArray(historyFile.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val filename = o.optString("filename")
                    if (filename.isBlank()) continue
                    val f = resolveFile(filename) ?: continue
                    historyList.add(
                        HistoryItem(
                            id = o.optString("id"),
                            filename = filename,
                            filePath = f.absolutePath,
                            title = o.optString("title", filename),
                            platform = o.optString("platform", "Web"),
                            mode = o.optString("mode", "video"),
                            formatLabel = o.optString("formatLabel", ""),
                            rangeLabel = o.optString("rangeLabel", "Full"),
                            source = o.optString("source", "app"),
                            fileSizeBytes = f.length(),
                            fileSizeStr = UrlUtils.formatBytes(f.length()),
                            createdAtMs = o.optLong("createdAtMs", f.lastModified())
                        )
                    )
                }
            }
            HostState.setHistory(historyList.toList())
            HostState.updateSnapshot { it.copy(totalCompleted = historyList.size) }
        }
    }

    private fun saveHistoryLocked() {
        runCatching {
            val arr = JSONArray()
            for (item in historyList) {
                arr.put(
                    JSONObject().apply {
                        put("id", item.id)
                        put("filename", item.filename)
                        put("title", item.title)
                        put("platform", item.platform)
                        put("mode", item.mode)
                        put("formatLabel", item.formatLabel)
                        put("rangeLabel", item.rangeLabel)
                        put("source", item.source)
                        put("createdAtMs", item.createdAtMs)
                    }
                )
            }
            historyFile.writeText(arr.toString(), Charsets.UTF_8)
        }
    }
}
