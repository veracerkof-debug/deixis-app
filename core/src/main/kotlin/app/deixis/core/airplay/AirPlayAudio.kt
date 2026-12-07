package app.deixis.core.airplay

/*
 * Звук AirPlay: RTP по UDP (поток типа 96 из SETUP), AES-128-CBC, затем ALAC или AAC.
 *
 * Происхождение: порядок разбора (заголовок RTP 12 байт, шифруются только целые блоки по 16 байт, IV сбрасывается
 * на каждый пакет, ключ — sha512(ключ FairPlay + секрет ECDH)[0..16], значения ct 2/4/8 и ASC для AAC-ELD)
 * переписан по lib/raop_rtp.c, lib/raop_buffer.c и lib/raop_handlers.h проекта UxPlay (GPL-3.0),
 * который восходит к RPiPlay и shairplay (LGPL-2.1+). Подробности — в NOTICE.
 * В UxPlay декодирует GStreamer; здесь ALAC разбирается своим декодером (Alac.kt), AAC — платформой (см. [AirPlayAacFactory]).
 */

import app.deixis.core.AudioChunk
import app.deixis.core.AudioFormat
import java.io.Closeable
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Декодер AAC, который даёт платформа (MediaCodec на Android, FFmpeg на компьютере): кадр → PCM 16 бит стерео 44100 Гц. */
interface AirPlayAacDecoder : Closeable {
    /** null — кадр не разобран (испорчен или декодер ещё не выдал звук); соседние кадры это не трогает. */
    fun decode(frame: ByteArray): ByteArray?
}

fun interface AirPlayAacFactory {
    /** [asc] — AudioSpecificConfig. null — платформа этот вид AAC не умеет: звука не будет, картинка идёт. */
    fun create(asc: ByteArray): AirPlayAacDecoder?
}

/** Линейный пересчёт 44100 → 48000 Гц (стерео, 16 бит) с общим множителем громкости. Состояние хранится между пакетами. */
class LinearResampler(srcRate: Int = 44_100, dstRate: Int = AudioFormat.RATE) {
    private val step = srcRate.toDouble() / dstRate
    private var pos = 0.0
    private var prevL = 0
    private var prevR = 0

    fun process(pcm: ByteArray, gain: Float = 1f): ByteArray {
        val n = pcm.size / 4
        if (n == 0) return ByteArray(0)
        fun sample(k: Int, ch: Int): Int {
            if (k == 0) return if (ch == 0) prevL else prevR
            val i = (k - 1) * 4 + ch * 2
            return (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)
        }
        val out = java.io.ByteArrayOutputStream((n * 1.1).toInt() * 4 + 8)
        while (pos < n) {
            val idx = pos.toInt()
            val frac = pos - idx
            for (ch in 0..1) {
                val a = sample(idx, ch); val b = sample(idx + 1, ch)
                val v = ((a + (b - a) * frac) * gain).toInt().coerceIn(-32768, 32767)
                out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
            }
            pos += step
        }
        pos -= n
        prevL = sample(n, 0); prevR = sample(n, 1)
        return out.toByteArray()
    }
}

/**
 * Один звуковой поток: пакеты RTP → куски [AudioChunk] (48 кГц, как у остального звука трансляции) в [out].
 * Потерянные и повторные пакеты пропускаются (iPhone по UDP их не пересылает вовремя); звук идёт по мере прихода,
 * без отдельной подстройки под часы картинки — запас и сброс лишнего делает вывод ([app.deixis.core.AudioPacer]).
 */
