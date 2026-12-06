package com.liqradar.v30

import kotlin.math.abs
import kotlin.math.max

data class TradeSignal(
    val symbol: String,
    val timeframe: String, // "15m", "1h", "4h"
    val direction: String, // "LONG" or "SHORT"
    val strategy: StrategyType,
    val entryPrice: Double,
    val stopLoss: Double,
    val takeProfit1: Double,
    val takeProfit2: Double,
    val quantScore: Int,
    val neuralProb: Double,
    val htfSummary: String,
    val stratHistWinRate: Double,
    val features: DoubleArray,
    val exchangesOnline: Int,
    val timestampMs: Long
)

data class CandidateSetup(
    val strategy: StrategyType,
    val direction: String,
    val baseScore: Int
)

object QuantEngine {

    /**
     * Стартове глибоке навчання нейромережі та індивідуального профайлера стратегій
     * на 100 000+ історичних свічках (6 монет x [15m, 1h, 4h]).
     */
    fun pretrainOn100kCandles(
        nn: NeuralNet,
        profiler: StrategyProfiler,
        onProgress: (processedCandles: Int, targetCandles: Int, stageText: String) -> Unit
    ) {
        if (nn.pretrainCompleted && nn.totalCandlesAnalyzed >= 95_000) return

        // 6 монет * (10500 [15m] + 4500 [1h] + 1800 [4h]) = 100 800 свічок
        val plan = listOf(
            Pair("4h", 1800),
            Pair("1h", 4500),
            Pair("15m", 10500)
        )
        val totalTarget = ExchangeClient.WATCHLIST.size * plan.sumOf { it.second }
        var processed = 0

        for (symbol in ExchangeClient.WATCHLIST) {
            val loadedMap = mutableMapOf<String, List<Candle>>()

            // Завантажуємо 4h, 1h, 15m для цієї монети
            for ((tf, count) in plan) {
                onProgress(processed, totalTarget, "Завантаження $symbol ($tf)...")
                val klines = ExchangeClient.fetchDeepHistoryKlines(symbol, tf, count) { batchCount ->
                    processed += batchCount
                    onProgress(processed, totalTarget, "Навчання ШІ: $symbol $tf ($processed/$totalTarget)")
                }
                loadedMap[tf] = klines
            }

            val k4h = loadedMap["4h"] ?: emptyList()
            val k1h = loadedMap["1h"] ?: emptyList()
            val k15m = loadedMap["15m"] ?: emptyList()

            // Проганяємо бектест + Backpropagation для кожного таймфрейму з урахуванням старших ТФ
            trainSingleTfHistory(symbol, "4h", k4h, k4h, k4h, nn, profiler)
            trainSingleTfHistory(symbol, "1h", k1h, k1h, k4h, nn, profiler)
            trainSingleTfHistory(symbol, "15m", k15m, k1h, k4h, nn, profiler)
        }

        nn.totalCandlesAnalyzed = processed
        nn.pretrainCompleted = true
        onProgress(processed, totalTarget, "Готово! Навчено на $processed свічках")
    }

