package com.liqradar.v30

import android.content.Context
import java.io.File

/**
 * Оптимізоване сховище без зависань UI:
 * - Легкі налаштування (Telegram, перемикач) -> SharedPreferences
 * - Важкі дані (ваги ШІ, пам'ять на 800 угод, профайлер) -> окремі файли у filesDir
 * - Поточний статус для WebView -> миттєвий доступ у RAM (без звернення до диска)
 */
class PrefsStore(context: Context) {
    private val appCtx = context.applicationContext
    private val prefs = appCtx.getSharedPreferences("liqradar_v31_fast_prefs", Context.MODE_PRIVATE)

    companion object {
        @Volatile
        var cachedStatusJson: String = "{}"
    }

    var tgToken: String
        get() = prefs.getString("tg_token", "") ?: ""
        set(v) = prefs.edit().putString("tg_token", v.trim()).apply()

    var tgChatId: String
        get() = prefs.getString("tg_chat_id", "") ?: ""
        set(v) = prefs.edit().putString("tg_chat_id", v.trim()).apply()

    var stopHuntEnabled: Boolean
        get() = prefs.getBoolean("stop_hunt", true)
        set(v) = prefs.edit().putBoolean("stop_hunt", v).apply()

    var lastStatusJson: String
        get() = cachedStatusJson
        set(v) { cachedStatusJson = v }

    private fun readInternalFile(name: String): String? {
        return try {
            val f = File(appCtx.filesDir, name)
            if (f.exists()) f.readText() else null
        } catch (_: Exception) { null }
    }

    private fun writeInternalFile(name: String, content: String?) {
        if (content == null) return
        try {
            val tmp = File(appCtx.filesDir, "$name.tmp")
            val dst = File(appCtx.filesDir, name)
            tmp.writeText(content)
            tmp.renameTo(dst)
        } catch (_: Exception) {
        }
    }

    var neuralWeightsJson: String?
        get() = readInternalFile("nn_weights_v35.json")
        set(v) = writeInternalFile("nn_weights_v35.json", v)

    var neuralMemoryJson: String?
        get() = readInternalFile("nn_memory_800.json")
        set(v) = writeInternalFile("nn_memory_800.json", v)

    var strategyProfilerJson: String?
        get() = readInternalFile("strat_profiler_v35.json")
        set(v) = writeInternalFile("strat_profiler_v35.json", v)
}
