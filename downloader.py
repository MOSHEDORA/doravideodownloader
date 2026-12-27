from __future__ import annotations

import base64
import ipaddress
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Callable
from urllib.parse import parse_qs, urlparse

import yt_dlp
from yt_dlp.utils import download_range_func

try:
    import imageio_ffmpeg
except ImportError:
    imageio_ffmpeg = None

try:
    from mutagen.id3 import APIC, ID3, TALB, TDRC, TIT2, TPE1, error as ID3Error
    from mutagen.mp3 import MP3
except ImportError:
    MP3 = None

try:
    from PIL import Image
except ImportError:
    Image = None


BASE_DIR = Path(__file__).resolve().parent
IS_VERCEL = bool(os.environ.get("VERCEL"))
STORAGE_ROOT = (Path(tempfile.gettempdir()) / "cliptube") if IS_VERCEL else BASE_DIR
DOWNLOADS_DIR = STORAGE_ROOT / "downloads"
TEMP_DIR = DOWNLOADS_DIR / ".tmp"
BIN_DIR = STORAGE_ROOT / ".bin"
HISTORY_FILE = DOWNLOADS_DIR / ".history.json"
SPEED_FILE = DOWNLOADS_DIR / ".speed.json"
STATS_FILE = STORAGE_ROOT / "usage_stats.json"
COOKIES_FILE = STORAGE_ROOT / "cookies.txt"
COOKIES_JSON_FILE = STORAGE_ROOT / "cookies.json"

COOKIE_SYNC_DOMAINS = (
    "youtube.com",
    "youtu.be",
    "google.com",
    "googleusercontent.com",
    "googlevideo.com",
    "instagram.com",
    "facebook.com",
    "fb.com",
    "fb.watch",
    "tiktok.com",
    "twitter.com",
    "x.com",
    "reddit.com",
    "vimeo.com",
    "twitch.tv",
    "soundcloud.com",
    "dailymotion.com",
    "pinterest.com",
    "linkedin.com",
    "threads.net",
)

FFMPEG_TIME_RE = re.compile(r"time=\s*(\d+):(\d+):(\d+(?:\.\d+)?)")
FFMPEG_SIZE_RE = re.compile(r"(?:size|Lsize)=\s*(\d+(?:\.\d+)?)\s*(B|kB|KiB|MB|MiB|GB|GiB)", re.IGNORECASE)
FFMPEG_SPEED_RE = re.compile(r"speed=\s*(\d+(?:\.\d+)?)x", re.IGNORECASE)

YOUTUBE_HOSTS = {
    "youtube.com",
    "www.youtube.com",
    "m.youtube.com",
    "music.youtube.com",
    "youtube-nocookie.com",
    "www.youtube-nocookie.com",
    "youtu.be",
    "www.youtu.be",
}

SUPPORTED_BROWSERS = ["chrome", "edge", "firefox", "brave", "opera", "vivaldi", "chromium"]

PLATFORM_PATTERNS = [
    (("youtube.com", "youtu.be", "youtube-nocookie.com"), "YouTube"),
    (("instagram.com", "instagr.am"), "Instagram"),
    (("facebook.com", "fb.watch", "fb.com"), "Facebook"),
    (("tiktok.com", "vm.tiktok.com"), "TikTok"),
    (("twitter.com", "x.com", "t.co"), "X / Twitter"),
    (("reddit.com", "redd.it", "v.redd.it"), "Reddit"),
    (("vimeo.com",), "Vimeo"),
    (("twitch.tv", "clips.twitch.tv"), "Twitch"),
    (("soundcloud.com", "on.soundcloud.com"), "SoundCloud"),
    (("dailymotion.com", "dai.ly"), "Dailymotion"),
    (("pinterest.com", "pin.it"), "Pinterest"),
    (("linkedin.com",), "LinkedIn"),
    (("threads.net",), "Threads"),
    (("streamable.com",), "Streamable"),
    (("rumble.com",), "Rumble"),
    (("bilibili.com",), "Bilibili"),
    (("snapchat.com",), "Snapchat"),
]

BLOCKED_HOSTNAMES = {
    "localhost",
    "localhost.localdomain",
    "metadata.google.internal",
    "metadata",
}

RESOLUTION_LABELS = {
    4320: "8K",
    2880: "5K",
    2160: "4K",
    1440: "2K QHD",
    1080: "Full HD",
    720: "HD",
    480: "SD",
    360: "Standard",
    240: "Low",
    144: "Tiny",
}

VIDEO_CONTAINERS = {"mp4", "mkv", "webm"}
AUDIO_FORMATS = {"mp3", "m4a", "wav", "flac", "opus"}
MP3_BITRATES = {"320", "256", "192", "128", "vbr"}

DEFAULT_HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) "
        "Chrome/131.0.0.0 Safari/537.36"
    ),
    "Accept-Language": "en-US,en;q=0.9",
}


def ensure_dirs() -> None:
    DOWNLOADS_DIR.mkdir(parents=True, exist_ok=True)
    TEMP_DIR.mkdir(parents=True, exist_ok=True)
    _bootstrap_internal_cookies()


def _bootstrap_internal_cookies() -> None:
    """Ensure server-side cookies.txt is ready from env var (COOKIES_TXT / COOKIES_TXT_B64) or local file."""
    env_b64 = os.environ.get("COOKIES_TXT_B64", "").strip()
    env_raw = os.environ.get("COOKIES_TXT", "").strip()
    if env_b64:
        try:
            decoded = base64.b64decode(env_b64).decode("utf-8", errors="replace").strip()
            if decoded:
                COOKIES_FILE.parent.mkdir(parents=True, exist_ok=True)
                COOKIES_FILE.write_text(decoded + "\n", encoding="utf-8")
                return
        except Exception:
            pass
    if env_raw:
        try:
            # Handle escaped \n from single-line env vars
            text = env_raw.replace("\\n", "\n").strip()
            if text:
                COOKIES_FILE.parent.mkdir(parents=True, exist_ok=True)
                COOKIES_FILE.write_text(text + "\n", encoding="utf-8")
                return
        except Exception:
            pass
    # If running on Vercel and a cookies.txt exists in the bundle root, mirror it into writable temp storage
    bundled_cookies = BASE_DIR / "cookies.txt"
    if IS_VERCEL and bundled_cookies.is_file() and bundled_cookies.stat().st_size > 0 and not COOKIES_FILE.exists():
        try:
            COOKIES_FILE.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(bundled_cookies, COOKIES_FILE)
        except Exception:
            pass


def get_internal_cookies_path() -> Path | None:
    """Return active internal cookies.txt path if present and non-empty."""
    _bootstrap_internal_cookies()
    for candidate in (COOKIES_FILE, BASE_DIR / "cookies.txt"):
        if candidate.is_file() and candidate.stat().st_size > 0:
            return candidate
    return None


def _ensure_on_path(directory: str) -> None:
    current = os.environ.get("PATH", "")
    parts = current.split(os.pathsep) if current else []
    norm = os.path.normcase(os.path.abspath(directory))
    if not any(os.path.normcase(os.path.abspath(p)) == norm for p in parts if p):
        os.environ["PATH"] = directory + os.pathsep + current


def resolve_ffmpeg() -> dict[str, Any]:
    """Find ffmpeg on PATH or via imageio-ffmpeg, linking it as ffmpeg.exe and adding to PATH for yt-dlp."""
    system_ffmpeg = shutil.which("ffmpeg")
    system_ffprobe = shutil.which("ffprobe")
    if system_ffmpeg:
        ff_dir = str(Path(system_ffmpeg).parent)
        _ensure_on_path(ff_dir)
        return {
            "available": True,
            "path": system_ffmpeg,
            "dir": ff_dir,
            "source": "system",
            "ffprobe": bool(system_ffprobe),
            "version": _get_ffmpeg_version(system_ffmpeg),
        }

    if imageio_ffmpeg is not None:
        try:
            bundled = Path(imageio_ffmpeg.get_ffmpeg_exe())
            if bundled.exists():
                BIN_DIR.mkdir(parents=True, exist_ok=True)
                target = BIN_DIR / ("ffmpeg.exe" if os.name == "nt" else "ffmpeg")
                if not target.exists():
                    try:
                        os.link(bundled, target)
                    except OSError:
                        shutil.copy2(bundled, target)
                if os.name != "nt":
                    try:
                        os.chmod(target, 0o755)
                    except OSError:
                        pass
                ff_dir = str(BIN_DIR)
                _ensure_on_path(ff_dir)
                return {
                    "available": True,
                    "path": str(target),
                    "dir": ff_dir,
                    "source": "imageio-ffmpeg",
                    "ffprobe": False,
                    "version": _get_ffmpeg_version(str(target)),
                }
        except Exception:
            pass

    return {
        "available": False,
        "path": None,
        "dir": None,
        "source": None,
        "ffprobe": False,
        "version": None,
    }


