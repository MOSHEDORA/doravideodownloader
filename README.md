# D-Downloader — Multi-Site Video, Clip & MP3 Downloader

A clean, fast, local web app for downloading videos and audio from **YouTube, Instagram, Facebook, TikTok, X/Twitter, Reddit, Vimeo, Twitch, SoundCloud, and 1,000+ sites** — in **any available resolution**, **trimmed start-to-end clips**, or **MP3 / M4A / WAV / FLAC / Opus audio**, powered by `yt-dlp` and `ffmpeg`.

## Features

- **1,000+ Supported Sites** — Paste links from YouTube, Instagram (Reels/Posts), Facebook, TikTok, X/Twitter, Reddit, Vimeo, SoundCloud, Twitch, Pinterest, LinkedIn, Dailymotion, and more.
- **Browser Cookies & `cookies.txt`** — Optional selector for Chrome, Edge, Firefox, Brave, Opera, Vivaldi, or uploaded Netscape `cookies.txt` for login-required Instagram/Facebook posts or age-restricted YouTube videos.
- **Automatic YouTube Fallbacks + One-Click Updater** — Retries alternate YouTube player clients automatically and includes an **Update yt-dlp now** button in the top-right engine popover.
- **Full Video Downloads** — Every available resolution fetched directly from the video (`144p` through `1080p`, `1440p`, `4K`, `8K`, plus `60fps` & `HDR` badges).
- **Container & Codec Control** — Export as `MP4` (H.264 for max compatibility or VP9/AV1 best quality), `MKV`, or `WebM`.
- **All Raw Format IDs** — Expand the stream inspector to view and select any individual `yt-dlp` video, audio, or muxed stream ID.
- **Start → End Clipping** — Works for **both Video and Audio**! Includes:
  - Dual-handle range slider
  - `MM:SS` / `HH:MM:SS` text inputs with `-5s / -1s / +1s / +5s` nudge buttons
  - Embedded YouTube player preview with **Set Start Here / Set End Here** buttons (for YouTube links)
  - One-click **Chapter chips** (when videos have chapters)
  - Optional **Frame-accurate cut** toggle
- **Audio Studio** — Export full or trimmed audio as `MP3` (`320`, `256`, `192`, `128 kbps`, or `VBR V0`), `M4A`, `WAV`, `FLAC`, or `Opus`. Automatically embeds video cover thumbnail and ID3 tags (Title, Artist, Year) on MP3 exports.
- **Subtitles** — Optional subtitle embedding for full video downloads.
- **Live Progress & History** — Real-time progress bar with speed, ETA, cancel button, automatic browser save, and persistent recent downloads list.

## Quick Start

All required packages (`flask`, `yt-dlp`, `imageio-ffmpeg`, `mutagen`, `pillow`) are already installed in your Python environment.

1. Double-click `start.bat`, **or** run from terminal:
   ```powershell
   cd c:\AntiGravity\yt-clipper
   python app.py
   ```
2. Open **http://127.0.0.1:5050** in your browser.
3. Paste any YouTube link, choose **Video** or **Audio (MP3)**, pick **Full Duration** or **Clip (Start → End)**, select your resolution/bitrate, and click **Download**.

Saved files are stored in `c:\AntiGravity\yt-clipper\downloads\` (accessible right from the **Downloads** button in the top bar).

## Updating `yt-dlp`

If YouTube changes its stream signatures or returns HTTP 403 errors, update `yt-dlp` from the **Engine Status** popover button or run:

```powershell
python -m pip install -U yt-dlp
```

## Deploying to Render (Recommended for 24/7)

Includes [Dockerfile](Dockerfile) (Python 3.12 + real `ffmpeg`/`ffprobe` + **Deno** JS runtime + `gunicorn`), [.dockerignore](.dockerignore), [wsgi.py](wsgi.py), and [render.yaml](render.yaml).

1. Push `c:\AntiGravity\yt-clipper` to GitHub (`.env`, `cookies.txt`, `downloads/`, and `usage_stats.json` are gitignored).
2. In **Render Dashboard**, click **New → Web Service** (or **New → Blueprint** to auto-read `render.yaml`) and connect your repo.
3. Choose **Docker** runtime and add Environment Variables:
   - `RENDER` = `1`
   - `TELEGRAM_TOKEN` = your `@doVideoDowloaderBot` token
   - `TELEGRAM_CHAT_ID` = `660352791`
   - `YT_PROXY` *(optional, recommended for permanent YouTube reliability)* = residential proxy URL (`http://user:pass@host:port`)
   - `COOKIES_TXT_B64` *(optional)* = base64-encoded non-rotating `cookies.txt`
4. Click **Create Web Service**. Once live, `/api/health` is the health check, and `@doVideoDowloaderBot` automatically runs in polling mode (single gunicorn worker, 12 threads, `300s` timeout).

> **Render Note:** The **Free** plan sleeps after 15 minutes of inactivity (and wakes on HTTP request); upgrade to **Starter** for true 24/7 always-on Telegram bot polling. Render's disk is ephemeral on restart unless you attach a Persistent Disk.

## Deploying to Vercel

This project includes [vercel.json](vercel.json) and [api/index.py](api/index.py) configured for Vercel Python serverless deployment:

1. Push `c:\AntiGravity\yt-clipper` to a GitHub repo (`.env` is gitignored — never commit your bot token).
2. Import the repo in Vercel and add **Environment Variables**:
   - `TELEGRAM_TOKEN` — your bot token from `@BotFather`
   - `TELEGRAM_CHAT_ID` — your authorized Telegram chat ID
   - `TELEGRAM_WEBHOOK_SECRET` *(optional, recommended)* — random string checked on `X-Telegram-Bot-Api-Secret-Token`
3. Deploy! After deployment, register your Telegram webhook once:
   ```powershell
   curl -X POST https://<your-app>.vercel.app/api/telegram/set-webhook
   ```

> **Important Vercel Serverless Limits:**
> - **Storage is ephemeral (`/tmp`)** — files aren't kept permanently across cold starts.
> - **Max execution time** is `60s` on Hobby (configured in `vercel.json`) and **max HTTP response size** is ~4.5 MB, so very long or large full-video downloads work best **locally** (or on a persistent Docker host like Render / Railway / Fly.io).
> - **YouTube datacenter IPs** — YouTube sometimes rate-limits or blocks cloud IPs unless `cookies.txt` is provided.
> - **Telegram mode** switches automatically from long-polling (local) to webhook (`POST /api/telegram/webhook`) on Vercel.
