package app.deixis.receiver

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import app.deixis.core.AudioOutHost
import java.io.File

/**
 * Звуковые выходы Android-экрана (динамик, HDMI, Bluetooth, USB). Выбор хранится в файле; отключённое устройство —
 * играет выход по умолчанию. Нужен Android 6+, ниже — список пуст и блок на пульте не показывается.
 */
class AndroidAudioOut(context: Context, private val file: File) : AudioOutHost {
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private fun outputs(): List<AudioDeviceInfo> = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.isSink }.toList() }.getOrDefault(emptyList())
    private fun label(d: AudioDeviceInfo): String {
        val kind = when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Динамик"
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG -> "Разъём 3,5 мм"
            else -> "Выход"
        }
        val n = d.productName?.toString().orEmpty()
        return if (n.isBlank()) kind else "$kind: $n"
    }

    override fun devices() = outputs().map(::label).distinct()
    override fun selected(): String? = runCatching { file.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()
    override fun select(name: String?) { runCatching { if (name == null) file.delete() else file.writeText(name) } }

    /** Устройство для AudioTrack; null — выбора нет или устройство отключено. */
    fun preferred(): AudioDeviceInfo? = selected()?.let { want -> outputs().firstOrNull { label(it) == want } }
}
