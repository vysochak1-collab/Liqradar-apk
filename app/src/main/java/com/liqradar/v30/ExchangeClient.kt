package com.liqradar.v30

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Candle(
    val openTime: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val takerBuyVol: Double
)

data class MultiExchangeMTFSnapshot(
    val symbol: String,
    val binanceFuturesPrice: Double,
    val binanceSpotPrice: Double,
    val consensusPrice: Double,
    val maxDivergencePct: Double,
    val spotFuturesSpreadPct: Double,
    val fundingRate: Double,
    val openInterest: Double,
    val orderbookImbalance: Double,
    val klines15m: List<Candle>,
    val klines1h: List<Candle>,
    val klines4h: List<Candle>,
    val exchangesOnline: Int
)

object ExchangeClient {

    val WATCHLIST = listOf("BTCUSDT", "ETHUSDT", "SOLUSDT", "XRPUSDT", "ZECUSDT", "HBARUSDT")
    val TIMEFRAMES = listOf("15m", "1h", "4h")

    fun fetchMTFSnapshot(symbol: String): MultiExchangeMTFSnapshot? {
        val k15 = fetchBinanceKlines(symbol, "15m", 65)
        val k1h = fetchBinanceKlines(symbol, "1h", 65)
        val k4h = fetchBinanceKlines(symbol, "4h", 65)
        if (k15.size < 30 || k1h.size < 30 || k4h.size < 30) return null

        val binanceFut = fetchBinanceFuturesPrice(symbol) ?: k15.last().close
        val binanceSpot = fetchBinanceSpotPrice(symbol) ?: binanceFut
        val bybit = fetchBybitPrice(symbol)
        val okx = fetchOkxPrice(symbol)
        val bitget = fetchBitgetPrice(symbol)
        val kucoin = fetchKucoinPrice(symbol)
        val gate = fetchGatePrice(symbol)

        val validPrices = listOfNotNull(binanceFut, bybit, okx, bitget, kucoin, gate).filter { it > 0.0 }
        val consensus = if (validPrices.isNotEmpty()) validPrices.average() else binanceFut
        val maxDiv = if (validPrices.size >= 2 && consensus > 0.0) {
            ((validPrices.max() - validPrices.min()) / consensus) * 100.0
        } else 0.0

        val spotSpread = if (binanceSpot > 0.0) ((binanceFut - binanceSpot) / binanceSpot) * 100.0 else 0.0
        val funding = fetchBinanceFunding(symbol)
        val oi = fetchBinanceOI(symbol)
        val obImbalance = fetchBinanceOrderbookImbalance(symbol)

        return MultiExchangeMTFSnapshot(
            symbol = symbol,
            binanceFuturesPrice = binanceFut,
            binanceSpotPrice = binanceSpot,
            consensusPrice = consensus,
            maxDivergencePct = maxDiv,
            spotFuturesSpreadPct = spotSpread,
            fundingRate = funding,
            openInterest = oi,
            orderbookImbalance = obImbalance,
            klines15m = k15,
            klines1h = k1h,
            klines4h = k4h,
            exchangesOnline = validPrices.size
        )
    }

    fun fetchDeepHistoryKlines(
        symbol: String,
        interval: String,
        targetCount: Int,
        onBatchLoaded: (Int) -> Unit = {}
    ): List<Candle> {
        val result = ArrayList<Candle>(targetCount)
        var endTime: Long? = null
        var remaining = targetCount

        while (remaining > 0) {
            val batchSize = minOf(1500, remaining)
            val batch = fetchBinanceKlines(symbol, interval, batchSize, endTime)
            if (batch.isEmpty()) break

            result.addAll(0, batch)
            onBatchLoaded(batch.size)
            remaining -= batch.size
            if (batch.size < batchSize) break

            endTime = batch.first().openTime - 1L
            try { Thread.sleep(100) } catch (_: Exception) {}
        }
        return result
    }