def _get_ffmpeg_version(ffmpeg_path: str) -> str | None:
    try:
        proc = subprocess.run(
            [ffmpeg_path, "-version"],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        first_line = (proc.stdout or "").splitlines()[0] if proc.stdout else ""
        match = re.search(r"ffmpeg version ([^\s]+)", first_line)
        return match.group(1) if match else first_line[:40] or None
    except Exception:
        return None


def _get_installed_yt_dlp_version() -> str:
    try:
        proc = subprocess.run(
            [sys.executable, "-c", "import yt_dlp; print(yt_dlp.version.__version__)"],
            capture_output=True,
            text=True,
            timeout=6,
            check=False,
        )
        ver = (proc.stdout or "").strip()
        return ver or yt_dlp.version.__version__
    except Exception:
        return yt_dlp.version.__version__


def get_system_status() -> dict[str, Any]:
    ff = resolve_ffmpeg()
    installed_ver = _get_installed_yt_dlp_version()
    loaded_ver = yt_dlp.version.__version__
    internal_cookies = get_internal_cookies_path()
    return {
        "yt_dlp_version": loaded_ver,
        "yt_dlp_installed_version": installed_ver,
        "restart_needed": installed_ver != loaded_ver,
        "ffmpeg": ff,
        "mutagen": MP3 is not None,
        "pillow": Image is not None,
        "cookies_txt": internal_cookies is not None,
        "cookies_source": (
            "env" if (os.environ.get("COOKIES_TXT_B64") or os.environ.get("COOKIES_TXT"))
            else ("server_file" if internal_cookies else None)
        ),
        "supported_browsers": [] if (IS_VERCEL or os.environ.get("RENDER")) else SUPPORTED_BROWSERS,
        "proxy_enabled": bool(_get_proxy_url()),
        "deno": bool(shutil.which("deno")),
        "serverless": IS_VERCEL,
        "downloads_dir": str(DOWNLOADS_DIR),
    }


def update_yt_dlp() -> dict[str, Any]:
    old_ver = yt_dlp.version.__version__
    proc = subprocess.run(
        [sys.executable, "-m", "pip", "install", "-U", "yt-dlp"],
        capture_output=True,
        text=True,
        timeout=120,
        check=False,
    )
    if proc.returncode != 0:
        err = (proc.stderr or proc.stdout or "pip update failed").strip()
        raise RuntimeError(err[-400:])
    new_ver = _get_installed_yt_dlp_version()
    return {
        "old_version": old_ver,
        "new_version": new_ver,
        "updated": new_ver != old_ver,
        "restart_needed": new_ver != old_ver,
        "output": (proc.stdout or "").strip()[-300:],
    }


def save_cookies_txt(content: str) -> None:
    text = (content or "").strip()
    if not text:
        raise ValueError("Cookies content is empty.")
    COOKIES_FILE.write_text(text + "\n", encoding="utf-8")


def delete_cookies_txt() -> bool:
    removed = False
    for p in (COOKIES_FILE, COOKIES_JSON_FILE):
        if p.exists():
            p.unlink(missing_ok=True)
            removed = True
    return removed


def _is_media_cookie_domain(domain: str) -> bool:
    d = (domain or "").lstrip(".").lower()
    if not d:
        return False
    return any(d == allowed or d.endswith("." + allowed) for allowed in COOKIE_SYNC_DOMAINS)


def _write_netscape_cookies(cookies: list[Any], out_path: Path) -> int:
    lines = ["# Netscape HTTP Cookie File", "# Generated by D-Downloader local cookie sync"]
    count = 0
    for c in cookies:
        domain = getattr(c, "domain", "") or ""
        if not domain:
            continue
        include_sub = "TRUE" if domain.startswith(".") else "FALSE"
        path = getattr(c, "path", "/") or "/"
        secure = "TRUE" if getattr(c, "secure", False) else "FALSE"
        expires = int(getattr(c, "expires", 0) or 0)
        name = getattr(c, "name", "") or ""
        value = getattr(c, "value", "") or ""
        if not name:
            continue
        lines.append(f"{domain}\t{include_sub}\t{path}\t{secure}\t{expires}\t{name}\t{value}")
        count += 1
    out_path.parent.mkdir(parents=True, exist_ok=True)
    tmp = out_path.with_suffix(".txt.tmp")
    tmp.write_text("\n".join(lines) + "\n", encoding="utf-8")
    os.replace(tmp, out_path)
    return count


def sync_cookies_from_browser(browser: str = "auto") -> dict[str, Any]:
    """Read media-site cookies from a local browser and save them internally as cookies.txt + cookies.json."""
    if IS_VERCEL:
        raise RuntimeError(
            "Browser cookie sync only works when running locally on your PC. "
            "On Vercel, set the COOKIES_TXT_B64 environment variable."
        )

    from datetime import datetime
    from yt_dlp.cookies import extract_cookies_from_browser

    choice = (browser or "auto").strip().lower()
    if choice == "auto":
        # Prefer Firefox first because it never locks its cookie DB while open on Windows
        candidates = ["firefox", "edge", "chrome", "brave", "opera", "vivaldi", "chromium"]
    elif choice in SUPPORTED_BROWSERS:
        candidates = [choice]
    else:
        raise ValueError(f"Unsupported browser: {choice}")

    errors: list[str] = []
    for b in candidates:
        try:
            jar = extract_cookies_from_browser(b)
            matched = [c for c in jar if _is_media_cookie_domain(getattr(c, "domain", ""))]
            if not matched:
                errors.append(f"{b}: no YouTube/Instagram/Facebook cookies found (make sure you're signed in)")
                continue

            count = _write_netscape_cookies(matched, COOKIES_FILE)
            domains = sorted({(getattr(c, "domain", "") or "").lstrip(".").lower() for c in matched if getattr(c, "domain", "")})
            meta = {
                "browser": b,
                "synced_at": datetime.now().astimezone().isoformat(timespec="seconds"),
                "cookie_count": count,
                "domains": domains,
                "cookies": [
                    {
                        "domain": getattr(c, "domain", ""),
                        "name": getattr(c, "name", ""),
                        "value": getattr(c, "value", ""),
                        "path": getattr(c, "path", "/"),
                        "secure": bool(getattr(c, "secure", False)),
                        "expires": int(getattr(c, "expires", 0) or 0),
                    }
                    for c in matched
                ],
            }
            tmp_json = COOKIES_JSON_FILE.with_suffix(".json.tmp")
            tmp_json.write_text(json.dumps(meta, indent=2), encoding="utf-8")
            os.replace(tmp_json, COOKIES_JSON_FILE)

            return {
                "browser": b,
                "cookie_count": count,
                "domains": domains,
                "synced_at": meta["synced_at"],
                "cookies_file": str(COOKIES_FILE),
                "cookies_json_file": str(COOKIES_JSON_FILE),
            }
        except Exception as exc:
            msg = str(exc)
            low = msg.lower()
            if "could not copy chrome cookie database" in low or "permission denied" in low or "locked" in low:
                errors.append(f"{b}: database is locked (close {b.title()} completely and retry)")
            elif "failed to decrypt" in low or "dpapi" in low:
                errors.append(f"{b}: Windows encryption blocked cookie read (try Firefox or close {b.title()})")
            elif "could not find" in low or "not exist" in low:
                errors.append(f"{b}: not installed or no profile found")
            else:
                errors.append(f"{b}: {msg[:140]}")

    summary = "; ".join(errors) if errors else "No readable browser cookies found."
    raise RuntimeError(f"Could not sync cookies automatically. {summary}")


def _detect_platform(host: str) -> str:
    h = host.lower()
    for domains, label in PLATFORM_PATTERNS:
        if any(h == d or h.endswith("." + d) for d in domains):
            return label
    cleaned = h.removeprefix("www.").removeprefix("m.")
    return cleaned.split(".")[0].capitalize() if cleaned else "Web"


def _extract_youtube_id(parsed) -> str | None:
    host = (parsed.hostname or "").lower()
    path = parsed.path or ""
    video_id: str | None = None
    if host.endswith("youtu.be"):
        video_id = path.strip("/").split("/")[0] or None
    elif path == "/watch":
        qs = parse_qs(parsed.query)
        video_id = (qs.get("v") or [None])[0]
    elif path.startswith(("/shorts/", "/embed/", "/live/", "/v/")):
        parts = [p for p in path.split("/") if p]
        if len(parts) >= 2:
            video_id = parts[1]
    if video_id and re.match(r"^[A-Za-z0-9_-]{6,20}$", video_id):
        return video_id
    return None


def validate_media_url(raw_url: str) -> dict[str, Any]:
    """Validate any public HTTP/HTTPS media URL (YouTube, Instagram, Facebook, TikTok, etc.)."""
    url = (raw_url or "").strip()
    if not url:
        raise ValueError("Please paste a video or audio URL.")
    if not re.match(r"^https?://", url, re.IGNORECASE):
        url = "https://" + url

    parsed = urlparse(url)
    if parsed.scheme.lower() not in {"http", "https"}:
        raise ValueError("Only HTTP/HTTPS links are supported.")

    host = (parsed.hostname or "").lower().strip()
    if not host or "." not in host:
        raise ValueError("Please enter a valid website URL.")

    # SSRF guard: block local, loopback, and private network addresses
    if host in BLOCKED_HOSTNAMES or host.endswith(".local") or host.endswith(".internal"):
        raise ValueError("Local or private network URLs are not allowed.")
    try:
        ip = ipaddress.ip_address(host)
        if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_reserved or ip.is_multicast:
            raise ValueError("Local or private IP addresses are not allowed.")
    except ValueError as exc:
        if "not allowed" in str(exc):
            raise

    is_youtube = host in YOUTUBE_HOSTS
    yt_id = _extract_youtube_id(parsed) if is_youtube else None
    canonical = f"https://www.youtube.com/watch?v={yt_id}" if yt_id else url
    platform = _detect_platform(host)

    return {
        "url": canonical,
        "original_url": url,
        "host": host,
        "platform": platform,
        "is_youtube": is_youtube,
        "youtube_id": yt_id,
    }


def _apply_cookie_opts(opts: dict[str, Any], cookies_browser: str | None) -> str | None:
    choice = (cookies_browser or "").strip().lower()
    if choice in SUPPORTED_BROWSERS:
        opts["cookiesfrombrowser"] = (choice,)
        return choice
    # Silently use internal server cookies.txt if present; never block requests if missing
    internal = get_internal_cookies_path()
    if internal and choice != "disable":
        opts["cookiefile"] = str(internal)
        return "cookies.txt"
    return None


def _detect_js_runtimes() -> dict[str, dict[str, str]]:
    """Enable Deno (preferred by yt-dlp 2026+) / Node.js / Bun for YouTube signature solving."""
    runtimes: dict[str, dict[str, str]] = {}
    if shutil.which("deno"):
        runtimes["deno"] = {}
    if shutil.which("node"):
        runtimes["node"] = {}
    if shutil.which("bun"):
        runtimes["bun"] = {}
    return runtimes


def _get_proxy_url() -> str | None:
    """Optional residential proxy URL (YT_PROXY env var) for cloud hosts like Render."""
    val = os.environ.get("YT_PROXY", "").strip()
    return val or None


def _build_extraction_attempts(
    base_opts: dict[str, Any],
    is_youtube: bool,
    cookies_browser: str | None,
) -> list[tuple[str, dict[str, Any]]]:
    """Generate ordered yt-dlp option sets.

    For YouTube, try clean default + Node JS runtime FIRST (avoids rotated/poisoned cookies
    breaking public videos and unlocks all 1080p/4K streams). If that fails with bot/age-gate
    errors, automatically retry WITH internal cookies.txt, then alternate player clients.
    """
    primary = dict(base_opts)
    proxy_url = _get_proxy_url()
    if proxy_url:
        primary.setdefault("proxy", proxy_url)
    if is_youtube:
        js_rt = _detect_js_runtimes()
        if js_rt:
            primary.setdefault("js_runtimes", js_rt)
    else:
        primary.setdefault("http_headers", dict(DEFAULT_HEADERS))

    # Build a clean no-cookie copy + a cookie-enabled copy (when internal cookies or browser specified)
    no_cookie_opts = dict(primary)
    cookie_opts = dict(primary)
    applied = _apply_cookie_opts(cookie_opts, cookies_browser)
    explicit_browser = (cookies_browser or "").strip().lower() in SUPPORTED_BROWSERS

    attempts: list[tuple[str, dict[str, Any]]] = []

    if is_youtube:
        if explicit_browser and applied:
            attempts.append(("youtube-browser-cookies", cookie_opts))
            attempts.append(("youtube-default-no-cookies", no_cookie_opts))
        else:
            # Clean default + Node JS runtime FIRST (all resolutions, zero cookie-rotation poisoning)
            attempts.append(("youtube-default-no-cookies", no_cookie_opts))
            if applied:
                attempts.append(("youtube-internal-cookies", cookie_opts))

        alt_base = dict(cookie_opts if applied else no_cookie_opts)
        alt_base["extractor_args"] = {"youtube": {"player_client": ["mweb", "android_vr", "web_safari"]}}
        attempts.append(("youtube-alt-clients", alt_base))

        alt_clean = dict(no_cookie_opts)
        alt_clean["extractor_args"] = {"youtube": {"player_client": ["mweb", "android_vr"]}}
        if applied:
            attempts.append(("youtube-alt-no-cookies", alt_clean))
    else:
        if applied:
            attempts.append(("default-cookies", cookie_opts))
            attempts.append(("default-no-cookies", no_cookie_opts))
        else:
            attempts.append(("default", no_cookie_opts))

    return attempts


def _should_retry(exc: Exception) -> bool:
    low = str(exc).lower()
    # Don't retry permanent errors or user cancellation
    if any(p in low for p in ("cancelled by user", "private video", "has been removed", "copyright")):
        return False
    return any(
        k in low
        for k in (
            "page needs to be reloaded",
            "sign in to confirm",
            "not a bot",
            "player response",
            "cookies are no longer valid",
            "403",
            "forbidden",
            "requested format is not available",
            "failed to extract",
            "nsig extraction failed",
            "signature solving failed",
            "unable to extract",
        )
    )


def format_duration(seconds: float | int | None) -> str:
    if seconds is None:
        return "00:00"
    total = max(0, int(round(float(seconds))))
    h, rem = divmod(total, 3600)
    m, s = divmod(rem, 60)
    if h > 0:
        return f"{h:02d}:{m:02d}:{s:02d}"
    return f"{m:02d}:{s:02d}"


def format_timestamp_ffmpeg(seconds: float) -> str:
    seconds = max(0.0, float(seconds))
    h = int(seconds // 3600)
    m = int((seconds % 3600) // 60)
    s = seconds - (h * 3600 + m * 60)
    return f"{h:02d}:{m:02d}:{s:06.3f}"


def parse_timestamp(value: Any) -> float:
    if value is None or value == "":
        raise ValueError("Timestamp is empty.")
    if isinstance(value, (int, float)):
        val = float(value)
        if val < 0:
            raise ValueError("Timestamp cannot be negative.")
        return val

    text = str(value).strip()
    if re.match(r"^\d+(\.\d+)?$", text):
        return float(text)

    parts = text.split(":")
    if len(parts) not in (2, 3):
        raise ValueError(f"Invalid timestamp format: '{text}'. Use MM:SS or HH:MM:SS.")

    try:
        nums = [float(p) for p in parts]
    except ValueError as exc:
        raise ValueError(f"Invalid timestamp format: '{text}'.") from exc

    if any(n < 0 for n in nums):
        raise ValueError("Timestamp cannot be negative.")

    if len(nums) == 2:
        m, s = nums
        return m * 60.0 + s
    h, m, s = nums
    return h * 3600.0 + m * 60.0 + s


def format_bytes(num: float | int | None) -> str | None:
    if not num or num <= 0:
        return None
    units = ["B", "KB", "MB", "GB", "TB"]
    val = float(num)
    for unit in units:
        if val < 1024 or unit == units[-1]:
            return f"{val:.1f} {unit}" if unit != "B" else f"{int(val)} B"
        val /= 1024.0
    return None


def friendly_vcodec(vcodec: str | None) -> str:
    if not vcodec or vcodec == "none":
        return "None"
    vc = vcodec.lower()
    if vc.startswith(("avc1", "h264")):
        return "H.264"
    if vc.startswith("vp09") or vc.startswith("vp9"):
        return "VP9"
    if vc.startswith("av01") or vc.startswith("av1"):
        return "AV1"
    if vc.startswith(("hev1", "hvc1", "hevc")):
        return "HEVC"
    return vcodec.split(".")[0].upper()


def friendly_acodec(acodec: str | None) -> str:
    if not acodec or acodec == "none":
        return "None"
    ac = acodec.lower()
    if ac.startswith("mp4a"):
        return "AAC"
    if ac.startswith("opus"):
        return "Opus"
    if ac.startswith("vorbis"):
        return "Vorbis"
    if ac.startswith("flac"):
        return "FLAC"
    if ac.startswith("mp3"):
        return "MP3"
    return acodec.split(".")[0].upper()


def sanitize_filename(name: str, max_len: int = 120) -> str:
    cleaned = re.sub(r'[<>:"/\\|?*\x00-\x1f]+', " ", name or "video")
    cleaned = re.sub(r"\s+", " ", cleaned).strip(" .")
    if not cleaned:
        cleaned = "video"
    if len(cleaned) > max_len:
        cleaned = cleaned[:max_len].rstrip(" .")
    return cleaned


def _estimate_size(fmt: dict[str, Any], duration: float | None) -> int | None:
    size = fmt.get("filesize") or fmt.get("filesize_approx")
    if size and size > 0:
        return int(size)
    tbr = fmt.get("tbr")
    if tbr and duration and duration > 0:
        return int((float(tbr) * 1000.0 / 8.0) * float(duration))
    return None


def _friendly_error(exc: Exception) -> str:
    msg = str(exc)
    low = msg.lower()
    if "the page needs to be reloaded" in low:
        return "YouTube blocked this player request. Please try again or update yt-dlp from the top-right status menu."
    if "login required" in low or "empty media response" in low or ("instagram" in low and "rate-limit" in low):
        return "This site requires an authenticated session or temporarily rate-limited this request."
    if "facebook" in low and ("login" in low or "cannot parse data" in low):
        return "Facebook requires login access for this private/restricted video."
    if "private video" in low:
        return "This video is private and cannot be downloaded."
    if "sign in to confirm your age" in low or "age-restricted" in low or "sign in to confirm" in low:
        return "This video is age-restricted or temporarily blocked by YouTube bot verification."
    if "video unavailable" in low or "has been removed" in low:
        return "This video is unavailable or has been removed."
    if "not available in your country" in low or "geo" in low:
        return "This media is geo-restricted in your region."
    if "unsupported url" in low:
        return "This page doesn't appear to contain a supported video or audio stream."
    if "403" in low or "forbidden" in low:
        return "The site rejected the stream (HTTP 403). Please try again or update yt-dlp."
    if "cancelled by user" in low:
        return "Download cancelled."
    cleaned = re.sub(r"\x1b\[[0-9;]*m", "", msg)
    cleaned = re.sub(r"^ERROR:\s*(\[[^\]]+\]\s*)?([^:]+:\s*)?", "", cleaned).strip()
    return cleaned or "Failed to process this link."


def fetch_video_info(raw_url: str, cookies_browser: str | None = None) -> dict[str, Any]:
    resolve_ffmpeg()
    target = validate_media_url(raw_url)
    base_opts: dict[str, Any] = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "skip_download": True,
        "socket_timeout": 25,
    }

    attempts = _build_extraction_attempts(base_opts, target["is_youtube"], cookies_browser)
    info = None
    last_exc: Exception | None = None

    for idx, (_, opts) in enumerate(attempts):
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(target["url"], download=False)
            if info:
                break
        except Exception as exc:
            last_exc = exc
            if idx < len(attempts) - 1 and _should_retry(exc):
                continue
            raise RuntimeError(_friendly_error(exc)) from exc

    if not info:
        raise RuntimeError(_friendly_error(last_exc) if last_exc else "No media metadata returned.")

    # Handle multi-item posts (e.g. Instagram carousel) gracefully by taking the first valid item
    if info.get("_type") == "playlist" and info.get("entries"):
        entries = [e for e in info["entries"] if e]
        if entries:
            info = entries[0]

    duration = info.get("duration")
    formats = info.get("formats") or []

    # Some generic sites only return a direct `url` without a `formats` list
    if not formats and info.get("url"):
        formats = [{
            "format_id": str(info.get("format_id") or "direct"),
            "ext": info.get("ext") or "mp4",
            "url": info["url"],
            "vcodec": info.get("vcodec") or "h264",
            "acodec": info.get("acodec") or "aac",
            "height": info.get("height"),
            "width": info.get("width"),
            "fps": info.get("fps"),
            "tbr": info.get("tbr"),
            "filesize": info.get("filesize"),
        }]

    # Best audio stream (for merge size estimation)
    audio_formats = [
        f for f in formats
        if f.get("acodec") not in (None, "none")
        and f.get("vcodec") in (None, "none")
        and (f.get("ext") not in {"mhtml"})
    ]
    audio_formats_sorted = sorted(
        audio_formats,
        key=lambda f: (
            1 if (f.get("ext") == "m4a") else 0,
            f.get("abr") or f.get("tbr") or 0,
        ),
        reverse=True,
    )
    best_audio = audio_formats_sorted[0] if audio_formats_sorted else None
    best_audio_size = _estimate_size(best_audio, duration) if best_audio else 0

    res_map: dict[int, list[dict[str, Any]]] = {}
    raw_formats: list[dict[str, Any]] = []

    for f in formats:
        ext = (f.get("ext") or "").lower()
        if ext == "mhtml":
            continue
        vcodec = f.get("vcodec")
        acodec = f.get("acodec")
        has_video = vcodec not in (None, "none")
        has_audio = acodec not in (None, "none")
        # Generic sites often omit vcodec/acodec on direct mp4 URLs
        if vcodec is None and acodec is None and ext in {"mp4", "webm", "mkv", "mov", "flv"}:
            has_video = True
            has_audio = True
        if not has_video and not has_audio:
            continue

        height = f.get("height")
        width = f.get("width")
        fps = f.get("fps")
        size = _estimate_size(f, duration)
        kind = "video+audio" if (has_video and has_audio) else ("video-only" if has_video else "audio-only")

        raw_formats.append({
            "format_id": str(f.get("format_id", "")),
            "ext": ext or "mp4",
            "kind": kind,
            "resolution": f"{width}x{height}" if (width and height) else (f"{height}p" if height else ("Audio" if kind == "audio-only" else "Video")),
            "height": int(height) if height else None,
            "width": int(width) if width else None,
            "fps": round(float(fps)) if fps else None,
            "vcodec": friendly_vcodec(vcodec) if vcodec else ("Auto" if has_video else "None"),
            "acodec": friendly_acodec(acodec) if acodec else ("Auto" if has_audio else "None"),
            "tbr": round(float(f["tbr"]), 1) if f.get("tbr") else None,
            "abr": round(float(f["abr"]), 1) if f.get("abr") else None,
            "filesize": size,
            "filesize_str": format_bytes(size),
            "dynamic_range": f.get("dynamic_range") or "SDR",
            "note": f.get("format_note") or "",
        })

        if has_video and height:
            res_map.setdefault(int(height), []).append(f)

    resolutions: list[dict[str, Any]] = []
    for h in sorted(res_map.keys(), reverse=True):
        group = res_map[h]
        fps_values = sorted({round(float(x["fps"])) for x in group if x.get("fps")}, reverse=True)
        codecs = []
        seen_c = set()
        for x in group:
            c = friendly_vcodec(x.get("vcodec"))
            if c != "None" and c not in seen_c:
                seen_c.add(c)
                codecs.append(c)

        has_hdr = any((x.get("dynamic_range") or "").upper() not in ("", "SDR") for x in group)
        has_muxed = any(x.get("acodec") not in (None, "none") for x in group)
        has_h264 = any(friendly_vcodec(x.get("vcodec")) == "H.264" for x in group)

        best_vid = max(
            group,
            key=lambda x: (
                1 if x.get("ext") == "mp4" else 0,
                x.get("tbr") or 0,
            ),
        )
        vid_size = _estimate_size(best_vid, duration)
        vid_is_muxed = best_vid.get("acodec") not in (None, "none")
        total_est = (vid_size + (0 if vid_is_muxed else (best_audio_size or 0))) if vid_size else None

        tag = RESOLUTION_LABELS.get(h)
        if not tag:
            tag = "Ultra HD" if h >= 2000 else ("HD" if h >= 700 else "Standard")

        resolutions.append({
            "height": h,
            "label": f"{h}p",
            "tag": tag,
            "fps_options": fps_values,
            "best_fps": fps_values[0] if fps_values else None,
            "codecs": codecs,
            "has_h264": has_h264,
            "has_hdr": has_hdr,
            "has_muxed": has_muxed,
            "requires_merge": not has_muxed,
            "estimated_size": total_est,
            "estimated_size_str": format_bytes(total_est),
        })

    raw_formats.sort(
        key=lambda r: (
            0 if r["kind"] == "video+audio" else (1 if r["kind"] == "video-only" else 2),
            -(r["height"] or 0),
            -(r["fps"] or 0),
            -(r["tbr"] or 0),
        )
    )

    subs_list: list[dict[str, str]] = []
    manual_subs = info.get("subtitles") or {}
    for code in sorted(manual_subs.keys()):
        if code == "live_chat":
            continue
        entries = manual_subs[code]
        name = entries[0].get("name") if (entries and isinstance(entries, list) and isinstance(entries[0], dict)) else code
        subs_list.append({"code": code, "name": name or code, "auto": False})
    auto_subs = info.get("automatic_captions") or {}
    for code in ["en", "en-orig", "es", "fr", "de", "hi", "ja", "ko", "pt", "zh-Hans"]:
        if code in auto_subs and code not in manual_subs:
            entries = auto_subs[code]
            name = entries[0].get("name") if (entries and isinstance(entries, list) and isinstance(entries[0], dict)) else code
            subs_list.append({"code": code, "name": f"{name or code} (auto)", "auto": True})

    chapters = []
    for ch in info.get("chapters") or []:
        st = ch.get("start_time")
        et = ch.get("end_time")
        if st is not None and et is not None and et > st:
            chapters.append({
                "title": ch.get("title") or "Chapter",
                "start": round(float(st), 2),
                "end": round(float(et), 2),
                "start_str": format_duration(st),
                "end_str": format_duration(et),
            })

    audio_estimates = {}
    if duration and duration > 0:
        for br in (320, 256, 192, 128):
            audio_estimates[str(br)] = format_bytes((br * 1000 / 8) * duration)
        audio_estimates["vbr"] = format_bytes((220 * 1000 / 8) * duration)

    thumb = info.get("thumbnail")
    if not thumb and info.get("thumbnails"):
        thumb = info["thumbnails"][-1].get("url")

    upload_raw = info.get("upload_date") or ""
    upload_date = (
        f"{upload_raw[:4]}-{upload_raw[4:6]}-{upload_raw[6:8]}"
        if len(upload_raw) == 8
        else upload_raw
    )

    is_audio_only_site = (
        not resolutions
        and any(r["kind"] == "audio-only" for r in raw_formats)
    )

    return {
        "id": info.get("id") or target["youtube_id"] or uuid.uuid4().hex[:8],
        "youtube_id": target["youtube_id"],
        "is_youtube": target["is_youtube"],
        "platform": target["platform"],
        "extractor": info.get("extractor_key") or target["platform"],
        "url": info.get("webpage_url") or target["url"],
        "title": info.get("title") or f"{target['platform']} Media",
        "channel": info.get("channel") or info.get("uploader") or info.get("uploader_id") or info.get("creator") or target["platform"],
        "channel_url": info.get("channel_url") or info.get("uploader_url"),
        "duration": float(duration) if duration is not None else 0.0,
        "duration_str": format_duration(duration) if duration is not None else "Unknown",
        "view_count": info.get("view_count"),
        "like_count": info.get("like_count"),
        "upload_date": upload_date,
        "thumbnail": thumb,
        "is_live": bool(info.get("is_live")),
        "is_audio_only": is_audio_only_site,
        "description": (info.get("description") or "")[:400],
        "resolutions": resolutions,
        "best_audio": {
            "codec": friendly_acodec(best_audio.get("acodec")) if best_audio else None,
            "abr": round(float(best_audio["abr"]), 1) if (best_audio and best_audio.get("abr")) else None,
            "size_str": format_bytes(best_audio_size),
        },
        "audio_estimates": audio_estimates,
        "raw_formats": raw_formats,
        "subtitles": subs_list[:40],
        "chapters": chapters[:40],
    }


def _parse_ffmpeg_size_bytes(val: str, unit: str) -> int:
    num = float(val)
    u = unit.lower()
    if u in ("kb", "kib"):
        return int(num * 1024)
    if u in ("mb", "mib"):
        return int(num * 1024 * 1024)
    if u in ("gb", "gib"):
        return int(num * 1024 * 1024 * 1024)
    return int(num)


class _FFmpegProgressLogger:
    """Captures yt-dlp/ffmpeg progress lines during ranged downloads so % and ETA update live."""

    def __init__(
        self,
        manager: "JobManager",
        job: "DownloadJob",
        target_duration: float,
        stage_label: str,
        base_pct: float = 6.0,
        span_pct: float = 82.0,
    ) -> None:
        self.manager = manager
        self.job = job
        self.target_duration = max(1.0, float(target_duration or 1.0))
        self.stage_label = stage_label
        self.base_pct = base_pct
        self.span_pct = span_pct
        self._last_update = 0.0

    def debug(self, msg: str) -> None:
        self._parse(msg)

    def info(self, msg: str) -> None:
        self._parse(msg)

    def warning(self, msg: str) -> None:
        self._parse(msg)

    def error(self, msg: str) -> None:
        pass

    def _parse(self, msg: str) -> None:
        if not msg or "time=" not in msg:
            return
        now = time.time()
        if now - self._last_update < 0.35:
            return
        t_match = FFMPEG_TIME_RE.search(msg)
        if not t_match:
            return
        h, m, s = int(t_match.group(1)), int(t_match.group(2)), float(t_match.group(3))
        cur_sec = h * 3600 + m * 60 + s
        ratio = max(0.0, min(0.99, cur_sec / self.target_duration))
        pct = self.base_pct + ratio * self.span_pct

        sp_match = FFMPEG_SPEED_RE.search(msg)
        speed_x = float(sp_match.group(1)) if sp_match else None
        sz_match = FFMPEG_SIZE_RE.search(msg)
        dl_bytes = _parse_ffmpeg_size_bytes(sz_match.group(1), sz_match.group(2)) if sz_match else None

        elapsed = max(0.1, now - self.job.created_at)
        eta_sec = None
        if speed_x and speed_x > 0.02:
            eta_sec = max(0.0, (self.target_duration - cur_sec) / speed_x)
        elif ratio > 0.03:
            eta_sec = max(0.0, (elapsed / ratio) * (1.0 - ratio))

        speed_str = None
        if dl_bytes and elapsed > 0.5:
            bps = dl_bytes / elapsed
            self.manager.record_speed(bps)
            speed_str = f"{format_bytes(bps)}/s"
            if speed_x:
                speed_str += f" ({speed_x:.1f}x)"
        elif speed_x:
            speed_str = f"{speed_x:.1f}x realtime"

        est_total = None
        if dl_bytes and ratio > 0.05:
            est_total = int(dl_bytes / ratio)
        elif self.job.estimated_size_bytes:
            est_total = self.job.estimated_size_bytes

        self._last_update = now
        self.manager._update(
            self.job,
            status="downloading",
            stage=self.stage_label,
            progress=round(pct, 1),
            downloaded_str=format_bytes(dl_bytes) if dl_bytes else None,
            total_str=format_bytes(est_total) if est_total else None,
            speed_str=speed_str,
            eta_str=format_duration(eta_sec) if eta_sec is not None else None,
            elapsed_str=format_duration(elapsed),
            media_progress_str=f"{format_duration(cur_sec)} / {format_duration(self.target_duration)}",
        )


def _format_eta(seconds: float | None) -> str | None:
    if seconds is None or seconds < 0:
        return None
    return format_duration(seconds)


@dataclass
class DownloadJob:
    id: str
    url: str
    platform: str
    title: str
    thumbnail: str | None
    mode: str
    trim: bool
    start_time: float | None
    end_time: float | None
    range_label: str
    format_label: str
    container: str
    status: str = "queued"
    stage: str = "Queued..."
    progress: float = 0.0
    speed_bps: float | None = None
    speed_str: str | None = None
    eta_str: str | None = None
    elapsed_str: str | None = None
    media_progress_str: str | None = None
    downloaded_str: str | None = None
    total_str: str | None = None
    estimated_size_bytes: int | None = None
    estimated_size_str: str | None = None
    filename: str | None = None
    filesize: int | None = None
    filesize_str: str | None = None
    error: str | None = None
    created_at: float = field(default_factory=time.time)
    completed_at: float | None = None
    _cancel_event: threading.Event = field(default_factory=threading.Event, repr=False)
    _proc: subprocess.Popen | None = field(default=None, repr=False)

    def to_dict(self) -> dict[str, Any]:
        elapsed = self.elapsed_str
        if self.status in ("queued", "downloading", "processing"):
            elapsed = format_duration(max(0.0, time.time() - self.created_at))
        return {
            "id": self.id,
            "url": self.url,
            "platform": self.platform,
            "title": self.title,
            "thumbnail": self.thumbnail,
            "mode": self.mode,
            "trim": self.trim,
            "start_time": self.start_time,
            "end_time": self.end_time,
            "range_label": self.range_label,
            "format_label": self.format_label,
            "container": self.container,
            "status": self.status,
            "stage": self.stage,
            "progress": self.progress,
            "speed_bps": self.speed_bps,
            "speed_str": self.speed_str,
            "eta_str": self.eta_str,
            "elapsed_str": elapsed,
            "media_progress_str": self.media_progress_str,
            "downloaded_str": self.downloaded_str,
            "total_str": self.total_str,
            "estimated_size_bytes": self.estimated_size_bytes,
            "estimated_size_str": self.estimated_size_str,
            "filename": self.filename,
            "filesize": self.filesize,
            "filesize_str": self.filesize_str,
            "error": self.error,
            "created_at": self.created_at,
            "completed_at": self.completed_at,
        }


class DownloadCancelled(Exception):
    pass


class JobManager:
    def __init__(self) -> None:
        ensure_dirs()
        resolve_ffmpeg()
        self._lock = threading.Lock()
        self._stats_lock = threading.Lock()
        self._jobs: dict[str, DownloadJob] = {}
        self._history: list[dict[str, Any]] = self._load_history()
        self._last_speed_bps: float | None = self._load_speed()
        self._ensure_stats_file()

    def _ensure_stats_file(self) -> None:
        with self._stats_lock:
            if not STATS_FILE.exists():
                self._write_stats_unlocked({
                    "total_downloads": 0,
                    "completed_downloads": 0,
                    "events": [],
                })

    def _load_stats_unlocked(self) -> dict[str, Any]:
        if not STATS_FILE.exists():
            return {"total_downloads": 0, "completed_downloads": 0, "events": []}
        try:
            data = json.loads(STATS_FILE.read_text(encoding="utf-8"))
            if not isinstance(data, dict):
                return {"total_downloads": 0, "completed_downloads": 0, "events": []}
            data.setdefault("total_downloads", 0)
            data.setdefault("completed_downloads", 0)
            if not isinstance(data.get("events"), list):
                data["events"] = []
            return data
        except Exception:
            return {"total_downloads": 0, "completed_downloads": 0, "events": []}

    def _write_stats_unlocked(self, data: dict[str, Any]) -> None:
        STATS_FILE.parent.mkdir(parents=True, exist_ok=True)
        tmp = STATS_FILE.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(data, indent=2), encoding="utf-8")
        os.replace(tmp, STATS_FILE)

    def _record_download_event(
        self,
        job_id: str,
        user: str,
        source: str,
        platform: str,
        url: str,
        title: str,
        format_label: str,
        range_label: str,
        status: str = "started",
    ) -> int:
        from datetime import datetime
        now_ts = time.time()
        iso_ts = datetime.now().astimezone().isoformat(timespec="seconds")
        with self._stats_lock:
            data = self._load_stats_unlocked()
            data["total_downloads"] = int(data.get("total_downloads", 0)) + 1
            data["events"].append({
                "id": job_id,
                "user": str(user or "anonymous"),
                "source": source,
                "timestamp": iso_ts,
                "unix_time": round(now_ts, 3),
                "platform": platform,
                "url": url,
                "title": title,
                "format": format_label,
                "range": range_label,
                "status": status,
            })
            # Keep file compact if it grows very large (latest 5,000 events)
            if len(data["events"]) > 5000:
                data["events"] = data["events"][-5000:]
            self._write_stats_unlocked(data)
            return int(data["total_downloads"])

    def _mark_download_event_status(self, job_id: str, status: str) -> None:
        with self._stats_lock:
            data = self._load_stats_unlocked()
            if status == "done":
                data["completed_downloads"] = int(data.get("completed_downloads", 0)) + 1
            for evt in reversed(data["events"]):
                if evt.get("id") == job_id:
                    evt["status"] = status
                    break
            self._write_stats_unlocked(data)

    def get_stats(self, limit: int = 50) -> dict[str, Any]:
        with self._stats_lock:
            data = self._load_stats_unlocked()
            events = data.get("events", [])
            return {
                "total_downloads": int(data.get("total_downloads", 0)),
                "completed_downloads": int(data.get("completed_downloads", 0)),
                "stats_file": str(STATS_FILE),
                "recent_events": list(reversed(events[-max(1, limit):])),
            }

    def _load_speed(self) -> float | None:
        if not SPEED_FILE.exists():
            return None
        try:
            data = json.loads(SPEED_FILE.read_text(encoding="utf-8"))
            val = float(data.get("speed_bps") or 0)
            return val if val > 10_000 else None
        except Exception:
            return None

    def record_speed(self, bps: float | None) -> None:
        if not bps or bps < 10_000:
            return
        with self._lock:
            if self._last_speed_bps is None:
                self._last_speed_bps = float(bps)
            else:
                # Smooth EWMA so brief spikes don't distort ETA
                self._last_speed_bps = 0.7 * self._last_speed_bps + 0.3 * float(bps)
            try:
                SPEED_FILE.write_text(json.dumps({"speed_bps": round(self._last_speed_bps, 1)}), encoding="utf-8")
            except Exception:
                pass

    def get_measured_speed_bps(self) -> float | None:
        with self._lock:
            return self._last_speed_bps

    def _load_history(self) -> list[dict[str, Any]]:
        if not HISTORY_FILE.exists():
            return []
        try:
            items = json.loads(HISTORY_FILE.read_text(encoding="utf-8"))
            if not isinstance(items, list):
                return []
            return [i for i in items if i.get("filename") and (DOWNLOADS_DIR / i["filename"]).is_file()][:50]
        except Exception:
            return []

    def _save_history(self) -> None:
        try:
            HISTORY_FILE.write_text(json.dumps(self._history[:50], indent=2), encoding="utf-8")
        except Exception:
            pass

    def get_job(self, job_id: str) -> dict[str, Any] | None:
        with self._lock:
            job = self._jobs.get(job_id)
            return job.to_dict() if job else None

    def list_jobs(self) -> list[dict[str, Any]]:
        with self._lock:
            active = sorted(self._jobs.values(), key=lambda j: j.created_at, reverse=True)
            return [j.to_dict() for j in active[:20]]

    def list_history(self) -> list[dict[str, Any]]:
        with self._lock:
            valid = []
            changed = False
            for item in self._history:
                fname = item.get("filename")
                if fname and (DOWNLOADS_DIR / fname).is_file():
                    valid.append(item)
                else:
                    changed = True
            if changed:
                self._history = valid
                self._save_history()
            return list(self._history)

    def delete_history_file(self, filename: str) -> bool:
        safe_path = resolve_download_path(filename)
        if not safe_path:
            return False
        with self._lock:
            if safe_path.exists():
                safe_path.unlink(missing_ok=True)
            self._history = [h for h in self._history if h.get("filename") != safe_path.name]
            self._save_history()
        return True

    def cancel_job(self, job_id: str) -> bool:
        with self._lock:
            job = self._jobs.get(job_id)
            if not job or job.status in {"done", "error", "cancelled"}:
                return False
            job._cancel_event.set()
            proc = job._proc
            if proc and proc.poll() is None:
                try:
                    proc.terminate()
                except Exception:
                    pass
            job.status = "cancelled"
            job.stage = "Cancelled"
            return True

    def start_job(self, payload: dict[str, Any]) -> dict[str, Any]:
        target = validate_media_url(payload.get("url", ""))
        mode = (payload.get("mode") or "video").lower()
        if mode not in {"video", "audio"}:
            raise ValueError("Invalid mode. Choose 'video' or 'audio'.")

        trim = bool(payload.get("trim", False))
        start_time: float | None = None
        end_time: float | None = None
        duration_hint = payload.get("duration")
        if trim:
            start_time = parse_timestamp(payload.get("start_time"))
            end_time = parse_timestamp(payload.get("end_time"))
            if end_time <= start_time:
                raise ValueError("End time must be greater than start time.")
            if duration_hint and float(duration_hint) > 0:
                max_dur = float(duration_hint)
                if start_time >= max_dur:
                    raise ValueError(f"Start time exceeds media length ({format_duration(max_dur)}).")
                if end_time > max_dur + 1:
                    end_time = max_dur

        ff = resolve_ffmpeg()
        if mode == "audio":
            audio_format = (payload.get("audio_format") or "mp3").lower()
            if audio_format not in AUDIO_FORMATS:
                raise ValueError(f"Unsupported audio format: {audio_format}")
            audio_bitrate = str(payload.get("audio_bitrate") or "320").lower()
            if audio_bitrate not in MP3_BITRATES:
                audio_bitrate = "320"
            if not ff["available"] and audio_format != "m4a":
                raise ValueError(f"FFmpeg is required to convert audio to {audio_format.upper()}.")
            container = audio_format
            br_label = "Best VBR" if audio_bitrate == "vbr" else f"{audio_bitrate} kbps"
            format_label = f"{audio_format.upper()}" + (f" · {br_label}" if audio_format == "mp3" else "")
        else:
            container = (payload.get("container") or "mp4").lower()
            if container not in VIDEO_CONTAINERS:
                container = "mp4"
            raw_fid = (payload.get("raw_format_id") or "").strip() or None
            height = payload.get("height")
            prefer_fps = payload.get("prefer_fps")
            if raw_fid:
                format_label = f"Format {raw_fid} · {container.upper()}"
            elif height:
                fps_txt = f"{int(prefer_fps)}fps" if prefer_fps else ""
                format_label = f"{int(height)}p{fps_txt} · {container.upper()}"
            else:
                format_label = f"Best · {container.upper()}"

        range_label = (
            f"{format_duration(start_time)} → {format_duration(end_time)}"
            if (trim and start_time is not None and end_time is not None)
            else "Full"
        )

        est_size_raw = payload.get("estimated_size")
        est_size_bytes = int(est_size_raw) if (est_size_raw and float(est_size_raw) > 0) else None
        init_speed = self.get_measured_speed_bps()
        init_eta = (
            format_duration(est_size_bytes / init_speed)
            if (est_size_bytes and init_speed and init_speed > 10_000)
            else None
        )

        job_id = uuid.uuid4().hex[:12]
        job = DownloadJob(
            id=job_id,
            url=target["url"],
            platform=target["platform"],
            title=(payload.get("title") or f"{target['platform']} Media").strip(),
            thumbnail=payload.get("thumbnail"),
            mode=mode,
            trim=trim,
            start_time=start_time,
            end_time=end_time,
            range_label=range_label,
            format_label=format_label,
            container=container,
            estimated_size_bytes=est_size_bytes,
            estimated_size_str=format_bytes(est_size_bytes),
            total_str=format_bytes(est_size_bytes),
            eta_str=init_eta,
        )

        with self._lock:
            self._jobs[job_id] = job

        # Record user timestamp & increment total download counter immediately when tried
        user_label = str(payload.get("user") or "web_user")
        source_label = str(payload.get("source") or "web")
        self._record_download_event(
            job_id=job_id,
            user=user_label,
            source=source_label,
            platform=target["platform"],
            url=target["url"],
            title=job.title,
            format_label=format_label,
            range_label=range_label,
            status="started",
        )

        thread = threading.Thread(
            target=self._run_job,
            args=(job, dict(payload), target, ff),
            daemon=True,
        )
        thread.start()
        return job.to_dict()

    def _update(self, job: DownloadJob, **kwargs: Any) -> None:
        with self._lock:
            for k, v in kwargs.items():
                setattr(job, k, v)

    def _check_cancelled(self, job: DownloadJob) -> None:
        if job._cancel_event.is_set():
            raise DownloadCancelled("Cancelled by user")

    def _make_progress_hook(
        self,
        job: DownloadJob,
        stage_label: str,
        base_pct: float = 0.0,
        span_pct: float = 85.0,
    ) -> Callable[[dict[str, Any]], None]:
        def hook(d: dict[str, Any]) -> None:
            self._check_cancelled(job)
            status = d.get("status")
            if status == "downloading":
                total = d.get("total_bytes") or d.get("total_bytes_estimate") or job.estimated_size_bytes or 0
                downloaded = d.get("downloaded_bytes") or 0
                speed = d.get("speed")
                eta = d.get("eta")

                if speed and speed > 10_000:
                    self.record_speed(float(speed))

                if total > 0:
                    ratio = min(1.0, downloaded / total)
                    pct = base_pct + ratio * span_pct
                else:
                    pct = min(base_pct + span_pct * 0.9, job.progress + 0.5)

                # Compute ETA from speed + remaining bytes whenever yt-dlp doesn't supply one
                if eta is None and total > downloaded:
                    eff_speed = speed or self.get_measured_speed_bps()
                    if eff_speed and eff_speed > 10_000:
                        eta = (total - downloaded) / eff_speed

                eta_str = format_duration(eta) if eta is not None else None
                speed_str = f"{format_bytes(speed)}/s" if speed else None
                self._update(
                    job,
                    status="downloading",
                    stage=stage_label,
                    progress=round(pct, 1),
                    downloaded_str=format_bytes(downloaded),
                    total_str=format_bytes(total) if total else None,
                    speed_bps=round(float(speed), 1) if speed else None,
                    speed_str=speed_str,
                    eta_str=eta_str,
                    elapsed_str=format_duration(max(0.0, time.time() - job.created_at)),
                )
            elif status == "finished":
                self._update(
                    job,
                    status="processing",
                    stage="Stream downloaded — preparing output...",
                    progress=round(base_pct + span_pct, 1),
                    speed_str=None,
                    eta_str=None,
                )
        return hook

    def _download_with_retries(
        self,
        job: DownloadJob,
        base_opts: dict[str, Any],
        is_youtube: bool,
        cookies_browser: str | None,
    ) -> dict[str, Any] | None:
        attempts = _build_extraction_attempts(base_opts, is_youtube, cookies_browser)
        last_exc: Exception | None = None
        for idx, (_, opts) in enumerate(attempts):
            self._check_cancelled(job)
            try:
                with yt_dlp.YoutubeDL(opts) as ydl:
                    return ydl.extract_info(job.url, download=True)
            except DownloadCancelled:
                raise
            except Exception as exc:
                self._check_cancelled(job)
                last_exc = exc
                if idx < len(attempts) - 1 and _should_retry(exc):
                    self._update(job, stage="Retrying with alternate client...", progress=max(job.progress, 6.0))
                    continue
                raise
        if last_exc:
            raise last_exc
        return None

    def _run_subprocess(
        self,
        job: DownloadJob,
        cmd: list[str],
        target_duration: float | None = None,
        stage_label: str | None = None,
        base_pct: float = 76.0,
        span_pct: float = 20.0,
    ) -> tuple[int, str]:
        self._check_cancelled(job)
        proc = subprocess.Popen(
            cmd,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
        )
        with self._lock:
            job._proc = proc
        stderr_lines: list[str] = []
        last_update = 0.0
        try:
            assert proc.stderr is not None
            for line in proc.stderr:
                stderr_lines.append(line)
                if len(stderr_lines) > 80:
                    stderr_lines.pop(0)
                if self._check_cancelled_soft(job):
                    proc.terminate()
                    break
                if target_duration and target_duration > 0 and "time=" in line:
                    now = time.time()
                    if now - last_update >= 0.35:
                        t_match = FFMPEG_TIME_RE.search(line)
                        if t_match:
                            h, m, s = int(t_match.group(1)), int(t_match.group(2)), float(t_match.group(3))
                            cur = h * 3600 + m * 60 + s
                            ratio = max(0.0, min(0.99, cur / target_duration))
                            sp_match = FFMPEG_SPEED_RE.search(line)
                            speed_x = float(sp_match.group(1)) if sp_match else None
                            eta_sec = ((target_duration - cur) / speed_x) if (speed_x and speed_x > 0.02) else None
                            self._update(
                                job,
                                status="processing",
                                stage=stage_label or job.stage,
                                progress=round(base_pct + ratio * span_pct, 1),
                                speed_str=f"{speed_x:.1f}x" if speed_x else job.speed_str,
                                eta_str=format_duration(eta_sec) if eta_sec is not None else None,
                                elapsed_str=format_duration(max(0.0, now - job.created_at)),
                                media_progress_str=f"{format_duration(cur)} / {format_duration(target_duration)}",
                            )
                            last_update = now
            proc.wait()
            self._check_cancelled(job)
            return proc.returncode, "".join(stderr_lines)
        finally:
            with self._lock:
                job._proc = None

    def _check_cancelled_soft(self, job: DownloadJob) -> bool:
        return job._cancel_event.is_set()

    def _run_job(self, job: DownloadJob, payload: dict[str, Any], target: dict[str, Any], ff: dict[str, Any]) -> None:
        job_tmp = TEMP_DIR / job.id
        job_tmp.mkdir(parents=True, exist_ok=True)
        cookies_browser = payload.get("cookies_browser")
        try:
            self._update(job, status="downloading", stage=f"Connecting to {job.platform}...", progress=2.0)
            self._check_cancelled(job)

            if job.mode == "audio":
                out_path = self._process_audio(job, payload, target, cookies_browser, ff, job_tmp)
            else:
                out_path = self._process_video(job, payload, target, cookies_browser, ff, job_tmp)

            self._check_cancelled(job)
            if not out_path or not out_path.exists() or out_path.stat().st_size == 0:
                raise RuntimeError("Output file was not created or is empty.")

            size = out_path.stat().st_size
            completed_at = time.time()
            self._update(
                job,
                status="done",
                stage="Ready to download!",
                progress=100.0,
                speed_str=None,
                eta_str=None,
                filename=out_path.name,
                filesize=size,
                filesize_str=format_bytes(size),
                completed_at=completed_at,
            )

            with self._lock:
                entry = {
                    "id": job.id,
                    "platform": job.platform,
                    "title": job.title,
                    "thumbnail": job.thumbnail,
                    "mode": job.mode,
                    "range_label": job.range_label,
                    "format_label": job.format_label,
                    "container": job.container,
                    "filename": out_path.name,
                    "filesize": size,
                    "filesize_str": format_bytes(size),
                    "completed_at": completed_at,
                }
                self._history = [h for h in self._history if h.get("filename") != out_path.name]
                self._history.insert(0, entry)
                self._history = self._history[:50]
                self._save_history()

            self._mark_download_event_status(job.id, "done")

        except DownloadCancelled:
            self._update(job, status="cancelled", stage="Cancelled", speed_str=None, eta_str=None)
            self._mark_download_event_status(job.id, "cancelled")
        except Exception as exc:
            if job._cancel_event.is_set():
                self._update(job, status="cancelled", stage="Cancelled", speed_str=None, eta_str=None)
                self._mark_download_event_status(job.id, "cancelled")
            else:
                self._update(
                    job,
                    status="error",
                    stage="Failed",
                    error=_friendly_error(exc),
                    speed_str=None,
                    eta_str=None,
                )
                self._mark_download_event_status(job.id, "error")
        finally:
            shutil.rmtree(job_tmp, ignore_errors=True)

    def _unique_output_path(self, base_name: str, ext: str) -> Path:
        clean = sanitize_filename(base_name)
        candidate = DOWNLOADS_DIR / f"{clean}.{ext}"
        counter = 1
        while candidate.exists():
            candidate = DOWNLOADS_DIR / f"{clean} ({counter}).{ext}"
            counter += 1
        return candidate

    def _process_audio(
        self,
        job: DownloadJob,
        payload: dict[str, Any],
        target: dict[str, Any],
        cookies_browser: str | None,
        ff: dict[str, Any],
        job_tmp: Path,
    ) -> Path:
        audio_format = job.container
        bitrate = str(payload.get("audio_bitrate") or "320").lower()
        embed_meta = bool(payload.get("embed_metadata", True))

        src_path: Path | None = None
        info: dict[str, Any] | None = None
        already_trimmed = False

        # Strategy A: Direct ranged download for audio clips (fast on long videos!)
        if job.trim and job.start_time is not None and job.end_time is not None and ff["available"]:
            try:
                self._update(job, status="downloading", stage="Downloading selected audio clip range...", progress=6.0)
                range_tmp = job_tmp / "audio_range"
                range_tmp.mkdir(parents=True, exist_ok=True)
                target_clip_dur = max(1.0, float(job.end_time) - float(job.start_time))
                ydl_opts: dict[str, Any] = {
                    "format": "bestaudio/best",
                    "outtmpl": str(range_tmp / "audio.%(ext)s"),
                    "noplaylist": True,
                    "quiet": False,
                    "no_warnings": True,
                    "logger": _FFmpegProgressLogger(self, job, target_clip_dur, "Downloading audio clip...", 6.0, 64.0),
                    "ffmpeg_location": ff["dir"],
                    "download_ranges": download_range_func(None, [(job.start_time, job.end_time)]),
                    "force_keyframes_at_cuts": True,
                    "progress_hooks": [self._make_progress_hook(job, "Downloading audio clip...", 6.0, 64.0)],
                    "socket_timeout": 30,
                }
                info = self._download_with_retries(job, ydl_opts, target["is_youtube"], cookies_browser)
                files = [
                    p for p in range_tmp.iterdir()
                    if p.is_file() and p.name.startswith("audio.") and not p.name.endswith(".part")
                ]
                if files:
                    cand = max(files, key=lambda p: p.stat().st_size)
                    if cand.stat().st_size > 1024:
                        src_path = cand
                        already_trimmed = True
            except DownloadCancelled:
                raise
            except Exception:
                self._check_cancelled(job)
                self._update(job, status="downloading", stage="Range cut unavailable — downloading audio stream...", progress=8.0)

        # Strategy B: Full audio download (+ local ffmpeg trim if requested)
        if src_path is None:
            outtmpl = str(job_tmp / "audio.%(ext)s")
            ydl_opts = {
                "format": "bestaudio/best",
                "outtmpl": outtmpl,
                "noplaylist": True,
                "quiet": True,
                "no_warnings": True,
                "progress_hooks": [self._make_progress_hook(job, "Downloading audio stream...", 4.0, 66.0)],
                "socket_timeout": 30,
            }
            if ff["available"]:
                ydl_opts["ffmpeg_location"] = ff["dir"]

            info = self._download_with_retries(job, ydl_opts, target["is_youtube"], cookies_browser)
            downloaded = [p for p in job_tmp.iterdir() if p.is_file() and p.name.startswith("audio.")]
            if not downloaded:
                raise RuntimeError("Audio download produced no file.")
            src_path = max(downloaded, key=lambda p: p.stat().st_size)

        if info and info.get("_type") == "playlist" and info.get("entries"):
            entries = [e for e in info["entries"] if e]
            if entries:
                info = entries[0]
        if info and info.get("title"):
            self._update(job, title=info["title"])

        suffix = ""
        if job.trim and job.start_time is not None and job.end_time is not None:
            s_lbl = format_duration(job.start_time).replace(":", "-")
            e_lbl = format_duration(job.end_time).replace(":", "-")
            suffix = f" [{s_lbl} to {e_lbl}]"

        final_path = self._unique_output_path(f"{job.title}{suffix}", audio_format)

        if not ff["available"]:
            shutil.move(str(src_path), str(final_path))
            return final_path

        stage = f"Trimming & converting to {audio_format.upper()}..." if (job.trim and not already_trimmed) else f"Converting to {audio_format.upper()}..."
        self._update(job, status="processing", stage=stage, progress=76.0)

        cmd = [ff["path"], "-y", "-hide_banner", "-loglevel", "info", "-stats"]
        if job.trim and not already_trimmed and job.start_time is not None and job.end_time is not None:
            cmd += ["-ss", format_timestamp_ffmpeg(job.start_time), "-to", format_timestamp_ffmpeg(job.end_time)]
        cmd += ["-i", str(src_path), "-vn"]

        if audio_format == "mp3":
            cmd += ["-acodec", "libmp3lame"]
            cmd += ["-q:a", "0"] if bitrate == "vbr" else ["-b:a", f"{bitrate}k"]
        elif audio_format == "m4a":
            cmd += ["-acodec", "aac", "-b:a", "192k" if bitrate == "vbr" else f"{min(int(bitrate), 256)}k"]
        elif audio_format == "wav":
            cmd += ["-acodec", "pcm_s16le"]
        elif audio_format == "flac":
            cmd += ["-acodec", "flac"]
        elif audio_format == "opus":
            cmd += ["-acodec", "libopus", "-b:a", "160k" if bitrate == "vbr" else f"{min(int(bitrate), 256)}k"]

        cmd.append(str(final_path))
        conv_dur = (
            (float(job.end_time) - float(job.start_time))
            if (job.trim and job.start_time is not None and job.end_time is not None)
            else float(payload.get("duration") or 0) or None
        )
        code, stderr = self._run_subprocess(job, cmd, target_duration=conv_dur, stage_label=stage, base_pct=76.0, span_pct=16.0)
        if code != 0:
            raise RuntimeError(f"FFmpeg audio conversion failed: {stderr.strip()[:300]}")

        if embed_meta and audio_format == "mp3" and MP3 is not None and info:
            self._update(job, status="processing", stage="Embedding artwork & tags...", progress=93.0)
            self._embed_mp3_tags(final_path, info, job.platform, job_tmp)

        return final_path

    def _embed_mp3_tags(self, mp3_path: Path, info: dict[str, Any], platform: str, job_tmp: Path) -> None:
        try:
            audio = MP3(str(mp3_path), ID3=ID3)
            try:
                audio.add_tags()
            except ID3Error:
                pass
            if info.get("title"):
                audio.tags.add(TIT2(encoding=3, text=str(info["title"])))
            artist = info.get("channel") or info.get("uploader") or info.get("creator")
            if artist:
                audio.tags.add(TPE1(encoding=3, text=str(artist)))
            audio.tags.add(TALB(encoding=3, text=platform))
            ud = info.get("upload_date") or ""
            if len(ud) >= 4:
                audio.tags.add(TDRC(encoding=3, text=ud[:4]))

            thumb_url = info.get("thumbnail")
            if thumb_url:
                raw_thumb = job_tmp / "thumb.bin"
                req = urllib.request.Request(thumb_url, headers={"User-Agent": DEFAULT_HEADERS["User-Agent"]})
                with urllib.request.urlopen(req, timeout=10) as resp:
                    raw_thumb.write_bytes(resp.read())
                img_bytes = raw_thumb.read_bytes()
                mime = "image/jpeg"
                if Image is not None:
                    try:
                        with Image.open(raw_thumb) as im:
                            rgb = im.convert("RGB")
                            jpg_path = job_tmp / "thumb.jpg"
                            rgb.save(jpg_path, format="JPEG", quality=90)
                            img_bytes = jpg_path.read_bytes()
                    except Exception:
                        pass
                audio.tags.add(APIC(encoding=3, mime=mime, type=3, desc="Cover", data=img_bytes))
            audio.save(v2_version=3)
        except Exception:
            pass

    def _build_video_format_selector(self, payload: dict[str, Any], has_ffmpeg: bool) -> str:
        raw_fid = (payload.get("raw_format_id") or "").strip()
        container = (payload.get("container") or "mp4").lower()
        height = payload.get("height")
        prefer_fps = payload.get("prefer_fps")
        codec_pref = (payload.get("codec_pref") or "h264").lower()

        if raw_fid:
            if not has_ffmpeg:
                return raw_fid
            if container == "mp4":
                return f"{raw_fid}+bestaudio[ext=m4a]/{raw_fid}+bestaudio/{raw_fid}"
            return f"{raw_fid}+bestaudio/{raw_fid}"

        if not has_ffmpeg:
            if height:
                return f"best[height<={int(height)}][ext=mp4]/best[height<={int(height)}]/best[ext=mp4]/best"
            return "best[ext=mp4]/best"

        h_filter = f"[height<={int(height)}]" if height else ""
        fps_filter = f"[fps<={int(prefer_fps)}]" if (height and prefer_fps and int(prefer_fps) <= 30) else ""

        if container == "mp4":
            if codec_pref == "h264":
                return (
                    f"bestvideo{h_filter}{fps_filter}[vcodec^=avc1]+bestaudio[ext=m4a]/"
                    f"bestvideo{h_filter}{fps_filter}[ext=mp4]+bestaudio[ext=m4a]/"
                    f"bestvideo{h_filter}{fps_filter}+bestaudio/"
                    f"best{h_filter}[ext=mp4]/best{h_filter}/bestvideo+bestaudio/best"
                )
            return (
                f"bestvideo{h_filter}{fps_filter}+bestaudio[ext=m4a]/"
                f"bestvideo{h_filter}{fps_filter}+bestaudio/"
                f"best{h_filter}/bestvideo+bestaudio/best"
            )
        if container == "webm":
            return (
                f"bestvideo{h_filter}{fps_filter}[ext=webm]+bestaudio[ext=webm]/"
                f"bestvideo{h_filter}{fps_filter}+bestaudio/"
                f"best{h_filter}/bestvideo+bestaudio/best"
            )
        return f"bestvideo{h_filter}{fps_filter}+bestaudio/best{h_filter}/bestvideo+bestaudio/best"

    def _process_video(
        self,
        job: DownloadJob,
        payload: dict[str, Any],
        target: dict[str, Any],
        cookies_browser: str | None,
        ff: dict[str, Any],
        job_tmp: Path,
    ) -> Path:
        container = job.container
        accurate_cut = bool(payload.get("accurate_cut", True))
        sub_lang = (payload.get("subtitle_lang") or "").strip() or None
        fmt_selector = self._build_video_format_selector(payload, ff["available"])
        height = payload.get("height")

        res_tag = f" [{int(height)}p]" if height else ""
        range_tag = ""
        if job.trim and job.start_time is not None and job.end_time is not None:
            s_lbl = format_duration(job.start_time).replace(":", "-")
            e_lbl = format_duration(job.end_time).replace(":", "-")
            range_tag = f" [{s_lbl} to {e_lbl}]"

        # Strategy A: Direct ranged download (fast on YouTube & seekable streams — avoids downloading multi-GB files!)
        duration_hint = float(payload.get("duration") or 0)
        if job.trim and job.start_time is not None and job.end_time is not None and ff["available"]:
            range_error: Exception | None = None
            try:
                self._update(job, status="downloading", stage="Downloading selected clip range...", progress=8.0)
                range_tmp = job_tmp / "clip_direct"
                range_tmp.mkdir(parents=True, exist_ok=True)
                target_clip_dur = max(1.0, float(job.end_time) - float(job.start_time))
                ydl_opts: dict[str, Any] = {
                    "format": fmt_selector,
                    "outtmpl": str(range_tmp / "output.%(ext)s"),
                    "noplaylist": True,
                    "quiet": False,
                    "no_warnings": True,
                    "logger": _FFmpegProgressLogger(self, job, target_clip_dur, "Downloading & trimming clip...", 8.0, 82.0),
                    "merge_output_format": container,
                    "ffmpeg_location": ff["dir"],
                    "download_ranges": download_range_func(None, [(job.start_time, job.end_time)]),
                    "force_keyframes_at_cuts": accurate_cut,
                    "progress_hooks": [self._make_progress_hook(job, "Downloading & trimming clip...", 8.0, 82.0)],
                    "socket_timeout": 30,
                }
                info = self._download_with_retries(job, ydl_opts, target["is_youtube"], cookies_browser)
                if info and info.get("title"):
                    self._update(job, title=info["title"])
                files = [
                    p for p in range_tmp.iterdir()
                    if p.is_file() and p.name.startswith("output.") and not p.name.endswith(".part")
                ]
                if files:
                    src = max(files, key=lambda p: p.stat().st_size)
                    if src.stat().st_size > 1024:
                        final_path = self._unique_output_path(f"{job.title}{res_tag}{range_tag}", container)
                        if src.suffix.lstrip(".").lower() == container:
                            shutil.move(str(src), str(final_path))
                        else:
                            self._remux_or_transcode(job, ff, src, final_path, container)
                        return final_path
            except DownloadCancelled:
                raise
            except Exception as exc:
                range_error = exc
                self._check_cancelled(job)

            # Avoid silently pulling a massive multi-hour video just to trim a short clip
            if duration_hint > 2700 and range_error is not None:
                raise RuntimeError(
                    f"Direct clip range download failed on this long video ({format_duration(duration_hint)}): "
                    f"{_friendly_error(range_error)}"
                )
            self._update(
                job,
                status="downloading",
                stage="Direct range cut unavailable — downloading full stream to trim locally...",
                progress=10.0,
            )

        # Strategy B: Full download + optional local FFmpeg trim (works on ALL sites!)
        full_tmp = job_tmp / "full"
        full_tmp.mkdir(parents=True, exist_ok=True)
        ydl_opts = {
            "format": fmt_selector,
            "outtmpl": str(full_tmp / "video.%(ext)s"),
            "noplaylist": True,
            "quiet": True,
            "no_warnings": True,
            "progress_hooks": [
                self._make_progress_hook(job, "Downloading video stream...", 5.0, 68.0 if job.trim else 84.0)
            ],
            "socket_timeout": 30,
        }
        if ff["available"]:
            ydl_opts["ffmpeg_location"] = ff["dir"]
            ydl_opts["merge_output_format"] = container
        if sub_lang and not job.trim and ff["available"]:
            ydl_opts["writesubtitles"] = True
            ydl_opts["writeautomaticsub"] = True
            ydl_opts["subtitleslangs"] = [sub_lang]
            ydl_opts["embedsubtitles"] = True

        info = self._download_with_retries(job, ydl_opts, target["is_youtube"], cookies_browser)
        if info and info.get("_type") == "playlist" and info.get("entries"):
            entries = [e for e in info["entries"] if e]
            if entries:
                info = entries[0]
        if info and info.get("title"):
            self._update(job, title=info["title"])

        candidates = [
            p for p in full_tmp.iterdir()
            if p.is_file()
            and p.name.startswith("video.")
            and p.suffix.lower() not in {".part", ".ytdl", ".vtt", ".srt", ".ass"}
        ]
        if not candidates:
            raise RuntimeError("Video download produced no output file.")
        src = max(candidates, key=lambda p: p.stat().st_size)

        final_path = self._unique_output_path(f"{job.title}{res_tag}{range_tag}", container)

        if job.trim and job.start_time is not None and job.end_time is not None:
            if not ff["available"]:
                raise RuntimeError("FFmpeg is required to trim videos with start and end points.")
            self._update(job, status="processing", stage="Trimming video with FFmpeg...", progress=78.0)
            self._trim_video_ffmpeg(job, ff, src, final_path, job.start_time, job.end_time, container, accurate_cut)
            return final_path

        if src.suffix.lstrip(".").lower() == container or not ff["available"]:
            shutil.move(str(src), str(final_path))
        else:
            self._update(job, status="processing", stage=f"Packaging into {container.upper()}...", progress=91.0)
            self._remux_or_transcode(job, ff, src, final_path, container)
        return final_path

    def _trim_video_ffmpeg(
        self,
        job: DownloadJob,
        ff: dict[str, Any],
        src: Path,
        dst: Path,
        start_time: float,
        end_time: float,
        container: str,
        accurate_cut: bool,
    ) -> None:
        s_str = format_timestamp_ffmpeg(start_time)
        e_str = format_timestamp_ffmpeg(end_time)

        if accurate_cut:
            cmd = [
                ff["path"], "-y", "-hide_banner", "-loglevel", "info", "-stats",
                "-ss", s_str, "-to", e_str,
                "-i", str(src),
            ]
            if container == "webm":
                cmd += ["-c:v", "libvpx-vp9", "-crf", "28", "-b:v", "0", "-c:a", "libopus", "-b:a", "160k"]
            else:
                cmd += ["-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-c:a", "aac", "-b:a", "192k"]
                if container == "mp4":
                    cmd += ["-movflags", "+faststart"]
            cmd.append(str(dst))
        else:
            cmd = [
                ff["path"], "-y", "-hide_banner", "-loglevel", "info", "-stats",
                "-ss", s_str, "-to", e_str,
                "-i", str(src),
                "-c", "copy",
                str(dst),
            ]

        code, stderr = self._run_subprocess(
            job, cmd, target_duration=max(1.0, end_time - start_time),
            stage_label="Trimming video with FFmpeg...", base_pct=78.0, span_pct=19.0,
        )
        if code != 0 and not accurate_cut:
            self._trim_video_ffmpeg(job, ff, src, dst, start_time, end_time, container, accurate_cut=True)
            return
        if code != 0:
            raise RuntimeError(f"FFmpeg trim failed: {stderr.strip()[:300]}")

    def _remux_or_transcode(
        self,
        job: DownloadJob,
        ff: dict[str, Any],
        src: Path,
        dst: Path,
        container: str,
    ) -> None:
        cmd = [
            ff["path"], "-y", "-hide_banner", "-loglevel", "error",
            "-i", str(src), "-c", "copy",
            str(dst),
        ]
        code, _ = self._run_subprocess(job, cmd)
        if code != 0:
            cmd = [ff["path"], "-y", "-hide_banner", "-loglevel", "error", "-i", str(src)]
            if container == "webm":
                cmd += ["-c:v", "libvpx-vp9", "-crf", "28", "-b:v", "0", "-c:a", "libopus"]
            else:
                cmd += ["-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-c:a", "aac", "-b:a", "192k"]
                if container == "mp4":
                    cmd += ["-movflags", "+faststart"]
            cmd.append(str(dst))
            code2, stderr2 = self._run_subprocess(job, cmd)
            if code2 != 0:
                raise RuntimeError(f"FFmpeg container conversion failed: {stderr2.strip()[:300]}")


def resolve_download_path(filename: str) -> Path | None:
    if not filename or "/" in filename or "\\" in filename or ".." in filename:
        return None
    target = (DOWNLOADS_DIR / filename).resolve()
    try:
        target.relative_to(DOWNLOADS_DIR.resolve())
    except ValueError:
        return None
    return target
