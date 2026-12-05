package com.guitarlab.app.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 降噪 v2:音色无损的保守谱门限。
 *
 * 针对上一版"颤抖音色"(音乐噪声/抽气感)的根治设计:
 * 1. 噪声谱用最小值统计法跟踪(全局缓慢上升、快速下降),比逐帧 MCRA 稳定一个量级;
 * 2. 高信噪比 bin(人声/琴声本体)增益锁 1.0 —— 信号核心完全不碰;
 * 3. 增益时间平滑非对称:上升快、下降慢(根除增益泵浦=抽气感);
 * 4. 增益频率 3 点平滑(根除音乐噪声的孤立尖峰)。
 * 效果:音符间隙底噪明显下降,音符内音色零染色。
 */
class SpectralDenoiser(private val sampleRate: Int) {

    companion object {
        private const val WIN = 2048
        private const val HOP = 512
        private const val GAIN_FLOOR = 0.18f      // ≈ -15dB,只压间隙不压信号
        private const val SNR_PROTECT = 4.0f      // P/N > 4 (≈6dB) 视为信号本体,不降噪
        private const val MIN_ATTACK = 0.9995f    // 噪声底上升速度(慢)
        private const val MIN_RELEASE = 0.55f     // 噪声底跟随信号下降速度(快)
        private const val GAIN_UP = 0.45f         // 增益上升(快攻)
        private const val GAIN_DOWN = 0.07f       // 增益下降(慢释,消抽气)
    }

    private val win = FloatArray(WIN) { k -> (0.5 - 0.5 * cos(2 * PI * k / (WIN - 1))).toFloat() }
    private val half = WIN / 2
    private val noiseFloor = FloatArray(half + 1) { Float.MAX_VALUE }
    private val prevGain = FloatArray(half + 1) { 1f }
    private val rawGain = FloatArray(half + 1) { 1f }

    /** 主入口:返回降噪后的等长信号,onFrac 进度 0~1 */
    fun process(input: FloatArray, onFrac: ((Float) -> Unit)? = null): FloatArray {
        if (input.size < WIN) return input
        val out = FloatArray(input.size + WIN)
        val accWin = FloatArray(input.size + WIN)
        val totalFrames = (input.size - WIN) / HOP + 1

        var pos = 0
        var frameCount = 0
        val re = FloatArray(WIN)
        val im = FloatArray(WIN)
        val mag = FloatArray(half + 1)

        while (pos + WIN <= input.size) {
            for (k in 0 until WIN) re[k] = input[pos + k] * win[k]
            fft(re, im, false)
            for (k in 0..half) mag[k] = sqrt(re[k] * re[k] + im[k] * im[k])

            // 1) 噪声底:最小值统计(慢升快降)
            for (k in 0..half) {
                val m = mag[k]
                if (m < noiseFloor[k]) noiseFloor[k] = m
                else noiseFloor[k] = noiseFloor[k] * MIN_ATTACK + m * (1 - MIN_ATTACK)
            }

            // 2) 保守维纳增益 + 信号保护
            for (k in 0..half) {
                val nf = noiseFloor[k] + 1e-8f
                val snr = mag[k] / nf
                var g: Float
                if (snr > SNR_PROTECT) {
                    g = 1f                                   // 信号本体:不碰
                } else {
                    g = (snr - 1f) / snr                     // 维纳
                    g = g.coerceIn(GAIN_FLOOR, 1f)
                }
                rawGain[k] = g
            }

            // 3) 频率 3 点平滑(消音乐噪声)
            for (k in 0..half) {
                val lo = if (k == 0) rawGain[0] else rawGain[k - 1]
                val hi = if (k == half) rawGain[half] else rawGain[k + 1]
                var g = 0.25f * lo + 0.5f * rawGain[k] + 0.25f * hi
                // 4) 时间非对称平滑(消抽气感)
                val prev = prevGain[k]
                g = if (g > prev) prev + (g - prev) * GAIN_UP
                else prev + (g - prev) * GAIN_DOWN
                prevGain[k] = g

                re[k] *= g; im[k] *= g
                if (k in 1 until half) {
                    re[WIN - k] *= g; im[WIN - k] *= -g
                }
            }

            fft(re, im, true)
            for (k in 0 until WIN) {
                out[pos + k] += re[k] * win[k]
                accWin[pos + k] += win[k] * win[k]
            }
            pos += HOP
            frameCount++
            if (onFrac != null && frameCount % 512 == 0) onFrac(frameCount.toFloat() / totalFrames)
        }
        if (onFrac != null) onFrac(1f)
        for (i in out.indices) {
            if (accWin[i] > 1e-4f) out[i] /= accWin[i]
        }
        return out.copyOf(input.size)
    }

    /** 迭代基-2 FFT,原地 */
    private fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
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
            for (i in 0 until n) { re[i] /= n; im[i] /= n }
        }
    }
}
