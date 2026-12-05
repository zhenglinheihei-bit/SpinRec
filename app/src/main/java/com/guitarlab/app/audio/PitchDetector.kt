package com.guitarlab.app.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * pYIN 音高检测(概率化 YIN,多阈值投票)。
 * 内部统一降采样到 16kHz 工作(分析精度足够,计算量比 44.1k 降 20 倍),
 * 输出帧时间轴映射回原始采样率。纯 Kotlin,零第三方依赖。
 */
class PitchDetector(
    private val sampleRate: Int,
    private val workRate: Int = 16000
) {

    data class FramePitch(val pitchHz: Float, val voicedProb: Float)

    companion object {
        const val FMIN = 60.0      // B1,覆盖最低人声
        const val FMAX = 1200.0    // D#6
        private const val WORK_FRAME = 1024   // 16kHz 下 64ms
        private const val WORK_HOP = 512      // 16kHz 下 32ms
        private const val BETA_A = 2.0
        private const val BETA_B = 18.0
        private const val N_THRESHOLDS = 60
    }

    /** 输出轴(原始采样率)下每帧对应的采样数,供分段/修音使用 */
    val hopSamplesOut: Double
        get() = WORK_HOP.toDouble() * sampleRate / workRate

    private val tauMin = (workRate / FMAX).toInt()
    private val tauMax = min((workRate / FMIN).toInt(), WORK_FRAME / 2)
    private val thresholds = DoubleArray(N_THRESHOLDS) { (it + 0.5) / N_THRESHOLDS * 0.6 + 0.01 }

    private val thresholdWeights = DoubleArray(N_THRESHOLDS).also {
        var sum = 0.0
        for (i in it.indices) {
            val x = (i + 0.5) / N_THRESHOLDS
            val pdf = betaPdf(x, BETA_A, BETA_B)
            it[i] = pdf; sum += pdf
        }
        for (i in it.indices) it[i] /= sum
    }

    private fun betaPdf(x: Double, a: Double, b: Double): Double {
        return exp(lnGammaln(a + b) - lnGammaln(a) - lnGammaln(b) +
                (a - 1) * ln(x) + (b - 1) * ln(1.0 - x))
    }

    private fun lnGammaln(x: Double): Double {
        val g = 7.0
        val c = doubleArrayOf(
            0.99999999999980993, 676.5203681218851, -1259.1392167224028,
            771.32342877765313, -176.61502916214059, 12.507343278686905,
            -0.13857109526572012, 9.9843695780195716e-6, 1.5056327351493116e-7
        )
        if (x < 0.5) {
            return ln(PI) - ln(kotlin.math.sin(PI * x)) - lnGammaln(1.0 - x)
        }
        var xx = x - 1.0
        var a = c[0]
        val t = xx + g + 0.5
        for (i in 1 until c.size) a += c[i] / (xx + i)
        return 0.5 * ln(2 * PI) + (xx + 0.5) * ln(t) - t + ln(a)
    }

    private fun exp(x: Double) = kotlin.math.exp(x)

    /**
     * 全量检测。samples 为原始采样率单声道 [-1,1] float。
     * @param onFrac 可选进度回调 0~1
     */
    fun detect(samples: FloatArray, onFrac: ((Float) -> Unit)? = null): List<FramePitch> {
        val work = if (sampleRate == workRate) samples
            else AudioDecoder.resampleLinear(samples, sampleRate, workRate)

        val result = ArrayList<FramePitch>((work.size - WORK_FRAME) / WORK_HOP + 1)
        if (work.size < WORK_FRAME) return result

        val diff = DoubleArray(tauMax + 1)
        val cmndf = DoubleArray(tauMax + 1)
        val totalFrames = (work.size - WORK_FRAME) / WORK_HOP

        var frameStart = 0
        var frameIdx = 0
        while (frameStart + WORK_FRAME <= work.size) {
            computeDiff(work, frameStart, diff)
            computeCmndf(diff, cmndf)
            val (tau, voicedProb) = probabilisticPick(cmndf)
            if (tau > 0 && voicedProb > 0.5) {
                val refinedTau = parabolicRefine(cmndf, tau)
                val freq = workRate / refinedTau
                result.add(FramePitch(freq.toFloat(), voicedProb.toFloat()))
            } else {
                result.add(FramePitch(0f, voicedProb.toFloat()))
            }
            frameStart += WORK_HOP
            frameIdx++
            if (onFrac != null && frameIdx % 128 == 0) onFrac(frameIdx.toFloat() / totalFrames)
        }
        if (onFrac != null) onFrac(1f)
        return medianSmooth(result)
    }

    /** 差分函数 d(tau) = Σ (x[j] - x[j+tau])²  */
    private fun computeDiff(x: FloatArray, start: Int, diff: DoubleArray) {
        val w = WORK_FRAME / 2
        diff[0] = 0.0
        for (tau in 1..tauMax) {
            var sum = 0.0
            for (j in start until start + w) {
                val delta = x[j] - x[j + tau].toDouble()
                sum += delta * delta
            }
            diff[tau] = sum
        }
    }

    /** 累计均值归一化 CMNDF */
    private fun computeCmndf(diff: DoubleArray, cmndf: DoubleArray) {
        cmndf[0] = 1.0
        var running = 0.0
        for (tau in 1..tauMax) {
            running += diff[tau]
            cmndf[tau] = if (running > 0) diff[tau] * tau / running else 1.0
        }
    }

    /** 多阈值概率投票:返回 (最优tau, 有声概率) */
    private fun probabilisticPick(cmndf: DoubleArray): Pair<Int, Double> {
        val tauVotes = HashMap<Int, Double>()
        var unvoicedProb = 0.0

        for (k in thresholds.indices) {
            val thr = thresholds[k]
            val w = thresholdWeights[k]
            var found = -1
            var tau = tauMin
            while (tau < tauMax) {
                if (cmndf[tau] < thr) {
                    while (tau + 1 < tauMax && cmndf[tau + 1] < cmndf[tau]) tau++
                    found = tau
                    break
                }
                tau++
            }
            if (found > 0) {
                tauVotes[found] = (tauVotes[found] ?: 0.0) + w
            } else {
                unvoicedProb += w
            }
        }

        if (tauVotes.isEmpty()) return Pair(-1, unvoicedProb.coerceAtMost(1.0))

        var bestTau = -1
        var bestP = 0.0
        for ((tau, p) in tauVotes) {
            if (p > bestP) { bestP = p; bestTau = tau }
        }
        val voiced = (1.0 - unvoicedProb).coerceIn(0.0, 1.0)
        return Pair(bestTau, voiced)
    }

    /** 抛物线插值,返回精化后的 tau(浮点) */
    private fun parabolicRefine(cmndf: DoubleArray, tau: Int): Double {
        if (tau <= tauMin || tau >= tauMax) return tau.toDouble()
        val s0 = cmndf[tau - 1]; val s1 = cmndf[tau]; val s2 = cmndf[tau + 1]
        val denom = 2.0 * (2.0 * s1 - s2 - s0)
        return if (abs(denom) > 1e-12) tau + (s2 - s0) / denom else tau.toDouble()
    }

    /** 中值滤波平滑音高轨迹(窗口5,仅对有声帧) */
    private fun medianSmooth(frames: List<FramePitch>): List<FramePitch> {
        if (frames.size < 5) return frames
        val out = ArrayList<FramePitch>(frames.size)
        val window = FloatArray(5)
        for (i in frames.indices) {
            val f = frames[i]
            if (f.pitchHz <= 0f) { out.add(f); continue }
            var n = 0
            for (d in -2..2) {
                val j = i + d
                if (j in frames.indices && frames[j].pitchHz > 0f) {
                    window[n++] = frames[j].pitchHz
                }
            }
            if (n >= 3) {
                val valid = window.copyOf(n)
                valid.sort()
                out.add(FramePitch(valid[n / 2], f.voicedProb))
            } else {
                out.add(f)
            }
        }
        return out
    }
}

/** 音高 <-> 音名/MIDI 工具 */
object PitchMath {
    const val A4 = 440.0

    fun hzToMidi(hz: Float): Double = 69.0 + 12.0 * log2(hz / A4)

    fun midiToHz(midi: Double): Double = A4 * Math.pow(2.0, (midi - 69.0) / 12.0)

    private val NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    fun midiToName(midi: Double): String {
        val m = midi.roundToInt()
        return NAMES[Math.floorMod(m, 12)] + (m / 12 - 1)
    }

    /** 唱名(固定调 C) */
    fun midiToSolfège(midi: Double): String {
        val m = midi.roundToInt()
        val idx = Math.floorMod(m, 12)
        val sol = arrayOf("do", "do#", "re", "re#", "mi", "fa", "fa#", "sol", "sol#", "la", "la#", "si")
        return sol[idx]
    }
}
