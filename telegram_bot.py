from __future__ import annotations

import os
import re
import threading
import time
from pathlib import Path
from typing import Any

import requests

from downloader import (
    DOWNLOADS_DIR,
    JobManager,
    fetch_video_info,
    format_bytes,
    format_duration,
    parse_timestamp,
    validate_media_url,
)

TG_MAX_UPLOAD_BYTES = 49 * 1024 * 1024  # Safe cap under Telegram's 50 MB Bot API limit
URL_RE = re.compile(r"(https?://\S+)", re.IGNORECASE)
RANGE_RE = re.compile(
    r"(\d{1,2}:\d{2}(?::\d{2})?(?:\.\d+)?)\s*(?:-|to|–|—|\s+)\s*(\d{1,2}:\d{2}(?::\d{2})?(?:\.\d+)?)",
    re.IGNORECASE,
)


def _progress_bar(pct: float, width: int = 12) -> str:
    pct = max(0.0, min(100.0, float(pct)))
    filled = int(round((pct / 100.0) * width))
    return "█" * filled + "░" * (width - filled)


def _parse_inline_request(text: str) -> dict[str, Any]:
    """Parse optional modifiers sent alongside a URL: 'mp3', '720p', '01:10-02:30'."""
    low = text.lower()
    mode = "audio" if any(k in low for k in (" mp3", " audio", "m4a", "wav", "flac")) else "video"
    audio_format = "mp3"
    for af in ("mp3", "m4a", "wav", "flac", "opus"):
        if re.search(rf"\b{af}\b", low):
            audio_format = af
            mode = "audio"
            break

    height = None
    h_match = re.search(r"\b(\d{3,4})p\b", low)
    if h_match:
        height = int(h_match.group(1))

    # Remove URL before scanning for time range so digits in URL don't match
    no_url = URL_RE.sub("", text).strip()
    start_time = None
    end_time = None
    trim = False
    r_match = RANGE_RE.search(no_url)
    if r_match:
        try:
            s = parse_timestamp(r_match.group(1))
            e = parse_timestamp(r_match.group(2))
            if e > s:
                start_time, end_time, trim = s, e, True
        except ValueError:
            pass

    return {
        "mode": mode,
        "audio_format": audio_format,
        "height": height,
        "trim": trim,
        "start_time": start_time,
        "end_time": end_time,
    }


