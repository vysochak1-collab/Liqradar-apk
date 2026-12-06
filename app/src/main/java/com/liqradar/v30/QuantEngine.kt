package com.liqradar.v30

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class CoinMeta(val sym: String, val short: String, val dec: Int, val primary: String)

data class CoinProfile(
    val strat: String,
    val param: Double,
    val dirMode: String,
    val useBtcShield: Boolean,
    val active: Boolean,
    val strict4hHtf: Boolean = false
)

data class TrendEngineCfg(
    val enabled: Boolean,
    val param: Double,
    val dirMode: String,
    val useBtcShield: Boolean,
    val strict4hHtf: Boolean,
    val coins: Map<String, Boolean>
)

data class OpenPos(
    val id: String,
    val sym: String,
    val short: String,
    val key: String,
    val param: Double,
    val strategyLabel: String,
    val isIndependent: Boolean,
    val dir: String,
    val entry: Double,
    val origSl: Double,
    var sl: Double,
    val rDist: Double,
    var peakPrice: Double,
    var barsHeld: Int,
    val tpTarget: Double?,
    val exitRule: String,
    val notionalUsd: Double,
    val riskUsd: Double,
    val safeMaxLev: Int,
    val openedAt: Long
)

data class AlertMessage(
    val title: String,
    val shortBody: String,
    val telegramHtml: String,
    val isExit: Boolean
)

data class ScanSummary(
    val btcRegime: String,
    val btcPrice: Double,
    val openCount: Int,
    val alerts: List<AlertMessage>,
    val statusLine: String
)

object QuantEngine {

    val COINS = listOf(
        CoinMeta("BTCUSDT", "BTC", 1, "binfut"),
        CoinMeta("ETHUSDT", "ETH", 2, "binfut"),
        CoinMeta("SOLUSDT", "SOL", 3, "binfut"),
        CoinMeta("HYPEUSDT", "HYPE", 3, "bybit"),
        CoinMeta("XRPUSDT", "XRP", 4, "binfut")
    )

    // Baked 100k OOS winning profiles from LiqRadar v30
    private val DEFAULT_PROFILES = mapOf(
        "BTCUSDT" to CoinProfile("supertrend", 3.5, "SHORT", false, true),
        "ETHUSDT" to CoinProfile("trend_cont", 20.0, "BOTH", true, true),
        "SOLUSDT" to CoinProfile("keltner", 2.2, "SHORT", true, true),
        "HYPEUSDT" to CoinProfile("keltner", 2.2, "LONG", true, true),
        "XRPUSDT" to CoinProfile("trend_cont", 22.0, "LONG", true, true)
    )

    private fun fp(sym: String, v: Double): String {
        val dec = COINS.firstOrNull { it.sym == sym }?.dec ?: 2
        return String.format(Locale.US, "%.${dec}f", v)
    }

    private fun stratShort(k: String): String = when (k) {
        "keltner" -> "Keltner"
        "donchian" -> "Donchian"
        "supertrend" -> "SuperTrend"
        "rsi_mr" -> "RSI-14 MR"
        "trend_cont" -> "Тренд-ER"
        else -> k
    }

    private fun loadProfiles(ctx: Context): Map<String, CoinProfile> {
        val raw = PrefsStore.getProfilesJson(ctx) ?: return DEFAULT_PROFILES
        val out = DEFAULT_PROFILES.toMutableMap()
        try {
            val j = JSONObject(raw)
            for (m in COINS) {
                val p = j.optJSONObject(m.sym) ?: continue
                val def = DEFAULT_PROFILES[m.sym]!!
                out[m.sym] = CoinProfile(
                    strat = p.optString("strat", def.strat),
                    param = p.optDouble("param", def.param),
                    dirMode = p.optString("dirMode", def.dirMode),
                    useBtcShield = if (m.sym == "BTCUSDT") false else p.optBoolean("useBtcShield", def.useBtcShield),
                    active = p.optBoolean("active", def.active),
                    strict4hHtf = p.optBoolean("strict4hHtf", false)
                )
            }
        } catch (_: Exception) {}
        return out
    }

    private fun loadTrendEngine(ctx: Context): TrendEngineCfg {
        val defCoins = COINS.associate { it.sym to true }
        val def = TrendEngineCfg(true, 22.0, "BOTH", true, false, defCoins)
        val raw = PrefsStore.getTrendEngineJson(ctx) ?: return def
        return try {
            val j = JSONObject(raw)
            val cObj = j.optJSONObject("coins")
            val cm = COINS.associate { m -> m.sym to (cObj?.optBoolean(m.sym, true) ?: true) }
            TrendEngineCfg(
                enabled = j.optBoolean("enabled", true),
                param = j.optDouble("param", 22.0),
                dirMode = j.optString("dirMode", "BOTH"),
                useBtcShield = j.optBoolean("useBtcShield", true),
                strict4hHtf = j.optBoolean("strict4hHtf", false),
                coins = cm
            )
        } catch (_: Exception) {
            def
        }
    }

