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
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Backend-only Telegram Bot long-polling engine.
 * Credentials are read strictly from compile-time BuildConfig via AppSettings
 * and are never exposed to or editable from the app frontend or web dashboard.
 */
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
    private val knownUsers = ConcurrentHashMap<String, String>() // chatId -> display label

    private data class BotSession(
        val ownerChatId: String,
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
                    botStatusNote = "Backend Telegram config missing in build."
                )
            }
            HostState.log("Telegram", "Backend Telegram credentials missing in this build.", LogLevel.ERROR)
            return
        }
        HostState.updateSnapshot {
            it.copy(botState = BotConnectionState.STARTING, botStatusNote = "Connecting…")
        }
        pollThread = Thread({ runPollLoop(token) }, "D-DownloaderTelegramPoller").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        pollThread?.interrupt()
        pollThread = null
        HostState.updateSnapshot {
            it.copy(botState = BotConnectionState.STOPPED, botStatusNote = null)
        }
        HostState.log("Telegram", "Bot polling stopped.")
    }

    private fun runPollLoop(token: String) {
        val apiBase = "https://api.telegram.org/bot$token"
        val meResp = callApi(apiBase, "getMe", JSONObject())
        if (meResp == null || !meResp.json.optBoolean("ok")) {
            HostState.updateSnapshot {
                it.copy(
                    botState = BotConnectionState.ERROR,
                    botStatusNote = "Could not connect to Telegram API (check internet)."
                )
            }
            HostState.log("Telegram", "Could not connect to Telegram API (check network).", LogLevel.ERROR)
            running.set(false)
            return
        }

        HostState.updateSnapshot {
            it.copy(
                botState = BotConnectionState.ONLINE,
                botStatusNote = "Connected via internet long-polling",
                lastPollMs = System.currentTimeMillis()
            )
        }
        HostState.log("Telegram", "Bot online (backend auto-configured).", LogLevel.OK)

        var offset = 0L
        var clearedWebhookOnce = false
        val initUpdates = callApi(apiBase, "getUpdates", JSONObject().put("offset", -1).put("timeout", 1))
        if (initUpdates != null && initUpdates.json.optBoolean("ok")) {
            val arr = initUpdates.json.optJSONArray("result")
            if (arr != null && arr.length() > 0) {
                offset = arr.getJSONObject(arr.length() - 1).optLong("update_id") + 1
            }
        }

        var backoffMs = 2500L
        var lastConflictLogMs = 0L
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
                    if (!clearedWebhookOnce && desc.contains("webhook", ignoreCase = true)) {
                        clearedWebhookOnce = true
                        HostState.log("Telegram", "Webhook detected — switching automatically to mobile polling…", LogLevel.WARN)
                        callApi(apiBase, "deleteWebhook", JSONObject().put("drop_pending_updates", false))
                        sleepInterruptible(1500L)
                        continue
                    }
                    HostState.updateSnapshot {
                        it.copy(
                            botState = BotConnectionState.CONFLICT,
                            botStatusNote = "Stop PC/Render bot using this same token so this phone receives messages."
                        )
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastConflictLogMs >= 60_000L) {
                        lastConflictLogMs = now
                        HostState.log("Telegram", "409 Conflict: stop PC/Render (or other phone) polling this bot token.", LogLevel.WARN)
                    }
                    sleepInterruptible(10_000L)
                    continue
                }

                if (!res.json.optBoolean("ok")) {
                    HostState.updateSnapshot {
                        it.copy(
                            botState = BotConnectionState.ERROR,
                            botStatusNote = "Telegram API error (HTTP ${res.httpCode})."
                        )
                    }
                    HostState.log("Telegram", "API error (HTTP ${res.httpCode}).", LogLevel.ERROR)
                    sleepInterruptible(6000L)
                    continue
                }

                backoffMs = 2500L
                if (lastConflictLogMs > 0L) {
                    lastConflictLogMs = 0L
                    HostState.log("Telegram", "Bot conflict cleared — receiving messages!", LogLevel.OK)
                }
                HostState.updateSnapshot {
                    it.copy(
                        botState = BotConnectionState.ONLINE,
                        botStatusNote = "Connected via internet long-polling",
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
            it.copy(botState = BotConnectionState.STOPPED, botStatusNote = null)
        }
    }

    private fun sleepInterruptible(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun isAdmin(chatId: String): Boolean {
        val admins = settings.getAllowedChatIds()
        return admins.isNotEmpty() && chatId in admins
    }

    private fun isBanned(chatId: String): Boolean =
        !isAdmin(chatId) && chatId in settings.getBannedChatIds()

    private fun hasActiveJob(chatId: String): Boolean {
        val jid = activeJobByChat[chatId] ?: return false
        val job = downloadEngine.getJob(jid) ?: return false
        return job.status in listOf(JobStatus.QUEUED, JobStatus.DOWNLOADING, JobStatus.PROCESSING)
    }

    private fun trackUser(chatId: String, msg: JSONObject) {
        val from = msg.optJSONObject("from")
        val username = from?.optString("username").orEmpty().trim()
        val first = from?.optString("first_name").orEmpty().trim()
        val label = when {
            username.isNotEmpty() -> "@$username"
            first.isNotEmpty() -> first
            else -> "User"
        }
        knownUsers[chatId] = label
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

        if (isBanned(chatId)) {
            sendMessage(apiBase, chatId, "⛔ You have been blocked from using this bot.")
            return
        }

        trackUser(chatId, msg)
        val admin = isAdmin(chatId)

        when {
            text.startsWith("/start") || text.startsWith("/help") -> {
                val adminSection = if (admin) {
                    "\n\n<b>Admin commands:</b>\n" +
                        "/status — Host phone status, battery &amp; URLs\n" +
                        "/web — Remote Internet &amp; Wi-Fi Dashboard links\n" +
                        "/users — List recent users &amp; banned count\n" +
                        "/ban &lt;chat_id&gt; — Block a user\n" +
                        "/unban &lt;chat_id&gt; — Unblock a user\n" +
                        "/cancelall — Cancel all active downloads"
                } else ""

                sendMessage(
                    apiBase,
                    chatId,
                    "🎬 <b>D-Downloader Bot Ready!</b>\n\n" +
                        "Send any video or audio link from <b>YouTube, Instagram, Facebook, TikTok, X, Reddit, Vimeo, SoundCloud</b>, or 1,000+ sites.\n\n" +
                        "<b>Quick shortcuts:</b>\n" +
                        "• <code>&lt;url&gt;</code> — Pick resolution / MP3 / clip\n" +
                        "• <code>&lt;url&gt; 720p</code> — Download 720p directly\n" +
                        "• <code>&lt;url&gt; mp3</code> — Download full MP3 directly\n" +
                        "• <code>&lt;url&gt; 00:10-00:30</code> — Download trimmed clip\n" +
                        "• <code>&lt;url&gt; mp3 01:00-02:15</code> — Download MP3 clip\n\n" +
                        "<b>Commands:</b>\n" +
                        "/cancel — Cancel your active download" +
                        adminSection
                )
            }

            text.startsWith("/cancelall") -> {
                if (!admin) {
                    sendMessage(apiBase, chatId, "🔒 Admin only command.")
                    return
                }
                var count = 0
                for (job in downloadEngine.listJobs()) {
                    if (downloadEngine.cancelJob(job.id)) count++
                }
                sendMessage(apiBase, chatId, "🛑 Cancelled <b>$count</b> active download(s).")
            }

            text.startsWith("/cancel") -> {
                val jid = activeJobByChat[chatId]
                if (jid != null && downloadEngine.cancelJob(jid)) {
                    sendMessage(apiBase, chatId, "🛑 Cancelling your active download…")
                } else {
                    sendMessage(apiBase, chatId, "You have no active download to cancel.")
                }
            }

            text.startsWith("/status") -> {
                if (!admin) {
                    sendMessage(apiBase, chatId, "🔒 Admin only command.")
                    return
                }
                val snap = HostState.snapshot.value
                val bat = getBatteryPercent()
                val internetLine = snap.publicUrl ?: "Connecting / disabled"
                val lanLine = snap.lanUrl ?: "Not on Wi-Fi"
                val bannedCount = settings.getBannedChatIds().size
                sendMessage(
                    apiBase,
                    chatId,
                    "📱 <b>D-Downloader Admin Status</b>\n" +
                        "• Mode: <b>Public (admin-controlled)</b>\n" +
                        "• Engine: <code>yt-dlp ${UrlUtils.escapeHtml(snap.ytDlpVersion)}</code>\n" +
                        "• Active jobs: <b>${snap.activeCount}</b>\n" +
                        "• Completed: <b>${snap.totalCompleted}</b>\n" +
                        "• Users seen: <b>${knownUsers.size}</b> (banned: $bannedCount)\n" +
                        "• Phone battery: <b>${if (bat >= 0) "$bat%" else "n/a"}</b>\n" +
                        "• Internet URL: <code>${UrlUtils.escapeHtml(internetLine)}</code>\n" +
                        "• Local Wi-Fi: <code>${UrlUtils.escapeHtml(lanLine)}</code>"
                )
            }

            text.startsWith("/web") -> {
                if (!admin) {
                    sendMessage(apiBase, chatId, "🔒 Admin only command.")
                    return
                }
                val snap = HostState.snapshot.value
                val parts = mutableListOf<String>()
                snap.publicUrl?.let {
                    parts += "🌍 <b>Internet (works anywhere):</b>\n<code>$it</code>"
                }
                snap.lanUrl?.let {
                    parts += "📶 <b>Same Wi-Fi:</b>\n<code>$it</code>"
                }
                if (parts.isNotEmpty()) {
                    val pinNote = if (settings.lanPin.isNotEmpty()) "\n\n🔒 Protected by your dashboard Access PIN." else ""
                    sendMessage(apiBase, chatId, parts.joinToString("\n\n") + pinNote)
                } else {
                    sendMessage(apiBase, chatId, "Remote dashboard URL is still connecting — try again in a few seconds.")
                }
            }

            text.startsWith("/users") -> {
                if (!admin) {
                    sendMessage(apiBase, chatId, "🔒 Admin only command.")
                    return
                }
                val banned = settings.getBannedChatIds()
                if (knownUsers.isEmpty()) {
                    sendMessage(apiBase, chatId, "👥 No users tracked since startup. Banned: <b>${banned.size}</b>")
                } else {
                    val lines = knownUsers.entries.take(25).joinToString("\n") { (id, lbl) ->
                        val tag = when {
                            isAdmin(id) -> " (admin)"
                            id in banned -> " (banned)"
                            else -> ""
                        }
                        "• <code>$id</code> — ${UrlUtils.escapeHtml(lbl)}$tag"
                    }
                    sendMessage(
                        apiBase,
                        chatId,
                        "👥 <b>Recent Users (${knownUsers.size})</b>\n$lines\n\n<i>Use /ban &lt;id&gt; or /unban &lt;id&gt;.</i>"
                    )
                }
            }

            text.startsWith("/ban") -> {
                if (!admin) {
                    sendMessage(apiBase, chatId, "🔒 Admin only command.")
                    return
                }
                val targetId = text.removePrefix("/ban").trim()
                if (targetId.isEmpty() || !targetId.matches(Regex("""^-?\d+$"""))) {
                    sendMessage(apiBase, chatId, "Usage: <code>/ban &lt;chat_id&gt;</code>")
                    return
                }
                if (isAdmin(targetId)) {
                    sendMessage(apiBase, chatId, "Cannot ban an admin account.")
                    return
                }
                settings.banChatId(targetId)
                HostState.log("Telegram", "Admin banned user $targetId", LogLevel.WARN)
                sendMessage(apiBase, chatId, "🚫 Banned <code>$targetId</code>.")
            }

            text.startsWith("/unban") -> {
                if (!admin) {
                    sendMessage(apiBase, chatId, "🔒 Admin only command.")
                    return
                }
                val targetId = text.removePrefix("/unban").trim()
                if (targetId.isEmpty()) {
                    sendMessage(apiBase, chatId, "Usage: <code>/unban &lt;chat_id&gt;</code>")
                    return
                }
                val removed = settings.unbanChatId(targetId)
                sendMessage(
                    apiBase,
                    chatId,
                    if (removed) "✅ Unbanned <code>$targetId</code>." else "<code>$targetId</code> was not banned."
                )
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

        if (!isAdmin(chatId) && hasActiveJob(chatId)) {
            sendMessage(apiBase, chatId, "⏳ You already have a download in progress. Wait for it to finish or send /cancel.")
            return
        }

        val rawUrl = urlMatch.value
        val opts = parseInlineRequest(text)
        val statusMsgId = sendMessage(apiBase, chatId, "🔎 Fetching media details &amp; qualities…")
        try {
            val info = downloadEngine.fetchVideoInfo(rawUrl)
            val key = (System.currentTimeMillis() % 10_000_000L).toString()
            val session = BotSession(chatId, info, opts.trim, opts.startSec, opts.endSec)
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

        if (isBanned(chatId)) {
            callApi(
                apiBase,
                "answerCallbackQuery",
                JSONObject().put("callback_query_id", cbId).put("text", "Blocked").put("show_alert", true)
            )
            return
        }
        callApi(apiBase, "answerCallbackQuery", JSONObject().put("callback_query_id", cbId))

        val parts = data.split("|")
        if (parts.isEmpty()) return

        if (parts[0] == "clip" && parts.size == 2) {
            val key = parts[1]
            val session = synchronized(sessionsLock) { sessions[key] }
            if (session == null || (session.ownerChatId != chatId && !isAdmin(chatId))) {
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
            if (session == null || (session.ownerChatId != chatId && !isAdmin(chatId))) {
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
                    requestedBy = "telegram"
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
            if (isAdmin(chatId)) {
                val encodedName = runCatching { URLEncoder.encode(file.name, "UTF-8").replace("+", "%20") }.getOrDefault(file.name)
                val snap = HostState.snapshot.value
                val pinQuery = if (settings.lanPin.isNotEmpty()) "?pin=${URLEncoder.encode(settings.lanPin, "UTF-8")}" else ""
                val remoteBase = snap.publicUrl ?: snap.lanUrl
                val label = if (snap.publicUrl != null) "Direct Internet link" else "Direct Wi-Fi link"
                val dlHint = remoteBase?.let { "\n$label:\n<code>$it/api/files/$encodedName$pinQuery</code>" }.orEmpty()
                if (msgId != null) {
                    editMessage(
                        apiBase,
                        chatId,
                        msgId,
                        "✅ <b>Downloaded to host phone!</b>\n" +
                            "<b>$titleSafe</b>\n" +
                            "Size: <code>${job.fileSizeStr}</code> (exceeds Telegram's 50 MB bot limit).\n" +
                            "Saved in <code>Downloads/D-Downloader/</code>$dlHint\n\n" +
                            "<i>Tip: pick a lower resolution or shorter clip to receive it right in Telegram.</i>"
                    )
                }
            } else {
                if (msgId != null) {
                    editMessage(
                        apiBase,
                        chatId,
                        msgId,
                        "⚠️ <b>File too large for Telegram (${job.fileSizeStr})</b>\n" +
                            "Telegram limits bot uploads to 50 MB.\n\n" +
                            "<i>Please choose a lower resolution (e.g. 360p/480p), MP3 audio, or a shorter clip.</i>"
                    )
                }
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
