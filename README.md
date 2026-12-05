<p align="center">
  <img src="docs/banner.png" alt="SpinRec" width="640"/>
</p>

<h1 align="center">SpinRec 🎸</h1>

<p align="center">
  <a href="../../releases"><img alt="Release" src="https://img.shields.io/github/v/release/zhenglinheihei-bit/SpinRec?include_prereleases&label=latest"></a>
  <a href="../../releases"><img alt="Downloads" src="https://img.shields.io/github/downloads/zhenglinheihei-bit/SpinRec/total"></a>
  <a href="LICENSE"><img alt="License" src="https://img.shields.io/github/license/zhenglinheihei-bit/SpinRec"></a>
  <a href="../../actions"><img alt="Build" src="https://img.shields.io/github/actions/workflow/status/zhenglinheihei-bit/SpinRec/build.yml?label=CI"></a>
  <img alt="Platform" src="https://img.shields.io/badge/platform-Android%208.0%2B%20arm64-green">
</p>

<p align="center">
<b>AI 修音吉他录音室</b> — 录音 → AI 降噪 → 音高检测 → 音高修正 → 可视化，<br/>全流程 100% 在手机本地完成，<b>零服务器、零云 API、零数据上传</b>。
</p>

<p align="center"><a href="#-它能做什么">功能</a> · <a href="#-为什么开源这个项目">踩坑史</a> · <a href="#%EF%B8%8F-架构">架构</a> · <a href="#-下载">下载</a> · <a href="#-构建">构建</a></p>

---

## ✨ 它能做什么

- **录音 / 回放**：WAV 无损录音，M4A 导出
- **AI 降噪**：内置 DeepFilterNet3（ONNX 移植到 Kotlin，纯手机端 CPU 推理）
- **音高检测**：pYIN 算法，逐帧提取音高曲线
- **音高修正**：把跑调的音拉回最近的标准音（自然 / 标准 / 强力三档）
- **音域测试**：测出你的最低 / 最高可唱音
- **可视化**：实时音高曲线图 + 修正前后对比

> English: SpinRec is a fully offline Android recording studio for guitar & vocals — DeepFilterNet3 denoising, pYIN pitch detection and pitch correction, all running on-device. No server, no cloud, no audio ever leaves your phone.

## 📖 为什么开源这个项目

这个项目的整个迭代过程非常有代表性——修音算法从"机器人颤抖"一步步修到"听不出来"，踩过的坑全在这里：

| 阶段 | 踩的坑 | 解法 |
|------|--------|------|
| 修音有"机器人颤抖" | PSOLA 相位不连续，基频相位错误导致拖尾 | 换 WSOLA |
| WSOLA 也不行 | 混合信号（吉他+人声）下时间伸缩失真 | 换思路 |
| 音质发闷 | 降噪频谱减去过猛，把乐音也削了 | 降低降噪强度、改管线顺序 |
| 颤音被"修平" | 颤音被误判成跑调，逐帧拉直 | 抖动分段检测，保留自然颤音 |
| **最终方案** | 以上全绕开 | **纯重采样（resampling）**：最简单的方法反而最自然 |

v0.3.0 的自然模式 = **纯 resampling**。这大概是整个项目最重要的一条经验：**不是越复杂的算法越好**。完整的版本演化史见 [Releases](../../releases)，14 个版本每个都有详细 changelog。

## ⚙️ 架构

```mermaid
flowchart LR
    A[麦克风录音<br/>WAV 流式落盘] --> B[AudioDecoder]
    B --> C[EnhancementPipeline]
    C --> D[DeepFilterNet3 降噪<br/>ONNX → Kotlin 推理]
    D --> E[pYIN 音高检测<br/>自实现 FFT]
    E --> F[PitchCorrector<br/>resampling / WSOLA]
    F --> G[Player / M4aEncoder<br/>回放与导出]
    E --> H[PitchChart<br/>曲线可视化]
```

关键技术点：

- **pYIN 音高检测**：全自实现，含概率化候选音高融合
- **DeepFilterNet3**：官方 ONNX 模型 → Kotlin 逐层重写，移植过程用 Python 参考实现**逐层输出对拍校验**
- **自实现 FFT**（Bluestein 算法，支持任意长度变换）
- Kotlin + Jetpack Compose (Material 3)，minSdk 26 / arm64-v8a

## 📥 下载

右侧 [Releases](../../releases) 有从 v0.2.0 到 v0.3.3 的全部历史版本 APK，每个版本的 changelog 都写在 release 说明里。

> 需要 Android 8.0+ 的 arm64 设备。

## 🔨 构建

```bash
./gradlew assembleRelease
```

需要 JDK 17 + Android SDK 34。推送到 main 会自动触发 GitHub Actions 构建 debug APK。

## License

MIT
