package com.cliptube.mobile.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URI
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

object UrlUtils {
    val URL_REGEX = Regex("""https?://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    val RANGE_REGEX = Regex(
        """(\d{1,2}:\d{2}(?::\d{2})?(?:\.\d+)?)\s*(?:-|to|–|—|\s+)\s*(\d{1,2}:\d{2}(?::\d{2})?(?:\.\d+)?)""",
        RegexOption.IGNORE_CASE
    )

    private val BLOCKED_HOSTS = setOf(
        "localhost",
        "localhost.localdomain",
        "metadata.google.internal",
        "metadata"
    )

    private val PLATFORM_PATTERNS = listOf(
        listOf("youtube.com", "youtu.be", "youtube-nocookie.com") to "YouTube",
        listOf("instagram.com", "instagr.am") to "Instagram",
        listOf("facebook.com", "fb.watch", "fb.com") to "Facebook",
        listOf("tiktok.com", "vm.tiktok.com") to "TikTok",
        listOf("twitter.com", "x.com", "t.co") to "X / Twitter",
        listOf("reddit.com", "redd.it", "v.redd.it") to "Reddit",
        listOf("vimeo.com") to "Vimeo",
        listOf("twitch.tv", "clips.twitch.tv") to "Twitch",
        listOf("soundcloud.com", "on.soundcloud.com") to "SoundCloud",
        listOf("dailymotion.com", "dai.ly") to "Dailymotion",
        listOf("pinterest.com", "pin.it") to "Pinterest",
        listOf("linkedin.com") to "LinkedIn",
        listOf("threads.net") to "Threads",
        listOf("streamable.com") to "Streamable",
        listOf("rumble.com") to "Rumble",
        listOf("bilibili.com") to "Bilibili"
    )

    /** Strict URL validation to prevent SSRF and yt-dlp argument injection (e.g. leading dashes). */
    fun validateMediaUrl(rawUrl: String): String {
        val url = rawUrl.trim()
        if (url.isEmpty()) throw IllegalArgumentException("Please enter a valid video or audio URL.")
        if (url.startsWith("-")) throw IllegalArgumentException("Invalid URL.")
        if (url.any { it.isWhitespace() || it.code < 0x20 }) {
            throw IllegalArgumentException("URL contains invalid characters.")
        }
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            throw IllegalArgumentException("Malformed URL.")
        }
        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") {
            throw IllegalArgumentException("Only http:// and https:// URLs are supported.")
        }
        val host = uri.host?.lowercase(Locale.US)?.trimEnd('.')
            ?: throw IllegalArgumentException("URL is missing a host.")
        if (host in BLOCKED_HOSTS || host.endsWith(".local")) {
            throw IllegalArgumentException("Local or private addresses are not allowed.")
        }
        if (isLiteralPrivateIp(host)) {
            throw IllegalArgumentException("Private IP addresses are not allowed.")
        }
        return url
    }

    private fun isLiteralPrivateIp(host: String): Boolean {
        val cleaned = host.removePrefix("[").removeSuffix("]")
        val looksIp = cleaned.matches(Regex("""^\d{1,3}(\.\d{1,3}){3}$""")) || cleaned.contains(':')
        if (!looksIp) return false
        return try {
            val addr = InetAddress.getByName(cleaned)
            addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress ||
                addr.isAnyLocalAddress || addr.isMulticastAddress
        } catch (_: Exception) {
            false
        }
    }

    fun detectPlatform(url: String): String {
        val host = try {
            URI(url).host?.lowercase(Locale.US).orEmpty()
        } catch (_: Exception) {
            ""
        }
        for ((domains, label) in PLATFORM_PATTERNS) {
            if (domains.any { host == it || host.endsWith(".$it") }) return label
        }
        return host.removePrefix("www.").ifEmpty { "Web" }
    }

    fun parseTimestamp(raw: String): Double {
        val parts = raw.trim().split(":")
        return when (parts.size) {
            1 -> parts[0].toDoubleOrNull() ?: throw IllegalArgumentException("Invalid timestamp: $raw")
            2 -> {
                val m = parts[0].toDoubleOrNull() ?: throw IllegalArgumentException("Invalid minutes")
                val s = parts[1].toDoubleOrNull() ?: throw IllegalArgumentException("Invalid seconds")
                m * 60.0 + s
            }
            3 -> {
                val h = parts[0].toDoubleOrNull() ?: throw IllegalArgumentException("Invalid hours")
                val m = parts[1].toDoubleOrNull() ?: throw IllegalArgumentException("Invalid minutes")
                val s = parts[2].toDoubleOrNull() ?: throw IllegalArgumentException("Invalid seconds")
                h * 3600.0 + m * 60.0 + s
            }
            else -> throw IllegalArgumentException("Use MM:SS or HH:MM:SS format.")
        }
    }

    fun formatDuration(seconds: Double?): String {
        if (seconds == null || seconds.isNaN() || seconds < 0) return "00:00"
        val total = seconds.toLong()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun formatBytes(bytes: Long?): String {
        if (bytes == null || bytes <= 0L) return ""
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val digitGroup = (ln(bytes.toDouble()) / ln(1024.0)).toInt().coerceIn(0, units.lastIndex)
        val value = bytes / 1024.0.pow(digitGroup.toDouble())
        return if (digitGroup == 0) "$bytes B"
        else String.format(Locale.US, "%.1f %s", value, units[digitGroup])
    }

    fun escapeHtml(text: String): String =
        text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

    fun progressBar(pct: Float, width: Int = 12): String {
        val clamped = pct.coerceIn(0f, 100f)
        val filled = kotlin.math.round((clamped / 100f) * width).toInt().coerceIn(0, width)
        return "█".repeat(filled) + "░".repeat(width - filled)
    }

    /** Returns the device's best local LAN IPv4 address (prefers Wi-Fi / hotspot interfaces). */
    fun getLocalIpv4(context: Context): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = mutableListOf<Pair<Int, String>>()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase(Locale.US)
                val priority = when {
                    name.startsWith("wlan") -> 1
                    name.startsWith("ap") || name.startsWith("swlan") -> 2
                    name.startsWith("eth") -> 3
                    name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet") -> 9
                    else -> 5
                }
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        candidates += priority to (addr.hostAddress ?: continue)
                    }
                }
            }
            if (candidates.isNotEmpty()) {
                return candidates.minByOrNull { it.first }?.second
            }
        } catch (_: Exception) {
        }
        return null
    }

    fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}
