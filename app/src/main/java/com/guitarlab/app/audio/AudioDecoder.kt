package com.guitarlab.app.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.nio.ByteOrder

/**
 * 音频解码:把手机录音 m4a / wav / mp3 解成单声道 PCM float [-1,1]。
 * 用系统 MediaCodec,无第三方依赖。
 */
object AudioDecoder {

    data class DecodedAudio(val sampleRate: Int, val samples: FloatArray)

    fun decodeToMono(path: String, targetSampleRate: Int = 44100): DecodedAudio {
        val extractor = MediaExtractor()
        extractor.setDataSource(path)
        var audioTrack = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                audioTrack = i; format = f; break
            }
        }
        require(audioTrack >= 0) { "文件中没有音频轨道" }
        extractor.selectTrack(audioTrack)
        val mime = format!!.getString(MediaFormat.KEY_MIME)!!
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val info = MediaCodec.BufferInfo()
        val pcmChunks = ArrayList<ShortArray>()
        var sawInputEOS = false
        var sawOutputEOS = false

        while (!sawOutputEOS) {
            if (!sawInputEOS) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)!!
                    val size = extractor.readSampleData(buf, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sawInputEOS = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(info, 10_000)
            when {
                outIdx >= 0 -> {
                    if (info.size > 0) {
                        val buf = codec.getOutputBuffer(outIdx)!!
                        // 关键:输出缓冲的 position/limit 必须对齐到本次数据区,
                        // 否则 info.offset != 0 时数据错位或 BufferUnderflow
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val shorts = ShortArray(info.size / 2)
                        buf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
                        pcmChunks.add(shorts)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOutputEOS = true
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val nf = codec.outputFormat
                    srcRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
        }
        codec.stop(); codec.release(); extractor.release()

        // 短整型转 float + 混音成单声道
        val totalShorts = pcmChunks.sumOf { it.size }
        require(totalShorts > 0) { "解码结果为空,文件可能已损坏" }
        val mono = FloatArray(totalShorts / channels)
        var w = 0
        for (chunk in pcmChunks) {
            var i = 0
            while (i + channels <= chunk.size) {
                var acc = 0f
                for (c in 0 until channels) acc += chunk[i + c] / 32768f
                mono[w++] = acc / channels
                i += channels
            }
        }
        require(mono.any { kotlin.math.abs(it) > 1e-5f }) { "解码后是静音,请换一个录音文件" }
        val resampled = if (srcRate != targetSampleRate) resampleLinear(mono, srcRate, targetSampleRate) else mono
        return DecodedAudio(targetSampleRate, resampled)
    }

    /** 线性插值重采样(MVP 够用;后续可换多相滤波) */
    fun resampleLinear(input: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to) return input
        val ratio = from.toDouble() / to
        val outLen = (input.size / ratio).toInt()
        val out = FloatArray(outLen)
        for (i in out.indices) {
            val pos = i * ratio
            val i0 = pos.toInt()
            val frac = (pos - i0).toFloat()
            val s0 = input[i0.coerceAtMost(input.size - 1)]
            val s1 = input[(i0 + 1).coerceAtMost(input.size - 1)]
            out[i] = s0 + (s1 - s0) * frac
        }
        return out
    }
}
