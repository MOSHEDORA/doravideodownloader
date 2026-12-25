package com.cliptube.mobile.engine

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.cliptube.mobile.data.AppSettings
import com.cliptube.mobile.data.BotConnectionState
import com.cliptube.mobile.data.DownloadRequestSpec
import com.cliptube.mobile.data.JobStatus
import com.cliptube.mobile.data.LogLevel
import com.cliptube.mobile.data.VideoInfo
import com.cliptube.mobile.state.HostState
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class TelegramBotEngine(
    private val context: Context,
    private val settings: AppSettings,
    private val downloadEngine: DownloadEngine
) {
    private val running = AtomicBoolean(false)
    private var pollThread: Thread? = null
    private val workerPool = Executors.newCachedThreadPool()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build()

    private val sessions = LinkedHashMap<String, BotSession>()
    private val sessionsLock = Any()
    private val awaitingClipFor = ConcurrentHashMap<String, String>()
    private val activeJobByChat = ConcurrentHashMap<String, String>()

    private data class BotSession(
        val info: VideoInfo,
        var trim: Boolean = false,
        var startSec: Double? = null,
        var endSec: Double? = null
    )

    private data class InlineOpts(
        val mode: String,
        val audioFormat: String,
        val height: Int?,
        val trim: Boolean,
        val startSec: Double?,
        val endSec: Double?
    )

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val token = settings.telegramToken
        if (token.isEmpty()) {
            running.set(false)
            HostState.updateSnapshot {
                it.copy(
                    botState = BotConnectionState.ERROR,
                    botError = "No Bot Token configured. Add one in Settings."
                )
            }
            HostState.log("Telegram", "No Bot Token set — LAN server can still run.", LogLevel.WARN)
            return
        }
        HostState.updateSnapshot {
            it.copy(botState = BotConnectionState.STARTING, botError = null)
        }
        pollThread = Thread({ runPollLoop(token) }, "ClipTubeTelegramPoller").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        pollThread?.interrupt()
        pollThread = null
        HostState.updateSnapshot {
            it.copy(botState = BotConnectionState.STOPPED, botError = null)
        }
        HostState.log("Telegram", "Bot polling stopped.")
    }

    /** Utility used by Settings screen "Test Token" button. */
    fun verifyToken(token: String): Result<String> {
        val clean = token.trim()
        if (clean.isEmpty()) return Result.failure(IllegalArgumentException("Token is empty."))
        return try {
            val req = Request.Builder()
                .url("https://api.telegram.org/bot$clean/getMe")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                if (!json.optBoolean("ok")) {
                    val desc = json.optString("description", "HTTP ${resp.code}")
                    return Result.failure(RuntimeException(desc))
                }
                val username = json.getJSONObject("result").optString("username", "bot")
                Result.success("@$username")
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Clears any active cloud webhook so mobile long-polling can receive updates directly. */
    fun deleteWebhook(token: String): Result<Unit> {
        val clean = token.trim()
        if (clean.isEmpty()) return Result.failure(IllegalArgumentException("Token is empty."))
        return try {
            val body = JSONObject().put("drop_pending_updates", false).toString()
                .toRequestBody(JSON_MEDIA)
            val req = Request.Builder()
                .url("https://api.telegram.org/bot$clean/deleteWebhook")
                .post(body)
                .build()
            client.newCall(req).execute().use { resp ->
                val json = JSONObject(resp.body?.string().orEmpty())
                if (json.optBoolean("ok")) Result.success(Unit)
                else Result.failure(RuntimeException(json.optString("description", "HTTP ${resp.code}")))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun runPollLoop(token: String) {
        val apiBase = "https://api.telegram.org/bot$token"
        val meResp = callApi(apiBase, "getMe", JSONObject())
        if (meResp == null || !meResp.json.optBoolean("ok")) {
            val err = meResp?.json?.optString("description")?.takeIf { it.isNotBlank() }
                ?: "Could not verify bot token (check internet/token)."
            HostState.updateSnapshot {
                it.copy(botState = BotConnectionState.ERROR, botError = err)
            }
            HostState.log("Telegram", "Connect failed: $err", LogLevel.ERROR)
            running.set(false)
            return
        }

        val username = meResp.json.getJSONObject("result").optString("username", "bot")
        HostState.updateSnapshot {
            it.copy(
                botState = BotConnectionState.ONLINE,
                botUsername = username,
                botError = null,
                lastPollMs = System.currentTimeMillis()
            )
        }
        HostState.log("Telegram", "@$username online (direct long-polling)", LogLevel.OK)

        var offset = 0L
        // Skip stale backlog before this phone started hosting
        val initUpdates = callApi(apiBase, "getUpdates", JSONObject().put("offset", -1).put("timeout", 1))
        if (initUpdates != null && initUpdates.json.optBoolean("ok")) {
            val arr = initUpdates.json.optJSONArray("result")
            if (arr != null && arr.length() > 0) {
                offset = arr.getJSONObject(arr.length() - 1).optLong("update_id") + 1
            }
        }

        var backoffMs = 2500L
        while (running.get() && !Thread.currentThread().isInterrupted) {
            try {
                val payload = JSONObject()
                    .put("offset", offset)
                    .put("timeout", 25)
                val res = callApi(apiBase, "getUpdates", payload)
                if (!running.get()) break

                if (res == null) {
                    HostState.log("Telegram", "Network blip — retrying in ${backoffMs / 1000}s", LogLevel.WARN)
                    sleepInterruptible(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15000L)
                    continue
                }

                if (res.httpCode == 409) {
                    val desc = res.json.optString("description", "Conflict: another instance or webhook is active.")
                    HostState.updateSnapshot {
                        it.copy(botState = BotConnectionState.CONFLICT, botError = desc)
                    }
                    HostState.log("Telegram", "409 Conflict: $desc", LogLevel.WARN)
                    sleepInterruptible(8000L)
                    continue
                }

                if (!res.json.optBoolean("ok")) {
                    val desc = res.json.optString("description", "HTTP ${res.httpCode}")
                    HostState.updateSnapshot {
                        it.copy(botState = BotConnectionState.ERROR, botError = desc)
                    }
                    HostState.log("Telegram", "API error: $desc", LogLevel.ERROR)
                    sleepInterruptible(6000L)
                    continue
                }

                backoffMs = 2500L
                HostState.updateSnapshot {
                    it.copy(
                        botState = BotConnectionState.ONLINE,
                        botError = null,
                        lastPollMs = System.currentTimeMillis()
                    )
                }

                val updates = res.json.optJSONArray("result") ?: JSONArray()
                for (i in 0 until updates.length()) {
                    val upd = updates.optJSONObject(i) ?: continue
                    val uid = upd.optLong("update_id")
                    if (uid >= offset) offset = uid + 1
                    workerPool.submit {
                        runCatching { handleUpdate(apiBase, upd) }
                            .onFailure { e -> HostState.log("Telegram", "Handler error: ${e.message}", LogLevel.WARN) }
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (e: Throwable) {
                HostState.log("Telegram", "Poll error: ${e.message}", LogLevel.WARN)
                sleepInterruptible(4000L)
            }
        }

        HostState.updateSnapshot {
            it.copy(botState = BotConnectionState.STOPPED)
        }
    }

    private fun sleepInterruptible(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun isAuthorized(chatId: String): Boolean {
        val allowed = settings.getAllowedChatIds()
        // If no Chat IDs were entered yet, lock out random users until owner pairs or enters ID
        if (allowed.isEmpty()) return false
        return chatId in allowed
    }

    private fun handleUpdate(apiBase: String, upd: JSONObject) {
        upd.optJSONObject("callback_query")?.let { cb ->
            handleCallback(apiBase, cb)
            return
        }
        val msg = upd.optJSONObject("message") ?: return
        val chatId = msg.optJSONObject("chat")?.optLong("id")?.toString() ?: return
        val text = msg.optString("text", "").trim()
        if (text.isEmpty()) return

        // Pairing command lets additional devices/users unlock the bot with the in-app 6-digit PIN
        if (text.startsWith("/pair")) {
            val pin = text.removePrefix("/pair").trim()
            if (settings.pairingPinEnabled && pin.isNotEmpty() && pin == settings.pairingPin) {
                settings.addAllowedChatId(chatId)
                HostState.log("Telegram", "Paired new chat ID: $chatId", LogLevel.OK)
                sendMessage(apiBase, chatId, "✅ <b>Device paired!</b> Your Chat ID (<code>$chatId</code>) is now authorized.")
            } else if (!settings.pairingPinEnabled) {
                sendMessage(apiBase, chatId, "🔒 Pairing mode is disabled on the host phone. Enable it in Settings or add Chat ID <code>$chatId</code>.")
            } else {
                sendMessage(apiBase, chatId, "❌ Invalid pairing PIN. Check the host phone's Settings screen.")
            }
            return
        }

        if (!isAuthorized(chatId)) {
            HostState.log("Telegram", "Blocked unauthorized chat ID: $chatId", LogLevel.WARN)
            val hint = if (settings.pairingPinEnabled) {
                "\n\nSend <code>/pair &lt;6-digit PIN&gt;</code> shown in the host app to authorize this device."
            } else {
                "\n\nAdd Chat ID <code>$chatId</code> in the ClipTube Host app Settings."
            }
            sendMessage(apiBase, chatId, "⛔ Unauthorized. This bot is locked to its owner.$hint")
            return
        }

        when {
            text.startsWith("/start") || text.startsWith("/help") -> {
                sendMessage(
                    apiBase,
                    chatId,
                    "🎬 <b>ClipTube Mobile Host Ready!</b>\n\n" +
                        "Running directly on Android — send any link from <b>YouTube, Instagram, Facebook, TikTok, X, Reddit, Vimeo, SoundCloud</b>, or 1,000+ sites.\n\n" +
                        "<b>Quick shortcuts:</b>\n" +
                        "• <code>&lt;url&gt;</code> — Pick resolution / MP3 / clip\n" +
                        "• <code>&lt;url&gt; 720p</code> — Download 720p directly\n" +
                        "• <code>&lt;url&gt; mp3</code> — Download full MP3 directly\n" +
                        "• <code>&lt;url&gt; 00:10-00:30</code> — Download trimmed clip\n" +
                        "• <code>&lt;url&gt; mp3 01:00-02:15</code> — Download MP3 clip\n\n" +
                        "<b>Commands:</b>\n" +
                        "/status — Host phone status, battery &amp; jobs\n" +
                        "/web — Local Wi-Fi Web Dashboard URL\n" +
                        "/cancel — Cancel active download"
                )
            }

            text.startsWith("/status") -> {
                val snap = HostState.snapshot.value
                val bat = getBatteryPercent()
                val lan = snap.lanUrl ?: "LAN disabled or not on Wi-Fi"
                sendMessage(
                    apiBase,
                    chatId,
                    "📱 <b>ClipTube Host Status</b>\n" +
                        "• Engine: <code>yt-dlp ${UrlUtils.escapeHtml(snap.ytDlpVersion)}</code>\n" +
                        "• Active jobs: <b>${snap.activeCount}</b>\n" +
                        "• Completed: <b>${snap.totalCompleted}</b>\n" +
                        "• Phone battery: <b>${if (bat >= 0) "$bat%" else "n/a"}</b>\n" +
                        "• LAN Dashboard: <code>${UrlUtils.escapeHtml(lan)}</code>"
                )
            }

            text.startsWith("/web") -> {
                val url = HostState.snapshot.value.lanUrl
                if (url != null) {
                    val pinNote = if (settings.lanPin.isNotEmpty()) "\nPIN protected (check Settings on host phone)." else ""
                    sendMessage(apiBase, chatId, "🌐 <b>Wi-Fi Dashboard</b>\nOpen from any device on the same Wi-Fi:\n<code>$url</code>$pinNote")
                } else {
                    sendMessage(apiBase, chatId, "LAN Web Dashboard is currently unavailable (enable it in Settings and connect the host phone to Wi-Fi).")
                }
            }

            text.startsWith("/cancel") -> {
                val jid = activeJobByChat[chatId]
                if (jid != null && downloadEngine.cancelJob(jid)) {
                    sendMessage(apiBase, chatId, "🛑 Cancelling active download…")
                } else {
                    sendMessage(apiBase, chatId, "No active Telegram download to cancel.")
                }
            }

            else -> handleTextOrUrl(apiBase, chatId, text)
        }
    }

    private fun handleTextOrUrl(apiBase: String, chatId: String, text: String) {
        val urlMatch = UrlUtils.URL_REGEX.find(text)
        val pendingKey = awaitingClipFor[chatId]

        if (pendingKey != null && urlMatch == null) {
            val rMatch = UrlUtils.RANGE_REGEX.find(text)
            if (rMatch == null) {
                sendMessage(apiBase, chatId, "Please send a valid range like <code>00:10-00:45</code> or <code>01:15 02:30</code> (or send a new link).")
                return
            }
            val (s, e) = try {
                val start = UrlUtils.parseTimestamp(rMatch.groupValues[1])
                val end = UrlUtils.parseTimestamp(rMatch.groupValues[2])
                if (end <= start) throw IllegalArgumentException("End must be after start.")
                start to end
            } catch (ex: Exception) {
                sendMessage(apiBase, chatId, "⚠️ ${UrlUtils.escapeHtml(ex.message ?: "Invalid timestamps")}")
                return
            }
            awaitingClipFor.remove(chatId)
            val session = synchronized(sessionsLock) { sessions[pendingKey] }
            if (session == null) {
                sendMessage(apiBase, chatId, "Session expired — please send the link again.")
                return
            }
            session.trim = true
            session.startSec = s
            session.endSec = e
            sendFormatMenu(apiBase, chatId, pendingKey, session, editMsgId = null)
            return
        }

        if (urlMatch == null) {
            sendMessage(apiBase, chatId, "Send any YouTube, Instagram, Facebook, TikTok, or web video link to get started!")
            return
        }

        val rawUrl = urlMatch.value
        val opts = parseInlineRequest(text)
        val statusMsgId = sendMessage(apiBase, chatId, "🔎 Fetching media details &amp; qualities…")
        try {
            val info = downloadEngine.fetchVideoInfo(rawUrl)
            val key = (System.currentTimeMillis() % 10_000_000L).toString()
            val session = BotSession(info, opts.trim, opts.startSec, opts.endSec)
            synchronized(sessionsLock) {
                if (sessions.size > 20) {
                    val firstKey = sessions.keys.firstOrNull()
                    if (firstKey != null) sessions.remove(firstKey)
                }
                sessions[key] = session
            }

            if (opts.trim || opts.height != null || opts.mode == "audio") {
                if (statusMsgId != null) {
                    editMessage(apiBase, chatId, statusMsgId, "⚡ Starting <b>${UrlUtils.escapeHtml(info.title.take(60))}</b>…")
                }
                launchAndDeliver(
                    apiBase = apiBase,
                    chatId = chatId,
                    info = info,
                    mode = opts.mode,
                    height = opts.height,
                    audioFormat = opts.audioFormat,
                    audioBitrate = settings.defaultAudioBitrate,
                    trim = opts.trim,
                    startSec = opts.startSec,
                    endSec = opts.endSec,
                    statusMsgId = statusMsgId
                )
            } else {
                sendFormatMenu(apiBase, chatId, key, session, editMsgId = statusMsgId)
            }
        } catch (ex: Throwable) {
            val msg = "❌ ${UrlUtils.escapeHtml(ex.message?.take(220) ?: "Failed to fetch info")}"
            if (statusMsgId != null) editMessage(apiBase, chatId, statusMsgId, msg)
            else sendMessage(apiBase, chatId, msg)
        }
    }

    private fun handleCallback(apiBase: String, cb: JSONObject) {
        val cbId = cb.optString("id")
        val msg = cb.optJSONObject("message") ?: return
        val chatId = msg.optJSONObject("chat")?.optLong("id")?.toString() ?: return
        val msgId = msg.optLong("message_id")
        val data = cb.optString("data")

        if (!isAuthorized(chatId)) {
            callApi(
                apiBase,
                "answerCallbackQuery",
                JSONObject().put("callback_query_id", cbId).put("text", "Unauthorized").put("show_alert", true)
            )
            return
        }
        callApi(apiBase, "answerCallbackQuery", JSONObject().put("callback_query_id", cbId))

        val parts = data.split("|")
        if (parts.isEmpty()) return

        if (parts[0] == "clip" && parts.size == 2) {
            val key = parts[1]
            val session = synchronized(sessionsLock) { sessions[key] }
            if (session == null) {
                sendMessage(apiBase, chatId, "Session expired — please send the link again.")
                return
            }
            awaitingClipFor[chatId] = key
            sendMessage(
                apiBase,
                chatId,
                "✂️ Send your <b>start</b> and <b>end</b> timestamps (max <code>${session.info.durationStr}</code>):\n" +
                    "Examples: <code>00:10-00:45</code> or <code>01:15 02:30</code>"
            )
            return
        }

        if (parts[0] == "dl" && parts.size == 4) {
            val key = parts[1]
            val kind = parts[2]
            val value = parts[3]
            val session = synchronized(sessionsLock) { sessions[key] }
            if (session == null) {
                sendMessage(apiBase, chatId, "Session expired — please send the link again.")
                return
            }
            if (kind == "v") {
                val height = if (value == "best") null else value.toIntOrNull()
                launchAndDeliver(
                    apiBase, chatId, session.info,
                    mode = "video",
                    height = height,
                    audioFormat = "mp3",
                    audioBitrate = settings.defaultAudioBitrate,
                    trim = session.trim,
                    startSec = session.startSec,
                    endSec = session.endSec,
                    statusMsgId = msgId
                )
            } else if (kind == "a") {
                launchAndDeliver(
                    apiBase, chatId, session.info,
                    mode = "audio",
                    height = null,
                    audioFormat = "mp3",
                    audioBitrate = value,
                    trim = session.trim,
                    startSec = session.startSec,
                    endSec = session.endSec,
                    statusMsgId = msgId
                )
            }
        }
    }

    private fun sendFormatMenu(
        apiBase: String,
        chatId: String,
        key: String,
        session: BotSession,
        editMsgId: Long?
    ) {
        val info = session.info
        val rangeLine = if (session.trim && session.startSec != null && session.endSec != null) {
            "✂️ Clip: <code>${UrlUtils.formatDuration(session.startSec)} → ${UrlUtils.formatDuration(session.endSec)}</code>\n"
        } else {
            "⏱ Length: <code>${info.durationStr}</code>\n"
        }
        val titleSafe = UrlUtils.escapeHtml(info.title.take(90))
        val text = "🎬 <b>$titleSafe</b>\n" +
            "🌐 ${UrlUtils.escapeHtml(info.platform)} • ${UrlUtils.escapeHtml(info.channel.take(40))}\n" +
            "$rangeLine\nChoose format &amp; resolution:"

        val rows = JSONArray()
        val allowedHeights = setOf(2160, 1440, 1080, 720, 480, 360, 240, 144)
        val resButtons = mutableListOf<JSONObject>()
        if (!info.isAudioOnly) {
            for (r in info.resolutions) {
                if (r.height in allowedHeights) {
                    val sz = if (!session.trim && !r.estimatedSizeStr.isNullOrEmpty()) " (~${r.estimatedSizeStr})" else ""
                    resButtons.add(
                        JSONObject()
                            .put("text", "📹 ${r.height}p$sz")
                            .put("callback_data", "dl|$key|v|${r.height}")
                    )
                }
            }
            if (resButtons.isEmpty()) {
                resButtons.add(JSONObject().put("text", "📹 Best MP4").put("callback_data", "dl|$key|v|best"))
            }
            val limited = resButtons.take(6)
            var idx = 0
            while (idx < limited.size) {
                val row = JSONArray()
                row.put(limited[idx])
                if (idx + 1 < limited.size) row.put(limited[idx + 1])
                rows.put(row)
                idx += 2
            }
        }

        rows.put(
            JSONArray()
                .put(JSONObject().put("text", "🎵 MP3 320k").put("callback_data", "dl|$key|a|320"))
                .put(JSONObject().put("text", "🎵 MP3 192k").put("callback_data", "dl|$key|a|192"))
                .put(JSONObject().put("text", "🎵 MP3 128k").put("callback_data", "dl|$key|a|128"))
        )
        if (!session.trim) {
            rows.put(
                JSONArray().put(
                    JSONObject().put("text", "✂️ Set Start → End Clip").put("callback_data", "clip|$key")
                )
            )
        }

        val markup = JSONObject().put("inline_keyboard", rows)
        if (editMsgId != null) {
            editMessage(apiBase, chatId, editMsgId, text, markup)
        } else {
            sendMessage(apiBase, chatId, text, markup)
        }
    }

    private fun launchAndDeliver(
        apiBase: String,
        chatId: String,
        info: VideoInfo,
        mode: String,
        height: Int?,
        audioFormat: String,
        audioBitrate: String,
        trim: Boolean,
        startSec: Double?,
        endSec: Double?,
        statusMsgId: Long?
    ) {
        val job = try {
            downloadEngine.startJob(
                DownloadRequestSpec(
                    url = info.url,
                    title = info.title,
                    channel = info.channel,
                    platform = info.platform,
                    durationSec = info.durationSec,
                    mode = mode,
                    height = height,
                    audioFormat = audioFormat,
                    audioBitrate = audioBitrate,
                    trim = trim,
                    startTimeSec = startSec,
                    endTimeSec = endSec,
                    source = "telegram",
                    requestedBy = "tg:$chatId"
                )
            )
        } catch (ex: Exception) {
            sendMessage(apiBase, chatId, "❌ Could not start: ${UrlUtils.escapeHtml(ex.message ?: "error")}")
            return
        }

        activeJobByChat[chatId] = job.id
        val msgId = statusMsgId ?: sendMessage(apiBase, chatId, "⏳ Starting <b>${job.formatLabel}</b>…")

        workerPool.submit {
            watchAndDeliver(apiBase, chatId, job.id, msgId, info)
        }
    }

    private fun watchAndDeliver(
        apiBase: String,
        chatId: String,
        jobId: String,
        msgId: Long?,
        info: VideoInfo
    ) {
        var lastEditMs = 0L
        var lastText = ""
        while (running.get()) {
            val job = downloadEngine.getJob(jobId) ?: return
            if (job.status in listOf(JobStatus.DONE, JobStatus.ERROR, JobStatus.CANCELLED)) break

            val now = System.currentTimeMillis()
            if (msgId != null && now - lastEditMs >= 2200L) {
                val bar = UrlUtils.progressBar(job.progress)
                val titleSafe = UrlUtils.escapeHtml(job.title.take(70))
                val eta = job.etaStr?.let { " • ETA $it" }.orEmpty()
                val text = "⬇️ <b>$titleSafe</b>\n" +
                    "<code>$bar</code> <b>${job.progress.toInt()}%</b>\n" +
                    "📌 ${UrlUtils.escapeHtml(job.stage)}$eta"
                if (text != lastText) {
                    editMessage(apiBase, chatId, msgId, text)
                    lastText = text
                    lastEditMs = now
                }
            }
            sleepInterruptible(900L)
        }

        val job = downloadEngine.getJob(jobId) ?: return
        val titleSafe = UrlUtils.escapeHtml(job.title.take(80))
        when (job.status) {
            JobStatus.CANCELLED -> {
                if (msgId != null) editMessage(apiBase, chatId, msgId, "🛑 Cancelled: <b>$titleSafe</b>")
                return
            }
            JobStatus.ERROR -> {
                if (msgId != null) editMessage(apiBase, chatId, msgId, "❌ Failed: <b>$titleSafe</b>\n${UrlUtils.escapeHtml(job.error.orEmpty())}")
                return
            }
            JobStatus.DONE -> Unit
            else -> return
        }

        val file = job.filePath?.let { File(it) }
        if (file == null || !file.isFile) {
            if (msgId != null) editMessage(apiBase, chatId, msgId, "✅ Saved on phone, file missing for upload.")
            return
        }

        if (file.length() > TG_MAX_UPLOAD_BYTES) {
            val encodedName = runCatching { java.net.URLEncoder.encode(file.name, "UTF-8").replace("+", "%20") }.getOrDefault(file.name)
            val lanHint = HostState.snapshot.value.lanUrl?.let { "\nDirect Wi-Fi link: <code>$it/api/files/$encodedName</code>" }.orEmpty()
            if (msgId != null) {
                editMessage(
                    apiBase,
                    chatId,
                    msgId,
                    "✅ <b>Downloaded to host phone!</b>\n" +
                        "<b>$titleSafe</b>\n" +
                        "Size: <code>${job.fileSizeStr}</code> (exceeds Telegram's 50 MB bot limit).\n" +
                        "Saved in <code>Downloads/ClipTube/</code>$lanHint\n\n" +
                        "<i>Tip: pick a lower resolution or shorter clip to receive it right in Telegram.</i>"
                )
            }
            return
        }

        if (msgId != null) {
            editMessage(apiBase, chatId, msgId, "📤 Uploading <b>$titleSafe</b> (${job.fileSizeStr})…")
        }
        val caption = "✅ <b>$titleSafe</b>\n${job.formatLabel} • ${job.rangeLabel} • ${job.fileSizeStr}"
        val uploaded = uploadMedia(apiBase, chatId, file, job.mode == "audio", job.title.take(60), info.channel.take(60), caption)
        if (uploaded) {
            if (msgId != null) editMessage(apiBase, chatId, msgId, "✅ Delivered! <code>${job.fileSizeStr}</code>")
        } else {
            if (msgId != null) editMessage(apiBase, chatId, msgId, "✅ Saved on host phone (Telegram upload failed).")
        }
    }

    private fun uploadMedia(
        apiBase: String,
        chatId: String,
        file: File,
        isAudio: Boolean,
        title: String,
        performer: String,
        caption: String
    ): Boolean {
        val method = if (isAudio) "sendAudio" else "sendVideo"
        val fieldName = if (isAudio) "audio" else "video"
        val mime = when (file.extension.lowercase(Locale.US)) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "opus" -> "audio/ogg"
            else -> if (isAudio) "audio/mpeg" else "video/mp4"
        }
        val builder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("chat_id", chatId)
            .addFormDataPart("caption", caption)
            .addFormDataPart("parse_mode", "HTML")
            .addFormDataPart(fieldName, file.name, file.asRequestBody(mime.toMediaType()))
        if (isAudio) {
            builder.addFormDataPart("title", title)
            if (performer.isNotBlank()) builder.addFormDataPart("performer", performer)
        } else {
            builder.addFormDataPart("supports_streaming", "true")
        }
        val req = Request.Builder()
            .url("$apiBase/$method")
            .post(builder.build())
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                val json = JSONObject(resp.body?.string().orEmpty())
                json.optBoolean("ok")
            }
        } catch (e: Exception) {
            HostState.log("Telegram", "Upload failed: ${e.message}", LogLevel.ERROR)
            false
        }
    }

    private fun sendMessage(apiBase: String, chatId: String, text: String, markup: JSONObject? = null): Long? {
        val body = JSONObject()
            .put("chat_id", chatId)
            .put("text", text)
            .put("parse_mode", "HTML")
            .put("disable_web_page_preview", true)
        if (markup != null) body.put("reply_markup", markup)
        val res = callApi(apiBase, "sendMessage", body)
        return res?.json?.optJSONObject("result")?.optLong("message_id")?.takeIf { it > 0L }
    }

    private fun editMessage(apiBase: String, chatId: String, msgId: Long, text: String, markup: JSONObject? = null) {
        val body = JSONObject()
            .put("chat_id", chatId)
            .put("message_id", msgId)
            .put("text", text)
            .put("parse_mode", "HTML")
            .put("disable_web_page_preview", true)
        if (markup != null) body.put("reply_markup", markup)
        callApi(apiBase, "editMessageText", body)
    }

    private data class ApiResponse(val httpCode: Int, val json: JSONObject)

    private fun callApi(apiBase: String, method: String, payload: JSONObject): ApiResponse? {
        val req = Request.Builder()
            .url("$apiBase/$method")
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
                ApiResponse(resp.code, json)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseInlineRequest(text: String): InlineOpts {
        val low = text.lowercase(Locale.US)
        var mode = if (listOf(" mp3", " audio", "m4a", "wav", "flac", "opus").any { low.contains(it) }) "audio" else "video"
        var audioFormat = "mp3"
        for (af in listOf("mp3", "m4a", "wav", "flac", "opus")) {
            if (Regex("""\b$af\b""").containsMatchIn(low)) {
                audioFormat = af
                mode = "audio"
                break
            }
        }
        val height = Regex("""\b(\d{3,4})p\b""").find(low)?.groupValues?.get(1)?.toIntOrNull()
        val noUrl = UrlUtils.URL_REGEX.replace(text, "").trim()
        var trim = false
        var startSec: Double? = null
        var endSec: Double? = null
        UrlUtils.RANGE_REGEX.find(noUrl)?.let { m ->
            runCatching {
                val s = UrlUtils.parseTimestamp(m.groupValues[1])
                val e = UrlUtils.parseTimestamp(m.groupValues[2])
                if (e > s) {
                    trim = true
                    startSec = s
                    endSec = e
                }
            }
        }
        return InlineOpts(mode, audioFormat, height, trim, startSec, endSec)
    }

    private fun getBatteryPercent(): Int {
        return try {
            val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = status?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = status?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            if (level >= 0 && scale > 0) (level * 100 / scale) else -1
        } catch (_: Exception) {
            -1
        }
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val TG_MAX_UPLOAD_BYTES = 49L * 1024L * 1024L
    }
}
