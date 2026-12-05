package com.guitarlab.app.audio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * M4A(AAC)编码导出:MediaCodec 硬编 + MediaMuxer 封装。
 * 安卓系统不支持 MP3 编码(仅解码),M4A/AAC 是同级压缩格式且同码率音质更好,
 * 体积约为 WAV 的 1/18(128kbps)。
 */
object M4aEncoder {

    /**
     * 把 float PCM 编码为 m4a 文件。
     * @param bitrate 默认 128kbps(音乐推荐档)
     */
    fun encodeToFile(samples: FloatArray, sampleRate: Int, file: File, bitrate: Int = 128_000) {
        // float -> PCM16 小端字节
        val pcm = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (v in samples) pcm.putShort((v.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        pcm.position(0)
        val totalBytes = pcm.limit()

        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1)
        format.setInteger(
            MediaFormat.KEY_AAC_PROFILE,
            MediaCodecInfo.CodecProfileLevel.AACObjectLC
        )
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        val info = MediaCodec.BufferInfo()
        var trackIndex = -1
        var muxerStarted = false
        var offset = 0
        var inputDone = false
        var eos = false

        try {
            while (!eos) {
                // ---- 喂输入 ----
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val inBuf = codec.getInputBuffer(ii)!!
                        inBuf.clear()
                        val n = minOf(totalBytes - offset, inBuf.remaining())
                        if (n > 0) {
                            pcm.position(offset)
                            pcm.limit(offset + n)
                            inBuf.put(pcm)
                        }
                        val ptsUs = offset.toLong() * 1_000_000L / (sampleRate * 2L)
                        if (offset + n >= totalBytes) {
                            codec.queueInputBuffer(ii, 0, n, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ptsUs, 0)
                        }
                        offset += n
                    }
                }
                // ---- 收输出 ----
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    oi >= 0 -> {
                        if (info.size > 0 && muxerStarted &&
                            info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0
                        ) {
                            val outBuf = codec.getOutputBuffer(oi)!!
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIndex, outBuf, info)
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) eos = true
                    }
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    oi == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputDone && !muxerStarted) {
                            // 编码器卡住保护
                            break
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (muxerStarted) runCatching { muxer.stop() }
            muxer.release()
        }
        if (!muxerStarted) {
            throw IllegalStateException("AAC 编码器未就绪,请换 WAV 格式导出")
        }
    }
}