    private fun trainSingleTfHistory(
        symbol: String,
        tf: String,
        klines: List<Candle>,
        k1h: List<Candle>,
        k4h: List<Candle>,
        nn: NeuralNet,
        profiler: StrategyProfiler
    ) {
        if (klines.size < 60) return
        val tfCode = when (tf) { "15m" -> 0.0; "1h" -> 0.5; else -> 1.0 }
        var idx1h = 0
        var idx4h = 0

        // Крокуємо по історії, шукаємо реальні сетапи стратегій та перевіряємо їх на майбутніх свічках
        var i = 35
        while (i < klines.size - 10) {
            val curr = klines[i]
            while (idx1h + 1 < k1h.size && k1h[idx1h + 1].openTime <= curr.openTime) idx1h++
            while (idx4h + 1 < k4h.size && k4h[idx4h + 1].openTime <= curr.openTime) idx4h++

            val window = klines.subList(i - 30, i + 1)
            val atr = calcAtr(window, 14)
            if (atr <= 0.0) { i++; continue }

            val htf1hBias = if (idx1h >= 25) calcTrendBias(k1h.subList(idx1h - 25, idx1h + 1)) else 0.0
            val htf4hBias = if (idx4h >= 25) calcTrendBias(k4h.subList(idx4h - 25, idx4h + 1)) else 0.0

            val setups = detectCandidates(window, atr, 0.0, 0.0, htf1hBias, htf4hBias, true)
            if (setups.isNotEmpty()) {
                val rsi = calcRsi(window, 14)
                val poc = calcVolumeProfilePoc(window)
                val avgVol = window.dropLast(1).takeLast(20).map { it.volume }.average()
                val volRatio = if (avgVol > 0.0) curr.volume / avgVol else 1.0
                val deltaRatio = if (curr.volume > 0.0) ((2.0 * curr.takerBuyVol - curr.volume) / curr.volume) else 0.0

                for (setup in setups) {
                    val isLong = setup.direction == "LONG"
                    val slDist = atr * 1.15
                    val tpDist = slDist * 1.65
                    var hitTp = false
                    var hitSl = false

                    for (f in 1..8) {
                        val fut = klines[i + f]
                        if (isLong) {
                            if (fut.low <= curr.close - slDist) { hitSl = true; break }
                            if (fut.high >= curr.close + tpDist) { hitTp = true; break }
                        } else {
                            if (fut.high >= curr.close + slDist) { hitSl = true; break }
                            if (fut.low <= curr.close - tpDist) { hitTp = true; break }
                        }
                    }

                    if (hitTp || hitSl) {
                        val features = buildFeatureVector(
                            rsi = rsi,
                            deltaRatio = deltaRatio,
                            volRatio = volRatio,
                            obImbalance = 0.0,
                            spotSpread = 0.0,
                            funding = 0.0,
                            pocDistAtr = (curr.close - poc) / (atr * 3.0),
                            macroSent = 0.0,
                            directionSign = if (isLong) 1.0 else -1.0,
                            stratOrdinal = setup.strategy.ordinal / 3.0,
                            maxDiv = 0.0,
                            candleBodyAtr = (curr.close - curr.open) / atr,
                            tfCode = tfCode,
                            htf1hBias = htf1hBias,
                            htf4hBias = htf4hBias,
                            htfAlign = calcAlignment(setup.direction, tf, htf1hBias, htf4hBias)
                        )
                        nn.trainOnOutcome(features, if (hitTp) 1.0 else 0.0, lr = 0.008, countLive = false)
                        profiler.recordOutcome(symbol, tf, setup.strategy, hitTp)
                    }
                }
                i += 3 // Уникаємо дублювання сусідніх свічок одного й того ж руху
            } else {
                i++
            }
        }
    }

    /**
     * Мультитаймфреймовий аналіз монети (15m, 1h, 4h).
     * Для кожного таймфрейму підбирає найкращу індивідуальну стратегію для цієї монети,
     * суворо зважаючи на напрямок старших таймфреймів (HTF).
     */
    fun analyzeMultiTimeframe(
        snap: MultiExchangeMTFSnapshot,
        intel: MarketIntel,
        nn: NeuralNet,
        profiler: StrategyProfiler,
        stopHuntEnabled: Boolean
    ): List<TradeSignal> {
        val signals = mutableListOf<TradeSignal>()

        val bias1h = calcTrendBias(snap.klines1h)
        val bias4h = calcTrendBias(snap.klines4h)

        val tfMap = listOf(
            Triple("4h", snap.klines4h, 1.0),
            Triple("1h", snap.klines1h, 0.5),
            Triple("15m", snap.klines15m, 0.0)
        )

        for ((tf, klines, tfCode) in tfMap) {
            val sig = analyzeTimeframe(
                snap = snap,
                tf = tf,
                tfCode = tfCode,
                klines = klines,
                htf1hBias = bias1h,
                htf4hBias = bias4h,
                intel = intel,
                nn = nn,
                profiler = profiler,
                stopHuntEnabled = stopHuntEnabled
            )
            if (sig != null) signals.add(sig)
        }
        return signals
    }

