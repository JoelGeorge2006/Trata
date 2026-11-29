package app.trata.phone.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Minimal 16-bit PCM mono WAV read/write (recordings, golden clip, read-back clips). */
object Wav {
    fun write(file: File, samples: FloatArray, sampleRate: Int = Engines.SAMPLE_RATE) {
        file.parentFile?.mkdirs()
        val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) data.putShort((s.coerceIn(-1f, 1f) * 32767).toInt().toShort())
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + data.capacity()).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
            .putShort(2).putShort(16)
        h.put("data".toByteArray()).putInt(data.capacity())
        file.outputStream().use { it.write(h.array()); it.write(data.array()) }
    }

    data class Pcm(val samples: FloatArray, val sampleRate: Int)

    /** Reads PCM16 mono/stereo WAV (stereo is averaged). Throws on anything else. */
    fun read(file: File): Pcm {
        RandomAccessFile(file, "r").use { raf ->
            val bytes = ByteArray(raf.length().toInt())
            raf.readFully(bytes)
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") { "not a WAV: $file" }
            var pos = 12
            var channels = 1
            var rate = Engines.SAMPLE_RATE
            var bits = 16
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4)
                val len = b.getInt(pos + 4)
                if (id == "fmt ") {
                    channels = b.getShort(pos + 10).toInt()
                    rate = b.getInt(pos + 12)
                    bits = b.getShort(pos + 22).toInt()
                } else if (id == "data") {
                    require(bits == 16) { "only 16-bit WAV supported" }
                    val n = minOf(len, bytes.size - pos - 8) / 2 / channels
                    val out = FloatArray(n)
                    for (i in 0 until n) {
                        var acc = 0f
                        for (c in 0 until channels) acc += b.getShort(pos + 8 + (i * channels + c) * 2) / 32768f
                        out[i] = acc / channels
                    }
                    return Pcm(out, rate)
                }
                pos += 8 + len + (len and 1)
            }
            error("no data chunk in $file")
        }
    }

    /** Linear resample to 16 kHz (golden clips recorded at 44.1/48 kHz). */
    fun to16k(p: Pcm): FloatArray {
        if (p.sampleRate == Engines.SAMPLE_RATE) return p.samples
        val ratio = p.sampleRate.toDouble() / Engines.SAMPLE_RATE
        val n = (p.samples.size / ratio).toInt()
        return FloatArray(n) { i ->
            val x = i * ratio
            val i0 = x.toInt().coerceAtMost(p.samples.lastIndex)
            val i1 = (i0 + 1).coerceAtMost(p.samples.lastIndex)
            val f = (x - i0).toFloat()
            p.samples[i0] * (1 - f) + p.samples[i1] * f
        }
    }
}