class AirPlayAudio(
    val ct: Int,
    spf: Int,
    private val key: ByteArray,
    private val iv: ByteArray,
    aac: AirPlayAacFactory?,
    private val out: (AudioChunk) -> Unit,
) : Closeable {
    private val cipher = Cipher.getInstance("AES/CBC/NoPadding")
    private val keySpec = SecretKeySpec(key, "AES")
    private val resampler = LinearResampler()
    private var alac: AlacDecoder? = null
    private var aacDecoder: AirPlayAacDecoder? = null
    private var lastSeq = -1
    private var failures = 0

    /** Громкость iPhone (0..1): кнопки громкости на нём — ослабление здесь. */
    @Volatile var gain = 1f

    /** Умеет ли этот поток играть: ALAC всегда, AAC — если платформа дала декодер. */
    val supported: Boolean

    init {
        when (ct) {
            CT_ALAC -> alac = AlacDecoder(AlacConfig(frameLength = spf.takeIf { it in 1..16384 } ?: 352))
            CT_AAC_LC -> aacDecoder = aac?.create(ASC_AAC_LC)
            CT_AAC_ELD -> aacDecoder = aac?.create(ASC_AAC_ELD)
        }
        supported = alac != null || aacDecoder != null
    }

    /** Пакет RTP целиком. Мусор, чужие типы, повторы — молча пропускаются. */
    fun packet(buf: ByteArray, len: Int) {
        if (!supported || len <= RTP_HEADER + 8) return
        if ((buf[0].toInt() and 0xC0) != 0x80) return
        val type = buf[1].toInt() and 0x7F
        if (type != 0x60) return // 0x56 — повтор потерянного, 0x54 и прочее — служебное
        val seq = ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
        if (lastSeq >= 0) {
            val d = (seq - lastSeq) and 0xFFFF
            if (d == 0 || d > 0x8000) return
        }
        lastSeq = seq
        val ts = ((buf[4].toLong() and 0xFF) shl 24) or ((buf[5].toLong() and 0xFF) shl 16) or ((buf[6].toLong() and 0xFF) shl 8) or (buf[7].toLong() and 0xFF)
        val payload = buf.copyOfRange(RTP_HEADER, len)
        val plain = decrypt(payload) ?: return
        val pcm = try {
            alac?.decode(plain) ?: aacDecoder?.decode(plain)
        } catch (e: RuntimeException) {
            if (++failures == 1) app.deixis.diag.Log.w("airplay", "звук: пакет не разобран", e)
            null
        } ?: return
        val converted = resampler.process(pcm, gain)
        val ptsUs = ts * 1_000_000L / 44_100
        var at = 0
        while (at < converted.size) {
            val n = minOf(AudioFormat.MAX_CHUNK_BYTES, converted.size - at)
            out(AudioChunk(ptsUs + AudioFormat.ms(at).toLong() * 1000, converted.copyOfRange(at, at + n)))
            at += n
        }
    }

    /** Блоки по 16 байт шифруются, хвост — нет; IV на каждый пакет один и тот же. */
    internal fun decrypt(payload: ByteArray): ByteArray? {
        val whole = payload.size and 0xF.inv()
        if (whole == 0) return payload
        return try {
            cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv))
            val plain = cipher.doFinal(payload, 0, whole)
            if (whole == payload.size) plain else plain + payload.copyOfRange(whole, payload.size)
        } catch (_: Exception) { null }
    }

    override fun close() {
        runCatching { aacDecoder?.close() }
        aacDecoder = null; alac = null
    }

    companion object {
        const val RTP_HEADER = 12
        const val CT_ALAC = 2
        const val CT_AAC_LC = 4
        const val CT_AAC_ELD = 8
        /** AudioSpecificConfig: AAC-LC, 44100 Гц, стерео. */
        val ASC_AAC_LC = byteArrayOf(0x12, 0x10)
        /** AudioSpecificConfig: AAC-ELD, 44100 Гц, стерео, кадр 480 отсчётов (как у UxPlay: f8 e8 50 00). */
        val ASC_AAC_ELD = byteArrayOf(0xF8.toByte(), 0xE8.toByte(), 0x50, 0x00)

        /** Громкость AirPlay: от −30 дБ до 0; −144 — «выключен звук». Линейный множитель. */
        fun gainFromDb(db: Float): Float = when {
            db <= -144f -> 0f
            db >= 0f -> 1f
            else -> Math.pow(10.0, db.coerceAtLeast(-30f) / 20.0).toFloat()
        }
    }
}