    private fun analyzeTimeframe(
        snap: MultiExchangeMTFSnapshot,
        tf: String,
        tfCode: Double,
        klines: List<Candle>,
        htf1hBias: Double,
        htf4hBias: Double,
        intel: MarketIntel,
        nn: NeuralNet,
        profiler: StrategyProfiler,
        stopHuntEnabled: Boolean
    ): TradeSignal? {
        if (klines.size < 30) return null
        val curr = klines.last()
        val atr = calcAtr(klines, 14)
        if (atr <= 0.0) return null

        val rsi = calcRsi(klines, 14)
        val poc = calcVolumeProfilePoc(klines.takeLast(30))
        val avgVol = klines.takeLast(21).dropLast(1).map { it.volume }.average()
        val volRatio = if (avgVol > 0.0) curr.volume / avgVol else 1.0
        val deltaRatio = if (curr.volume > 0.0) ((2.0 * curr.takerBuyVol - curr.volume) / curr.volume) else 0.0

        val candidates = detectCandidates(
            window = klines.takeLast(31),
            atr = atr,
            obImbalance = snap.orderbookImbalance,
            spotSpread = snap.spotFuturesSpreadPct,
            htf1hBias = htf1hBias,
            htf4hBias = htf4hBias,
            stopHuntEnabled = stopHuntEnabled
        )
        if (candidates.isEmpty()) return null

        // Індивідуальний вибір найкращої стратегії саме для цієї монети і цього ТФ
        val bestCandidate = candidates.maxByOrNull { cand ->
            val st = profiler.getStat(snap.symbol, tf, cand.strategy)
            val rankBonus = when (profiler.getStrategyRank(snap.symbol, tf, cand.strategy)) {
                1 -> 15.0
                2 -> 6.0
                else -> -8.0
            }
            cand.baseScore + rankBonus + (st.winRate - 50.0) * 0.4
        } ?: return null

        // Перевіряємо індивідуальний рейтинг: пропускаємо тільки Топ-1 або Топ-2 стратегію для цієї монети на цьому ТФ
        val rank = profiler.getStrategyRank(snap.symbol, tf, bestCandidate.strategy)
        val stratStat = profiler.getStat(snap.symbol, tf, bestCandidate.strategy)
        if (rank > 2 && stratStat.total >= 10) return null

        val direction = bestCandidate.direction

        // Суворий контроль старших таймфреймів (HTF Alignment)
        val htfAlign = calcAlignment(direction, tf, htf1hBias, htf4hBias)
        // Якщо торгуємо проти сильного старшого тренду — дозволяємо ТІЛЬКИ Stop-Hunt Sweep, усе інше блокуємо
        if (htfAlign < -0.35 && bestCandidate.strategy != StrategyType.STOP_HUNT) {
            return null
        }

        // Фоновий FUD Veto
        if (direction == "LONG" && intel.fudRiskScore > 0.65) return null

        val features = buildFeatureVector(
            rsi = rsi,
            deltaRatio = deltaRatio,
            volRatio = volRatio,
            obImbalance = snap.orderbookImbalance,
            spotSpread = snap.spotFuturesSpreadPct,
            funding = snap.fundingRate,
            pocDistAtr = (curr.close - poc) / (atr * 3.0),
            macroSent = intel.macroSentiment,
            directionSign = if (direction == "LONG") 1.0 else -1.0,
            stratOrdinal = bestCandidate.strategy.ordinal / 3.0,
            maxDiv = snap.maxDivergencePct,
            candleBodyAtr = (curr.close - curr.open) / atr,
            tfCode = tfCode,
            htf1hBias = htf1hBias,
            htf4hBias = htf4hBias,
            htfAlign = htfAlign
        )

        val nnProb = nn.predict(features)
        // Вищий поріг для контртренду, стандартний (58%) для угод по старшому тренду
        val minProb = if (htfAlign < 0.0) 0.68 else 0.58
        if (nnProb < minProb) return null

        var finalScore = bestCandidate.baseScore
        if (htfAlign > 0.35) finalScore += 8
        if (rank == 1) finalScore += 6
        if (snap.exchangesOnline >= 3) finalScore += 4
        if (direction == "LONG" && snap.fundingRate < -0.0002) finalScore += 4
        if (direction == "SHORT" && snap.fundingRate > 0.0003) finalScore += 4

        val entry = snap.consensusPrice
        val slDist = atr * 1.15
        val sl = if (direction == "LONG") entry - slDist else entry + slDist
        val tp1 = if (direction == "LONG") entry + slDist * 1.65 else entry - slDist * 1.65
        val tp2 = if (direction == "LONG") entry + slDist * 3.0 else entry - slDist * 3.0

        val b1Str = if (htf1hBias > 0.15) "1H:BULL" else if (htf1hBias < -0.15) "1H:BEAR" else "1H:FLAT"
        val b4Str = if (htf4hBias > 0.15) "4H:BULL" else if (htf4hBias < -0.15) "4H:BEAR" else "4H:FLAT"

        return TradeSignal(
            symbol = snap.symbol,
            timeframe = tf,
            direction = direction,
            strategy = bestCandidate.strategy,
            entryPrice = entry,
            stopLoss = sl,
            takeProfit1 = tp1,
            takeProfit2 = tp2,
            quantScore = finalScore.coerceAtMost(99),
            neuralProb = nnProb,
            htfSummary = "$b1Str | $b4Str",
            stratHistWinRate = stratStat.winRate,
            features = features,
            exchangesOnline = snap.exchangesOnline,
            timestampMs = System.currentTimeMillis()
        )
    }

