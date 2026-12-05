package com.guitarlab.app.audio

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/** WAV(PCM16)写出 */
object WavWriter {

    fun write(samples: FloatArray, sampleRate: Int, file: File) {
        FileOutputStream(file).use { write(samples, sampleRate, it) }
    }

    fun write(samples: FloatArray, sampleRate: Int, out: OutputStream) {
        val dataLen = samples.size * 2
        val header = ByteArray(44)
        putStr(header, 0, "RIFF")
        putInt(header, 4, 36 + dataLen)
        putStr(header, 8, "WAVE")
        putStr(header, 12, "fmt ")
        putInt(header, 16, 16)
        putShort(header, 20, 1)          // PCM
        putShort(header, 22, 1)          // mono
        putInt(header, 24, sampleRate)
        putInt(header, 28, sampleRate * 2)
        putShort(header, 32, 2)          // block align
        putShort(header, 34, 16)         // bits
        putStr(header, 36, "data")
        putInt(header, 40, dataLen)
        out.write(header)

        val buf = ByteArray(dataLen)
        for (i in samples.indices) {
            val v = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt()
            buf[i * 2] = (v and 0xFF).toByte()
            buf[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        out.write(buf)
    }

    private fun putStr(b: ByteArray, off: Int, s: String) {
        for (i in s.indices) b[off + i] = s[i].code.toByte()
    }
    private fun putInt(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte(); b[off + 1] = ((v shr 8) and 0xFF).toByte()
        b[off + 2] = ((v shr 16) and 0xFF).toByte(); b[off + 3] = ((v shr 24) and 0xFF).toByte()
    }
    private fun putShort(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte(); b[off + 1] = ((v shr 8) and 0xFF).toByte()
    }
}
