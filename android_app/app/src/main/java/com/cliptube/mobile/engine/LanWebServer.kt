package com.cliptube.mobile.engine

import com.cliptube.mobile.data.AppSettings
import com.cliptube.mobile.data.DownloadRequestSpec
import com.cliptube.mobile.data.LogLevel
import com.cliptube.mobile.state.HostState
import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileInputStream
import java.net.URLDecoder
import java.util.Locale

class LanWebServer(
    port: Int,
    private val settings: AppSettings,
    private val downloadEngine: DownloadEngine
) : NanoHTTPD("0.0.0.0", port) {

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        val method = session.method

        return try {
            when {
                method == Method.GET && (uri == "/" || uri == "/index.html") ->
                    newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", DASHBOARD_HTML)

                method == Method.GET && uri == "/api/health" -> {
                    val snap = HostState.snapshot.value
                    jsonResponse(
                        JSONObject()
                            .put("ok", true)
                            .put("engine_ready", snap.engineReady)
                            .put("yt_dlp_version", snap.ytDlpVersion)
                            .put("bot_state", snap.botState.name)
                            .put("tunnel_state", snap.tunnelState.name)
                            .put("pin_required", settings.lanPin.isNotEmpty())
                            .put("active_jobs", snap.activeCount)
                            .put("completed_downloads", snap.totalCompleted)
                    )
                }

                uri.startsWith("/api/") && !isAuthorized(session) ->
                    jsonResponse(
                        JSONObject().put("ok", false).put("error", "PIN required. Enter the LAN PIN from the host phone."),
                        Response.Status.UNAUTHORIZED
                    )

                method == Method.POST && uri == "/api/info" -> {
                    val body = readJsonBody(session)
                    val url = body.optString("url")
                    val info = downloadEngine.fetchVideoInfo(url)
                    val resArr = JSONArray()
                    info.resolutions.forEach { r ->
                        resArr.put(
                            JSONObject()
                                .put("height", r.height)
                                .put("label", r.label)
                                .put("estimated_size_str", r.estimatedSizeStr ?: "")
                        )
                    }
                    jsonResponse(
                        JSONObject().put("ok", true).put(
                            "video",
                            JSONObject()
                                .put("url", info.url)
                                .put("title", info.title)
                                .put("platform", info.platform)
                                .put("channel", info.channel)
                                .put("thumbnail", info.thumbnail ?: "")
                                .put("duration_str", info.durationStr)
                                .put("is_audio_only", info.isAudioOnly)
                                .put("resolutions", resArr)
                        )
                    )
                }

                method == Method.POST && uri == "/api/download" -> {
                    val body = readJsonBody(session)
                    val startRaw = body.optString("start_time").trim()
                    val endRaw = body.optString("end_time").trim()
                    val trim = body.optBoolean("trim", false) && startRaw.isNotEmpty() && endRaw.isNotEmpty()
                    val startSec = if (trim) UrlUtils.parseTimestamp(startRaw) else null
                    val endSec = if (trim) UrlUtils.parseTimestamp(endRaw) else null
                    if (trim && (startSec == null || endSec == null || endSec <= startSec)) {
                        return jsonResponse(
                            JSONObject().put("ok", false).put("error", "End timestamp must be after start timestamp."),
                            Response.Status.BAD_REQUEST
                        )
                    }
                    val heightVal = body.optInt("height", 0).takeIf { it > 0 }
                    val job = downloadEngine.startJob(
                        DownloadRequestSpec(
                            url = body.optString("url"),
                            title = body.optString("title").takeIf { it.isNotBlank() },
                            platform = body.optString("platform").takeIf { it.isNotBlank() },
                            mode = body.optString("mode", "video"),
                            height = heightVal,
                            audioFormat = body.optString("audio_format", "mp3"),
                            audioBitrate = body.optString("audio_bitrate", "192"),
                            trim = trim,
                            startTimeSec = startSec,
                            endTimeSec = endSec,
                            source = "lan",
                            requestedBy = session.remoteIpAddress ?: "lan_device"
                        )
                    )
                    jsonResponse(
                        JSONObject().put("ok", true).put("job", jobToJson(job)),
                        Response.Status.ACCEPTED
                    )
                }

                method == Method.GET && uri == "/api/jobs" -> {
                    val arr = JSONArray()
                    downloadEngine.listJobs().forEach { arr.put(jobToJson(it)) }
                    jsonResponse(JSONObject().put("ok", true).put("jobs", arr))
                }

                method == Method.POST && uri.startsWith("/api/jobs/") && uri.endsWith("/cancel") -> {
                    val jobId = uri.removePrefix("/api/jobs/").removeSuffix("/cancel")
                    val ok = downloadEngine.cancelJob(jobId)
                    if (ok) jsonResponse(JSONObject().put("ok", true))
                    else jsonResponse(JSONObject().put("ok", false).put("error", "Job not active."), Response.Status.NOT_FOUND)
                }

                method == Method.GET && uri == "/api/history" -> {
                    val arr = JSONArray()
                    downloadEngine.listHistory().forEach { item ->
                        arr.put(
                            JSONObject()
                                .put("filename", item.filename)
                                .put("title", item.title)
                                .put("platform", item.platform)
                                .put("mode", item.mode)
                                .put("format_label", item.formatLabel)
                                .put("range_label", item.rangeLabel)
                                .put("source", item.source)
                                .put("filesize_str", item.fileSizeStr)
                        )
                    }
                    jsonResponse(JSONObject().put("ok", true).put("history", arr))
                }

                method == Method.GET && uri.startsWith("/api/files/") -> {
                    val rawName = URLDecoder.decode(uri.removePrefix("/api/files/"), "UTF-8")
                    val file = downloadEngine.resolveFile(rawName)
                        ?: return jsonResponse(
                            JSONObject().put("ok", false).put("error", "File not found."),
                            Response.Status.NOT_FOUND
                        )
                    val mime = when (file.extension.lowercase(Locale.US)) {
                        "mp3" -> "audio/mpeg"
                        "m4a" -> "audio/mp4"
                        "wav" -> "audio/wav"
                        "flac" -> "audio/flac"
                        "opus" -> "audio/ogg"
                        "webm" -> "video/webm"
                        "mkv" -> "video/x-matroska"
                        else -> "video/mp4"
                    }
                    val resp = newFixedLengthResponse(Response.Status.OK, mime, FileInputStream(file), file.length())
                    resp.addHeader("Content-Disposition", "attachment; filename=\"${file.name.replace("\"", "_")}\"")
                    resp
                }

                else -> jsonResponse(
                    JSONObject().put("ok", false).put("error", "Not found"),
                    Response.Status.NOT_FOUND
                )
            }
        } catch (ex: IllegalArgumentException) {
            jsonResponse(
                JSONObject().put("ok", false).put("error", ex.message ?: "Bad request"),
                Response.Status.BAD_REQUEST
            )
        } catch (ex: Throwable) {
            HostState.log("LAN", "Error on $uri: ${ex.message}", LogLevel.WARN)
            jsonResponse(
                JSONObject().put("ok", false).put("error", ex.message ?: "Server error"),
                Response.Status.INTERNAL_ERROR
            )
        }
    }

    private fun isAuthorized(session: IHTTPSession): Boolean {
        val pin = settings.lanPin
        if (pin.isEmpty()) return true
        val headerPin = session.headers["x-cliptube-pin"]?.trim()
        val queryPin = session.parameters["pin"]?.firstOrNull()?.trim()
        return headerPin == pin || queryPin == pin
    }

    private fun readJsonBody(session: IHTTPSession): JSONObject {
        val files = HashMap<String, String>()
        session.parseBody(files)
        val raw = files["postData"].orEmpty()
        return if (raw.isBlank()) JSONObject() else JSONObject(raw)
    }

    private fun jobToJson(job: com.cliptube.mobile.data.DownloadJob) = JSONObject()
        .put("id", job.id)
        .put("title", job.title)
        .put("platform", job.platform)
        .put("format_label", job.formatLabel)
        .put("range_label", job.rangeLabel)
        .put("source", job.source)
        .put("status", job.status.name.lowercase(Locale.US))
        .put("stage", job.stage)
        .put("progress", job.progress.toDouble())
        .put("eta_str", job.etaStr ?: "")
        .put("filename", job.filename ?: "")
        .put("filesize_str", job.fileSizeStr)
        .put("error", job.error ?: "")

    private fun jsonResponse(obj: JSONObject, status: Response.Status = Response.Status.OK): Response {
        val resp = newFixedLengthResponse(status, "application/json; charset=utf-8", obj.toString())
        resp.addHeader("Cache-Control", "no-store")
        return resp
    }

    companion object {
        private val DASHBOARD_HTML = """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1" />
<title>ClipTube Remote Dashboard</title>
<style>
  :root {
    --bg: #0f1115; --card: #171a21; --line: #272b36; --text: #f3f4f6;
    --muted: #9ca3af; --red: #ff4655; --coral: #ff6b4a; --ok: #22c55e; --warn: #f59e0b;
  }
  * { box-sizing: border-box; }
  body { margin: 0; font-family: system-ui, -apple-system, sans-serif; background: var(--bg); color: var(--text); }
  .wrap { max-width: 780px; margin: 0 auto; padding: 18px 16px 48px; }
  header { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 18px; }
  .brand { display: flex; align-items: center; gap: 10px; font-weight: 800; font-size: 20px; }
  .logo { width: 34px; height: 34px; border-radius: 10px; background: linear-gradient(135deg,var(--red),var(--coral)); display: grid; place-items: center; }
  .pill { font-size: 12px; padding: 6px 10px; border-radius: 999px; background: var(--card); border: 1px solid var(--line); color: var(--muted); }
  .card { background: var(--card); border: 1px solid var(--line); border-radius: 16px; padding: 16px; margin-bottom: 14px; }
  h2 { font-size: 15px; margin: 0 0 12px; color: #e5e7eb; }
  input, select, button { font: inherit; }
  input, select { width: 100%; background: #0c0e12; color: var(--text); border: 1px solid var(--line); border-radius: 10px; padding: 11px 12px; }
  .row { display: flex; gap: 10px; }
  .row > * { flex: 1; }
  .btn { border: 0; border-radius: 10px; padding: 11px 16px; font-weight: 700; cursor: pointer; background: linear-gradient(135deg,var(--red),var(--coral)); color: #fff; }
  .btn.ghost { background: #232734; color: #e5e7eb; }
  .btn:disabled { opacity: .6; cursor: wait; }
  .err { color: #fca5a5; font-size: 13px; margin-top: 8px; }
  .chips { display: flex; flex-wrap: wrap; gap: 8px; margin: 10px 0; }
  .chip { background: #232734; border: 1px solid var(--line); color: var(--text); border-radius: 999px; padding: 7px 12px; font-size: 13px; cursor: pointer; }
  .chip.active { background: var(--red); border-color: var(--red); }
  .job { padding: 10px 0; border-top: 1px solid var(--line); }
  .job:first-child { border-top: 0; padding-top: 0; }
  .bar { height: 6px; background: #232734; border-radius: 99px; overflow: hidden; margin: 6px 0; }
  .bar > div { height: 100%; background: linear-gradient(90deg,var(--red),var(--coral)); transition: width .3s; }
  .muted { color: var(--muted); font-size: 12px; }
  a.dl { color: #ff8a73; text-decoration: none; font-weight: 600; font-size: 13px; }
  .hidden { display: none !important; }
</style>
</head>
<body>
<div class="wrap">
  <header>
    <div class="brand"><div class="logo">▶</div><span>Clip<span style="color:#ff5a52">Tube</span> <span style="font-size:12px;color:#9ca3af;font-weight:600">LAN</span></span></div>
    <div id="statusPill" class="pill">Connecting…</div>
  </header>

  <div id="pinCard" class="card hidden">
    <h2>🔒 Access PIN Required</h2>
    <div class="row">
      <input id="pinInput" type="password" placeholder="Enter LAN PIN from host phone" />
      <button class="btn" style="flex:0 0 auto" onclick="savePin()">Unlock</button>
    </div>
  </div>

  <div class="card">
    <h2>Fetch Media on Host Phone</h2>
    <div class="row">
      <input id="urlInput" type="url" placeholder="Paste YouTube, Instagram, TikTok, X, Reddit link…" />
      <button id="fetchBtn" class="btn" style="flex:0 0 auto" onclick="fetchInfo()">Fetch</button>
    </div>
    <div id="fetchErr" class="err hidden"></div>

    <div id="mediaPanel" class="hidden" style="margin-top:14px;border-top:1px solid var(--line);padding-top:12px">
      <div id="mediaTitle" style="font-weight:700;margin-bottom:4px"></div>
      <div id="mediaMeta" class="muted" style="margin-bottom:10px"></div>
      <div class="chips">
        <button id="modeVideo" class="chip active" onclick="setMode('video')">📹 Video (MP4)</button>
        <button id="modeAudio" class="chip" onclick="setMode('audio')">🎵 Audio (MP3)</button>
      </div>
      <div id="videoOpts" class="row" style="margin-bottom:10px">
        <select id="resSelect"></select>
      </div>
      <div id="audioOpts" class="row hidden" style="margin-bottom:10px">
        <select id="audioBitrate">
          <option value="320">MP3 320 kbps</option>
          <option value="192" selected>MP3 192 kbps</option>
          <option value="128">MP3 128 kbps</option>
        </select>
      </div>
      <div class="row" style="margin-bottom:10px">
        <input id="startInput" placeholder="Clip start (optional, e.g. 00:10)" />
        <input id="endInput" placeholder="Clip end (optional, e.g. 00:45)" />
      </div>
      <button class="btn" style="width:100%" onclick="startDownload()">Start Download on Host Phone</button>
    </div>
  </div>

  <div class="card">
    <h2>Active Downloads</h2>
    <div id="jobsList" class="muted">No active jobs.</div>
  </div>

  <div class="card">
    <h2>Completed Files</h2>
    <div id="historyList" class="muted">No files yet.</div>
  </div>
</div>

<script>
let pin = localStorage.getItem('ct_lan_pin') || '';
let mode = 'video';
let currentVideo = null;

function hdrs() {
  const h = { 'Content-Type': 'application/json' };
  if (pin) h['X-ClipTube-Pin'] = pin;
  return h;
}
function savePin() {
  pin = document.getElementById('pinInput').value.trim();
  localStorage.setItem('ct_lan_pin', pin);
  document.getElementById('pinCard').classList.add('hidden');
  poll();
}
function setMode(m) {
  mode = m;
  document.getElementById('modeVideo').classList.toggle('active', m === 'video');
  document.getElementById('modeAudio').classList.toggle('active', m === 'audio');
  document.getElementById('videoOpts').classList.toggle('hidden', m !== 'video');
  document.getElementById('audioOpts').classList.toggle('hidden', m !== 'audio');
}
async function fetchInfo() {
  const errEl = document.getElementById('fetchErr');
  errEl.classList.add('hidden');
  const btn = document.getElementById('fetchBtn');
  btn.disabled = true; btn.textContent = '…';
  try {
    const r = await fetch('/api/info', { method:'POST', headers:hdrs(), body:JSON.stringify({ url: document.getElementById('urlInput').value.trim() }) });
    const d = await r.json();
    if (!d.ok) throw new Error(d.error || 'Failed');
    currentVideo = d.video;
    document.getElementById('mediaTitle').textContent = d.video.title;
    document.getElementById('mediaMeta').textContent = d.video.platform + ' • ' + d.video.channel + ' • ' + d.video.duration_str;
    const sel = document.getElementById('resSelect');
    sel.innerHTML = '<option value="0">Best Available MP4</option>';
    (d.video.resolutions || []).forEach(x => {
      const o = document.createElement('option');
      o.value = x.height;
      o.textContent = x.label + (x.estimated_size_str ? ' (~' + x.estimated_size_str + ')' : '');
      sel.appendChild(o);
    });
    document.getElementById('mediaPanel').classList.remove('hidden');
  } catch (e) {
    errEl.textContent = e.message;
    errEl.classList.remove('hidden');
  } finally {
    btn.disabled = false; btn.textContent = 'Fetch';
  }
}
async function startDownload() {
  if (!currentVideo) return;
  const s = document.getElementById('startInput').value.trim();
  const e = document.getElementById('endInput').value.trim();
  const r = await fetch('/api/download', {
    method: 'POST', headers: hdrs(),
    body: JSON.stringify({
      url: currentVideo.url,
      title: currentVideo.title,
      platform: currentVideo.platform,
      mode,
      height: mode === 'video' ? parseInt(document.getElementById('resSelect').value || '0', 10) : 0,
      audio_format: 'mp3',
      audio_bitrate: document.getElementById('audioBitrate').value,
      trim: !!(s && e),
      start_time: s,
      end_time: e
    })
  });
  const d = await r.json();
  if (!d.ok) alert(d.error || 'Could not start download');
  else poll();
}
async function cancelJob(id) {
  await fetch('/api/jobs/' + id + '/cancel', { method:'POST', headers:hdrs() });
  poll();
}
function esc(t) { return String(t || '').replace(/[&<>"]/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c])); }
async function poll() {
  try {
    const hr = await fetch('/api/health');
    const h = await hr.json();
    const bot = h.bot_state === 'ONLINE' ? 'Online' : h.bot_state;
    document.getElementById('statusPill').textContent = 'Bot: ' + bot + ' • yt-dlp ' + h.yt_dlp_version;
    if (h.pin_required && !pin) { document.getElementById('pinCard').classList.remove('hidden'); return; }

    const jr = await fetch('/api/jobs', { headers:hdrs() });
    if (jr.status === 401) { document.getElementById('pinCard').classList.remove('hidden'); return; }
    const jd = await jr.json();
    const jobsEl = document.getElementById('jobsList');
    if (!jd.jobs || !jd.jobs.length) jobsEl.innerHTML = '<div class="muted">No active jobs.</div>';
    else jobsEl.innerHTML = jd.jobs.map(j => {
      const active = ['queued','downloading','processing'].includes(j.status);
      return '<div class="job"><div style="display:flex;justify-content:space-between;gap:8px"><strong>' + esc(j.title) + '</strong>' +
        (active ? '<button class="btn ghost" style="padding:4px 10px;font-size:12px" onclick="cancelJob(\'' + esc(j.id) + '\')">Cancel</button>' : '<span class="muted">' + esc(j.status) + '</span>') +
        '</div><div class="bar"><div style="width:' + Math.round(j.progress || 0) + '%"></div></div>' +
        '<div class="muted">' + esc(j.format_label) + ' • ' + esc(j.stage) + (j.eta_str ? ' • ETA ' + esc(j.eta_str) : '') + (j.error ? ' • ' + esc(j.error) : '') + '</div></div>';
    }).join('');

    const fr = await fetch('/api/history', { headers:hdrs() });
    const fd = await fr.json();
    const histEl = document.getElementById('historyList');
    if (!fd.history || !fd.history.length) histEl.innerHTML = '<div class="muted">No files yet.</div>';
    else histEl.innerHTML = fd.history.map(f => {
      const qp = pin ? ('?pin=' + encodeURIComponent(pin)) : '';
      return '<div class="job" style="display:flex;justify-content:space-between;align-items:center;gap:10px">' +
        '<div><div style="font-weight:600">' + esc(f.title) + '</div><div class="muted">' + esc(f.format_label) + ' • ' + esc(f.range_label) + ' • ' + esc(f.filesize_str) + '</div></div>' +
        '<a class="dl" href="/api/files/' + encodeURIComponent(f.filename) + qp + '">Download</a></div>';
    }).join('');
  } catch (e) {
    document.getElementById('statusPill').textContent = 'Offline';
  }
}
poll();
setInterval(poll, 2500);
</script>
</body>
</html>
        """.trimIndent()
    }
}
