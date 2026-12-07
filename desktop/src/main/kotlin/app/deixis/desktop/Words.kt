package app.deixis.desktop

import java.util.Locale

/**
 * Строки окон самой программы на компьютере: русский (основной), узбекский латиницей, английский —
 * по языку системы. Пульт внутри окна переводится сам (его язык выбирают в настройках пульта).
 */
object Words {
    /** Как у пульта: узбекский и английский — по языку системы, остальные — русский (основной). */
    private val lang: Int = when (Locale.getDefault().language) {
        "uz" -> 1
        "en" -> 2
        else -> 0
    }

    private fun t(ru: String, uz: String, en: String) = arrayOf(ru, uz, en)[lang]

    val logFolder get() = t("Журнал программы…", "Dastur jurnali…", "App log…")
    val connectCard get() = t("QR и код подключения на экране", "Ulanish QR va kodi ekranda", "Connect QR and code on screen")
    val operatorTitle get() = t("Deixis — пульт", "Deixis — pult", "Deixis — remote")
    val newConnect get() = t("Новое подключение", "Yangi ulanish", "New connection")
    val newConnectAsk get() = t(
        "Это устройство ввело верный PIN и просит управлять экраном. Пустить?",
        "Bu qurilma to‘g‘ri PIN kiritdi va ekranni boshqarishni so‘ramoqda. Ruxsat berilsinmi?",
        "This device entered the correct PIN and asks to control the screen. Let it in?",
    )
    val airPlayAccess get() = t("Допуск AirPlay", "AirPlay ruxsati", "AirPlay access")
    val airPlayAsk get() = t("Спрашивать оператора", "Operatordan so‘rash", "Ask the operator")
    val airPlayOpen get() = t("Без вопроса", "So‘roqsiz", "Without asking")
    fun airPlayPassword(pw: String?) = t(
        "По паролю" + (pw?.let { ": $it" } ?: ""), "Parol bo‘yicha" + (pw?.let { ": $it" } ?: ""), "By password" + (pw?.let { ": $it" } ?: ""),
    )
    /** Подсказка перед показом с iPhone: уведомления iPhone попадают в зал, пока он не в режиме «Не беспокоить». */
    val airPlayHint get() = t(
        "На iPhone или iPad включить «Не беспокоить» (Пункт управления → Фокусировка): иначе уведомления и звонки покажутся в зале.",
        "iPhone yoki iPad’da «Bezovta qilmang» rejimini yoqing (Boshqaruv markazi → Fokus): aks holda bildirishnomalar va qo‘ng‘iroqlar zalda ko‘rinadi.",
        "On the iPhone or iPad turn on Do Not Disturb (Control Center → Focus): otherwise notifications and calls show up in the hall.",
    )
    val airPlayAskText get() = t(
        "Это устройство просит показать свой экран по AirPlay. Пустить? Пока не разрешено, в зал ничего не выводится. ",
        "Bu qurilma ekranini AirPlay orqali ko‘rsatishni so‘ramoqda. Ruxsat berilsinmi? Ruxsatgacha zalga hech narsa chiqmaydi. ",
        "This device asks to show its screen over AirPlay. Let it in? Nothing reaches the hall until allowed. ",
    ) + airPlayHint
    val allow get() = t("Разрешить", "Ruxsat berish", "Allow")
    val reject get() = t("Отклонить", "Rad etish", "Reject")
    val exit get() = t("Выйти", "Chiqish", "Exit")
    val exitAsk get() = t("Закрыть Deixis и остановить приём?", "Deixis yopilib, qabul to‘xtatilsinmi?", "Close Deixis and stop receiving?")
    val close get() = t("Закрыть", "Yopish", "Close")
    val cancel get() = t("Отмена", "Bekor qilish", "Cancel")
    val browser get() = t("Браузер", "Brauzer", "Browser")
    val ok get() = t("Понятно", "Tushunarli", "OK")
    val noticeTitle get() = t("Deixis — важное", "Deixis — muhim", "Deixis — notice")
    fun portBusy(wanted: Int, used: Int) = t(
        "Порт $wanted занят другой программой. Deixis работает на порту $used: экран по-прежнему находится в сети, адрес в QR уже с новым портом.",
        "$wanted-port boshqa dastur tomonidan band. Deixis $used-portda ishlamoqda: ekran tarmoqda topiladi, QR dagi manzil yangi port bilan.",
        "Port $wanted is used by another program. Deixis runs on port $used: the screen is still found on the network and the QR carries the new port.",
    )
    fun portFailed(wanted: Int) = t(
        "Порт $wanted занят, свободного порта рядом нет. Закрыть программу, которая его держит, и запустить Deixis снова.",
        "$wanted-port band, yaqinida bo‘sh port yo‘q. Uni ushlab turgan dasturni yopib, Deixis ni qayta ishga tushirish kerak.",
        "Port $wanted is busy and no free port is nearby. Close the program holding it and start Deixis again.",
    )
    val firewallBlocked get() = t(
        "Брандмауэр Windows блокирует входящие подключения к Deixis: телефоны и iPhone не найдут и не подключат этот компьютер. Исправить: пульт → Настройки → «Доступ в сеть (брандмауэр Windows)».",
        "Windows xavfsizlik devori Deixis ga kiruvchi ulanishlarni to‘sib turibdi: telefon va iPhone bu kompyuterni topa olmaydi. Tuzatish: pult → Sozlamalar → «Tarmoqqa ruxsat (Windows xavfsizlik devori)».",
        "Windows Firewall blocks incoming connections to Deixis: phones and iPhones will not find or reach this computer. Fix: remote → Settings → “Network access (Windows Firewall)”.",
    )
    val firewallMissing get() = t(
        "Для Deixis не открыт доступ в сеть в брандмауэре Windows (нужен для всех сетей, не только частных): телефоны могут не подключиться. Исправить: пульт → Настройки → «Доступ в сеть (брандмауэр Windows)».",
        "Windows xavfsizlik devorida Deixis uchun tarmoq ruxsati ochilmagan (faqat shaxsiy emas, hamma tarmoqlar uchun): telefonlar ulana olmasligi mumkin. Tuzatish: pult → Sozlamalar → «Tarmoqqa ruxsat (Windows xavfsizlik devori)».",
        "Windows Firewall access for Deixis is not open (it must cover all networks, not only private ones): phones may fail to connect. Fix: remote → Settings → “Network access (Windows Firewall)”.",
    )
    fun moreWaiting(n: Int) = t("Ещё ждут: $n.", "Yana kutmoqda: $n.", "Also waiting: $n.")
}
