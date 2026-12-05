package com.guitarlab.app.audio

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 音高轨迹统计分析:音域报告、走音检测、调性识别。
 */
object PitchAnalyzer {

    // Krumhansl-Schmuckler 大调音级廓形(音级 0=C 起)
    private val MAJOR_PROFILE = doubleArrayOf(
        6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88
    )
    val KEY_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    val MAJOR_STEPS = intArrayOf(0, 2, 4, 5, 7, 9, 11)

    /**
     * 自动调性检测:统计音级直方图与大调廓形做相关,返回主音音级(0=C…11=B)。
     * 有声帧太少(<50 帧)或分布无峰时返回 null。
     */
    fun detectKey(frames: List<PitchDetector.FramePitch>): Int? {
        val hist = DoubleArray(12)
        for (f in frames) {
            if (f.pitchHz > 0f && f.voicedProb >= 0.6f) {
                hist[Math.floorMod(PitchMath.hzToMidi(f.pitchHz).roundToInt(), 12)] += 1.0
            }
        }
        val total = hist.sum()
        if (total < 50) return null
        val mean = total / 12.0
        var varSum = 0.0
        for (v in hist) varSum += (v - mean) * (v - mean)
        if (kotlin.math.sqrt(varSum / 12.0) < 1e-9) return null

        var best = -1
        var bestCorr = -2.0
        for (tonic in 0..11) {
            var sxy = 0.0; var sx = 0.0; var sy = 0.0; var sxx = 0.0; var syy = 0.0
            for (pc in 0..11) {
                val p = MAJOR_PROFILE[Math.floorMod(pc - tonic, 12)]
                val h = hist[pc]
                sxy += p * h; sx += p; sy += h; sxx += p * p; syy += h * h
            }
            val denom = kotlin.math.sqrt((12 * sxx - sx * sx) * (12 * syy - sy * sy))
            val corr = if (denom > 1e-9) (12 * sxy - sx * sy) / denom else -1.0
            if (corr > bestCorr) { bestCorr = corr; best = tonic }
        }
        return if (best >= 0) best else null
    }

    /** 音域报告 */
    data class RangeReport(
        val minMidi: Double,      // 有效最低音
        val maxMidi: Double,      // 有效最高音
        val medianMidi: Double,   // 常用中心音
        val voicedRatio: Float,   // 有声帧占比
        val spanSemitones: Int,   // 跨度(半音数)
        val histogram: IntArray   // 36 个半音桶的分布(以 median 为中心)
    ) {
        val minName: String get() = PitchMath.midiToName(minMidi)
        val maxName: String get() = PitchMath.midiToName(maxMidi)
        val medianName: String get() = PitchMath.midiToName(medianMidi)

        /** 声部参考(粗分,人声) */
        val voiceType: String
            get() {
                val m = medianMidi
                return when {
                    m < 45 -> "男低音区间"
                    m < 52 -> "男中音区间"
                    m < 59 -> "男高音区间"
                    m < 64 -> "女中音区间"
                    else -> "女高音区间"
                }
            }
    }

    /** 走音报告:每个音符段的偏离(音分) */
    data class NoteDeviation(
        val midi: Double,          // 实际音
        val nearestMidi: Int,      // 最近标准音
        val centsOff: Int,         // 偏离音分
        val durationSec: Float
    )

    /**
     * 生成音域报告。使用 voicedProb >= 0.6 的帧,
     * min/max 取 3%/97% 分位抗毛刺。
     */
    fun analyzeRange(frames: List<PitchDetector.FramePitch>, sampleRate: Int): RangeReport {
        val voiced = frames.filter { it.pitchHz > 0f && it.voicedProb >= 0.6f }
        require(voiced.isNotEmpty()) { "没有检测到稳定人声/乐音" }
        val midis = voiced.map { PitchMath.hzToMidi(it.pitchHz) }.sorted()
        val lo = midis[(midis.size * 0.03).toInt()]
        val hi = midis[(midis.size * 0.97).toInt().coerceAtMost(midis.size - 1)]
        val median = midis[midis.size / 2]

        // 直方图:以 median 为中心 ±18 半音
        val hist = IntArray(36)
        for (m in midis) {
            val idx = (m - median).roundToInt() + 18
            if (idx in 0..35) hist[idx]++
        }
        val hopSec = 512.0 / sampleRate
        return RangeReport(
            minMidi = lo, maxMidi = hi, medianMidi = median,
            voicedRatio = voiced.size.toFloat() / frames.size,
            spanSemitones = (hi - lo).roundToInt(),
            histogram = hist
        )
    }

    /** 走音分析:复用修音引擎的分段,报告每段偏离音分 */
    fun analyzeTuning(
        frames: List<PitchDetector.FramePitch>,
        hopSize: Double,
        sampleRate: Int
    ): List<NoteDeviation> {
        val corrector = PitchCorrector(sampleRate)
        val segs = corrector.buildSegments(frames, hopSize, strength = 0.0)
        return segs.map { seg ->
            val nearest = seg.midi.roundToInt()
            val cents = ((seg.midi - nearest) * 100).roundToInt()
            NoteDeviation(
                midi = seg.midi, nearestMidi = nearest, centsOff = cents,
                durationSec = (seg.endSample - seg.startSample) / sampleRate.toFloat()
            )
        }.sortedByDescending { it.durationSec }
    }

    /** 走音统计摘要:跑调帧比例 + 最常见的偏离方向 */
    fun tuningSummary(deviations: List<NoteDeviation>): String {
        if (deviations.isEmpty()) return "没有足够的有效音符"
        val off = deviations.filter { abs(it.centsOff) >= 20 }
        val pct = off.size * 100 / deviations.size
        val sharp = off.count { it.centsOff > 0 }
        val flat = off.size - sharp
        val dir = when {
            off.isEmpty() -> "整体音准良好"
            sharp > flat * 2 -> "普遍偏高"
            flat > sharp * 2 -> "普遍偏低"
            else -> "高低偏差都有"
        }
        return "走音音符占比 $pct%,$dir"
    }
}