    private fun detectCandidates(
        window: List<Candle>,
        atr: Double,
        obImbalance: Double,
        spotSpread: Double,
        htf1hBias: Double,
        htf4hBias: Double,
        stopHuntEnabled: Boolean
    ): List<CandidateSetup> {
        val list = mutableListOf<CandidateSetup>()
        val curr = window.last()
        val avgVol = window.dropLast(1).takeLast(20).map { it.volume }.average()
        val volRatio = if (avgVol > 0.0) curr.volume / avgVol else 1.0
        val deltaRatio = if (curr.volume > 0.0) ((2.0 * curr.takerBuyVol - curr.volume) / curr.volume) else 0.0
        val rsi = calcRsi(window, 14)
        val poc = calcVolumeProfilePoc(window)
        val ema20 = calcEma(window.map { it.close }, 20)

        val recentLow = window.dropLast(1).takeLast(15).minOf { it.low }
        val recentHigh = window.dropLast(1).takeLast(15).maxOf { it.high }

        // 1. Stop-Hunt Sweep (збір ліквідності + викуп)
        if (stopHuntEnabled) {
            if (curr.low < recentLow && curr.close > recentLow && volRatio > 1.35 && deltaRatio > 0.08) {
                list.add(CandidateSetup(StrategyType.STOP_HUNT, "LONG", 84))
            }
            if (curr.high > recentHigh && curr.close < recentHigh && volRatio > 1.35 && deltaRatio < -0.08) {
                list.add(CandidateSetup(StrategyType.STOP_HUNT, "SHORT", 84))
            }
        }

        // 2. Volume Profile POC + Orderflow
        if (abs(curr.close - poc) / curr.close < 0.0045 && deltaRatio > 0.14 && obImbalance >= -0.05 && rsi < 58.0) {
            list.add(CandidateSetup(StrategyType.POC_ORDERFLOW, "LONG", 78))
        }
        if (abs(curr.close - poc) / curr.close < 0.0045 && deltaRatio < -0.14 && obImbalance <= 0.05 && rsi > 42.0) {
            list.add(CandidateSetup(StrategyType.POC_ORDERFLOW, "SHORT", 78))
        }

        // 3. Impulse Breakout
        if (curr.close > recentHigh && volRatio > 1.55 && deltaRatio > 0.20 && spotSpread > -0.06) {
            list.add(CandidateSetup(StrategyType.IMPULSE_BREAKOUT, "LONG", 76))
        }
        if (curr.close < recentLow && volRatio > 1.55 && deltaRatio < -0.20 && spotSpread < 0.06) {
            list.add(CandidateSetup(StrategyType.IMPULSE_BREAKOUT, "SHORT", 76))
        }

        // 4. MTF Trend Pullback (відкат до EMA20 строго по старшому тренду)
        if (htf4hBias > 0.2 && htf1hBias > 0.1 && curr.low <= ema20 && curr.close > ema20 && deltaRatio > 0.05 && rsi in 40.0..60.0) {
            list.add(CandidateSetup(StrategyType.MTF_PULLBACK, "LONG", 82))
        }
        if (htf4hBias < -0.2 && htf1hBias < -0.1 && curr.high >= ema20 && curr.close < ema20 && deltaRatio < -0.05 && rsi in 40.0..60.0) {
            list.add(CandidateSetup(StrategyType.MTF_PULLBACK, "SHORT", 82))
        }

        return list
    }

