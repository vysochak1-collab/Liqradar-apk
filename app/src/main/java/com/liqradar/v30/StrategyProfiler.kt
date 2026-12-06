package com.liqradar.v30

import org.json.JSONObject

enum class StrategyType(val displayName: String) {
    STOP_HUNT("Stop-Hunt Sweep"),
    POC_ORDERFLOW("VP POC + Orderflow"),
    IMPULSE_BREAKOUT("Impulse Breakout"),
    MTF_PULLBACK("MTF Trend Pullback")
}

data class StratStat(
    var wins: Int = 0,
    var losses: Int = 0
) {
    val total: Int get() = wins + losses
    val winRate: Double get() = if (total == 0) 50.0 else (wins.toDouble() / total.toDouble()) * 100.0
    // Expectancy with ~1.65 R:R
    val score: Double get() = if (total < 3) 0.0 else (winRate / 100.0) * 1.65 - (1.0 - winRate / 100.0)
}

/**
 * Індивідуальний профайлер стратегій для кожної пари (Монета + Таймфрейм).
 * Заповнюється під час стартового навчання на 100 000 свічках і постійно
 * оновлюється на реальних результатах (TP/SL).
 */
class StrategyProfiler {
    // key = "BTCUSDT|15m|STOP_HUNT"
    private val stats = mutableMapOf<String, StratStat>()

    private fun key(symbol: String, tf: String, strat: StrategyType) = "$symbol|$tf|${strat.name}"

    fun recordOutcome(symbol: String, tf: String, strat: StrategyType, isWin: Boolean) {
        val k = key(symbol, tf, strat)
        val st = stats.getOrPut(k) { StratStat() }
        if (isWin) st.wins++ else st.losses++
    }

    fun getStat(symbol: String, tf: String, strat: StrategyType): StratStat {
        return stats[key(symbol, tf, strat)] ?: StratStat()
    }

    /**
     * Повертає найкращу стратегію індивідуально для конкретної монети та таймфрейму.
     */
    fun getBestStrategy(symbol: String, tf: String): Pair<StrategyType, StratStat> {
        var bestType = StrategyType.STOP_HUNT
        var bestStat = getStat(symbol, tf, bestType)
        for (st in StrategyType.values()) {
            val cur = getStat(symbol, tf, st)
            if (cur.score > bestStat.score || (cur.score == bestStat.score && cur.winRate > bestStat.winRate)) {
                bestType = st
                bestStat = cur
            }
        }
        return Pair(bestType, bestStat)
    }

    /**
     * Повертає рейтинг стратегії (1 = найкраща для цієї монети і ТФ, 2 = друга, і т.д.)
     */
    fun getStrategyRank(symbol: String, tf: String, strat: StrategyType): Int {
        val sorted = StrategyType.values().sortedByDescending { getStat(symbol, tf, it).score }
        return sorted.indexOf(strat) + 1
    }

    fun serialize(): String {
        val root = JSONObject()
        for ((k, v) in stats) {
            val item = JSONObject()
            item.put("w", v.wins)
            item.put("l", v.losses)
            root.put(k, item)
        }
        return root.toString()
    }

    fun deserialize(jsonStr: String?) {
        if (jsonStr.isNullOrBlank()) return
        try {
            val root = JSONObject(jsonStr)
            stats.clear()
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val item = root.getJSONObject(k)
                stats[k] = StratStat(item.optInt("w", 0), item.optInt("l", 0))
            }
        } catch (_: Exception) {
        }
    }
}
