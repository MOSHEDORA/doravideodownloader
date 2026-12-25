package com.cliptube.mobile.data

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.security.SecureRandom

class AppSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("cliptube_host_prefs", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    var telegramToken: String
        get() = prefs.getString(KEY_TG_TOKEN, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_TG_TOKEN, value.trim()).apply()

    /** Comma-separated Telegram chat IDs allowed to use the bot (e.g. "660352791,123456789"). */
    var allowedChatIdsRaw: String
        get() = prefs.getString(KEY_TG_CHAT_IDS, "")?.trim().orEmpty()
        set(value) = prefs.edit().putString(KEY_TG_CHAT_IDS, value.trim()).apply()

    fun getAllowedChatIds(): Set<String> =
        allowedChatIdsRaw
            .split(',', ' ', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun addAllowedChatId(chatId: String) {
        val clean = chatId.trim()
        if (clean.isEmpty()) return
        val next = getAllowedChatIds().toMutableSet().apply { add(clean) }
        allowedChatIdsRaw = next.joinToString(", ")
    }

    /** Optional 6-digit PIN allowing other Telegram devices to authorize via `/pair <PIN>`. */
    var pairingPinEnabled: Boolean
        get() = prefs.getBoolean(KEY_PAIR_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_PAIR_ENABLED, value).apply()

    var pairingPin: String
        get() {
            val saved = prefs.getString(KEY_PAIR_PIN, "").orEmpty()
            if (saved.length == 6) return saved
            return regeneratePairingPin()
        }
        set(value) = prefs.edit().putString(KEY_PAIR_PIN, value.trim()).apply()

    fun regeneratePairingPin(): String {
        val rng = SecureRandom()
        val pin = (100000 + rng.nextInt(900000)).toString()
        pairingPin = pin
        return pin
    }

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
        get() = prefs.getBoolean(KEY_AUTO_BOOT, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_BOOT, value).apply()

    var serviceDesiredRunning: Boolean
        get() = prefs.getBoolean(KEY_WAS_RUNNING, false)
        set(value) = prefs.edit().putBoolean(KEY_WAS_RUNNING, value).apply()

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

    companion object {
        private const val KEY_TG_TOKEN = "tg_token"
        private const val KEY_TG_CHAT_IDS = "tg_chat_ids"
        private const val KEY_PAIR_ENABLED = "pair_enabled"
        private const val KEY_PAIR_PIN = "pair_pin"
        private const val KEY_LAN_ENABLED = "lan_enabled"
        private const val KEY_LAN_PORT = "lan_port"
        private const val KEY_LAN_PIN = "lan_pin"
        private const val KEY_AUTO_BOOT = "auto_boot"
        private const val KEY_WAS_RUNNING = "was_running"
        private const val KEY_AUDIO_BITRATE = "audio_bitrate"
    }
}
