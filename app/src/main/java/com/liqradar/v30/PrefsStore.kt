package com.liqradar.v30

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences("liqradar_v33_prefs", Context.MODE_PRIVATE)

    var tgToken: String
        get() = prefs.getString("tg_token", "") ?: ""
        set(v) = prefs.edit().putString("tg_token", v.trim()).apply()

    var tgChatId: String
        get() = prefs.getString("tg_chat_id", "") ?: ""
        set(v) = prefs.edit().putString("tg_chat_id", v.trim()).apply()

    var stopHuntEnabled: Boolean
        get() = prefs.getBoolean("stop_hunt", true)
        set(v) = prefs.edit().putBoolean("stop_hunt", v).apply()

    var neuralWeightsJson: String?
        get() = prefs.getString("nn_weights_v33", null)
        set(v) = prefs.edit().putString("nn_weights_v33", v).apply()

    var strategyProfilerJson: String?
        get() = prefs.getString("strat_profiler_v33", null)
        set(v) = prefs.edit().putString("strat_profiler_v33", v).apply()

    var lastStatusJson: String
        get() = prefs.getString("last_status_v33", "{}") ?: "{}"
        set(v) = prefs.edit().putString("last_status_v33", v).apply()

    var learningLogJson: String
        get() = prefs.getString("learning_log_v33", "[]") ?: "[]"
        set(v) = prefs.edit().putString("learning_log_v33", v).apply()

    fun appendLearningRecord(
        symbol: String,
        tf: String,
        direction: String,
        strategy: String,
        outcome: String,
        probBefore: Double,
        probAfter: Double
    ) {
        try {
            val arr = JSONArray(learningLogJson)
            val rec = JSONObject()
            val timeStr = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date())
            rec.put("time", timeStr)
            rec.put("symbol", symbol)
            rec.put("tf", tf)
            rec.put("dir", direction)
            rec.put("strat", strategy)
            rec.put("outcome", outcome)
            rec.put("before", (probBefore * 100.0))
            rec.put("after", (probAfter * 100.0))

            val newArr = JSONArray()
            newArr.put(rec)
            for (i in 0 until minOf(29, arr.length())) {
                newArr.put(arr.getJSONObject(i))
            }
            learningLogJson = newArr.toString()
        } catch (_: Exception) {
        }
    }
}
