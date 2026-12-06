package com.liqradar.v30

import android.content.Context

class PrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences("liqradar_v32_prefs", Context.MODE_PRIVATE)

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
        get() = prefs.getString("nn_weights_v32", null)
        set(v) = prefs.edit().putString("nn_weights_v32", v).apply()

    var strategyProfilerJson: String?
        get() = prefs.getString("strat_profiler_v32", null)
        set(v) = prefs.edit().putString("strat_profiler_v32", v).apply()

    var lastStatusJson: String
        get() = prefs.getString("last_status_v32", "{}") ?: "{}"
        set(v) = prefs.edit().putString("last_status_v32", v).apply()
}
