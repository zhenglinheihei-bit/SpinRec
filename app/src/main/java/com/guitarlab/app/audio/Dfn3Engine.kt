package com.guitarlab.app.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * DeepFilterNet3 神经降噪引擎(libDF 完整移植)。
 * 48kHz / FFT960 / hop480 / 32 ERB 带 / 96 频点 5 阶 Deep Filtering。
 * 公式与 Rikorose/DeepFilterNet libDF 逐项对齐,并经 Python 参考实现验证。
 * 分段推理(每段 512 帧≈10s),特征归一化状态跨段延续。
 */
class Dfn3Engine(context: Context) : AutoCloseable {

    companion object {
        const val SR = 48000
        const val FFT = 960
        const val HOP = 480
        const val NF = FFT / 2 + 1          // 481
        const val NB_ERB = 32
        const val NB_DF = 96
        const val ORDER = 5
        const val LOOKAHEAD = 2
        const val ALPHA = 0.99f
        const val SEG = 512                  // 每段帧数(≈10.2s)

        // erb_fb(48000, 960, 32, 2) 预计算(与 libDF 一致,和为 481)
        val ERB = intArrayOf(
            2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 5, 5, 7, 7, 8, 10, 12,
            13, 15, 18, 20, 24, 28, 31, 37, 42, 50, 56, 67
        )
        val ERB_OFF = IntArray(NB_ERB + 1).also {
            for (i in 0 until NB_ERB) it[i + 1] = it[i] + ERB[i]
        }

        // Vorbis 窗: sin(π/2·sin²(π(i+0.5)/960))
        val WINDOW = FloatArray(FFT) { i ->
            val s = sin(PI * (i + 0.5) / FFT)
            sin(PI / 2 * s * s).toFloat()
        }
        const val WNORM = 1f / 960f          // 1/(FFT²/(2·HOP)) = 1/960

        private fun freq2erb(f: Double) = 9.265 * ln(1 + f / (24.7 * 9.265))
    }

    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(4)
    }
    private val enc: OrtSession
    private val erbDec: OrtSession
    private val dfDec: OrtSession
    private val fft = BluesteinFft(FFT)

    init {
        val assets = context.applicationContext.assets
        enc = assets.open("dfn3/enc.onnx").use { assetsBytes -> env.createSession(assetsBytes.readBytes(), opts) }
        erbDec = context.applicationContext.assets.open("dfn3/erb_dec.onnx").use { env.createSession(it.readBytes(), opts) }
        dfDec = context.applicationContext.assets.open("dfn3/df_dec.onnx").use { env.createSession(it.readBytes(), opts) }
    }

    /** 主入口:输入 48kHz 单声道 float,输出等长降噪信号 */
    fun process(input: FloatArray, onFrac: (Float) -> Unit = {}): FloatArray {
        val n = input.size
        if (n < FFT) return input
        val t = (n + HOP - 1) / HOP

        // ---- 1. STFT ----
        val specRe = FloatArray(t * NF)
        val specIm = FloatArray(t * NF)
        val padded = FloatArray(n + FFT)     // 尾部补零保证末帧完整
        input.copyInto(padded, 0, 0, n)
        val block = FloatArray(FFT)
        val oRe = FloatArray(NF); val oIm = FloatArray(NF)
        for (i in 0 until t) {
            val start = i * HOP
            for (k in 0 until FFT) block[k] = padded[start + k] * WINDOW[k]
            fft.forwardReal(block, oRe, oIm)
            val off = i * NF
            for (f in 0 until NF) {
                specRe[off + f] = oRe[f] * WNORM
                specIm[off + f] = oIm[f] * WNORM
            }
        }

        // ---- 2. 特征状态(跨段延续)----
        val mState = FloatArray(NB_ERB) { (-60.0 + (-90.0 + 60.0) * it / (NB_ERB - 1)).toFloat() }
        val uState = FloatArray(NB_DF) { (0.001 + (0.0001 - 0.001) * it / (NB_DF - 1)).toFloat() }

        // ---- 3. 增强谱 ----
        val enhRe = FloatArray(t * NF)
        val enhIm = FloatArray(t * NF)

        var segStart = 0
        while (segStart < t) {
            val segLen = minOf(SEG, t - segStart)

            // 3a. 特征(带状态递推)
            val featErb = FloatArray(segLen * NB_ERB)
            val featSpec = FloatArray(2 * segLen * NB_DF)   // [2][T][96]
            val bands = FloatArray(NB_ERB)
            for (j in 0 until segLen) {
                val i = segStart + j
                val off = i * NF
                // ERB
                for (b in 0 until NB_ERB) {
                    var acc = 0.0
                    val p0 = ERB_OFF[b]; val p1 = ERB_OFF[b + 1]
                    for (f in p0 until p1) {
                        val re = specRe[off + f]; val im = specIm[off + f]
                        acc += (re * re + im * im).toDouble()
                    }
                    bands[b] = (acc / (p1 - p0)).toFloat()
                }
                for (b in 0 until NB_ERB) {
                    val logVal = ln((bands[b] + 1e-10f).toDouble()) / ln(10.0) * 10.0
                    val sNew = (logVal * (1 - ALPHA) + mState[b] * ALPHA).toFloat()
                    mState[b] = sNew
                    featErb[j * NB_ERB + b] = ((logVal - sNew) / 40.0).toFloat()
                }
                // 复数特征(前 96 bin,unit norm)
                for (f in 0 until NB_DF) {
                    val re = specRe[off + f]; val im = specIm[off + f]
                    val mag2 = re * re + im * im
                    val sNew = mag2 * (1 - ALPHA) + uState[f] * ALPHA
                    uState[f] = sNew
                    val inv = 1f / sqrt(sNew.coerceAtLeast(1e-12f))
                    featSpec[f * segLen + j] = re * inv                          // re 平面
                    featSpec[segLen * NB_DF + f * segLen + j] = im * inv         // im 平面
                }
            }

            // 3b. 推理
            val encOut = runSession(enc,
                mapOf(
                    "feat_erb" to tensor(featErb, 1, 1, segLen, NB_ERB),
                    "feat_spec" to tensor(featSpec, 1, 2, segLen, NB_DF)
                ),
                listOf("e0", "e1", "e2", "e3", "emb", "c0", "lsnr"))
            val e0 = encOut[0]; val e1 = encOut[1]; val e2 = encOut[2]; val e3 = encOut[3]
            val emb = encOut[4]; val c0 = encOut[5]; val lsnr = encOut[6]
            val m = runSession(erbDec,
                mapOf(
                    "emb" to tensor(emb, 1, segLen, 512),
                    "e3" to tensor(e3, 1, 64, segLen, 8),
                    "e2" to tensor(e2, 1, 64, segLen, 8),
                    "e1" to tensor(e1, 1, 64, segLen, 16),
                    "e0" to tensor(e0, 1, 64, segLen, 32)
                ),
                listOf("m"))[0]
            val coefs = runSession(dfDec,
                mapOf(
                    "emb" to tensor(emb, 1, segLen, 512),
                    "c0" to tensor(c0, 1, 64, segLen, NB_DF)
                ),
                listOf("coefs"))[0]

            // 3c. 应用增益 + DF
            val g = FloatArray(NF)
            for (j in 0 until segLen) {
                val tt = segStart + j
                val src = tt - LOOKAHEAD
                if (src < 0) continue
                val ls = lsnr[j]
                val sOff = src * NF
                when {
                    ls < -10f -> { /* enh 保持 0 */ continue }
                    ls > 30f -> {
                        System.arraycopy(specRe, sOff, enhRe, sOff, NF)
                        System.arraycopy(specIm, sOff, enhIm, sOff, NF)
                        continue
                    }
                }
                // ERB gains 插值到全 bin
                for (b in 0 until NB_ERB) {
                    val gv = m[j * NB_ERB + b]
                    for (f in ERB_OFF[b] until ERB_OFF[b + 1]) g[f] = gv
                }
                val eOff = src * NF
                for (f in 0 until NF) {
                    enhRe[eOff + f] = specRe[sOff + f] * g[f]
                    enhIm[eOff + f] = specIm[sOff + f] * g[f]
                }
                // DF(低 96 bin,lsnr ≤ 20 时)
                if (ls <= 20f) {
                    for (f in 0 until NB_DF) {
                        var accRe = 0f; var accIm = 0f
                        for (k in 0 until ORDER) {
                            val xi = tt - ORDER + 1 + k
                            if (xi < 0) continue
                            val cBase = ((j) * NB_DF + f) * (ORDER * 2) + k * 2
                            val cRe = coefs[cBase]; val cIm = coefs[cBase + 1]
                            val xOff = xi * NF
                            val xRe = specRe[xOff + f]; val xIm = specIm[xOff + f]
                            accRe += xRe * cRe - xIm * cIm
                            accIm += xRe * cIm + xIm * cRe
                        }
                        enhRe[eOff + f] = accRe
                        enhIm[eOff + f] = accIm
                    }
                }
            }
            onFrac((segStart + segLen).toFloat() / t)
            segStart += segLen
        }

        // ---- 4. ISTFT(overlap-add)----
        val out = FloatArray(t * HOP)
        val mem = FloatArray(HOP)
        val iRe = FloatArray(NF); val iIm = FloatArray(NF)
        val y = FloatArray(FFT)
        for (i in 0 until t) {
            val off = i * NF
            for (f in 0 until NF) { iRe[f] = enhRe[off + f]; iIm[f] = enhIm[off + f] }
            fft.inverse(iRe, iIm, y)
            for (k in 0 until FFT) y[k] *= WINDOW[k]
            for (k in 0 until HOP) out[i * HOP + k] = y[k] + mem[k]
            System.arraycopy(y, HOP, mem, 0, HOP)
        }

        // 前 LOOKAHEAD 帧(960 样本)enh 未写 → 用原声补;尾部对齐截断
        val result = FloatArray(n)
        val head = minOf(LOOKAHEAD * HOP, n)
        System.arraycopy(input, 0, result, 0, head)
        val bodyLen = minOf(n - head, out.size - head)
        if (bodyLen > 0) System.arraycopy(out, head, result, head, bodyLen)
        return result
    }

    // ---- ONNX 工具 ----

    private fun tensor(data: FloatArray, vararg shape: Int): OnnxTensor {
        val buf = ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        buf.put(data).rewind()
        return OnnxTensor.createTensor(env, buf, shape.map { it.toLong() }.toLongArray())
    }

    private fun runSession(
        session: OrtSession,
        inputs: Map<String, OnnxTensor>,
        outputNames: List<String>
    ): List<FloatArray> {
        val outs = session.run(inputs, LinkedHashSet(outputNames))
        val result = ArrayList<FloatArray>(outputNames.size)
        for (name in outputNames) {
            val t = (outs.get(name).get() as OnnxTensor)
            val fb = t.floatBuffer
            val arr = FloatArray(fb.remaining())
            fb.get(arr)
            result.add(arr)
            t.close()
        }
        outs.close()
        inputs.values.forEach { runCatching { it.close() } }
        return result
    }

    override fun close() {
        runCatching { enc.close() }
        runCatching { erbDec.close() }
        runCatching { dfDec.close() }
        runCatching { opts.close() }
    }
}