    fun calcTrendBias(klines: List<Candle>): Double {
        if (klines.size < 25) return 0.0
        val closes = klines.map { it.close }
        val ema9 = calcEma(closes, 9)
        val ema21 = calcEma(closes, 21)
        val price = closes.last()
        val atr = calcAtr(klines, 14)
        if (atr <= 0.0) return 0.0
        val emaDiff = (ema9 - ema21) / (atr * 1.5)
        val pricePos = (price - ema21) / (atr * 2.0)
        return (emaDiff * 0.6 + pricePos * 0.4).coerceIn(-1.0, 1.0)
    }

    private fun calcAlignment(direction: String, tf: String, bias1h: Double, bias4h: Double): Double {
        val dirSign = if (direction == "LONG") 1.0 else -1.0
        return when (tf) {
            "15m" -> dirSign * (bias1h * 0.45 + bias4h * 0.55)
            "1h" -> dirSign * bias4h
            else -> dirSign * bias4h
        }.coerceIn(-1.0, 1.0)
    }

    private fun buildFeatureVector(
        rsi: Double,
        deltaRatio: Double,
        volRatio: Double,
        obImbalance: Double,
        spotSpread: Double,
        funding: Double,
        pocDistAtr: Double,
        macroSent: Double,
        directionSign: Double,
        stratOrdinal: Double,
        maxDiv: Double,
        candleBodyAtr: Double,
        tfCode: Double,
        htf1hBias: Double,
        htf4hBias: Double,
        htfAlign: Double
    ): DoubleArray {
        return doubleArrayOf(
            ((rsi - 50.0) / 50.0).coerceIn(-1.0, 1.0),
            deltaRatio.coerceIn(-1.0, 1.0),
            ((volRatio - 1.0) / 3.0).coerceIn(-1.0, 1.0),
            obImbalance.coerceIn(-1.0, 1.0),
            (spotSpread * 10.0).coerceIn(-1.0, 1.0),
            (funding * 1000.0).coerceIn(-1.0, 1.0),
            pocDistAtr.coerceIn(-1.0, 1.0),
            macroSent.coerceIn(-1.0, 1.0),
            directionSign,
            stratOrdinal,
            (maxDiv * 5.0).coerceIn(0.0, 1.0),
            candleBodyAtr.coerceIn(-1.0, 1.0),
            tfCode,
            htf1hBias.coerceIn(-1.0, 1.0),
            htf4hBias.coerceIn(-1.0, 1.0),
            htfAlign.coerceIn(-1.0, 1.0)
        )
    }

    private fun calcEma(values: List<Double>, period: Int): Double {
        if (values.isEmpty()) return 0.0
        val k = 2.0 / (period + 1.0)
        var ema = values.first()
        for (i in 1 until values.size) {
            ema = values[i] * k + ema * (1.0 - k)
        }
        return ema
    }

    private fun calcAtr(klines: List<Candle>, period: Int): Double {
        if (klines.size <= period) return 0.0
        var sum = 0.0
        for (i in klines.size - period until klines.size) {
            val c = klines[i]
            val p = klines[i - 1]
            val tr = max(c.high - c.low, max(abs(c.high - p.close), abs(c.low - p.close)))
            sum += tr
        }
        return sum / period
    }

    private fun calcRsi(klines: List<Candle>, period: Int): Double {
        if (klines.size <= period) return 50.0
        var gains = 0.0
        var losses = 0.0
        for (i in klines.size - period until klines.size) {
            val diff = klines[i].close - klines[i - 1].close
            if (diff > 0) gains += diff else losses -= diff
        }
        if (losses == 0.0) return 100.0
        val rs = gains / losses
        return 100.0 - (100.0 / (1.0 + rs))
    }

    private fun calcVolumeProfilePoc(klines: List<Candle>): Double {
        val minP = klines.minOf { it.low }
        val maxP = klines.maxOf { it.high }
        if (maxP <= minP) return klines.last().close
        val bins = 20
        val step = (maxP - minP) / bins
        val volBins = DoubleArray(bins)
        for (c in klines) {
            val mid = (c.high + c.low + c.close) / 3.0
            val idx = ((mid - minP) / step).toInt().coerceIn(0, bins - 1)
            volBins[idx] += c.volume
        }
        var bestIdx = 0
        for (i in 1 until bins) {
            if (volBins[i] > volBins[bestIdx]) bestIdx = i
        }
        return minP + (bestIdx + 0.5) * step
    }
}
