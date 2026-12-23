(() => {
  "use strict";

  const state = {
    video: null,
    mode: "video",         // "video" | "audio"
    rangeMode: "full",     // "full" | "clip"
    container: "mp4",      // "mp4" | "mkv" | "webm"
    selectedHeight: null,  // null = best
    selectedFps: null,
    rawFormatId: null,
    rawFilter: "all",
    audioFormat: "mp3",    // "mp3" | "m4a" | "wav" | "flac" | "opus"
    audioBitrate: "320",   // "320" | "256" | "192" | "128" | "vbr"
    startSec: 0,
    endSec: 30,
    activeJobs: new Map(),
    autoDownloaded: new Set(),
    pollTimer: null,
    ytPlayer: null,
    ytReady: false,
    playerTicker: null,
    health: null,
  };

  // DOM helpers
  const $ = (id) => document.getElementById(id);

  const els = {
    urlInput: $("urlInput"),
    clearUrlBtn: $("clearUrlBtn"),
    pasteBtn: $("pasteBtn"),
    fetchForm: $("fetchForm"),
    fetchBtn: $("fetchBtn"),
    fetchError: $("fetchError"),
    ffmpegWarning: $("ffmpegWarning"),
    emptyHints: $("emptyHints"),
    workspace: $("workspace"),
    videoThumb: $("videoThumb"),
    durationBadge: $("durationBadge"),
    thumbStage: $("thumbStage"),
    playerStage: $("playerStage"),
    playerControls: $("playerControls"),
    loadPlayerBtn: $("loadPlayerBtn"),
    closePlayerBtn: $("closePlayerBtn"),
    setStartNowBtn: $("setStartNowBtn"),
    setEndNowBtn: $("setEndNowBtn"),
    playerTimeNow: $("playerTimeNow"),
    platformBadge: $("platformBadge"),
    liveBadge: $("liveBadge"),
    uploadDate: $("uploadDate"),
    videoTitle: $("videoTitle"),
    videoChannel: $("videoChannel"),
    videoViews: $("videoViews"),
    videoDurationMeta: $("videoDurationMeta"),
    videoDesc: $("videoDesc"),
    chaptersWrap: $("chaptersWrap"),
    chaptersList: $("chaptersList"),
    trimPanel: $("trimPanel"),
    accurateCutToggle: $("accurateCutToggle"),
    clipDurationBadge: $("clipDurationBadge"),
    startSlider: $("startSlider"),
    endSlider: $("endSlider"),
    rangeFill: $("rangeFill"),
    midTick: $("midTick"),
    endTick: $("endTick"),
    startInput: $("startInput"),
    endInput: $("endInput"),
    trimError: $("trimError"),
    videoOptions: $("videoOptions"),
    audioOptions: $("audioOptions"),
    resolutionGrid: $("resolutionGrid"),
    codecPrefWrap: $("codecPrefWrap"),
    codecPrefSelect: $("codecPrefSelect"),
    subtitleWrap: $("subtitleWrap"),
    subtitleSelect: $("subtitleSelect"),
    rawCount: $("rawCount"),
    rawSelectedBadge: $("rawSelectedBadge"),
    clearRawBtn: $("clearRawBtn"),
    rawTableBody: $("rawTableBody"),
    sourceAudioInfo: $("sourceAudioInfo"),
    bitrateGrid: $("bitrateGrid"),
    losslessNote: $("losslessNote"),
    embedMetaToggle: $("embedMetaToggle"),
    summaryPill: $("summaryPill"),
    etaEstimateLine: $("etaEstimateLine"),
    downloadBtn: $("downloadBtn"),
    downloadBtnLabel: $("downloadBtnLabel"),
    jobsSection: $("jobsSection"),
    jobsList: $("jobsList"),
    historySection: $("historySection"),
    historyList: $("historyList"),
    openFolderBtn: $("openFolderBtn"),
    historyFolderBtn: $("historyFolderBtn"),
    healthPill: $("healthPill"),
    healthText: $("healthText"),
    healthPopover: $("healthPopover"),
    healthDetails: $("healthDetails"),
    closePopoverBtn: $("closePopoverBtn"),
    cookiesBrowserSelect: $("cookiesBrowserSelect"),
    manageCookiesBtn: $("manageCookiesBtn"),
    cookiesModal: $("cookiesModal"),
    closeCookiesModal: $("closeCookiesModal"),
    cancelCookiesBtn: $("cancelCookiesBtn"),
    saveCookiesBtn: $("saveCookiesBtn"),
    deleteCookiesBtn: $("deleteCookiesBtn"),
    cookiesFileInput: $("cookiesFileInput"),
    cookiesTextarea: $("cookiesTextarea"),
    syncBrowserSelect: $("syncBrowserSelect"),
    syncCookiesBtn: $("syncCookiesBtn"),
    syncStatusMsg: $("syncStatusMsg"),
    copyVercelB64Btn: $("copyVercelB64Btn"),
    toast: $("toast"),
  };

  let toastTimer = null;
  function showToast(msg, ms = 3200) {
    els.toast.textContent = msg;
    els.toast.classList.remove("hidden");
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => els.toast.classList.add("hidden"), ms);
  }

  function formatTime(sec) {
    sec = Math.max(0, Math.floor(Number(sec) || 0));
    const h = Math.floor(sec / 3600);
    const m = Math.floor((sec % 3600) / 60);
    const s = sec % 60;
    const pad = (n) => String(n).padStart(2, "0");
    return h > 0 ? `${pad(h)}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`;
  }

  function parseTime(str) {
    const t = String(str || "").trim();
    if (!t) return NaN;
    if (/^\d+(\.\d+)?$/.test(t)) return Number(t);
    const parts = t.split(":");
    if (parts.length !== 2 && parts.length !== 3) return NaN;
    const nums = parts.map(Number);
    if (nums.some((n) => !Number.isFinite(n) || n < 0)) return NaN;
    if (nums.length === 2) return nums[0] * 60 + nums[1];
    return nums[0] * 3600 + nums[1] * 60 + nums[2];
  }

  function formatViews(n) {
    if (!n && n !== 0) return "";
    if (n >= 1e9) return `${(n / 1e9).toFixed(1)}B views`;
    if (n >= 1e6) return `${(n / 1e6).toFixed(1)}M views`;
    if (n >= 1e3) return `${(n / 1e3).toFixed(1)}K views`;
    return `${n.toLocaleString()} views`;
  }

  function formatBytes(bytes) {
    if (!bytes || bytes <= 0) return "—";
    const units = ["B", "KB", "MB", "GB"];
    let val = Number(bytes);
    for (const u of units) {
      if (val < 1024 || u === units[units.length - 1]) {
        return u === "B" ? `${Math.round(val)} B` : `${val.toFixed(1)} ${u}`;
      }
      val /= 1024;
    }
    return "—";
  }

  function escapeHtml(s) {
    return String(s ?? "")
      .replaceAll("&", "&amp;")
      .replaceAll("<", "&lt;")
      .replaceAll(">", "&gt;")
      .replaceAll('"', "&quot;");
  }

  // ---- Health & History ----
  async function loadHealth() {
    try {
      const res = await fetch("/api/health");
      const data = await res.json();
      state.health = data;
      const ffOk = Boolean(data.ffmpeg && data.ffmpeg.available);
      const hasRestart = Boolean(data.restart_needed);
      els.healthPill.className = `health-pill ${ffOk && !hasRestart ? "ok" : "warn"}`;
      els.healthText.textContent = hasRestart
        ? `Restart to load yt-dlp ${data.yt_dlp_installed_version}`
        : ffOk
          ? `Ready · yt-dlp ${data.yt_dlp_version}`
          : `FFmpeg missing`;

      els.ffmpegWarning.classList.toggle("hidden", ffOk);
      els.deleteCookiesBtn.classList.toggle("hidden", !data.cookies_txt);
      els.manageCookiesBtn.textContent = data.cookies_txt ? "Server cookies ✓" : "Upload cookies.txt";

      const tg = data.telegram || {};
      const tgLabel = !tg.enabled
        ? "Not configured"
        : tg.running
          ? `@${escapeHtml(tg.bot_username || "bot")} (Online)`
          : "Offline / connecting";
      const cookiesLabel = !data.cookies_txt
        ? "None"
        : data.cookies_source === "env"
          ? "Active (server env)"
          : "Active (server cookies.txt)";

      els.healthDetails.innerHTML = `
        <div class="kv"><span>yt-dlp (running)</span><code>${escapeHtml(data.yt_dlp_version)}</code></div>
        ${hasRestart ? `<div class="kv"><span>yt-dlp (installed)</span><code>${escapeHtml(data.yt_dlp_installed_version)} (restart app)</code></div>` : ""}
        <div class="kv"><span>FFmpeg</span><code>${ffOk ? escapeHtml(data.ffmpeg.version || "ready") + " (" + escapeHtml(data.ffmpeg.source) + ")" : "Not found"}</code></div>
        <div class="kv"><span>Internet Speed</span><code>${data.measured_speed_str ? escapeHtml(data.measured_speed_str) : "Measuring on 1st download"}</code></div>
        <div class="kv"><span>Downloads Tried</span><code>${Number(data.total_downloads || 0).toLocaleString()} (${Number(data.completed_downloads || 0).toLocaleString()} done)</code></div>
        <div class="kv"><span>Telegram Bot</span><code>${tgLabel}</code></div>
        <div class="kv"><span>cookies.txt</span><code>${cookiesLabel}</code></div>
        <div class="kv"><span>MP3 Tags</span><code>${data.mutagen ? "Enabled (mutagen)" : "Disabled"}</code></div>
        <div class="kv"><span>Save Path</span><code title="${escapeHtml(data.downloads_dir)}">./downloads</code></div>
        <button id="updateEngineBtn" class="update-btn" type="button">Update yt-dlp now</button>
      `;

      const updateBtn = $("updateEngineBtn");
      if (updateBtn) {
        updateBtn.addEventListener("click", triggerEngineUpdate);
      }
    } catch {
      els.healthPill.className = "health-pill warn";
      els.healthText.textContent = "Server offline";
    }
  }

  async function loadHistory() {
    try {
      const res = await fetch("/api/history");
      const data = await res.json();
      renderHistory(data.history || []);
    } catch {
      // ignore
    }
  }

  function renderHistory(items) {
    if (!items.length) {
      els.historySection.classList.add("hidden");
      return;
    }
    els.historySection.classList.remove("hidden");
    els.historyList.innerHTML = items.map((item) => {
      const safeName = encodeURIComponent(item.filename);
      const badgeCls = item.mode === "audio" ? "badge-cyan" : "badge-accent";
      return `
        <div class="history-card">
          <img class="history-thumb" src="${escapeHtml(item.thumbnail || "")}" alt="" loading="lazy" />
          <div class="history-info">
            <div class="history-title" title="${escapeHtml(item.title)}">${escapeHtml(item.title)}</div>
            <div class="job-meta">
              ${item.platform ? `<span class="badge">${escapeHtml(item.platform)}</span>` : ""}
              <span class="badge ${badgeCls}">${escapeHtml(item.format_label || item.container)}</span>
              <span class="badge">${escapeHtml(item.range_label || "Full")}</span>
              <span class="mono">${escapeHtml(item.filesize_str || "")}</span>
            </div>
          </div>
          <div class="history-actions">
            <a class="dl-link" href="/api/files/${safeName}" download>Save</a>
            <button class="del-btn" type="button" data-delete="${escapeHtml(item.filename)}" title="Delete file">&times;</button>
          </div>
        </div>
      `;
    }).join("");

    els.historyList.querySelectorAll("[data-delete]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const fname = btn.getAttribute("data-delete");
        if (!confirm(`Delete "${fname}" from downloads?`)) return;
        const r = await fetch(`/api/files/${encodeURIComponent(fname)}`, { method: "DELETE" });
        if (r.ok) {
          showToast("File removed");
          loadHistory();
        }
      });
    });
  }

  async function openDownloadsFolder() {
    try {
      const r = await fetch("/api/open-folder", { method: "POST" });
      const d = await r.json();
      if (!d.ok) showToast(d.error || "Could not open folder");
    } catch {
      showToast("Could not open downloads folder");
    }
  }

  async function triggerEngineUpdate() {
    const btn = $("updateEngineBtn");
    if (btn) {
      btn.disabled = true;
      btn.textContent = "Updating yt-dlp...";
    }
    try {
      const res = await fetch("/api/update-engine", { method: "POST" });
      const data = await res.json();
      if (!data.ok) {
        showToast(data.error || "Update failed", 5000);
      } else if (data.updated) {
        showToast(`Updated yt-dlp ${data.old_version} → ${data.new_version}. Restart python app.py to activate.`, 6500);
      } else {
        showToast(`yt-dlp is already up to date (${data.new_version})`);
      }
      loadHealth();
    } catch {
      showToast("Failed to contact update endpoint");
    } finally {
      if (btn) {
        btn.disabled = false;
        btn.textContent = "Update yt-dlp now";
      }
    }
  }

  // ---- URL Fetching ----
  function setFetching(loading) {
    els.fetchBtn.disabled = loading;
    els.fetchBtn.querySelector(".btn-label").textContent = loading ? "Fetching..." : "Fetch Media";
    els.fetchBtn.querySelector(".spinner").classList.toggle("hidden", !loading);
  }

  async function fetchInfo(url) {
    els.fetchError.classList.add("hidden");
    setFetching(true);
    try {
      const res = await fetch("/api/info", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          url,
          cookies_browser: els.cookiesBrowserSelect.value || "",
        }),
      });
      const data = await res.json();
      if (!data.ok) {
        throw new Error(data.error || "Could not fetch media information.");
      }
      state.video = data.video;
      state.rawFormatId = null;
      state.selectedHeight = null;
      state.selectedFps = null;
      destroyPlayer();
      renderVideoWorkspace(data.video);
      els.emptyHints.classList.add("hidden");
      els.workspace.classList.remove("hidden");
      els.workspace.scrollIntoView({ behavior: "smooth", block: "nearest" });
    } catch (err) {
      els.fetchError.textContent = err.message || "Failed to fetch video.";
      els.fetchError.classList.remove("hidden");
    } finally {
      setFetching(false);
    }
  }

  function renderVideoWorkspace(v) {
    els.videoThumb.src = v.thumbnail || "";
    els.durationBadge.textContent = v.is_live ? "LIVE" : (v.duration > 0 ? v.duration_str : (v.platform || "Media"));
    els.platformBadge.textContent = v.platform || "Web";
    els.loadPlayerBtn.classList.toggle("hidden", !(v.is_youtube && v.youtube_id));
    els.liveBadge.classList.toggle("hidden", !v.is_live);
    els.uploadDate.textContent = v.upload_date || "";
    els.videoTitle.textContent = v.title;
    els.videoChannel.textContent = v.channel;
    els.videoViews.textContent = formatViews(v.view_count);
    els.videoDurationMeta.textContent = v.is_live ? "Live stream" : (v.duration > 0 ? v.duration_str : "");
    els.videoDesc.textContent = v.description || "";

    // Chapters
    if (v.chapters && v.chapters.length) {
      els.chaptersWrap.classList.remove("hidden");
      els.chaptersList.innerHTML = v.chapters.map((ch) => `
        <button type="button" class="chapter-chip" data-start="${ch.start}" data-end="${ch.end}">
          <span>${escapeHtml(ch.start_str)}</span>${escapeHtml(ch.title)}
        </button>
      `).join("");
      els.chaptersList.querySelectorAll(".chapter-chip").forEach((btn) => {
        btn.addEventListener("click", () => {
          setRangeMode("clip");
          state.startSec = Number(btn.dataset.start);
          state.endSec = Number(btn.dataset.end);
          syncTrimUI();
          showToast(`Clip set to ${formatTime(state.startSec)} → ${formatTime(state.endSec)}`);
        });
      });
    } else {
      els.chaptersWrap.classList.add("hidden");
    }

    // Trim sliders bounds
    const dur = Math.max(1, Math.floor(v.duration || 0));
    els.startSlider.max = dur;
    els.endSlider.max = dur;
    state.startSec = 0;
    state.endSec = Math.min(dur, Math.max(10, Math.min(60, dur)));
    if (v.duration <= 60 && v.duration > 0) state.endSec = dur;
    els.midTick.textContent = formatTime(dur / 2);
    els.endTick.textContent = formatTime(dur);
    syncTrimUI();

    // Default resolution: prefer 1080p if available, else highest
    const has1080 = (v.resolutions || []).find((r) => r.height === 1080);
    if (has1080) {
      state.selectedHeight = 1080;
      state.selectedFps = has1080.best_fps || null;
    } else if (v.resolutions && v.resolutions.length) {
      state.selectedHeight = v.resolutions[0].height;
      state.selectedFps = v.resolutions[0].best_fps || null;
    }

    // Subtitles
    els.subtitleSelect.innerHTML = `<option value="">None</option>` +
      (v.subtitles || []).map((s) => `<option value="${escapeHtml(s.code)}">${escapeHtml(s.name)}</option>`).join("");

    // Source audio info
    const ba = v.best_audio || {};
    els.sourceAudioInfo.textContent = ba.codec
      ? `Best source stream: ${ba.codec}${ba.abr ? " · " + ba.abr + " kbps" : ""}${ba.size_str ? " (" + ba.size_str + ")" : ""}`
      : "Choose output audio format and quality.";

    renderResolutions();
    renderRawTable();
    updateAudioEstimates();
    if (v.is_audio_only) {
      setMode("audio");
    } else {
      updateSummary();
    }
  }

  function getRangeFraction() {
    if (!state.video || !state.video.duration || state.rangeMode !== "clip") return 1;
    const span = Math.max(0, state.endSec - state.startSec);
    return Math.min(1, Math.max(0.01, span / state.video.duration));
  }

  function renderResolutions() {
    const v = state.video;
    if (!v) return;
    const frac = getRangeFraction();

    const cards = [];
    // "Best Available" card
    const topRes = (v.resolutions || [])[0];
    cards.push(`
      <button type="button" class="res-card ${state.selectedHeight === null && !state.rawFormatId ? "active" : ""}" data-height="best">
        <div class="res-top">
          <span class="res-num">Best Auto</span>
          <span class="badge badge-accent">Max</span>
        </div>
        <div class="res-meta">${topRes ? `Up to ${topRes.height}p${topRes.best_fps > 30 ? " " + topRes.best_fps + "fps" : ""}` : "Highest quality"}</div>
        <div class="res-size mono">${topRes && topRes.estimated_size ? "~" + formatBytes(topRes.estimated_size * frac) : "Auto"}</div>
      </button>
    `);

    for (const r of v.resolutions || []) {
      const isSelected = !state.rawFormatId && state.selectedHeight === r.height;
      const fpsBadges = [];
      if (r.has_hdr) fpsBadges.push(`<span class="badge badge-hdr">HDR</span>`);
      if (r.best_fps && r.best_fps > 30) fpsBadges.push(`<span class="badge badge-cyan">${r.best_fps}fps</span>`);
      const est = r.estimated_size ? `~${formatBytes(r.estimated_size * frac)}` : "—";
      const codecsTxt = (r.codecs || []).slice(0, 3).join(" / ");
      const muxNote = r.has_muxed ? "Direct" : "Merge";

      cards.push(`
        <button type="button" class="res-card ${isSelected ? "active" : ""}" data-height="${r.height}" data-fps="${r.best_fps || ""}">
          <div class="res-top">
            <span class="res-num">${r.height}p</span>
            <span class="badge">${escapeHtml(r.tag)}</span>
          </div>
          <div class="res-meta">
            <span>${escapeHtml(codecsTxt || "Video")}</span>
            <span>&middot;</span>
            <span>${muxNote}</span>
            ${fpsBadges.join("")}
          </div>
          <div class="res-size mono">${est}</div>
        </button>
      `);
    }

    els.resolutionGrid.innerHTML = cards.join("");
    els.resolutionGrid.querySelectorAll(".res-card").forEach((btn) => {
      btn.addEventListener("click", () => {
        state.rawFormatId = null;
        if (btn.dataset.height === "best") {
          state.selectedHeight = null;
          state.selectedFps = null;
        } else {
          state.selectedHeight = Number(btn.dataset.height);
          state.selectedFps = btn.dataset.fps ? Number(btn.dataset.fps) : null;
        }
        renderResolutions();
        renderRawTable();
        updateSummary();
      });
    });

    els.rawSelectedBadge.classList.toggle("hidden", !state.rawFormatId);
    els.clearRawBtn.classList.toggle("hidden", !state.rawFormatId);
    if (state.rawFormatId) {
      els.rawSelectedBadge.textContent = `Using format #${state.rawFormatId}`;
    }
  }

  function renderRawTable() {
    const v = state.video;
    if (!v) return;
    const all = v.raw_formats || [];
    els.rawCount.textContent = all.length;

    const filtered = state.rawFilter === "all"
      ? all
      : all.filter((f) => f.kind === state.rawFilter);

    els.rawTableBody.innerHTML = filtered.map((f) => {
      const selected = state.rawFormatId === f.format_id;
      const kindBadge = f.kind === "video+audio"
        ? `<span class="badge badge-emerald">V+A</span>`
        : f.kind === "video-only"
          ? `<span class="badge badge-accent">Video</span>`
          : `<span class="badge badge-cyan">Audio</span>`;
      return `
        <tr class="${selected ? "selected" : ""}" data-fid="${escapeHtml(f.format_id)}">
          <td class="mono"><strong>${escapeHtml(f.format_id)}</strong></td>
          <td>${kindBadge}</td>
          <td class="mono">${escapeHtml(f.ext)}</td>
          <td class="mono">${escapeHtml(f.resolution)}${f.dynamic_range && f.dynamic_range !== "SDR" ? " HDR" : ""}</td>
          <td class="mono">${f.fps || "—"}</td>
          <td>${escapeHtml(f.vcodec)}</td>
          <td>${escapeHtml(f.acodec)}</td>
          <td class="mono">${f.tbr ? f.tbr + "k" : "—"}</td>
          <td class="mono">${escapeHtml(f.filesize_str || "—")}</td>
        </tr>
      `;
    }).join("");

    els.rawTableBody.querySelectorAll("tr").forEach((tr) => {
      tr.addEventListener("click", () => {
        const fid = tr.dataset.fid;
        state.rawFormatId = state.rawFormatId === fid ? null : fid;
        renderResolutions();
        renderRawTable();
        updateSummary();
        if (state.rawFormatId) showToast(`Selected exact stream #${fid}`);
      });
    });
  }

  function updateAudioEstimates() {
    const v = state.video;
    if (!v) return;
    const dur = state.rangeMode === "clip"
      ? Math.max(0, state.endSec - state.startSec)
      : (v.duration || 0);

    const rates = { "320": 320, "256": 256, "192": 192, "128": 128, "vbr": 220 };
    els.bitrateGrid.querySelectorAll("[data-est]").forEach((el) => {
      const k = el.dataset.est;
      const kbps = rates[k] || 192;
      el.textContent = dur > 0 ? "~" + formatBytes((kbps * 1000 / 8) * dur) : "—";
    });

    const isMp3 = state.audioFormat === "mp3";
    els.bitrateGrid.classList.toggle("hidden", !isMp3);
    els.losslessNote.classList.toggle("hidden", isMp3);
    els.embedMetaToggle.closest(".audio-extras").classList.toggle("hidden", !isMp3);
  }

  // ---- Mode / Range Switching ----
  function setMode(mode) {
    state.mode = mode;
    document.querySelectorAll("[data-mode]").forEach((b) => {
      const active = b.dataset.mode === mode;
      b.classList.toggle("active", active);
      b.setAttribute("aria-selected", String(active));
    });
    els.videoOptions.classList.toggle("hidden", mode !== "video");
    els.audioOptions.classList.toggle("hidden", mode !== "audio");
    els.downloadBtnLabel.textContent = mode === "audio"
      ? `Download ${state.audioFormat.toUpperCase()}`
      : (state.rangeMode === "clip" ? "Download Clip" : "Download Video");
    updateSummary();
  }

  function setRangeMode(rangeMode) {
    state.rangeMode = rangeMode;
    document.querySelectorAll("[data-range]").forEach((b) => {
      const active = b.dataset.range === rangeMode;
      b.classList.toggle("active", active);
      b.setAttribute("aria-selected", String(active));
    });
    els.trimPanel.classList.toggle("hidden", rangeMode !== "clip");
    els.subtitleWrap.classList.toggle("hidden", rangeMode === "clip");
    if (state.mode === "video") {
      els.downloadBtnLabel.textContent = rangeMode === "clip" ? "Download Clip" : "Download Video";
    }
    renderResolutions();
    updateAudioEstimates();
    updateSummary();
  }

  function syncTrimUI(fromText = false) {
    const dur = Math.max(1, Number(state.video?.duration || 100));
    state.startSec = Math.max(0, Math.min(dur - 0.5, state.startSec));
    state.endSec = Math.max(state.startSec + 0.5, Math.min(dur, state.endSec));

    els.startSlider.value = state.startSec;
    els.endSlider.value = state.endSec;

    const leftPct = (state.startSec / dur) * 100;
    const rightPct = 100 - (state.endSec / dur) * 100;
    els.rangeFill.style.left = `${Math.max(0, Math.min(100, leftPct))}%`;
    els.rangeFill.style.right = `${Math.max(0, Math.min(100, rightPct))}%`;

    if (!fromText) {
      els.startInput.value = formatTime(state.startSec);
      els.endInput.value = formatTime(state.endSec);
    }

    const clipDur = Math.max(0, state.endSec - state.startSec);
    els.clipDurationBadge.textContent = `Clip: ${formatTime(clipDur)}`;
    els.trimError.classList.add("hidden");
    renderResolutions();
    updateAudioEstimates();
    updateSummary();
  }

  function computeEstimatedBytes() {
    const v = state.video;
    if (!v) return null;
    const dur = state.rangeMode === "clip"
      ? Math.max(0, state.endSec - state.startSec)
      : Number(v.duration || 0);
    const frac = (v.duration && state.rangeMode === "clip")
      ? Math.max(0.01, Math.min(1, dur / v.duration))
      : 1;

    if (state.mode === "audio") {
      if (dur <= 0) return null;
      const kbpsMap = { "320": 320, "256": 256, "192": 192, "128": 128, "vbr": 220 };
      const kbps = state.audioFormat === "wav"
        ? 1411
        : state.audioFormat === "flac"
          ? 850
          : (kbpsMap[state.audioBitrate] || 192);
      return Math.round((kbps * 1000 / 8) * dur);
    }

    if (state.rawFormatId) {
      const f = (v.raw_formats || []).find((x) => x.format_id === state.rawFormatId);
      if (f && f.filesize) return Math.round(f.filesize * frac);
    }
    const resList = v.resolutions || [];
    const chosen = state.selectedHeight
      ? resList.find((r) => r.height === state.selectedHeight)
      : resList[0];
    if (chosen && chosen.estimated_size) return Math.round(chosen.estimated_size * frac);
    return null;
  }

  function updateSummary() {
    const rangeTxt = state.rangeMode === "clip"
      ? `${formatTime(state.startSec)} → ${formatTime(state.endSec)}`
      : "Full";

    if (state.mode === "audio") {
      const brTxt = state.audioFormat === "mp3"
        ? (state.audioBitrate === "vbr" ? " VBR V0" : ` ${state.audioBitrate}k`)
        : "";
      els.summaryPill.textContent = `${state.audioFormat.toUpperCase()}${brTxt} · ${rangeTxt}`;
      els.downloadBtnLabel.textContent = state.rangeMode === "clip"
        ? `Download ${state.audioFormat.toUpperCase()} Clip`
        : `Download ${state.audioFormat.toUpperCase()}`;
    } else {
      const qTxt = state.rawFormatId
        ? `Stream #${state.rawFormatId}`
        : (state.selectedHeight ? `${state.selectedHeight}p` : "Best");
      els.summaryPill.textContent = `${state.container.toUpperCase()} · ${qTxt} · ${rangeTxt}`;
      els.downloadBtnLabel.textContent = state.rangeMode === "clip" ? "Download Clip" : "Download Video";
    }

    const estBytes = computeEstimatedBytes();
    const measuredBps = state.health && state.health.measured_speed_bps;
    const effBps = measuredBps || (3 * 1024 * 1024); // fallback 3 MB/s estimate before first download
    if (estBytes && estBytes > 0) {
      const estSec = Math.max(1, Math.round(estBytes / effBps));
      const spdLabel = measuredBps ? `${formatBytes(measuredBps)}/s` : "~3.0 MB/s est.";
      els.etaEstimateLine.textContent = `Est. ~${formatBytes(estBytes)} · Time left ~${formatTime(estSec)} @ ${spdLabel}`;
    } else {
      els.etaEstimateLine.textContent = "";
    }
  }

  // ---- YouTube Embedded Player Sync ----
  function loadYTApi() {
    return new Promise((resolve) => {
      if (window.YT && window.YT.Player) return resolve();
      const prev = window.onYouTubeIframeAPIReady;
      window.onYouTubeIframeAPIReady = () => {
        if (prev) prev();
        resolve();
      };
      if (!document.querySelector('script[src*="youtube.com/iframe_api"]')) {
        const tag = document.createElement("script");
        tag.src = "https://www.youtube.com/iframe_api";
        document.head.appendChild(tag);
      }
    });
  }

  async function openPlayer() {
    if (!state.video || !state.video.is_youtube || !state.video.youtube_id) return;
    els.thumbStage.classList.add("hidden");
    els.playerStage.classList.remove("hidden");
    els.playerControls.classList.remove("hidden");

    await loadYTApi();
    if (state.ytPlayer) {
      try { state.ytPlayer.destroy(); } catch {}
    }
    state.ytPlayer = new YT.Player("ytPlayer", {
      videoId: state.video.youtube_id,
      playerVars: { rel: 0, modestbranding: 1 },
      events: {
        onReady: () => {
          state.ytReady = true;
          clearInterval(state.playerTicker);
          state.playerTicker = setInterval(() => {
            if (state.ytPlayer && typeof state.ytPlayer.getCurrentTime === "function") {
              els.playerTimeNow.textContent = formatTime(state.ytPlayer.getCurrentTime());
            }
          }, 250);
        },
      },
    });
  }

  function destroyPlayer() {
    clearInterval(state.playerTicker);
    state.playerTicker = null;
    state.ytReady = false;
    if (state.ytPlayer) {
      try { state.ytPlayer.destroy(); } catch {}
      state.ytPlayer = null;
    }
    els.playerStage.innerHTML = `<div id="ytPlayer"></div>`;
    els.playerStage.classList.add("hidden");
    els.playerControls.classList.add("hidden");
    els.thumbStage.classList.remove("hidden");
  }

  // ---- Start Download & Job Polling ----
  async function startDownload() {
    if (!state.video) return;

    const payload = {
      url: state.video.url,
      title: state.video.title,
      thumbnail: state.video.thumbnail,
      duration: state.video.duration,
      estimated_size: computeEstimatedBytes(),
      cookies_browser: els.cookiesBrowserSelect.value || "",
      mode: state.mode,
      trim: state.rangeMode === "clip",
    };

    if (payload.trim) {
      const s = parseTime(els.startInput.value);
      const e = parseTime(els.endInput.value);
      if (!Number.isFinite(s) || !Number.isFinite(e) || e <= s) {
        els.trimError.textContent = "Please enter valid Start and End times where End is after Start.";
        els.trimError.classList.remove("hidden");
        return;
      }
      state.startSec = s;
      state.endSec = e;
      syncTrimUI();
      payload.start_time = s;
      payload.end_time = e;
      payload.accurate_cut = els.accurateCutToggle.checked;
    }

    if (state.mode === "audio") {
      payload.audio_format = state.audioFormat;
      payload.audio_bitrate = state.audioBitrate;
      payload.embed_metadata = els.embedMetaToggle.checked;
    } else {
      payload.container = state.container;
      payload.height = state.selectedHeight;
      payload.prefer_fps = state.selectedFps;
      payload.codec_pref = els.codecPrefSelect.value;
      payload.raw_format_id = state.rawFormatId || "";
      payload.subtitle_lang = els.subtitleSelect.value || "";
    }

    els.downloadBtn.disabled = true;
    try {
      const res = await fetch("/api/download", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      const data = await res.json();
      if (!data.ok) {
        showToast(data.error || "Could not start download", 4500);
        return;
      }
      state.activeJobs.set(data.job.id, data.job);
      renderJobs();
      startPolling();
      showToast("Download started!");
      els.jobsSection.scrollIntoView({ behavior: "smooth", block: "nearest" });
    } catch (err) {
      showToast("Network error starting download", 4000);
    } finally {
      els.downloadBtn.disabled = false;
    }
  }

  function startPolling() {
    if (state.pollTimer) return;
    state.pollTimer = setInterval(pollJobs, 700);
  }

  async function pollJobs() {
    const pendingIds = [];
    for (const [id, job] of state.activeJobs.entries()) {
      if (job.status === "queued" || job.status === "downloading" || job.status === "processing") {
        pendingIds.push(id);
      }
    }
    if (!pendingIds.length) {
      clearInterval(state.pollTimer);
      state.pollTimer = null;
      return;
    }

    await Promise.all(pendingIds.map(async (id) => {
      try {
        const res = await fetch(`/api/jobs/${id}`);
        if (!res.ok) return;
        const data = await res.json();
        if (!data.ok) return;
        const job = data.job;
        state.activeJobs.set(id, job);

        if (job.status === "done" && job.filename && !state.autoDownloaded.has(id)) {
          state.autoDownloaded.add(id);
          triggerBrowserDownload(job.filename);
          showToast(`Ready! Saving "${job.filename}"`);
          loadHistory();
          loadHealth();
        }
      } catch {
        // ignore transient poll error
      }
    }));

    renderJobs();
  }

  function triggerBrowserDownload(filename) {
    const a = document.createElement("a");
    a.href = `/api/files/${encodeURIComponent(filename)}`;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
  }

  function renderJobs() {
    const jobs = Array.from(state.activeJobs.values()).sort((a, b) => b.created_at - a.created_at);
    if (!jobs.length) {
      els.jobsSection.classList.add("hidden");
      return;
    }
    els.jobsSection.classList.remove("hidden");

    els.jobsList.innerHTML = jobs.map((j) => {
      const pct = Math.max(0, Math.min(100, Number(j.progress || 0)));
      const fillCls = j.status === "done" ? "done" : (j.status === "error" || j.status === "cancelled" ? "error" : "");
      const running = j.status === "queued" || j.status === "downloading" || j.status === "processing";
      const teleChips = [];
      if (j.downloaded_str && j.total_str) {
        teleChips.push(`<span class="tele-chip"><strong>${escapeHtml(j.downloaded_str)}</strong> / ${escapeHtml(j.total_str)}</span>`);
      } else if (j.downloaded_str) {
        teleChips.push(`<span class="tele-chip"><strong>${escapeHtml(j.downloaded_str)}</strong></span>`);
      } else if (j.estimated_size_str && running) {
        teleChips.push(`<span class="tele-chip">Est. ${escapeHtml(j.estimated_size_str)}</span>`);
      }
      if (j.media_progress_str && running) {
        teleChips.push(`<span class="tele-chip">Clip ${escapeHtml(j.media_progress_str)}</span>`);
      }
      if (j.speed_str && running) {
        teleChips.push(`<span class="tele-chip tele-speed">${escapeHtml(j.speed_str)}</span>`);
      }
      if (j.eta_str && running) {
        teleChips.push(`<span class="tele-chip tele-eta">Time left ${escapeHtml(j.eta_str)}</span>`);
      }
      if (j.elapsed_str) {
        teleChips.push(`<span class="tele-chip">Elapsed ${escapeHtml(j.elapsed_str)}</span>`);
      }

      return `
        <div class="job-card">
          <div class="job-top">
            <div style="min-width:0;flex:1;">
              <div class="job-title">${escapeHtml(j.title)}</div>
              <div class="job-meta">
                <span class="badge ${j.mode === "audio" ? "badge-cyan" : "badge-accent"}">${escapeHtml(j.format_label)}</span>
                <span class="badge">${escapeHtml(j.range_label)}</span>
              </div>
            </div>
            <div style="display:flex;gap:8px;align-items:center;">
              <span class="mono" style="font-size:0.9rem;font-weight:800;color:${j.status === "done" ? "var(--emerald)" : "var(--text)"};">${pct.toFixed(0)}%</span>
              ${running ? `<button type="button" class="chip-btn chip-muted" data-cancel="${j.id}">Cancel</button>` : ""}
              ${j.status === "done" && j.filename ? `<a class="dl-link" href="/api/files/${encodeURIComponent(j.filename)}" download>Save Again</a>` : ""}
            </div>
          </div>
          <div class="progress-bar">
            <div class="progress-fill ${fillCls}" style="width:${pct}%"></div>
          </div>
          <div class="job-foot">
            <span>${escapeHtml(j.error || j.stage || "")}</span>
            <span class="mono">${escapeHtml(j.status === "done" ? (j.filesize_str || "") : "")}</span>
          </div>
          ${teleChips.length ? `<div class="job-telemetry">${teleChips.join("")}</div>` : ""}
        </div>
      `;
    }).join("");

    els.jobsList.querySelectorAll("[data-cancel]").forEach((btn) => {
      btn.addEventListener("click", async () => {
        const id = btn.dataset.cancel;
        await fetch(`/api/jobs/${id}/cancel`, { method: "POST" });
        showToast("Cancelling download...");
      });
    });
  }

  // ---- Wire Events ----
  els.urlInput.addEventListener("input", () => {
    els.clearUrlBtn.classList.toggle("hidden", !els.urlInput.value);
  });

  els.clearUrlBtn.addEventListener("click", () => {
    els.urlInput.value = "";
    els.clearUrlBtn.classList.add("hidden");
    els.urlInput.focus();
  });

  els.pasteBtn.addEventListener("click", async () => {
    try {
      const txt = await navigator.clipboard.readText();
      if (txt) {
        els.urlInput.value = txt.trim();
        els.clearUrlBtn.classList.remove("hidden");
        els.urlInput.focus();
      }
    } catch {
      showToast("Clipboard permission denied — press Ctrl+V");
      els.urlInput.focus();
    }
  });

  els.fetchForm.addEventListener("submit", (e) => {
    e.preventDefault();
    const url = els.urlInput.value.trim();
    if (!url) {
      els.urlInput.focus();
      return;
    }
    fetchInfo(url);
  });

  document.querySelectorAll("[data-mode]").forEach((btn) => {
    btn.addEventListener("click", () => setMode(btn.dataset.mode));
  });

  document.querySelectorAll("[data-range]").forEach((btn) => {
    btn.addEventListener("click", () => setRangeMode(btn.dataset.range));
  });

  document.querySelectorAll("[data-container]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.container = btn.dataset.container;
      document.querySelectorAll("[data-container]").forEach((b) => b.classList.toggle("active", b === btn));
      els.codecPrefWrap.classList.toggle("hidden", state.container !== "mp4");
      updateSummary();
    });
  });

  document.querySelectorAll("[data-aformat]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.audioFormat = btn.dataset.aformat;
      document.querySelectorAll("[data-aformat]").forEach((b) => b.classList.toggle("active", b === btn));
      updateAudioEstimates();
      updateSummary();
    });
  });

  els.bitrateGrid.querySelectorAll("[data-bitrate]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.audioBitrate = btn.dataset.bitrate;
      els.bitrateGrid.querySelectorAll("[data-bitrate]").forEach((b) => b.classList.toggle("active", b === btn));
      updateSummary();
    });
  });

  document.querySelectorAll("#rawFilterGroup [data-filter]").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.rawFilter = btn.dataset.filter;
      document.querySelectorAll("#rawFilterGroup [data-filter]").forEach((b) => b.classList.toggle("active", b === btn));
      renderRawTable();
    });
  });

  els.clearRawBtn.addEventListener("click", () => {
    state.rawFormatId = null;
    renderResolutions();
    renderRawTable();
    updateSummary();
  });

  // Dual range slider
  els.startSlider.addEventListener("input", () => {
    const val = Number(els.startSlider.value);
    state.startSec = Math.min(val, state.endSec - 1);
    syncTrimUI();
  });

  els.endSlider.addEventListener("input", () => {
    const val = Number(els.endSlider.value);
    state.endSec = Math.max(val, state.startSec + 1);
    syncTrimUI();
  });

  // Text timestamp inputs
  const handleTimeText = (which) => {
    const val = parseTime(which === "start" ? els.startInput.value : els.endInput.value);
    if (!Number.isFinite(val)) return;
    if (which === "start") {
      state.startSec = val;
    } else {
      state.endSec = val;
    }
    syncTrimUI(true);
  };
  els.startInput.addEventListener("change", () => handleTimeText("start"));
  els.endInput.addEventListener("change", () => handleTimeText("end"));

  // Nudge buttons
  document.querySelectorAll(".nudge-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      const target = btn.dataset.target;
      const delta = Number(btn.dataset.delta);
      if (target === "start") {
        state.startSec += delta;
      } else {
        state.endSec += delta;
      }
      syncTrimUI();
    });
  });

  // Embedded player sync buttons
  els.loadPlayerBtn.addEventListener("click", openPlayer);
  els.closePlayerBtn.addEventListener("click", destroyPlayer);
  els.setStartNowBtn.addEventListener("click", () => {
    if (!state.ytPlayer || !state.ytReady) return;
    setRangeMode("clip");
    state.startSec = Math.floor(state.ytPlayer.getCurrentTime());
    if (state.endSec <= state.startSec) {
      state.endSec = Math.min(state.video.duration, state.startSec + 15);
    }
    syncTrimUI();
    showToast(`Start set to ${formatTime(state.startSec)}`);
  });
  els.setEndNowBtn.addEventListener("click", () => {
    if (!state.ytPlayer || !state.ytReady) return;
    setRangeMode("clip");
    const t = Math.ceil(state.ytPlayer.getCurrentTime());
    if (t <= state.startSec) {
      showToast("End time must be after Start time");
      return;
    }
    state.endSec = t;
    syncTrimUI();
    showToast(`End set to ${formatTime(state.endSec)}`);
  });

  els.downloadBtn.addEventListener("click", startDownload);
  els.openFolderBtn.addEventListener("click", openDownloadsFolder);
  els.historyFolderBtn.addEventListener("click", openDownloadsFolder);

  els.healthPill.addEventListener("click", () => {
    els.healthPopover.classList.toggle("hidden");
  });
  els.closePopoverBtn.addEventListener("click", () => {
    els.healthPopover.classList.add("hidden");
  });
  document.addEventListener("click", (e) => {
    if (!els.healthPopover.contains(e.target) && !els.healthPill.contains(e.target)) {
      els.healthPopover.classList.add("hidden");
    }
  });

  // Cookies modal wiring
  const openCookiesModal = () => els.cookiesModal.classList.remove("hidden");
  const closeCookiesModal = () => els.cookiesModal.classList.add("hidden");
  els.manageCookiesBtn.addEventListener("click", openCookiesModal);
  els.closeCookiesModal.addEventListener("click", closeCookiesModal);
  els.cancelCookiesBtn.addEventListener("click", closeCookiesModal);
  els.cookiesModal.addEventListener("click", (e) => {
    if (e.target === els.cookiesModal) closeCookiesModal();
  });
  els.cookiesFileInput.addEventListener("change", async () => {
    const file = els.cookiesFileInput.files && els.cookiesFileInput.files[0];
    if (!file) return;
    els.cookiesTextarea.value = await file.text();
  });
  els.saveCookiesBtn.addEventListener("click", async () => {
    const content = els.cookiesTextarea.value.trim();
    if (!content) {
      showToast("Paste or choose a cookies.txt file first");
      return;
    }
    const r = await fetch("/api/cookies", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ content }),
    });
    const d = await r.json();
    if (d.ok) {
      els.cookiesBrowserSelect.value = "cookies_txt";
      closeCookiesModal();
      showToast("Saved cookies.txt locally");
      loadHealth();
    } else {
      showToast(d.error || "Could not save cookies.txt");
    }
  });
  els.deleteCookiesBtn.addEventListener("click", async () => {
    await fetch("/api/cookies", { method: "DELETE" });
    if (els.cookiesBrowserSelect.value === "cookies_txt") els.cookiesBrowserSelect.value = "";
    els.cookiesTextarea.value = "";
    els.copyVercelB64Btn.classList.add("hidden");
    els.syncStatusMsg.classList.add("hidden");
    showToast("Removed saved server cookies");
    loadHealth();
  });

  els.syncCookiesBtn.addEventListener("click", async () => {
    const browser = els.syncBrowserSelect.value || "auto";
    els.syncCookiesBtn.disabled = true;
    els.syncCookiesBtn.textContent = "Syncing...";
    els.syncStatusMsg.classList.add("hidden");
    els.copyVercelB64Btn.classList.add("hidden");
    try {
      const r = await fetch("/api/cookies/sync", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ browser }),
      });
      const d = await r.json();
      els.syncStatusMsg.classList.remove("hidden");
      if (d.ok) {
        els.syncStatusMsg.classList.remove("err");
        els.syncStatusMsg.textContent = `Saved ${d.cookie_count} cookies from ${d.browser} (${d.domains.length} domains) to cookies.txt & cookies.json.`;
        els.copyVercelB64Btn.classList.remove("hidden");
        showToast(`Synced ${d.cookie_count} cookies from ${d.browser}!`);
        loadHealth();
      } else {
        els.syncStatusMsg.classList.add("err");
        els.syncStatusMsg.textContent = d.error || "Could not sync browser cookies.";
      }
    } catch {
      els.syncStatusMsg.classList.remove("hidden");
      els.syncStatusMsg.classList.add("err");
      els.syncStatusMsg.textContent = "Network error while syncing cookies.";
    } finally {
      els.syncCookiesBtn.disabled = false;
      els.syncCookiesBtn.textContent = "Sync Now";
    }
  });

  els.copyVercelB64Btn.addEventListener("click", async () => {
    try {
      const r = await fetch("/api/cookies/vercel-b64");
      const d = await r.json();
      if (!d.ok) {
        showToast(d.error || "Could not load base64 cookies");
        return;
      }
      await navigator.clipboard.writeText(d.b64);
      showToast("Copied COOKIES_TXT_B64 to clipboard! Paste into Vercel.");
    } catch {
      showToast("Clipboard copy failed — run: python sync_cookies.py --copy-b64");
    }
  });

  // Init
  loadHealth();
  loadHistory();
})();