    fun fetchBinanceKlines(
        symbol: String,
        interval: String = "15m",
        limit: Int = 100,
        endTime: Long? = null
    ): List<Candle> {
        val endParam = if (endTime != null) "&endTime=$endTime" else ""
        val url = "https://fapi.binance.com/fapi/v1/klines?symbol=$symbol&interval=$interval&limit=$limit$endParam"
        val txt = httpGet(url) ?: return emptyList()
        return try {
            val arr = JSONArray(txt)
            val list = ArrayList<Candle>(arr.length())
            for (i in 0 until arr.length()) {
                val c = arr.getJSONArray(i)
                list.add(
                    Candle(
                        openTime = c.getLong(0),
                        open = c.getDouble(1),
                        high = c.getDouble(2),
                        low = c.getDouble(3),
                        close = c.getDouble(4),
                        volume = c.getDouble(5),
                        takerBuyVol = c.getDouble(9)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchBinanceFuturesPrice(symbol: String): Double? {
        val txt = httpGet("https://fapi.binance.com/fapi/v1/ticker/price?symbol=$symbol") ?: return null
        return try { JSONObject(txt).optDouble("price", 0.0).takeIf { it > 0.0 } } catch (_: Exception) { null }
    }

    private fun fetchBinanceSpotPrice(symbol: String): Double? {
        val txt = httpGet("https://api.binance.com/api/v3/ticker/price?symbol=$symbol") ?: return null
        return try { JSONObject(txt).optDouble("price", 0.0).takeIf { it > 0.0 } } catch (_: Exception) { null }
    }

    private fun fetchBybitPrice(symbol: String): Double? {
        val txt = httpGet("https://api.bybit.com/v5/market/tickers?category=linear&symbol=$symbol") ?: return null
        return try {
            val list = JSONObject(txt).getJSONObject("result").getJSONArray("list")
            if (list.length() > 0) list.getJSONObject(0).optString("lastPrice", "0").toDoubleOrNull() else null
        } catch (_: Exception) { null }
    }

    private fun fetchOkxPrice(symbol: String): Double? {
        val base = symbol.removeSuffix("USDT")
        val txt = httpGet("https://www.okx.com/api/v5/market/ticker?instId=$base-USDT-SWAP") ?: return null
        return try {
            val data = JSONObject(txt).getJSONArray("data")
            if (data.length() > 0) data.getJSONObject(0).optString("last", "0").toDoubleOrNull() else null
        } catch (_: Exception) { null }
    }

    private fun fetchBitgetPrice(symbol: String): Double? {
        val txt = httpGet("https://api.bitget.com/api/v2/mix/market/ticker?productType=USDT-FUTURES&symbol=$symbol") ?: return null
        return try {
            val data = JSONObject(txt).getJSONArray("data")
            if (data.length() > 0) data.getJSONObject(0).optString("lastPr", "0").toDoubleOrNull() else null
        } catch (_: Exception) { null }
    }

    private fun fetchKucoinPrice(symbol: String): Double? {
        val base = symbol.removeSuffix("USDT")
        val txt = httpGet("https://api.kucoin.com/api/v1/market/orderbook/level1?symbol=$base-USDT") ?: return null
        return try {
            JSONObject(txt).getJSONObject("data").optString("price", "0").toDoubleOrNull()
        } catch (_: Exception) { null }
    }

    private fun fetchGatePrice(symbol: String): Double? {
        val base = symbol.removeSuffix("USDT")
        val txt = httpGet("https://api.gateio.ws/api/v4/futures/usdt/tickers?contract=${base}_USDT") ?: return null
        return try {
            val arr = JSONArray(txt)
            if (arr.length() > 0) arr.getJSONObject(0).optString("last", "0").toDoubleOrNull() else null
        } catch (_: Exception) { null }
    }

    private fun fetchBinanceFunding(symbol: String): Double {
        val txt = httpGet("https://fapi.binance.com/fapi/v1/premiumIndex?symbol=$symbol") ?: return 0.0
        return try { JSONObject(txt).optString("lastFundingRate", "0").toDoubleOrNull() ?: 0.0 } catch (_: Exception) { 0.0 }
    }

    private fun fetchBinanceOI(symbol: String): Double {
        val txt = httpGet("https://fapi.binance.com/fapi/v1/openInterest?symbol=$symbol") ?: return 0.0
        return try { JSONObject(txt).optString("openInterest", "0").toDoubleOrNull() ?: 0.0 } catch (_: Exception) { 0.0 }
    }

    private fun fetchBinanceOrderbookImbalance(symbol: String): Double {
        val txt = httpGet("https://fapi.binance.com/fapi/v1/depth?symbol=$symbol&limit=20") ?: return 0.0
        return try {
            val obj = JSONObject(txt)
            val bids = obj.getJSONArray("bids")
            val asks = obj.getJSONArray("asks")
            var bidSum = 0.0
            var askSum = 0.0
            for (i in 0 until bids.length()) bidSum += bids.getJSONArray(i).getDouble(1)
            for (i in 0 until asks.length()) askSum += asks.getJSONArray(i).getDouble(1)
            val total = bidSum + askSum
            if (total > 0.0) ((bidSum - askSum) / total).coerceIn(-1.0, 1.0) else 0.0
        } catch (_: Exception) { 0.0 }
    }

    fun sendTelegram(token: String, chatId: String, message: String): Boolean {
        if (token.isBlank() || chatId.isBlank()) return false
        return try {
            val encoded = java.net.URLEncoder.encode(message, "UTF-8")
            val url = "https://api.telegram.org/bot$token/sendMessage?chat_id=$chatId&text=$encoded&parse_mode=HTML"
            httpGet(url) != null
        } catch (_: Exception) {
            false
        }
    }

    private fun httpGet(urlStr: String): String? {
        return try {
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 4500
            conn.readTimeout = 4500
            conn.setRequestProperty("User-Agent", "LiqRadarPro/31")
            if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else null
        } catch (_: Exception) {
            null
        }
    }
}
