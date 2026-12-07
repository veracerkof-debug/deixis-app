package app.deixis.core.airplay

/*
 * Декодер ALAC (Apple Lossless) для звука AirPlay: без потерь, чистый Kotlin, работает и на компьютере, и на Android.
 *
 * Происхождение: UxPlay отдаёт ALAC в GStreamer; здесь формат разобран заново по открытой спецификации Apple
 * (Apple Lossless Audio Codec, Apache-2.0, https://github.com/macosforge/alac) и сверен с декодером FFmpeg (LGPL-2.1+)
 * по поведению; код построчно не копировался. Проверка — AlacTest на кадрах, закодированных FFmpeg.
 * Подробности — в NOTICE.
 */

/** Параметры ALAC (24 байта «магической куки»). Для iPhone: 352 отсчёта в кадре, 16 бит, 2 канала, 44100 Гц. */
class AlacConfig(
    val frameLength: Int = 352,
    val bitDepth: Int = 16,
    val pb: Int = 40,
    val mb: Int = 10,
    val kb: Int = 14,
    val channels: Int = 2,
    val sampleRate: Int = 44100,
) {
    companion object {
        /** Куки: frameLength(4) версия(1) bitDepth(1) pb(1) mb(1) kb(1) каналы(1) maxRun(2) maxFrameBytes(4) avgBitRate(4) sampleRate(4). */
        fun fromCookie(c: ByteArray): AlacConfig? {
            if (c.size < 24) return null
            fun u8(i: Int) = c[i].toInt() and 0xFF
            fun u32(i: Int) = (u8(i) shl 24) or (u8(i + 1) shl 16) or (u8(i + 2) shl 8) or u8(i + 3)
            val frame = u32(0)
            if (frame <= 0 || frame > 16384 || u8(5) != 16 || u8(9) !in 1..2) return null
            return AlacConfig(frame, u8(5), u8(6), u8(7), u8(8), u8(9), u32(20))
        }
    }
}

class AlacDecoder(private val cfg: AlacConfig = AlacConfig()) {
    private val mixU = IntArray(cfg.frameLength)
    private val mixV = IntArray(cfg.frameLength)
    private val predU = IntArray(cfg.frameLength)
    private val predV = IntArray(cfg.frameLength)

    /** Читатель битов, старший бит первым. Выход за конец — исключение: кадр испорчен. */
    private class Bits(val d: ByteArray) {
        var pos = 0
        private val limit = d.size * 8

        fun read(n: Int): Int {
            if (n == 0) return 0
            if (n > 16) { val hi = read(n - 16); return (hi shl 16) or read(16) }
            if (pos + n > limit) throw IllegalStateException("конец кадра")
            val b = pos ushr 3
            var acc = 0
            for (i in 0 until 3) acc = (acc shl 8) or (if (b + i < d.size) d[b + i].toInt() and 0xFF else 0)
            val v = (acc ushr (24 - (pos and 7) - n)) and ((1 shl n) - 1)
            pos += n
            return v
        }

        fun peek(n: Int): Int { val p = pos; val v = read(n); pos = p; return v }
        fun skip(n: Int) { pos += n; if (pos > limit) throw IllegalStateException("конец кадра") }
        fun signed(n: Int): Int = (read(n) shl (32 - n)) shr (32 - n)
    }

    /**
     * Один пакет ALAC → PCM 16 бит little-endian, каналы чередуются. null — пакет не разобрать
     * (испорчен или формат, которого нет у iPhone: 20 и 24 бита); соседние пакеты это не трогает.
     */
    fun decode(packet: ByteArray): ByteArray? = try { decodeFrame(packet) } catch (_: RuntimeException) { null }

