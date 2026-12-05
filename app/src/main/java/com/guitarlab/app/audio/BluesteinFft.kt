package com.guitarlab.app.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 原地 radix-2 复数 FFT;inverse=true 时含 1/n 归一化 */
object Fft2 {
    fun transform(re: FloatArray, im: FloatArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = 2 * PI / len * (if (inverse) 1.0 else -1.0)
            val wRe = cos(ang).toFloat(); val wIm = sin(ang).toFloat()
            var start = 0
            while (start < n) {
                var curRe = 1f; var curIm = 0f
                for (k in 0 until len / 2) {
                    val uRe = re[start + k]; val uIm = im[start + k]
                    val vRe = re[start + k + len / 2] * curRe - im[start + k + len / 2] * curIm
                    val vIm = re[start + k + len / 2] * curIm + im[start + k + len / 2] * curRe
                    re[start + k] = uRe + vRe; im[start + k] = uIm + vIm
                    re[start + k + len / 2] = uRe - vRe; im[start + k + len / 2] = uIm - vIm
                    val nRe = curRe * wRe - curIm * wIm
                    curIm = curRe * wIm + curIm * wRe; curRe = nRe
                }
                start += len
            }
            len = len shl 1
        }
        if (inverse) {
            val inv = 1f / n
            for (i in 0 until n) { re[i] *= inv; im[i] *= inv }
        }
    }
}

/**
 * Bluestein 任意长度 N 复数 FFT(N=960 非 2 的幂,内部用 M=2048 radix-2)。
 * forward: DFT 定义(无归一化);inverse: 时域输出,含 1/N。
 */
class BluesteinFft(val n: Int) {
    private val m = generateSequence(2) { it * 2 }.first { it >= 2 * n - 1 }
    private val chirpRe = FloatArray(n)   // e^{-iπk²/n}
    private val chirpIm = FloatArray(n)
    private val cRe = FloatArray(m)       // 周期化卷积核的 FFT_M
    private val cIm = FloatArray(m)
    private val wr = FloatArray(m)
    private val wi = FloatArray(m)

    init {
        for (k in 0 until n) {
            val ang = PI * ((k.toLong() * k) % (2L * n)).toDouble() / n
            chirpRe[k] = cos(ang).toFloat(); chirpIm[k] = (-sin(ang)).toFloat()
        }
        for (k in 0 until n) {
            val ang = PI * ((k.toLong() * k) % (2L * n)).toDouble() / n
            val cr = cos(ang).toFloat(); val ci = sin(ang).toFloat()   // e^{+iπk²/n}
            cRe[k] = cr; cIm[k] = ci
            if (k > 0) { cRe[m - k] = cr; cIm[m - k] = ci }
        }
        Fft2.transform(cRe, cIm, false)
    }

    /** 实数输入 x[n] → 前 n 个 DFT bin(yRe/yIm 长度 ≥ n) */
    fun forwardReal(x: FloatArray, yRe: FloatArray, yIm: FloatArray) = forwardComplex(x, null, yRe, yIm)

    /** 复数输入 → n 个 DFT bin */
    fun forwardComplex(xRe: FloatArray, xIm: FloatArray?, yRe: FloatArray, yIm: FloatArray) {
        for (i in 0 until m) { wr[i] = 0f; wi[i] = 0f }
        if (xIm == null) {
            for (i in 0 until n) { wr[i] = xRe[i] * chirpRe[i]; wi[i] = xRe[i] * chirpIm[i] }
        } else {
            for (i in 0 until n) {
                wr[i] = xRe[i] * chirpRe[i] - xIm[i] * chirpIm[i]
                wi[i] = xRe[i] * chirpIm[i] + xIm[i] * chirpRe[i]
            }
        }
        applyConv()
        for (k in 0 until n) {
            yRe[k] = chirpRe[k] * wr[k] - chirpIm[k] * wi[k]
            yIm[k] = chirpRe[k] * wi[k] + chirpIm[k] * wr[k]
        }
    }

    /** n 个复数 bin → 实数时域输出(1/n 归一化,共轭对称输入时虚部≈0) */
    fun inverse(xRe: FloatArray, xIm: FloatArray, out: FloatArray) {
        for (i in 0 until m) { wr[i] = 0f; wi[i] = 0f }
        for (i in 0 until n) {
            val cr = xRe[i]; val ci = -xIm[i]            // conj(X)
            wr[i] = cr * chirpRe[i] - ci * chirpIm[i]
            wi[i] = cr * chirpIm[i] + ci * chirpRe[i]
        }
        applyConv()
        val inv = 1f / n
        for (k in 0 until n) {
            // conj(DFT(conj X)[k]) / N
            out[k] = (chirpRe[k] * wr[k] - chirpIm[k] * wi[k]) * inv
        }
    }

    private fun applyConv() {
        Fft2.transform(wr, wi, false)
        for (i in 0 until m) {
            val r = wr[i] * cRe[i] - wi[i] * cIm[i]
            val im = wr[i] * cIm[i] + wi[i] * cRe[i]
            wr[i] = r; wi[i] = im
        }
        Fft2.transform(wr, wi, true)
    }
}
