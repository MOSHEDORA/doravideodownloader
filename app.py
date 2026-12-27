from __future__ import annotations

import os
from pathlib import Path
from flask import Flask, Response, jsonify, request, send_file, send_from_directory

try:
    from dotenv import load_dotenv
    load_dotenv(Path(__file__).resolve().parent / ".env")
except ImportError:
    pass

from downloader import (
    COOKIES_FILE,
    DOWNLOADS_DIR,
    IS_VERCEL,
    JobManager,
    delete_cookies_txt,
    fetch_video_info,
    format_bytes,
    get_internal_cookies_path,
    get_system_status,
    resolve_download_path,
    save_cookies_txt,
    sync_cookies_from_browser,
    update_yt_dlp,
)
from telegram_bot import ClipTubeTelegramBot

BASE_DIR = Path(__file__).resolve().parent
STATIC_DIR = BASE_DIR / "static"

FAVICON_SVG = (
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32">'
    '<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">'
    '<stop offset="0%" stop-color="#ff4655"/><stop offset="100%" stop-color="#ff6b4a"/>'
    '</linearGradient></defs>'
    '<rect width="32" height="32" rx="8" fill="url(#g)"/>'
    '<polygon points="12,9 24,16 12,23" fill="#fff"/></svg>'
)

app = Flask(__name__, static_folder=str(STATIC_DIR), static_url_path="")
manager = JobManager()

tg_token = os.environ.get("TELEGRAM_TOKEN", "").strip()
tg_chat_id = os.environ.get("TELEGRAM_CHAT_ID", "").strip()
tg_bot = ClipTubeTelegramBot(tg_token, tg_chat_id, manager) if (tg_token and tg_chat_id) else None


@app.route("/")
def index():
    return send_from_directory(str(STATIC_DIR), "index.html")


@app.get("/favicon.ico")
def favicon():
    return Response(FAVICON_SVG, mimetype="image/svg+xml")


@app.get("/api/health")
def api_health():
    status = get_system_status()
    spd = manager.get_measured_speed_bps()
    status["measured_speed_bps"] = round(spd, 1) if spd else None
    status["measured_speed_str"] = f"{format_bytes(spd)}/s" if spd else None
    stats = manager.get_stats(limit=1)
    status["total_downloads"] = stats["total_downloads"]
    status["completed_downloads"] = stats["completed_downloads"]
    status["telegram"] = {
        **(tg_bot.status if tg_bot else {"enabled": False, "running": False, "bot_username": None}),
        "mode": "webhook" if os.environ.get("VERCEL") else "polling",
    }
    return jsonify(status)


@app.post("/api/telegram/webhook")
def api_telegram_webhook():
    if not tg_bot:
        return jsonify({"ok": False, "error": "Telegram bot not configured."}), 503
    secret = os.environ.get("TELEGRAM_WEBHOOK_SECRET", "").strip()
    if secret:
        incoming = request.headers.get("X-Telegram-Bot-Api-Secret-Token", "")
        if incoming != secret:
            return jsonify({"ok": False, "error": "Invalid webhook secret."}), 403
    update = request.get_json(silent=True) or {}
    if update:
        try:
            tg_bot.handle_update(update)
        except Exception as exc:
            return jsonify({"ok": False, "error": str(exc)}), 500
    return jsonify({"ok": True})


@app.post("/api/telegram/set-webhook")
def api_telegram_set_webhook():
    if not tg_bot:
        return jsonify({"ok": False, "error": "Telegram bot not configured."}), 503
    body = request.get_json(silent=True) or {}
    webhook_url = (body.get("url") or "").strip()
    if not webhook_url:
        host = request.headers.get("X-Forwarded-Host") or request.host
        proto = request.headers.get("X-Forwarded-Proto") or "https"
        webhook_url = f"{proto}://{host}/api/telegram/webhook"
    secret = os.environ.get("TELEGRAM_WEBHOOK_SECRET", "").strip() or None
    try:
        tg_bot.set_webhook(webhook_url, secret_token=secret)
        return jsonify({"ok": True, "webhook_url": webhook_url})
    except Exception as exc:
        return jsonify({"ok": False, "error": str(exc)}), 500


@app.post("/api/update-engine")
def api_update_engine():
    try:
        res = update_yt_dlp()
        return jsonify({"ok": True, **res})
    except Exception as exc:
        return jsonify({"ok": False, "error": str(exc)}), 500


@app.post("/api/cookies")
def api_save_cookies():
    body = request.get_json(silent=True) or {}
    content = body.get("content", "")
    try:
        save_cookies_txt(content)
        return jsonify({"ok": True, "cookies_txt": True})
    except ValueError as exc:
        return jsonify({"ok": False, "error": str(exc)}), 400
    except Exception as exc:
        return jsonify({"ok": False, "error": str(exc)}), 500


@app.delete("/api/cookies")
def api_delete_cookies():
    delete_cookies_txt()
    return jsonify({"ok": True, "cookies_txt": False})


