package app.deixis.phone

import android.content.Context
import app.deixis.core.DeixisJson
import app.deixis.core.light.LightInfo
import java.io.File

/**
 * Телефон-светильник (только Deixis Dev): если устройство назначено светильником и светило, приложение при запуске
 * сразу открывает экран и светит. Выход — «Назад» дважды на экране: следующий запуск открывает обычный пульт
 * (иначе из светильника нельзя было бы вернуться к пульту на этом же телефоне); снова светить — «Стать экраном».
 */
internal object LuminaireLaunch {
    private const val PREFS = "luminaire"
    private const val KEY_EXITED = "exited"

    fun shouldResume(context: Context): Boolean =
        BuildConfig.EDITION == "dev" && !exited(context) && savedLight(context)?.let { it.luminaire && it.state.on } == true

    fun markExited(context: Context, exited: Boolean) {
        if (BuildConfig.EDITION != "dev") return
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_EXITED, exited).apply() }
    }

    private fun exited(context: Context): Boolean =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_EXITED, false) }.getOrDefault(false)

    /** То, что приёмник сохранил при последней команде света (`screen/light.json` рядом с остальными данными экрана). */
    private fun savedLight(context: Context): LightInfo? = runCatching {
        File(File(context.filesDir, "screen"), "light.json").takeIf { it.isFile }
            ?.let { DeixisJson.decodeFromString(LightInfo.serializer(), it.readText()) }
    }.getOrNull()
}
