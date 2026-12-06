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
    // key = "BTCUSDT|15m"
    private val activeSignals = mutableMapOf<String, TradeSignal>()
    private val lastAlertTime = mutableMapOf<String, Long>()

    @Volatile
    private var pretrainStageText = "Ініціалізація..."
    @Volatile
    private var pretrainPct = 0

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsStore(this)
        nn.deserialize(prefs.neuralWeightsJson)
        profiler.deserialize(prefs.strategyProfilerJson)
        createChannels()
        startForeground(1, buildNotification("LiqRadar v32 MTF Pro", "Запуск 100k навчання + 4 біржі"))
        startLoop()
    }

    private fun startLoop() {
        scope.launch {
            // 1. Стартове навчання на 100 000+ свічках (виконується 1 раз, далі зберігається)
            if (!nn.pretrainCompleted || nn.totalCandlesAnalyzed < 95_000) {
                QuantEngine.pretrainOn100kCandles(nn, profiler) { done, total, stage ->
                    pretrainStageText = stage
                    pretrainPct = ((done.toDouble() / total.coerceAtLeast(1)) * 100.0).toInt().coerceIn(0, 100)
                    publishPretrainStatus(done, total)
                }
                prefs.neuralWeightsJson = nn.serialize()
                prefs.strategyProfilerJson = profiler.serialize()
            } else {
                pretrainPct = 100
                pretrainStageText = "Навчено (${nn.totalCandlesAnalyzed} свічок)"
            }

            // 2. Основний цикл 24/7: 15m, 1h, 4h по 6 монетах з 4 бірж
            while (isActive) {
                try {
                    val intel = NewsSentimentEngine.getIntel()
                    val statusCoins = JSONArray()

                    for (symbol in ExchangeClient.WATCHLIST) {
                        val snap = ExchangeClient.fetchMTFSnapshot(symbol) ?: continue

                        // Перевірка відкритих сигналів по всіх 3 таймфреймах (навчання на помилках)
                        for (tf in ExchangeClient.TIMEFRAMES) {
                            val sigKey = "$symbol|$tf"
                            val openSig = activeSignals[sigKey]
                            if (openSig != null) {
                                val hitTp = (openSig.direction == "LONG" && snap.consensusPrice >= openSig.takeProfit1) ||
                                        (openSig.direction == "SHORT" && snap.consensusPrice <= openSig.takeProfit1)
                                val hitSl = (openSig.direction == "LONG" && snap.consensusPrice <= openSig.stopLoss) ||
                                        (openSig.direction == "SHORT" && snap.consensusPrice >= openSig.stopLoss)

                                if (hitTp || hitSl) {
                                    nn.trainOnOutcome(openSig.features, if (hitTp) 1.0 else 0.0, lr = 0.025, countLive = true)
                                    profiler.recordOutcome(symbol, tf, openSig.strategy, hitTp)
                                    prefs.neuralWeightsJson = nn.serialize()
                                    prefs.strategyProfilerJson = profiler.serialize()
                                    activeSignals.remove(sigKey)

                                    val resText = if (hitTp) "TP ДОСЯГНУТО (ШІ +1 до досвіду)" else "SL (ШІ скоригував ваги)"
                                    notifySignal("${openSig.symbol} [$tf] ${openSig.direction}", resText)
                                }
                            }
                        }

                        // Мультитаймфреймовий пошук нових сигналів (15m, 1h, 4h)
                        val newSignals = QuantEngine.analyzeMultiTimeframe(
                            snap = snap,
                            intel = intel,
                            nn = nn,
                            profiler = profiler,
                            stopHuntEnabled = prefs.stopHuntEnabled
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
                                            "ШІ Впевненість: ${"%.1f".format(sig.neuralProb * 100)}% | Score: ${sig.quantScore}"

                                    notifySignal("${sig.symbol} [${sig.timeframe}] ${sig.direction}", "${sig.strategy.displayName} (${"%.0f".format(sig.neuralProb * 100)}%)")
                                    ExchangeClient.sendTelegram(prefs.tgToken, prefs.tgChatId, msg)
                                }
                            }
                        }

                        val best15 = profiler.getBestStrategy(symbol, "15m")
                        val best1h = profiler.getBestStrategy(symbol, "1h")
                        val best4h = profiler.getBestStrategy(symbol, "4h")
                        val bias4h = QuantEngine.calcTrendBias(snap.klines4h)

                        val cObj = JSONObject()
                        cObj.put("symbol", symbol)
                        cObj.put("price", snap.consensusPrice)
                        cObj.put("exchanges", snap.exchangesOnline)
                        cObj.put("htf4h", if (bias4h > 0.15) "BULL" else if (bias4h < -0.15) "BEAR" else "FLAT")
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
                    st.put("pretrainPct", pretrainPct)
                    st.put("pretrainStage", pretrainStageText)
                    st.put("candlesAnalyzed", nn.totalCandlesAnalyzed)
                    st.put("samples", nn.totalSamplesTrained)
                    st.put("winrate", nn.getLiveWinRate())
                    st.put("fng", intel.fearGreedIndex)
                    st.put("fudRisk", intel.fudRiskScore)
                    st.put("stopHunt", prefs.stopHuntEnabled)
                    st.put("coins", statusCoins)
                    prefs.lastStatusJson = st.toString()

                } catch (_: Exception) {
                }
                delay(25_000L)
            }
        }
    }

    private fun publishPretrainStatus(done: Int, total: Int) {
        val st = JSONObject()
        st.put("pretrainPct", pretrainPct)
        st.put("pretrainStage", pretrainStageText)
        st.put("candlesAnalyzed", done)
        st.put("samples", nn.totalSamplesTrained)
        st.put("winrate", nn.getLiveWinRate())
        st.put("fng", 50)
        st.put("fudRisk", 0.0)
        st.put("stopHunt", prefs.stopHuntEnabled)
        st.put("coins", JSONArray())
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
