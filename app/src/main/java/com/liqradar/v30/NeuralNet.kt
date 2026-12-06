package com.liqradar.v30

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

data class TradeMemory(
    val features: DoubleArray,
    val target: Double
)

/**
 * Потужна глибока нейромережа (Deep MLP: 16 -> 32 -> 16 -> 8 -> 1)
 * - Оптимізатор Adam (Adaptive Moment Estimation)
 * - Постійна пам'ять на 800 угод (Experience Replay Buffer) із збереженням на диск
 * - Навчання на помилках (TP/SL) + L2-регуляризація + Gradient Clipping
 */
class NeuralNet(
    val inputSize: Int = 16,
    val h1Size: Int = 32,
    val h2Size: Int = 16,
    val h3Size: Int = 8
) {
    private var w1 = Array(inputSize) { DoubleArray(h1Size) }
    private var b1 = DoubleArray(h1Size)
    private var w2 = Array(h1Size) { DoubleArray(h2Size) }
    private var b2 = DoubleArray(h2Size)
    private var w3 = Array(h2Size) { DoubleArray(h3Size) }
    private var b3 = DoubleArray(h3Size)
    private var w4 = DoubleArray(h3Size)
    private var b4 = 0.0

    // Adam moments
    private var mw1 = Array(inputSize) { DoubleArray(h1Size) }
    private var vw1 = Array(inputSize) { DoubleArray(h1Size) }
    private var mb1 = DoubleArray(h1Size)
    private var vb1 = DoubleArray(h1Size)

    private var mw2 = Array(h1Size) { DoubleArray(h2Size) }
    private var vw2 = Array(h1Size) { DoubleArray(h2Size) }
    private var mb2 = DoubleArray(h2Size)
    private var vb2 = DoubleArray(h2Size)

    private var mw3 = Array(h2Size) { DoubleArray(h3Size) }
    private var vw3 = Array(h2Size) { DoubleArray(h3Size) }
    private var mb3 = DoubleArray(h3Size)
    private var vb3 = DoubleArray(h3Size)

    private var mw4 = DoubleArray(h3Size)
    private var vw4 = DoubleArray(h3Size)
    private var mb4 = 0.0
    private var vb4 = 0.0

    private var adamStep: Int = 0

    // Пам'ять на 800 останніх угод (Experience Replay)
    private val maxMemorySize = 800
    private val replayBuffer = ArrayDeque<TradeMemory>(maxMemorySize + 10)
    private val rnd = Random(2026)

    var totalCandlesAnalyzed: Int = 0
    var totalSamplesTrained: Int = 0
        private set
    var pretrainCompleted: Boolean = false
    var wins: Int = 0
        private set
    var losses: Int = 0
        private set

    init {
        initWeights()
    }

    private fun initWeights() {
        val r = Random(42069)
        fun heInit(rows: Int, cols: Int): Array<DoubleArray> {
            val scale = sqrt(2.0 / rows)
            return Array(rows) { DoubleArray(cols) { (r.nextDouble() * 2.0 - 1.0) * scale } }
        }
        w1 = heInit(inputSize, h1Size)
        w2 = heInit(h1Size, h2Size)
        w3 = heInit(h2Size, h3Size)
        val s4 = sqrt(2.0 / h3Size)
        w4 = DoubleArray(h3Size) { (r.nextDouble() * 2.0 - 1.0) * s4 }
        b1 = DoubleArray(h1Size)
        b2 = DoubleArray(h2Size)
        b3 = DoubleArray(h3Size)
        b4 = 0.0
        adamStep = 0
    }

    private fun act(x: Double): Double = if (x > 0.0) x else 0.02 * x
    private fun dAct(x: Double): Double = if (x > 0.0) 1.0 else 0.02
    private fun sigmoid(x: Double): Double = 1.0 / (1.0 + exp(-x.coerceIn(-20.0, 20.0)))

    fun predict(features: DoubleArray): Double {
        if (features.size != inputSize) return 0.5
        val a1 = DoubleArray(h1Size)
        for (j in 0 until h1Size) {
            var s = b1[j]
            for (i in 0 until inputSize) s += features[i] * w1[i][j]
            a1[j] = act(s)
        }
        val a2 = DoubleArray(h2Size)
        for (k in 0 until h2Size) {
            var s = b2[k]
            for (j in 0 until h1Size) s += a1[j] * w2[j][k]
            a2[k] = act(s)
        }
        val a3 = DoubleArray(h3Size)
        for (m in 0 until h3Size) {
            var s = b3[m]
            for (k in 0 until h2Size) s += a2[k] * w3[k][m]
            a3[m] = act(s)
        }
        var z4 = b4
        for (m in 0 until h3Size) z4 += a3[m] * w4[m]
        return sigmoid(z4)
    }

    /**
     * Навчання на результаті угоди + запис у пам'ять (до 800 угод).
     * При реальному закритті (countLive = true) робить Experience Replay по пам'яті.
     */
    fun trainOnOutcome(features: DoubleArray, target: Double, lr: Double = 0.003, countLive: Boolean = true) {
        if (features.size != inputSize) return

        stepAdam(features, target, lr)
        totalSamplesTrained++

        if (replayBuffer.size >= maxMemorySize) {
            replayBuffer.removeFirst()
        }
        replayBuffer.addLast(TradeMemory(features.copyOf(), target))

        if (countLive) {
            if (target >= 0.5) wins++ else losses++
            // Посилена корекція на реальній помилці/успіху + повторення з пам'яті 800 угод
            stepAdam(features, target, lr * 1.25)
            val replayBatch = minOf(16, replayBuffer.size)
            for (k in 0 until replayBatch) {
                val sample = replayBuffer[rnd.nextInt(replayBuffer.size)]
                stepAdam(sample.features, sample.target, lr * 0.5)
            }
        }
    }

    private fun stepAdam(features: DoubleArray, target: Double, lr: Double) {
        adamStep++
        val beta1 = 0.9
        val beta2 = 0.999
        val eps = 1e-8
        val l2 = 0.0002
        val bc1 = 1.0 - beta1.pow(adamStep.coerceAtMost(5000))
        val bc2 = 1.0 - beta2.pow(adamStep.coerceAtMost(5000))

        val z1 = DoubleArray(h1Size)
        val a1 = DoubleArray(h1Size)
        for (j in 0 until h1Size) {
            var s = b1[j]
            for (i in 0 until inputSize) s += features[i] * w1[i][j]
            z1[j] = s; a1[j] = act(s)
        }

        val z2 = DoubleArray(h2Size)
        val a2 = DoubleArray(h2Size)
        for (k in 0 until h2Size) {
            var s = b2[k]
            for (j in 0 until h1Size) s += a1[j] * w2[j][k]
            z2[k] = s; a2[k] = act(s)
        }

        val z3 = DoubleArray(h3Size)
        val a3 = DoubleArray(h3Size)
        for (m in 0 until h3Size) {
            var s = b3[m]
            for (k in 0 until h2Size) s += a2[k] * w3[k][m]
            z3[m] = s; a3[m] = act(s)
        }

        var z4 = b4
        for (m in 0 until h3Size) z4 += a3[m] * w4[m]
        val pred = sigmoid(z4)
        val dz4 = (pred - target).coerceIn(-1.0, 1.0)

        val da3 = DoubleArray(h3Size)
        for (m in 0 until h3Size) {
            da3[m] = dz4 * w4[m]
            val g = (dz4 * a3[m] + l2 * w4[m]).coerceIn(-1.5, 1.5)
            mw4[m] = beta1 * mw4[m] + (1.0 - beta1) * g
            vw4[m] = beta2 * vw4[m] + (1.0 - beta2) * g * g
            w4[m] -= lr * (mw4[m] / bc1) / (sqrt(vw4[m] / bc2) + eps)
        }
        mb4 = beta1 * mb4 + (1.0 - beta1) * dz4
        vb4 = beta2 * vb4 + (1.0 - beta2) * dz4 * dz4
        b4 -= lr * (mb4 / bc1) / (sqrt(vb4 / bc2) + eps)

        val dz3 = DoubleArray(h3Size) { m -> (da3[m] * dAct(z3[m])).coerceIn(-1.5, 1.5) }
        val da2 = DoubleArray(h2Size)
        for (k in 0 until h2Size) {
            var gs = 0.0
            for (m in 0 until h3Size) {
                gs += dz3[m] * w3[k][m]
                val g = (dz3[m] * a2[k] + l2 * w3[k][m]).coerceIn(-1.5, 1.5)
                mw3[k][m] = beta1 * mw3[k][m] + (1.0 - beta1) * g
                vw3[k][m] = beta2 * vw3[k][m] + (1.0 - beta2) * g * g
                w3[k][m] -= lr * (mw3[k][m] / bc1) / (sqrt(vw3[k][m] / bc2) + eps)
            }
            da2[k] = gs
        }
        for (m in 0 until h3Size) {
            mb3[m] = beta1 * mb3[m] + (1.0 - beta1) * dz3[m]
            vb3[m] = beta2 * vb3[m] + (1.0 - beta2) * dz3[m] * dz3[m]
            b3[m] -= lr * (mb3[m] / bc1) / (sqrt(vb3[m] / bc2) + eps)
        }

        val dz2 = DoubleArray(h2Size) { k -> (da2[k] * dAct(z2[k])).coerceIn(-1.5, 1.5) }
        val da1 = DoubleArray(h1Size)
        for (j in 0 until h1Size) {
            var gs = 0.0
            for (k in 0 until h2Size) {
                gs += dz2[k] * w2[j][k]
                val g = (dz2[k] * a1[j] + l2 * w2[j][k]).coerceIn(-1.5, 1.5)
                mw2[j][k] = beta1 * mw2[j][k] + (1.0 - beta1) * g
                vw2[j][k] = beta2 * vw2[j][k] + (1.0 - beta2) * g * g
                w2[j][k] -= lr * (mw2[j][k] / bc1) / (sqrt(vw2[j][k] / bc2) + eps)
            }
            da1[j] = gs
        }
        for (k in 0 until h2Size) {
            mb2[k] = beta1 * mb2[k] + (1.0 - beta1) * dz2[k]
            vb2[k] = beta2 * vb2[k] + (1.0 - beta2) * dz2[k] * dz2[k]
            b2[k] -= lr * (mb2[k] / bc1) / (sqrt(vb2[k] / bc2) + eps)
        }

        for (j in 0 until h1Size) {
            val dz1 = (da1[j] * dAct(z1[j])).coerceIn(-1.5, 1.5)
            for (i in 0 until inputSize) {
                val g = (dz1 * features[i] + l2 * w1[i][j]).coerceIn(-1.5, 1.5)
                mw1[i][j] = beta1 * mw1[i][j] + (1.0 - beta1) * g
                vw1[i][j] = beta2 * vw1[i][j] + (1.0 - beta2) * g * g
                w1[i][j] -= lr * (mw1[i][j] / bc1) / (sqrt(vw1[i][j] / bc2) + eps)
            }
            mb1[j] = beta1 * mb1[j] + (1.0 - beta1) * dz1
            vb1[j] = beta2 * vb1[j] + (1.0 - beta2) * dz1 * dz1
            b1[j] -= lr * (mb1[j] / bc1) / (sqrt(vb1[j] / bc2) + eps)
        }
    }

    fun getWinRate(): Double {
        val total = wins + losses
        return if (total == 0) 0.0 else (wins.toDouble() / total.toDouble()) * 100.0
    }

    fun serialize(): String {
        val obj = JSONObject()
        obj.put("ver", 34)
        obj.put("candles", totalCandlesAnalyzed)
        obj.put("samples", totalSamplesTrained)
        obj.put("pretrained", pretrainCompleted)
        obj.put("wins", wins)
        obj.put("losses", losses)
        obj.put("adamStep", adamStep)
        obj.put("b4", b4)
        obj.put("b1", JSONArray(b1.toList()))
        obj.put("b2", JSONArray(b2.toList()))
        obj.put("b3", JSONArray(b3.toList()))
        obj.put("w4", JSONArray(w4.toList()))
        fun matToJson(m: Array<DoubleArray>): JSONArray {
            val a = JSONArray()
            for (r in m) a.put(JSONArray(r.toList()))
            return a
        }
        obj.put("w1", matToJson(w1))
        obj.put("w2", matToJson(w2))
        obj.put("w3", matToJson(w3))
        return obj.toString()
    }

    fun deserialize(jsonStr: String?) {
        if (jsonStr.isNullOrBlank()) return
        try {
            val obj = JSONObject(jsonStr)
            if (obj.optInt("ver", 0) != 34) { initWeights(); return }
            totalCandlesAnalyzed = obj.optInt("candles", 0)
            totalSamplesTrained = obj.optInt("samples", 0)
            pretrainCompleted = obj.optBoolean("pretrained", false)
            wins = obj.optInt("wins", 0)
            losses = obj.optInt("losses", 0)
            adamStep = obj.optInt("adamStep", 0)
            b4 = obj.optDouble("b4", 0.0)
            fun readArr(key: String, dst: DoubleArray) {
                val arr = obj.getJSONArray(key)
                for (i in 0 until minOf(dst.size, arr.length())) dst[i] = arr.getDouble(i)
            }
            fun readMat(key: String, dst: Array<DoubleArray>) {
                val arr = obj.getJSONArray(key)
                for (i in 0 until minOf(dst.size, arr.length())) {
                    val row = arr.getJSONArray(i)
                    for (j in 0 until minOf(dst[i].size, row.length())) dst[i][j] = row.getDouble(j)
                }
            }
            readArr("b1", b1); readArr("b2", b2); readArr("b3", b3); readArr("w4", w4)
            readMat("w1", w1); readMat("w2", w2); readMat("w3", w3)
        } catch (_: Exception) {
            initWeights()
        }
    }

    fun serializeMemory(): String {
        val arr = JSONArray()
        for (m in replayBuffer) {
            val item = JSONObject()
            item.put("t", m.target)
            item.put("f", JSONArray(m.features.toList()))
            arr.put(item)
        }
        return arr.toString()
    }

    fun deserializeMemory(jsonStr: String?) {
        if (jsonStr.isNullOrBlank()) return
        try {
            val arr = JSONArray(jsonStr)
            replayBuffer.clear()
            for (i in 0 until minOf(maxMemorySize, arr.length())) {
                val item = arr.getJSONObject(i)
                val fArr = item.getJSONArray("f")
                if (fArr.length() == inputSize) {
                    val f = DoubleArray(inputSize) { idx -> fArr.getDouble(idx) }
                    replayBuffer.addLast(TradeMemory(f, item.getDouble("t")))
                }
            }
        } catch (_: Exception) {
        }
    }
}
