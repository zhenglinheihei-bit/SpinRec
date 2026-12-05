package com.guitarlab.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guitarlab.app.audio.PitchDetector
import com.guitarlab.app.audio.PitchMath
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ---------------- 图表配置 ----------------

enum class ChartMode { PITCH, WAVE, BOTH }
enum class ChartStyle { ECG, LIGHT, DARK }

val CHART_COLORS = listOf(
    Color(0xFFE53935),   // 心电红
    Color(0xFF1E88E5),   // 蓝
    Color(0xFF43A047),   // 绿
    Color(0xFF8E24AA)    // 紫
)

/** 图表设置行:显示内容 / 风格 / 线色 */
@Composable
fun ChartSettingsRow(
    mode: ChartMode,
    style: ChartStyle,
    colorIdx: Int,
    onMode: (ChartMode) -> Unit,
    onStyle: (ChartStyle) -> Unit,
    onColor: (Int) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("图表", fontSize = 12.sp, color = Color.Gray)
            FilterChip(selected = mode == ChartMode.PITCH, onClick = { onMode(ChartMode.PITCH) },
                label = { Text("音高", fontSize = 12.sp) })
            FilterChip(selected = mode == ChartMode.WAVE, onClick = { onMode(ChartMode.WAVE) },
                label = { Text("波形", fontSize = 12.sp) })
            FilterChip(selected = mode == ChartMode.BOTH, onClick = { onMode(ChartMode.BOTH) },
                label = { Text("双图", fontSize = 12.sp) })
            Spacer(Modifier.width(8.dp))
            FilterChip(selected = style == ChartStyle.ECG, onClick = { onStyle(ChartStyle.ECG) },
                label = { Text("心电图", fontSize = 12.sp) })
            FilterChip(selected = style == ChartStyle.LIGHT, onClick = { onStyle(ChartStyle.LIGHT) },
                label = { Text("简约", fontSize = 12.sp) })
            FilterChip(selected = style == ChartStyle.DARK, onClick = { onStyle(ChartStyle.DARK) },
                label = { Text("深色", fontSize = 12.sp) })
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("线色", fontSize = 12.sp, color = Color.Gray)
            CHART_COLORS.forEachIndexed { i, c ->
                Box(
                    Modifier.size(if (colorIdx == i) 22.dp else 18.dp)
                        .background(c, CircleShape)
                        .clickable { onColor(i) }
                )
            }
        }
    }
}

/** 按配置渲染音高/波形/双图 */
@Composable
fun ChartBox(
    mode: ChartMode,
    style: ChartStyle,
    colorIdx: Int,
    frames: List<PitchDetector.FramePitch>,
    hopSeconds: Float,
    samples: FloatArray?,
    sampleRate: Int = 44100,
    playheadSeconds: Float? = null,
    modifier: Modifier = Modifier
) {
    val color = CHART_COLORS[colorIdx]
    Column(modifier) {
        if (mode == ChartMode.PITCH || mode == ChartMode.BOTH) {
            PitchChart(frames, hopSeconds, playheadSeconds, style, color,
                Modifier.fillMaxWidth(),
                if (mode == ChartMode.BOTH) 150.dp else 200.dp)
        }
        if (mode == ChartMode.BOTH) Spacer(Modifier.height(8.dp))
        if (mode == ChartMode.WAVE || mode == ChartMode.BOTH) {
            WaveformChart(samples, style, color, playheadSeconds, sampleRate,
                Modifier.fillMaxWidth(),
                if (mode == ChartMode.BOTH) 130.dp else 200.dp)
        }
    }
}

// ---------------- 背景(心电图纸/简约/深色) ----------------

