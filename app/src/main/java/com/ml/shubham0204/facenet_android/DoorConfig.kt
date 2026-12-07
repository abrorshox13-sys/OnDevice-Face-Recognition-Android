package com.ml.shubham0204.facenet_android

import android.content.Context
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object DoorConfig {
    private const val PREFS_NAME = "smart_door_prefs"
    private const val KEY_ESP32_URL = "esp32_url"
    private const val KEY_TG_TOKEN = "tg_token"
    private const val KEY_TG_CHAT_ID = "tg_chat_id"
    private const val KEY_ADMIN_PIN = "admin_pin"
    private const val KEY_NIGHT_BRIGHT = "night_bright"
    private const val KEY_VOICE_ENABLED = "voice_enabled"

    @Volatile
    var isSettingsOpen: Boolean = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getEsp32Url(context: Context): String =
        prefs(context).getString(KEY_ESP32_URL, "http://192.168.1.50/open?token=12345") ?: ""

    fun setEsp32Url(context: Context, value: String) {
        prefs(context).edit().putString(KEY_ESP32_URL, value.trim()).apply()
    }

    fun getTelegramToken(context: Context): String =
        prefs(context).getString(KEY_TG_TOKEN, "") ?: ""

    fun setTelegramToken(context: Context, value: String) {
        prefs(context).edit().putString(KEY_TG_TOKEN, value.trim()).apply()
    }

    fun getTelegramChatId(context: Context): String =
        prefs(context).getString(KEY_TG_CHAT_ID, "") ?: ""

    fun setTelegramChatId(context: Context, value: String) {
        prefs(context).edit().putString(KEY_TG_CHAT_ID, value.trim()).apply()
    }

    fun getAdminPin(context: Context): String =
        prefs(context).getString(KEY_ADMIN_PIN, "1234") ?: "1234"

    fun setAdminPin(context: Context, value: String) {
        val clean = value.trim()
        if (clean.isNotEmpty()) {
            prefs(context).edit().putString(KEY_ADMIN_PIN, clean).apply()
        }
    }

    fun isNightBrightnessEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NIGHT_BRIGHT, true)

    fun setNightBrightnessEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NIGHT_BRIGHT, enabled).apply()
    }

    fun isVoiceEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VOICE_ENABLED, true)

    fun setVoiceEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_VOICE_ENABLED, enabled).apply()
    }

    fun triggerEsp32Open(context: Context): Boolean {
        val urlStr = getEsp32Url(context).trim()
        if (urlStr.isEmpty()) return false
        return try {
            val url = URL(urlStr)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2500
                readTimeout = 2500
            }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun sendTelegramMessage(context: Context, text: String): Boolean {
        val token = getTelegramToken(context).trim()
        val chatId = getTelegramChatId(context).trim()
        if (token.isEmpty() || chatId.isEmpty()) return false

        return try {
            val encodedText = URLEncoder.encode(text, "UTF-8")
            val url = URL("https://api.telegram.org/bot$token/sendMessage?chat_id=$chatId&text=$encodedText")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
            }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun sendTelegramPhoto(context: Context, bitmap: Bitmap, caption: String): Boolean {
        val token = getTelegramToken(context).trim()
        val chatId = getTelegramChatId(context).trim()
        if (token.isEmpty() || chatId.isEmpty()) return false

        return try {
            val boundary = "----DoorLockBoundary${System.currentTimeMillis()}"
            val url = URL("https://api.telegram.org/bot$token/sendPhoto")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }

            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, baos)
            val imageBytes = baos.toByteArray()

            DataOutputStream(conn.outputStream).use { out ->
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"chat_id\"\r\n\r\n")
                out.writeBytes("$chatId\r\n")

                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"caption\"\r\n\r\n")
                out.write(caption.toByteArray(Charsets.UTF_8))
                out.writeBytes("\r\n")

                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"photo\"; filename=\"stranger.jpg\"\r\n")
                out.writeBytes("Content-Type: image/jpeg\r\n\r\n")
                out.write(imageBytes)
                out.writeBytes("\r\n")

                out.writeBytes("--$boundary--\r\n")
                out.flush()
            }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
}
