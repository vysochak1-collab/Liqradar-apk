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
import java.util.concurrent.ConcurrentHashMap

class MonitorService : Service() {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var prefs: PrefsStore
    private val nn = NeuralNet()
    private val profiler = StrategyProfiler()
    private val activeSignals = ConcurrentHashMap<String, TradeSignal>()
    private val lastAlertTime = ConcurrentHashMap<String, Long>()

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsStore(this)
        createChannels()
        startForeground(1, buildNotification("LiqRadar v31 Pro Neural", "4 біржі + Adam ШІ (800 угод пам'яті)"))
        startEngine()
    }

    private fun startEngine() {
        // Завантажуємо ваги у фоні, щоб onCreate() миттєво відпустив головний потік
        scope.launch(Dispatchers.IO) {
            nn.deserialize(prefs.neuralWeightsJson)
            nn.deserializeMemory(prefs.neuralMemoryJson)
            profiler.deserialize(prefs.strategyProfilerJson)

            // 1. Запускаємо 85k стартове навчання паралельно у фоні, НЕ блокуючи показ цін
            if (!nn.pretrainCompleted) {
                launch {
                    QuantEngine.pretrainOn85kCandles(nn, profiler)
                    prefs.neuralWeightsJson = nn.serialize()
                    prefs.neuralMemoryJson = nn.serializeMemory()
                    prefs.strategyProfilerJson = profiler.serialize()
                }
            }

            // 2. Живий моніторинг стартує миттєво (всі 5 монет і 4 біржі паралельно)
            while (isActive) {
                try {
                    val intel = NewsSentimentEngine.getIntelAsync()

                    val snapshots = coroutineScope {
                        ExchangeClient.WATCHLIST.map { symbol ->
                            async { ExchangeClient.fetchMTFSnapshotParallel(symbol) }
                        }.awaitAll().filterNotNull()
                    }

                    val statusCoins = JSONArray()
                    var needSave = false

                    for (snap in snapshots) {
                        val symbol = snap.symbol

                        // Перевірка відкритих сигналів для навчання на помилках (TP/SL)
                        for (tf in ExchangeClient.TIMEFRAMES) {
                            val sigKey = "$symbol|$tf"
                            val openSig = activeSignals[sigKey]
                            if (openSig != null) {
                                val hitTp = (openSig.direction == "LONG" && snap.consensusPrice >= openSig.takeProfit1) ||
                                        (openSig.direction == "SHORT" && snap.consensusPrice <= openSig.takeProfit1)
                                val hitSl = (openSig.direction == "LONG" && snap.consensusPrice <= openSig.stopLoss) ||
                                        (openSig.direction == "SHORT" && snap.consensusPrice >= openSig.stopLoss)

                                if (hitTp || hitSl) {
                                    nn.trainOnOutcome(openSig.features, if (hitTp) 1.0 else 0.0, lr = 0.004, countLive = true)
                                    profiler.recordOutcome(symbol, tf, openSig.strategy, hitTp)
                                    activeSignals.remove(sigKey)
                                    needSave = true
                                    val resText = if (hitTp) "TP ДОСЯГНУТО (ШІ закріпив патерн)" else "SL (ШІ навчився на помилці)"
                                    notifySignal("${openSig.symbol} [$tf] ${openSig.direction}", resText)
                                }
                            }
                        }

                        // Пошук нових сигналів (15m, 1h, 4h) з індивідуальною топ-стратегією
                        val newSignals = QuantEngine.analyzeMultiTimeframe(snap, intel, nn, profiler, prefs.stopHuntEnabled)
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
                                            "SL: ${"%.4f".format(sig.stopLoss)} | TP1: ${"%.4f".format(sig.takeProfit1)}\n" +
                                            "ШІ Впевненість: ${"%.1f".format(sig.neuralProb * 100)}% | Score: ${sig.quantScore}"
                                    notifySignal("${sig.symbol} [${sig.timeframe}] ${sig.direction}", "${sig.strategy.displayName} (${"%.0f".format(sig.neuralProb * 100)}%)")
                                    ExchangeClient.sendTelegram(prefs.tgToken, prefs.tgChatId, msg)
                                }
                            }
                        }

                        val activeDir = activeSignals["$symbol|15m"]?.direction
                            ?: activeSignals["$symbol|1h"]?.direction
                            ?: activeSignals["$symbol|4h"]?.direction
                            ?: "SCAN"

                        val cObj = JSONObject()
                        cObj.put("symbol", symbol)
                        cObj.put("price", snap.consensusPrice)
                        cObj.put("exchanges", snap.exchangesOnline)
                        cObj.put("spread", snap.spotFuturesSpreadPct)
                        cObj.put("funding", snap.fundingRate * 100.0)
                        cObj.put("active", activeDir)
                        statusCoins.put(cObj)
                    }

                    if (needSave) {
                        prefs.neuralWeightsJson = nn.serialize()
                        prefs.neuralMemoryJson = nn.serializeMemory()
                        prefs.strategyProfilerJson = profiler.serialize()
                    }

                    val st = JSONObject()
                    st.put("samples", nn.totalSamplesTrained)
                    st.put("wins", nn.wins)
                    st.put("losses", nn.losses)
                    st.put("winrate", nn.getWinRate())
                    st.put("fng", intel.fearGreedIndex)
                    st.put("fudRisk", intel.fudRiskScore)
                    st.put("macro", intel.macroSentiment)
                    st.put("stopHunt", prefs.stopHuntEnabled)
                    st.put("coins", statusCoins)
                    prefs.lastStatusJson = st.toString()

                } catch (_: Exception) {
                }
                delay(12_000L) // Швидке оновлення кожні 12 секунд
            }
        }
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
