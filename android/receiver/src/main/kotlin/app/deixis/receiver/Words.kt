package app.deixis.receiver

import java.util.Locale

/**
 * Строки самого приёмника на Android (кнопки на экране подключения): русский (основной), узбекский латиницей,
 * английский — по языку системы. Без обращения на «ты» и «вы». Пульт переводится в своём приложении.
 */
object Words {
    private val lang: Int get() = when (Locale.getDefault().language) {
        "uz" -> 1
        "en" -> 2
        else -> 0
    }

    private fun t(ru: String, uz: String, en: String) = arrayOf(ru, uz, en)[lang]

    val exit get() = t("Выйти", "Chiqish", "Exit")
    val exitAsk get() = t("Закрыть Deixis и остановить приём?", "Deixis yopilib, qabul to‘xtatilsinmi?", "Close Deixis and stop receiving?")
    val close get() = t("Закрыть", "Yopish", "Close")
    val screenOn get() = t("Deixis: экран работает", "Deixis: ekran ishlayapti", "Deixis: screen is on")
    val updateChannel get() = t("Обновление", "Yangilanish", "Update")
    val updateDownloading get() = t("Deixis: загрузка обновления", "Deixis: yangilanish yuklanmoqda", "Deixis: downloading update")
    val screenChannel get() = t("Экран", "Ekran", "Screen")
    val cancel get() = t("Отмена", "Bekor qilish", "Cancel")
    val overlayMissing get() = t(
        "автозапуск не сработает: в настройках устройства включить «Поверх других окон» для Deixis",
        "avtoishga tushirish ishlamaydi: qurilma sozlamalarida Deixis uchun «Boshqa oynalar ustida» yoqilsin",
        "autostart will not work: enable “Display over other apps” for Deixis in device settings",
    )
}