@app.post("/api/cookies/sync")
def api_sync_cookies():
    body = request.get_json(silent=True) or {}
    browser = (body.get("browser") or "auto").strip().lower()
    try:
        res = sync_cookies_from_browser(browser=browser)
        return jsonify({"ok": True, **res})
    except ValueError as exc:
        return jsonify({"ok": False, "error": str(exc)}), 400
    except RuntimeError as exc:
        return jsonify({"ok": False, "error": str(exc)}), 422
    except Exception as exc:
        return jsonify({"ok": False, "error": str(exc)}), 500


@app.get("/api/cookies/vercel-b64")
def api_cookies_vercel_b64():
    """Return base64 cookies.txt for pasting into Vercel env vars (localhost local-mode only)."""
    import base64
    if IS_VERCEL or request.remote_addr not in ("127.0.0.1", "::1"):
        return jsonify({"ok": False, "error": "Only available on localhost."}), 403
    path = get_internal_cookies_path()
    if not path:
        return jsonify({"ok": False, "error": "No cookies.txt saved yet. Sync from a browser first."}), 404
    b64 = base64.b64encode(path.read_bytes()).decode("ascii")
    return jsonify({"ok": True, "b64": b64, "bytes": path.stat().st_size})


@app.post("/api/info")
def api_info():
    body = request.get_json(silent=True) or {}
    url = body.get("url", "")
    cookies_browser = body.get("cookies_browser") or None
    try:
        data = fetch_video_info(url, cookies_browser=cookies_browser)
        return jsonify({"ok": True, "video": data})
    except ValueError as exc:
        return jsonify({"ok": False, "error": str(exc)}), 400
    except RuntimeError as exc:
        return jsonify({"ok": False, "error": str(exc)}), 422
    except Exception as exc:
        return jsonify({"ok": False, "error": f"Unexpected error: {exc}"}), 500


@app.get("/api/stats")
def api_stats():
    limit = request.args.get("limit", default=50, type=int) or 50
    return jsonify({"ok": True, **manager.get_stats(limit=min(limit, 500))})


@app.post("/api/download")
def api_download():
    body = request.get_json(silent=True) or {}
    # Attach caller identifier & source for usage_stats.json logging
    fwd = request.headers.get("X-Forwarded-For", "")
    client_ip = fwd.split(",")[0].strip() if fwd else (request.remote_addr or "web_user")
    body.setdefault("user", client_ip)
    body.setdefault("source", "web")
    try:
        job = manager.start_job(body)
        return jsonify({"ok": True, "job": job}), 202
    except ValueError as exc:
        return jsonify({"ok": False, "error": str(exc)}), 400
    except Exception as exc:
        return jsonify({"ok": False, "error": f"Could not start download: {exc}"}), 500


@app.get("/api/jobs")
def api_jobs():
    return jsonify({"ok": True, "jobs": manager.list_jobs()})


@app.get("/api/jobs/<job_id>")
def api_job(job_id: str):
    job = manager.get_job(job_id)
    if not job:
        return jsonify({"ok": False, "error": "Job not found"}), 404
    return jsonify({"ok": True, "job": job})


@app.post("/api/jobs/<job_id>/cancel")
def api_cancel_job(job_id: str):
    ok = manager.cancel_job(job_id)
    if not ok:
        return jsonify({"ok": False, "error": "Job cannot be cancelled or was not found."}), 404
    return jsonify({"ok": True})


@app.get("/api/history")
def api_history():
    return jsonify({"ok": True, "history": manager.list_history()})


@app.get("/api/files/<path:filename>")
def api_get_file(filename: str):
    target = resolve_download_path(filename)
    if not target or not target.is_file():
        return jsonify({"ok": False, "error": "File not found."}), 404
    return send_file(str(target), as_attachment=True, download_name=target.name)


@app.delete("/api/files/<path:filename>")
def api_delete_file(filename: str):
    deleted = manager.delete_history_file(filename)
    if not deleted:
        return jsonify({"ok": False, "error": "File not found."}), 404
    return jsonify({"ok": True})


@app.post("/api/open-folder")
def api_open_folder():
    try:
        DOWNLOADS_DIR.mkdir(parents=True, exist_ok=True)
        if os.name == "nt":
            os.startfile(str(DOWNLOADS_DIR))
            return jsonify({"ok": True})
        return jsonify({"ok": False, "error": "Not supported on this OS."}), 400
    except Exception as exc:
        return jsonify({"ok": False, "error": str(exc)}), 500


if __name__ == "__main__":
    if tg_bot and not os.environ.get("VERCEL"):
        tg_bot.start()
    default_host = "0.0.0.0" if os.environ.get("RENDER") else "127.0.0.1"
    host = os.environ.get("HOST", default_host)
    port = int(os.environ.get("PORT", "5050"))
    print(f"\n  D-Downloader running at http://{host}:{port}\n  Downloads saved to: {DOWNLOADS_DIR}\n")
    app.run(host=host, port=port, debug=False, threaded=True)