private fun DrawScope.drawPaper(style: ChartStyle) {
    when (style) {
        ChartStyle.ECG -> {
            drawRect(Color(0xFFFFFBF7))
            val small = 12.dp.toPx()
            val big = small * 5
            // 小格
            var x = 0f
            while (x < size.width) {
                drawLine(Color(0x22E57373), Offset(x, 0f), Offset(x, size.height), 1f)
                x += small
            }
            var y = 0f
            while (y < size.height) {
                drawLine(Color(0x22E57373), Offset(0f, y), Offset(size.width, y), 1f)
                y += small
            }
            // 大格
            x = 0f
            while (x < size.width) {
                drawLine(Color(0x55E57373), Offset(x, 0f), Offset(x, size.height), 2f)
                x += big
            }
            y = 0f
            while (y < size.height) {
                drawLine(Color(0x55E57373), Offset(0f, y), Offset(size.width, y), 2f)
                y += big
            }
        }
        ChartStyle.LIGHT -> {
            drawRect(Color(0xFFFFFFFF))
            val step = 24.dp.toPx()
            var y = size.height
            while (y > 0f) {
                drawLine(Color(0x1F000000), Offset(0f, y), Offset(size.width, y), 1f)
                y -= step
            }
        }
        ChartStyle.DARK -> {
            drawRect(Color(0xFF191920))
            val step = 24.dp.toPx()
            var y = size.height
            while (y > 0f) {
                drawLine(Color(0x2FFFFFFF), Offset(0f, y), Offset(size.width, y), 1f)
                y -= step
            }
        }
    }
}

private fun labelColorOf(style: ChartStyle): Color =
    if (style == ChartStyle.DARK) Color(0xFFAAAAAA) else Color(0xFF888888)

// ---------------- 音高轨迹(心电风格:阶梯尖角线) ----------------

@Composable
fun PitchChart(
    frames: List<PitchDetector.FramePitch>,
    hopSeconds: Float,
    playheadSeconds: Float? = null,
    style: ChartStyle = ChartStyle.ECG,
    lineColor: Color = CHART_COLORS[0],
    modifier: Modifier = Modifier,
    chartHeight: Dp = 200.dp
) {
    val labelColor = labelColorOf(style)
    val textPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true
            textSize = 22f
        }
    }

    Canvas(modifier.height(chartHeight)) {
        drawPaper(style)
        val n = frames.size
        val voiced = frames.filter { it.pitchHz > 0f }
        if (n == 0 || voiced.isEmpty()) {
            drawLine(lineColor, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 3f)
            return@Canvas
        }

        val midis = voiced.map { PitchMath.hzToMidi(it.pitchHz) }
        var lo = midis.min() - 2
        var hi = midis.max() + 2
        if (hi - lo < 24) { val c = (hi + lo) / 2; lo = c - 12; hi = c + 12 }
        lo = max(lo, 36.0); hi = min(hi, 88.0)
        val span = hi - lo

        fun yOf(midi: Double): Float = size.height * (1f - ((midi - lo) / span).toFloat())
        fun xOf(i: Int): Float = size.width * (i + 0.5f) / n

        // C 音网格线 + 音名
        var m = ceil(lo).toInt()
        while (m <= hi) {
            if (m % 12 == 0) {
                val y = yOf(m.toDouble())
                val gridA = if (style == ChartStyle.DARK) 0x33FFFFFF else 0x33000000
                drawLine(Color(gridA), Offset(0f, y), Offset(size.width, y), 1.5f)
                textPaint.color = labelColor.toArgb()
                drawContext.canvas.nativeCanvas.drawText(
                    PitchMath.midiToName(m.toDouble()), 6f, y - 6f, textPaint
                )
            }
            m++
        }

        // voiced 连续段
        val segs = ArrayList<Pair<Int, Int>>()
        var segStart = -1
        for (i in 0 until n) {
            val f = frames[i]
            val ok = f.pitchHz > 0f && PitchMath.hzToMidi(f.pitchHz) in lo..hi
            if (ok && segStart < 0) segStart = i
            if (segStart >= 0 && (!ok || i == n - 1)) {
                segs.add(segStart to if (ok) i else i - 1)
                segStart = -1
            }
        }

        // 心电式阶梯线:先垂直跳变再水平延伸,尖角硬朗
        val stroke = Stroke(width = 3.5f, cap = StrokeCap.Butt, join = StrokeJoin.Miter)
        for ((a, b) in segs) {
            if (b < a) continue
            val path = Path()
            var prevY = yOf(PitchMath.hzToMidi(frames[a].pitchHz))
            path.moveTo(xOf(a), prevY)
            for (i in a + 1..b) {
                val y = yOf(PitchMath.hzToMidi(frames[i].pitchHz))
                val x = xOf(i)
                path.lineTo(x, prevY)     // 水平走到新时刻
                path.lineTo(x, y)         // 垂直跳变(心电尖角)
                prevY = y
            }
            drawPath(path, lineColor, style = stroke)
        }

        // 播放扫描线 + 当前音高亮点
        playheadSeconds?.let { ph ->
            val total = n * hopSeconds
            if (total > 0f) {
                val frac = (ph / total).coerceIn(0f, 1f)
                val x = size.width * frac
                drawLine(Color(0xFFFF1744), Offset(x, 0f), Offset(x, size.height), 3f)
                val fi = (ph / hopSeconds).roundToInt().coerceIn(0, n - 1)
                val f = frames[fi]
                if (f.pitchHz > 0f) {
                    val y = yOf(PitchMath.hzToMidi(f.pitchHz))
                    drawCircle(Color.White, radius = 9f, center = Offset(x, y))
                    drawCircle(Color(0xFFFF1744), radius = 6.5f, center = Offset(x, y))
                }
            }
        }
    }
}

