# ClipTube Host — Standalone Android App

Turn any Android phone into a **24/7 ClipTube download server & Telegram bot host** — **no PC, no Render, no Vercel needed**.

Once running on an Android device, **other devices** (phones, tablets, laptops, iPhones) can use it in two ways:
1. **Telegram Bot (from anywhere in the world)** — Direct outbound HTTPS long-polling (`getUpdates`) works over Wi-Fi, 4G, or 5G with zero port forwarding or cloud server. Because downloads run on the host phone's residential/mobile IP, YouTube datacenter blocks are avoided.
2. **Wi-Fi / LAN Web Dashboard (QR code)** — Any device on the same Wi-Fi scans the QR code in the **Bot Host** tab to open a dark ClipTube web dashboard, trigger downloads/clips, monitor progress, and save files straight to their device.

---

## Features

- **Embedded `yt-dlp` + `FFmpeg` + Python + QuickJS** via `io.github.junkfood02.youtubedl-android:0.18.1` (full YouTube, Instagram, Facebook, TikTok, X, Reddit, Vimeo, SoundCloud, and 1,000+ site support).
- **One-tap `yt-dlp` updater** inside **Settings**.
- **Foreground Host Service** with persistent notification (`Stop` button), `PARTIAL_WAKE_LOCK`, `WifiLock`, and optional **Auto-start on Reboot**.
- **Full Telegram Bot Parity**:
  - Interactive inline buttons for resolutions (`144p`–`2160p`) with estimated sizes, `MP3 320k / 192k / 128k`, and `✂️ Set Start → End Clip`.
  - Quick shortcuts: `<url> 720p`, `<url> mp3`, `<url> 00:10-00:30`, `<url> mp3 01:00-02:15`.
  - Live progress bar edits and direct Telegram uploads (up to 49 MB; larger files save to `Downloads/ClipTube/` and return a direct Wi-Fi download link).
  - Commands: `/start`, `/help`, `/status` (shows phone battery & LAN URL), `/web`, `/cancel`, `/pair <PIN>`.
  - **Multi-Device Authorization**: Add multiple comma-separated Chat IDs, **or** enable **6-digit Pairing PIN** mode so another Telegram device can run `/pair <PIN>`.
  - **Graceful HTTP 409 Conflict handling** + one-tap **Switch from Webhook → Mobile Polling** button.
- **No Secrets Hardcoded** — Bot Token, Chat IDs, LAN PIN, and optional `cookies.txt` are entered inside the app and stored privately on the device (`MODE_PRIVATE`).
- **Built-in Phone Downloader & Files Library** — Paste links directly (or share any link from YouTube/Instagram/etc. straight to **ClipTube Host**), export as MP4/MP3/M4A/WAV/FLAC/Opus, trim start→end clips, and open/share/delete completed files.

---

## Quick Setup After Installing the APK

1. Open **ClipTube Host** → **Settings**:
   - Paste your **Telegram Bot Token** (from `@BotFather`) and tap **Test Token**.
   - Enter your **Authorized Chat ID(s)** (comma-separated).
   - If the bot was previously deployed to Vercel with a webhook, tap **Switch from Webhook → Mobile Polling**.
   - Tap **Save & Apply**.
   - Tap **Disable Battery Optimization** so Android does not pause polling when the screen is off.
2. Go to **Bot Host** → tap **Start Bot Host**.
   - You will see a persistent notification (`ClipTube Host Running`) and the bot status turn green (`@yourbot online`).
   - Connect to Wi-Fi (or turn on your phone's hotspot) to display the **QR code** for the LAN Web Dashboard.
3. From **any other device**:
   - Message your bot on Telegram from anywhere, **or**
   - Scan the QR code from any phone/laptop on the same Wi-Fi.

> **Multiple Devices Note:** Telegram only allows **one** active `getUpdates` poller per bot token at a time. If your PC or Render service is also polling the same token, stop it there first (otherwise the app will report `409 Conflict`).

---

## Building From Source

Requires **JDK 17+**, **Android SDK (API 35)**, and **Gradle 8.8+** (or Android Studio).

```bash
cd android_app
gradle assembleDebug
```

The built APK is written to:
`android_app/app/build/outputs/apk/debug/app-debug.apk`

- By default `abiFilters` targets `arm64-v8a` (all modern Android phones) to keep APK size reasonable. Add `"armeabi-v7a"` in `app/build.gradle.kts` if you need older 32-bit Android devices.
- **Note on iOS:** iOS restricts indefinite background long-polling daemons and embedded Python/FFmpeg subprocess execution, so this standalone host engine targets Android. iPhones can still use the running Android host seamlessly via **Telegram** or the **Wi-Fi QR Web Dashboard**.
