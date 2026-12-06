package com.liqradar.v30

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

object PrefsStore {
    private const val PREF_NAME = "liqradar_v30_native_prefs"

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isBgEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("bg_enabled", true)
    fun setBgEnabled(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("bg_enabled", on).apply()

    fun getTgToken(ctx: Context): String = prefs(ctx).getString("tg_token", "") ?: ""
    fun getTgChatId(ctx: Context): String = prefs(ctx).getString("tg_chat_id", "") ?: ""
    fun isTgOnSignal(ctx: Context): Boolean = prefs(ctx).getBoolean("tg_on_signal", true)
    fun isTgOnClose(ctx: Context): Boolean = prefs(ctx).getBoolean("tg_on_close", true)
    fun isTgOnBtcCrash(ctx: Context): Boolean = prefs(ctx).getBoolean("tg_on_btc_crash", true)

    fun saveTg(ctx: Context, token: String, chatId: String, onSig: Boolean = true, onClose: Boolean = true, onCrash: Boolean = true) {
        prefs(ctx).edit()
            .putString("tg_token", token.trim())
            .putString("tg_chat_id", chatId.trim())
            .putBoolean("tg_on_signal", onSig)
            .putBoolean("tg_on_close", onClose)
            .putBoolean("tg_on_btc_crash", onCrash)
            .apply()
    }

    fun getTimeframe(ctx: Context): String = prefs(ctx).getString("tf", "1h") ?: "1h"
    fun setTimeframe(ctx: Context, tf: String) {
        val clean = if (tf in listOf("15m", "1h", "4h")) tf else "1h"
        prefs(ctx).edit().putString("tf", clean).apply()
    }

    fun getDeposit(ctx: Context): Double = prefs(ctx).getFloat("deposit", 1000f).toDouble()
    fun getRiskPct(ctx: Context): Double = prefs(ctx).getFloat("risk_pct", 1.0f).toDouble()
    fun getSlAtrMult(ctx: Context): Double = prefs(ctx).getFloat("sl_atr_mult", 2.5f).toDouble()
    fun getFeePct(ctx: Context): Double = prefs(ctx).getFloat("fee_pct", 0.09f).toDouble()
    fun getMaxLeverage(ctx: Context): Int = prefs(ctx).getInt("max_lev", 10)
    fun getBtcCorrThresh(ctx: Context): Double = prefs(ctx).getFloat("btc_corr_thresh", 0.55f).toDouble()
    fun isBtcShieldEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("btc_shield_enabled", true)
    fun isBtcAutoExitEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("btc_auto_exit", false)
    fun isNewsPauseEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean("news_pause", true)

    fun getProfilesJson(ctx: Context): String? = prefs(ctx).getString("profiles_json", null)
    fun getTrendEngineJson(ctx: Context): String? = prefs(ctx).getString("trend_engine_json", null)

    fun getOpenPositionsJson(ctx: Context): String = prefs(ctx).getString("open_positions_json", "[]") ?: "[]"
    fun saveOpenPositionsJson(ctx: Context, json: String) = prefs(ctx).edit().putString("open_positions_json", json).apply()

    fun getLastBarTimesJson(ctx: Context): String = prefs(ctx).getString("last_bar_times_json", "{}") ?: "{}"
    fun saveLastBarTimesJson(ctx: Context, json: String) = prefs(ctx).edit().putString("last_bar_times_json", json).apply()

    fun getLastStatus(ctx: Context): String = prefs(ctx).getString("last_status", "Очікування першого скану...") ?: ""
    fun setLastStatus(ctx: Context, s: String) = prefs(ctx).edit().putString("last_status", s).apply()

    fun getLastBtcCrashAlertTs(ctx: Context): Long = prefs(ctx).getLong("last_btc_crash_ts", 0L)
    fun setLastBtcCrashAlertTs(ctx: Context, ts: Long) = prefs(ctx).edit().putLong("last_btc_crash_ts", ts).apply()

    fun syncFromWebView(ctx: Context, tgJson: String?, brainJson: String?, riskJson: String?, tf: String?) {
        val ed = prefs(ctx).edit()
        try {
            if (!tgJson.isNullOrBlank()) {
                val j = JSONObject(tgJson)
                val tok = j.optString("token", "").trim()
                val cid = j.optString("chatId", "").trim()
                if (tok.isNotEmpty()) ed.putString("tg_token", tok)
                if (cid.isNotEmpty()) ed.putString("tg_chat_id", cid)
                if (j.has("onSignal")) ed.putBoolean("tg_on_signal", j.optBoolean("onSignal", true))
                if (j.has("onClose")) ed.putBoolean("tg_on_close", j.optBoolean("onClose", true))
                if (j.has("onBtcCrash")) ed.putBoolean("tg_on_btc_crash", j.optBoolean("onBtcCrash", true))
            }
        } catch (_: Exception) {}

        try {
            if (!brainJson.isNullOrBlank()) {
                val b = JSONObject(brainJson)
                if (b.has("coinProfiles")) ed.putString("profiles_json", b.getJSONObject("coinProfiles").toString())
                if (b.has("trendEngine")) ed.putString("trend_engine_json", b.getJSONObject("trendEngine").toString())
            }
        } catch (_: Exception) {}

        try {
            if (!riskJson.isNullOrBlank()) {
                val r = JSONObject(riskJson)
                if (r.has("deposit")) ed.putFloat("deposit", r.optDouble("deposit", 1000.0).toFloat())
                if (r.has("riskPct")) ed.putFloat("risk_pct", r.optDouble("riskPct", 1.0).toFloat())
                if (r.has("slAtrMult")) ed.putFloat("sl_atr_mult", r.optDouble("slAtrMult", 2.5).toFloat())
                if (r.has("feeRoundTripPct")) ed.putFloat("fee_pct", r.optDouble("feeRoundTripPct", 0.09).toFloat())
                if (r.has("maxLeverage")) ed.putInt("max_lev", r.optInt("maxLeverage", 10))
                if (r.has("btcCorrThresh")) ed.putFloat("btc_corr_thresh", r.optDouble("btcCorrThresh", 0.55).toFloat())
                if (r.has("btcShieldEnabled")) ed.putBoolean("btc_shield_enabled", r.optBoolean("btcShieldEnabled", true))
                if (r.has("btcAutoExit")) ed.putBoolean("btc_auto_exit", r.optBoolean("btcAutoExit", false))
                if (r.has("newsPause")) ed.putBoolean("news_pause", r.optBoolean("newsPause", true))
            }
        } catch (_: Exception) {}

        if (!tf.isNullOrBlank() && tf in listOf("15m", "1h", "4h")) {
            ed.putString("tf", tf)
        }
        ed.apply()
    }
}
