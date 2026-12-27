# D-Downloader — Standalone Android App

Turn any Android phone into a **24/7 D-Downloader server & Telegram bot host** — **no PC, no Render, no Vercel needed**.

## How It Works From Anywhere on the Internet

1. **Telegram Bot (works worldwide over Wi-Fi / 4G / 5G)**
   - Uses direct outbound HTTPS long-polling (`getUpdates`) with zero port forwarding.
   - **Backend-only auto-configuration:** `TELEGRAM_TOKEN` and `TELEGRAM_CHAT_ID` are injected at build time into `BuildConfig` (from environment variables / GitHub Actions Secrets, falling back to `../.env` or `../.env.example`). **Zero frontend UI access** — no token or Chat ID can be viewed, copied, or edited in the app or web dashboard.
   - **Auto-starts on app launch** and **auto-clears stale webhooks** if Telegram returns a webhook `409 Conflict`.
2. **Remote Web Dashboard over the Internet (public HTTPS URL + QR code)**
   - Built-in pure-Java SSH reverse tunnel (`PublicTunnelManager` via JSch `2.28.9`) exposes the embedded dashboard over a **public HTTPS URL** using `a.pinggy.io:443` (primary) and `localhost.run` (fallback) — works from **any phone, laptop, tablet, or iPhone anywhere on the internet**, not just the same Wi-Fi!
   - Also supports **Local Wi-Fi** QR code access when devices are on the same network.
   - For files larger than Telegram's 50 MB upload cap, the bot automatically sends a **direct public HTTPS download link** to admins.
   - Set an optional **Dashboard Access PIN** in **Settings** to protect remote access.

## Features

- **Embedded `yt-dlp` + `FFmpeg 7.1.1` + Python + QuickJS** via `io.github.junkfood02.youtubedl-android:0.18.1`
- **One-tap `yt-dlp` updater** inside **Settings**
- **Foreground Host Service** with `PARTIAL_WAKE_LOCK`, `WifiLock`, persistent notification (`Stop` button), and **Auto-start on Reboot** (enabled by default)
- **Full Telegram Bot Parity**: interactive quality/MP3/clip inline menus, quick shortcuts (`<url> 720p`, `<url> mp3`, `<url> 00:10-00:30`, `<url> mp3 01:00-02:15`), live progress bars, `/status`, `/web`, `/cancel`, `/users`, `/ban`, `/unban`, `/cancelall`
- **Direct Phone Downloader (Home Tab) & Files Library**: opens directly to **Download**, with **Bot Host** as the last tab; supports Android **Share → D-Downloader**, MP4/MP3/M4A/WAV/FLAC/Opus, start→end clipping, and Open/Share/Delete

## Security Recommendation

If your GitHub repository is **public**, avoid storing live credentials in `.env.example`:
1. Rotate your Telegram bot token via `@BotFather`.
2. Save `TELEGRAM_TOKEN` and `TELEGRAM_CHAT_ID` under **GitHub Repo → Settings → Secrets and variables → Actions**.
3. Remove real values from `.env.example`.

## Building From Source

```bash
cd android_app
TELEGRAM_TOKEN="..." TELEGRAM_CHAT_ID="..." gradle assembleDebug
```

Output APK: `android_app/app/build/outputs/apk/debug/app-debug.apk`
