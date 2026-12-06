package com.liqradar.v30

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class MarketIntel(
    val fearGreedIndex: Int,
    val macroSentiment: Double,   // -1.0 .. +1.0
    val fudRiskScore: Double,     // 0.0 .. 1.0
    val pumpHypeScore: Double,    // 0.0 .. 1.0
    val lastUpdatedMs: Long
)

object NewsSentimentEngine {
    private var cachedIntel = MarketIntel(50, 0.0, 0.0, 0.0, 0L)

    private val negativeTriggers = listOf(
        "hack", "exploit", "stolen", "sec ", "lawsuit", "ban", "delist",
        "insolvency", "bankrupt", "crash", "liquidation", "rug", "fraud", "fud"
    )
    private val positiveTriggers = listOf(
        "etf", "approved", "partnership", "adoption", "listing", "upgrade",
        "institutional", "inflow", "bullish", "breakout", "record high", "buyback"
    )

    fun getIntel(): MarketIntel {
        val now = System.currentTimeMillis()
        if (now - cachedIntel.lastUpdatedMs < 10 * 60 * 1000L && cachedIntel.lastUpdatedMs != 0L) {
            return cachedIntel
        }
        val fng = fetchFearAndGreed()
        val (fud, hype) = fetchSilentNewsScores()
        val fngNorm = (fng - 50.0) / 50.0
        val newsNet = (hype - fud).coerceIn(-1.0, 1.0)
        val combined = (fngNorm * 0.45 + newsNet * 0.55).coerceIn(-1.0, 1.0)

        cachedIntel = MarketIntel(fng, combined, fud, hype, now)
        return cachedIntel
    }

    private fun fetchFearAndGreed(): Int {
        return try {
            val text = httpGet("https://api.alternative.me/fng/?limit=1") ?: return 50
            val data = JSONObject(text).getJSONArray("data").getJSONObject(0)
            data.optString("value", "50").toIntOrNull() ?: 50
        } catch (_: Exception) {
            50
        }
    }

    private fun fetchSilentNewsScores(): Pair<Double, Double> {
        return try {
            val text = httpGet("https://min-api.cryptocompare.com/data/v2/news/?lang=EN") ?: return Pair(0.0, 0.0)
            val arr = JSONObject(text).optJSONArray("Data") ?: return Pair(0.0, 0.0)
            val limit = minOf(25, arr.length())
            var negHits = 0
            var posHits = 0
            for (i in 0 until limit) {
                val item = arr.getJSONObject(i)
                val title = (item.optString("title", "") + " " + item.optString("tags", "")).lowercase()
                if (negativeTriggers.any { title.contains(it) }) negHits++
                if (positiveTriggers.any { title.contains(it) }) posHits++
            }
            val fud = (negHits.toDouble() / 6.0).coerceIn(0.0, 1.0)
            val hype = (posHits.toDouble() / 6.0).coerceIn(0.0, 1.0)
            Pair(fud, hype)
        } catch (_: Exception) {
            Pair(0.0, 0.0)
        }
    }

    private fun httpGet(urlStr: String): String? {
        return try {
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 6000
            conn.readTimeout = 6000
            conn.setRequestProperty("User-Agent", "LiqRadarPro/32")
            if (conn.responseCode == 200) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (_: Exception) {
            null
        }
    }
}
