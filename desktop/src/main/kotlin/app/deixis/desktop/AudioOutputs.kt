package app.deixis.desktop

import java.io.File
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Line
import javax.sound.sampled.Mixer
import javax.sound.sampled.SourceDataLine
import javax.sound.sampled.AudioFormat as JAudioFormat

/**
 * Выбор звукового выхода компьютера для звука трансляции экрана (колонки проектора, Bluetooth, USB-карта, наушники).
 * Выбор хранится в файле; нет такого устройства (отключили) — играет выход по умолчанию, трансляция не прерывается.
 */
object AudioOutputs {
    @Volatile var file: File? = null

    /** Имена устройств, на которые умеет играть стерео 16 бит. */
    fun names(fmt: JAudioFormat): List<String> = runCatching {
        AudioSystem.getMixerInfo().filter { info ->
            runCatching { AudioSystem.getMixer(info).isLineSupported(Line.Info(SourceDataLine::class.java)) }.getOrDefault(false)
        }.map { it.name }.distinct()
    }.getOrDefault(emptyList())

    fun preferred(): String? = runCatching { file?.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()

    fun set(name: String?) {
        val f = file ?: return
        runCatching { if (name == null) f.delete() else f.writeText(name) }
    }

    /** Линия на выбранное устройство; null — выбора нет или устройство недоступно (тогда берётся выход по умолчанию). */
    fun line(fmt: JAudioFormat): SourceDataLine? {
        val want = preferred() ?: return null
        val info = AudioSystem.getMixerInfo().firstOrNull { it.name == want } ?: return null
        return runCatching { AudioSystem.getMixer(info).getLine(javax.sound.sampled.DataLine.Info(SourceDataLine::class.java, fmt)) as SourceDataLine }.getOrNull()
    }
}