    private fun loadOpenPositions(ctx: Context): MutableList<OpenPos> {
        val list = mutableListOf<OpenPos>()
        try {
            val arr = JSONArray(PrefsStore.getOpenPositionsJson(ctx))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    OpenPos(
                        id = o.getString("id"),
                        sym = o.getString("sym"),
                        short = o.getString("short"),
                        key = o.getString("key"),
                        param = o.getDouble("param"),
                        strategyLabel = o.getString("strategyLabel"),
                        isIndependent = o.optBoolean("isIndependent", false),
                        dir = o.getString("dir"),
                        entry = o.getDouble("entry"),
                        origSl = o.getDouble("origSl"),
                        sl = o.getDouble("sl"),
                        rDist = o.getDouble("rDist"),
                        peakPrice = o.getDouble("peakPrice"),
                        barsHeld = o.optInt("barsHeld", 0),
                        tpTarget = if (o.isNull("tpTarget")) null else o.optDouble("tpTarget"),
                        exitRule = o.optString("exitRule", ""),
                        notionalUsd = o.optDouble("notionalUsd", 100.0),
                        riskUsd = o.optDouble("riskUsd", 10.0),
                        safeMaxLev = o.optInt("safeMaxLev", 5),
                        openedAt = o.optLong("openedAt", System.currentTimeMillis())
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    private fun saveOpenPositions(ctx: Context, list: List<OpenPos>) {
        val arr = JSONArray()
        for (p in list) {
            val o = JSONObject()
            o.put("id", p.id)
            o.put("sym", p.sym)
            o.put("short", p.short)
            o.put("key", p.key)
            o.put("param", p.param)
            o.put("strategyLabel", p.strategyLabel)
            o.put("isIndependent", p.isIndependent)
            o.put("dir", p.dir)
            o.put("entry", p.entry)
            o.put("origSl", p.origSl)
            o.put("sl", p.sl)
            o.put("rDist", p.rDist)
            o.put("peakPrice", p.peakPrice)
            o.put("barsHeld", p.barsHeld)
            if (p.tpTarget != null) o.put("tpTarget", p.tpTarget) else o.put("tpTarget", JSONObject.NULL)
            o.put("exitRule", p.exitRule)
            o.put("notionalUsd", p.notionalUsd)
            o.put("riskUsd", p.riskUsd)
            o.put("safeMaxLev", p.safeMaxLev)
            o.put("openedAt", p.openedAt)
            arr.put(o)
        }
        PrefsStore.saveOpenPositionsJson(ctx, arr.toString())
    }

    // === INDICATORS ===
    private fun calcEma(vals: DoubleArray, period: Int): DoubleArray {
        val n = vals.size
        val out = DoubleArray(n)
        if (n == 0) return out
        val k = 2.0 / (period + 1.0)
        var ema = vals[0]
        out[0] = ema
        for (i in 1 until n) {
            ema = vals[i] * k + ema * (1.0 - k)
            out[i] = ema
        }
        return out
    }

    private fun calcAtr(bars: List<Candle>, period: Int = 14): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n)
        var trS = 0.0
        for (i in 1 until n) {
            val c = bars[i]
            val p = bars[i - 1]
            val tr = max(c.h - c.l, max(abs(c.h - p.c), abs(c.l - p.c)))
            if (i <= period) {
                trS += tr
                out[i] = trS / i
            } else {
                trS = trS - trS / period + tr
                out[i] = trS / period
            }
        }
        return out
    }

    private fun calcEr(closes: DoubleArray, period: Int): DoubleArray {
        val n = closes.size
        val out = DoubleArray(n)
        val diffs = DoubleArray(n)
        for (i in 1 until n) diffs[i] = abs(closes[i] - closes[i - 1])
        var s = 0.0
        for (i in 1 until n) {
            s += diffs[i]
            if (i > period) s -= diffs[i - period]
            if (i >= period && s > 1e-12) out[i] = abs(closes[i] - closes[i - period]) / s
        }
        return out
    }

    private fun calcRsi(closes: DoubleArray, period: Int = 14): DoubleArray {
        val n = closes.size
        val out = DoubleArray(n) { 50.0 }
        if (n <= period) return out
        var ag = 0.0
        var al = 0.0
        for (i in 1..period) {
            val d = closes[i] - closes[i - 1]
            if (d >= 0) ag += d else al -= d
        }
        ag /= period
        al /= period
        out[period] = if (al == 0.0) 100.0 else 100.0 - 100.0 / (1.0 + ag / al)
        for (i in period + 1 until n) {
            val d = closes[i] - closes[i - 1]
            ag = (ag * (period - 1) + if (d > 0) d else 0.0) / period
            al = (al * (period - 1) + if (d < 0) -d else 0.0) / period
            out[i] = if (al == 0.0) 100.0 else 100.0 - 100.0 / (1.0 + ag / al)
        }
        return out
    }

    private data class AdxResult(val adx: DoubleArray, val pdi: DoubleArray, val mdi: DoubleArray)

    private fun calcAdxDi(bars: List<Candle>, period: Int = 14): AdxResult {
        val n = bars.size
        val adx = DoubleArray(n) { 20.0 }
        val pdi = DoubleArray(n) { 20.0 }
        val mdi = DoubleArray(n) { 20.0 }
        if (n < period * 2 + 2) return AdxResult(adx, pdi, mdi)
        val dx = DoubleArray(n)
        var trS = 0.0
        var pDmS = 0.0
        var mDmS = 0.0
        for (i in 1 until n) {
            val c = bars[i]
            val p = bars[i - 1]
            val tr = max(c.h - c.l, max(abs(c.h - p.c), abs(c.l - p.c)))
            val up = c.h - p.h
            val dn = p.l - c.l
            val pDm = if (up > dn && up > 0) up else 0.0
            val mDm = if (dn > up && dn > 0) dn else 0.0
            if (i <= period) {
                trS += tr; pDmS += pDm; mDmS += mDm
            } else {
                trS = trS - trS / period + tr
                pDmS = pDmS - pDmS / period + pDm
                mDmS = mDmS - mDmS / period + mDm
            }
            if (i >= period && trS > 0.0) {
                pdi[i] = (pDmS / trS) * 100.0
                mdi[i] = (mDmS / trS) * 100.0
                val sum = pdi[i] + mdi[i]
                dx[i] = if (sum > 0.0) (abs(pdi[i] - mdi[i]) / sum) * 100.0 else 0.0
            }
        }
        var s = 0.0
        for (i in period until period * 2) s += dx[i]
        var cur = s / period
        adx[period * 2 - 1] = cur
        for (i in period * 2 until n) {
            cur = (cur * (period - 1) + dx[i]) / period
            adx[i] = cur
        }
        return AdxResult(adx, pdi, mdi)
    }

    private data class StResult(val line: DoubleArray, val dir: IntArray)

    private fun calcSuperTrend(bars: List<Candle>, atrPeriod: Int = 10, mult: Double = 3.0): StResult {
        val n = bars.size
        val atr = calcAtr(bars, atrPeriod)
        val line = DoubleArray(n)
        val dir = IntArray(n) { 1 }
        val fUp = DoubleArray(n)
        val fLo = DoubleArray(n)
        for (i in 1 until n) {
            val hl2 = (bars[i].h + bars[i].l) * 0.5
            val bu = hl2 + mult * atr[i]
            val bl = hl2 - mult * atr[i]
            if (i == 1) {
                fUp[i] = bu; fLo[i] = bl
                dir[i] = if (bars[i].c >= hl2) 1 else -1
                line[i] = if (dir[i] == 1) fLo[i] else fUp[i]
                continue
            }
            fUp[i] = if (bu < fUp[i - 1] || bars[i - 1].c > fUp[i - 1]) bu else fUp[i - 1]
            fLo[i] = if (bl > fLo[i - 1] || bars[i - 1].c < fLo[i - 1]) bl else fLo[i - 1]
            dir[i] = if (dir[i - 1] == 1) {
                if (bars[i].c < fLo[i]) -1 else 1
            } else {
                if (bars[i].c > fUp[i]) 1 else -1
            }
            line[i] = if (dir[i] == 1) fLo[i] else fUp[i]
        }
        return StResult(line, dir)
    }

    private fun rollingHighLowAt(bars: List<Candle>, idx: Int, len: Int): Pair<Double, Double> {
        val start = max(0, idx - len)
        var hi = Double.NEGATIVE_INFINITY
        var lo = Double.POSITIVE_INFINITY
        for (k in start until idx) {
            if (bars[k].h > hi) hi = bars[k].h
            if (bars[k].l < lo) lo = bars[k].l
        }
        return (if (hi.isFinite()) hi else bars[idx].h) to (if (lo.isFinite()) lo else bars[idx].l)
    }

    private data class BtcBarInfo(val c: Double, val ret: Double, val regime: String, val emergency: String, val drop4Pct: Double)

    private fun buildBtcMap(btcBars: List<Candle>): Map<Long, BtcBarInfo> {
        val map = HashMap<Long, BtcBarInfo>()
        if (btcBars.size < 60) return map
        val closes = DoubleArray(btcBars.size) { btcBars[it].c }
        val e20 = calcEma(closes, 20)
        val e50 = calcEma(closes, 50)
        val st = calcSuperTrend(btcBars, 10, 2.5)
        for (i in 1 until btcBars.size) {
            val k = btcBars[i]
            val prevC = if (btcBars[i - 1].c > 0) btcBars[i - 1].c else k.c
            val ret = (k.c - prevC) / prevC
            val barRetPct = if (k.o > 0) ((k.c - k.o) / k.o) * 100.0 else 0.0
            var hi4 = k.h
            var lo4 = k.l
            for (j in max(0, i - 3)..i) {
                if (btcBars[j].h > hi4) hi4 = btcBars[j].h
                if (btcBars[j].l < lo4) lo4 = btcBars[j].l
            }
            val drop4 = if (hi4 > 0) ((k.c - hi4) / hi4) * 100.0 else 0.0
            val pump4 = if (lo4 > 0) ((k.c - lo4) / lo4) * 100.0 else 0.0
            var regime = "NEUTRAL"
            var emg = "NONE"
            when {
                drop4 <= -3.50 -> { regime = "CRASH"; emg = "CRASH" }
                pump4 >= 3.50 -> { regime = "PUMP"; emg = "PUMP" }
                drop4 <= -2.10 || (barRetPct <= -1.35 && k.c < e20[i]) -> regime = "CRASH"
                pump4 >= 2.10 || (barRetPct >= 1.35 && k.c > e20[i]) -> regime = "PUMP"
                st.dir[i] == -1 && k.c < e50[i] -> regime = "BEAR"
                st.dir[i] == 1 && k.c > e50[i] -> regime = "BULL"
            }
            map[k.t] = BtcBarInfo(k.c, ret, regime, emg, drop4)
        }
        return map
    }

    private data class AltBtcCoupling(
        val corr: Double,
        val rsPct: Double,
        val btcRegime: String,
        val btcEmergency: String
    )

    private fun computeCouplingAt(altBars: List<Candle>, btcMap: Map<Long, BtcBarInfo>, idx: Int, liveRegime: String, liveEmg: String): AltBtcCoupling {
        val n = idx + 1
        val ra = DoubleArray(n)
        val rb = DoubleArray(n)
        val ratio = DoubleArray(n)
        for (i in 0 until n) {
            val bInfo = btcMap[altBars[i].t]
            if (bInfo != null) {
                rb[i] = bInfo.ret
                ratio[i] = if (bInfo.c > 0) altBars[i].c / bInfo.c else (if (i > 0) ratio[i - 1] else 0.0)
            } else {
                ratio[i] = if (i > 0) ratio[i - 1] else 0.0
            }
            if (i > 0 && altBars[i - 1].c > 0) ra[i] = (altBars[i].c - altBars[i - 1].c) / altBars[i - 1].c
        }
        val ratioEma = calcEma(ratio, 20)
        val rsPct = if (ratioEma[idx] > 0) ((ratio[idx] - ratioEma[idx]) / ratioEma[idx]) * 100.0 else 0.0
        val win = 30
        var corr = 0.70
        if (idx >= win) {
            var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0; var cnt = 0
            for (k in idx - win + 1..idx) {
                if (rb[k] == 0.0 && !btcMap.containsKey(altBars[k].t)) continue
                val a = ra[k]; val b = rb[k]
                sa += a; sb += b; saa += a * a; sbb += b * b; sab += a * b; cnt++
            }
            if (cnt >= 12) {
                val ma = sa / cnt; val mb = sb / cnt
                val va = max(1e-12, saa / cnt - ma * ma)
                val vb = max(1e-12, sbb / cnt - mb * mb)
                val cov = sab / cnt - ma * mb
                corr = max(-1.0, min(1.0, cov / sqrt(va * vb)))
            }
        }
        return AltBtcCoupling(corr, rsPct, liveRegime, liveEmg)
    }

    private fun checkBtcShield(
        isBtc: Boolean, useShield: Boolean, globalEnabled: Boolean, corrThresh: Double,
        coup: AltBtcCoupling, dir: String
    ): Pair<Boolean, String> {
        if (isBtc || !useShield || !globalEnabled) return true to "Без обмежень"
        if (coup.corr < corrThresh) return true to "Відв'язана (r=${String.format(Locale.US, "%.2f", coup.corr)})"
        if (dir == "LONG" && (coup.btcRegime == "CRASH" || coup.btcRegime == "BEAR")) {
            return false to "BTC ${coup.btcRegime} (r=${String.format(Locale.US, "%.2f", coup.corr)}) — блок LONG"
        }
        if (dir == "SHORT" && (coup.btcRegime == "PUMP" || (coup.btcRegime == "BULL" && coup.rsPct > -1.5))) {
            return false to "BTC ${coup.btcRegime} (r=${String.format(Locale.US, "%.2f", coup.corr)}) — блок SHORT"
        }
        return true to "BTC ${coup.btcRegime} ✓ (r=${String.format(Locale.US, "%.2f", coup.corr)})"
    }

    private data class EvalOut(
        val trigger: Boolean,
        val dir: String = "",
        val entry: Double = 0.0,
        val sl: Double = 0.0,
        val tpTarget: Double? = null,
        val exitRule: String = "",
        val reason: String = ""
    )

    private data class BarIndicators(
        val ema20: Double, val ema50: Double, val ema200: Double,
        val ema20SlopeUp: Boolean, val ema20SlopeDn: Boolean,
        val atr14: Double, val atr50: Double,
        val er14: Double, val er20: Double,
        val rsi14: Double, val rsi14Prev: Double,
        val adx14: Double, val plusDI: Double, val minusDI: Double,
        val donHi20: Double, val donLo20: Double,
        val donHi14: Double, val donLo14: Double,
        val donHi10: Double, val donLo10: Double,
        val donHi30: Double, val donLo30: Double,
        val donHi15: Double, val donLo15: Double,
        val stLine: Double, val stDir: Int, val stPrevDir: Int,
        val avgVol20: Double, val htf4hDir: Int
    )

    private fun computeIndicatorsAt(bars: List<Candle>, idx: Int, stMult: Double, htf4hDir: Int): BarIndicators {
        val closes = DoubleArray(bars.size) { bars[it].c }
        val e20 = calcEma(closes, 20)
        val e50 = calcEma(closes, 50)
        val e200 = calcEma(closes, 200)
        val atr14 = calcAtr(bars, 14)
        val atr50 = calcAtr(bars, 50)
        val er14 = calcEr(closes, 14)
        val er20 = calcEr(closes, 20)
        val rsi = calcRsi(closes, 14)
        val adx = calcAdxDi(bars, 14)
        val st = calcSuperTrend(bars, 10, stMult)
        val (d20h, d20l) = rollingHighLowAt(bars, idx, 20)
        val (d14h, d14l) = rollingHighLowAt(bars, idx, 14)
        val (d10h, d10l) = rollingHighLowAt(bars, idx, 10)
        val (d30h, d30l) = rollingHighLowAt(bars, idx, 30)
        val (d15h, d15l) = rollingHighLowAt(bars, idx, 15)

        var vSum = 0.0; var vCnt = 0
        for (k in max(0, idx - 20) until idx) { vSum += bars[k].v; vCnt++ }
        val avgV = if (vCnt > 0) vSum / vCnt else 1.0

        return BarIndicators(
            ema20 = e20[idx], ema50 = e50[idx], ema200 = e200[idx],
            ema20SlopeUp = idx >= 3 && e20[idx] > e20[idx - 3],
            ema20SlopeDn = idx >= 3 && e20[idx] < e20[idx - 3],
            atr14 = atr14[idx], atr50 = if (atr50[idx] > 0) atr50[idx] else atr14[idx],
            er14 = er14[idx], er20 = er20[idx],
            rsi14 = rsi[idx], rsi14Prev = rsi[max(0, idx - 1)],
            adx14 = adx.adx[idx], plusDI = adx.pdi[idx], minusDI = adx.mdi[idx],
            donHi20 = d20h, donLo20 = d20l, donHi14 = d14h, donLo14 = d14l,
            donHi10 = d10h, donLo10 = d10l, donHi30 = d30h, donLo30 = d30l,
            donHi15 = d15h, donLo15 = d15l,
            stLine = st.line[idx], stDir = st.dir[idx], stPrevDir = st.dir[max(0, idx - 1)],
            avgVol20 = avgV, htf4hDir = htf4hDir
        )
    }

    private fun evaluateEntry(
        ctx: Context, sym: String, bar: Candle, ind: BarIndicators,
        prof: CoinProfile, coup: AltBtcCoupling
    ): EvalOut {
        if (!prof.active) return EvalOut(false)
        val p = bar.c
        val isBtc = sym == "BTCUSDT"
        val allowLong = prof.dirMode != "SHORT"
        val allowShort = prof.dirMode != "LONG"
        val st = prof.strat
        val param = prof.param

        if (PrefsStore.isNewsPauseEnabled(ctx) && ind.atr14 > 0 && (bar.h - bar.l) / ind.atr14 >= 3.2) {
            return EvalOut(false)
        }

        var dir: String? = null
        var reason = ""
        var exitRule = ""

        when (st) {
            "keltner" -> {
                exitRule = "Вихід: закриття за EMA(20) або SL ${PrefsStore.getSlAtrMult(ctx)}×ATR"
                val up = ind.ema20 + param * ind.atr14
                val lo = ind.ema20 - param * ind.atr14
                if (allowLong && p > up && p > ind.ema200 && bar.c > bar.o) {
                    dir = "LONG"; reason = "Пробій верхньої Keltner (${param}×ATR) вище EMA200"
                } else if (allowShort && p < lo && p < ind.ema200 && bar.c < bar.o) {
                    dir = "SHORT"; reason = "Пробій нижньої Keltner (${param}×ATR) нижче EMA200"
                }
            }
            "donchian" -> {
                val hi = if (param >= 29.0) ind.donHi30 else ind.donHi20
                val lo = if (param >= 29.0) ind.donLo30 else ind.donLo20
                val exN = if (param >= 29.0) 15 else 10
                exitRule = "Вихід: закриття за зворотний $exN-бар Donchian або SL"
                if (allowLong && p > hi && p > ind.ema200 && bar.v >= ind.avgVol20 * 1.02) {
                    dir = "LONG"; reason = "Turtle-пробій ${param.toInt()}-бар максимуму (${fp(sym, hi)}) + EMA200✓"
                } else if (allowShort && p < lo && p < ind.ema200 && bar.v >= ind.avgVol20 * 1.02) {
                    dir = "SHORT"; reason = "Turtle-пробій ${param.toInt()}-бар мінімуму (${fp(sym, lo)}) + EMA200✓"
                }
            }
            "supertrend" -> {
                exitRule = "Вихід: фліп SuperTrend або 3.5R / SL"
                val flipUp = ind.stDir == 1 && ind.stPrevDir == -1
                val flipDn = ind.stDir == -1 && ind.stPrevDir == 1
                if (allowLong && flipUp && p > ind.ema200) {
                    dir = "LONG"; reason = "Фліп SuperTrend(10,$param) ВГОРУ вище EMA200"
                } else if (allowShort && flipDn && p < ind.ema200) {
                    dir = "SHORT"; reason = "Фліп SuperTrend(10,$param) ВНИЗ нижче EMA200"
                }
            }
            "rsi_mr" -> {
                exitRule = "Вихід: повернення RSI(14) до 52 / 48 або SL 2.2×ATR"
                val thLo = if (param > 0) param else 30.0
                val thHi = 100.0 - thLo
                if (allowLong && ind.rsi14Prev < thLo && ind.rsi14 > ind.rsi14Prev && p > ind.ema200 * 0.96) {
                    dir = "LONG"; reason = "RSI(14) розворот із перепроданості (${ind.rsi14Prev.toInt()}→${ind.rsi14.toInt()})"
                } else if (allowShort && ind.rsi14Prev > thHi && ind.rsi14 < ind.rsi14Prev && p < ind.ema200 * 1.04) {
                    dir = "SHORT"; reason = "RSI(14) розворот із перекупленості (${ind.rsi14Prev.toInt()}→${ind.rsi14.toInt()})"
                }
            }
            "trend_cont" -> {
                val pInt = param.toInt()
                val kcMult = when (pInt) { 18 -> 1.8; 20 -> 2.0; else -> 2.2 }
                val erTh = when (pInt) { 18 -> 0.28; 20 -> 0.30; else -> 0.34 }
                exitRule = "Вихід: <+1.2R швидкий EMA20 / ≥+1.2R раннер Don10+EMA20 + 14б скретч"

                val erOk = (ind.er20 >= erTh) || (ind.er14 >= erTh + 0.05)
                val volExp = ind.atr14 >= ind.atr50 * 0.90
                val htfBullOk = if (prof.strict4hHtf) ind.htf4hDir == 1 else ind.htf4hDir != -1
                val htfBearOk = if (prof.strict4hHtf) ind.htf4hDir == -1 else ind.htf4hDir != 1
                val rng = max(1e-9, bar.h - bar.l)
                val closeTop = (bar.c - bar.l) / rng >= 0.58
                val closeBot = (bar.h - bar.c) / rng >= 0.58
                val kcUp = ind.ema20 + kcMult * ind.atr14
                val kcLo = ind.ema20 - kcMult * ind.atr14
                val distOk = abs(p - ind.ema20) <= ind.atr14 * 3.6
                val erPct = (max(ind.er20, ind.er14) * 100.0).toInt()

                if (allowLong && p > ind.ema200 && ind.ema20 > ind.ema50 && ind.ema20SlopeUp &&
                    ind.adx14 >= 20.0 && ind.plusDI > ind.minusDI && erOk && volExp && distOk && htfBullOk &&
                    bar.c > bar.o && closeTop && p > max(ind.donHi14, kcUp) && ind.rsi14 <= 78.0
                ) {
                    dir = "LONG"; reason = "🚀 Тренд-ER UP (P=$pInt): Пробій KC($kcMult)+Don14 | ER $erPct%, ADX ${ind.adx14.toInt()}"
                } else if (allowShort && p < ind.ema200 && ind.ema20 < ind.ema50 && ind.ema20SlopeDn &&
                    ind.adx14 >= 20.0 && ind.minusDI > ind.plusDI && erOk && volExp && distOk && htfBearOk &&
                    bar.c < bar.o && closeBot && p < min(ind.donLo14, kcLo) && ind.rsi14 >= 22.0
                ) {
                    dir = "SHORT"; reason = "🚀 Тренд-ER DOWN (P=$pInt): Пробій KC($kcMult)+Don14 | ER $erPct%, ADX ${ind.adx14.toInt()}"
                }
            }
        }

        if (dir == null) return EvalOut(false)

        val (shieldOk, shieldWhy) = checkBtcShield(
            isBtc, prof.useBtcShield,
            PrefsStore.isBtcShieldEnabled(ctx),
            PrefsStore.getBtcCorrThresh(ctx),
            coup, dir
        )
        if (!shieldOk) return EvalOut(false)

        val slMult = if (st == "rsi_mr") 2.2 else PrefsStore.getSlAtrMult(ctx)
        val slDist = max(p * 0.012, min(p * 0.048, ind.atr14 * slMult))
        val sl = if (dir == "LONG") p - slDist else p + slDist
        val tpTarget = if (st == "supertrend") {
            if (dir == "LONG") p + slDist * 3.5 else p - slDist * 3.5
        } else null

        return EvalOut(true, dir, p, sl, tpTarget, exitRule, "$reason | $shieldWhy")
    }

    private fun checkDynamicExit(pos: OpenPos, bar: Candle, ind: BarIndicators): Pair<String, String>? {
        return when (pos.key) {
            "keltner" -> {
                if (pos.dir == "LONG" && bar.c < ind.ema20) "EMA20-EXIT" to "Закриття під EMA(20) (${fp(pos.sym, ind.ema20)})"
                else if (pos.dir == "SHORT" && bar.c > ind.ema20) "EMA20-EXIT" to "Закриття над EMA(20) (${fp(pos.sym, ind.ema20)})"
                else null
            }
            "donchian" -> {
                val loEx = if (pos.param >= 29.0) ind.donLo15 else ind.donLo10
                val hiEx = if (pos.param >= 29.0) ind.donHi15 else ind.donHi10
                val n = if (pos.param >= 29.0) 15 else 10
                if (pos.dir == "LONG" && bar.c < loEx) "DON-EXIT" to "Пробій нижнього $n-бар Donchian (${fp(pos.sym, loEx)})"
                else if (pos.dir == "SHORT" && bar.c > hiEx) "DON-EXIT" to "Пробій верхнього $n-бар Donchian (${fp(pos.sym, hiEx)})"
                else null
            }
            "supertrend" -> {
                if (pos.dir == "LONG" && ind.stDir == -1) "ST-FLIP" to "SuperTrend розвернувся ВНИЗ (${fp(pos.sym, ind.stLine)})"
                else if (pos.dir == "SHORT" && ind.stDir == 1) "ST-FLIP" to "SuperTrend розвернувся ВГОРУ (${fp(pos.sym, ind.stLine)})"
                else null
            }
            "rsi_mr" -> {
                if (pos.dir == "LONG" && ind.rsi14 >= 52.0) "RSI-52" to "RSI(14) дійшов до ${String.format(Locale.US, "%.1f", ind.rsi14)} ≥ 52"
                else if (pos.dir == "SHORT" && ind.rsi14 <= 48.0) "RSI-48" to "RSI(14) дійшов до ${String.format(Locale.US, "%.1f", ind.rsi14)} ≤ 48"
                else null
            }
            "trend_cont" -> {
                val peakR = if (pos.rDist > 0) abs(pos.peakPrice - pos.entry) / pos.rDist else 0.0
                val curMove = if (pos.dir == "LONG") bar.c - pos.entry else pos.entry - bar.c
                if (pos.barsHeld >= 14 && peakR < 0.55 && curMove <= 0.0) {
                    "TIME-CUT" to "14 барів без імпульсу (<+0.55R) — вихід із флету"
                } else if (peakR < 1.2) {
                    if (pos.dir == "LONG" && bar.c < ind.ema20) "EMA20-CUT" to "Імпульс не пішов (<1.2R): закриття під EMA20 (${fp(pos.sym, ind.ema20)})"
                    else if (pos.dir == "SHORT" && bar.c > ind.ema20) "EMA20-CUT" to "Імпульс не пішов (<1.2R): закриття над EMA20 (${fp(pos.sym, ind.ema20)})"
                    else null
                } else {
                    val runLo = min(ind.ema20, ind.donLo10)
                    val runHi = max(ind.ema20, ind.donHi10)
                    if (pos.dir == "LONG" && bar.c < runLo) "RUNNER-EXIT" to "Завершення раннера (+${String.format(Locale.US, "%.1f", peakR)}R): закриття під ${fp(pos.sym, runLo)}"
                    else if (pos.dir == "SHORT" && bar.c > runHi) "RUNNER-EXIT" to "Завершення раннера (+${String.format(Locale.US, "%.1f", peakR)}R): закриття над ${fp(pos.sym, runHi)}"
                    else null
                }
            }
            else -> null
        }
    }

    private fun buildExitAlert(pos: OpenPos, exitPrice: Double, statusLabel: String, why: String, feePct: Double): AlertMessage {
        val raw = if (pos.dir == "LONG") ((exitPrice - pos.entry) / pos.entry) * 100.0 else ((pos.entry - exitPrice) / pos.entry) * 100.0
        val netPct = raw - feePct
        val pnlUsd = pos.notionalUsd * (netPct / 100.0)
        val isWin = netPct > 0.0
        val sign = if (netPct >= 0) "+" else ""
        val usdSign = if (pnlUsd >= 0) "+" else ""
        val tg = "🚪 <b>СИГНАЛ НА ВИХІД: ${pos.short} (${pos.dir})</b>\n" +
            "Причина: <b>$statusLabel</b>\n" +
            "Стратегія: ${pos.strategyLabel}\n" +
            "Вхід: <code>${fp(pos.sym, pos.entry)}</code> → Вихід: <code>${fp(pos.sym, exitPrice)}</code>\n" +
            "Результат: <b>${if (isWin) "🏆 " else "🛑 "}$sign${String.format(Locale.US, "%.2f", netPct)}% ($usdSign$${String.format(Locale.US, "%.2f", pnlUsd)})</b>\n" +
            "<i>$why</i>"
        return AlertMessage(
            title = "🚪 ВИХІД ${pos.short} ${pos.dir} [$statusLabel] $sign${String.format(Locale.US, "%.2f", netPct)}%",
            shortBody = "${fp(pos.sym, pos.entry)} → ${fp(pos.sym, exitPrice)} | $why",
            telegramHtml = tg,
            isExit = true
        )
    }

    private fun calc4hDir(bars: List<Candle>): Int {
        if (bars.size < 55) return 0
        val cl = DoubleArray(bars.size) { bars[it].c }
        val e50 = calcEma(cl, 50)
        val st = calcSuperTrend(bars, 10, 2.5)
        val li = bars.size - 1
        return when {
            bars[li].c > e50[li] && st.dir[li] == 1 -> 1
            bars[li].c < e50[li] && st.dir[li] == -1 -> -1
            else -> 0
        }
    }

    fun runScanCycle(ctx: Context): ScanSummary {
        val tf = PrefsStore.getTimeframe(ctx)
        val profiles = loadProfiles(ctx)
        val trendCfg = loadTrendEngine(ctx)
        val openPositions = loadOpenPositions(ctx)
        val feePct = PrefsStore.getFeePct(ctx)
        val deposit = PrefsStore.getDeposit(ctx)
        val riskPct = PrefsStore.getRiskPct(ctx)
        val maxLev = PrefsStore.getMaxLeverage(ctx)
        val alerts = mutableListOf<AlertMessage>()

        val lastBarJson = try { JSONObject(PrefsStore.getLastBarTimesJson(ctx)) } catch (_: Exception) { JSONObject() }

        // 1. Fetch BTC first (leader of BTC-Shield!)
        val btcBars = ExchangeClient.fetchCandles("BTCUSDT", tf, 240, "binfut")
        if (btcBars.size < 65) throw RuntimeException("Недостатньо свічок BTC")
        val btcMap = buildBtcMap(btcBars)
        val btcClosedIdx = btcBars.size - 2
        val btcLivePrice = btcBars.last().c
        val btcInfo = btcMap[btcBars[btcClosedIdx].t] ?: BtcBarInfo(btcLivePrice, 0.0, "NEUTRAL", "NONE", 0.0)

        val btc4hBars = try {
            if (tf == "4h") btcBars else ExchangeClient.fetchCandles("BTCUSDT", "4h", 65, "binfut")
        } catch (_: Exception) { emptyList() }
        val btc4hDir = calc4hDir(btc4hBars)
        var liveBtcRegime = btcInfo.regime
        if (liveBtcRegime == "BULL" && btc4hDir == -1) liveBtcRegime = "BEAR"

        if (liveBtcRegime == "CRASH") {
            val now = System.currentTimeMillis()
            if (now - PrefsStore.getLastBtcCrashAlertTs(ctx) > 300_000L) {
                PrefsStore.setLastBtcCrashAlertTs(ctx, now)
                alerts.add(
                    AlertMessage(
                        title = "⚡ BTC-ЩИТ: Обвал BTC (${String.format(Locale.US, "%.2f", btcInfo.drop4Pct)}%)",
                        shortBody = "Лонги по синхронних альткоїнах заблоковано.",
                        telegramHtml = "⚡ <b>BTC-ЩИТ: Обвал BTC (${String.format(Locale.US, "%.2f", btcInfo.drop4Pct)}%)</b>\nЛонги по альткоїнах із r ≥ ${PrefsStore.getBtcCorrThresh(ctx)} автоматично заблоковано.",
                        isExit = false
                    )
                )
            }
        }

        // 2. Scan all 5 coins
        for (m in COINS) {
            val bars = if (m.sym == "BTCUSDT") btcBars else try {
                ExchangeClient.fetchCandles(m.sym, tf, 240, m.primary)
            } catch (_: Exception) {
                continue
            }
            if (bars.size < 65) continue

            val closedIdx = bars.size - 2
            val closedBar = bars[closedIdx]
            val livePrice = bars.last().c
            val prevProcessedT = lastBarJson.optLong(m.sym, 0L)
            val isNewClosedBar = (prevProcessedT > 0L && closedBar.t > prevProcessedT)

            if (prevProcessedT == 0L) {
                lastBarJson.put(m.sym, closedBar.t)
            }

            val coup = if (m.sym == "BTCUSDT") {
                AltBtcCoupling(1.0, 0.0, liveBtcRegime, btcInfo.emergency)
            } else {
                computeCouplingAt(bars, btcMap, closedIdx, liveBtcRegime, btcInfo.emergency)
            }

            val prof = profiles[m.sym] ?: DEFAULT_PROFILES[m.sym]!!
            val stMultForCoin = if (prof.strat == "supertrend") prof.param else 3.0
            val coin4hDir = if (m.sym == "BTCUSDT") btc4hDir else 0
            val ind = computeIndicatorsAt(bars, closedIdx, stMultForCoin, coin4hDir)

            // 2A. Check OPEN positions on this coin
            val toClose = mutableListOf<OpenPos>()
            for (pos in openPositions.filter { it.sym == m.sym }) {
                if (pos.dir == "LONG") pos.peakPrice = max(pos.peakPrice, max(livePrice, bars.last().h))
                else pos.peakPrice = min(pos.peakPrice, min(livePrice, bars.last().l))

                val hitSl = if (pos.dir == "LONG") livePrice <= pos.sl else livePrice >= pos.sl
                val hitTp = pos.tpTarget?.let { tp -> if (pos.dir == "LONG") livePrice >= tp else livePrice <= tp } ?: false

                if (hitSl) {
                    alerts.add(buildExitAlert(pos, pos.sl, "SL", "Спрацював захисний Стоп-Лосс (${fp(m.sym, pos.sl)})", feePct))
                    toClose.add(pos)
                    continue
                }
                if (hitTp && pos.tpTarget != null) {
                    alerts.add(buildExitAlert(pos, pos.tpTarget, "TP-3.5R", "Досягнуто ціль 3.5R (${fp(m.sym, pos.tpTarget)})", feePct))
                    toClose.add(pos)
                    continue
                }

                val shieldOn = if (pos.isIndependent) trendCfg.useBtcShield else prof.useBtcShield
                if (m.sym != "BTCUSDT" && shieldOn && PrefsStore.isBtcShieldEnabled(ctx) && PrefsStore.isBtcAutoExitEnabled(ctx) && coup.corr >= 0.65) {
                    if (pos.dir == "LONG" && coup.btcEmergency == "CRASH") {
                        alerts.add(buildExitAlert(pos, livePrice, "BTC-CRASH", "Екстрений обвал BTC при r=${String.format(Locale.US, "%.2f", coup.corr)}", feePct))
                        toClose.add(pos)
                        continue
                    } else if (pos.dir == "SHORT" && coup.btcEmergency == "PUMP") {
                        alerts.add(buildExitAlert(pos, livePrice, "BTC-PUMP", "Екстрений памп BTC при r=${String.format(Locale.US, "%.2f", coup.corr)}", feePct))
                        toClose.add(pos)
                        continue
                    }
                }

                if (isNewClosedBar) {
                    pos.barsHeld += 1
                    val posInd = if (pos.key == "supertrend" && pos.param != stMultForCoin) {
                        computeIndicatorsAt(bars, closedIdx, pos.param, coin4hDir)
                    } else ind
                    val dyn = checkDynamicExit(pos, closedBar, posInd)
                    if (dyn != null) {
                        alerts.add(buildExitAlert(pos, livePrice, dyn.first, dyn.second, feePct))
                        toClose.add(pos)
                    }
                }
            }
            openPositions.removeAll(toClose)

            // 2B. Check NEW ENTRIES strictly on newly closed candle!
            if (isNewClosedBar) {
                lastBarJson.put(m.sym, closedBar.t)

                fun tryOpen(eval: EvalOut, stratKey: String, paramVal: Double, isIndep: Boolean) {
                    if (!eval.trigger) return
                    val alreadyOpen = openPositions.any { it.sym == m.sym && it.isIndependent == isIndep }
                    if (alreadyOpen) return
                    val slDistPct = abs(eval.entry - eval.sl) / eval.entry * 100.0
                    if (slDistPct > 5.0) return
                    val effRiskPct = slDistPct + feePct
                    val riskUsdTarget = deposit * (riskPct / 100.0)
                    val notionalUsd = min(deposit * maxLev, if (effRiskPct > 0) riskUsdTarget / (effRiskPct / 100.0) else 0.0)
                    val actualRisk = notionalUsd * (effRiskPct / 100.0)
                    val safeLev = max(1, min(maxLev, floor(38.0 / max(0.6, slDistPct)).toInt()))
                    val label = "${stratShort(stratKey)}(${if (paramVal % 1.0 == 0.0) paramVal.toInt().toString() else paramVal.toString()})${if (isIndep) " [НЕЗАЛ.]" else ""}"

                    val pos = OpenPos(
                        id = "${if (isIndep) "TC" else "Q"}_${System.currentTimeMillis()}_${m.short}",
                        sym = m.sym, short = m.short, key = stratKey, param = paramVal,
                        strategyLabel = label, isIndependent = isIndep, dir = eval.dir,
                        entry = eval.entry, origSl = eval.sl, sl = eval.sl,
                        rDist = abs(eval.entry - eval.sl), peakPrice = eval.entry, barsHeld = 0,
                        tpTarget = eval.tpTarget, exitRule = eval.exitRule,
                        notionalUsd = notionalUsd, riskUsd = actualRisk, safeMaxLev = safeLev,
                        openedAt = System.currentTimeMillis()
                    )
                    openPositions.add(pos)

                    val icon = if (isIndep) "🚀" else if (eval.dir == "LONG") "🟢" else "🔴"
                    val hdr = if (isIndep) "НЕЗАЛ. ТРЕНД ВХІД" else "ВХІД"
                    val tpLine = eval.tpTarget?.let { "Ціль 3.5R: <code>${fp(m.sym, it)}</code>\n" } ?: ""
                    val tg = "$icon <b>$hdr: ${m.short} ${eval.dir} — $label</b>\n" +
                        "Вхід: <code>${fp(m.sym, eval.entry)}</code> | SL: <code>${fp(m.sym, eval.sl)}</code> (-${String.format(Locale.US, "%.2f", slDistPct)}%)\n" +
                        tpLine +
                        "📌 ${eval.exitRule}\n" +
                        "🛡️ Лот: $${notionalUsd.toInt()} | Ризик: $${String.format(Locale.US, "%.1f", actualRisk)} | ≤${safeLev}x\n" +
                        "<i>${eval.reason}</i>"

                    alerts.add(
                        AlertMessage(
                            title = "$icon $hdr ${m.short} ${eval.dir} [$label]",
                            shortBody = "Вхід ${fp(m.sym, eval.entry)} | SL ${fp(m.sym, eval.sl)}",
                            telegramHtml = tg,
                            isExit = false
                        )
                    )
                }

                val evPri = evaluateEntry(ctx, m.sym, closedBar, ind, prof, coup)
                tryOpen(evPri, prof.strat, prof.param, false)

                if (trendCfg.enabled && (trendCfg.coins[m.sym] == true) && !(prof.active && prof.strat == "trend_cont")) {
                    val tcProf = CoinProfile(
                        strat = "trend_cont",
                        param = trendCfg.param,
                        dirMode = trendCfg.dirMode,
                        useBtcShield = if (m.sym == "BTCUSDT") false else trendCfg.useBtcShield,
                        active = true,
                        strict4hHtf = trendCfg.strict4hHtf
                    )
                    val evTc = evaluateEntry(ctx, m.sym, closedBar, ind, tcProf, coup)
                    tryOpen(evTc, "trend_cont", trendCfg.param, true)
                }
            }
        }

        saveOpenPositions(ctx, openPositions)
        PrefsStore.saveLastBarTimesJson(ctx, lastBarJson.toString())

        val clock = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val status = "$clock • TF $tf • BTC ${fp("BTCUSDT", btcLivePrice)} ($liveBtcRegime) • Актив: ${openPositions.size}"
        PrefsStore.setLastStatus(ctx, status)
        return ScanSummary(liveBtcRegime, btcLivePrice, openPositions.size, alerts, status)
    }
}
