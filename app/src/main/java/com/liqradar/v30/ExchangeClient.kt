package com.liqradar.v30

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Candle(
    val t: Long,
    val o: Double,
    val h: Double,
    val l: Double,
    val c: Double,
    val v: Double
)

object ExchangeClient {

    private fun tfToBybit(tf: String): String = when (tf) {
        "1m" -> "1"
        "5m" -> "5"
        "15m" -> "15"
        "30m" -> "30"
        "1h" -> "60"
        "4h" -> "240"
        else -> "60"
    }

    private fun httpGet(urlStr: String, timeoutMs: Int = 8500): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", "LiqRadarV30-Android/1.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { br ->
                return br.readText()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchBinanceCandles(sym: String, tf: String, limit: Int): List<Candle> {
        val raw = httpGet("https://fapi.binance.com/fapi/v1/klines?symbol=$sym&interval=$tf&limit=$limit")
        val arr = JSONArray(raw)
        val out = ArrayList<Candle>(arr.length())
        for (i in 0 until arr.length()) {
            val k = arr.getJSONArray(i)
            out.add(
                Candle(
                    t = k.getLong(0),
                    o = k.getString(1).toDouble(),
                    h = k.getString(2).toDouble(),
                    l = k.getString(3).toDouble(),
                    c = k.getString(4).toDouble(),
                    v = k.getString(5).toDouble()
                )
            )
        }
        if (out.isEmpty()) throw RuntimeException("Empty Binance klines")
        return out
    }

    private fun fetchBybitCandles(sym: String, tf: String, limit: Int): List<Candle> {
        val iv = tfToBybit(tf)
        val raw = httpGet("https://api.bybit.com/v5/market/kline?category=linear&symbol=$sym&interval=$iv&limit=$limit")
        val root = JSONObject(raw)
        val list = root.optJSONObject("result")?.optJSONArray("list")
            ?: throw RuntimeException("Empty Bybit klines")
        val out = ArrayList<Candle>(list.length())
        for (i in list.length() - 1 downTo 0) {
            val k = list.getJSONArray(i)
            out.add(
                Candle(
                    t = k.getString(0).toLong(),
                    o = k.getString(1).toDouble(),
                    h = k.getString(2).toDouble(),
                    l = k.getString(3).toDouble(),
                    c = k.getString(4).toDouble(),
                    v = k.getString(5).toDouble()
                )
            )
        }
        if (out.isEmpty()) throw RuntimeException("Empty Bybit list")
        return out
    }

    fun fetchCandles(sym: String, tf: String, limit: Int, primary: String): List<Candle> {
        return if (primary == "bybit") {
            try {
                fetchBybitCandles(sym, tf, limit)
            } catch (_: Exception) {
                fetchBinanceCandles(sym, tf, limit)
            }
        } else {
            try {
                fetchBinanceCandles(sym, tf, limit)
            } catch (_: Exception) {
                fetchBybitCandles(sym, tf, limit)
            }
        }
    }

    fun sendTelegram(token: String, chatId: String, htmlText: String): Pair<Boolean, String> {
        if (token.isBlank() || chatId.isBlank()) return false to "Не заповнено Token або Chat ID"
        val conn = (URL("https://api.telegram.org/bot$token/sendMessage").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 9000
            readTimeout = 9000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        }
        try {
            val body = "chat_id=${URLEncoder.encode(chatId, "UTF-8")}" +
                "&text=${URLEncoder.encode(htmlText, "UTF-8")}" +
                "&parse_mode=HTML&disable_web_page_preview=true"
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val resp = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            val j = JSONObject(resp)
            return if (j.optBoolean("ok", false)) {
                true to "Доставлено"
            } else {
                false to j.optString("description", "Telegram error")
            }
        } catch (e: Exception) {
            return false to (e.message ?: "Network error")
        } finally {
            conn.disconnect()
        }
    }
}
