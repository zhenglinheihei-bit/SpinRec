package com.guitarlab.app.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 修音引擎:音高轨迹 -> 音符分段 -> 目标音吸附 -> 段级变调重合成。
 *
 * 变调引擎:重采样变调 + WSOLA 时长恢复(SoundTouch 同源路线)。
 * 相比 PSOLA 不依赖逐点周期同步(检测音高的帧粒度误差不再引发相位干涉),
 * 波形相似性搜索对齐,无接缝、无拖尾,鲁棒性高。
 *
 * 段选择策略(消尾音):
 * 1. 能量尾部修剪:音符衰减尾(低于峰值 -18dB)不修,原样保留;
 * 2. 不对称收缩:首端 10%(≤30ms)保起音,尾端 25%(≤60ms);
 * 3. 自然模式 10ms 交叉淡化;电音模式硬边(机械感是特性)。
 */
class PitchCorrector(private val sampleRate: Int) {

    data class NoteSegment(
        val startSample: Int,
        val endSample: Int,          // exclusive
        val midi: Double,            // 段内中位音高
        val targetMidi: Double,      // 吸附目标
        val shiftSemitones: Double   // 实际移量(已乘力度)
    )

    /**
     * 从音高轨迹构建音符段并计算移调量。
     * @param hopSize 输出轴帧移采样数(PitchDetector.hopSamplesOut)
     * @param strength 修音力度 0~1
     * @param scalePitchClasses 调内音级集合(0=C ... 11=B),null = 自动吸附最近半音
     * @param maxShift 最大移量限制(半音)
     * @param aggressive 电音模式:更细切分
     * @param samples 原始 PCM:用于能量尾部修剪(音符衰减尾不修,消除"尾音偏长")
     */
    fun buildSegments(
        frames: List<PitchDetector.FramePitch>,
        hopSize: Double,
        strength: Double,
        scalePitchClasses: Set<Int>? = null,
        maxShift: Double = 1.0,
        aggressive: Boolean = false,
        samples: FloatArray? = null
    ): List<NoteSegment> {
        // 自然模式切分放宽到 0.8 半音:颤音/自然抖动不再被误切成多段(颤抖根源)
        val jumpThreshold = if (aggressive) 0.35 else 0.8
        val minBlock = 1
        val eff = kotlin.math.sqrt(strength)

        // ---- 1) 收集原始段 ----
        data class Raw(val s0: Int, val e0: Int, val median: Double, val target: Double)
        val raws = ArrayList<Raw>()
        var i = 0
        val n = frames.size
        while (i < n) {
            if (frames[i].pitchHz <= 0f) { i++; continue }
            val block = ArrayList<Double>()
            val startFrame = i
            var lastMidi = PitchMath.hzToMidi(frames[i].pitchHz)
            block.add(lastMidi)
            i++
            while (i < n && frames[i].pitchHz > 0f) {
                val midi = PitchMath.hzToMidi(frames[i].pitchHz)
                if (abs(midi - lastMidi) > jumpThreshold) break
                block.add(midi); lastMidi = midi; i++
            }
            val endFrame = i
            if (block.size < minBlock) continue

            block.sort()
            val median = block[block.size / 2]
            val target = snapToScale(median, scalePitchClasses)

            // 不对称收缩:首端 10%(≤30ms)保起音,尾端 25%(≤60ms)防拖尾
            val rawStart = (startFrame * hopSize).roundToInt()
            val rawEnd = (endFrame * hopSize).roundToInt()
            val segLen = rawEnd - rawStart
            val s0 = rawStart + min((segLen * 0.10).toInt(), (sampleRate * 0.03).toInt())

            // 尾部:能量修剪(衰减尾/混响尾低于峰值的 -18dB 区不修),再叠加结构性收缩
            var e0 = if (samples != null) trimTailByEnergy(samples, s0, rawEnd) else rawEnd
            val structuralShrink = min((segLen * 0.25).toInt(), (sampleRate * 0.06).toInt())
            if (rawEnd - e0 < structuralShrink) e0 = rawEnd - structuralShrink
            if (e0 - s0 < sampleRate * 0.02) continue   // 剩余太短,放弃此段

            raws.add(Raw(s0, e0, median, target))
        }

        // ---- 2) 合并相邻碎段(间隔 ≤3 帧且目标音相同 → 同一音被误切) ----
        val maxGap = (hopSize * 3).roundToInt()
        val merged = ArrayList<Raw>()
        for (r in raws) {
            val last = merged.lastOrNull()
            if (last != null && r.s0 - last.e0 <= maxGap && abs(r.target - last.target) < 0.01) {
                val w1 = (last.e0 - last.s0).toDouble()
                val w2 = (r.e0 - r.s0).toDouble()
                merged[merged.size - 1] = Raw(
                    last.s0, r.e0,
                    (last.median * w1 + r.median * w2) / (w1 + w2),
                    last.target
                )
            } else merged.add(r)
        }

        // ---- 3) 计算 shift ----
        var segs = merged.mapNotNull { r ->
            val shift = ((r.target - r.median) * eff).coerceIn(-maxShift, maxShift)
            if (abs(shift) < 0.008) null
            else NoteSegment(r.s0, r.e0, r.median, r.target, shift)
        }

        // ---- 4) 段间 shift 平滑(3 段窗按长度加权):消除边界音高突跳的"颤抖" ----
        if (!aggressive && segs.size >= 3) {
            val src = segs
            segs = src.mapIndexed { idx, s ->
                if (idx == 0 || idx == src.size - 1) s
                else {
                    val prev = src[idx - 1]; val next = src[idx + 1]
                    val w1 = (prev.endSample - prev.startSample).toDouble()
                    val w2 = (s.endSample - s.startSample).toDouble()
                    val w3 = (next.endSample - next.startSample).toDouble()
                    val sm = (prev.shiftSemitones * w1 + s.shiftSemitones * 2 * w2 +
                            next.shiftSemitones * w3) / (w1 + 2 * w2 + w3)
                    s.copy(shiftSemitones = sm)
                }
            }
        }
        return segs
    }

