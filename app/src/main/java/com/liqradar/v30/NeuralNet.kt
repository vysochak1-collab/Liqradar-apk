package com.liqradar.v30

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Справжня багатошарова нейромережа (MLP: 16 -> 24 -> 12 -> 1)
 * з Backpropagation, L2-регуляризацією, урахуванням старших таймфреймів
 * та збереженням досвіду після навчання на 100 000+ свічках і реальних угодах.
 */
class NeuralNet(
    val inputSize: Int = 16,
    val hidden1Size: Int = 24,
    val hidden2Size: Int = 12
) {
    private var w1 = Array(inputSize) { DoubleArray(hidden1Size) }
    private var b1 = DoubleArray(hidden1Size)
    private var w2 = Array(hidden1Size) { DoubleArray(hidden2Size) }
    private var b2 = DoubleArray(hidden2Size)
    private var w3 = DoubleArray(hidden2Size)
    private var b3 = 0.0

    var totalCandlesAnalyzed: Int = 0
    var totalSamplesTrained: Int = 0
        private set
    var pretrainCompleted: Boolean = false
    var liveWins: Int = 0
        private set
    var liveLosses: Int = 0
        private set

    init {
        initWeights()
    }

    private fun initWeights() {
        val rnd = Random(1337)
        val s1 = sqrt(2.0 / inputSize)
        for (i in 0 until inputSize) {
            for (j in 0 until hidden1Size) {
                w1[i][j] = (rnd.nextDouble() * 2.0 - 1.0) * s1
            }
        }
        val s2 = sqrt(2.0 / hidden1Size)
        for (i in 0 until hidden1Size) {
            for (j in 0 until hidden2Size) {
                w2[i][j] = (rnd.nextDouble() * 2.0 - 1.0) * s2
            }
        }
        val s3 = sqrt(2.0 / hidden2Size)
        for (i in 0 until hidden2Size) {
            w3[i] = (rnd.nextDouble() * 2.0 - 1.0) * s3
        }
        b3 = 0.0
    }

    private fun relu(x: Double): Double = if (x > 0.0) x else 0.01 * x
    private fun dRelu(x: Double): Double = if (x > 0.0) 1.0 else 0.01
    private fun sigmoid(x: Double): Double = 1.0 / (1.0 + exp(-x.coerceIn(-20.0, 20.0)))

    fun predict(features: DoubleArray): Double {
        if (features.size != inputSize) return 0.5
        val h1 = DoubleArray(hidden1Size)
        for (j in 0 until hidden1Size) {
            var sum = b1[j]
            for (i in 0 until inputSize) sum += features[i] * w1[i][j]
            h1[j] = relu(sum)
        }
        val h2 = DoubleArray(hidden2Size)
        for (k in 0 until hidden2Size) {
            var sum = b2[k]
            for (j in 0 until hidden1Size) sum += h1[j] * w2[j][k]
            h2[k] = relu(sum)
        }
        var outSum = b3
        for (k in 0 until hidden2Size) outSum += h2[k] * w3[k]
        return sigmoid(outSum)
    }

    fun trainOnOutcome(features: DoubleArray, target: Double, lr: Double = 0.012, countLive: Boolean = true) {
        if (features.size != inputSize) return
        val l2 = 0.0003

        val z1 = DoubleArray(hidden1Size)
        val a1 = DoubleArray(hidden1Size)
        for (j in 0 until hidden1Size) {
            var sum = b1[j]
            for (i in 0 until inputSize) sum += features[i] * w1[i][j]
            z1[j] = sum
            a1[j] = relu(sum)
        }

        val z2 = DoubleArray(hidden2Size)
        val a2 = DoubleArray(hidden2Size)
        for (k in 0 until hidden2Size) {
            var sum = b2[k]
            for (j in 0 until hidden1Size) sum += a1[j] * w2[j][k]
            z2[k] = sum
            a2[k] = relu(sum)
        }

        var z3 = b3
        for (k in 0 until hidden2Size) z3 += a2[k] * w3[k]
        val pred = sigmoid(z3)
        val dz3 = (pred - target).coerceIn(-1.0, 1.0)

        val da2 = DoubleArray(hidden2Size)
        for (k in 0 until hidden2Size) {
            da2[k] = dz3 * w3[k]
            w3[k] -= lr * (dz3 * a2[k] + l2 * w3[k])
        }
        b3 -= lr * dz3

        val dz2 = DoubleArray(hidden2Size)
        for (k in 0 until hidden2Size) {
            dz2[k] = da2[k] * dRelu(z2[k])
        }

        val da1 = DoubleArray(hidden1Size)
        for (j in 0 until hidden1Size) {
            var gradSum = 0.0
            for (k in 0 until hidden2Size) {
                gradSum += dz2[k] * w2[j][k]
                w2[j][k] -= lr * (dz2[k] * a1[j] + l2 * w2[j][k])
            }
            da1[j] = gradSum
        }
        for (k in 0 until hidden2Size) {
            b2[k] -= lr * dz2[k]
        }

        for (j in 0 until hidden1Size) {
            val dz1 = da1[j] * dRelu(z1[j])
            for (i in 0 until inputSize) {
                w1[i][j] -= lr * (dz1 * features[i] + l2 * w1[i][j])
            }
            b1[j] -= lr * dz1
        }

        totalSamplesTrained++
        if (countLive) {
            if (target >= 0.5) liveWins++ else liveLosses++
        }
    }

    fun getLiveWinRate(): Double {
        val total = liveWins + liveLosses
        return if (total == 0) 0.0 else (liveWins.toDouble() / total.toDouble()) * 100.0
    }

    fun serialize(): String {
        val obj = JSONObject()
        obj.put("candles", totalCandlesAnalyzed)
        obj.put("samples", totalSamplesTrained)
        obj.put("pretrained", pretrainCompleted)
        obj.put("wins", liveWins)
        obj.put("losses", liveLosses)
        obj.put("b3", b3)
        obj.put("b1", JSONArray(b1.toList()))
        obj.put("b2", JSONArray(b2.toList()))
        obj.put("w3", JSONArray(w3.toList()))
        val w1Arr = JSONArray()
        for (row in w1) w1Arr.put(JSONArray(row.toList()))
        obj.put("w1", w1Arr)
        val w2Arr = JSONArray()
        for (row in w2) w2Arr.put(JSONArray(row.toList()))
        obj.put("w2", w2Arr)
        return obj.toString()
    }

    fun deserialize(jsonStr: String?) {
        if (jsonStr.isNullOrBlank()) return
        try {
            val obj = JSONObject(jsonStr)
            totalCandlesAnalyzed = obj.optInt("candles", 0)
            totalSamplesTrained = obj.optInt("samples", 0)
            pretrainCompleted = obj.optBoolean("pretrained", false)
            liveWins = obj.optInt("wins", 0)
            liveLosses = obj.optInt("losses", 0)
            b3 = obj.optDouble("b3", 0.0)
            val b1Arr = obj.getJSONArray("b1")
            if (b1Arr.length() != hidden1Size) { initWeights(); return }
            for (i in 0 until hidden1Size) b1[i] = b1Arr.getDouble(i)
            val b2Arr = obj.getJSONArray("b2")
            for (i in 0 until hidden2Size) b2[i] = b2Arr.getDouble(i)
            val w3Arr = obj.getJSONArray("w3")
            for (i in 0 until hidden2Size) w3[i] = w3Arr.getDouble(i)
            val w1Arr = obj.getJSONArray("w1")
            if (w1Arr.length() != inputSize) { initWeights(); return }
            for (i in 0 until inputSize) {
                val row = w1Arr.getJSONArray(i)
                for (j in 0 until hidden1Size) w1[i][j] = row.getDouble(j)
            }
            val w2Arr = obj.getJSONArray("w2")
            for (i in 0 until hidden1Size) {
                val row = w2Arr.getJSONArray(i)
                for (j in 0 until hidden2Size) w2[i][j] = row.getDouble(j)
            }
        } catch (_: Exception) {
            initWeights()
        }
    }
}