class ClipTubeTelegramBot:
    def __init__(self, token: str, allowed_chat_id: str, manager: JobManager) -> None:
        self.token = token.strip()
        self.allowed_chat_id = str(allowed_chat_id).strip()
        self.admin_chat_ids: set[str] = {
            part.strip() for part in re.split(r"[,\s;]+", self.allowed_chat_id) if part.strip()
        }
        self._banned_chat_ids: set[str] = set()
        self._known_users: dict[str, str] = {}
        self.manager = manager
        self.api_base = f"https://api.telegram.org/bot{self.token}"
        self._stop_event = threading.Event()
        self._thread: threading.Thread | None = None
        self._lock = threading.Lock()
        self._sessions: dict[str, dict[str, Any]] = {}
        self._awaiting_clip_for: dict[str, str] = {}
        self._active_job_ids: dict[str, str] = {}  # chat_id -> latest job_id
        self.status: dict[str, Any] = {
            "enabled": bool(self.token and self.admin_chat_ids),
            "running": False,
            "bot_username": None,
            "last_error": None,
        }

    def start(self) -> None:
        if not self.status["enabled"] or self._thread:
            return
        self._thread = threading.Thread(target=self._run_loop, name="ClipTubeTelegramBot", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop_event.set()

    def _call(self, method: str, payload: dict[str, Any] | None = None, files: dict[str, Any] | None = None, timeout: int = 30) -> dict[str, Any] | None:
        url = f"{self.api_base}/{method}"
        try:
            if files:
                resp = requests.post(url, data=payload or {}, files=files, timeout=timeout)
            else:
                resp = requests.post(url, json=payload or {}, timeout=timeout)
            data = resp.json()
            if not data.get("ok"):
                return None
            return data
        except Exception:
            return None

    def send_message(self, chat_id: str, text: str, reply_markup: dict[str, Any] | None = None) -> dict[str, Any] | None:
        body: dict[str, Any] = {
            "chat_id": chat_id,
            "text": text,
            "parse_mode": "HTML",
            "disable_web_page_preview": True,
        }
        if reply_markup:
            body["reply_markup"] = reply_markup
        res = self._call("sendMessage", body)
        return res.get("result") if res else None

    def edit_message(self, chat_id: str, message_id: int, text: str, reply_markup: dict[str, Any] | None = None) -> None:
        body: dict[str, Any] = {
            "chat_id": chat_id,
            "message_id": message_id,
            "text": text,
            "parse_mode": "HTML",
            "disable_web_page_preview": True,
        }
        if reply_markup:
            body["reply_markup"] = reply_markup
        self._call("editMessageText", body)

    def _is_admin(self, chat_id: str | int) -> bool:
        return str(chat_id) in self.admin_chat_ids

    def _is_banned(self, chat_id: str | int) -> bool:
        cid = str(chat_id)
        return (cid not in self.admin_chat_ids) and (cid in self._banned_chat_ids)

    def _has_active_job(self, chat_id: str) -> bool:
        jid = self._active_job_ids.get(chat_id)
        if not jid:
            return False
        job = self.manager.get_job(jid)
        return bool(job and job.get("status") in ("queued", "downloading", "processing"))

    def set_webhook(self, webhook_url: str, secret_token: str | None = None) -> dict[str, Any]:
        payload: dict[str, Any] = {"url": webhook_url, "drop_pending_updates": True}
        if secret_token:
            payload["secret_token"] = secret_token
        res = self._call("setWebhook", payload, timeout=15)
        if not res:
            raise RuntimeError("Telegram rejected setWebhook request.")
        return res

    def _run_loop(self) -> None:
        me = self._call("getMe", timeout=15)
        if not me or not me.get("result"):
            self.status["running"] = False
            self.status["last_error"] = "Could not verify Telegram bot token (check network/token)."
            print(f"  [Telegram] Failed to connect: {self.status['last_error']}")
            return

        username = me["result"].get("username", "bot")
        self.status["running"] = True
        self.status["bot_username"] = username
        self.status["last_error"] = None
        print(f"  [Telegram] Bot @{username} online (authorized chat: {self.allowed_chat_id})")

        offset = 0
        # Drop stale updates from before startup so we don't replay old commands
        init_updates = self._call("getUpdates", {"offset": -1, "timeout": 1}, timeout=10)
        if init_updates and init_updates.get("result"):
            offset = init_updates["result"][-1]["update_id"] + 1

        while not self._stop_event.is_set():
            try:
                res = self._call("getUpdates", {"offset": offset, "timeout": 25}, timeout=35)
                if not res:
                    time.sleep(3)
                    continue
                for upd in res.get("result") or []:
                    offset = upd["update_id"] + 1
                    try:
                        self._handle_update(upd)
                    except Exception as exc:
                        print(f"  [Telegram] Handler error: {exc}")
            except Exception as exc:
                self.status["last_error"] = str(exc)
                time.sleep(4)

        self.status["running"] = False

    def handle_update(self, upd: dict[str, Any]) -> None:
        """Public entry point for both long-polling and Vercel webhook mode."""
        self._handle_update(upd)

    def _handle_update(self, upd: dict[str, Any]) -> None:
        if "callback_query" in upd:
            self._handle_callback(upd["callback_query"])
            return
        msg = upd.get("message")
        if not msg:
            return
        chat_id = str(msg.get("chat", {}).get("id", ""))
        if self._is_banned(chat_id):
            self.send_message(chat_id, "⛔ You have been blocked from using this bot.")
            return

        sender = msg.get("from") or {}
        label = f"@{sender['username']}" if sender.get("username") else (sender.get("first_name") or "User")
        self._known_users[chat_id] = str(label)
        is_admin = self._is_admin(chat_id)

        text = (msg.get("text") or "").strip()
        if not text:
            return

        if text.startswith(("/start", "/help")):
            admin_section = (
                "\n\n<b>Admin commands:</b>\n"
                "/status — Engine, stats &amp; internet speed\n"
                "/users — List recent users &amp; banned count\n"
                "/ban &lt;chat_id&gt; — Block a user\n"
                "/unban &lt;chat_id&gt; — Unblock a user\n"
                "/cancelall — Cancel all active downloads"
                if is_admin
                else ""
            )
            self.send_message(
                chat_id,
                "🎬 <b>D-Downloader Bot Ready!</b>\n\n"
                "Send any video or audio link from <b>YouTube, Instagram, Facebook, TikTok, X, Reddit, Vimeo, SoundCloud</b>, and 1,000+ sites.\n\n"
                "<b>Quick shortcuts:</b>\n"
                "• <code>&lt;url&gt;</code> — Pick resolution / MP3 / clip with buttons\n"
                "• <code>&lt;url&gt; 720p</code> — Download 720p directly\n"
                "• <code>&lt;url&gt; mp3</code> — Download full MP3 directly\n"
                "• <code>&lt;url&gt; 00:10-00:30</code> — Download video clip\n"
                "• <code>&lt;url&gt; mp3 01:00-02:15</code> — Download MP3 clip\n\n"
                "<b>Commands:</b>\n"
                "/cancel — Cancel your active download"
                + admin_section,
            )
            return

        if text.startswith("/cancelall"):
            if not is_admin:
                self.send_message(chat_id, "🔒 Admin only command.")
                return
            count = 0
            for j in self.manager.list_jobs():
                if self.manager.cancel_job(j["id"]):
                    count += 1
            self.send_message(chat_id, f"🛑 Cancelled <b>{count}</b> active download(s).")
            return

        if text.startswith("/status"):
            if not is_admin:
                self.send_message(chat_id, "🔒 Admin only command.")
                return
            spd = self.manager.get_measured_speed_bps()
            spd_txt = f"{format_bytes(spd)}/s" if spd else "Not measured yet"
            jobs = self.manager.list_jobs()
            active = [j for j in jobs if j["status"] in ("queued", "downloading", "processing")]
            stats = self.manager.get_stats(limit=1)
            self.send_message(
                chat_id,
                f"📡 <b>D-Downloader Admin Status</b>\n"
                f"• Mode: <b>Public (admin-controlled)</b>\n"
                f"• Total downloads: <b>{stats['total_downloads']}</b> (completed: {stats['completed_downloads']})\n"
                f"• Active jobs: <b>{len(active)}</b>\n"
                f"• Users seen: <b>{len(self._known_users)}</b> (banned: {len(self._banned_chat_ids)})\n"
                f"• Measured speed: <code>{spd_txt}</code>\n"
                f"• Downloads dir: <code>downloads/</code>",
            )
            return

        if text.startswith("/users"):
            if not is_admin:
                self.send_message(chat_id, "🔒 Admin only command.")
                return
            if not self._known_users:
                self.send_message(chat_id, f"👥 No users tracked since startup. Banned: <b>{len(self._banned_chat_ids)}</b>")
                return
            lines = []
            for uid, ulbl in list(self._known_users.items())[:25]:
                tag = " (admin)" if self._is_admin(uid) else (" (banned)" if uid in self._banned_chat_ids else "")
                lines.append(f"• <code>{uid}</code> — {str(ulbl).replace('<', '&lt;')}{tag}")
            self.send_message(
                chat_id,
                f"👥 <b>Recent Users ({len(self._known_users)})</b>\n" + "\n".join(lines) + "\n\n<i>Use /ban &lt;id&gt; or /unban &lt;id&gt;.</i>",
            )
            return

        if text.startswith("/ban"):
            if not is_admin:
                self.send_message(chat_id, "🔒 Admin only command.")
                return
            target = text[4:].strip()
            if not re.match(r"^-?\d+$", target):
                self.send_message(chat_id, "Usage: <code>/ban &lt;chat_id&gt;</code>")
                return
            if self._is_admin(target):
                self.send_message(chat_id, "Cannot ban an admin account.")
                return
            self._banned_chat_ids.add(target)
            self.send_message(chat_id, f"🚫 Banned <code>{target}</code>.")
            return

        if text.startswith("/unban"):
            if not is_admin:
                self.send_message(chat_id, "🔒 Admin only command.")
                return
            target = text[6:].strip()
            if target in self._banned_chat_ids:
                self._banned_chat_ids.discard(target)
                self.send_message(chat_id, f"✅ Unbanned <code>{target}</code>.")
            else:
                self.send_message(chat_id, f"<code>{target}</code> was not banned.")
            return

        if text.startswith("/cancel"):
            jid = self._active_job_ids.get(chat_id)
            if jid and self.manager.cancel_job(jid):
                self.send_message(chat_id, "🛑 Cancelling your active download...")
            else:
                self.send_message(chat_id, "You have no active download to cancel.")
            return

        # Check if user is replying with a clip time range after clicking "Clip"
        pending_key = self._awaiting_clip_for.get(chat_id)
        url_match = URL_RE.search(text)
        if pending_key and not url_match:
            r_match = RANGE_RE.search(text)
            if not r_match:
                self.send_message(chat_id, "Please send a valid range like <code>00:10-00:45</code> or <code>01:15 02:30</code> (or send a new link).")
                return
            try:
                s = parse_timestamp(r_match.group(1))
                e = parse_timestamp(r_match.group(2))
                if e <= s:
                    raise ValueError("End must be after start.")
            except ValueError as exc:
                self.send_message(chat_id, f"⚠️ {exc}")
                return
            session = self._sessions.get(pending_key)
            self._awaiting_clip_for.pop(chat_id, None)
            if not session:
                self.send_message(chat_id, "Session expired — please send the link again.")
                return
            session["trim"] = True
            session["start_time"] = s
            session["end_time"] = e
            self._send_format_menu(chat_id, pending_key, session)
            return

        if not url_match:
            self.send_message(chat_id, "Send any YouTube, Instagram, Facebook, TikTok, or web video link to get started!")
            return

        if not is_admin and self._has_active_job(chat_id):
            self.send_message(chat_id, "⏳ You already have a download in progress. Wait for it to finish or send /cancel.")
            return

        raw_url = url_match.group(1)
        opts = _parse_inline_request(text)
        threading.Thread(
            target=self._process_incoming_url,
            args=(chat_id, raw_url, opts),
            daemon=True,
        ).start()

    def _process_incoming_url(self, chat_id: str, raw_url: str, opts: dict[str, Any]) -> None:
        status_msg = self.send_message(chat_id, "🔎 Fetching media details &amp; available qualities...")
        msg_id = status_msg["message_id"] if status_msg else None
        try:
            validate_media_url(raw_url)
            info = fetch_video_info(raw_url)
        except Exception as exc:
            err = f"❌ {exc}"
            if msg_id:
                self.edit_message(chat_id, msg_id, err)
            else:
                self.send_message(chat_id, err)
            return

        key = f"{int(time.time() * 1000) % 10000000}"
        session = {
            "owner_chat_id": chat_id,
            "info": info,
            "trim": opts["trim"],
            "start_time": opts["start_time"],
            "end_time": opts["end_time"],
        }
        with self._lock:
            # Keep last 20 sessions
            if len(self._sessions) > 20:
                oldest = next(iter(self._sessions))
                self._sessions.pop(oldest, None)
            self._sessions[key] = session

        # Power-user shortcut: if user explicitly specified quality/mp3/range in text, start immediately!
        if opts["trim"] or opts["height"] is not None or opts["mode"] == "audio":
            if msg_id:
                self.edit_message(chat_id, msg_id, f"⚡ Starting download for <b>{info['title'][:60]}</b>...")
            self._launch_job(
                chat_id=chat_id,
                info=info,
                mode=opts["mode"],
                height=opts["height"],
                audio_format=opts["audio_format"],
                audio_bitrate="192",
                trim=opts["trim"],
                start_time=opts["start_time"],
                end_time=opts["end_time"],
                status_msg_id=msg_id,
            )
            return

        if msg_id:
            self._send_format_menu(chat_id, key, session, edit_msg_id=msg_id)
        else:
            self._send_format_menu(chat_id, key, session)

    def _send_format_menu(self, chat_id: str, key: str, session: dict[str, Any], edit_msg_id: int | None = None) -> None:
        info = session["info"]
        trim = session.get("trim")
        range_line = (
            f"✂️ Clip: <code>{format_duration(session['start_time'])} → {format_duration(session['end_time'])}</code>\n"
            if trim
            else f"⏱ Length: <code>{info['duration_str']}</code>\n"
        )
        title_safe = str(info["title"]).replace("<", "&lt;").replace(">", "&gt;")[:90]
        header = (
            f"🎬 <b>{title_safe}</b>\n"
            f"🌐 {info['platform']} • {info['channel'][:40]}\n"
            f"{range_line}"
            f"\nChoose format &amp; resolution:"
        )

        rows: list[list[dict[str, str]]] = []
        res_buttons = []
        seen_h = set()
        for r in info.get("resolutions") or []:
            h = r["height"]
            if h in (2160, 1440, 1080, 720, 480, 360, 240, 144) and h not in seen_h:
                seen_h.add(h)
                sz = f" (~{r['estimated_size_str']})" if (r.get("estimated_size_str") and not trim) else ""
                res_buttons.append({"text": f"📹 {h}p{sz}", "callback_data": f"dl|{key}|v|{h}"})
        if not info.get("is_audio_only"):
            if not res_buttons:
                res_buttons.append({"text": "📹 Best MP4", "callback_data": f"dl|{key}|v|best"})
            for i in range(0, min(len(res_buttons), 6), 2):
                rows.append(res_buttons[i:i + 2])

        rows.append([
            {"text": "🎵 MP3 320k", "callback_data": f"dl|{key}|a|320"},
            {"text": "🎵 MP3 192k", "callback_data": f"dl|{key}|a|192"},
            {"text": "🎵 MP3 128k", "callback_data": f"dl|{key}|a|128"},
        ])
        if not trim:
            rows.append([{"text": "✂️ Set Start → End Clip", "callback_data": f"clip|{key}"}])

        markup = {"inline_keyboard": rows}
        if edit_msg_id:
            self.edit_message(chat_id, edit_msg_id, header, markup)
        else:
            self.send_message(chat_id, header, markup)

    def _handle_callback(self, cb: dict[str, Any]) -> None:
        cb_id = cb.get("id")
        msg = cb.get("message") or {}
        chat_id = str(msg.get("chat", {}).get("id", ""))
        msg_id = msg.get("message_id")
        data = cb.get("data") or ""

        if self._is_banned(chat_id):
            self._call("answerCallbackQuery", {"callback_query_id": cb_id, "text": "Blocked", "show_alert": True})
            return

        self._call("answerCallbackQuery", {"callback_query_id": cb_id})
        parts = data.split("|")
        if not parts:
            return

        if parts[0] == "clip" and len(parts) == 2:
            key = parts[1]
            session = self._sessions.get(key)
            if not session or (session.get("owner_chat_id") != chat_id and not self._is_admin(chat_id)):
                self.send_message(chat_id, "Session expired — please send the link again.")
                return
            self._awaiting_clip_for[chat_id] = key
            dur = session["info"].get("duration_str", "00:00")
            self.send_message(
                chat_id,
                f"✂️ Send your <b>start</b> and <b>end</b> timestamps (max <code>{dur}</code>):\n"
                f"Examples: <code>00:10-00:45</code> or <code>01:15 02:30</code>",
            )
            return

        if parts[0] == "dl" and len(parts) == 4:
            _, key, kind, val = parts
            session = self._sessions.get(key)
            if not session or (session.get("owner_chat_id") != chat_id and not self._is_admin(chat_id)):
                self.send_message(chat_id, "Session expired — please send the link again.")
                return
            info = session["info"]
            if kind == "v":
                height = None if val == "best" else int(val)
                self._launch_job(
                    chat_id=chat_id,
                    info=info,
                    mode="video",
                    height=height,
                    audio_format="mp3",
                    audio_bitrate="192",
                    trim=session["trim"],
                    start_time=session["start_time"],
                    end_time=session["end_time"],
                    status_msg_id=msg_id,
                )
            elif kind == "a":
                self._launch_job(
                    chat_id=chat_id,
                    info=info,
                    mode="audio",
                    height=None,
                    audio_format="mp3",
                    audio_bitrate=val,
                    trim=session["trim"],
                    start_time=session["start_time"],
                    end_time=session["end_time"],
                    status_msg_id=msg_id,
                )

    def _launch_job(
        self,
        chat_id: str,
        info: dict[str, Any],
        mode: str,
        height: int | None,
        audio_format: str,
        audio_bitrate: str,
        trim: bool,
        start_time: float | None,
        end_time: float | None,
        status_msg_id: int | None = None,
    ) -> None:
        # Pick matching resolution estimated size for smart initial ETA
        est_size = None
        if mode == "video":
            res_list = info.get("resolutions") or []
            chosen = next((r for r in res_list if r["height"] == height), None) if height else (res_list[0] if res_list else None)
            if chosen and chosen.get("estimated_size"):
                est_size = chosen["estimated_size"]
        elif info.get("duration"):
            kbps = 220 if audio_bitrate == "vbr" else int(audio_bitrate)
            est_size = int((kbps * 1000 / 8) * float(info["duration"]))

        if est_size and trim and start_time is not None and end_time is not None and info.get("duration"):
            est_size = int(est_size * max(0.01, (end_time - start_time) / float(info["duration"])))

        payload = {
            "url": info["url"],
            "title": info["title"],
            "thumbnail": info.get("thumbnail"),
            "duration": info.get("duration"),
            "estimated_size": est_size,
            "user": f"telegram:{chat_id}",
            "source": "telegram",
            "mode": mode,
            "trim": trim,
            "start_time": start_time,
            "end_time": end_time,
            "accurate_cut": True,
            "container": "mp4",
            "height": height,
            "audio_format": audio_format,
            "audio_bitrate": audio_bitrate,
            "embed_metadata": True,
        }
        try:
            job = self.manager.start_job(payload)
        except Exception as exc:
            self.send_message(chat_id, f"❌ Could not start download: {exc}")
            return

        jid = job["id"]
        self._active_job_ids[chat_id] = jid
        if not status_msg_id:
            sent = self.send_message(chat_id, f"⏳ Starting <b>{job['format_label']}</b>...")
            status_msg_id = sent["message_id"] if sent else None

        threading.Thread(
            target=self._watch_and_deliver,
            args=(chat_id, jid, status_msg_id, info),
            daemon=True,
        ).start()

    def _watch_and_deliver(self, chat_id: str, job_id: str, msg_id: int | None, info: dict[str, Any]) -> None:
        last_edit = 0.0
        last_text = ""
        while not self._stop_event.is_set():
            job = self.manager.get_job(job_id)
            if not job:
                return
            status = job["status"]
            now = time.time()
            pct = float(job.get("progress") or 0.0)
            bar = _progress_bar(pct)
            title_safe = str(job["title"]).replace("<", "&lt;").replace(">", "&gt;")[:70]

            if status in ("done", "error", "cancelled"):
                break

            if msg_id and (now - last_edit >= 2.2):
                lines = [
                    f"⬇️ <b>{title_safe}</b>",
                    f"<code>{bar}</code> <b>{pct:.0f}%</b>",
                    f"📌 {job.get('stage') or 'Working...'}",
                ]
                stats = []
                if job.get("downloaded_str") and job.get("total_str"):
                    stats.append(f"{job['downloaded_str']} / {job['total_str']}")
                elif job.get("downloaded_str"):
                    stats.append(job["downloaded_str"])
                if job.get("speed_str"):
                    stats.append(job["speed_str"])
                if job.get("eta_str"):
                    stats.append(f"ETA {job['eta_str']}")
                if stats:
                    lines.append(f"⚡ {' • '.join(stats)}")
                txt = "\n".join(lines)
                if txt != last_text:
                    self.edit_message(chat_id, msg_id, txt)
                    last_text = txt
                    last_edit = now
            time.sleep(0.8)

        job = self.manager.get_job(job_id)
        if not job:
            return
        title_safe = str(job["title"]).replace("<", "&lt;").replace(">", "&gt;")[:80]

        if job["status"] == "cancelled":
            if msg_id:
                self.edit_message(chat_id, msg_id, f"🛑 Cancelled: <b>{title_safe}</b>")
            return
        if job["status"] == "error":
            if msg_id:
                self.edit_message(chat_id, msg_id, f"❌ Failed: <b>{title_safe}</b>\n{job.get('error') or ''}")
            return

        file_path = DOWNLOADS_DIR / (job.get("filename") or "")
        size = int(job.get("filesize") or 0)
        caption = (
            f"✅ <b>{title_safe}</b>\n"
            f"{job['format_label']} • {job['range_label']} • {job.get('filesize_str') or ''}"
        )

        if not file_path.is_file():
            if msg_id:
                self.edit_message(chat_id, msg_id, f"✅ Saved on PC, file missing for upload: {job.get('filename')}")
            return

        if size > TG_MAX_UPLOAD_BYTES:
            if msg_id:
                if self._is_admin(chat_id):
                    self.edit_message(
                        chat_id,
                        msg_id,
                        f"✅ <b>Downloaded to host!</b>\n"
                        f"<b>{title_safe}</b>\n"
                        f"Size: <code>{job.get('filesize_str')}</code> (exceeds Telegram's 50 MB bot upload limit).\n"
                        f"Saved at: <code>downloads/{file_path.name}</code>\n\n"
                        f"<i>Tip: pick a lower resolution or shorter clip to receive it directly in Telegram.</i>",
                    )
                else:
                    self.edit_message(
                        chat_id,
                        msg_id,
                        f"⚠️ <b>File too large for Telegram ({job.get('filesize_str')})</b>\n"
                        f"Telegram limits bot uploads to 50 MB.\n\n"
                        f"<i>Please pick a lower resolution (e.g. 360p/480p), MP3 audio, or a shorter clip.</i>",
                    )
            return

        if msg_id:
            self.edit_message(chat_id, msg_id, f"📤 Uploading <b>{title_safe}</b> ({job.get('filesize_str')}) to Telegram...")

        try:
            with open(file_path, "rb") as f:
                if job["mode"] == "audio":
                    res = self._call(
                        "sendAudio",
                        payload={
                            "chat_id": chat_id,
                            "caption": caption,
                            "parse_mode": "HTML",
                            "title": job["title"][:60],
                            "performer": str(info.get("channel") or job["platform"])[:60],
                        },
                        files={"audio": (file_path.name, f)},
                        timeout=180,
                    )
                else:
                    res = self._call(
                        "sendVideo",
                        payload={
                            "chat_id": chat_id,
                            "caption": caption,
                            "parse_mode": "HTML",
                            "supports_streaming": "true",
                        },
                        files={"video": (file_path.name, f)},
                        timeout=180,
                    )
            if res and msg_id:
                self.edit_message(chat_id, msg_id, f"✅ Delivered! <code>{job.get('filesize_str')}</code>")
            elif msg_id:
                self.edit_message(chat_id, msg_id, f"✅ Saved on PC at <code>downloads/{file_path.name}</code> (Telegram upload failed).")
        except Exception as exc:
            if msg_id:
                self.edit_message(chat_id, msg_id, f"✅ Saved on PC at <code>downloads/{file_path.name}</code> (Upload error: {exc})")
