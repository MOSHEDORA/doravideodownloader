package com.cliptube.mobile.data

import android.content.Context
import android.content.SharedPreferences
import com.cliptube.mobile.BuildConfig
import java.io.File

class AppSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("cliptube_host_prefs", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    // Backend-only read-only Telegram configuration auto-filled from BuildConfig (no frontend access)
    internal val telegramToken: String
        get() = BuildConfig.TELEGRAM_TOKEN.trim()

    internal fun getAllowedChatIds(): Set<String> =
        BuildConfig.TELEGRAM_CHAT_ID
            .split(',', ' ', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    internal val hasBackendTelegramConfig: Boolean
        get() = telegramToken.isNotEmpty() && getAllowedChatIds().isNotEmpty()

    /** Automatically creates a public HTTPS internet tunnel so devices on any network can connect. */
    var internetTunnelEnabled: Boolean
        get() = prefs.getBoolean(KEY_TUNNEL_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_TUNNEL_ENABLED, value).apply()

    var lanEnabled: Boolean
        get() = prefs.getBoolean(KEY_LAN_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_LAN_ENABLED, value).apply()

    var lanPort: Int
        get() = prefs.getInt(KEY_LAN_PORT, 5050).coerceIn(1024, 65535)
        set(value) = prefs.edit().putInt(KEY_LAN_PORT, value.coerceIn(1024, 65535)).apply()

    var lanPin: String
        get() = prefs.getString(KEY_LAN_PIN, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_LAN_PIN, value.trim()).apply()

    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_BOOT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_BOOT, value).apply()

    var defaultAudioBitrate: String
        get() = prefs.getString(KEY_AUDIO_BITRATE, "192") ?: "192"
        set(value) = prefs.edit().putString(KEY_AUDIO_BITRATE, value).apply()

    val cookiesFile: File
        get() = File(appContext.filesDir, "cookies.txt")

    fun hasCookiesTxt(): Boolean = cookiesFile.isFile && cookiesFile.length() > 20

    fun saveCookiesTxt(content: String) {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) {
            cookiesFile.delete()
            return
        }
        cookiesFile.writeText(trimmed, Charsets.UTF_8)
    }

    fun clearCookiesTxt() {
        cookiesFile.delete()
    }

    internal fun getBannedChatIds(): Set<String> =
        prefs.getStringSet(KEY_BANNED_CHATS, emptySet())?.toSet() ?: emptySet()

    internal fun banChatId(chatId: String) {
        val clean = chatId.trim()
        if (clean.isEmpty()) return
        val next = getBannedChatIds().toMutableSet().apply { add(clean) }
        prefs.edit().putStringSet(KEY_BANNED_CHATS, next).apply()
    }

    internal fun unbanChatId(chatId: String): Boolean {
        val clean = chatId.trim()
        val current = getBannedChatIds()
        if (clean !in current) return false
        val next = current.toMutableSet().apply { remove(clean) }
        prefs.edit().putStringSet(KEY_BANNED_CHATS, next).apply()
        return true
    }

    companion object {
        private const val KEY_TUNNEL_ENABLED = "internet_tunnel_enabled"
        private const val KEY_LAN_ENABLED = "lan_enabled"
        private const val KEY_LAN_PORT = "lan_port"
        private const val KEY_LAN_PIN = "lan_pin"
        private const val KEY_AUTO_BOOT = "auto_boot"
        private const val KEY_AUDIO_BITRATE = "audio_bitrate"
        private const val KEY_BANNED_CHATS = "tg_banned_chat_ids"
    }
}
