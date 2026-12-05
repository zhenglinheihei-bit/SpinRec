package com.guitarlab.app.audio

import android.content.Context

/**
 * 全流程管线:解码 → 降噪 → 音高检测 → 调性识别 → 音域分析 → 修音。
 * 全部 CPU 同步执行,调用方放到协程 IO 线程。
 * onProgress(frac 0~1, 阶段说明) 供 UI 实时显示进度。
 */
class EnhancementPipeline(
    private val context: Context,
    private val sampleRate: Int = 44100
) {

    data class Result(
        val original: AudioDecoder.DecodedAudio,
        val enhanced: FloatArray,
        val rangeReport: PitchAnalyzer.RangeReport,
        val tuningSummary: String,
        val topDeviations: List<PitchAnalyzer.NoteDeviation>,
        val noteSegments: List<PitchCorrector.NoteSegment>,
        val frames: List<PitchDetector.FramePitch>,
        val hopSeconds: Float,
        val detectedKey: String?     // 自动识别的调性(如 "C 大调"),未识别为 null
    )

    /**
     * @param filePath 输入音频路径
     * @param strength 修音力度 0~1
     * @param scale 吸附音级集合(null=自动半音)
     * @param denoiseMode 0=关 1=轻量谱减 2=DeepFilterNet 神经降噪(需 48kHz)
     * @param autoKey true 时自动识别调性,吸附到识别出的调内音(忽略 scale)
     * @param maxShift 最大移调量(半音);电音模式可放宽到 2.0
     * @param electronic true=DJ 电音模式(细切分+硬边处理)
     * @param onProgress 进度回调(frac, msg)
     */
    fun process(
        filePath: String,
        strength: Double,
        scale: Set<Int>?,
        denoiseMode: Int = 1,
        autoKey: Boolean = false,
        maxShift: Double = 1.2,
        electronic: Boolean = false,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): Result {
        onProgress(0.02f, "解码音频…")
        val decoded = AudioDecoder.decodeToMono(filePath, sampleRate)
        var samples = decoded.samples

        when (denoiseMode) {
            1 -> samples = SpectralDenoiser(sampleRate).process(samples) { frac ->
                onProgress(0.05f + 0.35f * frac, "AI 降噪中…")
            }
            2 -> {
                require(sampleRate == Dfn3Engine.SR) { "神经降噪需 48kHz 管线" }
                onProgress(0.06f, "加载神经降噪模型…")
                Dfn3Engine(context.applicationContext).use { engine ->
                    samples = engine.process(samples) { frac ->
                        onProgress(0.08f + 0.32f * frac, "神经降噪中…")
                    }
                }
            }
        }

        onProgress(0.40f, "音高分析中…")
        val detector = PitchDetector(sampleRate)
        val frames = detector.detect(samples) { frac ->
            onProgress(0.40f + 0.35f * frac, "音高分析中…")
        }

        onProgress(0.80f, "音域与调性分析…")
        val report = PitchAnalyzer.analyzeRange(frames, sampleRate)
        val deviations = PitchAnalyzer.analyzeTuning(frames, detector.hopSamplesOut, sampleRate)

        var scaleSet = scale
        var keyName: String? = null
        if (autoKey) {
            val tonic = PitchAnalyzer.detectKey(frames)
            if (tonic != null) {
                scaleSet = PitchAnalyzer.MAJOR_STEPS.map { (tonic + it) % 12 }.toSet()
                keyName = PitchAnalyzer.KEY_NAMES[tonic] + " 大调"
            }
            // 未识别:scaleSet 保持传入值(通常为 null → 自动半音兜底)
        }

        val corrector = PitchCorrector(sampleRate)
        val segs = if (strength > 0) {
            corrector.buildSegments(
                frames, detector.hopSamplesOut, strength, scaleSet,
                maxShift = maxShift, aggressive = electronic,
                samples = samples
            )
        } else emptyList()
        onProgress(0.88f, "修音合成中…")
        val enhanced = if (segs.isNotEmpty()) {
            corrector.applyCorrection(
                samples, segs, smooth = !electronic
            ) { frac ->
                onProgress(0.88f + 0.11f * frac, "修音合成中…")
            }
        } else samples

        onProgress(1f, "完成")
        return Result(
            original = decoded,
            enhanced = enhanced,
            rangeReport = report,
            tuningSummary = PitchAnalyzer.tuningSummary(deviations),
            topDeviations = deviations.take(10),
            noteSegments = segs,
            frames = frames,
            hopSeconds = (detector.hopSamplesOut / sampleRate).toFloat(),
            detectedKey = keyName
        )
    }
}