// ---------------- 波形图(示波器风格) ----------------

@Composable
fun WaveformChart(
    samples: FloatArray?,
    style: ChartStyle = ChartStyle.ECG,
    lineColor: Color = CHART_COLORS[0],
    playheadSeconds: Float? = null,
    sampleRate: Int = 44100,
    modifier: Modifier = Modifier,
    chartHeight: Dp = 200.dp
) {
    Canvas(modifier.height(chartHeight)) {
        drawPaper(style)
        val data = samples
        if (data == null || data.isEmpty()) {
            drawLine(lineColor, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 3f)
            return@Canvas
        }
        val mid = size.height / 2
        var peak = 1e-6f
        // 峰值统计(抽样加速)
        val step = max(1, data.size / 65536)
        var i = 0
        while (i < data.size) { if (abs(data[i]) > peak) peak = abs(data[i]); i += step }

        val cols = size.width.toInt().coerceIn(64, 2400)
        val path = Path()
        var started = false
        for (c in 0 until cols) {
            // 用 Long 防溢出:长录音 cols×data.size 会爆 Int
            val b0 = (c.toLong() * data.size / cols).toInt()
            val b1 = minOf((c + 1).toLong() * data.size / cols, data.size.toLong()).toInt()
            var mn = 0f; var mx = 0f
            var j = b0
            while (j < b1) {
                val v = data[j]
                if (v < mn) mn = v
                if (v > mx) mx = v
                j++
            }
            val x = c.toFloat()
            val yTop = mid - (mx / peak) * (size.height * 0.46f)
            val yBot = mid - (mn / peak) * (size.height * 0.46f)
            if (!started) { path.moveTo(x, yTop); started = true }
            else path.lineTo(x, yTop)
            path.lineTo(x, yBot)
        }
        drawPath(path, lineColor, style = Stroke(width = 1.8f, cap = StrokeCap.Square))

        // 播放扫描线
        playheadSeconds?.let { ph ->
            val total = data.size / sampleRate.toFloat()
            if (total > 0f) {
                val frac = (ph / total).coerceIn(0f, 1f)
                val x = size.width * frac
                drawLine(Color(0xFFFF1744), Offset(x, 0f), Offset(x, size.height), 3f)
            }
        }
    }
}
