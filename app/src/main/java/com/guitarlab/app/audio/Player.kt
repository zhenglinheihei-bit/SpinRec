package com.guitarlab.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/**
 * AudioTrack 播放工具:A/B 试听 + 引导音。
 * 输出统一 PCM16;MODE_STREAM 流式播放(静态缓冲对长录音会超设备上限)。
 */
object Player {

    private var track: AudioTrack? = null

    @Volatile
    private var stopped = true
    private var rate = 44100

    /** 播放令牌:每次 play 递增,旧轮询/旧写线程自动失效 */
    @Volatile
    var playToken = 0L
        private set

    /** 播放整段 PCM float(内部转 PCM16),后台线程流式写入 */
    fun play(samples: FloatArray, sampleRate: Int, volume: Float = 1f) {
        stop()
        rate = sampleRate
        val token = ++playToken
        val shorts = ShortArray(samples.size)
        for (i in samples.indices) {
            shorts[i] = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, sampleRate)     // 至少 0.5s,抗卡顿
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufSize)
            .build()
        track = t
        stopped = false
        t.setVolume(volume)
        t.play()
        Thread {
            var off = 0
            val chunk = (bufSize / 2).coerceAtLeast(2048)
            while (!stopped && token == playToken && off < shorts.size) {
                val n = t.write(shorts, off, minOf(shorts.size - off, chunk))
                if (n <= 0) break
                off += n
            }
        }.also { it.isDaemon = true }.start()
    }

    /** 当前播放位置(秒),未在播放返回 -1 */
    fun currentSeconds(): Float {
        val t = track ?: return -1f
        if (stopped) return -1f
        return t.playbackHeadPosition.toFloat() / rate
    }

    fun stop() {
        stopped = true
        playToken++
        track?.let { tr ->
            runCatching { tr.stop() }
            tr.release()
        }
        track = null
    }

    fun isPlaying(): Boolean = !stopped && track != null
}