    /**
     * 能量尾部修剪:从段尾向前扫描 10ms 窗 RMS,
     * 低于段内峰值 12%(约 -18dB)的连续衰减区裁掉,返回保留的末端采样位置。
     */
    private fun trimTailByEnergy(x: FloatArray, start: Int, end: Int): Int {
        val win = (sampleRate * 0.010).toInt().coerceAtLeast(16)
        var peak = 1e-9
        var p = start
        while (p + win <= end) {
            var acc = 0.0
            for (j in p until p + win) { val v = x[j].toDouble(); acc += v * v }
            val rms = kotlin.math.sqrt(acc / win)
            if (rms > peak) peak = rms
            p += win / 2
        }
        val thr = peak * 0.12
        var e = end
        while (e - win > start) {
            var acc = 0.0
            for (j in e - win until e) { val v = x[j].toDouble(); acc += v * v }
            if (kotlin.math.sqrt(acc / win) >= thr) break
            e -= win / 2
        }
        return min(e + win, end)   // 留 10ms 余量,避免切在音上
    }

    /** 吸附目标:自动=最近半音;调式=最近调内音 */
    fun snapToScale(midi: Double, scale: Set<Int>?): Double {
        if (scale == null) return midi.roundToInt().toDouble()
        var best = midi.roundToInt()
        if (Math.floorMod(best, 12) in scale) return best.toDouble()
        for (d in 1..6) {
            if (Math.floorMod(best + d, 12) in scale) return (best + d).toDouble()
            if (Math.floorMod(best - d, 12) in scale) return (best - d).toDouble()
        }
        return midi.roundToInt().toDouble()
    }

    /**
     * 对整段音频应用所有音符段的变调。
     * @param smooth true=自然模式(纯重采样+10ms 淡化,零拖尾);false=电音模式(WSOLA+3ms 硬切)
     */
    fun applyCorrection(
        samples: FloatArray,
        segments: List<NoteSegment>,
        smooth: Boolean = true,
        onFrac: ((Float) -> Unit)? = null
    ): FloatArray {
        val out = samples.copyOf()
        val fade = (sampleRate * (if (smooth) 0.010 else 0.003)).toInt().coerceAtLeast(32)
        for ((idx, seg) in segments.withIndex()) {
            val s = seg.startSample.coerceIn(0, samples.size - 1)
            val e = seg.endSample.coerceIn(s + 1, samples.size)
            val shifted = pitchShiftSegment(samples, s, e, seg.shiftSemitones, smooth)
            val len = e - s
            val n = minOf(len, shifted.size)
            for (j in 0 until n) {
                var g = 1.0f
                if (j < fade) g = j / fade.toFloat()
                else if (j >= n - fade) g = (n - j) / fade.toFloat()
                out[s + j] = out[s + j] * (1 - g) + shifted[j] * g
            }
            // 纯重采样输出比段短(≤6%):尾部缺口保留原声,即该音最后几十 ms 不修,自然收掉
            if (onFrac != null && idx % 32 == 0) onFrac((idx + 1f) / segments.size)
        }
        if (onFrac != null) onFrac(1f)
        return out
    }

    /**
     * 段级变调。
     * 自然模式:纯重采样——修音移量 ≤1 半音,时长变化 ≤6% 不可感知,
     *   无拼接无重叠,结构上杜绝拖尾(时域 OLA 在吉他+人声混合信号上对齐不稳,是拖尾根源)。
     * 电音模式:重采样 + WSOLA 时长恢复(机械感是特性,容忍 artifacts)。
     */
    private fun pitchShiftSegment(
        x: FloatArray, start: Int, end: Int,
        semitones: Double, smooth: Boolean
    ): FloatArray {
        val len = end - start
        if (len <= 0) return FloatArray(0)
        val ratio = 2.0.pow(semitones / 12.0)
        val seg = x.copyOfRange(start, end)
        val resampled = resampleByRatio(seg, ratio)
        return if (smooth) resampled else wsolaToLength(resampled, len)
    }