    private fun decodeFrame(packet: ByteArray): ByteArray? {
        val bits = Bits(packet)
        var out: ByteArray? = null
        while (true) {
            val tag = bits.read(3)
            if (tag == ID_END) break
            if (tag != ID_SCE && tag != ID_CPE && tag != ID_LFE) return null
            val channels = if (tag == ID_CPE) 2 else 1
            if (channels > cfg.channels && out == null && cfg.channels == 1) return null
            bits.skip(4 + 12) // номер элемента и неиспользуемые биты
            val partial = bits.read(1) != 0
            val shifted = bits.read(2)
            val verbatim = bits.read(1) != 0
            if (shifted != 0 || cfg.bitDepth != 16) return null
            val samples = if (partial) bits.read(32) else cfg.frameLength
            if (samples <= 0 || samples > cfg.frameLength) return null
            val result = out ?: ByteArray(samples * 2 * channels).also { out = it }
            if (result.size != samples * 2 * channels) return null
            if (verbatim) {
                for (i in 0 until samples) for (c in 0 until channels) put(result, (i * channels + c), bits.signed(16))
            } else {
                val mixBits = bits.read(8)
                val mixRes = bits.read(8).toByte().toInt()
                val mode = IntArray(2); val quant = IntArray(2); val mult = IntArray(2); val order = IntArray(2)
                val coefs = Array(2) { IntArray(32) }
                for (c in 0 until channels) {
                    mode[c] = bits.read(4); quant[c] = bits.read(4)
                    mult[c] = bits.read(3); order[c] = bits.read(5)
                    for (j in 0 until order[c]) coefs[c][j] = bits.signed(16)
                }
                val chanBits = cfg.bitDepth + channels - 1
                for (c in 0 until channels) {
                    val pred = if (c == 0) predU else predV
                    val mix = if (c == 0) mixU else mixV
                    rice(bits, pred, samples, chanBits, mult[c] * cfg.pb / 4)
                    if (mode[c] == 15) predict(pred, pred, samples, chanBits, null, 31, 0)
                    else if (mode[c] != 0) return null
                    predict(pred, mix, samples, chanBits, coefs[c], order[c], quant[c])
                }
                if (channels == 2) {
                    for (i in 0 until samples) {
                        var a = mixU[i]; val b = mixV[i]
                        if (mixRes != 0) { a -= (b * mixRes) shr mixBits; put(result, i * 2, b + a); put(result, i * 2 + 1, a) }
                        else { put(result, i * 2, a); put(result, i * 2 + 1, b) }
                    }
                } else for (i in 0 until samples) put(result, i, mixU[i])
            }
        }
        return out
    }

    private fun put(b: ByteArray, index: Int, v: Int) {
        b[index * 2] = v.toByte(); b[index * 2 + 1] = (v shr 8).toByte()
    }

    private fun log2(x: Int): Int = if (x <= 0) 0 else 31 - Integer.numberOfLeadingZeros(x)

    private fun scalar(bits: Bits, k: Int, bps: Int): Int {
        var x = 0
        while (x < 9 && bits.read(1) == 1) x++
        if (x > 8) return bits.read(bps)
        if (k != 1) {
            val extra = bits.peek(k)
            x = (x shl k) - x
            if (extra > 1) { x += extra - 1; bits.skip(k) } else bits.skip(k - 1)
        }
        return x
    }

    /** Адаптивный Голомб-Райс: разностный сигнал канала. */
    private fun rice(bits: Bits, out: IntArray, n: Int, bps: Int, histMult: Int) {
        var history = cfg.mb
        var signMod = 0
        var i = 0
        while (i < n) {
            var k = minOf(log2((history ushr 9) + 3), cfg.kb)
            var x = scalar(bits, k, bps) + signMod
            signMod = 0
            out[i] = (x ushr 1) xor -(x and 1)
            history = if (x > 0xFFFF) 0xFFFF else history + x * histMult - ((history * histMult) ushr 9)
            if (history < 128 && i + 1 < n) {
                k = minOf(7 - log2(history) + ((history + 16) ushr 6), cfg.kb)
                val block = scalar(bits, k, 16)
                if (block > 0) {
                    if (block >= n - i) throw IllegalStateException("серия нулей длиннее кадра")
                    for (j in 1..block) out[i + j] = 0
                    i += block
                }
                if (block <= 0xFFFF) signMod = 1
                history = 0
            }
            i++
        }
    }

    private fun sign(v: Int) = if (v > 0) 1 else if (v < 0) -1 else 0
    private fun extend(v: Int, bps: Int) = (v shl (32 - bps)) shr (32 - bps)

    /** Линейное предсказание с самонастройкой коэффициентов; [order] 31 — простая разность. */
    private fun predict(err: IntArray, out: IntArray, n: Int, bps: Int, coefs: IntArray?, order: Int, quant: Int) {
        out[0] = err[0]
        if (n <= 1) return
        if (order == 0) { for (i in 1 until n) out[i] = err[i]; return }
        if (order == 31) { for (i in 1 until n) out[i] = extend(out[i - 1] + err[i], bps); return }
        coefs ?: return
        var i = 1
        while (i <= order && i < n) { out[i] = extend(out[i - 1] + err[i], bps); i++ }
        while (i < n) {
            var sum = 0
            val d = out[i - order - 1]
            for (j in 0 until order) sum += (out[i - 1 - j] - d) * coefs[j]
            var e = err[i]
            out[i] = extend(d + ((sum + (1 shl (quant - 1))) shr quant) + e, bps)
            val es = sign(e)
            if (es != 0) {
                var jj = 0
                while (jj < order && e * es > 0) {
                    val j = order - 1 - jj // от самого старого отсчёта к новому
                    val v = d - out[i - 1 - j]
                    val s = sign(v) * es
                    coefs[j] -= s
                    e -= ((v * s) shr quant) * (jj + 1)
                    jj++
                }
            }
            i++
        }
    }

    private companion object {
        const val ID_SCE = 0
        const val ID_CPE = 1
        const val ID_LFE = 3
        const val ID_END = 7
    }
}
