package com.ml.shubham0204.facenet_android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DoorConfig {
    private const val PREFS_NAME = "smart_door_prefs"
    private const val KEY_ESP32_URL = "esp32_url"
    private const val KEY_TG_TOKEN = "tg_token"
    private const val KEY_TG_CHAT_ID = "tg_chat_id"
    private const val KEY_ADMIN_PIN = "admin_pin"
    private const val KEY_NIGHT_BRIGHT = "night_bright"
    private const val KEY_ANTI_SPOOF = "anti_spoof"
    private const val KEY_THRESHOLD_PCT = "threshold_pct"
    private const val KEY_LOCKDOWN = "lockdown_mode"
    private const val KEY_EVENT_LOGS = "event_logs"

    @Volatile
    var isSettingsOpen: Boolean = false

    @Volatile
    var doorbellRequested: Boolean = false

    @Volatile
    var currentThresholdRatio: Float = 0.42f

    @Volatile
    var currentAntiSpoofEnabled: Boolean = true

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun syncRuntimeFlags(context: Context) {
        currentThresholdRatio = getThresholdPercent(context) / 100f
        currentAntiSpoofEnabled = isAntiSpoofEnabled(context)
    }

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
        if (clean.length >= 4) {
            prefs(context).edit().putString(KEY_ADMIN_PIN, clean).apply()
        }
    }

    fun isNightBrightnessEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NIGHT_BRIGHT, true)

    fun setNightBrightnessEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NIGHT_BRIGHT, enabled).apply()
    }

    fun isAntiSpoofEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ANTI_SPOOF, true)

    fun setAntiSpoofEnabled(context: Context, enabled: Boolean) {
        currentAntiSpoofEnabled = enabled
        prefs(context).edit().putBoolean(KEY_ANTI_SPOOF, enabled).apply()
    }

    fun getThresholdPercent(context: Context): Int =
        prefs(context).getInt(KEY_THRESHOLD_PCT, 42).coerceIn(30, 80)

    fun setThresholdPercent(context: Context, percent: Int) {
        val clean = percent.coerceIn(30, 80)
        currentThresholdRatio = clean / 100f
        prefs(context).edit().putInt(KEY_THRESHOLD_PCT, clean).apply()
    }

    fun isLockdownEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCKDOWN, false)

    fun setLockdownEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCKDOWN, enabled).apply()
    }

    @Synchronized
    fun addLog(context: Context, entry: String) {
        val time = SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault()).format(Date())
        val line = "$time | $entry"
        val current = getLogs(context).toMutableList()
        current.add(0, line)
        val trimmed = current.take(30)
        prefs(context).edit().putString(KEY_EVENT_LOGS, trimmed.joinToString("\n")).apply()
    }

    @Synchronized
    fun getLogs(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_EVENT_LOGS, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split("\n").filter { it.isNotBlank() }
    }

    @Synchronized
    fun clearLogs(context: Context) {
        prefs(context).edit().remove(KEY_EVENT_LOGS).apply()
    }

    fun stampPhoto(source: Bitmap, infoLine: String, accentHex: String): Bitmap {
        val maxWidth = 960
        val base =
            if (source.width > maxWidth) {
                val ratio = maxWidth.toFloat() / source.width.toFloat()
                val newH = (source.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(source, maxWidth, newH, true)
            } else {
                source
            }
        val result = base.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)
        val w = result.width.toFloat()
        val h = result.height.toFloat()
        val barHeight = (h * 0.11f).coerceAtLeast(56f)

        val bgPaint = Paint().apply {
            color = Color.argb(210, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, h - barHeight, w, h, bgPaint)

        val linePaint = Paint().apply {
            color = Color.parseColor(accentHex)
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, h - barHeight, w, h - barHeight + 6f, linePaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (barHeight * 0.40f).coerceIn(18f, 38f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText(infoLine, 16f, h - (barHeight * 0.34f), textPaint)
        return result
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
                connectTimeout = 8000
                readTimeout = 8000
            }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun sendTelegramPhotoWithStatus(
        context: Context,
        bitmap: Bitmap,
        caption: String,
    ): Pair<Boolean, String> {
        val token = getTelegramToken(context).trim()
        val chatId = getTelegramChatId(context).trim()
        if (token.isEmpty() || chatId.isEmpty()) {
            return Pair(false, "Token yoki Chat ID kiritilmagan")
        }

        return try {
            val boundary = "----DoorLockBoundary${System.currentTimeMillis()}"
            val url = URL("https://api.telegram.org/bot$token/sendPhoto")

            val imgStream = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, imgStream)
            val imageBytes = imgStream.toByteArray()

            val bodyStream = ByteArrayOutputStream()
            DataOutputStream(bodyStream).use { out ->
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"chat_id\"\r\n\r\n")
                out.writeBytes("$chatId\r\n")

                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"caption\"\r\n\r\n")
                out.write(caption.toByteArray(Charsets.UTF_8))
                out.writeBytes("\r\n")

                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"photo\"; filename=\"door.jpg\"\r\n")
                out.writeBytes("Content-Type: image/jpeg\r\n\r\n")
                out.write(imageBytes)
                out.writeBytes("\r\n")

                out.writeBytes("--$boundary--\r\n")
                out.flush()
            }
            val bodyBytes = bodyStream.toByteArray()

            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                doInput = true
                useCaches = false
                connectTimeout = 15000
                readTimeout = 15000
                setFixedLengthStreamingMode(bodyBytes.size)
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }

            conn.outputStream.use { it.write(bodyBytes) }
            val code = conn.responseCode
            val msg = if (code in 200..299) {
                "OK"
            } else {
                val err = try {
                    conn.errorStream?.bufferedReader()?.readText() ?: ""
                } catch (_: Exception) {
                    ""
                }
                "HTTP $code $err"
            }
            conn.disconnect()
            Pair(code in 200..299, msg)
        } catch (e: Exception) {
            e.printStackTrace()
            Pair(false, e.message ?: "Tarmoq xatosi")
        }
    }

    fun sendTelegramPhoto(context: Context, bitmap: Bitmap, caption: String): Boolean =
        sendTelegramPhotoWithStatus(context, bitmap, caption).first

    fun sendTelegramTestPhoto(context: Context): Pair<Boolean, String> {
        val bmp = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.parseColor("#1B5E20"))
        val timeText = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(Date())
        val stamped = stampPhoto(bmp, "$timeText | TEST RASM | 100%", "#4CAF50")
        return sendTelegramPhotoWithStatus(
            context,
            stamped,
            "🔔 Test rasm muvaffaqiyatli ulandi!\n🕒 Vaqt: $timeText",
        )
    }
}