    /** 按 ratio 重采样:输出[i] = input[i*ratio],长度 = 输入/ratio,音高 ×ratio */
    private fun resampleByRatio(input: FloatArray, ratio: Double): FloatArray {
        if (abs(ratio - 1.0) < 1e-6 || input.isEmpty()) return input
        val outLen = (input.size / ratio).toInt().coerceAtLeast(4)
        val out = FloatArray(outLen)
        for (i in out.indices) {
            val pos = i * ratio
            val i0 = pos.toInt()
            val frac = (pos - i0).toFloat()
            val a0 = i0.coerceAtMost(input.size - 1)
            val a1 = (i0 + 1).coerceAtMost(input.size - 1)
            out[i] = input[a0] * (1f - frac) + input[a1] * frac
        }
        return out
    }

    companion object {
        // WSOLA 参数(SoundTouch 同源调优):
        // 帧 23ms / 重叠 11.6ms(>人声基音周期,对齐稳定不颤动);
        // 搜索容差 ±25ms(覆盖 40Hz 以上所有基音周期);
        // 粗搜步长 32 + 细搜步长 4 两级搜索,归一化互相关防音量偏置
        private const val FRAME = 1024
        private const val OVERLAP = FRAME / 2
        private const val TOLERANCE = 1102
        private const val COARSE_STEP = 32
        private const val FINE_STEP = 4
        private val WSOLA_WIN = FloatArray(FRAME) { k ->
            (0.5 - 0.5 * kotlin.math.cos(2 * PI * k / (FRAME - 1))).toFloat()
        }
    }

    /**
     * WSOLA 时长伸缩:把 rs(长度 N)伸缩到 targetLen。
     * 每帧起点在 ±25ms 容差内做归一化互相关两级搜索(粗→细),
     * 保证重叠区波形与基音周期对齐,消除帧间跳变引起的颤动。
     */
    private fun wsolaToLength(rs: FloatArray, targetLen: Int): FloatArray {
        if (rs.size < FRAME + TOLERANCE * 2) {
            // 太短:简单线性伸缩
            val out = FloatArray(targetLen)
            for (i in out.indices) {
                val pos = i.toDouble() * (rs.size - 1) / (targetLen - 1).coerceAtLeast(1)
                val i0 = pos.toInt()
                val frac = (pos - i0).toFloat()
                val a1 = (i0 + 1).coerceAtMost(rs.size - 1)
                out[i] = rs[i0.coerceIn(0, rs.size - 1)] * (1f - frac) + rs[a1] * frac
            }
            return out
        }
        val out = FloatArray(targetLen)
        val factor = targetLen.toDouble() / rs.size    // >1 = 拉长
        var inPos = 0.0
        var outPos = 0
        var lastTail: FloatArray? = null

        // 归一化互相关:dot / sqrt(候选段能量),模板能量固定可省略
        fun score(q: Int, tail: FloatArray): Double {
            if (q < 0 || q + OVERLAP >= rs.size) return -Double.MAX_VALUE
            var dot = 0.0; var energy = 0.0
            for (j in 0 until OVERLAP) {
                val v = rs[q + j].toDouble()
                dot += v * tail[j]; energy += v * v
            }
            return if (energy < 1e-9) -Double.MAX_VALUE else dot / kotlin.math.sqrt(energy)
        }

        while (outPos + FRAME <= targetLen + OVERLAP) {
            val base = inPos.roundToInt()
            var bestOff = 0
            lastTail?.let { tail ->
                // 粗搜
                var bestScore = -Double.MAX_VALUE
                var off = -TOLERANCE
                while (off <= TOLERANCE) {
                    val sc = score(base + off, tail)
                    if (sc > bestScore) { bestScore = sc; bestOff = off }
                    off += COARSE_STEP
                }
                // 细搜:粗搜最优点 ±COARSE_STEP 内步长 4
                var o2 = (bestOff - COARSE_STEP).coerceAtLeast(-TOLERANCE)
                val oEnd = (bestOff + COARSE_STEP).coerceAtMost(TOLERANCE)
                while (o2 <= oEnd) {
                    val sc = score(base + o2, tail)
                    if (sc > bestScore) { bestScore = sc; bestOff = o2 }
                    o2 += FINE_STEP
                }
            }
            val q = (base + bestOff).coerceIn(0, rs.size - FRAME - 1)
            // 帧写入:50% 重叠 Hann OLA(COLA,和恒定,无需归一化)
            for (k in 0 until FRAME) {
                val o = outPos + k
                if (o >= targetLen) break
                val s = q + k
                if (s < rs.size) out[o] += rs[s] * WSOLA_WIN[k]
            }
            // 记录本帧尾段作为下一帧的匹配模板
            val tail = FloatArray(OVERLAP)
            for (j in 0 until OVERLAP) tail[j] = if (q + OVERLAP + j < rs.size) rs[q + OVERLAP + j] else 0f
            lastTail = tail

            inPos += OVERLAP / factor
            outPos += OVERLAP
            if (base + FRAME + TOLERANCE >= rs.size) break   // 输入耗尽
        }
        return out
    }
}
