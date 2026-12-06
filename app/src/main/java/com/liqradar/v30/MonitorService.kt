package com.liqradar.v30

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

class MonitorService : Service() {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var prefs: PrefsStore
    private val nn = NeuralNet()
    private val profiler = StrategyProfiler()
    private val activeSignals = mutableMapOf<String, TradeSignal>()
    private val lastAlertTime = mutableMapOf<String, Long>()

    @Volatile
    private var pretrainStageText = "Ініціалізація Adam Deep Neural..."
    @Volatile
    private var pretrainPct = 0

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsStore(this)
        nn.deserialize(prefs.neuralWeightsJson)
        profiler.deserialize(prefs.strategyProfilerJson)
        createChannels()
        startForeground(1, buildNotification("LiqRadar v33 Pro", "4 біржі + Adam ШІ активні"))
        startLoop()
    }

    private fun startLoop() {
        scope.launch {
            // 1. Початкове навчання на 85 000 свічках (завершується на 100% і зберігається)
            if (!nn.pretrainCompleted) {
                QuantEngine.pretrainOn85kCandles(nn, profiler) { done, pct, stage ->
                    pretrainStageText = stage
                    pretrainPct = pct
                    publishPretrainStatus(done)
                }
                prefs.neuralWeightsJson = nn.serialize()
                prefs.strategyProfilerJson = profiler.serialize()
            } else {
                pretrainPct = 100
                pretrainStageText = "Готово! Навчено на ${nn.totalCandlesAnalyzed} свічках + Live-навчання активне"
            }

            // 2. Основний цикл 24/7: 15m, 1h, 4h по 6 монетах з 4 бірж
            while (isActive) {
                try {
                    val intel = NewsSentimentEngine.getIntel()
                    val statusCoins = JSONArray()
                    val activeSignalsJson = JSONArray()

                    for (symbol in ExchangeClient.WATCHLIST) {
                        val snap = ExchangeClient.fetchMTFSnapshot(symbol) ?: continue

                        // Перевірка відкритих сигналів -> РЕАЛЬНЕ НАВЧАННЯ НА ПОМИЛКАХ (TP/SL)
                        for (tf in ExchangeClient.TIMEFRAMES) {
                            val sigKey = "$symbol|$tf"
                            val openSig = activeSignals[sigKey]
                            if (openSig != null) {
                                val hitTp = (openSig.direction == "LONG" && snap.consensusPrice >= openSig.takeProfit1) ||
                                        (openSig.direction == "SHORT" && snap.consensusPrice <= openSig.takeProfit1)
                                val hitSl = (openSig.direction == "LONG" && snap.consensusPrice <= openSig.stopLoss) ||
                                        (openSig.direction == "SHORT" && snap.consensusPrice >= openSig.stopLoss)

                                if (hitTp || hitSl) {
                                    val probBefore = nn.predict(openSig.features)
                                    nn.trainOnOutcome(openSig.features, if (hitTp) 1.0 else 0.0, lr = 0.004, countLive = true)
                                    val probAfter = nn.predict(openSig.features)

                                    profiler.recordOutcome(symbol, tf, openSig.strategy, hitTp)
                                    prefs.neuralWeightsJson = nn.serialize()
                                    prefs.strategyProfilerJson = profiler.serialize()
                                    prefs.appendLearningRecord(
                                        symbol = symbol,
                                        tf = tf,
                                        direction = openSig.direction,
                                        strategy = openSig.strategy.displayName,
                                        outcome = if (hitTp) "TP WIN" else "SL LOSS",
                                        probBefore = probBefore,
                                        probAfter = probAfter
                                    )
                                    activeSignals.remove(sigKey)

                                    val resText = if (hitTp) "TP WIN (ШІ закріпив патерн)" else "SL LOSS (ШІ скоригував ваги Adam)"
                                    notifySignal("${openSig.symbol} [$tf] ${openSig.direction}", resText)
                                }
                            }
                        }

                        // Пошук нових сигналів (15m, 1h, 4h)
                        val newSignals = QuantEngine.analyzeMultiTimeframe(
                            snap, intel, nn, profiler, prefs.stopHuntEnabled
                        )

                        for (sig in newSignals) {
                            val sigKey = "${sig.symbol}|${sig.timeframe}"
                            if (!activeSignals.containsKey(sigKey)) {
                                val lastTime = lastAlertTime[sigKey] ?: 0L
                                val cooldownMs = when (sig.timeframe) {
                                    "15m" -> 15 * 60 * 1000L
                                    "1h" -> 45 * 60 * 1000L
                                    else -> 120 * 60 * 1000L
                                }
                                if (System.currentTimeMillis() - lastTime > cooldownMs) {
                                    activeSignals[sigKey] = sig
                                    lastAlertTime[sigKey] = System.currentTimeMillis()

                                    val msg = "<b>${sig.symbol} [${sig.timeframe}] ${sig.direction}</b>\n" +
                                            "Топ-стратегія: ${sig.strategy.displayName} (WR ${"%.0f".format(sig.stratHistWinRate)}%)\n" +
                                            "Старші ТФ: ${sig.htfSummary}\n" +
                                            "Вхід: ${"%.4f".format(sig.entryPrice)} (${sig.exchangesOnline}/4 біржі)\n" +
                                            "SL: ${"%.4f".format(sig.stopLoss)} | TP1: ${"%.4f".format(sig.takeProfit1)} | TP2: ${"%.4f".format(sig.takeProfit2)}\n" +
                                            "Adam ШІ: ${"%.1f".format(sig.neuralProb * 100)}% | Score: ${sig.quantScore}"

                                    notifySignal("${sig.symbol} [${sig.timeframe}] ${sig.direction}", "${sig.strategy.displayName} (${"%.0f".format(sig.neuralProb * 100)}%)")
                                    ExchangeClient.sendTelegram(prefs.tgToken, prefs.tgChatId, msg)
                                }
                            }
                        }

                        // Експорт активних сигналів для відображення рівнів Entry/SL/TP на графіку
                        for (tf in ExchangeClient.TIMEFRAMES) {
                            activeSignals["$symbol|$tf"]?.let { s ->
                                val sObj = JSONObject()
                                sObj.put("symbol", s.symbol)
                                sObj.put("tf", s.timeframe)
                                sObj.put("dir", s.direction)
                                sObj.put("strat", s.strategy.displayName)
                                sObj.put("entry", s.entryPrice)
                                sObj.put("sl", s.stopLoss)
                                sObj.put("tp1", s.takeProfit1)
                                sObj.put("prob", s.neuralProb * 100.0)
                                activeSignalsJson.put(sObj)
                            }
                        }

                        val best15 = profiler.getBestStrategy(symbol, "15m")
                        val best1h = profiler.getBestStrategy(symbol, "1h")
                        val best4h = profiler.getBestStrategy(symbol, "4h")
                        val bias1h = QuantEngine.calcTrendBias(snap.klines1h)
                        val bias4h = QuantEngine.calcTrendBias(snap.klines4h)

                        val cObj = JSONObject()
                        cObj.put("symbol", symbol)
                        cObj.put("price", snap.consensusPrice)
                        cObj.put("binanceFut", snap.binanceFuturesPrice)
                        cObj.put("binanceSpot", snap.binanceSpotPrice)
                        cObj.put("bybit", snap.bybitPrice)
                        cObj.put("okx", snap.okxPrice)
                        cObj.put("bitget", snap.bitgetPrice)
                        cObj.put("spread", snap.spotFuturesSpreadPct)
                        cObj.put("funding", snap.fundingRate * 100.0)
                        cObj.put("obImb", snap.orderbookImbalance)
                        cObj.put("exchanges", snap.exchangesOnline)
                        cObj.put("htf1h", if (bias1h > 0.15) "BULL" else if (bias1h < -0.15) "BEAR" else "FLAT")
                        cObj.put("htf4h", if (bias4h > 0.15) "BULL" else if (bias4h < -0.15) "BEAR" else "FLAT")
                        cObj.put("poc15m", QuantEngine.calcVolumeProfilePoc(snap.klines15m.takeLast(30)))
                        cObj.put("best15m", "${best15.first.displayName} (${"%.0f".format(best15.second.winRate)}%)")
                        cObj.put("best1h", "${best1h.first.displayName} (${"%.0f".format(best1h.second.winRate)}%)")
                        cObj.put("best4h", "${best4h.first.displayName} (${"%.0f".format(best4h.second.winRate)}%)")
                        val actList = listOfNotNull(
                            activeSignals["$symbol|15m"]?.let { "15m:${it.direction}" },
                            activeSignals["$symbol|1h"]?.let { "1h:${it.direction}" },
                            activeSignals["$symbol|4h"]?.let { "4h:${it.direction}" }
                        )
                        cObj.put("active", if (actList.isEmpty()) "SCAN" else actList.joinToString(" "))
                        statusCoins.put(cObj)
                    }

                    val st = JSONObject()
                    st.put("pretrainPct", 100)
                    st.put("pretrainStage", pretrainStageText)
                    st.put("candlesAnalyzed", nn.totalCandlesAnalyzed)
                    st.put("samples", nn.totalSamplesTrained)
                    st.put("liveWins", nn.liveWins)
                    st.put("liveLosses", nn.liveLosses)
                    st.put("winrate", nn.getLiveWinRate())
                    st.put("emaLoss", nn.emaLoss)
                    st.put("fng", intel.fearGreedIndex)
                    st.put("fudRisk", intel.fudRiskScore)
                    st.put("stopHunt", prefs.stopHuntEnabled)
                    st.put("coins", statusCoins)
                    st.put("activeSignals", activeSignalsJson)
                    st.put("learningLog", JSONArray(prefs.learningLogJson))
                    prefs.lastStatusJson = st.toString()

                } catch (_: Exception) {
                }
                delay(20_000L)
            }
        }
    }

    private fun publishPretrainStatus(done: Int) {
        val st = JSONObject()
        st.put("pretrainPct", pretrainPct)
        st.put("pretrainStage", pretrainStageText)
        st.put("candlesAnalyzed", done)
        st.put("samples", nn.totalSamplesTrained)
        st.put("liveWins", nn.liveWins)
        st.put("liveLosses", nn.liveLosses)
        st.put("winrate", nn.getLiveWinRate())
        st.put("emaLoss", nn.emaLoss)
        st.put("fng", 50)
        st.put("fudRisk", 0.0)
        st.put("stopHunt", prefs.stopHuntEnabled)
        st.put("coins", JSONArray())
        st.put("activeSignals", JSONArray())
        st.put("learningLog", JSONArray(prefs.learningLogJson))
        prefs.lastStatusJson = st.toString()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel("liq_bg", "LiqRadar Background", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel("liq_sig", "LiqRadar Signals", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    private fun buildNotification(title: String, text: String) =
        NotificationCompat.Builder(this, "liq_bg")
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .build()

    private fun notifySignal(title: String, text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val n = NotificationCompat.Builder(this, "liq_sig")
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        nm.notify((System.currentTimeMillis() % 10000).toInt(), n)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
