package app.deixis.phone

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import app.deixis.core.PowerAction
import app.deixis.core.QR_MAX
import app.deixis.core.QrKind
import app.deixis.core.classroom.ClassEvent
import app.deixis.core.classroom.ClassEventKind

/** Язык интерфейса пульта: русский (основной), узбекский латиницей, английский. */
enum class Lang(val code: String) { RU("ru"), UZ("uz"), EN("en") }

/**
 * Текущий язык пульта. Выбирается в настройках (AppSettings.lang); null там — как в системе.
 * Корень интерфейса пересоздаётся по [flow], поэтому строки [L] читаются заново при смене языка.
 */
object I18n {
    @Volatile var lang: Lang = fromSystem()
        private set
    private val state = MutableStateFlow(lang)
    val flow: StateFlow<Lang> get() = state

    /** Язык системы: русский для русского, украинского, белорусского и казахского; узбекский; иначе английский. */
    fun fromSystem(): Lang = when (Locale.getDefault().language) {
        "ru", "uk", "be", "kk" -> Lang.RU
        "uz" -> Lang.UZ
        else -> Lang.EN
    }

    /** Код из настроек: «ru», «uz», «en»; null или незнакомый — как в системе. */
    fun of(code: String?): Lang = Lang.entries.firstOrNull { it.code == code } ?: fromSystem()

    fun apply(code: String?) {
        val l = of(code)
        lang = l
        state.value = l
    }

    /** Локаль для дат и месяцев на языке пульта (узбекский — латиница). */
    val locale: Locale
        get() = when (lang) {
            Lang.RU -> Locale.forLanguageTag("ru")
            Lang.UZ -> Locale.forLanguageTag("uz-Latn")
            Lang.EN -> Locale.ENGLISH
        }
}

/**
 * Все строки интерфейса пульта на трёх языках. Свойства — готовые строки на текущем языке,
 * функции — шаблоны с числами и именами. Без обращения на «ты» и «вы»: инфинитив и безличные формы.
 */
object L {
    /** Пульт работает на компьютере: «файлы телефона» становятся «файлами компьютера» (задаёт Controller при создании). */
    @Volatile var onComputer = false

    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) {
        Lang.RU -> ru
        Lang.UZ -> uz
        Lang.EN -> en
    }

    /** Русское множественное: 1 слайд, 2 слайда, 5 слайдов. */
    fun ruPlural(n: Int, one: String, few: String, many: String): String {
        val m10 = n % 10
        val m100 = n % 100
        return when {
            m10 == 1 && m100 != 11 -> one
            m10 in 2..4 && m100 !in 12..14 -> few
            else -> many
        }
    }

    // ——— Общие действия и состояния ———

    /** Качество связи по отклику экрана: до 30 мс — отличная, до 100 — хорошая, до 300 — слабая, дальше — плохая. */
    fun linkQuality(ms: Int): String = when {
        ms < 30 -> t("связь отличная · $ms мс", "aloqa a’lo · $ms ms", "link excellent · $ms ms")
        ms < 100 -> t("связь хорошая · $ms мс", "aloqa yaxshi · $ms ms", "link good · $ms ms")
        ms < 300 -> t("связь слабая · $ms мс", "aloqa zaif · $ms ms", "link weak · $ms ms")
        else -> t("связь плохая · $ms мс", "aloqa yomon · $ms ms", "link poor · $ms ms")
    }
    fun wifiLevelText(level: Int): String = when {
        level >= 4 -> t("Wi-Fi: отличный сигнал", "Wi-Fi: signal a’lo", "Wi-Fi: excellent signal")
        level == 3 -> t("Wi-Fi: хороший сигнал", "Wi-Fi: signal yaxshi", "Wi-Fi: good signal")
        level == 2 -> t("Wi-Fi: слабый сигнал", "Wi-Fi: signal zaif", "Wi-Fi: weak signal")
        else -> t("Wi-Fi: очень слабый сигнал", "Wi-Fi: signal juda zaif", "Wi-Fi: very weak signal")
    }
    val weakLinkGentle: String get() = t("Связь слабая: заранее отправлены ближайшие файлы, остальные уйдут, когда понадобятся", "Aloqa zaif: yaqin fayllar oldindan yuborildi, qolganlari kerak bo‘lganda yuboriladi", "The link is weak: the nearest files are sent ahead, the rest go when needed")
    val sharePackage: String get() = t("Отдать по Wi-Fi", "Wi-Fi orqali berish", "Share over Wi-Fi")
    val schemeAll: String get() = t("Все", "Hammasi", "All")
    val schemeRowsOf: (Int, Int) -> String get() = { n, m -> t("Строк: $n из $m", "Qator: $n / $m", "Rows: $n of $m") }
    val drillNext: String get() = t("Дальше", "Keyingisi", "Next")
    val drillRestart: String get() = t("Сначала", "Boshidan", "Restart")
    val drillItemOf: (Int, Int) -> String get() = { n, m -> t("Пример $n из $m", "Misol $n / $m", "Example $n of $m") }
    val scanQr: String get() = t("Сканировать QR-код", "QR-kodni skanerlash", "Scan QR code")
    val cameraNeeded: String get() = t("Для сканирования нужен доступ к камере. Ввести адрес можно и вручную.", "Skanerlash uchun kameraga ruxsat kerak. Manzilni qo‘lda ham kiritish mumkin.", "Scanning needs camera access. The address can be typed instead.")
    val connect: String get() = t("Подключить", "Ulash", "Connect")
    val newConnect: String get() = t("Новое подключение", "Yangi ulanish", "New connection")
    val newConnectAsk: String get() = t(
        "Это устройство ввело верный PIN и просит управлять экраном. PIN виден всем в зале — пустите, только если знаете, кто это.",
        "Bu qurilma to‘g‘ri PIN kiritdi va ekranni boshqarishni so‘ramoqda. PIN zaldagi hammaga ko‘rinadi — kimligini bilsangizgina ruxsat bering.",
        "This device entered the correct PIN and asks to control the screen. The PIN is visible to everyone in the room — allow only if you know who it is.",
    )
    val allow: String get() = t("Разрешить", "Ruxsat berish", "Allow")
    val reject: String get() = t("Отклонить", "Rad etish", "Reject")
    val browserDevice: String get() = t("Браузер", "Brauzer", "Browser")
    val disconnect: String get() = t("Отключить", "Uzish", "Disconnect")
    val retry: String get() = t("Повторить", "Qayta urinish", "Retry")
    val close: String get() = t("Закрыть", "Yopish", "Close")
    val save: String get() = t("Сохранить", "Saqlash", "Save")
    val saved: String get() = t("Сохранено", "Saqlandi", "Saved")
    val delete: String get() = t("Удалить", "O‘chirish", "Delete")
    val deleted: String get() = t("Удалено", "O‘chirildi", "Deleted")
    val cancel: String get() = t("Отменить", "Bekor qilish", "Cancel")
    val cancelShort: String get() = t("Отмена", "Bekor qilish", "Cancel")
    val remove: String get() = t("Убрать", "Olib tashlash", "Remove")
    val removeAll: String get() = t("Убрать всё", "Hammasini olib tashlash", "Remove all")
    val create: String get() = t("Создать", "Yaratish", "Create")
    val duplicate: String get() = t("Дублировать", "Nusxalash", "Duplicate")
    val rename: String get() = t("Переименовать", "Nomini o‘zgartirish", "Rename")
    val update: String get() = t("Обновить", "Yangilash", "Update")
    val show: String get() = t("Показать", "Ko‘rsatish", "Show")
    val find: String get() = t("Найти", "Topish", "Find")
    val search: String get() = t("Поиск", "Qidirish", "Search")
    val done: String get() = t("Готово", "Tayyor", "Done")
    val gotIt: String get() = t("Понятно", "Tushunarli", "Got it")
    val restore: String get() = t("Восстановить", "Tiklash", "Restore")
    val add: String get() = t("Добавить", "Qo‘shish", "Add")
    val actions: String get() = t("Действия", "Amallar", "Actions")
    val settings: String get() = t("Настройки", "Sozlamalar", "Settings")
    val nothingFound: String get() = t("Ничего не найдено", "Hech narsa topilmadi", "Nothing found")
    val nothingFoundDot: String get() = t("Ничего не найдено.", "Hech narsa topilmadi.", "Nothing found.")
    val empty: String get() = t("Пусто", "Bo‘sh", "Empty")
    val emptyHere: String get() = t("Здесь пусто", "Bu yerda bo‘sh", "Nothing here")
    val untitled: String get() = t("Без названия", "Nomsiz", "Untitled")
    val title: String get() = t("Название", "Nomi", "Title")
    val date: String get() = t("Дата", "Sana", "Date")
    val up: String get() = t("Выше", "Yuqoriga", "Up")
    val down: String get() = t("Ниже", "Pastga", "Down")
    val prev: String get() = t("Назад", "Orqaga", "Back")
    val next: String get() = t("Дальше", "Oldinga", "Next")
    val smaller: String get() = t("Меньше", "Kichikroq", "Smaller")
    val bigger: String get() = t("Больше", "Kattaroq", "Bigger")
    val preparing: String get() = t("Подготовка…", "Tayyorlanmoqda…", "Preparing…")
    val checking: String get() = t("Проверка…", "Tekshirilmoqda…", "Checking…")
    val searchingShort: String get() = t("Ищем…", "Qidirilmoqda…", "Searching…")
    val continueAction: String get() = t("Продолжить", "Davom etish", "Continue")
    val start: String get() = t("Старт", "Boshlash", "Start")
    val stop: String get() = t("Стоп", "To‘xtatish", "Stop")
    val launch: String get() = t("Запустить", "Ishga tushirish", "Start")
    val again: String get() = t("Заново", "Qaytadan", "Restart")
    val today: String get() = t("Сегодня", "Bugun", "Today")
    val own: String get() = t("своя", "o‘ziniki", "custom")
    val custom: String get() = t("Своё", "Boshqa", "Custom")
    val pictureNotOpened: String get() = t("Картинка не открылась", "Rasm ochilmadi", "The picture did not open")
    val photoNotOpened: String get() = t("Фото не открылось", "Rasm ochilmadi", "The photo did not open")
    val videoNotOpened: String get() = t("Видео не открылось", "Video ochilmadi", "The video did not open")
    val fileLower: String get() = t("файл", "fayl", "file")

    // ——— Вкладки ———

    val tabShow: String get() = t("Показ", "Ko‘rsatish", "Show")
    val tabBible: String get() = t("Библия", "Bibliya", "Bible")
    val tabLibrary: String get() = t("Библиотека", "Kutubxona", "Library")
    val tabSets: String get() = t("Сетлисты", "Ro‘yxatlar", "Setlists")
    val tabDevices: String get() = t("Устройства", "Qurilmalar", "Devices")

    // ——— Виды элементов ———

    val tPres: String get() = t("Презентация", "Taqdimot", "Presentation")
    val tVideo: String get() = t("Видео", "Video", "Video")
    val tPhoto: String get() = t("Фото", "Rasm", "Photo")
    val tFile: String get() = t("Файл", "Fayl", "File")
    val tSong: String get() = t("Песня", "Qo‘shiq", "Song")
    val tText: String get() = t("Текст", "Matn", "Text")
    val tCountdown: String get() = t("Отсчёт", "Sanoq", "Countdown")
    val pPres: String get() = t("Презентации", "Taqdimotlar", "Presentations")
    val pFile: String get() = t("Файлы", "Fayllar", "Files")
    val pSong: String get() = t("Песни", "Qo‘shiqlar", "Songs")
    val pText: String get() = t("Тексты", "Matnlar", "Texts")
    val pCountdown: String get() = t("Отсчёты", "Sanoqlar", "Countdowns")
    val all: String get() = t("Все", "Hammasi", "All")
    val audio: String get() = t("Аудио", "Audio", "Audio")
    val announcements: String get() = t("Объявления", "E’lonlar", "Notices")
    val autoShort: String get() = t("Авто", "Avto", "Auto")
    val playlist: String get() = t("Плейлист", "Pleylist", "Playlist")
    val themes: String get() = t("Темы", "Mavzular", "Themes")
    val theme: String get() = t("Тема", "Mavzu", "Theme")
    val scripture: String get() = t("Писание", "Muqaddas Yozuv", "Scripture")

    // ——— Главный экран: «Сейчас» и «Предпросмотр» ———

    val now: String get() = t("Сейчас", "Hozir", "Now")
    val preview: String get() = t("Предпросмотр", "Oldindan ko‘rish", "Preview")
    val toHall: String get() = t("В зал", "Zalga", "To hall")
    val toPreview: String get() = t("В предпросмотр", "Oldindan ko‘rishga", "To preview")
    val inHall: String get() = t("В зале", "Zalda", "Live")
    val blackScreen: String get() = t("Чёрный экран", "Qora ekran", "Black screen")
    val black: String get() = t("Чёрный", "Qora", "Black")
    val logo: String get() = t("Логотип", "Logotip", "Logo")
    val cleared: String get() = t("Очищено", "Tozalandi", "Cleared")
    val clear: String get() = t("Очистить", "Tozalash", "Clear")
    val awayNow: String get() = t("Deixis ушёл с экранов", "Deixis ekranlardan chiqdi", "Deixis left the screens")
    val away: String get() = t("Уйти", "Chiqish", "Leave")
    val awayLong: String get() = t("Уйти с экранов", "Ekranlardan chiqish", "Leave the screens")
    val awayBack: String get() = t("Deixis снова на экранах", "Deixis yana ekranlarda", "Deixis is back on the screens")
    val awayToast: String get() = t("Deixis ушёл с экранов: любой показ вернёт его", "Deixis ekranlardan chiqdi: istalgan ko‘rsatish uni qaytaradi", "Deixis left the screens: anything shown brings it back")
    val awayConfirm: String get() = t("Deixis уйдёт со всех экранов: в зале появится то, что было до него. Любой показ вернёт его обратно.", "Deixis barcha ekranlardan chiqadi: zalda undan oldingi tasvir paydo bo‘ladi. Istalgan ko‘rsatish uni qaytaradi.", "Deixis will leave all screens: the hall shows what was there before it. Any show brings it back.")
    fun notDelivered(names: String): String = t("Не дошло до: $names. Повтор — после возврата связи", "Yetib bormadi: $names. Aloqa tiklangach takrorlanadi", "Not delivered to: $names. Retried when the link is back")
    val pausedSuffix: String get() = t(" · пауза", " · pauza", " · paused")
    val showingSuffix: String get() = t(", идёт показ", ", ko‘rsatilmoqda", ", showing")
    val newStyle: String get() = t("Новое оформление", "Yangi bezak", "New look")
    val newStyleSuffix: String get() = t(" · новое оформление", " · yangi bezak", " · new look")
    val noSlide: String get() = t("Слайд не выбран", "Slayd tanlanmagan", "No slide selected")
    val emptySlide: String get() = t("Пустой слайд", "Bo‘sh slayd", "Empty slide")
    val look: String get() = t("Вид", "Ko‘rinish", "Look")
    val play: String get() = t("Пуск", "Boshlash", "Play")
    val pause: String get() = t("Пауза", "Pauza", "Pause")
    val back10: String get() = t("−10 с", "−10 s", "−10 s")
    val fwd10: String get() = t("+10 с", "+10 s", "+10 s")
    val back1m: String get() = t("−1 мин", "−1 daq", "−1 min")
    val fwd1m: String get() = t("+1 мин", "+1 daq", "+1 min")
    val loop: String get() = t("Повтор", "Takror", "Loop")
    val seek: String get() = t("Перемотка", "O‘tkazish", "Seek")
    val layers: String get() = t("Слои", "Qatlamlar", "Layers")
    val stopShare: String get() = t("Остановить трансляцию", "Translyatsiyani to‘xtatish", "Stop sharing")
    val setlist: String get() = t("Сетлист", "Ro‘yxat", "Setlist")
    val recent: String get() = t("Недавнее", "So‘nggilar", "Recent")
    val recentPlural: String get() = t("Недавние", "So‘nggilar", "Recent")
    val pickSet: String get() = t("Выбрать сетлист", "Ro‘yxatni tanlash", "Pick a setlist")
    val setEmptyHint: String get() = t("Пусто. Элементы добавляются через «Найти» или плитки «Показать».", "Bo‘sh. Elementlar «Topish» yoki «Ko‘rsatish» plitkalari orqali qo‘shiladi.", "Empty. Items are added with “Find” or the “Show” tiles.")
    val recentEmpty: String get() = t("Здесь появится то, что показывали.", "Bu yerda ko‘rsatilganlar chiqadi.", "Things shown appear here.")
    val countdown: String get() = t("Обратный отсчёт", "Teskari sanoq", "Countdown")
    // ——— Уроки: викторины ———
    val tQuiz: String get() = t("Урок", "Dars", "Lesson")
    val quizSolo: String get() = t("Пройти самому", "O‘zim topshiraman", "Play solo")
    val quizLive: String get() = t("Живая игра", "Jonli o‘yin", "Live game")
    val quizLiveSub: String get() = t("Игроки отвечают с телефонов, результат — в зале", "O‘yinchilar telefondan javob beradi, natija — zalda", "Players answer from their phones, the result is in the hall")
    val quizNoScreen: String get() = t("Живой игре нужен подключённый экран", "Jonli o‘yin uchun ulangan ekran kerak", "A live game needs a connected screen")
    val quizLiveFailed: String get() = t("Экран не принял игру: старая версия или нет связи", "Ekran o‘yinni qabul qilmadi: eski versiya yoki aloqa yo‘q", "The screen did not accept the game: old version or no connection")
    val quizJoinAt: String get() = t("Игроки заходят по адресу", "O‘yinchilar manzil orqali kiradi", "Players join at")
    val quizJoinNote: String get() = t("Адрес и число игроков видны и в зале. Телефоны должны быть в той же сети Wi-Fi.", "Manzil va o‘yinchilar soni zalda ham ko‘rinadi. Telefonlar bir xil Wi-Fi tarmog‘ida bo‘lishi kerak.", "The address and player count are also shown in the hall. Phones must be on the same Wi-Fi network.")
    val offlineWait: String get() = t("Связь с экраном…", "Ekran bilan aloqa…", "Connecting to the screen…")
    val quizNoPlayers: String get() = t("Пока никого", "Hozircha hech kim yo‘q", "Nobody yet")
    val quizStart: String get() = t("Начать игру", "O‘yinni boshlash", "Start the game")
    val quizCloseIn: String get() = t("Закрыть приём ответов", "Javoblarni qabul qilishni yopish", "Close answers")
    val quizBoard: String get() = t("Таблица в зал", "Jadval zalga", "Leaderboard to the hall")
    val quizOffline: String get() = t("Нет связи с экраном. Игра идёт, связь восстанавливается", "Ekran bilan aloqa yo‘q. O‘yin davom etmoqda, aloqa tiklanmoqda", "No connection to the screen. The game goes on, reconnecting")
    val quizCmdFailed: String get() = t("Команда не выполнена: нет связи или сейчас невозможна. Можно нажать ещё раз", "Buyruq bajarilmadi: aloqa yo‘q yoki hozir mumkin emas. Yana bosish mumkin", "Command not done: no connection or not possible now. Press again")
    fun quizKick(name: String): String = t("Убрать из игры: $name", "O‘yindan chiqarish: $name", "Remove from the game: $name")
    val quizEndGame: String get() = t("Закончить игру", "O‘yinni tugatish", "End the game")
    val quizBoardHead: String get() = t("Таблица", "Jadval", "Leaderboard")
    fun quizPlayersN(n: Int): String = t("Игроков: $n", "O‘yinchilar: $n", "Players: $n")
    fun quizAnsweredOf(a: Int, n: Int): String = t("Ответили: $a из $n", "Javob berdi: $a / $n", "Answered: $a of $n")
    val quizTitle: String get() = t("Урок: викторина", "Dars: viktorina", "Lesson: quiz")
    val quizRecent: String get() = t("Файлы уроков", "Dars fayllari", "Lesson files")
    val quizNote: String get() = t("Файл викторины (.deixis-quiz.json) пишется в редакторе или нейросетью. Он проверяется при открытии, на экран попадает только прошедшее проверку.", "Viktorina fayli (.deixis-quiz.json) muharrirda yoki neyrotarmoq orqali yoziladi. Ochilganda tekshiriladi, ekranga faqat tekshiruvdan o‘tgani chiqadi.", "A quiz file (.deixis-quiz.json) is written in the editor or by an AI. It is checked on opening, and only a valid file reaches the screen.")
    val quizTrue: String get() = t("Верно", "To‘g‘ri", "True")
    val quizFalse: String get() = t("Неверно", "Noto‘g‘ri", "False")
    val quizAnswer: String get() = t("Ответить", "Javob berish", "Answer")
    val quizNext: String get() = t("Дальше", "Keyingisi", "Next")
    val quizToResult: String get() = t("Итог", "Natija", "Result")
    val quizClose: String get() = t("Закончить", "Tugatish", "Finish")
    val quizAgain: String get() = t("Ещё раз", "Yana bir bor", "Again")
    val quizRight: String get() = t("Верно", "To‘g‘ri", "Correct")
    val quizWrong: String get() = t("Неверно", "Noto‘g‘ri", "Incorrect")
    val quizTimeUp: String get() = t("Время вышло", "Vaqt tugadi", "Time is up")
    val quizPickMany: String get() = t("Выберите все верные", "To‘g‘rilarining hammasini tanlang", "Select all that apply")
    val quizPassed: String get() = t("Зачёт", "Qabul qilindi", "Passed")
    val quizNotPassed: String get() = t("Не зачтено", "Qabul qilinmadi", "Not passed")
    val quizNoSave: String get() = t("Результат нигде не сохраняется: закроется экран — исчезнет.", "Natija hech qayerda saqlanmaydi: ekran yopilsa — yo‘qoladi.", "The result is not saved anywhere: it disappears when the screen is closed.")
    val quizBad: String get() = t("Файл не прошёл проверку", "Fayl tekshiruvdan o‘tmadi", "The file did not pass the check")
    val quizNotFound: String get() = t("Файл не открывается", "Fayl ochilmaydi", "The file cannot be opened")
    fun quizQuestionN(i: Int, n: Int): String = t("Вопрос $i из $n", "$i-savol, jami $n ta", "Question $i of $n")
    fun quizScoreOf(e: Int, m: Int): String = t("$e из $m", "$e / $m", "$e of $m")
    fun quizResultHall(e: Int, m: Int, percent: Int, passed: Boolean?): String {
        val head = t("Итог: $e из $m · $percent %", "Natija: $e / $m · $percent %", "Result: $e of $m · $percent %")
        return if (passed == null) head else head + "\n" + (if (passed) quizPassed else quizNotPassed)
    }
    /** Замечание проверки файла: понятная фраза по коду и место в файле. */
    fun quizIssue(code: String, path: String): String {
        val what = when (code) {
            "bad_json" -> t("это не JSON", "bu JSON emas", "not valid JSON")
            "bad_structure" -> t("не хватает обязательного поля", "majburiy maydon yetishmaydi", "a required field is missing")
            "wrong_format" -> t("это не файл викторины", "bu viktorina fayli emas", "this is not a quiz file")
            "newer_version" -> t("файл из более новой версии Deixis", "fayl Deixis ning yangiroq versiyasidan", "the file is from a newer Deixis")
            "no_questions" -> t("нет вопросов", "savollar yo‘q", "no questions")
            "empty_text" -> t("нет текста", "matn yo‘q", "no text")
            "empty_title" -> t("нет названия", "nom yo‘q", "no title")
            "no_correct" -> t("не отмечен верный вариант", "to‘g‘ri variant belgilanmagan", "no correct option marked")
            "many_correct" -> t("для одного ответа отмечено несколько верных", "bitta javob uchun bir nechta to‘g‘ri belgilangan", "several correct options for a single-answer question")
            "no_answer" -> t("не указан верный ответ", "to‘g‘ri javob ko‘rsatilmagan", "no correct answer given")
            "bad_option_count" -> t("вариантов должно быть от 2 до 8", "variantlar 2 dan 8 gacha bo‘lishi kerak", "2 to 8 options are needed")
            "duplicate_id" -> t("повторяющийся id", "takrorlangan id", "duplicate id")
            "bad_id" -> t("недопустимый id", "yaroqsiz id", "invalid id")
            "unsupported_type", "unknown_type" -> t("такой тип вопроса не поддерживается", "bunday savol turi qo‘llab-quvvatlanmaydi", "this question type is not supported")
            "missing_asset" -> t("нет такой картинки", "bunday rasm yo‘q", "no such picture")
            "file_too_big", "asset_too_big", "assets_too_big" -> t("слишком большой размер", "hajmi juda katta", "too large")
            else -> quizBad
        }
        return if (path.isBlank()) what else "$path: $what"
    }
    val overlay: String get() = t("Поверх", "Ustidan", "Overlay")
    val overlayTitle: String get() = t("Поверх показа", "Namoyish ustidan", "Over the show")
    val screenShare: String get() = t("Экран телефона", "Telefon ekrani", "Phone screen")
    val mirrorHere: String get() = t("Показать экран телефона", "Telefon ekranini ko‘rsatish", "Show the phone screen")
    val mirrorHereSub: String get() = t("Всё, что на экране телефона, уйдёт на подключённые экраны", "Telefon ekranidagi hamma narsa ulangan ekranlarga chiqadi", "Everything on the phone screen goes to the connected screens")
    val mirrorHelpTitle: String get() = t("Экран телефона на этом компьютере", "Telefon ekrani shu kompyuterda", "Phone screen on this computer")
    val mirrorHelpSteps: String get() = t(
        "Трансляция начинается на телефоне, не здесь.\n1. Поставьте Deixis на телефон Android и подключите его к этому компьютеру: ниже «QR и код для подключения».\n2. На телефоне: «Показать» (плюс рядом с поиском) → «Экран телефона» → «Начать трансляцию».\n3. Экран телефона появится здесь, на весь монитор зала.",
        "Translyatsiya telefonda boshlanadi, bu yerda emas.\n1. Android telefoningizga Deixis ni o‘rnating va uni shu kompyuterga ulang: pastda «Ulanish uchun QR va kod».\n2. Telefonda: «Ko‘rsatish» (qidiruv yonidagi plyus) → «Telefon ekrani» → «Translyatsiyani boshlash».\n3. Telefon ekrani bu yerda, zal monitorida to‘liq ko‘rinadi.",
        "The broadcast starts on the phone, not here.\n1. Install Deixis on an Android phone and connect it to this computer: “QR and code to connect” below.\n2. On the phone: “Show” (the plus next to search) → “Phone screen” → “Start sharing”.\n3. The phone screen appears here, full screen on the hall monitor.")
    val mirrorHelpApple: String get() = t(
        "iPhone, iPad и Mac: включите «Принимать AirPlay» (значок Deixis в трее или «Устройства» → этот компьютер), затем на устройстве Apple «Повтор экрана» → Deixis. Все устройства — в одной сети Wi-Fi.",
        "iPhone, iPad va Mac: «AirPlay qabul qilish» ni yoqing (trayda Deixis belgisi yoki «Qurilmalar» → shu kompyuter), keyin Apple qurilmasida «Ekran takrori» → Deixis. Hamma qurilma bitta Wi-Fi tarmog‘ida bo‘lishi kerak.",
        "iPhone, iPad and Mac: turn on “Receive AirPlay” (the Deixis tray icon or Devices → this computer), then on the Apple device choose Screen Mirroring → Deixis. All devices on the same Wi-Fi.")
    val stopScreen: String get() = t("Остановить экран", "Ekranni to‘xtatish", "Stop the screen")
    val sendSetAhead: String get() = t("Файлы сетлиста — на экраны заранее", "Ro‘yxat fayllari — ekranlarga oldindan", "Setlist files to the screens in advance")
    val noScreens: String get() = t("Нет подключённых экранов", "Ulangan ekranlar yo‘q", "No connected screens")
    val noHeavyFiles: String get() = t("В сетлисте нет фото, видео и PDF", "Ro‘yxatda rasm, video va PDF yo‘q", "The setlist has no photos, videos or PDFs")
    val becomeScreen: String get() = t("Стать экраном", "Ekranga aylanish", "Become a screen")
    val convertOnShow: String get() = t("Переведёт компьютер при показе", "Ko‘rsatishda kompyuter o‘giradi", "A computer converts it when shown")
    val heicNote: String get() = t("HEIC → JPEG при отправке", "Yuborishda HEIC → JPEG", "HEIC → JPEG when sent")
    val fileOver1Gb: String get() = t("Файл больше 1 ГБ", "Fayl 1 GB dan katta", "File over 1 GB")
    val convertsOnShow: String get() = t("Переведётся при показе", "Ko‘rsatishda o‘giriladi", "Converted when shown")

    // ——— Библиотека ———

    val libSearch: String get() = t("Поиск по названию и тексту", "Nomi va matni bo‘yicha qidirish", "Search titles and text")
    val libEmpty: String get() = if (onComputer) t("Библиотека пуста. «+» добавляет песни, тексты, места из Библии и файлы с этого компьютера: презентации, видео, фото.", "Kutubxona bo‘sh. «+» qo‘shiqlar, matnlar, Bibliyadan joylar va shu kompyuterdagi fayllarni qo‘shadi: taqdimotlar, video, rasmlar.", "The library is empty. “+” adds songs, texts, Bible passages and files from this computer: presentations, videos, photos.") else t("Библиотека пуста. «+» добавляет песни, тексты, места из Библии и файлы телефона: презентации, видео, фото.", "Kutubxona bo‘sh. «+» qo‘shiqlar, matnlar, Bibliyadan joylar va telefon fayllarini qo‘shadi: taqdimotlar, video, rasmlar.", "The library is empty. “+” adds songs, texts, Bible passages and phone files: presentations, videos, photos.")
    val libNote: String get() = t("Удержание элемента — править, удалить, в сетлист. Значок экрана со стрелкой — отправить файл на экраны заранее: в зале ничего не меняется.", "Elementni bosib turish — tahrirlash, o‘chirish, ro‘yxatga. Strelkali ekran belgisi — faylni ekranlarga oldindan yuborish: zalda hech narsa o‘zgarmaydi.", "Hold an item to edit, delete or add it to a setlist. The screen icon with an arrow sends the file to the screens in advance: nothing changes in the hall.")
    val queued: String get() = t("в очереди", "navbatda", "queued")
    val preparingLower: String get() = t("готовится", "tayyorlanmoqda", "preparing")
    val onScreen: String get() = t("на экране", "ekranda", "on screen")
    val onAll: String get() = t("на всех", "hammasida", "on all")
    val resend: String get() = t("дослать", "qayta yuborish", "resend")
    val sendingBackground: String get() = t("Передаётся в фоне: в зале ничего не меняется", "Fonda yuborilmoqda: zalda hech narsa o‘zgarmaydi", "Sending in the background: nothing changes in the hall")
    val newSong: String get() = t("Новая песня", "Yangi qo‘shiq", "New song")
    val newText: String get() = t("Новый текст", "Yangi matn", "New text")
    val biblePlace: String get() = t("Место из Библии", "Bibliyadan joy", "Bible passage")
    val biblePlaceSub: String get() = t("Вкладка «Библия» → «В сетлист»", "«Bibliya» bo‘limi → «Ro‘yxatga»", "Bible tab → “To setlist”")
    val phoneFiles: String get() = if (onComputer) t("Файлы компьютера", "Kompyuter fayllari", "Computer files") else t("Файлы телефона", "Telefon fayllari", "Phone files")
    val phoneFilesDots: String get() = if (onComputer) t("Добавить файлы…", "Fayllar qo‘shish…", "Add files…") else t("Файлы телефона…", "Telefon fayllari…", "Phone files…")
    val phoneFilesSub: String get() = t("PDF, PPTX, видео, фото, TXT, DOCX", "PDF, PPTX, video, rasm, TXT, DOCX", "PDF, PPTX, video, photo, TXT, DOCX")
    val fullScreen: String get() = t("Во весь экран", "To‘liq ekranda", "Full screen")
    val editSlides: String get() = t("Править слайды", "Slaydlarni tahrirlash", "Edit slides")
    val edit: String get() = t("Править", "Tahrirlash", "Edit")
    val style: String get() = t("Оформление", "Bezak", "Look")
    val sendAhead: String get() = t("Отправить на экраны заранее", "Ekranlarga oldindan yuborish", "Send to the screens in advance")
    val otherPlace: String get() = t("Другое место", "Boshqa joy", "Another passage")
    val removeFromSet: String get() = t("Убрать из сетлиста", "Ro‘yxatdan olib tashlash", "Remove from setlist")
    val removedFromSet: String get() = t("Убрано из сетлиста", "Ro‘yxatdan olib tashlandi", "Removed from setlist")
    val toSet: String get() = t("В сетлист", "Ro‘yxatga", "To setlist")
    val inSet: String get() = t("В сетлисте", "Ro‘yxatda", "In setlist")
    val addedToSet: String get() = t("Добавлено в сетлист", "Ro‘yxatga qo‘shildi", "Added to setlist")
    val deleteFromLib: String get() = t("Удалить из библиотеки", "Kutubxonadan o‘chirish", "Delete from library")
    val deleteItemNote: String get() = if (onComputer) t("Элемент уберётся из библиотеки и всех сетлистов. Файл на компьютере останется.", "Element kutubxonadan va barcha ro‘yxatlardan olib tashlanadi. Kompyuterdagi fayl qoladi.", "The item is removed from the library and all setlists. The file stays on the computer.") else t("Элемент уберётся из библиотеки и всех сетлистов. Файл на телефоне останется.", "Element kutubxonadan va barcha ro‘yxatlardan olib tashlanadi. Telefondagi fayl qoladi.", "The item is removed from the library and all setlists. The file stays on the phone.")
    val findHint: String get() = t("Песня, стих, файл", "Qo‘shiq, oyat, fayl", "Song, verse, file")
    val findNote: String get() = t("Найденное открывается в предпросмотре — его можно показать, даже если в сетлисте этого нет.", "Topilgani oldindan ko‘rishda ochiladi — ro‘yxatda bo‘lmasa ham ko‘rsatish mumkin.", "Found items open in preview and can be shown even if they are not in the setlist.")
    val cantOpenPicker: String get() = t("Не удалось открыть выбор файлов", "Fayl tanlashni ochib bo‘lmadi", "Could not open the file picker")
    val needScreenFirst: String get() = t("Сначала нужен подключённый экран", "Avval ulangan ekran kerak", "A connected screen is needed first")
    val noSoundPermission: String get() = t("Трансляция пойдёт без звука: нет разрешения на звук", "Translyatsiya ovozsiz bo‘ladi: ovozga ruxsat yo‘q", "Sharing goes without sound: no sound permission")
    val fmtPres: String get() = t("PDF, PPTX и PPT — прямо на телефоне. ODP и KEY переводит компьютер с Deixis", "PDF, PPTX va PPT — to‘g‘ridan-to‘g‘ri telefonda. ODP va KEY ni Deixis o‘rnatilgan kompyuter o‘giradi", "PDF, PPTX and PPT right on the phone. ODP and KEY are converted by a computer with Deixis")
    val fmtVideo: String get() = t("Любой формат: MP4, MKV, MOV, AVI, WMV, WebM…", "Istalgan format: MP4, MKV, MOV, AVI, WMV, WebM…", "Any format: MP4, MKV, MOV, AVI, WMV, WebM…")
    val fmtFile: String get() = t("PDF, DOCX, TXT, песни ChordPro и OpenLyrics и любые файлы: формат определяется сам", "PDF, DOCX, TXT, ChordPro va OpenLyrics qo‘shiqlari va istalgan fayllar: format o‘zi aniqlanadi", "PDF, DOCX, TXT, ChordPro and OpenLyrics songs and any files: the format is detected automatically")
    val mirrorNote: String get() = t("Всё, что на экране телефона, уйдёт в зал. Подходит для презентаций с анимацией, Google Slides и любого приложения. Android спросит разрешение.", "Telefon ekranidagi hamma narsa zalga chiqadi. Animatsiyali taqdimotlar, Google Slides va istalgan ilova uchun mos. Android ruxsat so‘raydi.", "Everything on the phone screen goes to the hall. Suits presentations with animation, Google Slides and any app. Android asks for permission.")
    val withSound: String get() = t("Со звуком", "Ovoz bilan", "With sound")
    val withSoundSub: String get() = t("Музыка и видео из приложений телефона — в колонки зала. Микрофон не включается", "Telefon ilovalaridagi musiqa va video — zal karnaylariga. Mikrofon yoqilmaydi", "Music and video from phone apps go to the hall speakers. The microphone stays off")
    val noSound: String get() = t("Без звука", "Ovozsiz", "No sound")
    val noSoundSub: String get() = t("Звук приложений передаётся с Android 10", "Ilovalar ovozi Android 10 dan boshlab uzatiladi", "App sound is shared from Android 10")
    val startShare: String get() = t("Начать трансляцию", "Translyatsiyani boshlash", "Start sharing")
    val showViaPhone: String get() = t("Показать через экран телефона", "Telefon ekrani orqali ko‘rsatish", "Show via the phone screen")

    // ——— Сетлисты ———

    val newSet: String get() = t("Новый сетлист", "Yangi ro‘yxat", "New setlist")
    val upcoming: String get() = t("Ближайшие", "Yaqinlari", "Upcoming")
    val past: String get() = t("Прошедшие", "O‘tganlari", "Past")
    val dupHint: String get() = t("Прошлое служение удобно дублировать: оно становится основой следующего.", "O‘tgan ibodatni nusxalash qulay: u keyingisiga asos bo‘ladi.", "Duplicating a past service makes it the base for the next one.")
    val onMain: String get() = t("На главном", "Bosh sahifada", "On main")
    val toMain: String get() = t("На главный", "Bosh sahifaga", "To main")
    val deleteSet: String get() = t("Удалить сетлист", "Ro‘yxatni o‘chirish", "Delete setlist")
    val setDeleted: String get() = t("Сетлист удалён", "Ro‘yxat o‘chirildi", "Setlist deleted")
    val setCreated: String get() = t("Сетлист создан", "Ro‘yxat yaratildi", "Setlist created")
    val chosen: String get() = t("Выбран", "Tanlangan", "Selected")
    val pastSuffix: String get() = t(" · прошёл", " · o‘tdi", " · past")
    val setTitleHint: String get() = t("Название: пара, лекция, служение", "Nomi: dars, ma’ruza, ibodat", "Title: class, lecture, service")

    // ——— Устройства и подключение ———

    val screens: String get() = t("Экраны", "Ekranlar", "Screens")
    val viewers: String get() = t("Зрители", "Tomoshabinlar", "Viewers")
    val nearby: String get() = t("Рядом в сети", "Tarmoqda yaqin", "Nearby on the network")
    val loading: String get() = t("Загрузка…", "Yuklanmoqda…", "Loading…")
    val inputs: String get() = t("Транслировать с экрана", "Ekrandan translyatsiya", "Broadcast from a screen")
    val inputsNote: String get() = t("Показать в зале то, что есть на этом компьютере: монитор или окно программы, виртуальный экран, AirPlay с iPhone. Картинка идёт в зал, на экраны в сети и зрителям.", "Shu kompyuterdagini zalda ko‘rsatish: monitor yoki dastur oynasi, virtual ekran, iPhone’dan AirPlay. Tasvir zalga, tarmoqdagi ekranlarga va tomoshabinlarga boradi.", "Show in the hall what is on this computer: a monitor or program window, a virtual screen, AirPlay from an iPhone. The picture goes to the hall, to screens on the network and to viewers.")
    val outputs: String get() = t("Транслировать на экран", "Ekranga translyatsiya", "Broadcast to a screen")
    val outputsNote: String get() = t("Куда идёт показ: на каком мониторе этого компьютера зал и в какой раскладке. QR и код подключения в зал сами не выводятся — их показывает кнопка «QR и код для подключения».", "Ko‘rsatuv qayerga boradi: shu kompyuterning qaysi monitorida zal va qanday joylashuvda. Ulanish QR va kodi zalga o‘zi chiqmaydi — ularni «Ulanish uchun QR va kod» tugmasi chiqaradi.", "Where the show goes: which monitor of this computer shows the hall, and in which layout. The connect QR and code are not shown in the hall by themselves — the “QR and code to connect” button does that.")
    val monitors: String get() = t("Мониторы", "Monitorlar", "Monitors")
    val primaryMonitor: String get() = t("основной", "asosiy", "main")
    val layoutsNote: String get() = t("Зал — слайд целиком. Сцена — текущий и следующий слайд с часами. Титры — текст нижней третью. Хромакей — текст на зелёном для трансляции. Наложение — прозрачное окно поверх того, что уже на мониторе: полупрозрачный слой, на нём титры, текст и графика; мышь проходит к программе под ним.", "Zal — slayd to‘liq. Sahna — joriy va keyingi slayd soat bilan. Titrlar — matn pastki uchdan birida. Xromakey — translyatsiya uchun yashil fonda matn. Ustma-ust — monitordagi narsa ustidagi shaffof oyna: yarim shaffof qatlam, unda titrlar, matn va grafika; sichqoncha ostidagi dasturga o‘tadi.", "Hall — the whole slide. Stage — current and next slide with a clock. Captions — text in the lower third. Chroma key — text on green for streaming. Overlay — a transparent window over what is already on the monitor: a see-through layer with captions, text and graphics on it; the mouse goes through to the program underneath.")
    fun layoutName(l: app.deixis.core.OutputLayout): String = when (l) {
        app.deixis.core.OutputLayout.HALL -> t("Зал", "Zal", "Hall")
        app.deixis.core.OutputLayout.STAGE -> t("Сцена", "Sahna", "Stage")
        app.deixis.core.OutputLayout.LOWER_THIRD -> t("Титры", "Titrlar", "Captions")
        app.deixis.core.OutputLayout.CHROMA -> t("Хромакей", "Xromakey", "Chroma")
        app.deixis.core.OutputLayout.OVERLAY -> t("Наложение", "Ustma-ust", "Overlay")
    }
    val overlayDim: String get() = t("Плотность слоя", "Qatlam zichligi", "Layer density")
    val overlayDimSub: String get() = t("0 % — только текст и графика поверх того, что на мониторе", "0 % — monitordagi narsa ustida faqat matn va grafika", "0% — only text and graphics over what is on the monitor")
    val diagnostics: String get() = t("Диагностика", "Diagnostika", "Diagnostics")
    val diagnosticsSub: String get() = t("Проверить это устройство и экраны, отправить журнал", "Bu qurilma va ekranlarni tekshirish, jurnalni yuborish", "Check this device and the screens, send the log")
    val diagNote: String get() = t("Проверка этого устройства и подключённых экранов: сеть, место, память, проигрыватель, мониторы, ошибки в журнале.", "Bu qurilma va ulangan ekranlarni tekshirish: tarmoq, joy, xotira, pleyer, monitorlar, jurnaldagi xatolar.", "Checks this device and the connected screens: network, space, memory, player, monitors, errors in the log.")
    val connectCodes: String get() = t("QR и код для подключения", "Ulanish uchun QR va kod", "QR and code to connect")
    val connectCodesSub: String get() = t("Подключить телефон или второй пульт, когда в зале идёт показ", "Zalda namoyish ketayotganda telefon yoki ikkinchi pultni ulash", "Connect a phone or a second remote while the show is running")
    val connectCodesNote: String get() = t(
        "Камера телефона на QR-код — откроется пульт. В приложении Deixis — ввести PIN. Новое подключение подтверждается на этом пульте.",
        "Telefon kamerasini QR-kodga qarating — pult ochiladi. Deixis ilovasida — PIN kiriting. Yangi ulanish shu pultda tasdiqlanadi.",
        "Point a phone camera at the QR code to open the remote. In the Deixis app, enter the PIN. A new connection is confirmed on this remote.",
    )
    val connectCodesNone: String get() = t("Нет подключённых экранов Deixis", "Ulangan Deixis ekranlari yo‘q", "No connected Deixis screens")
    val pinLabel: String get() = t("PIN", "PIN", "PIN")
    val qrKindWeb: String get() = t("Пульт в браузере (iPhone)", "Brauzerdagi pult (iPhone)", "Browser remote (iPhone)")
    val qrKindApp: String get() = t("Приложение Deixis", "Deixis ilovasi", "Deixis app")
    val connectCodesScanApp: String get() = t("QR для приложения Deixis: «Устройства» → «Подключить» → камера", "Deixis ilovasi uchun QR: «Qurilmalar» → «Ulash» → kamera", "QR for the Deixis app: Devices → Connect → camera")
    val connectCodesScan: String get() = t("QR открывает пульт в браузере телефона", "QR telefon brauzerida pultni ochadi", "The QR opens the remote in the phone browser")
    val noNetworkDesktop: String get() = t("Компьютер не в сети: телефон сейчас подключить нельзя. Показ идёт без сети — ведите его отсюда мышью и клавишами. Подключится к Wi-Fi — телефон найдёт компьютер сам.", "Kompyuter tarmoqda emas: telefonni hozir ulab bo‘lmaydi. Ko‘rsatuv tarmoqsiz ketadi — uni shu yerdan sichqoncha va klavishlar bilan boshqaring. Wi-Fi’ga ulansa, telefon kompyuterni o‘zi topadi.", "This computer is offline: a phone cannot connect right now. The show works without a network — run it from here with the mouse and keys. Once it joins Wi-Fi, the phone finds it by itself.")
    val connectCodesNoLan: String get() = t("Нет сети: подключиться можно кабелем или по адресу", "Tarmoq yo‘q: kabel yoki manzil orqali ulanish mumkin", "No network: connect by cable or by address")
    val connectCardShow: String get() = t("QR и код на экран", "QR va kod ekranga", "QR and code on screen")
    val connectCardHide: String get() = t("Убрать QR с экрана", "QR-ni ekrandan olish", "Remove QR from screen")
    val connectCardOld: String get() = t("Экран не умеет показывать QR по кнопке — обновите Deixis на нём", "Ekran QR-ni tugma bilan ko‘rsata olmaydi — undagi Deixis-ni yangilang", "This screen cannot show the QR on request — update Deixis on it")
    val connectCardNote: String get() = t(
        "На экране QR и PIN видны всем в зале — показ под ними продолжится, когда их убрать или показать следующий слайд.",
        "Ekranda QR va PIN zaldagi hammaga ko‘rinadi — ularni olib tashlasangiz yoki keyingi slaydni ko‘rsatsangiz, namoyish davom etadi.",
        "On the screen, the QR and PIN are visible to the whole room — the show continues once they are removed or the next slide is shown.",
    )
    val diagRunning: String get() = t("Проверяется…", "Tekshirilmoqda…", "Checking…")
    val diagNoAnswer: String get() = t("Экран не ответил: старая версия или нет связи", "Ekran javob bermadi: eski versiya yoki aloqa yo‘q", "The screen did not answer: old version or no connection")
    val diagAgain: String get() = t("Проверить снова", "Qayta tekshirish", "Check again")
    val diagCopy: String get() = t("Скопировать отчёт и журнал", "Hisobot va jurnalni nusxalash", "Copy report and log")
    val diagSendFile: String get() = t("Отправить файлом", "Fayl sifatida yuborish", "Send as a file")
    val diagSubject: String get() = t("Deixis — диагностика", "Deixis — diagnostika", "Deixis — diagnostics")
    val diagPrivacy: String get() = t("Журнал остаётся на устройстве и уходит, только если отправить его самому. В нём нет PIN и ключей.", "Jurnal qurilmada qoladi va faqat o‘zingiz yuborsangiz ketadi. Unda PIN va kalitlar yo‘q.", "The log stays on the device and leaves only if you send it yourself. It contains no PINs or keys.")
    val thisDevice: String get() = t("Это устройство", "Bu qurilma", "This device")
    val failedShort: String get() = t("Не вышло", "Bo‘lmadi", "Failed")
    fun diagLogOf(name: Any?): String = t("Журнал: $name", "Jurnal: $name", "Log: $name")
    fun diagPrevLogOf(name: String): String = t("Журнал прошлого запуска: $name", "Oldingi ishga tushirish jurnali: $name", "Log of the previous run: $name")
    val chooseFiles: String get() = t("Выбрать файлы", "Fayllarni tanlash", "Choose files")
    val chooseFolder: String get() = t("Папка для копий", "Nusxalar uchun jild", "Folder for backups")
    val desktopShareHint: String get() = t(
        "На компьютере экран показывается плиткой «Экран компьютера»: монитор, окно программы или виртуальный экран.",
        "Kompyuterda ekran «Kompyuter ekrani» plitkasi orqali ko‘rsatiladi: monitor, dastur oynasi yoki virtual ekran.",
        "On the computer, the screen goes out with the “Computer screen” tile: a monitor, a program window or the virtual screen.",
    )
    val thisComputerHead: String get() = t("Этот компьютер", "Bu kompyuter", "This computer")
    val thisPhone: String get() = t("Этот телефон", "Bu telefon", "This phone")
    val connectScreen: String get() = t("Подключить экран", "Ekranni ulash", "Connect a screen")
    val preflight: String get() = t("Проверка перед началом", "Boshlashdan oldin tekshirish", "Check before starting")
    val becomeScreenSub: String get() = t("Телефон или планшет показывает сам: для проектора, доски, запасного экрана", "Telefon yoki planshet o‘zi ko‘rsatadi: proyektor, doska, zaxira ekran uchun", "The phone or tablet shows by itself: for a projector, a board, a spare screen")
    val connectedState: String get() = t("Подключено", "Ulangan", "Connected")
    val hlAbout: String get() = t("Песни, темы и показ из Holyrics на компьютере", "Kompyuterdagi Holyrics qo‘shiqlari, mavzulari va ko‘rsatish", "Songs, themes and shows from Holyrics on the computer")
    val modules: String get() = t("Переводы Библии", "Bibliya tarjimalari", "Bible translations")
    val modulesAbout: String get() = t("Синодальный, King James и модули MyBible", "Sinodal, King James va MyBible modullari", "Synodal, King James and MyBible modules")
    val cableNote: String get() = t("Кабель HDMI и беспроводной дисплей (Миракаст) появляются в «Экранах» сами, как только телефон их видит.", "HDMI kabel va simsiz displey (Miracast) telefon ularni ko‘rishi bilan «Ekranlar»da o‘zi paydo bo‘ladi.", "An HDMI cable and a wireless display (Miracast) appear under “Screens” as soon as the phone sees them.")
    val foundOnNet: String get() = t("Найдено в сети", "Tarmoqda topildi", "Found on the network")
    val noScreenYet: String get() = t("Пока ни одного экрана", "Hozircha birorta ekran yo‘q", "No screens yet")
    val searchingScreens: String get() = t("Ищем экраны Deixis…", "Deixis ekranlari qidirilmoqda…", "Looking for Deixis screens…")
    val sameWifi: String get() = t("Приёмник должен быть в этой же сети Wi-Fi", "Qabul qiluvchi shu Wi-Fi tarmog‘ida bo‘lishi kerak", "The receiver must be on the same Wi-Fi")
    val manualAddress: String get() = t("Ввести адрес вручную", "Manzilni qo‘lda kiritish", "Enter the address manually")
    val receiverAddress: String get() = t("Адрес приёмника", "Qabul qiluvchi manzili", "Receiver address")
    val miracastCell: String get() = t("Беспроводной дисплей (Миракаст)", "Simsiz displey (Miracast)", "Wireless display (Miracast)")
    val miracastSub: String get() = t("Включается в настройках Android → Трансляция", "Android sozlamalari → Translyatsiya bo‘limida yoqiladi", "Turned on in Android settings → Cast")
    val connectNote: String get() = t("Не видно экрана? В гостевом Wi-Fi устройства часто изолированы. Выход — адрес с экрана приёмника вручную или точка доступа на телефоне, к которой подключён приёмник. Кабель HDMI и Миракаст появляются здесь сами.", "Ekran ko‘rinmayaptimi? Mehmon Wi-Fi tarmog‘ida qurilmalar ko‘pincha ajratilgan. Yechim — qabul qiluvchi ekranidagi manzilni qo‘lda kiritish yoki qabul qiluvchi ulangan telefondagi kirish nuqtasi. HDMI kabel va Miracast bu yerda o‘zi paydo bo‘ladi.", "No screen in sight? Guest Wi-Fi often isolates devices. The way out is the address from the receiver screen entered manually, or a hotspot on the phone with the receiver connected to it. An HDMI cable and Miracast appear here by themselves.")
    val manualNote: String get() = t("Адрес показан внизу экрана приёмника. Можно вставить и ссылку из его QR-кода.", "Manzil qabul qiluvchi ekranining pastida ko‘rsatilgan. Uning QR-kodidagi havolani ham qo‘yish mumkin.", "The address is shown at the bottom of the receiver screen. The link from its QR code works too.")
    val pinFromScreen: String get() = t("PIN с экрана", "Ekrandagi PIN", "PIN from the screen")
    val cableHdmi: String get() = t("Кабель HDMI", "HDMI kabel", "HDMI cable")
    val miracast: String get() = t("Миракаст", "Miracast", "Miracast")
    val deixisDesktop: String get() = t("Deixis для компьютера", "Kompyuter uchun Deixis", "Deixis for computer")
    val deixisPhoneBoard: String get() = t("Deixis на телефоне или доске", "Telefon yoki doskadagi Deixis", "Deixis on a phone or board")
    val wirelessDisplay: String get() = t("Беспроводной дисплей", "Simsiz displey", "Wireless display")
    val stOnline: String get() = t("на связи", "aloqada", "online")
    val stSync: String get() = t("доставляются файлы", "fayllar yetkazilmoqda", "delivering files")
    val stConnecting: String get() = t("подключение…", "ulanmoqda…", "connecting…")
    val stOffline: String get() = t("нет связи", "aloqa yo‘q", "offline")
    val stPin: String get() = t("нужен PIN", "PIN kerak", "PIN needed")
    val noneConnected: String get() = t("Ни один экран не подключён", "Birorta ham ekran ulanmagan", "No screen is connected")
    val allReady: String get() = t("Все экраны готовы", "Barcha ekranlar tayyor", "All screens are ready")
    val needsAttention: String get() = t("Требует внимания: ", "E’tibor talab qiladi: ", "Needs attention:")
    val viewersInBrowser: String get() = t("Зрители смотрят показ в браузере", "Tomoshabinlar ko‘rsatishni brauzerda ko‘radi", "Viewers watch the show in a browser")
    val viewersInBrowserSub: String get() = t("С экраном Deixis по Wi-Fi здесь появится QR-код", "Wi-Fi orqali Deixis ekrani ulanganda bu yerda QR-kod chiqadi", "With a Deixis screen over Wi-Fi a QR code appears here")
    val watchingNow: String get() = t("Смотрят сейчас", "Hozir tomosha qilmoqda", "Watching now")
    val viewersHint: String get() = t("Камерой телефона по QR-коду. Приложение не нужно, телефон зрителя — в этой же сети Wi-Fi.", "Telefon kamerasi bilan QR-kod orqali. Ilova kerak emas, tomoshabin telefoni shu Wi-Fi tarmog‘ida bo‘ladi.", "With a phone camera via the QR code. No app is needed; the viewer’s phone is on the same Wi-Fi.")
    val netAddress: String get() = t("Адрес в сети", "Tarmoqdagi manzil", "Network address")
    val byName: String get() = t("По имени: iPhone, компьютер", "Nomi bo‘yicha: iPhone, kompyuter", "By name: iPhone, computer")

    // ——— Настройки ———

    val profile: String get() = t("Профиль", "Profil", "Profile")
    val profiles: String get() = t("Профили", "Profillar", "Profiles")
    val uiLight: String get() = t("Светлая", "Yorug‘", "Light")
    val uiDark: String get() = t("Тёмная", "Qorong‘i", "Dark")
    val paper: String get() = t("Бумага", "Qog‘oz", "Paper")
    val alwaysPre: String get() = t("Всегда через предпросмотр", "Doim oldindan ko‘rish orqali", "Always via preview")
    val alwaysPreSub: String get() = t("Любой слайд сначала идёт в предпросмотр", "Har qanday slayd avval oldindan ko‘rishga tushadi", "Every slide goes to preview first")
    val darkDuringShow: String get() = t("Тёмная тема во время показа", "Ko‘rsatish paytida qorong‘i mavzu", "Dark theme during the show")
    val darkDuringShowSub: String get() = t("Включается сама, пока идёт показ", "Ko‘rsatish davomida o‘zi yoqiladi", "Turns on by itself while showing")
    val clicker: String get() = t("Bluetooth-кликер и педаль", "Bluetooth-kliker va pedal", "Bluetooth clicker and pedal")
    val volumeKeys: String get() = t("Кнопки громкости листают слайды", "Ovoz tugmalari slaydlarni varaqlaydi", "Volume keys step through slides")
    val caps: String get() = t("Текст заглавными буквами", "Matn bosh harflarda", "Text in capitals")
    val capsSub: String get() = t("Песни, тексты и Писание в зале", "Zalda qo‘shiqlar, matnlar va Muqaddas Yozuv", "Songs, texts and Scripture in the hall")
    val defaultStyle: String get() = t("Оформление по умолчанию", "Standart bezak", "Default look")
    val defaultStyleSub: String get() = t("Фон, шрифт, размер", "Fon, shrift, o‘lcham", "Background, font, size")
    val logoScreen: String get() = t("Заставка «Логотип»", "«Logotip» ekrani", "“Logo” screen")
    val ownPicture: String get() = t("Своя картинка", "O‘z rasmi", "Own picture")
    val ownPictureSub: String get() = t("Вместо знака", "Belgi o‘rniga", "Instead of the mark")
    val logoNoteImage: String get() = t("Так выглядит экран в зале по кнопке «Логотип»: картинка целиком на чёрном.", "«Logotip» tugmasi bosilganda zal ekrani shunday ko‘rinadi: rasm qora fonda to‘liq.", "This is the hall screen after “Logo”: the whole picture on black.")
    val logoNote: String get() = t("Так выглядит экран в зале по кнопке «Логотип».", "«Logotip» tugmasi bosilganda zal ekrani shunday ko‘rinadi.", "This is the hall screen after “Logo”.")
    val sections: String get() = t("Разделы", "Bo‘limlar", "Sections")
    val accessTitle: String get() = t("Доступ к этому экрану", "Bu ekranga kirish", "Access to this screen")
    val accessOnce: String get() = t("PIN один раз", "PIN bir marta", "PIN once")
    val accessOnceSub: String get() = t("Устройство вводит PIN и дальше подключается само", "Qurilma PIN kiritadi, keyin o‘zi ulanadi", "A device enters the PIN once, then connects on its own")
    val accessAlways: String get() = t("PIN каждый раз", "Har safar PIN", "PIN every time")
    val accessAlwaysSub: String get() = t("Устройство не запоминается: PIN нужен при каждом подключении", "Qurilma eslab qolinmaydi: har ulanishda PIN kerak", "Devices are not remembered: the PIN is needed on every connection")
    val accessOpen: String get() = t("Открытый экран", "Ochiq ekran", "Open screen")
    val accessOpenSub: String get() = t("Подключиться и показывать может любой в сети; данных экрана он не видит", "Tarmoqdagi istalgan kishi ulanib ko‘rsata oladi; ekran ma’lumotlarini ko‘rmaydi", "Anyone on the network can connect and show; they do not see the screen’s data")
    val accessPinHint: String get() = t("Свой PIN, 4–8 цифр (пусто — новый каждый раз)", "O‘z PIN, 4–8 raqam (bo‘sh — har safar yangi)", "Own PIN, 4–8 digits (empty — new each time)")
    val accessPinSave: String get() = t("Сохранить PIN", "PINni saqlash", "Save PIN")
    val accessPinSaved: String get() = t("PIN сохранён", "PIN saqlandi", "PIN saved")
    val accessPinBad: String get() = t("PIN: от 4 до 8 цифр", "PIN: 4 dan 8 gacha raqam", "PIN: 4 to 8 digits")
    val accessPinNote: String get() = t("PIN виден только здесь, в зале не показывается.", "PIN faqat shu yerda ko‘rinadi, zalda ko‘rsatilmaydi.", "The PIN is visible only here, never in the hall.")
    val ecoTitle: String get() = t("Мои устройства", "Mening qurilmalarim", "My devices")
    val ecoHint: String get() = t("Общий ключ (одинаковый на своих устройствах)", "Umumiy kalit (o‘z qurilmalarda bir xil)", "Shared key (the same on your devices)")
    val ecoCreate: String get() = t("Создать ключ", "Kalit yaratish", "Create a key")
    val ecoBad: String get() = t("Ключ: от 8 знаков", "Kalit: kamida 8 belgi", "The key needs 8 or more characters")
    val ecoNote: String get() = t("Устройства с одним ключом подключаются друг к другу без PIN. Ключ по сети не передаётся; скопируйте его на другие свои устройства и никому не показывайте.", "Bir kalitli qurilmalar bir-biriga PINsiz ulanadi. Kalit tarmoq orqali yuborilmaydi; uni boshqa qurilmalaringizga ko‘chiring va hech kimga ko‘rsatmang.", "Devices with the same key connect to each other without a PIN. The key is never sent over the network; copy it to your other devices and show it to no one.")
    fun syncOffer(screen: String) = t("Синхронизировать текущий сетлист с «$screen»? Файлы уйдут на экран заранее.", "Joriy ro‘yxatni «$screen» bilan sinxronlashmi? Fayllar ekranga oldindan yuboriladi.", "Sync the current setlist with “$screen”? The files go to the screen in advance.")
    val syncYes: String get() = t("Синхронизировать", "Sinxronlash", "Sync")
    val syncNo: String get() = t("Не сейчас", "Hozir emas", "Not now")
    val storageTitle: String get() = t("Память экрана", "Ekran xotirasi", "Screen storage")
    val storageNone: String get() = t("Экран не ответил (старая версия или нет связи)", "Ekran javob bermadi (eski versiya yoki aloqa yo‘q)", "The screen did not answer (old version or no link)")
    fun storageUsed(used: String, limit: String) = t("Занято $used из $limit", "$used / $limit band", "Used $used of $limit")
    fun storageFree(free: String) = t("Свободно на устройстве: $free", "Qurilmada bo‘sh: $free", "Free on the device: $free")
    val storageLimit: String get() = t("Лимит для файлов Deixis", "Deixis fayllari uchun chegara", "Limit for Deixis files")
    val storageClear: String get() = t("Очистить (кроме показываемого)", "Tozalash (ko‘rsatilayotgandan tashqari)", "Clear (except what is showing)")
    fun storageFiles(n: Int) = t("Файлы: $n", "Fayllar: $n", "Files: $n")
    fun storageFile(id: String) = t("Файл $id", "Fayl $id", "File $id")
    val storageOnScreen: String get() = t("на экране", "ekranda", "on screen")
    val storageRemove: String get() = t("Убрать", "O‘chirish", "Remove")
    val bookGoto: String get() = t("Куда перейти?", "Qayerga o‘tish?", "Where to?")
    val bookLessonKicker: String get() = t("УРОК", "DARS", "LESSON")
    val bookWhatOpen: String get() = t("Что открыть", "Nimani ochish", "What to open")
    val bookOtherChapter: String get() = t("Другая глава", "Boshqa bob", "Another chapter")
    val bookSubTheory: String get() = t("прочитать правило", "qoidani o‘qish", "read the rule")
    val bookSubTrainer: String get() = t("задания с проверкой", "tekshiruvli topshiriqlar", "checked tasks")
    val bookSubExercises: String get() = t("выполнить в тетради", "daftarda bajarish", "do in a notebook")
    val bookSubTests: String get() = t("проверить себя", "o‘zini tekshirish", "test yourself")
    val bookToc: String get() = t("Оглавление", "Mundarija", "Contents")
    val bookToolShow: String get() = t("Показ", "Ko‘rsatish", "Show")
    val bookToolMark: String get() = t("Маркер", "Marker", "Marker")
    val bookToolPoint: String get() = t("Указка", "Ko‘rsatkich", "Pointer")
    val bookMarkColor: String get() = t("Цвет маркера", "Marker rangi", "Marker colour")
    val bookMarksClear: String get() = t("Снять всё", "Hammasini olib tashlash", "Clear all")
    val bookPointHint: String get() = t("Ведите пальцем по экрану зала сверху: на проекторе двигается точка.", "Yuqoridagi zal ekrani ustida barmoq yuring: proyektorda nuqta harakatlanadi.", "Drag a finger over the hall screen above: a dot moves on the projector.")
    fun bookExerciseN(n: Int) = t("Упражнение $n", "Mashq $n", "Exercise $n")
    val bookImage: String get() = t("Рисунок", "Rasm", "Picture")
    val bookTapHint: String get() = t("Коснитесь отрывка — он появится на экране зала.", "Parchaga tegining — u zal ekranida paydo bo‘ladi.", "Tap a passage and it appears on the hall screen.")
    val bookMore: String get() = t("Ещё", "Yana", "More")
    val bookTrainerHere: String get() = t("запуск в «Ещё»", "«Yana» ichida ishga tushadi", "start it from “More”")
    val roleTitle: String get() = t("Роль", "Rol", "Role")
    val roleTeacher: String get() = t("Учитель", "O‘qituvchi", "Teacher")
    val roleTeacherSub: String get() = t("Администратор: уроки, экраны, настройки, данные", "Administrator: darslar, ekranlar, sozlamalar, ma’lumotlar", "Administrator: lessons, screens, settings, data")
    val roleStudent: String get() = t("Ученик", "O‘quvchi", "Student")
    val roleStudentSub: String get() = t("Пользователь: доклады, чтение, участие в играх", "Foydalanuvchi: ma’ruzalar, o‘qish, o‘yinlarda qatnashish", "User: reports, reading, taking part in games")
    val regTitle: String get() = t("Знакомство", "Tanishuv", "Welcome")
    val regNote: String get() = t("Имя и имя устройства нужны, чтобы устройства одного человека находили друг друга и синхронизировались. Всё хранится только на устройствах.", "Ism va qurilma nomi bir odamning qurilmalari bir-birini topishi va sinxronlanishi uchun kerak. Hammasi faqat qurilmalarda saqlanadi.", "A name and a device name let one person’s devices find and sync with each other. Everything stays on the devices.")
    val regName: String get() = t("Имя", "Ism", "Name")
    val regNick: String get() = t("Никнейм", "Taxallus", "Nickname")
    val regDevice: String get() = t("Имя этого устройства", "Bu qurilma nomi", "This device’s name")
    val regModes: String get() = t("Разделы", "Bo‘limlar", "Sections")
    val regLater: String get() = t("Позже", "Keyinroq", "Later")
    val regDone: String get() = t("Готово", "Tayyor", "Done")
    val church: String get() = t("Церковный раздел", "Cherkov bo‘limi", "Church section")
    val churchSub: String get() = t("Библия и Holyrics на главном", "Bosh sahifada Bibliya va Holyrics", "Bible and Holyrics on the main screen")
    val demo: String get() = t("Демо-материалы", "Namuna materiallari", "Demo content")
    val removeDemo: String get() = t("Убрать демо", "Namunani olib tashlash", "Remove demo")
    val removeDemoSub: String get() = t("Песни, тексты, лекция, фото, видео, темы и сетлист «Демо»", "Qo‘shiqlar, matnlar, ma’ruza, rasm, video, mavzular va «Demo» ro‘yxati", "Songs, texts, a lecture, photos, videos, themes and the “Demo” setlist")
    val removeDemoNote: String get() = t("Уйдут демо-песни, тексты, места из Библии, лекция, фото, видео, демо-темы и сетлист «Демо». Своё остаётся. Вернуть их можно здесь же.", "Namuna qo‘shiqlar, matnlar, Bibliyadan joylar, ma’ruza, rasm, video, namuna mavzular va «Demo» ro‘yxati olib tashlanadi. Boshqa materiallar qoladi. Ularni shu yerda qaytarish mumkin.", "Demo songs, texts, Bible passages, the lecture, photos, videos, demo themes and the “Demo” setlist go away. Own content stays. They can be brought back here.")
    val demoRemoved: String get() = t("Демо-материалы убраны", "Namuna materiallari olib tashlandi", "Demo content removed")
    val updateDemo: String get() = t("Обновить демо", "Namunani yangilash", "Update demo")
    val restoreDemo: String get() = t("Вернуть демо", "Namunani qaytarish", "Bring back demo")
    val restoreDemoSub: String get() = t("Сетлист «Демо»: песни в своих темах, Писание, лекция, фото и видеофон", "«Demo» ro‘yxati: o‘z mavzularidagi qo‘shiqlar, Muqaddas Yozuv, ma’ruza, rasm va video fon", "The “Demo” setlist: songs in their own themes, Scripture, a lecture, photos and a video background")
    val demoOnMain: String get() = t("Демо-материалы на главном", "Namuna materiallari bosh sahifada", "Demo content is on the main screen")
    val ethics: String get() = t("без рекламы, аналитики и трекеров", "reklama, analitika va trekerlarsiz", "no ads, analytics or trackers")
    val language: String get() = t("Язык", "Til", "Language")
    val langSystem: String get() = t("Как в системе", "Tizimdagidek", "System default")

    // ——— Оформление и темы ———

    val themesHint: String get() = t("Удержание темы — изменить её или сделать свою на её основе.", "Mavzuni bosib turish — uni o‘zgartirish yoki uning asosida o‘zinikini yaratish.", "Hold a theme to edit it or base a new one on it.")
    val quickEdit: String get() = t("Быстрая правка", "Tez tahrir", "Quick edit")
    val background: String get() = t("Фон", "Fon", "Background")
    val textColor: String get() = t("Цвет текста", "Matn rangi", "Text colour")
    val textSize: String get() = t("Размер текста", "Matn o‘lchami", "Text size")
    val shadow: String get() = t("Тень", "Soya", "Shadow")
    val outline: String get() = t("Обводка", "Chegara", "Outline")
    val box: String get() = t("Плашка под текстом", "Matn ostidagi plashka", "Box behind text")
    val boxSub: String get() = t("Тёмная полоса: текст читается на любом фото", "To‘q chiziq: matn har qanday rasmda o‘qiladi", "A dark band keeps text readable on any photo")
    val capsTheme: String get() = t("Заглавные буквы", "Bosh harflar", "Capital letters")
    val alignment: String get() = t("Выравнивание", "Tekislash", "Alignment")
    val position: String get() = t("Положение", "Joylashuv", "Position")
    val left: String get() = t("Слева", "Chapda", "Left")
    val center: String get() = t("По центру", "Markazda", "Centre")
    val right: String get() = t("Справа", "O‘ngda", "Right")
    val top: String get() = t("Сверху", "Tepada", "Top")
    val bottom: String get() = t("Снизу", "Pastda", "Bottom")
    val allSettings: String get() = t("Все настройки", "Barcha sozlamalar", "All settings")
    val allSettingsSub: String get() = t("Фото и видеофон, плашка, выравнивание, положение", "Rasm va video fon, plashka, tekislash, joylashuv", "Photo and video background, box, alignment, position")
    val allStyleSettings: String get() = t("Все настройки оформления", "Barcha bezak sozlamalari", "All look settings")
    val applyTo: String get() = t("Применить к", "Qo‘llash", "Apply to")
    val wholeSong: String get() = t("Вся песня", "Butun qo‘shiq", "Whole song")
    val wholeDoc: String get() = t("Весь документ", "Butun hujjat", "Whole document")
    val thisSlide: String get() = t("Этот слайд", "Shu slayd", "This slide")
    val byDefault: String get() = t("По умолчанию", "Standart", "Default")
    val scopeSlide: String get() = t("Только этот слайд; остальные слайды — как были.", "Faqat shu slayd; qolgan slaydlar avvalgidek.", "This slide only; the others stay as they were.")
    val scopeItem: String get() = t("Все слайды этого элемента; прежнее оформление отдельных слайдов снимается.", "Shu elementning barcha slaydlari; alohida slaydlarning avvalgi bezagi olib tashlanadi.", "Every slide of this item; earlier looks of single slides are removed.")
    val scopeSet: String get() = t("Всё в этом сетлисте, у чего нет своего оформления.", "Bu ro‘yxatdagi o‘z bezagi bo‘lmagan hamma narsa.", "Everything in this setlist without its own look.")
    val scopeAll: String get() = t("Везде, где нет своего оформления у элемента или сетлиста.", "Element yoki ro‘yxatning o‘z bezagi bo‘lmagan hamma joyda.", "Everywhere an item or setlist has no look of its own.")
    val styleNoteSuffix: String get() = t(" Правка видна в «Предпросмотре»; в зал — по «Применить в зал».", " Tahrir «Oldindan ko‘rish»da ko‘rinadi; zalga — «Zalda qo‘llash» bilan.", " Changes show in Preview; “Apply to hall” puts them live.")
    val applyHall: String get() = t("Применить в зал", "Zalda qo‘llash", "Apply to hall")
    val styleLive: String get() = t("Оформление в зале", "Bezak zalda", "Look is live")
    val sample: String get() = t("Господь — Пастырь мой;\nя ни в чём не буду нуждаться", "Egam — Cho‘ponim,\nHech narsaga muhtoj bo‘lmayman", "The Lord is my shepherd;\nI shall not want")
    val sampleShort: String get() = t("Аа Бб", "Aa Bb", "Aa Bb")
    val sampleAa: String get() = t("Аа", "Aa", "Aa")
    val newTheme: String get() = t("Новая тема", "Yangi mavzu", "New theme")
    val newThemeShort: String get() = t("Новая", "Yangi", "New")
    val myTheme: String get() = t("Моя тема", "Mening mavzuim", "My theme")
    val themeName: String get() = t("Название темы", "Mavzu nomi", "Theme name")
    val themeDeleted: String get() = t("Тема удалена", "Mavzu o‘chirildi", "Theme deleted")
    val moreColors: String get() = t("Ещё цвета", "Boshqa ranglar", "More colours")
    val photoBg: String get() = t("Фото на фон", "Fon uchun rasm", "Photo background")
    val videoBg: String get() = t("Видеофон", "Video fon", "Video background")
    val videoBgSub: String get() = t("Играет по кругу без звука, текст меняется поверх", "Ovozsiz takrorlanadi, matn ustida almashadi", "Loops without sound; text changes on top")
    val liveBg: String get() = t("Живой фон", "Jonli fon", "Live background")
    val liveBgSub: String get() = t("Рисуется на экране, без видеофайла. Нажатие — следующий вариант", "Ekranda chiziladi, video faylsiz. Bosish — keyingi variant", "Drawn on the screen, no video file. Tap for the next one")
    val liveEnergy: String get() = t("Яркость фона", "Fon yorqinligi", "Background energy")
    val liveEnergySub: String get() = t("В песне её задаёт часть: припев ярче куплета", "Qo'shiqda uni qism belgilaydi: naqarot baytdan yorqinroq", "In a song the section sets it: chorus is brighter than verse")
    val liveQuiet: String get() = t("Тише", "Sekinroq", "Quieter")
    val liveQuietSub: String get() = t("Меньше движения и бликов под текстом", "Matn ostida harakat va yaltirash kamroq", "Less motion and glare under the text")
    val liveLayers: String get() = t("Слои фона", "Fon qatlamlari", "Background layers")
    val liveLayersSub: String get() = t("Включить, переставить, копировать, убрать", "Yoqish, o'rnini almashtirish, nusxalash, olib tashlash", "Turn on, reorder, copy, remove")
    val layerUp: String get() = t("Выше", "Yuqoriga", "Up")
    val layerDown: String get() = t("Ниже", "Pastga", "Down")
    val layerCopy: String get() = t("Копия", "Nusxa", "Copy")
    fun paramName(key: String, ru: String): String = when (key) {
        "x" -> t("Положение x", "X holati", "Position x")
        "y" -> t("Положение y", "Y holati", "Position y")
        "size" -> t("Размер", "Hajm", "Size")
        "speed" -> t("Скорость", "Tezlik", "Speed")
        "angle" -> t("Угол, °", "Burchak, °", "Angle, °")
        "count" -> t("Число", "Soni", "Count")
        "glow" -> t("Свечение, px", "Yorug'lik, px", "Glow, px")
        "soft" -> t("Яркость пятен", "Dog'lar yorqinligi", "Blob brightness")
        "alpha" -> t("Яркость", "Yorqinlik", "Brightness")
        "amp" -> t("Размах", "Amplituda", "Amplitude")
        "amt" -> t("Сила", "Kuch", "Strength")
        "strength" -> t("Сила", "Kuch", "Strength")
        "bri" -> t("Яркость, %", "Yorqinlik, %", "Brightness, %")
        "sat" -> t("Насыщенность, %", "To'yinganlik, %", "Saturation, %")
        "hue" -> t("Оттенок, °", "Tus, °", "Hue, °")
        "copies" -> t("Число копий", "Nusxalar soni", "Copies")
        "cx" -> t("Центр x", "Markaz x", "Center x")
        "cy" -> t("Центр y", "Markaz y", "Center y")
        "ox" -> t("Центр x", "Markaz x", "Center x")
        "oy" -> t("Центр y", "Markaz y", "Center y")
        "decay" -> t("Затухание", "So'nish", "Decay")
        "dir" -> t("Направление, °", "Yo'nalish, °", "Direction, °")
        "freq" -> t("Частота", "Chastota", "Frequency")
        "len" -> t("Длина", "Uzunlik", "Length")
        "lines" -> t("Число нитей", "Iplar soni", "Threads")
        "rings" -> t("Кольца", "Halqalar", "Rings")
        "r" -> t("Радиус, px", "Radius, px", "Radius, px")
        "rot" -> t("Поворот, °", "Burilish, °", "Rotation, °")
        "spin" -> t("Вращение, °/с", "Aylanish, °/s", "Spin, °/s")
        "spread" -> t("Разброс", "Tarqoqlik", "Spread")
        "stroke" -> t("Обводка, px", "Kontur, px", "Stroke, px")
        "thick" -> t("Толщина, px", "Qalinlik, px", "Thickness, px")
        "width" -> t("Толщина", "Qalinlik", "Width")
        "twinkle" -> t("Мерцание", "Miltillash", "Twinkle")
        "zoom" -> t("Масштаб за кадр", "Kadr masshtabi", "Zoom per frame")
        "irid" -> t("Перелив", "Tovlanish", "Iridescence")
        "jitter" -> t("Дрожь положения", "Holat titrashi", "Position jitter")
        "n" -> t("Сегменты", "Segmentlar", "Segments")
        "pn" -> t("Углов / лучей", "Burchak / nur", "Points / rays")
        "inner" -> t("Внутренний радиус", "Ichki radius", "Inner radius")
        "reach" -> t("Затухание наружу", "Tashqariga so'nish", "Outward fade")
        "move" -> t("Движение", "Harakat", "Motion")
        "fill" -> t("Заливка", "To‘ldirish", "Fill")
        "layout" -> t("Раскладка", "Joylashuv usuli", "Arrangement")
        "dash" -> t("Штрих", "Shtrix", "Dash")
        "cstep" -> t("Цвет на копию", "Nusxa uchun rang", "Color per copy")
        "stepScale" -> t("Размер на копию", "Nusxa uchun hajm", "Size per copy")
        "stepRot" -> t("Поворот на копию, °", "Nusxa uchun burilish, °", "Rotation per copy, °")
        "fade" -> t("Затухание по копиям", "Nusxalar bo‘yicha so‘nish", "Fade across copies")
        "font" -> t("Шрифт", "Shrift", "Font")
        "source" -> t("Источник текста", "Matn manbai", "Text source")
        "text" -> t("Текст", "Matn", "Text")
        "shadow" -> t("Тень", "Soya", "Shadow")
        "cspread" -> t("Разброс цвета", "Rang tarqoqligi", "Color spread")
        "c" -> t("Цвет", "Rang", "Color")
        "c1" -> t("Цвет 1", "Rang 1", "Color 1")
        "c2" -> t("Цвет 2", "Rang 2", "Color 2")
        "opacity" -> t("Видимость слоя", "Qatlam ko‘rinishi", "Layer visibility")
        "avoid" -> t("Уступать тексту", "Matnga yo‘l berish", "Yield to text")
        "kind" -> if (ru == "Форма") t("Форма", "Shakl", "Shape") else t("Вид", "Turi", "Kind")
        else -> ru
    }
    val fxLabel: String get() = t("Эффект слоя", "Qatlam effekti", "Layer effect")
    val bindOff: String get() = t("Отвязать", "Ajratish", "Unbind")
    fun fxName(type: String): String = when (type) {
        "blur" -> t("Размытие", "Xiralashtirish", "Blur")
        "bloom" -> t("Свечение", "Yorug'lik", "Bloom")
        "color" -> t("Цвет", "Rang", "Color")
        "warp" -> t("Волна", "To'lqin", "Warp")
        "kaleido" -> t("Калейдоскоп", "Kaleydoskop", "Kaleidoscope")
        "trails" -> t("Шлейф", "Iz", "Trails")
        else -> type
    }
    val studioEnergy: String get() = t("Яркость", "Yorqinlik", "Energy")
    val studioMotionHint: String get() = t("Значок справа от ползунка оживляет параметр", "Sirpanchiq o‘ngidagi belgi parametrni jonlantiradi", "The icon beside a slider animates that parameter")
    val showImport: String get() = t("Песни из файла", "Fayldan qo‘shiqlar", "Songs from a file")
    val showImportSub: String get() = t("Файл deixis-show: части песни станут слайдами с подписями", "deixis-show fayli: qo‘shiq qismlari sarlavhali slaydlarga aylanadi", "A deixis-show file: song sections become labeled slides")
    val showImportEmpty: String get() = t("В файле нет песен", "Faylda qo‘shiq yo‘q", "No songs in the file")
    fun showImported(n: Int): String = t("Песен добавлено: $n", "Qo‘shilgan qo‘shiqlar: $n", "Songs added: $n")
    val motionFormula: String get() = t("Своя формула", "O‘z formulasi", "Own formula")
    val motionFormulaHint: String get() = t("Например: 0.5 + 0.5 * sin(t * pi) * energy", "Masalan: 0.5 + 0.5 * sin(t * pi) * energy", "For example: 0.5 + 0.5 * sin(t * pi) * energy")
    val motionFormulaApply: String get() = t("Применить формулу", "Formulani qo‘llash", "Apply formula")
    val motionFormulaNote: String get() = t("Переменные: t (время), energy, beat, pi, base (значение ползунка). Для опытных; готовые виды выше проще", "O‘zgaruvchilar: t (vaqt), energy, beat, pi, base (sirpanchiq qiymati). Tajribali foydalanuvchilar uchun; yuqoridagi tayyor turlar osonroq", "Variables: t (time), energy, beat, pi, base (the slider value). For advanced use; the ready motions above are simpler")
    val motionFormulaBad: String get() = t("Формула не принята: проверьте имена и скобки", "Formula qabul qilinmadi: nomlar va qavslarni tekshiring", "The formula was not accepted: check names and brackets")
    val assistantBarSub: String get() = t("Фон, песня или сетлист: просто попросите", "Fon, qo‘shiq yoki ro‘yxat: shunchaki so‘rang", "Background, song or setlist: just ask")
    val assistantBackground: String get() = t("Фон презентаций", "Taqdimot foni", "Presentation background")
    val assistantBackgroundSub: String get() = t("Живой фон темы по умолчанию", "Standart mavzuning jonli foni", "The default theme’s live background")
    val assistantSetlist: String get() = t("Сетлист", "Ro‘yxat", "Setlist")
    val assistantNoSetlist: String get() = t("Сетлиста на главном нет", "Asosiy ro‘yxat yo‘q", "No setlist on the main screen")
    val assistantSong: String get() = t("Песня в зале", "Zaldagi qo‘shiq", "Song in the hall")
    val assistantNoSong: String get() = t("Сейчас в зале нет песни или текста", "Hozir zalda qo‘shiq yoki matn yo‘q", "No song or text in the hall right now")
    val setShow: String get() = t("Показ", "Ko‘rsatuv", "Show")
    val setShowPage: String get() = t("Показ и экраны", "Ko‘rsatuv va ekranlar", "Show and screens")
    val setShowPageSub: String get() = t("Окна, кликер, заглавные, «Логотип»", "Oynalar, klikker, bosh harflar, «Logotip»", "Windows, clicker, caps, Logo")
    val setLookPage: String get() = t("Оформление", "Bezak", "Appearance")
    val setLookPageSub: String get() = t("Цвет пульта, язык, темы и живые фоны", "Pult rangi, til, mavzular va jonli fonlar", "Remote color, language, themes and live backgrounds")
    val setAssistantSub: String get() = t("Подключение, ключ, режимы", "Ulanish, kalit, rejimlar", "Connection, key, modes")
    val setApp: String get() = t("Приложение", "Ilova", "App")
    val setDataPage: String get() = t("Данные", "Ma’lumotlar", "Data")
    val setDataPageSub: String get() = t("Песни из файла, демо-набор, копии", "Fayldan qo‘shiqlar, demo, nusxalar", "Songs from a file, demo set, backups")
    val setHelpPage: String get() = t("Помощь", "Yordam", "Help")
    val setHelpPageSub: String get() = t("Обновления, диагностика, отзыв", "Yangilanishlar, diagnostika, fikr", "Updates, diagnostics, feedback")
    val setVolunteer: String get() = t("Режим волонтёра", "Ko‘ngilli rejimi", "Volunteer mode")
    val setVolunteerSub: String get() = t("Прячет данные и помощника", "Ma’lumot va yordamchini yashiradi", "Hides data and the assistant")
    val setVolunteerOff: String get() = t("Выключить режим волонтёра", "Ko‘ngilli rejimini o‘chirish", "Turn volunteer mode off")
    val setVolunteerOffSub: String get() = t("Сейчас часть настроек скрыта", "Hozir ba’zi sozlamalar yashirin", "Some settings are hidden now")
    val setVolunteerOffNote: String get() = t("Вернутся данные, помощник и подключение", "Ma’lumotlar, yordamchi va ulanish qaytadi", "Data, the assistant and connections come back")
    val updLater: String get() = t("Потом", "Keyinroq", "Later")
    val tune: String get() = t("Тема на ходу", "Mavzu ish paytida", "Theme on the fly")
    val tuneNote: String get() = t("Изменения идут в зал сразу. «Вернуть» отменяет всё, «Оставить» сохраняет", "O‘zgarishlar zalga darhol boradi. «Qaytarish» hammasini bekor qiladi, «Qoldirish» saqlaydi", "Changes reach the hall at once. Revert undoes all, Keep saves them")
    val tuneBar: String get() = t("Тема правится прямо в зале", "Mavzu bevosita zalda tahrirlanmoqda", "The theme is being tuned live in the hall")
    val tuneRevert: String get() = t("Вернуть", "Qaytarish", "Revert")
    val tuneOpen: String get() = t("Открыть", "Ochish", "Open")
    val tuneKeep: String get() = t("Оставить", "Qoldirish", "Keep")
    val tuneBgOff: String get() = t("Убрать живой фон", "Jonli fonni olib tashlash", "Remove the live background")
    val tuneBgOn: String get() = t("Добавить живой фон", "Jonli fon qo‘shish", "Add a live background")
    val tuneBgOnSub: String get() = t("Начать с «Тихий вечер», дальше — в студии", "«Sokin oqshom»dan boshlash, keyin studiyada", "Start with Quiet evening, then refine in the studio")
    val micReact: String get() = t("Реакция на звук", "Tovushga javob", "Sound reaction")
    val micOff: String get() = t("выкл.", "o‘chiq", "off")
    val themesShelf: String get() = t("Темы для презентаций · щелчок — применить, правый — править", "Taqdimot mavzulari · bosish — qo‘llash, o‘ng tugma — tahrirlash", "Presentation themes · click to apply, right-click to edit")
    val deskKeysHint: String get() = t("Клавиши: → дальше, ← назад, Enter в зал, B чёрный, L логотип, T тема на ходу, Ctrl J помощник. Переназначаются в «Настройки → Управление»", "Tugmalar: → keyingisi, ← orqaga, Enter zalga, B qora, L logotip, T mavzu, Ctrl J yordamchi. «Sozlamalar → Boshqaruv»da o‘zgartiriladi", "Keys: → next, ← back, Enter to hall, B black, L logo, T theme on the fly, Ctrl J assistant. Remap in Settings → Controls")
    val airPlayTitle: String get() = t("Приём AirPlay", "AirPlay qabul qilish", "AirPlay receiving")
    fun airPlaySub(name: String): String = t("iPhone, iPad, Mac: «Повтор экрана» → «$name»", "iPhone, iPad, Mac: «Ekranni takrorlash» → «$name»", "iPhone, iPad, Mac: Screen Mirroring → “$name”")
    val airPlayLocalNote: String get() = t("Выключен по умолчанию: экран зала не принимает картинку от любого устройства в сети. Нужна одна Wi-Fi сеть; при первом запуске Windows спросит доступ в сеть — разрешить для частной сети.", "Sukut bo‘yicha o‘chiq: zal ekrani tarmoqdagi istalgan qurilmadan tasvir qabul qilmaydi. Bitta Wi-Fi tarmog‘i kerak; birinchi ishga tushirishda Windows tarmoqqa ruxsat so‘raydi — xususiy tarmoq uchun ruxsat bering.", "Off by default: the hall screen does not accept pictures from just any device on the network. Needs one Wi-Fi network; on first start Windows asks for network access — allow it for private networks.")
    val fwTitle: String get() = t("Доступ в сеть (брандмауэр Windows)", "Tarmoqqa ruxsat (Windows xavfsizlik devori)", "Network access (Windows Firewall)")
    val fwOk: String get() = t("Разрешён для всех сетей", "Barcha tarmoqlar uchun ruxsat berilgan", "Allowed on all networks")
    val fwNo: String get() = t("Не разрешён: телефон и iPhone могут не подключиться", "Ruxsat yo‘q: telefon va iPhone ulanmasligi mumkin", "Not allowed: phones and iPhones may fail to connect")
    val fwAllow: String get() = t("Разрешить", "Ruxsat berish", "Allow")
    val fwDone: String get() = t("Доступ открыт", "Ruxsat ochildi", "Access allowed")
    val fwFail: String get() = t("Доступ не открыт: нужно подтвердить права администратора", "Ruxsat ochilmadi: administrator huquqini tasdiqlash kerak", "Access not allowed: administrator approval is needed")
    val weakTitle: String get() = t("Слабый экран", "Zaif ekran", "Weak screen")
    val weakScreen: String get() = t("Фоны готовым видео", "Fonlar tayyor video bilan", "Backgrounds as video")
    val weakScreenSub: String get() = t("Для проектора или бокса, где живой фон тормозит", "Jonli fon sekinlashadigan proyektor yoki quti uchun", "For a projector or box where the live background lags")
    val weakNote: String get() = t("Компьютер сам считает короткое зацикленное видео каждого фона и отправляет на экран; экран просто его играет. Правите фон — видео считается заново. Первый показ нового фона идёт без него, пока видео не готово.", "Kompyuter har bir fon uchun qisqa takrorlanadigan video hisoblaydi va ekranga yuboradi; ekran uni oddiy o‘ynaydi. Fonni tahrirlasangiz, video qayta hisoblanadi. Yangi fonning birinchi ko‘rsatilishi video tayyor bo‘lguncha usiz o‘tadi.", "The computer renders a short looping video of each background and sends it to the screen, which just plays it. Edit a background and the video is rendered again. The first show of a new background goes without it until the video is ready.")
    val screenLogsTitle: String get() = t("Журналы экранов", "Ekran jurnallari", "Screen logs")
    val screenLogPrev: String get() = t("прошлый запуск", "oldingi ishga tushirish", "previous run")
    val screenLogsNote: String get() = t("Пульт забирает журнал каждого подключённого экрана сам, раз в минуту: нагрузка, ошибки, лаги. Касание — отправить или скопировать.", "Pult ulangan har bir ekranning jurnalini o‘zi, har daqiqada oladi: yuklama, xatolar, sekinlashuv. Bosing — yuborish yoki nusxalash.", "The remote collects each connected screen's log by itself, once a minute: load, errors, lag. Tap to send or copy.")
    val kbShort: String get() = t("КБ", "KB", "KB")
    fun transferBar(title: Any?, p: Any?, speed: String?, eta: String?): String =
        listOfNotNull("«$title»", "$p %", speed, eta).joinToString(" · ")
    fun perSec(size: String): String = t("$size/с", "$size/s", "$size/s")
    fun etaLeft(x: String): String = t("ещё $x", "yana $x", "$x left")
    val secShort: String get() = t("с", "s", "s")
    val deviceNameIcon: String get() = t("Название и значок", "Nom va belgi", "Name and icon")
    val deviceNameNote: String get() = t("Своё название и значок видны в списке устройств этого пульта; на самом устройстве имя не меняется.", "O‘z nom va belgi shu pultdagi qurilmalar ro‘yxatida ko‘rinadi; qurilmaning o‘zida nom o‘zgarmaydi.", "Your own name and icon show in this remote's device list; the device itself keeps its name.")
    val iconAuto: String get() = t("Авто", "Avto", "Auto")
    val iconProjector: String get() = t("Проектор", "Proyektor", "Projector")
    val iconTv: String get() = t("Телевизор", "Televizor", "TV")
    val iconComputer: String get() = t("Компьютер", "Kompyuter", "Computer")
    val iconPhone: String get() = t("Телефон", "Telefon", "Phone")
    // ——— Уроки: вкладка и редактор ———
    private fun plural(n: Int, one: String, few: String, many: String): String = when { n % 100 in 11..14 -> many; n % 10 == 1 -> one; n % 10 in 2..4 -> few; else -> many }
    val tabLessons: String get() = t("Уроки", "Darslar", "Lessons")
    val lessonNew: String get() = t("Новый урок", "Yangi dars", "New lesson")
    val lessonFromFile: String get() = t("Из файла…", "Fayldan…", "From file…")
    val lessonExample: String get() = t("Пример урока", "Dars namunasi", "Sample lesson")
    val lessonsEmpty: String get() = t("Здесь свои уроки: викторины и задания для зала. Создайте урок, откройте файл от нейросети или начните с примера.", "Bu yerda o‘z darslaringiz: zal uchun viktorinalar va topshiriqlar. Dars yarating, neyrotarmoq faylini oching yoki namunadan boshlang.", "Your lessons live here: quizzes and tasks for the room. Create one, open a file from an AI, or start from the sample.")
    fun lessonQuestionsN(n: Int): String = t("$n ${plural(n, "вопрос", "вопроса", "вопросов")}", "$n savol", "$n ${if (n == 1) "question" else "questions"}")
    val lessonPlayLive: String get() = t("Играть с телефонами", "Telefonlar bilan o‘ynash", "Play with phones")
    val lessonPlayLiveSub: String get() = t("Живая игра: игроки отвечают с телефонов, очки за скорость", "Jonli o‘yin: o‘yinchilar telefondan javob beradi", "Live game: players answer on phones, points for speed")
    val lessonPlaySolo: String get() = t("Пройти самому", "O‘zim o‘taman", "Take it myself")
    val lessonEdit: String get() = t("Править", "Tahrirlash", "Edit")
    val lessonShare: String get() = t("Поделиться файлом", "Faylni ulashish", "Share the file")
    val lessonDuplicate: String get() = t("Дублировать", "Nusxa olish", "Duplicate")
    val lessonCopySuffix: String get() = t(" (копия)", " (nusxa)", " (copy)")
    val lessonDelete: String get() = t("Удалить урок", "Darsni o‘chirish", "Delete lesson")
    fun lessonDeleteAsk(title: String): String = t("Удалить «$title»? Файл урока исчезнет с этого устройства.", "«$title» o‘chirilsinmi? Dars fayli shu qurilmadan yo‘qoladi.", "Delete “$title”? The lesson file will be removed from this device.")
    val lessonUntitled: String get() = t("Новый урок", "Yangi dars", "New lesson")
    val lessonBad: String get() = t("Файл не открылся", "Fayl ochilmadi", "The file did not open")
    val edTitle: String get() = t("Название урока", "Dars nomi", "Lesson title")
    val edSettings: String get() = t("Настройки урока", "Dars sozlamalari", "Lesson settings")
    val edShuffleQ: String get() = t("Перемешивать вопросы", "Savollarni aralashtirish", "Shuffle questions")
    val edShuffleO: String get() = t("Перемешивать варианты", "Variantlarni aralashtirish", "Shuffle options")
    val edExplain: String get() = t("Показывать пояснение", "Izohni ko‘rsatish", "Show explanations")
    val edTime: String get() = t("Время на вопрос", "Savolga vaqt", "Time per question")
    val edNoTime: String get() = t("Без ограничения", "Cheklovsiz", "No limit")
    val edPass: String get() = t("Зачёт", "Zachyot", "Pass mark")
    val edPassNone: String get() = t("Нет", "Yo‘q", "None")
    val edQuestions: String get() = t("Вопросы", "Savollar", "Questions")
    val edAddQuestion: String get() = t("Добавить вопрос", "Savol qo‘shish", "Add a question")
    val edQuestionN: String get() = t("Вопрос", "Savol", "Question")
    val edNoText: String get() = t("Без текста", "Matnsiz", "No text")
    val edQText: String get() = t("Текст вопроса", "Savol matni", "Question text")
    val edType: String get() = t("Тип вопроса", "Savol turi", "Question type")
    fun edTypeName(type: String): String = when (type) {
        "single" -> t("Один ответ", "Bitta javob", "Single choice")
        "multiple" -> t("Несколько ответов", "Bir nechta javob", "Multiple choice")
        "truefalse" -> t("Верно / неверно", "To‘g‘ri / noto‘g‘ri", "True / false")
        "order" -> t("Порядок", "Tartib", "Ordering")
        "match" -> t("Сопоставление", "Moslashtirish", "Matching")
        "fill" -> t("Пропуски", "Bo‘shliqlar", "Fill in the blanks")
        "input" -> t("Ввод ответа", "Javob kiritish", "Typed answer")
        "poll" -> t("Опрос", "So‘rovnoma", "Poll")
        "wordcloud" -> t("Облако слов", "So‘zlar buluti", "Word cloud")
        else -> type
    }
    val edOptions: String get() = t("Варианты (галочка — верный)", "Variantlar (belgi — to‘g‘ri)", "Options (tick = correct)")
    val edOptionHint: String get() = t("Вариант", "Variant", "Option")
    val edAddOption: String get() = t("Добавить вариант", "Variant qo‘shish", "Add an option")
    val edPoints: String get() = t("Очки", "Ball", "Points")
    val edQTime: String get() = t("Время на этот вопрос", "Shu savolga vaqt", "Time for this question")
    val edByDefault: String get() = t("Как в уроке", "Darsdagidek", "As in the lesson")
    val edExplanation: String get() = t("Пояснение после ответа", "Javobdan keyingi izoh", "Explanation after the answer")
    val edImage: String get() = t("Картинка", "Rasm", "Picture")
    val edImagePick: String get() = t("Добавить картинку", "Rasm qo‘shish", "Add a picture")
    val edImageRemove: String get() = t("Убрать картинку", "Rasmni olib tashlash", "Remove the picture")
    val edImageBig: String get() = t("Картинка больше 2 МБ — выберите меньше", "Rasm 2 MB dan katta — kichikrog‘ini tanlang", "The picture is over 2 MB — pick a smaller one")
    val edMoveUp: String get() = t("Выше", "Yuqoriga", "Move up")
    val edMoveDown: String get() = t("Ниже", "Pastga", "Move down")
    val edDeleteQ: String get() = t("Удалить вопрос", "Savolni o‘chirish", "Delete the question")
    fun edIssuesN(n: Int): String = t("Замечаний: $n — урок пока не сыграть", "Izohlar: $n — dars hozircha o‘ynalmaydi", "Issues: $n — the lesson cannot be played yet")
    val edAllGood: String get() = t("Урок готов к игре", "Dars o‘yinga tayyor", "The lesson is ready to play")
    val edAutosave: String get() = t("Изменения сохраняются сами.", "O‘zgarishlar o‘zi saqlanadi.", "Changes are saved automatically.")
    val edCorrect: String get() = t("Верный ответ", "To‘g‘ri javob", "Correct answer")
    val edPartial: String get() = t("Очки по доле верных", "To‘g‘rilar ulushiga qarab ball", "Partial credit")
    val sampleLessonTitle: String get() = t("Пример: три вопроса", "Namuna: uchta savol", "Sample: three questions")
    val sampleQ1: String get() = t("Какая из этих рек самая длинная?", "Bu daryolardan qaysi biri eng uzun?", "Which of these rivers is the longest?")
    val sampleQ1Exp: String get() = t("Волга — 3530 км, длиннейшая река Европы.", "Volga — 3530 km, Yevropaning eng uzun daryosi.", "The Volga is 3,530 km, the longest river in Europe.")
    val sampleQ1A: String get() = t("Волга", "Volga", "Volga")
    val sampleQ1B: String get() = t("Дон", "Don", "Don")
    val sampleQ1C: String get() = t("Днепр", "Dnepr", "Dnieper")
    val sampleQ1D: String get() = t("Урал", "Ural", "Ural")
    val sampleQ2: String get() = t("Какие из этих чисел простые?", "Bu sonlardan qaysilari tub?", "Which of these numbers are prime?")
    val sampleQ3: String get() = t("Земля вращается вокруг Солнца", "Yer Quyosh atrofida aylanadi", "The Earth orbits the Sun")
    val quizQrOn: String get() = t("QR для входа — на экран", "Kirish QR-i — ekranga", "Join QR — on screen")
    val quizQrOff: String get() = t("Убрать QR с экрана", "QR-ni ekrandan olish", "Remove the QR from the screen")
    val quizSoloLimit: String get() = t("В уроке есть вопросы для живой игры (порядок, пары, ввод) — самому с пульта их не пройти", "Darsda jonli o‘yin uchun savollar bor — pultdan o‘zingiz o‘ta olmaysiz", "The lesson has live-game questions (order, pairs, typing) — they cannot be taken from the remote")
    val edOptionsPlain: String get() = t("Варианты", "Variantlar", "Options")
    val edOrderHead: String get() = t("Верный порядок — сверху вниз (игрокам покажутся вперемешку)", "To‘g‘ri tartib — yuqoridan pastga (o‘yinchilarga aralash ko‘rinadi)", "Correct order, top to bottom (players see them shuffled)")
    val edPairsHead: String get() = t("Пары (правые части игрокам покажутся вперемешку)", "Juftliklar (o‘ng tomonlar aralash ko‘rinadi)", "Pairs (the right-hand parts are shown shuffled)")
    val edLeft: String get() = t("Левое", "Chap", "Left")
    val edRight: String get() = t("Правое", "O‘ng", "Right")
    val edAddPair: String get() = t("Добавить пару", "Juftlik qo‘shish", "Add a pair")
    val edFillNote: String get() = t("Слово, которое нужно вписать, пишут в двойных фигурных скобках: Волга впадает в {{Каспийское}} море. Через «|» — допустимые написания: {{Волга|волга}}.", "Kiritiladigan so‘z qo‘sh jingalak qavsda yoziladi: Volga {{Kaspiy}} dengiziga quyiladi. «|» orqali — mumkin yozilishlar: {{Volga|volga}}.", "Put the word to fill in double curly braces: The {{Volga}} flows into the Caspian. Use “|” for accepted spellings: {{Volga|volga}}.")
    fun edBlanksN(n: Int): String = t("Пропусков: $n", "Bo‘shliqlar: $n", "Blanks: $n")
    val edAcceptedHead: String get() = t("Принимаемые ответы", "Qabul qilinadigan javoblar", "Accepted answers")
    val edAcceptedHint: String get() = t("Ответ", "Javob", "Answer")
    val edAddAccepted: String get() = t("Ещё написание", "Yana yozilishi", "Another spelling")
    val edAcceptedNote: String get() = t("Регистр, пробелы по краям и «ё» не важны.", "Katta-kichik harf va chetdagi bo‘shliqlar ahamiyatsiz.", "Case and surrounding spaces do not matter.")
    val edMaxWords: String get() = t("Сколько слов от одного игрока", "Bir o‘yinchidan nechta so‘z", "Words per player")
    // ——— Книги ———
    val textbookSplashTitle: String get() = t("Интерактивный русский", "Interaktiv rus tili", "Interactive Russian")
    val textbookSplashSub: String get() = t("Учебник и справочник русского языка", "Rus tili darsligi va ma’lumotnomasi", "A Russian language textbook and reference")
    val textbookMarkNone: String get() = t("Сначала отправьте отрывок на экран («На экран»)", "Avval parchani ekranga yuboring (“Ekranga”)", "Send the passage to the screen first (“To screen”)")
    val textbookMore: String get() = t("Ещё: масштаб, тема, чтение", "Yana: masshtab, mavzu, o‘qish", "More: size, theme, reading")
    val textbookRead: String get() = t("Читать", "O‘qish", "Read")
    val textbookReadExit: String get() = t("Выйти из чтения", "O‘qishdan chiqish", "Exit reading")
    val textbookSmaller: String get() = t("Мельче текст", "Matn kichikroq", "Smaller text")
    val textbookLarger: String get() = t("Крупнее текст", "Matn kattaroq", "Larger text")
    val textbookZoomReset: String get() = t("Масштаб 100 %", "Masshtab 100 %", "Reset to 100 %")
    val textbookPrevPage: String get() = t("Предыдущая страница отрывка", "Parchaning oldingi sahifasi", "Previous page of the passage")
    val textbookNextPage: String get() = t("Следующая страница отрывка", "Parchaning keyingi sahifasi", "Next page of the passage")
    val textbookThemePaper: String get() = t("Бумага", "Qog‘oz", "Paper")
    val textbookThemeWhite: String get() = t("Белый", "Oq", "White")
    val textbookThemeDark: String get() = t("Тёмный", "Qorong‘i", "Dark")
    val textbookNoTest: String get() = t("У этого урока нет теста", "Bu darsda test yo‘q", "This lesson has no test")
    val textbookTestTitle: String get() = t("Тест в зал", "Testni zalga", "Test to the hall")
    val textbookQuestions: String get() = t("Вопросов", "Savollar", "Questions")
    fun textbookAll(n: Int): String = t("Все $n", "Hammasi $n", "All $n")
    val textbookTimer: String get() = t("Таймер на вопрос", "Savolga taymer", "Timer per question")
    val textbookNoTimer: String get() = t("Без", "Yo‘q", "Off")
    fun secondsShort(n: Int): String = t("$n с", "$n s", "$n s")
    val textbookClass: String get() = t("Класс: ученики со своих телефонов", "Sinf: o‘quvchilar o‘z telefonlaridan", "Class: students on their phones")
    val textbookClassNote: String get() = t("Результаты придут на этот телефон; их можно вывести на экран.", "Natijalar shu telefonga keladi; ularni ekranga chiqarish mumkin.", "Results arrive on this phone; they can be shown on the screen.")
    val textbookQr: String get() = t("QR на экран зала", "QR zal ekraniga", "QR on the hall screen")
    val textbookHallOk: String get() = t("Зал: показ идёт отсюда", "Zal: ko‘rsatish shu yerdan", "Hall: shown from here")
    val hotspotSystem: String get() = t("Системная", "Tizim", "System")
    val hotspotAuto: String get() = t("Авто", "Avto", "Auto")
    val hotspotCustom: String get() = t("Своя", "Maxsus", "Custom")
    val hotspotSystemOpen: String get() = t("Открыть настройки точки доступа", "Hotspot sozlamalarini ochish", "Open hotspot settings")
    val hotspotPassMin: String get() = t("Пароль сети (от 8 знаков)", "Tarmoq paroli (kamida 8 belgi)", "Network password (8+ characters)")
    val hotspotOn: String get() = t("Включить", "Yoqish", "Turn on")
    val hotspotOff: String get() = t("Выключить", "O‘chirish", "Turn off")
    val hotspotStarting: String get() = t("Включается…", "Yoqilmoqda…", "Starting…")
    val hotspotLocalNote: String get() = t("Сеть без интернета: ученикам хватает класса и теста. Выключайте, когда закончили.", "Internetsiz tarmoq: o‘quvchilarga sinf va test yetadi. Tugagach o‘chiring.", "A network without internet: enough for the class and the test. Turn it off when done.")
    fun hotspotFailed(reason: String): String = when (reason) {
        "permission" -> t("Нет разрешения «Устройства поблизости» (геолокация на Android до 13). Разрешите в настройках приложения.", "«Yaqin atrofdagi qurilmalar» ruxsati yo‘q. Ilova sozlamalarida ruxsat bering.", "No Nearby devices permission (location before Android 13). Allow it in the app settings.")
        "input" -> t("Нужны название и пароль от 8 знаков.", "Nom va kamida 8 belgili parol kerak.", "A name and a password of 8+ characters are needed.")
        "unsupported" -> t("Этот телефон не умеет такую сеть. Попробуйте другой способ.", "Bu telefon bunday tarmoqni qo‘llamaydi. Boshqa usulni sinab ko‘ring.", "This phone can’t do this network. Try another mode.")
        else -> t("Не включилась (код $reason). Выключите системную точку доступа и Wi-Fi Direct и повторите.", "Yoqilmadi (kod $reason). Tizim hotspot va Wi-Fi Direct ni o‘chirib, qayta urinib ko‘ring.", "Failed to start (code $reason). Turn off the system hotspot and Wi-Fi Direct and retry.")
    }
    val lessonsAdd: String get() = t("Добавить", "Qo‘shish", "Add")
    val bookSampleShort: String get() = t("Пример книги", "Kitob namunasi", "Sample book")
    val booksTitle: String get() = t("Книги", "Kitoblar", "Books")
    val myLessons: String get() = t("Мои уроки", "Mening darslarim", "My lessons")
    fun bookCounts(ch: Int, l: Int): String = t("глав: $ch, уроков: $l", "boblar: $ch, darslar: $l", "chapters: $ch, lessons: $l")
    fun exercisesShort(n: Int): String = t("упражнений: $n", "mashqlar: $n", "exercises: $n")
    val bookSearchHint: String get() = t("Найти урок или главу", "Dars yoki bobni topish", "Find a lesson or chapter")
    fun lessonsN(n: Int): String = t("уроков: $n", "darslar: $n", "lessons: $n")
    fun exercisesN(n: Int): String = t("Упражнений в главе: $n — они открываются в уроке, вкладка «Упражнения».", "Bobdagi mashqlar: $n — darsda «Mashqlar» bo‘limida ochiladi.", "Exercises in the chapter: $n — open them in a lesson, the Exercises tab.")
    val bookSample: String get() = t("Пример: урок «Н и НН»", "Namuna: «N va NN» darsi", "Sample: the “N and NN” lesson")
    val bookSampleSub: String get() = t("Теория, таблицы, упражнения и живой урок для класса", "Nazariya, jadvallar, mashqlar va sinf uchun jonli dars", "Theory, tables, exercises and a live lesson for the class")
    val bookFromFile: String get() = t("Книга из файла…", "Fayldan kitob…", "Book from a file…")
    val bookAdded: String get() = t("Книга добавлена", "Kitob qo‘shildi", "Book added")
    val bookDelete: String get() = t("Убрать книгу с этого устройства", "Kitobni shu qurilmadan olib tashlash", "Remove the book from this device")
    val bookPrev: String get() = t("Назад", "Orqaga", "Back")
    val bookNext: String get() = t("Дальше", "Keyingi", "Next")
    val bookShowAnswers: String get() = t("Показать ответы", "Javoblarni ko‘rsatish", "Show answers")
    val bookHideAnswers: String get() = t("Скрыть ответы", "Javoblarni yashirish", "Hide answers")
    val bookPages: String get() = t("Страницы", "Sahifalar", "Pages")
    val bookWhat: String get() = t("Что показывать", "Nima ko‘rsatiladi", "What to show")
    val bookTheory: String get() = t("Теория", "Nazariya", "Theory")
    val bookExercises: String get() = t("Упражнения", "Mashqlar", "Exercises")
    val bookDark: String get() = t("Тёмные страницы", "Qorong‘i sahifalar", "Dark pages")
    val bookTrainer: String get() = t("Интерактивный урок", "Interaktiv dars", "Live lesson")
    val bookTrainerNote: String get() = t("Класс входит по QR на телефонах, вопросы и варианты появляются у каждого на экране телефона, ответы идут на пульт ведущего и в зал.", "Sinf QR orqali telefonlardan kiradi, savollar va variantlar har birining telefonida chiqadi, javoblar boshlovchi pultiga va zalga boradi.", "The class joins by QR on their phones; questions and options appear on each phone, answers go to the host remote and the screen.")
    fun quizQuestionsN(n: Int): String = t("вопросов: $n · игра для класса", "savollar: $n · sinf uchun o‘yin", "questions: $n · game for the class")
    val bookTabTheory: String get() = t("Теория", "Nazariya", "Theory")
    val bookTabTrainer: String get() = t("Тренажёр", "Trenajyor", "Trainer")
    val bookTabExercises: String get() = t("Упражнения", "Mashqlar", "Exercises")
    val bookTabTests: String get() = t("Тесты", "Testlar", "Tests")
    val bookTabsLabel: String get() = t("Вкладки урока", "Dars bo‘limlari", "Lesson tabs")
    val bookEnd: String get() = t("Закончить урок", "Darsni tugatish", "End the lesson")
    val bookResume: String get() = t("Продолжить урок", "Darsni davom ettirish", "Continue the lesson")
    val bookNoLink: String get() = t("Нет связи с экраном: страницы в зал не доходят, после возврата связи придёт текущая", "Ekran bilan aloqa yo‘q: sahifalar zalga yetmayapti, aloqa tiklangach joriy sahifa yuboriladi", "No connection to the screen: pages are not reaching the hall, the current one is sent when the link returns")
    val syncVideo: String get() = t("Синхронизировать видео", "Videoni sinxronlash", "Sync video")
    val forgetAddress: String get() = t("Забыть", "Unutish", "Forget")
    fun forgetAddressLabel(name: Any?): String = t("Забыть адрес «$name»", "«$name» manzilini unutish", "Forget the address of “$name”")
    val education: String get() = t("Режим обучения", "O‘qitish rejimi", "Education mode")
    val educationSub: String get() = t("Вкладка «Уроки»: книги и викторины", "«Darslar» bo‘limi: kitoblar va viktorinalar", "The Lessons tab: books and quizzes")
    val setTabScreens: String get() = t("Экраны и доступ", "Ekranlar va kirish", "Screens & access")
    val setTabUpdate: String get() = t("Обновление", "Yangilanish", "Update")
    val setTabLook: String get() = t("Вид", "Ko‘rinish", "Look")
    val setTabData: String get() = t("Данные и память", "Ma’lumot va xotira", "Data & storage")
    val setTabAbout: String get() = t("Помощь", "Yordam", "Help")
    val ctlPage: String get() = t("Управление", "Boshqaruv", "Controls")
    val ctlPageSub: String get() = t("Клавиши показа и кнопки мыши", "Ko‘rsatuv tugmalari va sichqoncha", "Show keys and mouse buttons")
    val ctlKeys: String get() = t("Клавиши", "Tugmalar", "Keys")
    val ctlNoKey: String get() = t("не назначено", "tayinlanmagan", "not assigned")
    val ctlResetKeys: String get() = t("Сбросить клавиши", "Tugmalarni tiklash", "Reset keys")
    val ctlMouse: String get() = t("Мышь", "Sichqoncha", "Mouse")
    val ctlMouseNote: String get() = t("Щелчок — слайд в предпросмотр, правая кнопка — меню слайда, колесо — прокрутка", "Bosish — oldindan ko‘rish, o‘ng tugma — slayd menyusi, g‘ildirak — aylantirish", "Click — slide to preview, right button — slide menu, wheel — scroll")
    val ctlDouble: String get() = t("Двойной щелчок", "Ikki marta bosish", "Double click")
    val ctlMiddle: String get() = t("Средняя кнопка", "O‘rta tugma", "Middle button")
    val ctlNext: String get() = t("Дальше", "Keyingisi", "Next")
    val ctlNothing: String get() = t("Ничего", "Hech narsa", "Nothing")
    val ctlPress: String get() = t("Нажмите сочетание клавиш…", "Tugmalar birikmasini bosing…", "Press a key combination…")
    val ctlReplace: String get() = t("Заменить", "Almashtirish", "Replace")
    val ctlAdd: String get() = t("Добавить", "Qo‘shish", "Add")
    val ctlDefault: String get() = t("Как по умолчанию", "Odatdagidek", "Default")
    val kaNext: String get() = t("Дальше", "Keyingisi", "Next")
    val kaPrev: String get() = t("Назад", "Orqaga", "Back")
    val kaLive: String get() = t("Предпросмотр в зал", "Oldindan ko‘rishni zalga", "Preview to hall")
    val kaBlack: String get() = t("Чёрный экран", "Qora ekran", "Black screen")
    val kaLogo: String get() = t("Логотип", "Logotip", "Logo")
    val kaClear: String get() = t("Очистить экран", "Ekranni tozalash", "Clear the screen")
    val kaTune: String get() = t("Тема на ходу", "Ish paytida mavzu", "Theme on the fly")
    val kaAssistant: String get() = t("Помощник", "Yordamchi", "Assistant")
    val kaNextItem: String get() = t("Следующий элемент", "Keyingi element", "Next item")
    val kaPrevItem: String get() = t("Предыдущий элемент", "Oldingi element", "Previous item")
    fun ctlNow(keys: String): String = t("Сейчас: $keys", "Hozir: $keys", "Now: $keys")
    fun keyActionName(a: KeyAction): String = when (a) {
        KeyAction.NEXT -> kaNext; KeyAction.PREV -> kaPrev; KeyAction.LIVE -> kaLive; KeyAction.BLACK -> kaBlack; KeyAction.LOGO -> kaLogo
        KeyAction.CLEAR -> kaClear; KeyAction.TUNE -> kaTune; KeyAction.ASSISTANT -> kaAssistant; KeyAction.NEXT_ITEM -> kaNextItem; KeyAction.PREV_ITEM -> kaPrevItem
    }
    val areaShort: String get() = t("Область", "Hudud", "Area")
    val areaTitle: String get() = t("Область показа", "Ko‘rsatuv hududi", "Display area")
    val areaNote: String get() = t("Потяните углы, чтобы картинка легла в дверной проём, окно или участок стены. На экране зала видна сетка настройки", "Rasm eshik, deraza yoki devor qismiga tushishi uchun burchaklarni torting. Zal ekranida sozlash to‘ri ko‘rinadi", "Drag the corners so the picture fits a doorway, window or wall area. The hall screen shows an alignment grid")
    val areaGrid: String get() = t("Сетка на экране", "Ekranda to‘r", "Grid on screen")
    val areaReset: String get() = t("Весь экран", "Butun ekran", "Full screen")
    val back: String get() = t("Назад", "Orqaga", "Back")
    val studioSample: String get() = t("Слава в вышних Богу", "Xudoga ulug‘lik", "Glory to God in the highest")
    val studio: String get() = t("Студия фона", "Fon studiyasi", "Background studio")
    val studioSub: String get() = t("Стили, слои, образы, эффекты и движение — вручную, с живым превью", "Uslublar, qatlamlar, timsollar, effektlar va harakat — qo‘lda, jonli ko‘rinish bilan", "Styles, layers, emblems, effects and motion — by hand, with a live preview")
    val studioStyles: String get() = t("Стили", "Uslublar", "Styles")
    val studioLayers: String get() = t("Слои", "Qatlamlar", "Layers")
    val studioBlank: String get() = t("Пустая", "Bo‘sh", "Blank")
    val studioSaveStyle: String get() = t("Сохранить как мой стиль", "O‘z uslubim sifatida saqlash", "Save as my style")
    val studioStyleName: String get() = t("Название стиля", "Uslub nomi", "Style name")
    val studioStylesNote: String get() = t("Выбор стиля заменяет сцену целиком; «Отменить» возвращает прежнюю. Свои стили лежат на этом устройстве", "Uslubni tanlash sahnani butunlay almashtiradi; «Bekor qilish» eskisini qaytaradi. O‘z uslublaringiz shu qurilmada turadi", "Choosing a style replaces the whole scene; Undo brings the old one back. My styles stay on this device")
    val studioAddLayer: String get() = t("Добавить слой", "Qatlam qo‘shish", "Add a layer")
    val studioLayersNote: String get() = t("Верхний слой в списке ближе к тексту, нижний — подложка. Нажмите слой, чтобы править", "Ro‘yxatdagi yuqori qatlam matnga yaqin, pastkisi — taglik. Tahrirlash uchun qatlamni bosing", "The top layer in the list is nearest the text, the bottom one is the backdrop. Tap a layer to edit")
    val studioNeedShape: String get() = t("Сначала нужен слой «Образ»", "Avval «Timsol» qatlami kerak", "A Shape layer is needed first")
    val studioLayerName: String get() = t("Название слоя", "Qatlam nomi", "Layer name")
    val studioForText: String get() = t("Для текста", "Matn uchun", "For the text")
    val studioEffects: String get() = t("Эффекты слоя", "Qatlam effektlari", "Layer effects")
    val studioAddEffect: String get() = t("Добавить эффект", "Effekt qo‘shish", "Add an effect")
    val studioEffectLimit: String get() = t("У слоя не больше четырёх эффектов, пиксельных на всю сцену — не больше трёх", "Qatlamda to‘rttadan ko‘p effekt bo‘lmaydi, butun sahnada piksel effektlari — uchtadan ko‘p emas", "A layer holds at most four effects, and the whole scene at most three pixel effects")
    val motionAdd: String get() = t("Оживить", "Jonlantirish", "Animate")
    val motionStrength: String get() = t("Сила движения", "Harakat kuchi", "Motion strength")
    val motionStrengthNote: String get() = t("Сколько от размаха параметра добавляет движение. Двойное касание — вернуть", "Harakat parametr oralig‘ining qancha qismini qo‘shadi. Ikki marta bosish — qaytarish", "How much of the parameter range the motion adds. Double tap resets")
    fun studioColorN(n: Int): String = t("Цвет $n", "Rang $n", "Color $n")
    fun motionTitle(param: String): String = t("Движение: $param", "Harakat: $param", "Motion: $param")
    fun motionCustom(src: String): String = t("Привязка настроена иначе ($src) и не меняется здесь, пока не выбран готовый вид", "Bog‘lanish boshqacha sozlangan ($src) va tayyor turi tanlanmaguncha bu yerda o‘zgarmaydi", "The binding is set up differently ($src) and stays as is until a ready motion is picked")
    fun paramGroup(g: app.deixis.core.ai.ParamGroup): String = when (g) {
        app.deixis.core.ai.ParamGroup.LOOK -> t("Вид", "Ko‘rinish", "Look")
        app.deixis.core.ai.ParamGroup.PLACE -> t("Положение", "Joylashuv", "Position")
        app.deixis.core.ai.ParamGroup.SIZE -> t("Размер", "Hajm", "Size")
        app.deixis.core.ai.ParamGroup.MOTION -> t("Движение", "Harakat", "Motion")
        app.deixis.core.ai.ParamGroup.COLOR -> t("Цвет", "Rang", "Color")
    }
    fun layerKindNote(type: String): String = when (type) {
        "gradient" -> t("Фон за всем: два цвета", "Hammasi ortidagi fon: ikki rang", "The ground behind everything: two colors")
        "field" -> t("Мягкие цветные пятна, плывут", "Yumshoq rangli dog‘lar, suzib yuradi", "Soft colored blobs that drift")
        "shape" -> t("Чёткая фигура: крест, голубь, звезда…", "Aniq shakl: xoch, kaptar, yulduz…", "A crisp figure: cross, dove, star…")
        "emitter" -> t("Летящие огоньки и искры", "Uchayotgan chiroqlar va uchqunlar", "Flying sparks and lights")
        "rays" -> t("Лучи из одной точки", "Bir nuqtadan nurlar", "Rays from a point")
        "rings" -> t("Расходящиеся круги", "Tarqaluvchi doiralar", "Expanding circles")
        "thread" -> t("Плавные линии-волны", "Silliq to‘lqinsimon chiziqlar", "Smooth wave lines")
        "contour" -> t("Волны, идущие от краёв образа", "Timsol chetlaridan keluvchi to‘lqinlar", "Waves running out from the emblem’s edge")
        "text" -> t("Где и как стоит текст слайда", "Slayd matni qayerda va qanday turadi", "Where and how the slide text sits")
        else -> type
    }
    fun fxNote(type: String): String = when (type) {
        "blur" -> t("Делает слой мягким", "Qatlamni yumshoq qiladi", "Makes the layer soft")
        "bloom" -> t("Светится вокруг ярких мест", "Yorqin joylar atrofida yaltiraydi", "Glows around bright areas")
        "color" -> t("Оттенок, насыщенность, яркость", "Tus, to‘yinganlik, yorqinlik", "Hue, saturation, brightness")
        "warp" -> t("Рябь по картинке", "Tasvir bo‘ylab to‘lqinlanish", "A ripple across the picture")
        "kaleido" -> t("Зеркальные сегменты", "Ko‘zguli segmentlar", "Mirrored segments")
        "trails" -> t("След за движением", "Harakat ortidagi iz", "A trail behind motion")
        else -> type
    }
    fun motionName(m: app.deixis.core.ai.Motion?): String = when (m) {
        null -> t("Без движения", "Harakatsiz", "Still")
        app.deixis.core.ai.Motion.PULSE -> t("Пульс", "Puls", "Pulse")
        app.deixis.core.ai.Motion.SONG -> t("Яркость песни", "Qo‘shiq yorqinligi", "Song energy")
        app.deixis.core.ai.Motion.BREATH -> t("Дыхание", "Nafas", "Breath")
        app.deixis.core.ai.Motion.DRIFT -> t("Дрейф", "Siljish", "Drift")
        app.deixis.core.ai.Motion.SHIMMER -> t("Мерцание", "Miltillash", "Shimmer")
    }
    fun motionNote(m: app.deixis.core.ai.Motion?): String = when (m) {
        null -> t("Значение остаётся там, где стоит ползунок", "Qiymat sirpanchiq turgan joyda qoladi", "The value stays where the slider is")
        app.deixis.core.ai.Motion.PULSE -> t("Бьётся в такт песни", "Qo‘shiq ritmida uradi", "Beats with the song")
        app.deixis.core.ai.Motion.SONG -> t("Растёт в припеве, стихает в куплете", "Naqarotda o‘sadi, baytda pasayadi", "Grows in the chorus, calms in the verse")
        app.deixis.core.ai.Motion.BREATH -> t("Медленно растёт и спадает", "Sekin o‘sib, pasayadi", "Slowly swells and fades")
        app.deixis.core.ai.Motion.DRIFT -> t("Едва заметно плывёт сама", "O‘zi sezilmas suzadi", "Barely drifts on its own")
        app.deixis.core.ai.Motion.SHIMMER -> t("Живо дрожит, как огонь", "Olovdek jonli titraydi", "Flickers like a flame")
    }
    fun optionName(value: String, ru: String): String = when (value) {
        "circle" -> t("Круг", "Doira", "Circle"); "ring" -> t("Кольцо", "Halqa", "Ring"); "rect" -> t("Прямоугольник", "To‘rtburchak", "Rectangle")
        "polygon" -> t("Многоугольник", "Ko‘pburchak", "Polygon"); "star" -> t("Звезда", "Yulduz", "Star"); "heart" -> t("Сердце", "Yurak", "Heart")
        "drop" -> t("Капля", "Tomchi", "Drop"); "moon" -> t("Месяц", "Oy", "Moon"); "cross" -> t("Крест", "Xoch", "Cross")
        "dove" -> t("Голубь", "Kaptar", "Dove"); "angel" -> t("Ангел", "Farishta", "Angel"); "flame" -> t("Пламя", "Alanga", "Flame")
        "starburst" -> t("Вифлеемская звезда", "Baytlahm yulduzi", "Star of Bethlehem"); "book" -> t("Книга", "Kitob", "Book")
        "line" -> t("Линия", "Chiziq", "Line"); "grid" -> t("Сетка", "To‘r", "Grid"); "spiral" -> t("Спираль", "Spiral", "Spiral")
        "scatter" -> t("Разброс", "Sochma", "Scatter"); "fan" -> t("Веер", "Yelpig‘ich", "Fan")
        "linear" -> t("Линейный", "Chiziqli", "Linear"); "radial" -> t("Радиальный", "Radial", "Radial")
        "lissajous" -> t("Лиссажу", "Lissaju", "Lissajous"); "orbit" -> t("Орбита", "Orbita", "Orbit"); "drift" -> t("Дрейф", "Siljish", "Drift")
        "dot" -> t("Огонёк", "Chiroq", "Dot"); "wave" -> t("Волна", "To‘lqin", "Wave")
        "slide" -> t("Текст слайда", "Slayd matni", "Slide text"); "fixed" -> t("Свой текст", "O‘z matni", "Own text")
        else -> ru
    }
    fun layerType(type: String): String = when (type) {
        "gradient" -> t("Подложка", "Taglik", "Backdrop")
        "field" -> t("Краски", "Ranglar", "Paint")
        "shape" -> t("Образ", "Timsol", "Emblem")
        "emitter" -> t("Огоньки", "Chaqnashlar", "Sparks")
        "rays" -> t("Лучи", "Nurlar", "Rays")
        "rings" -> t("Кольца", "Halqalar", "Rings")
        "thread" -> t("Нить", "Ip", "Thread")
        "contour" -> t("Контур", "Kontur", "Contour")
        "text" -> t("Текст", "Matn", "Text")
        else -> type
    }
    val assistant: String get() = t("Помощник", "Yordamchi", "Assistant")
    val assistantSub: String get() = t("Нейросеть предлагает правки фона, вы принимаете", "Neyrotarmoq fon tuzatishlarini taklif qiladi, siz qabul qilasiz", "A neural network suggests background edits, you accept them")
    val assistantNoScene: String get() = t("У этого фона нет сцены, которую можно править", "Bu fonda tahrirlanadigan sahna yo'q", "This background has no scene to edit")
    val assistantPrivacy: String get() = t("Запрос уходит выбранному провайдеру вместе с тем, что вы правите (сцена или текст песни). Показ и экраны помощнику недоступны, любое изменение — только после «Принять».", "So'rov tanlangan provayderga siz tahrirlayotgan narsa (sahna yoki qo'shiq matni) bilan ketadi. Yordamchi ko'rsatuv va ekranlarga kira olmaydi, har qanday o'zgarish faqat «Qabul qilish»dan keyin.", "The request goes to the chosen provider together with what you are editing (a scene or song text). The assistant cannot reach the show or screens, and every change waits for Accept.")
    val assistantConnection: String get() = t("Подключение", "Ulanish", "Connection")
    val assistantNotSet: String get() = t("Не настроено", "Sozlanmagan", "Not set up")
    val assistantUrlHint: String get() = t("Адрес, например https://api.openai.com/v1", "Manzil, masalan https://api.openai.com/v1", "Address, for example https://api.openai.com/v1")
    val assistantModelHint: String get() = t("Модель", "Model", "Model")
    val assistantKeyHint: String get() = t("Ключ (хранится на этом устройстве)", "Kalit (shu qurilmada saqlanadi)", "Key (kept on this device)")
    val assistantKeySafe: String get() = t("Ключ зашифрован средствами системы", "Kalit tizim vositalari bilan shifrlangan", "The key is encrypted by the system")
    val assistantKeyPlain: String get() = t("На этом устройстве защиты ключа нет: он лежит в хранилище пульта как есть", "Bu qurilmada kalit himoyasi yo'q: u pult xotirasida o'z holicha turadi", "This device has no key protection: it is kept in the pult storage as is")
    val assistantAnthropic: String get() = t("Протокол Anthropic", "Anthropic protokoli", "Anthropic protocol")
    val assistantAnthropicSub: String get() = t("Для ключа Anthropic; адрес можно оставить пустым", "Anthropic kaliti uchun; manzilni bo'sh qoldirish mumkin", "For an Anthropic key; the address may stay empty")
    val assistantExternal: String get() = t("Внешняя нейросеть", "Tashqi neyrotarmoq", "External AI")
    val assistantExternalSub: String get() = t("Агент с MCP читает и предлагает правки по локальному адресу; применяете вы", "MCP agenti mahalliy manzil orqali o'qiydi va tuzatish taklif qiladi; qo'llaysiz siz", "An MCP agent reads and proposes edits over a local address; you apply them")
    fun assistantExternalHow(url: String): String = t("Адрес $url работает только на этом компьютере и только пока открыта эта панель. Скопируйте настройку в агента.", "Manzil $url faqat shu kompyuterda va bu panel ochiq turganda ishlaydi. Sozlamani agentga nusxalang.", "The address $url works only on this computer and only while this panel is open. Copy the setup into the agent.")
    val assistantCopyConfig: String get() = t("Скопировать настройку", "Sozlamani nusxalash", "Copy setup")
    val assistantAuto: String get() = t("Принимать самому", "O'zi qabul qilish", "Accept automatically")
    val assistantAutoSub: String get() = t("Обычные правки применяются сразу. Удаление и замена всей сцены подтверждаются всегда", "Oddiy tuzatishlar darhol qo'llanadi. O'chirish va butun sahnani almashtirish doim tasdiqlanadi", "Ordinary edits apply at once. Deleting and replacing the whole scene are always confirmed")
    val assistantReadOnly: String get() = t("Только советы", "Faqat maslahat", "Advice only")
    val assistantReadOnlySub: String get() = t("Помощник отвечает, но ничего не предлагает менять", "Yordamchi javob beradi, lekin o'zgartirishni taklif qilmaydi", "The assistant answers but proposes no changes")
    val computerLibraryMerge: String get() = t("Слить с текущей библиотекой", "Joriy kutubxona bilan birlashtirish", "Merge with current library")
    val computerLibraryMergeSub: String get() = t("Новое добавится, у совпавших останется более свежая правка. Ничего не удаляется.", "Yangilari qo‘shiladi, mos kelganlardan yangi tahrir qoladi. Hech narsa o‘chmaydi.", "New items are added; for matches the newer edit stays. Nothing is deleted.")
    val computerLibraryMergeBtn: String get() = t("Слить", "Birlashtirish", "Merge")
    val hotspot: String get() = t("Моя точка доступа", "Mening kirish nuqtam", "My hotspot")
    val hotspotSub: String get() = t("Включить точку доступа телефона в настройках системы: имя и пароль остаются вашими", "Telefon kirish nuqtasini tizim sozlamalarida yoqish: nom va parol o‘zgarmaydi", "Turn on the phone’s hotspot in system settings: your own name and password")
    val copy: String get() = t("Скопировать", "Nusxalash", "Copy")
    val reportIntro: String get() = t("Что делалось и что пошло не так. Журнал помогает найти причину; названий и текстов материалов в отчёте нет.", "Nima qilingan va nima xato ketdi. Jurnal sababni topishga yordam beradi; hisobotda materiallar nomi va matni yo‘q.", "What you were doing and what went wrong. The log helps find the cause; no titles or texts of your material are included.")
    val ideaIntro: String get() = t("Что добавить или изменить. Журнал в идею не входит.", "Nima qo‘shish yoki o‘zgartirish kerak. Jurnal g‘oyaga kirmaydi.", "What to add or change. The log is not part of an idea.")
    val reportHint: String get() = t("Что делалось и что пошло не так", "Nima qilingan va nima xato ketdi", "What happened")
    val ideaHint: String get() = t("Ваша идея", "G‘oyangiz", "Your idea")
    val reportLogTitle: String get() = t("Журнал", "Jurnal", "Log")
    val reportLogNone: String get() = t("Без журнала", "Jurnalsiz", "No log")
    val reportLog10: String get() = t("За 10 минут", "10 daqiqa uchun", "Last 10 minutes")
    val reportLogHour: String get() = t("За час", "Bir soat uchun", "Last hour")
    val reportLogAll: String get() = t("Весь", "Hammasi", "All")
    val reportPreview: String get() = t("Показать, что уйдёт", "Nima ketishini ko‘rsatish", "Show what will be sent")
    val reportSend: String get() = t("Отправить", "Yuborish", "Send")
    val reportNote: String get() = t("Отправка — через системное «Поделиться» или файл: выбираете сами, куда. Само ничего не уходит.", "Yuborish — tizim «Ulashish» yoki fayl orqali: o‘zingiz tanlaysiz. O‘zi hech narsa ketmaydi.", "Sending goes through system Share or a file: you choose where. Nothing is sent by itself.")
    val assistantAttach: String get() = t("Вложение", "Ilova", "Attachment")
    val assistantAttachSub: String get() = t("Текст для чтения: письмо, описание, расписание", "O‘qish uchun matn: xat, tavsif, jadval", "Text to read: a letter, a description, a schedule")
    fun assistantAttachSize(n: Int): String = t("Приложено знаков: $n", "Ilova belgilari: $n", "Attached characters: $n")
    val assistantAttachHint: String get() = t("Вставьте текст", "Matnni qo‘ying", "Paste text")
    val assistantAttachRemove: String get() = t("Убрать вложение", "Ilovani olib tashlash", "Remove attachment")
    fun assistantWillSend(tokens: Int): String = t("В запрос уйдёт около $tokens токенов", "So‘rovga taxminan $tokens token ketadi", "The request will carry about $tokens tokens")
    val contactAuthor: String get() = t("Связь", "Aloqa", "Contact")
    val contactAuthorSub: String get() = t("Чат тестеров и связь с автором — откроется в браузере", "Testerlar chati va muallif bilan aloqa — brauzerda ochiladi", "Testers’ chat and contact with the author — opens in the browser")
    // ——— Вид слайдов ———
    val slideViewTitle: String get() = t("Вид слайдов", "Slaydlar ko‘rinishi", "Slide view")
    val viewList: String get() = t("Список", "Ro‘yxat", "List")
    val viewBig: String get() = t("Крупно", "Yirik", "Large")
    val viewSmall: String get() = t("Мелко", "Mayda", "Small")
    val slideViewNote: String get() = t("Списком, крупными или мелкими плитками: на разных экранах удобно разное. Без выбора текст идёт строками, остальное плитками.", "Ro‘yxat, yirik yoki mayda plitkalar: turli ekranlarda turlicha qulay. Tanlanmasa, matn qatorlar bilan, qolgani plitkalar bilan ko‘rsatiladi.", "A list, large or small tiles: different screens suit different views. Without a choice, text goes in rows and the rest in tiles.")
    // ——— Об авторе ———
    val aboutAuthor: String get() = t("Об авторе", "Muallif haqida", "About the author")
    val aboutAuthorSub: String get() = t("Александр Ким и другие его проекты", "Aleksandr Kim va uning boshqa loyihalari", "Alexander Kim and his other projects")
    val authorName: String get() = t("Александр Ким", "Aleksandr Kim", "Alexander Kim")
    val authorBio: String get() = t(
        "Автор Deixis. Делает бесплатные приложения без рекламы и слежки: для музыкантов, школьников и тех, кто показывает на большой экран. Создано автором с помощью Claude.",
        "Deixis muallifi. Reklama va kuzatuvsiz bepul ilovalar yaratadi: musiqachilar, maktab o‘quvchilari va katta ekranda ko‘rsatuvchilar uchun. Muallif Claude yordamida yaratgan.",
        "The author of Deixis. Makes free apps with no ads and no tracking: for musicians, schoolchildren and people who present on a big screen. Made by the author with Claude.",
    )
    val authorProjects: String get() = t("Другие проекты", "Boshqa loyihalar", "Other projects")
    val authorMelete: String get() = "Melete"
    val authorMeleteSub: String get() = t("Практика музыканта: учёт занятий, метроном, тюнер, лупер, медиатека — бесплатно, с открытым кодом", "Musiqachi mashqi: mashg‘ulotlar hisobi, metronom, tyuner, luper, mediateka — bepul, ochiq kodli", "Musician’s practice: session log, metronome, tuner, looper, media library — free and open source")
    val authorCourse: String get() = t("Интерактивный курс", "Interaktiv kurs", "Interactive Course")
    val authorCourseSub: String get() = t("Русский язык для школьников 5–11 классов: урок за уроком — читать, потренироваться, проверить себя", "5–11-sinf o‘quvchilari uchun rus tili: dars ketidan dars — o‘qish, mashq qilish, o‘zini tekshirish", "Russian for grades 5–11: lesson by lesson — read, practise, check yourself")
    val authorTextbook: String get() = t("Интерактивный русский", "Interaktiv rus tili", "Interactive Russian")
    val authorTextbookSub: String get() = t("Учебник и справочник русского языка: вся теория, схемы, упражнения и словари; работает офлайн", "Rus tili darsligi va ma’lumotnomasi: butun nazariya, sxemalar, mashqlar va lug‘atlar; oflayn ishlaydi", "Russian textbook and reference: all the theory, diagrams, exercises and dictionaries; works offline")
    val authorMore: String get() = t("Все проекты автора на GitHub", "Muallifning barcha loyihalari GitHub’da", "All the author’s projects on GitHub")
    val authorOpens: String get() = t("Ссылки открываются в браузере только по нажатию; программа сама в сеть не ходит.", "Havolalar faqat bosilganda brauzerda ochiladi; dastur o‘zi tarmoqqa chiqmaydi.", "Links open in the browser only when tapped; the app itself does not go online.")
    val classTitle: String get() = t("Класс", "Sinf", "Class")
    val classOpen: String get() = t("Открыть класс", "Sinfni ochish", "Open a class")
    val classOpenSub: String get() = t("Ученики входят по адресу и коду, задания идут на их телефоны", "O‘quvchilar manzil va kod bilan kiradi, topshiriqlar telefonlariga keladi", "Students join by address and code; tasks go to their phones")
    val classJoin: String get() = t("Войти в класс", "Sinfga kirish", "Join a class")
    val classJoinSub: String get() = t("Адрес и код — у учителя", "Manzil va kod — o‘qituvchida", "Address and code are from the teacher")
    val assistantChat: String get() = t("Разговор", "Suhbat", "Conversation")
    val assistantClearChat: String get() = t("Очистить разговор", "Suhbatni tozalash", "Clear conversation")
    val assistantEraseAll: String get() = t("Стереть ключ и историю", "Kalit va tarixni o‘chirish", "Erase key and history")
    val assistantErased: String get() = t("Ключ и история стёрты", "Kalit va tarix o‘chirildi", "Key and history erased")
    val assistantEraseNote: String get() = t("Разговоры хранятся только на этом устройстве, в копии и синхронизацию не входят.", "Suhbatlar faqat shu qurilmada saqlanadi, nusxa va sinxronlashga kirmaydi.", "Conversations stay on this device only and are not part of backups or sync.")
    val assistantAskHint: String get() = t("Что сделать с фоном?", "Fon bilan nima qilish kerak?", "What should change in the background?")
    val assistantManual: String get() = t("Без ключа: вручную", "Kalitsiz: qo‘lda", "No key: manual")
    val assistantManualNote: String get() = t("Скопируйте запрос в любую нейросеть, ответ вставьте сюда. Ничего не отправляется само.", "So‘rovni istalgan neyrotarmoqqa nusxalang, javobni shu yerga qo‘ying. Hech narsa o‘zi yuborilmaydi.", "Copy the request into any AI chat and paste the answer here. Nothing is sent by itself.")
    val assistantCopyRequest: String get() = t("Скопировать запрос", "So‘rovni nusxalash", "Copy the request")
    val assistantRequestCopied: String get() = t("Запрос скопирован", "So‘rov nusxalandi", "Request copied")
    val assistantPasteHint: String get() = t("Ответ нейросети", "Neyrotarmoq javobi", "The AI’s answer")
    val assistantParse: String get() = t("Разобрать ответ", "Javobni tahlil qilish", "Read the answer")
    fun assistantAnswers(n: String) = t("Отвечает: $n", "Javob beradi: $n", "Answering: $n")
    val assistantSend: String get() = t("Отправить", "Yuborish", "Send")
    val assistantBusy: String get() = t("Думает…", "O'ylayapti…", "Thinking…")
    val assistantPressSave: String get() = t("Сначала сохраните подключение: тогда текст запроса уйдёт провайдеру", "Avval ulanishni saqlang: shunda so'rov matni provayderga ketadi", "Save the connection first: then the request text goes to the provider")
    val assistantJournal: String get() = t("Что применено", "Nima qo'llandi", "What was applied")
    val assistantApplied: String get() = t("Принято", "Qabul qilindi", "Accepted")
    val assistantAutoApplied: String get() = t("Принято само", "O'zi qabul qilindi", "Accepted automatically")
    val assistantUndone: String get() = t("отменено", "bekor qilindi", "undone")
    val assistantUndo: String get() = t("Отменить", "Bekor qilish", "Undo")
    val assistantDangerous: String get() = t("В предложении есть удаление или замена — подтверждается всегда", "Taklifda o'chirish yoki almashtirish bor — doim tasdiqlanadi", "The proposal deletes or replaces something — always confirmed")
    val assistantAccept: String get() = t("Принять", "Qabul qilish", "Accept")
    val assistantReject: String get() = t("Отклонить", "Rad etish", "Reject")
    val layerParams: String get() = t("Параметры", "Parametrlar", "Parameters")
    val layerOpacity: String get() = t("Видимость слоя", "Qatlam ko'rinishi", "Layer visibility")
    val layerAvoid: String get() = t("Уступать тексту", "Matnga yo'l berish", "Yield to text")
    fun liveBgNamed(look: String): String = t("Живой фон: ${sceneName(look)}", "Jonli fon: ${sceneName(look)}", "Live background: ${sceneName(look)}")
    fun sceneName(look: String): String = when (look) {
        "cross" -> t("Крест", "Xoch", "Cross")
        "night" -> t("Ночь в горах", "Tog‘dagi tun", "Mountain night")
        "aurora" -> t("Северное сияние", "Shimoliy nur", "Aurora")
        "amber" -> t("Янтарь", "Qahrabo", "Amber")
        "tide" -> t("Прилив", "To‘lqin", "Tide")
        "dusk" -> t("Сумерки", "Shom", "Dusk")
        "heart" -> t("Сердце", "Yurak", "Heart")
        "star" -> t("Звезда", "Yulduz", "Star")
        "evening" -> t("Тихий вечер", "Sokin oqshom", "Quiet evening")
        "dawn" -> t("Рассвет", "Tong", "Dawn")
        "deep" -> t("Глубина", "Chuqurlik", "Depth")
        "joy" -> t("Радость", "Quvonch", "Joy")
        "glass" -> t("Витраж", "Vitraj", "Stained glass")
        "bethlehem" -> t("Вифлеем", "Baytlahm", "Bethlehem")
        "easter" -> t("Воскресение", "Tirilish", "Resurrection")
        "fire" -> t("Огонь", "Olov", "Fire")
        "water" -> t("Вода", "Suv", "Water")
        "word" -> t("Слово", "So'z", "The Word")
        "plain" -> t("Чистый", "Toza", "Plain")
        "mine" -> t("Свой", "O‘zimniki", "Custom")
        else -> look
    }
    val defaultStyleNote: String get() = t("Своё оформление у песни, документа или сетлиста сильнее этого: «Вид» во время показа.", "Qo‘shiq, hujjat yoki ro‘yxatning o‘z bezagi bundan ustun: ko‘rsatish paytida «Ko‘rinish».", "A song, document or setlist look of its own wins over this one: “Look” during the show.")
    val asBefore: String get() = t("Как было", "Avvalgidek", "As before")
    val defaultStyleSaved: String get() = t("Оформление по умолчанию сохранено", "Standart bezak saqlandi", "Default look saved")
    val hideThemes: String get() = t("Спрятать темы", "Mavzularni yashirish", "Hide themes")
    val themesStrip: String get() = t("Темы узкой полосой", "Mavzular tor chiziqda", "Themes as a strip")
    val themesFull: String get() = t("Темы на всё место", "Mavzular butun joyda", "Themes full size")
    val themePanelNote: String get() = t("Касание — тема сразу в зал и остаётся у песни или документа. Зажать и перенести на песню или слайд в сетлисте — тема им. Зажать и отпустить — изменить.", "Bosish — mavzu darhol zalga va qo‘shiq yoki hujjatda qoladi. Bosib turib ro‘yxatdagi qo‘shiq yoki slaydga olib o‘tish — mavzu ularga. Bosib turib qo‘yib yuborish — o‘zgartirish.", "Tap to put a theme live; it stays with the song or document. Hold and drag onto a song or slide in the setlist to give it the theme. Hold and release to edit.")
    val cNavy: String get() = t("Синий", "Ko‘k", "Blue")
    val cWarm: String get() = t("Тёплый", "Iliq", "Warm")
    val cGreen: String get() = t("Зелёный", "Yashil", "Green")
    val cPlum: String get() = t("Сливовый", "Olxo‘ri rang", "Plum")
    val cWhite: String get() = t("Белый", "Oq", "White")
    val cCream: String get() = t("Кремовый", "Krem rang", "Cream")
    val cGold: String get() = t("Золотой", "Oltin", "Gold")
    val cDark: String get() = t("Тёмный", "To‘q", "Dark")
    val cRed: String get() = t("Красный", "Qizil", "Red")
    val cBronze: String get() = t("Бронза", "Bronza", "Bronze")
    val cGraphite: String get() = t("Графит", "Grafit", "Graphite")
    val thClassic: String get() = t("Классика", "Klassika", "Classic")
    val thNight: String get() = t("Ночь", "Tun", "Night")
    val thWarm: String get() = t("Тёплая", "Iliq", "Warm")
    val thForest: String get() = t("Лес", "O‘rmon", "Forest")
    val thGold: String get() = t("Золото", "Oltin", "Gold")
    val thLower: String get() = t("Нижняя треть", "Pastki uchdan bir", "Lower third")

    // ——— Писание ———

    val pickBookChapter: String get() = t("Выбрать книгу и главу", "Kitob va bobni tanlash", "Pick book and chapter")
    val bookChapter: String get() = t("Книга и глава", "Kitob va bob", "Book and chapter")
    val searchText: String get() = t("Поиск по тексту", "Matn bo‘yicha qidirish", "Search the text")
    val themeLook: String get() = t("Тема оформления", "Bezak mavzusi", "Theme")
    val holyricsTranslations: String get() = t("Переводы Holyrics", "Holyrics tarjimalari", "Holyrics translations")
    val translationsInHolyrics: String get() = t("Переводы в Holyrics", "Holyrics dagi tarjimalar", "Translations in Holyrics")
    val scriptureLook: String get() = t("Оформление Писания", "Muqaddas Yozuv bezagi", "Scripture layout")
    val swapTr: String get() = t("Поменять переводы местами", "Tarjimalar o‘rnini almashtirish", "Swap translations")
    val addTranslation: String get() = t("Добавить перевод", "Tarjima qo‘shish", "Add translation")
    val searchHint: String get() = t("Слова из стиха или «Ин 3:16»", "Oyatdagi so‘zlar yoki «Yuh 3:16»", "Words from a verse or “John 3:16”")
    val removedHistory: String get() = t("Убрано из истории", "Tarixdan olib tashlandi", "Removed from history")
    val clearHistory: String get() = t("Очистить историю", "Tarixni tozalash", "Clear history")
    val first200: String get() = t("Показаны первые 200 стихов: точнее запрос — меньше лишнего.", "Dastlabki 200 oyat ko‘rsatildi: so‘rov aniqroq bo‘lsa, ortiqchasi kamroq.", "The first 200 verses are shown: a narrower query gives fewer extras.")
    val translationsLoading: String get() = t("Переводы загружаются…", "Tarjimalar yuklanmoqda…", "Loading translations…")
    val bookChapterAbove: String get() = t("Книга и глава — выше", "Kitob va bob — yuqorida", "Book and chapter are above")
    val nextBook: String get() = t("Следующая книга", "Keyingi kitob", "Next book")
    val tapHolyrics: String get() = t("Касание — выбрать, двойное — сразу в Holyrics", "Bosish — tanlash, ikki marta — darhol Holyrics ga", "Tap to select, double tap straight to Holyrics")
    val blackInHall: String get() = t("В зале чёрный экран", "Zalda qora ekran", "Black screen in the hall")
    val verseHint: String get() = t("Касание — предпросмотр, двойное — в зал, удержание — до этого стиха", "Bosish — oldindan ko‘rish, ikki marta — zalga, bosib turish — shu oyatgacha", "Tap for preview, double tap for the hall, hold to extend up to this verse")
    val saveToSet: String get() = t("Сохранить в сетлист", "Ro‘yxatga saqlash", "Save to setlist")
    val verse: String get() = t("Стих", "Oyat", "Verse")
    val toHolyrics: String get() = t("В Holyrics", "Holyrics ga", "To Holyrics")
    val bookName: String get() = t("Название книги", "Kitob nomi", "Book name")
    val oldT: String get() = t("Ветхий Завет", "Eski Ahd", "Old Testament")
    val newT: String get() = t("Новый Завет", "Yangi Ahd", "New Testament")
    val versesPerSlide: String get() = t("Стихов на слайде", "Slayddagi oyatlar", "Verses per slide")
    val refLbl: String get() = t("Адрес", "Manzil", "Reference")
    val refNone: String get() = t("Без адреса", "Manzilsiz", "None")
    val sideBySide: String get() = t("Два перевода рядом", "Ikki tarjima yonma-yon", "Two translations side by side")
    val sideBySideSub: String get() = t("В две колонки, а не друг под другом", "Ustma-ust emas, ikki ustunda", "In two columns rather than stacked")
    val fullBook: String get() = t("Полное название книги", "Kitobning to‘liq nomi", "Full book name")
    val fullBookSub: String get() = t("«От Иоанна» вместо «Ин»", "«Yuh» o‘rniga «Yuhanno»", "“John” instead of “Jn”")
    val verseNumbers: String get() = t("Номера стихов", "Oyat raqamlari", "Verse numbers")
    val scriptureNote: String get() = t("Цвет, фон и размер текста — тема оформления: кнопка «Вид» на главном.", "Rang, fon va matn o‘lchami — bezak mavzusi: bosh sahifadagi «Ko‘rinish» tugmasi.", "Colour, background and text size come from the theme: the “Look” button on the main screen.")
    val refEach: String get() = t("Адрес у каждого перевода", "Har bir tarjimada manzil", "Reference for each translation")
    val pickerLoading: String get() = t("Переводы загружаются… Если их нет — модуль MyBible добавляется в «Библиотека → + → Переводы Библии».", "Tarjimalar yuklanmoqda… Agar ular bo‘lmasa, MyBible moduli «Kutubxona → + → Bibliya tarjimalari» orqali qo‘shiladi.", "Loading translations… If there are none, a MyBible module is added in “Library → + → Bible translations”.")
    val quickRef: String get() = t("Быстро: Ин 3:16 или Пс 22", "Tez: Yuh 3:16 yoki Zab 22", "Quick: John 3:16 or Ps 22")
    val book: String get() = t("Книга", "Kitob", "Book")
    val rangeHint: String get() = t("Стих или диапазон: первое касание — начало, второе — конец", "Oyat yoki oraliq: birinchi bosish — boshi, ikkinchisi — oxiri", "A verse or a range: the first tap is the start, the second the end")
    val versesNotFound: String get() = t("Стихи не найдены в выбранных переводах", "Tanlangan tarjimalarda oyatlar topilmadi", "No verses found in the selected translations")
    val refNoneLower: String get() = t("без адреса", "manzilsiz", "no reference")
    val refTopLower: String get() = t("адрес сверху", "manzil tepada", "reference on top")
    val refBottomLower: String get() = t("адрес снизу", "manzil pastda", "reference at the bottom")
    val sideBySideLower: String get() = t("переводы рядом", "tarjimalar yonma-yon", "side by side")
    val modulesSub: String get() = t("Модули MyBible: .SQLite3", "MyBible modullari: .SQLite3", "MyBible modules: .SQLite3")
    val addModule: String get() = t("Добавить модуль…", "Modul qo‘shish…", "Add module…")
    val modulesNote: String get() = t("Синодальный и King James встроены. Другие переводы — файлы MyBible (.SQLite3), например с сайта mybible.zone.", "Sinodal va King James o‘rnatilgan. Boshqa tarjimalar — MyBible fayllari (.SQLite3), masalan mybible.zone saytidan.", "Synodal and King James are built in. Other translations are MyBible files (.SQLite3), for example from mybible.zone.")

    // ——— Песни и тексты ———

    val songTitle: String get() = t("Название песни", "Qo‘shiq nomi", "Song title")
    val slidesMode: String get() = t("Слайды", "Slaydlar", "Slides")
    val wholeText: String get() = t("Одним текстом", "Bitta matn bilan", "As one text")
    val songHint: String get() = t("Куплеты и припев.\nПустая строка — новый слайд, [Припев] — подпись слайда", "Bandlar va naqarot.\nBo‘sh qator — yangi slayd, [Naqarot] — slayd yorlig‘i", "Verses and chorus.\nAn empty line starts a new slide, [Chorus] labels a slide")
    val songNote: String get() = t("Пустая строка между строками — новый слайд. Строка в квадратных скобках над слайдом — его подпись: [Куплет 1], [Припев].", "Qatorlar orasidagi bo‘sh qator — yangi slayd. Slayd ustidagi kvadrat qavsdagi qator — uning yorlig‘i: [1-band], [Naqarot].", "An empty line between lines starts a new slide. A line in square brackets above a slide is its label: [Verse 1], [Chorus].")
    val slide: String get() = t("Слайд", "Slayd", "Slide")
    val by2: String get() = t("По 2 строки", "2 qatordan", "2 lines each")
    val by4: String get() = t("По 4 строки", "4 qatordan", "4 lines each")
    val byTheme: String get() = t("По теме", "Mavzu bo‘yicha", "By theme")
    val splitByTheme: String get() = t("Разбить по теме", "Mavzu bo‘yicha bo‘lish", "Split to fit the theme")
    val splitByThemeNote: String get() = t("Вставьте сплошной текст — «Разбить по теме» сама порежет его на слайды так, чтобы он читался в зале при выбранном оформлении. Деление можно поправить вручную.", "Yaxlit matnni qo‘ying — «Mavzu bo‘yicha bo‘lish» uni tanlangan dizaynda zalda o‘qiladigan slaydlarga o‘zi bo‘ladi. Bo‘linishni qo‘lda tuzatish mumkin.", "Paste a solid block of text — “Split to fit the theme” cuts it into slides that stay readable in the hall with the chosen theme. You can adjust the split by hand.")
    val splitNote: String get() = t("Курсор в тексте и «Разделить» — новый слайд с этого места. Подпись — касанием по ней.", "Matndagi kursor va «Bo‘lish» — shu joydan yangi slayd. Yorliq — ustiga bosib.", "The cursor in the text and “Split” start a new slide from there. Tap a label to change it.")
    val emptyYet: String get() = t("Пока пусто", "Hozircha bo‘sh", "Empty so far")
    val saveToLib: String get() = t("Сохранить в библиотеку", "Kutubxonaga saqlash", "Save to library")
    val label: String get() = t("Подпись", "Yorliq", "Label")
    val deleteSlide: String get() = t("Удалить слайд", "Slaydni o‘chirish", "Delete slide")
    val slideLines: String get() = t("Строки слайда", "Slayd qatorlari", "Slide lines")
    val splitAtCursor: String get() = t("Разделить по курсору", "Kursor bo‘yicha bo‘lish", "Split at cursor")
    val withPrevious: String get() = t("С предыдущим", "Oldingisi bilan", "With previous")
    val noLabel: String get() = t("Без подписи", "Yorliqsiz", "No label")
    val ownLabel: String get() = t("Своя подпись", "O‘z yorlig‘i", "Own label")
    val setOwnLabel: String get() = t("Поставить свою", "O‘zinikini qo‘yish", "Use own")

    // ——— Обратный отсчёт ———

    val duration: String get() = t("Длительность", "Davomiylik", "Duration")
    val untilTimeSeg: String get() = t("До времени", "Vaqtgacha", "Until a time")
    val minutes: String get() = t("Минут", "Daqiqa", "Minutes")
    val untilNote: String get() = t("Отсчёт до ближайшего такого времени: сегодня, а если оно прошло, — завтра.", "Eng yaqin shu vaqtgacha sanoq: bugun, agar o‘tib ketgan bo‘lsa — ertaga.", "Counts to the nearest such time: today, or tomorrow if it has passed.")
    val countdownLabelHint: String get() = t("Подпись: «До начала», «Перерыв»", "Yorliq: «Boshlanishgacha», «Tanaffus»", "Label: “Starting soon”, “Break”")
    val labelTop: String get() = t("Подпись сверху", "Yorliq tepada", "Label on top")
    val afterZero: String get() = t("После нуля", "Noldan keyin", "After zero")
    val redAfter: String get() = t("Дальше красным", "Qizil bilan davom", "Continue in red")
    val nextItem: String get() = t("Следующий", "Keyingisi", "Next")
    val hmmss: String get() = t("Ч:ММ:СС", "S:DD:SS", "H:MM:SS")
    val mmss: String get() = t("ММ:СС", "MM:SS", "MM:SS")
    val hhmm: String get() = t("ЧЧ:ММ", "SS:DD", "HH:MM")
    val seconds: String get() = t("Секунды", "Soniyalar", "Seconds")
    val noFractions: String get() = t("Без долей", "Ulushsiz", "No fractions")
    val frac1: String get() = t("0,1 с", "0,1 s", "0.1 s")
    val frac2: String get() = t("0,01 с", "0,01 s", "0.01 s")
    val frac3: String get() = t("0,001 с", "0,001 s", "0.001 s")
    val fontSans: String get() = t("Обычный шрифт", "Oddiy shrift", "Regular font")
    val fontSerif: String get() = t("С засечками", "Serifli", "Serif")
    val size: String get() = t("Размер", "O‘lcham", "Size")
    val digitColor: String get() = t("Цвет цифр", "Raqamlar rangi", "Digit colour")
    val themeColor: String get() = t("Цвет темы", "Mavzu rangi", "Theme colour")
    val nextNote: String get() = t("В ноль в зал сам уйдёт следующий элемент сетлиста.", "Nolda zalga ro‘yxatning keyingi elementi o‘zi chiqadi.", "At zero the next setlist item goes live by itself.")
    val countdownNote: String get() = t("Фон, тень и обводка — от темы оформления. Время на всех экранах идёт вместе: каждый экран считает от своих часов.", "Fon, soya va chegara — bezak mavzusidan. Barcha ekranlarda vaqt birga yuradi: har bir ekran o‘z soatidan sanaydi.", "Background, shadow and outline come from the theme. Time runs together on all screens: each screen counts by its own clock.")
    val countdownLive: String get() = t("Отсчёт в зале", "Sanoq zalda", "Countdown is live")
    val untilStart: String get() = t("До начала", "Boshlanishgacha", "Starting soon")

    // ——— Слой поверх ———

    val cornerTL: String get() = t("Слева вверху", "Chap tepada", "Top left")
    val cornerTR: String get() = t("Справа вверху", "O‘ng tepada", "Top right")
    val cornerBL: String get() = t("Слева внизу", "Chap pastda", "Bottom left")
    val cornerBR: String get() = t("Справа внизу", "O‘ng pastda", "Bottom right")
    val examples: String get() = t("Примеры", "Namunalar", "Examples")
    val examplesNote: String get() = t("Готовые слои, чтобы посмотреть, как они появляются и уходят. Касание — сразу в зал.", "Ular qanday paydo bo‘lishi va ketishini ko‘rish uchun tayyor qatlamlar. Bosish — darhol zalga.", "Ready layers to see how they appear and leave. Tap to put one live.")
    val lowerThird: String get() = t("Плашка с именем", "Ism plashkasi", "Name banner")
    val nameHint: String get() = t("Имя: «Анна Иванова»", "Ism: «Aziza Karimova»", "Name: “Anna Smith”")
    val subtitleHint: String get() = t("Подпись: «Тема: весна»", "Yorliq: «Mavzu: bahor»", "Caption: “Topic: spring”")
    val needName: String get() = t("Нужно имя", "Ism kerak", "A name is needed")
    val draftsNote: String get() = t("Касание — сразу в зал. Долгое нажатие — убрать из списка.", "Bosish — darhol zalga. Uzoq bosish — ro‘yxatdan olib tashlash.", "Tap to put it live. Long press removes it from the list.")
    val ticker: String get() = t("Бегущая строка", "Yuguruvchi satr", "Ticker")
    val tickerHint: String get() = t("Объявление: «Сбор в 18:00 у входа»", "E’lon: «18:00 da kirishda yig‘ilish»", "Notice: “Meet at 18:00 at the entrance”")
    val slow: String get() = t("Медленно", "Sekin", "Slow")
    val normal: String get() = t("Обычно", "Odatiy", "Normal")
    val fast: String get() = t("Быстро", "Tez", "Fast")
    val needText: String get() = t("Нужен текст", "Matn kerak", "Text is needed")
    val clock: String get() = t("Часы", "Soat", "Clock")
    val clockCorner: String get() = t("Часы в углу", "Burchakda soat", "Clock in the corner")
    val withSeconds: String get() = t("С секундами", "Soniyalar bilan", "With seconds")
    val logoCorner: String get() = t("Логотип в углу", "Burchakda logotip", "Logo in the corner")
    val logoCornerSub: String get() = t("Картинка PNG с прозрачным фоном", "Shaffof fonli PNG rasm", "A PNG picture with a transparent background")
    val pickPicture: String get() = t("Выбрать картинку", "Rasm tanlash", "Pick a picture")
    val overlayNote: String get() = t("Слой виден поверх слайдов, фото и видео; «Чёрный» и «Логотип» убирают и его. Зрители в браузере видят его тоже.", "Qatlam slaydlar, rasm va video ustida ko‘rinadi; «Qora» va «Logotip» uni ham olib tashlaydi. Brauzerdagi tomoshabinlar ham uni ko‘radi.", "The layer shows over slides, photos and video; “Black” and “Logo” remove it too. Viewers in the browser see it as well.")
    val tickerLower: String get() = t("строка", "satr", "ticker")
    val clockLower: String get() = t("часы", "soat", "clock")
    val logoLower: String get() = t("логотип", "logotip", "logo")

    // ——— Видео и полный экран ———

    val fileUnavailableMoved: String get() = t("Файл недоступен: возможно, его переместили или удалили", "Fayl mavjud emas: ehtimol, u ko‘chirilgan yoki o‘chirilgan", "The file is unavailable: it may have been moved or deleted")
    val fit: String get() = t("Вписать", "Sig‘dirish", "Fit")
    val fill: String get() = t("Заполнить", "To‘ldirish", "Fill")
    val stretch: String get() = t("Растянуть", "Cho‘zish", "Stretch")
    val original: String get() = t("Исходный", "Asl", "Original")
    val barsBlack: String get() = t("Поля чёрные", "Qora chetlar", "Black bars")
    val blurred: String get() = t("Размытые", "Xira", "Blurred")
    val fromStart: String get() = t("С начала в зал", "Boshidan zalga", "From start to hall")
    val fromHere: String get() = t("В зал отсюда", "Shu yerdan zalga", "To hall from here")
    val videoInHall: String get() = t("Видео в зале", "Video zalda", "Video is live")

    // ——— Резервные копии ———

    val backupFolderSaved: String get() = t("Копия сохранена и в выбранную папку", "Nusxa tanlangan jildga ham saqlandi", "The copy is saved to the chosen folder too")
    val folderUnavailable: String get() = t("Папка недоступна", "Jild mavjud emas", "The folder is unavailable")
    val restoreFromFile: String get() = t("Восстановить из файла", "Fayldan tiklash", "Restore from file")
    val notBackupOrBroken: String get() = t("Это не копия Deixis или файл испорчен", "Bu Deixis nusxasi emas yoki fayl buzilgan", "This is not a Deixis copy, or the file is damaged")
    val backups: String get() = t("Резервные копии", "Zaxira nusxalar", "Backups")
    val noBackupsYet: String get() = t("Копий ещё нет", "Hali nusxalar yo‘q", "No copies yet")
    val lastBackup: String get() = t("Последняя: ", "Oxirgisi: ", "Last:")
    val offPhone: String get() = t("Копия вне телефона", "Telefondan tashqari nusxa", "Copy off the phone")
    val offPhoneOn: String get() = t("Копия вне телефона: включена", "Telefondan tashqari nusxa: yoqilgan", "Copy off the phone: on")
    val offPhoneSub: String get() = t("Папка на флешке, в Google Диске или «Документах»: переживёт потерю телефона", "Fleshka, Google Disk yoki «Hujjatlar»dagi jild: telefon yo‘qolsa ham saqlanadi", "A folder on a flash drive, Google Drive or “Documents”: survives losing the phone")
    val pickOtherFolder: String get() = t("Касание — выбрать другую папку", "Bosish — boshqa jildni tanlash", "Tap to choose another folder")
    val restoreFromBackup: String get() = t("Восстановить из копии", "Nusxadan tiklash", "Restore from a copy")
    val restoreFromFileDots: String get() = t("Восстановить из файла…", "Fayldan tiklash…", "Restore from file…")
    val restoreFromFileSub: String get() = t("С другого телефона или из папки", "Boshqa telefondan yoki jilddan", "From another phone or a folder")
    val backupNow: String get() = t("Сделать копию сейчас", "Hozir nusxa olish", "Back up now")
    val backupSaved: String get() = t("Копия сохранена", "Nusxa saqlandi", "Copy saved")
    val backupNotSaved: String get() = t("Копия не сохранилась", "Nusxa saqlanmadi", "The copy was not saved")
    val backupNote: String get() = t("В копии — библиотека, сетлисты, тексты песен, темы и настройки. Видео и фото не копируются: после восстановления на новом телефоне их нужно выбрать заново.", "Nusxada — kutubxona, ro‘yxatlar, qo‘shiq matnlari, mavzular va sozlamalar. Video va rasmlar nusxalanmaydi: yangi telefonda tiklangandan keyin ularni qaytadan tanlash kerak.", "The copy holds the library, setlists, song lyrics, themes and settings. Videos and photos are not copied: after restoring on a new phone they need to be picked again.")
    val noBackups: String get() = t("Копий пока нет.", "Hozircha nusxalar yo‘q.", "No copies yet.")
    val inFolderSuffix: String get() = t(" · в папке", " · jildda", " · in folder")
    val backupUnreadable: String get() = t("Копия не читается", "Nusxa o‘qilmaydi", "The copy cannot be read")
    val libraryRestored: String get() = t("Библиотека восстановлена", "Kutubxona tiklandi", "Library restored")
    val bkDaily: String get() = t("ежедневная", "kundalik", "daily")
    val bkManual: String get() = t("вручную", "qo‘lda", "manual")
    val bkBeforeRestore: String get() = t("перед восстановлением", "tiklashdan oldin", "before restore")
    val bkBroken: String get() = t("испорченный файл", "buzilgan fayl", "damaged file")
    val backupNoSpace: String get() = t("Копия не записалась: мало места на телефоне", "Nusxa yozilmadi: telefonda joy kam", "The copy was not written: the phone is low on space")
    val notBackupTooBig: String get() = t("Это не копия Deixis: файл слишком большой", "Bu Deixis nusxasi emas: fayl juda katta", "This is not a Deixis copy: the file is too big")
    val notBackup: String get() = t("Это не копия Deixis", "Bu Deixis nusxasi emas", "This is not a Deixis copy")

    // ——— Обновления ———

    val uptodate: String get() = t("Установлена последняя версия", "Oxirgi versiya o‘rnatilgan", "The latest version is installed")
    val checkFailed: String get() = t("Не удалось проверить", "Tekshirib bo‘lmadi", "Could not check")
    val autoChecked: String get() = t("Проверяется автоматически", "Avtomatik tekshiriladi", "Checked automatically")
    val manualCheck: String get() = t("Проверка по кнопке", "Tugma bo‘yicha tekshirish", "Checked on demand")
    val checkUpdates: String get() = t("Проверить обновления", "Yangilanishlarni tekshirish", "Check for updates")
    val updates: String get() = t("Обновления", "Yangilanishlar", "Updates")
    val playVersion: String get() = t("Эта версия из Google Play: обновления приходят через магазин.", "Bu versiya Google Play dan: yangilanishlar do‘kon orqali keladi.", "This version is from Google Play: updates come through the store.")
    val byButton: String get() = t("По кнопке", "Tugma bo‘yicha", "On demand")
    val automatically: String get() = t("Автоматически", "Avtomatik", "Automatically")
    val installPermission: String get() = t("Перед первой установкой Android попросит разрешить Deixis устанавливать приложения.", "Birinchi o‘rnatishdan oldin Android Deixis ga ilovalar o‘rnatishga ruxsat so‘raydi.", "Before the first install Android asks to allow Deixis to install apps.")
    val autoNote: String get() = t("Автоматически: проверка на GitHub при запуске и раз в сутки, установка — когда ничего не показывается.", "Avtomatik: ishga tushganda va kuniga bir marta GitHub da tekshirish, o‘rnatish — hech narsa ko‘rsatilmayotganda.", "Automatically: a check on GitHub at launch and once a day, install when nothing is shown.")
    val manualNoteUpd: String get() = t("По кнопке: Deixis выходит в сеть только когда нажата «Проверить обновления».", "Tugma bo‘yicha: Deixis faqat «Yangilanishlarni tekshirish» bosilganda tarmoqqa chiqadi.", "On demand: Deixis goes online only after “Check for updates”.")
    val whatsNew: String get() = t("Что нового", "Nima yangi", "What’s new")
    val screenNoUpdate: String get() = t("Этот экран не обновляется с пульта: старая версия Deixis или версия из Google Play. Новую версию можно поставить на нём вручную.", "Bu ekran pultdan yangilanmaydi: Deixis ning eski versiyasi yoki Google Play versiyasi. Yangi versiyani unda qo‘lda o‘rnatish mumkin.", "This screen does not update from the remote: an old Deixis version or one from Google Play. A new version can be installed on it manually.")
    val linkToScreen: String get() = t("Связь с экраном…", "Ekran bilan aloqa…", "Connecting to the screen…")
    val computerLibrary: String get() = t("Библиотека компьютера", "Kompyuter kutubxonasi", "Computer library")
    val computerLibraryTake: String get() = t("Сетлисты и песни компьютера", "Kompyuterning ro‘yxatlari va qo‘shiqlari", "Computer setlists and songs")
    val computerLibrarySub: String get() = t("Отдельным профилем на этом телефоне", "Shu telefonda alohida profil sifatida", "As a separate profile on this phone")
    val computerLibraryTakeBtn: String get() = t("Взять", "Olish", "Take")
    val computerLibraryNote: String get() = t("Сетлисты, песни, тексты и Писание компьютера появятся на этом телефоне, и вести показ можно отсюда. Файлы (фото, видео, PDF) показываются с компьютера, пока они лежат в его хранилище.", "Kompyuterning ro‘yxatlari, qo‘shiqlari, matnlari va Bibliyasi shu telefonda paydo bo‘ladi, ko‘rsatuvni shu yerdan olib borish mumkin. Fayllar (rasm, video, PDF) kompyuterning saqlash joyida turguncha kompyuterdan ko‘rsatiladi.", "The computer’s setlists, songs, texts and Scripture appear on this phone, and the show can be run from here. Files (photos, videos, PDFs) are shown from the computer while they are in its store.")
    val computerLibraryPush: String get() = t("Отправить библиотеку на компьютер", "Kutubxonani kompyuterga yuborish", "Send library to computer")
    val computerLibraryPushSub: String get() = t("Компьютер сольёт её со своей: новое добавится, у совпавших останется более свежая правка.", "Kompyuter uni o‘ziniki bilan birlashtiradi: yangilari qo‘shiladi, mos kelganlardan yangi tahrir qoladi.", "The computer merges it with its own: new items are added; for matches the newer edit stays.")
    val computerLibraryPushBtn: String get() = t("Отправить на компьютер", "Kompyuterga yuborish", "Send to computer")
    val computerLibraryPushDone: String get() = t("Готово: компьютер слил библиотеку с этого телефона со своей.", "Tayyor: kompyuter shu telefon kutubxonasini o‘zinikiga birlashtirdi.", "Done: the computer merged this phone’s library with its own.")
    val computerLibraryPushFail: String get() = t("Компьютер не принял библиотеку: нет прав, связи или версия старая.", "Kompyuter kutubxonani qabul qilmadi: huquq yoki aloqa yo‘q yoki versiya eski.", "The computer did not accept the library: no rights, no connection or an old version.")
    val computerLibraryDone: String get() = t("Готово: профиль с библиотекой компьютера открыт.", "Tayyor: kompyuter kutubxonasi profili ochildi.", "Done: the computer library profile is open.")
    val computerLibraryFail: String get() = t("Компьютер не отдал библиотеку: нет связи или версия старая.", "Kompyuter kutubxonani bermadi: aloqa yo‘q yoki versiya eski.", "The computer did not hand over its library: no connection or an old version.")
    val capTitle: String get() = t("Экран компьютера", "Kompyuter ekrani", "Computer screen")
    val capStart: String get() = t("Транслировать", "Translyatsiya", "Broadcast")
    val capStop: String get() = t("Остановить", "To‘xtatish", "Stop")
    val capCreate: String get() = t("Создать", "Yaratish", "Create")
    val capLive: String get() = t("в эфире", "efirda", "on air")
    val capHall: String get() = t("здесь зал Deixis", "bu yerda Deixis zali", "Deixis hall is here")
    val capVirtualRemove: String get() = t("Убрать виртуальный экран", "Virtual ekranni olib tashlash", "Remove the virtual screen")
    val capNote: String get() = t("Монитор, окно программы или виртуальный экран компьютера идёт в зал, на экраны в сети и зрителям. Holyrics, PowerPoint и другие программы выводят туда свой «проектор». Показ другого с пульта останавливает трансляцию.", "Kompyuterning monitori, dastur oynasi yoki virtual ekrani zalga, tarmoqdagi ekranlarga va tomoshabinlarga boradi. Holyrics, PowerPoint va boshqa dasturlar u yerga o‘z «proyektor»ini chiqaradi. Pultdan boshqasini ko‘rsatish translyatsiyani to‘xtatadi.", "A monitor, an app window or the computer’s virtual screen goes to the hall, to screens on the network and to viewers. Holyrics, PowerPoint and other apps send their “projector” there. Showing something else from the remote stops the broadcast.")
    val airPlayReceive: String get() = t("Принимать AirPlay", "AirPlay qabul qilish", "Receive AirPlay")
    val airPlayAsk: String get() = t("Устройство Apple просит показать свой экран. Пустить? На iPhone стоит включить «Не беспокоить», чтобы уведомления не попали в зал.", "Apple qurilmasi ekranini ko‘rsatishni so‘ramoqda. Ruxsat berasizmi? iPhone’da bildirishnomalar zalga tushmasligi uchun «Bezovta qilmang» rejimini yoqing.", "An Apple device asks to show its screen. Allow it? Turn on Do Not Disturb on the iPhone so notifications stay out of the hall.")
    val airPlayNote: String get() = t("iPhone, iPad и Mac покажут свой экран здесь через «Повтор экрана», без отдельных программ. Пока приём включён, показать экран может любое устройство Apple в этой сети; показ с пульта заменяет его сразу.", "iPhone, iPad va Mac o‘z ekranini bu yerda «Ekran takrori» orqali ko‘rsatadi, alohida dasturlarsiz. Qabul yoqilgan paytda bu tarmoqdagi istalgan Apple qurilmasi ekranni ko‘rsata oladi; pultdan ko‘rsatish uni darhol almashtiradi.", "iPhone, iPad and Mac show their screen here through Screen Mirroring, with no extra apps. While this is on, any Apple device on this network can show its screen; showing from the remote replaces it at once.")
    val screenUpdates: String get() = t("Обновления экрана", "Ekran yangilanishlari", "Screen updates")
    val screenUpdateNote: String get() = t("Установка идёт, только когда на экране ничего не показывается: окно системы появится на экране зала. На телевизоре его подтверждают пультом телевизора. После обновления экран откроется сам.", "O‘rnatish faqat ekranda hech narsa ko‘rsatilmayotganda boradi: tizim oynasi zal ekranida chiqadi. Televizorda u televizor pulti bilan tasdiqlanadi. Yangilangandan keyin ekran o‘zi ochiladi.", "Installing runs only when nothing is shown: the system window appears on the hall screen. On a TV it is confirmed with the TV remote. After the update the screen opens by itself.")

    // ——— Профили ———

    val profKindChurch: String get() = t("Церковь", "Cherkov", "Church")
    val profKindStudy: String get() = t("Учёба", "O‘qish", "Study")
    val profKindWork: String get() = t("Работа", "Ish", "Work")
    val profKindHome: String get() = t("Дом", "Uy", "Home")
    val profKindOther: String get() = t("Другое", "Boshqa", "Other")
    val mainProfile: String get() = t("Основной", "Asosiy", "Main")
    val profileNoSpace: String get() = t("Не удалось создать профиль: мало места на телефоне", "Profil yaratib bo‘lmadi: telefonda joy kam", "Could not create a profile: the phone is low on space")
    val profileCreateFailed: String get() = t("Не удалось создать профиль", "Profil yaratib bo‘lmadi", "Could not create a profile")
    val profilesNote: String get() = t("У каждого профиля своя библиотека, сетлисты, темы, логотип и вид пульта. Данные профилей не смешиваются. Экраны и Holyrics — общие.", "Har bir profilning o‘z kutubxonasi, ro‘yxatlari, mavzulari, logotipi va pult ko‘rinishi bor. Profillar ma’lumotlari aralashmaydi. Ekranlar va Holyrics — umumiy.", "Each profile has its own library, setlists, themes, logo and remote look. Profile data never mixes. Screens and Holyrics are shared.")
    val openLower: String get() = t("открыт", "ochiq", "open")
    val newProfile: String get() = t("Новый профиль", "Yangi profil", "New profile")
    val profilesHint: String get() = t("Касание — открыть профиль. Удержание — переименовать, сменить цвет или удалить.", "Bosish — profilni ochish. Bosib turish — nomini o‘zgartirish, rangini almashtirish yoki o‘chirish.", "Tap to open a profile. Hold to rename, recolour or delete it.")
    val purpose: String get() = t("Для чего", "Nima uchun", "Purpose")
    val churchProfileNote: String get() = t("С церковным разделом: Библия, песни, пульт Holyrics.", "Cherkov bo‘limi bilan: Bibliya, qo‘shiqlar, Holyrics pulti.", "With the church section: Bible, songs, Holyrics remote.")
    val nonChurchProfileNote: String get() = t("Без церковного раздела — его можно включить в настройках профиля.", "Cherkov bo‘limisiz — uni profil sozlamalarida yoqish mumkin.", "Without the church section; it can be turned on in the profile settings.")
    val color: String get() = t("Цвет", "Rang", "Colour")
    val createOpen: String get() = t("Создать и открыть", "Yaratish va ochish", "Create and open")
    val deleteProfile: String get() = t("Удалить профиль и его данные", "Profil va uning ma’lumotlarini o‘chirish", "Delete the profile and its data")
    val deleteProfileNote: String get() = t("Библиотека, сетлисты, темы и копии этого профиля удалятся с телефона. Другие профили не изменятся.", "Bu profilning kutubxonasi, ro‘yxatlari, mavzulari va nusxalari telefondan o‘chiriladi. Boshqa profillar o‘zgarmaydi.", "This profile’s library, setlists, themes and copies are deleted from the phone. Other profiles do not change.")
    val openProfileNote: String get() = t("Открытый профиль не удаляется: сначала — открыть другой.", "Ochiq profil o‘chirilmaydi: avval boshqasini ochish kerak.", "The open profile cannot be deleted: open another one first.")

    // ——— Отзыв и сбой ———

    val feedback: String get() = t("Отзыв", "Fikr-mulohaza", "Feedback")
    val reportProblem: String get() = t("Сообщить о проблеме", "Muammo haqida xabar berish", "Report a problem")
    val reportProblemSub: String get() = t("Версия и устройство уже в тексте", "Versiya va qurilma matnda bor", "Version and device are already in the text")
    val idea: String get() = t("Идея", "G‘oya", "Idea")
    val ideaSub: String get() = t("Что добавить или сделать удобнее", "Nimani qo‘shish yoki qulayroq qilish", "What to add or make easier")
    val copied: String get() = t("Скопировано", "Nusxalandi", "Copied")
    val feedbackNoteDesktop: String get() = t(
        "Текст с версией программы копируется: вставьте его в письмо, Telegram или любое сообщение автору.",
        "Dastur versiyasi bilan matn nusxalanadi: uni xatga, Telegramga yoki muallifga istalgan xabarga qo‘ying.",
        "The text with the app version is copied: paste it into an email, Telegram or any message to the author.",
    )
    val feedbackNote: String get() = t("Отправка через «Поделиться»: в Telegram, почту или любое приложение. Deixis сам ничего не отправляет.", "«Ulashish» orqali yuborish: Telegram, pochta yoki istalgan ilovaga. Deixis o‘zi hech narsa yubormaydi.", "Sent via “Share”: to Telegram, mail or any app. Deixis sends nothing by itself.")
    val problemSubject: String get() = t("Проблема в Deixis", "Deixis dagi muammo", "A problem in Deixis")
    val problemBody: String get() = t("Что случилось:\n\n\nЧто ожидалось:\n\n\nКак повторить:\n\n\n", "Nima bo‘ldi:\n\n\nNima kutilgan edi:\n\n\nQanday takrorlash mumkin:\n\n\n", "What happened:\n\n\nWhat was expected:\n\n\nHow to reproduce:\n\n\n")
    val ideaSubject: String get() = t("Идея для Deixis", "Deixis uchun g‘oya", "An idea for Deixis")
    val ideaBody: String get() = t("Идея:\n\n\nЗачем она нужна:\n\n\n", "G‘oya:\n\n\nNima uchun kerak:\n\n\n", "Idea:\n\n\nWhy it is needed:\n\n\n")
    val crashed: String get() = t("Deixis закрылся из-за ошибки", "Deixis xato tufayli yopildi", "Deixis closed because of an error")
    val crashBody: String get() = t("Что делалось перед этим:\n\n\n— Отчёт:\n", "Bundan oldin nima qilingan edi:\n\n\n— Hisobot:\n", "What was being done before this:\n\n\n— Report:\n")
    val crashNote: String get() = t("Отчёт уже заполнен: его можно отправить одним касанием.", "Hisobot allaqachon to‘ldirilgan: uni bir bosishda yuborish mumkin.", "The report is already filled in: it can be sent with one tap.")
    val sendReport: String get() = t("Отправить отчёт", "Hisobotni yuborish", "Send the report")

    // ——— Сообщения пульта ———

    val noSpace: String get() = t("Изменения не сохраняются: мало места на телефоне", "O‘zgarishlar saqlanmayapti: telefonda joy kam", "Changes are not being saved: the phone is low on space")
    val restoreAborted: String get() = t("Не удалось сохранить копию текущей библиотеки — восстановление отменено. Мало места на телефоне?", "Joriy kutubxona nusxasini saqlab bo‘lmadi — tiklash bekor qilindi. Telefonda joy kammi?", "Could not save a copy of the current library, so the restore was cancelled. Is the phone low on space?")
    val libRecovered: String get() = t("Файл библиотеки был испорчен: она восстановлена из последней резервной копии", "Kutubxona fayli buzilgan edi: u oxirgi zaxira nusxadan tiklandi", "The library file was damaged: it was restored from the latest backup")
    val wrongPin: String get() = t("Неверный PIN", "PIN noto‘g‘ri", "Wrong PIN")
    val tooMany: String get() = t("Слишком много попыток. Через полминуты — новый PIN с экрана", "Urinishlar juda ko‘p. Yarim daqiqadan keyin — ekrandagi yangi PIN", "Too many attempts. In half a minute, use the new PIN on the screen")
    val oldVersion: String get() = t("Версии Deixis не совпадают: нужно обновить приложения", "Deixis versiyalari mos emas: ilovalarni yangilash kerak", "Deixis versions differ: the apps need updating")
    /** Сертификат экрана не совпал с запомненным (шифрование пульт ↔ экран). */
    fun untrustedScreen(name: String): String = t(
        "«$name»: по этому адресу отвечает другое устройство. Если экран переустановлен — подключение заново по QR-коду с экрана",
        "«$name»: bu manzilda boshqa qurilma javob bermoqda. Ekran qayta o‘rnatilgan bo‘lsa — ekrandagi QR-kod orqali qayta ulanish",
        "“$name”: another device answers at this address. If the screen was reinstalled, connect again with the QR code on the screen",
    )
    val unknownToken: String get() = t("Приёмник не узнал телефон", "Qabul qiluvchi telefonni tanimadi", "The receiver did not recognise the phone")
    val inviteExpired: String get() = t("Приглашение истекло. Нужна новая ссылка от оператора", "Taklif muddati tugadi. Operatordan yangi havola kerak", "The invitation has expired. A new link from the operator is needed")
    val tvNoAnswer: String get() = t("Телевизор не ответил", "Televizor javob bermadi", "The TV did not answer")
    val showFailedLower: String get() = t("не удалось показать", "ko‘rsatib bo‘lmadi", "could not show")
    val themeBgUnavailable: String get() = t("Фон темы недоступен", "Mavzu foni mavjud emas", "The theme background is unavailable")
    val bgFileUnavailable: String get() = t("Файл фона недоступен", "Fon fayli mavjud emas", "The background file is unavailable")
    val computerLoc: String get() = t("компьютере", "kompyuter", "computer")
    val docsNeedPdf: String get() = t("Документы переводит компьютер с Microsoft Office или LibreOffice: нужен файл PDF", "Hujjatlarni Microsoft Office yoki LibreOffice o‘rnatilgan kompyuter o‘giradi: PDF fayl kerak", "Documents are converted by a computer with Microsoft Office or LibreOffice: a PDF file is needed")
    val pptxNeedPdf: String get() = t("Этот экран не переводит презентации: нужен файл PDF или подключённый компьютер", "Bu ekran taqdimotlarni o‘girmaydi: PDF fayl yoki ulangan kompyuter kerak", "This screen does not convert presentations: a PDF file or a connected computer is needed")
    val unsupported: String get() = t("Этот формат не поддерживается", "Bu format qo‘llab-quvvatlanmaydi", "This format is not supported")
    val cantOpenFile: String get() = t("Не удалось открыть файл", "Faylni ochib bo‘lmadi", "Could not open the file")
    val cantAddModule: String get() = t("Не удалось добавить модуль", "Modul qo‘shib bo‘lmadi", "Could not add the module")
    val screenNoAudio: String get() = t("Экран не принимает звук (нужен новый Deixis на экране): картинка идёт без звука", "Ekran ovozni qabul qilmaydi (ekranda yangi Deixis kerak): tasvir ovozsiz boradi", "The screen does not accept sound (it needs a newer Deixis): the picture goes without sound")
    val phoneSoundNA: String get() = t("звук телефона недоступен", "telefon ovozi mavjud emas", "phone sound unavailable")
    val tvNotPicked: String get() = t("Телевизор не выбран", "Televizor tanlanmagan", "No TV selected")
    val phoneNoWifi: String get() = t("Телефон не в сети Wi-Fi", "Telefon Wi-Fi tarmog‘ida emas", "The phone is not on Wi-Fi")
    val dlnaNoScreen: String get() = t("Демонстрация экрана на DLNA-телевизор не идёт: нужен экран Deixis", "DLNA televizorga ekranni ko‘rsatib bo‘lmaydi: Deixis ekrani kerak", "Screen sharing does not work on a DLNA TV: a Deixis screen is needed")

    // ——— Трансляция экрана и служба связи ———

    val noLinkScreen: String get() = t("Нет связи с экраном", "Ekran bilan aloqa yo‘q", "No connection to the screen")
    val noCapturePermission: String get() = t("Нет разрешения на захват экрана", "Ekranni yozib olishga ruxsat yo‘q", "No permission to capture the screen")
    val shareFailed: String get() = t("Не удалось начать трансляцию экрана", "Ekran translyatsiyasini boshlab bo‘lmadi", "Could not start screen sharing")
    val shareChannel: String get() = t("Трансляция экрана", "Ekran translyatsiyasi", "Screen sharing")
    val sharing: String get() = t("Экран транслируется", "Ekran translyatsiya qilinmoqda", "The screen is being shared")
    val sharingSound: String get() = t("Экран и звук телефона — в зале", "Telefon ekrani va ovozi — zalda", "The phone screen and sound are in the hall")
    val sharingNoSound: String get() = t("Всё, что на экране телефона, видно в зале", "Telefon ekranidagi hamma narsa zalda ko‘rinadi", "Everything on the phone screen is visible in the hall")
    val stopAction: String get() = t("Остановить", "To‘xtatish", "Stop")
    val encoderStopped: String get() = t("Трансляция остановилась: кодировщик видео телефона занят или дал сбой", "Translyatsiya to‘xtadi: telefon video kodlovchisi band yoki ishdan chiqdi", "Sharing stopped: the phone video encoder is busy or failed")
    val soundNA: String get() = t("Звук телефона недоступен для трансляции", "Telefon ovozini translyatsiya qilib bo‘lmaydi", "Phone sound is unavailable for sharing")
    val linkChannel: String get() = t("Связь с экранами", "Ekranlar bilan aloqa", "Connection to screens")
    val linkInBackground: String get() = t("Связь держится и в фоне. Отключить — в «Устройствах»", "Aloqa fonda ham saqlanadi. Uzish — «Qurilmalar»da", "The connection stays on in the background. Disconnect under “Devices”")

    // ——— Holyrics ———

    val workMode: String get() = t("Режим работы", "Ish rejimi", "Work mode")
    val holyricsRemote: String get() = t("Пульт Holyrics", "Holyrics pulti", "Holyrics remote")
    val holyricsModeNote: String get() = t("Пульт Holyrics: показ, плейлист и база — в Holyrics на компьютере. Своя библиотека Deixis ждёт в режиме «Deixis».", "Holyrics pulti: ko‘rsatish, pleylist va baza — kompyuterdagi Holyrics da. Deixis ning o‘z kutubxonasi «Deixis» rejimida kutadi.", "Holyrics remote: the show, playlist and database live in Holyrics on the computer. The Deixis library waits in “Deixis” mode.")
    val deixisModeNote: String get() = t("Deixis: своя библиотека, сетлисты и экраны. Песни Holyrics можно перенести в библиотеку в окне Holyrics.", "Deixis: o‘z kutubxonasi, ro‘yxatlari va ekranlari. Holyrics qo‘shiqlarini Holyrics oynasida kutubxonaga ko‘chirish mumkin.", "Deixis: its own library, setlists and screens. Holyrics songs can be moved to the library in the Holyrics window.")
    val holyricsConnectNote: String get() = t("Пульт Holyrics: связь с Holyrics на компьютере — поиском в сети или по QR-коду в Deixis для компьютера.", "Holyrics pulti: kompyuterdagi Holyrics bilan aloqa — tarmoqda qidirish yoki kompyuter uchun Deixis dagi QR-kod orqali.", "Holyrics remote: connect to Holyrics on the computer by searching the network or with the QR code in Deixis for computer.")
    val connectHolyrics: String get() = t("Подключить Holyrics", "Holyrics ni ulash", "Connect Holyrics")
    val holyricsPlaylist: String get() = t("Плейлист Holyrics", "Holyrics pleylisti", "Holyrics playlist")
    val songToPlaylist: String get() = t("Песню в плейлист", "Qo‘shiqni pleylistga", "Song to the playlist")
    val toHolyricsPlaylist: String get() = t("В плейлист Holyrics", "Holyrics pleylistiga", "To the Holyrics playlist")
    val playlistEmpty: String get() = t("Плейлист Holyrics пуст. Плюс — добавить песню из базы Holyrics.", "Holyrics pleylisti bo‘sh. Plyus — Holyrics bazasidan qo‘shiq qo‘shish.", "The Holyrics playlist is empty. Plus adds a song from the Holyrics database.")
    val slidesLoading: String get() = t("Слайды загружаются…", "Slaydlar yuklanmoqda…", "Loading slides…")
    val showInHolyrics: String get() = t("Показать в Holyrics", "Holyrics da ko‘rsatish", "Show in Holyrics")
    val removeFromPlaylist: String get() = t("Убрать из плейлиста", "Pleylistdan olib tashlash", "Remove from playlist")
    val removeFromPlaylistNote: String get() = t("Песня останется в базе Holyrics: убирается только из плейлиста.", "Qo‘shiq Holyrics bazasida qoladi: faqat pleylistdan olib tashlanadi.", "The song stays in the Holyrics database: it leaves the playlist only.")
    val songInHolyricsDb: String get() = t("Песня в базе Holyrics", "Holyrics bazasidagi qo‘shiq", "Song in the Holyrics database")
    val toPlaylist: String get() = t("В плейлист", "Pleylistga", "To playlist")
    val noNewSongs: String get() = t("Новые песни в саму базу Holyrics с телефона не записать: Holyrics разрешает это только с подпиской Holyrics Plan.", "Telefondan Holyrics bazasiga yangi qo‘shiq yozib bo‘lmaydi: Holyrics buni faqat Holyrics Plan obunasi bilan ruxsat beradi.", "New songs cannot be written to the Holyrics database from the phone: Holyrics allows it only with a Holyrics Plan subscription.")
    val f10Black: String get() = t("F10 — чёрный экран", "F10 — qora ekran", "F10 — black screen")
    val f8Wallpaper: String get() = t("F8 — обои", "F8 — fon rasmi", "F8 — wallpaper")
    val f9Empty: String get() = t("F9 — пустой экран", "F9 — bo‘sh ekran", "F9 — empty screen")
    val holyricsMore: String get() = t("Ещё: текст, отсчёт, объявления", "Yana: matn, sanoq, e’lonlar", "More: text, countdown, notices")
    val moreInHolyrics: String get() = t("Ещё в Holyrics", "Holyrics da yana", "More in Holyrics")
    val holyricsDb: String get() = t("База Holyrics", "Holyrics bazasi", "Holyrics database")
    val searchHolyricsDb: String get() = t("Поиск в базе Holyrics", "Holyrics bazasida qidirish", "Search the Holyrics database")
    val allAnnouncements: String get() = t("Все объявления по кругу", "Barcha e’lonlar navbat bilan", "All notices in a loop")
    val noAutoPres: String get() = t("Автопрезентаций нет", "Avtotaqdimotlar yo‘q", "No auto presentations")
    val autoPresSub: String get() = t("с музыкой и сменой слайдов по времени", "musiqa va vaqt bo‘yicha slayd almashinuvi bilan", "with music and timed slide changes")
    val holyricsDbNote: String get() = t("Касание — сразу в Holyrics, с темой из ленты на главном, если она выбрана. Плюс у песни — в плейлист Holyrics. База Holyrics здесь только читается.", "Bosish — darhol Holyrics ga, agar bosh sahifadagi tasmada mavzu tanlangan bo‘lsa, o‘sha mavzu bilan. Qo‘shiqdagi plyus — Holyrics pleylistiga. Holyrics bazasi bu yerda faqat o‘qiladi.", "Tap to send straight to Holyrics, with the theme from the strip on the main screen if one is picked. Plus on a song adds it to the Holyrics playlist. The Holyrics database is read-only here.")
    val holyricsPlaylists: String get() = t("Плейлисты Holyrics", "Holyrics pleylistlari", "Holyrics playlists")
    val noSavedPlaylists: String get() = t("Сохранённых плейлистов нет", "Saqlangan pleylistlar yo‘q", "No saved playlists")
    val openInHolyrics: String get() = t("Открыть в Holyrics", "Holyrics da ochish", "Open in Holyrics")
    val appendToPlaylist: String get() = t("Дописать в текущий плейлист", "Joriy pleylistga qo‘shish", "Append to the current playlist")
    val openReplacesNote: String get() = t("«Открыть» заменит плейлист, который сейчас открыт в Holyrics.", "«Ochish» hozir Holyrics da ochiq pleylistni almashtiradi.", "“Open” replaces the playlist open in Holyrics now.")
    val playlistsNote: String get() = t("Плейлисты сохраняются в самом Holyrics на компьютере.", "Pleylistlar kompyuterdagi Holyrics ning o‘zida saqlanadi.", "Playlists are saved in Holyrics itself on the computer.")
    val eachOwnTheme: String get() = t("у каждой песни и текста своя", "har bir qo‘shiq va matnning o‘zi", "each song and text has its own")
    val themeAsHolyrics: String get() = t("Тема — как задано в Holyrics. Другую выбирают в ленте тем на главном.", "Mavzu — Holyrics da berilganidek. Boshqasi bosh sahifadagi mavzular tasmasida tanlanadi.", "The theme is as set in Holyrics. Another one is picked in the theme strip on the main screen.")
    val quickText: String get() = t("Быстрый текст", "Tez matn", "Quick text")
    val whatToShow: String get() = t("Что показать", "Nimani ko‘rsatish", "What to show")
    val toScreen: String get() = t("На экран", "Ekranga", "To screen")
    val howLong: String get() = t("На сколько", "Qancha vaqtga", "For how long")
    val aboveCountdown: String get() = t("Текст над отсчётом", "Sanoq ustidagi matn", "Text above the countdown")
    val startCountdown: String get() = t("Запустить отсчёт", "Sanoqni boshlash", "Start the countdown")
    val allInLoop: String get() = t("Все по кругу", "Hammasi navbat bilan", "All in a loop")
    val alert: String get() = t("Тревога", "Ogohlantirish", "Alert")
    val alertHint: String get() = t("Строка поверх всего: «Машина у входа»", "Hamma narsa ustidan satr: «Kirishda mashina»", "A line over everything: “Car at the entrance”")
    val stageTimer: String get() = t("Таймер для сцены", "Sahna uchun taymer", "Stage timer")
    val stageTimerNote: String get() = t("Таймер виден на панели для сцены Holyrics, в зале его нет.", "Taymer Holyrics sahna panelida ko‘rinadi, zalda u yo‘q.", "The timer shows on the Holyrics stage panel, not in the hall.")
    val holyricsFavorites: String get() = t("Избранное Holyrics", "Holyrics sevimlilari", "Holyrics favourites")
    val bibleMapNote: String get() = t("Стихи выбираются в Deixis, а показываются в Holyrics — его переводом. Здесь видно, какой перевод Holyrics отвечает каждому модулю Deixis.", "Oyatlar Deixis da tanlanadi, Holyrics da esa uning tarjimasi bilan ko‘rsatiladi. Bu yerda har bir Deixis moduliga Holyrics ning qaysi tarjimasi mos kelishi ko‘rinadi.", "Verses are picked in Deixis and shown in Holyrics with its translation. Here each Deixis module shows its matching Holyrics translation.")
    val modulesToHolyrics: String get() = t("Модули Deixis → Holyrics", "Deixis modullari → Holyrics", "Deixis modules → Holyrics")
    val autoMatchedSuffix: String get() = t(" · подобран", " · tanlangan", " · matched")
    val noSuchInHolyrics: String get() = t("в Holyrics такого перевода нет", "Holyrics da bunday tarjima yo‘q", "Holyrics has no such translation")
    val noModulesInDeixis: String get() = t("В Deixis пока нет модулей Библии", "Deixis da hozircha Bibliya modullari yo‘q", "Deixis has no Bible modules yet")
    val likeHolyrics: String get() = t("Как в Holyrics", "Holyrics dagidek", "As in Holyrics")
    val likeDeixis: String get() = t("Как в Deixis", "Deixis dagidek", "As in Deixis")
    val likeNote: String get() = t("«Как в Holyrics» — переводы из вкладок Библии Holyrics становятся выбранными здесь. «Как в Deixis» — выбранные здесь переводы ставятся во вкладки Holyrics.", "«Holyrics dagidek» — Holyrics Bibliya yorliqlaridagi tarjimalar bu yerda tanlanadi. «Deixis dagidek» — bu yerda tanlangan tarjimalar Holyrics yorliqlariga qo‘yiladi.", "“As in Holyrics” picks the translations from the Holyrics Bible tabs here. “As in Deixis” puts the translations picked here into the Holyrics tabs.")
    val inHolyricsNotDeixis: String get() = t("Есть в Holyrics, нет в Deixis", "Holyrics da bor, Deixis da yo‘q", "In Holyrics, not in Deixis")
    val holyricsModulesNote: String get() = t("Чтобы листать и искать их в Deixis, нужен MyBible-модуль того же перевода: «+» в строке переводов на вкладке «Библия». Holyrics не отдаёт текст своих модулей через API.", "Ularni Deixis da varaqlash va qidirish uchun shu tarjimaning MyBible moduli kerak: «Bibliya» bo‘limidagi tarjimalar qatoridagi «+». Holyrics o‘z modullari matnini API orqali bermaydi.", "To browse and search them in Deixis, a MyBible module of the same translation is needed: “+” in the translation row on the Bible tab. Holyrics does not share its module text through the API.")
    val addModuleToDeixis: String get() = t("Добавить модуль в Deixis", "Deixis ga modul qo‘shish", "Add a module to Deixis")
    val holyricsTranslation: String get() = t("Перевод Holyrics", "Holyrics tarjimasi", "Holyrics translation")
    val autoMatch: String get() = t("Подбирать самому", "Avtomatik tanlash", "Match automatically")
    val autoMatchSub: String get() = t("по сокращению, названию и языку", "qisqartma, nom va til bo‘yicha", "by abbreviation, name and language")
    val connectedLower: String get() = t("подключён", "ulangan", "connected")
    val missingRights: String get() = t("Не хватает прав у токена", "Tokenga ruxsatlar yetishmaydi", "The token lacks permissions")
    val rightsPending: String get() = t("На компьютере Holyrics показал уведомление — там нужно «Разрешить». ", "Kompyuterda Holyrics bildirishnoma ko‘rsatdi — u yerda «Ruxsat berish» kerak. ", "Holyrics showed a notification on the computer: “Allow” is needed there.")
    val rightsManual: String get() = t("В Holyrics: Файл → Настройки → API Server → Управление правами — для этого токена отметить всё. ", "Holyrics da: File → Settings → API Server → Ruxsatlarni boshqarish — bu token uchun hammasini belgilash. ", "In Holyrics: File → Settings → API Server → Manage permissions, and tick everything for this token.")
    val checkAgain: String get() = t("Проверить снова", "Qayta tekshirish", "Check again")
    val qrHowto: String get() = t("Проще всего — QR-код: в Deixis для компьютера рядом с Holyrics — «Holyrics → Телефон по QR», и камеру телефона на код. ", "Eng osoni — QR-kod: Holyrics yonidagi kompyuter uchun Deixis da «Holyrics → Telefon QR orqali», va telefon kamerasini kodga qaratish. ", "The simplest way is the QR code: in Deixis for computer next to Holyrics, “Holyrics → Phone by QR”, then point the phone camera at the code.")
    val manualHowto: String get() = t("Или вручную: в Holyrics «Файл → Настройки → API Server» — доступ по локальной сети, новый токен и права для него.", "Yoki qo‘lda: Holyrics da «File → Settings → API Server» — mahalliy tarmoq orqali kirish, yangi token va unga ruxsatlar.", "Or manually: in Holyrics “File → Settings → API Server”, enable local network access, a new token and its permissions.")
    val searchingHolyrics: String get() = t("Ищем Holyrics в сети…", "Tarmoqda Holyrics qidirilmoqda…", "Looking for Holyrics on the network…")
    val findHolyrics: String get() = t("Найти Holyrics в сети", "Tarmoqda Holyrics ni topish", "Find Holyrics on the network")
    val holyricsNotFound: String get() = t("Holyrics не найден. Нужны API Server и доступ по локальной сети в Holyrics; телефон и компьютер — в одной сети Wi-Fi.", "Holyrics topilmadi. Holyrics da API Server va mahalliy tarmoq orqali kirish kerak; telefon va kompyuter — bitta Wi-Fi tarmog‘ida.", "Holyrics not found. Holyrics needs API Server and local network access; the phone and the computer must be on the same Wi-Fi.")
    val holyricsAddress: String get() = t("Адрес компьютера или ссылка deixis-holyrics://", "Kompyuter manzili yoki deixis-holyrics:// havolasi", "Computer address or a deixis-holyrics:// link")
    val port: String get() = t("Порт", "Port", "Port")
    val token: String get() = t("Токен", "Token", "Token")
    val likeInSong: String get() = t("Как в песне или тексте", "Qo‘shiq yoki matndagidek", "As in the song or text")
    val importAll: String get() = t("Перенести всё в Deixis", "Hammasini Deixis ga ko‘chirish", "Move everything to Deixis")
    val importNote: String get() = t("Песни, тексты, темы и плейлист станут своими в библиотеке Deixis и останутся без Holyrics. Повторный перенос обновит их, а не добавит копии.", "Qo‘shiqlar, matnlar, mavzular va pleylist Deixis kutubxonasiga o‘tadi va Holyrics bo‘lmasa ham qoladi. Qayta ko‘chirish nusxa qo‘shmaydi, ularni yangilaydi.", "Songs, texts, themes and the playlist become part of the Deixis library and stay without Holyrics. Moving again updates them rather than adding copies.")
    val qrForPhone: String get() = t("QR для телефона", "Telefon uchun QR", "QR for a phone")
    val qrNote: String get() = t("Камера второго телефона с Deixis — на этот код. Он даёт управление Holyrics: только для своих.", "Deixis o‘rnatilgan ikkinchi telefon kamerasini shu kodga qaratish. U Holyrics ni boshqarishga imkon beradi: faqat o‘zimizdagilar uchun.", "Point the camera of a second phone with Deixis at this code. It gives control of Holyrics: for trusted people only.")
    val bgPhotoLower: String get() = t("фон-фото", "fon-rasm", "photo bg")
    val nothingInHolyrics: String get() = t("В Holyrics ничего не показано", "Holyrics da hech narsa ko‘rsatilmagan", "Nothing shown in Holyrics")
    val noLinkHolyrics: String get() = t("Нет связи с Holyrics", "Holyrics bilan aloqa yo‘q", "No connection to Holyrics")
    val rightsAsk: String get() = t("Holyrics просит подтвердить права для Deixis: «Разрешить» в уведомлении на компьютере", "Holyrics Deixis uchun ruxsatlarni tasdiqlashni so‘rayapti: kompyuterdagi bildirishnomada «Ruxsat berish»", "Holyrics asks to confirm permissions for Deixis: “Allow” in the notification on the computer")
    val themesPlaylist: String get() = t("Темы и плейлист…", "Mavzular va pleylist…", "Themes and playlist…")
    val importPlaylistSuffix: String get() = t(", плейлист — сетлист «Плейлист Holyrics»", ", pleylist — «Holyrics pleylisti» ro‘yxati", ", the playlist as the “Holyrics playlist” setlist")
    val phoneNoWifiHolyrics: String get() = t("Телефон не в сети Wi-Fi: Holyrics ищется в той же сети", "Telefon Wi-Fi tarmog‘ida emas: Holyrics shu tarmoqda qidiriladi", "The phone is not on Wi-Fi: Holyrics is searched for on the same network")
    val songNotFoundHolyrics: String get() = t("Песня не найдена в Holyrics", "Qo‘shiq Holyrics da topilmadi", "Song not found in Holyrics")
    val textNotFoundHolyrics: String get() = t("Текст не найден в Holyrics", "Matn Holyrics da topilmadi", "Text not found in Holyrics")
    val cantTakeFile: String get() = t("Не удалось взять файл из Holyrics", "Holyrics dan faylni olib bo‘lmadi", "Could not take the file from Holyrics")
    val shownInHolyrics: String get() = t("Показано в Holyrics. На экран Deixis фото и видео Holyrics попадают через Deixis для компьютера рядом с Holyrics", "Holyrics da ko‘rsatildi. Holyrics rasm va videolari Deixis ekraniga Holyrics yonidagi kompyuter uchun Deixis orqali tushadi", "Shown in Holyrics. Holyrics photos and videos reach a Deixis screen through Deixis for computer next to Holyrics")
    val noBookInHolyrics: String get() = t("Этой книги нет в Библии Holyrics", "Bu kitob Holyrics Bibliyasida yo‘q", "This book is not in the Holyrics Bible")
    val noTabsForModules: String get() = t("Для этих модулей в Holyrics нет переводов", "Bu modullar uchun Holyrics da tarjimalar yo‘q", "Holyrics has no translations for these modules")
    val needHolyricsLink: String get() = t("Сначала нужна связь с Holyrics", "Avval Holyrics bilan aloqa kerak", "A connection to Holyrics is needed first")
    val errorLower: String get() = t("ошибка", "xato", "error")

    // ——— Виды элементов ———

    fun kindTitle(k: Kind): String = when (k) {
        Kind.PRESENTATION -> tPres
        Kind.VIDEO -> tVideo
        Kind.PHOTO -> tPhoto
        Kind.FILE -> tFile
        Kind.SONG -> tSong
        Kind.TEXT -> tText
        Kind.BIBLE -> tabBible
        Kind.COUNTDOWN -> tCountdown
    }

    fun kindPlural(k: Kind): String = when (k) {
        Kind.PRESENTATION -> pPres
        Kind.VIDEO -> t("Видео", "Videolar", "Videos")
        Kind.PHOTO -> t("Фото", "Rasmlar", "Photos")
        Kind.FILE -> pFile
        Kind.SONG -> pSong
        Kind.TEXT -> pText
        Kind.BIBLE -> tabBible
        Kind.COUNTDOWN -> pCountdown
    }

    // ——— Единицы ———

    val gb: String get() = t("ГБ", "GB", "GB")
    val mb: String get() = t("МБ", "MB", "MB")

    // ——— Язык: названия языков пишутся на своём языке ———

    /** Варианты в настройках: код (null — как в системе) и подпись. */
    val languages: List<Pair<String?, String>> get() = listOf(null to langSystem, "ru" to "Русский", "uz" to "O‘zbekcha", "en" to "English")

    // ——— Шаблоны: главный экран и библиотека ———

    fun slidesN(n: Int): String = t("$n " + ruPlural(n, "слайд", "слайда", "слайдов"), "$n ta slayd", if (n == 1) "1 slide" else "$n slides")
    fun pagesN(n: Any?): String = t("$n стр.", "$n bet", "$n p.")
    fun slideN(n: Any?): String = t("Слайд $n", "Slayd $n", "Slide $n")
    fun nOfM(n: Any?, m: Any?): String = t("$n из $m", "$n / $m", "$n of $m")
    fun slideNofM(n: Any?, m: Any?): String = t("слайд $n из $m", "slayd $n / $m", "slide $n of $m")
    fun viewersN(n: Any?): String = t("Зрители: $n", "Tomoshabinlar: $n", "Viewers: $n")
    fun themeLive(name: Any?): String = t("Тема «$name» — в зале", "«$name» mavzusi — zalda", "Theme “$name” is live")
    fun liveNow(name: Any?): String = t("Сейчас в зале: $name", "Hozir zalda: $name", "Live now: $name")
    fun previewOf(name: Any?): String = t("Предпросмотр: $name", "Oldindan ko‘rish: $name", "Preview: $name")
    fun sendingAheadN(n: Any?): String = t("Передаются в фоне: $n, в зале ничего не меняется", "Fonda yuborilmoqda: $n, zalda hech narsa o‘zgarmaydi", "Sending in the background: $n; nothing changes in the hall")
    fun themeToItem(name: Any?, title: Any?): String = t("Тема «$name» — «$title»", "«$name» mavzusi — «$title»", "Theme “$name” for “$title”")
    fun themeToSlide(name: Any?, n: Any?): String = t("Тема «$name» — слайду $n", "«$name» mavzusi — $n-slaydga", "Theme “$name” for slide $n")
    fun sendAheadOf(title: Any?): String = t("Отправить «$title» на экраны заранее", "«$title» ni ekranlarga oldindan yuborish", "Send “$title” to the screens in advance")
    fun itemsShort(n: Any?): String = t("$n элем.", "$n ta element", "$n items")
    fun addedItem(name: Any?): String = t("Добавлено: $name", "Qo‘shildi: $name", "Added: $name")
    fun deleteQ(name: Any?): String = t("Удалить «$name»?", "«$name» o‘chirilsinmi?", "Delete “$name”?")
    fun deleteNamed(name: Any?): String = t("Удалить $name", "$name ni o‘chirish", "Delete $name")
    fun largeNote(name: Any?): String = t(
        "«$name» больше 1 ГБ: такой файл долго передавать. Его можно показать через трансляцию экрана: файл откроется в проигрывателе телефона, а в зал пойдёт экран.",
        "«$name» 1 GB dan katta: bunday faylni uzatish uzoq davom etadi. Uni ekran translyatsiyasi orqali ko‘rsatish mumkin: fayl telefon pleyerida ochiladi, zalga esa ekran chiqadi.",
        "“$name” is over 1 GB: such a file takes long to send. It can be shown via screen sharing: the file opens in the phone player and the screen goes to the hall.",
    )
    fun firstNofM(n: Any?, m: Any?): String = t("Показаны первые $n из $m: точнее запрос — меньше лишнего.", "$m tadan dastlabki $n tasi ko‘rsatildi: so‘rov aniqroq bo‘lsa, ortiqchasi kamroq.", "The first $n of $m are shown: a narrower query gives fewer extras.")

    // ——— Шаблоны: сетлисты ———

    fun onMainSet(name: Any?): String = t("На главном: $name", "Bosh sahifada: $name", "On main: $name")
    fun deleteSetNamed(name: Any?): String = t("Удалить сетлист «$name»", "«$name» ro‘yxatini o‘chirish", "Delete setlist “$name”")
    fun setDeleting(name: Any?): String = t("«$name» удаляется. Песни, тексты и файлы из него остаются в библиотеке.", "«$name» o‘chiriladi. Undagi qo‘shiqlar, matnlar va fayllar kutubxonada qoladi.", "“$name” is deleted. Its songs, texts and files stay in the library.")
    fun copyCreatedFor(date: Any?): String = t("Копия создана на $date", "$date uchun nusxa yaratildi", "Copy created for $date")

    // ——— Шаблоны: устройства, профили, служба связи ———

    fun screenNamed(name: Any?): String = t("Экран «$name»", "«$name» ekrani", "Screen “$name”")
    fun pinFor(name: Any?): String = t("PIN — тот, что на экране «$name». Нужен только при первом подключении.", "PIN — «$name» ekranidagisi. U faqat birinchi ulanishda kerak.", "The PIN is the one on “$name”. It is needed only the first time.")
    fun profileNamed(name: Any?): String = t("Профиль «$name»", "«$name» profili", "Profile “$name”")
    fun profileN(n: Any?): String = t("Профиль $n", "Profil $n", "Profile $n")
    fun profilesSub(n: Any?): String = t("Своя библиотека и вид · профилей: $n", "O‘z kutubxonasi va ko‘rinishi · profillar: $n", "Own library and look · profiles: $n")
    fun waitApproval(name: Any?): String = t("PIN верный. Ждём «Разрешить» на экране «$name» или на пульте оператора", "PIN to‘g‘ri. «$name» ekranida yoki operator pultida «Ruxsat berish» kutilmoqda", "PIN accepted. Waiting for “Allow” on “$name” or on the operator’s remote")
    fun wantsScreen(name: Any?, address: Any?): String = t("Просит экран «$name» · $address", "«$name» ekranini so‘ramoqda · $address", "Asks for “$name” · $address")
    fun notApproved(name: Any?): String = t("Экран «$name» не разрешил подключение", "«$name» ekrani ulanishga ruxsat bermadi", "Screen “$name” did not allow the connection")
    fun screenConnected(name: Any?): String = t("Подключён экран «$name»", "«$name» ekrani ulangan", "Screen “$name” connected")
    fun screensConnected(n: Any?): String = t("Подключено экранов: $n", "Ulangan ekranlar: $n", "Screens connected: $n")
    fun connectedTo(name: Any?): String = t("$name: подключено", "$name: ulandi", "$name: connected")
    fun noLinkWith(name: Any?): String = t("Нет связи с «$name»", "«$name» bilan aloqa yo‘q", "No connection to “$name”")
    fun alreadyConnected(name: Any?): String = t("«$name» уже подключён", "«$name» allaqachon ulangan", "“$name” is already connected")

    // ——— Шаблоны: оформление ———

    fun themeNamed(name: Any?): String = t("Тема «$name»", "«$name» mavzusi", "Theme “$name”")
    fun themeSaved(name: Any?): String = t("Тема «$name» сохранена", "«$name» mavzusi saqlandi", "Theme “$name” saved")
    fun copyOf(name: Any?): String = t("$name — копия", "$name — nusxa", "$name — copy")
    fun bgNamed(name: Any?): String = t("Фон: $name", "Fon: $name", "Background: $name")
    fun videoBgNamed(name: Any?): String = t("Видеофон: $name", "Video fon: $name", "Video background: $name")
    fun colorNamed(name: Any?): String = t("Цвет: $name", "Rang: $name", "Colour: $name")
    fun lowerThirdColon(x: Any?): String = t("плашка: $x", "plashka: $x", "banner: $x")

    // ——— Шаблоны: Писание ———

    fun openRef(x: Any?): String = t("Открыть: $x", "Ochish: $x", "Open: $x")
    fun chapterN(n: Any?): String = t("Глава $n", "$n-bob", "Chapter $n")
    fun inHallColon(x: Any?): String = t("В зале: $x", "Zalda: $x", "Live: $x")
    fun selectedColon(x: Any?): String = t("Выбрано: $x", "Tanlandi: $x", "Selected: $x")
    fun inSetColon(x: Any?): String = t("В сетлисте: $x", "Ro‘yxatda: $x", "In setlist: $x")
    fun andMore(n: Any?): String = t("…и ещё $n", "…va yana $n", "…and $n more")
    fun verseLower(n: Any?): String = t("стих $n", "$n-oyat", "verse $n")
    fun versesLower(a: Any?, b: Any?): String = t("стихи $a–$b", "$a–$b-oyatlar", "verses $a–$b")
    fun versesPerSlideN(n: Any?): String = t("по $n ст. на слайде", "slaydda $n oyatdan", "$n verses per slide")
    fun notBible(name: Any?): String = t("«$name» — не перевод Библии. Нужен основной файл модуля, например RST.SQLite3", "«$name» — Bibliya tarjimasi emas. Modulning asosiy fayli kerak, masalan RST.SQLite3", "“$name” is not a Bible translation. The main module file is needed, for example RST.SQLite3")
    fun noBooks(name: Any?): String = t("В «$name» нет книг: это не модуль Библии MyBible", "«$name» da kitoblar yo‘q: bu MyBible Bibliya moduli emas", "“$name” has no books: it is not a MyBible Bible module")
    fun notMyBible(name: Any?): String = t("«$name» не открывается как модуль MyBible", "«$name» MyBible moduli sifatida ochilmaydi", "“$name” does not open as a MyBible module")
    fun translationAdded(name: Any?): String = t("Добавлен перевод «$name»", "«$name» tarjimasi qo‘shildi", "Translation “$name” added")

    // ——— Шаблоны: песни, отсчёт, видео ———

    fun slideLabelN(n: Any?): String = t("Подпись слайда $n", "$n-slayd yorlig‘i", "Label of slide $n")
    fun splitSlideN(n: Any?): String = t("Разделить слайд $n по курсору", "$n-slaydni kursor bo‘yicha bo‘lish", "Split slide $n at the cursor")
    fun mergeSlideN(n: Any?): String = t("Объединить слайд $n с предыдущим", "$n-slaydni oldingisi bilan birlashtirish", "Merge slide $n with the previous one")
    fun minN(n: Any?): String = t("$n мин", "$n daq", "$n min")
    fun untilTime(x: Any?): String = t("До $x", "$x gacha", "Until $x")
    fun videoLiveFrom(x: Any?): String = t("Видео в зале с $x", "Video zalda $x dan", "Video live from $x")

    // ——— Шаблоны: обновления и копии ———

    fun versionAvailable(v: Any?): String = t("Есть версия $v", "$v versiyasi bor", "Version $v is available")
    fun downloadingPct(v: Any?, p: Any?): String = t("Загрузка $v: $p %", "$v yuklanmoqda: $p %", "Downloading $v: $p %")
    fun versionDownloaded(v: Any?): String = t("Версия $v скачана", "$v versiyasi yuklab olindi", "Version $v downloaded")
    fun installingV(v: Any?): String = t("Установка $v…", "$v o‘rnatilmoqda…", "Installing $v…")
    fun downloadInstall(v: Any?): String = t("Скачать и установить $v", "$v ni yuklab olish va o‘rnatish", "Download and install $v")
    fun installV(v: Any?): String = t("Установить $v", "$v ni o‘rnatish", "Install $v")
    fun versionN(v: Any?): String = t("Версия $v", "$v versiyasi", "Version $v")
    fun backupsAuto(n: Any?): String = t("Сами раз в сутки и перед каждым обновлением, хранятся последние $n", "Kuniga bir marta va har bir yangilanishdan oldin o‘zi, oxirgi $n tasi saqlanadi", "Automatically once a day and before every update; the last $n are kept")
    fun itemsSetlists(i: Any?, s: Any?): String = t("материалов $i, сетлистов $s", "materiallar $i, ro‘yxatlar $s", "$i items, $s setlists")
    fun restoreNote(from: Any?, i: Any?, s: Any?): String = t(
        "Библиотека заменится копией «$from»: материалов $i, сетлистов $s. Нынешняя библиотека сначала сохранится копией — её можно будет вернуть.",
        "Kutubxona «$from» nusxasi bilan almashtiriladi: materiallar $i, ro‘yxatlar $s. Hozirgi kutubxona avval nusxa sifatida saqlanadi — uni qaytarish mumkin bo‘ladi.",
        "The library is replaced with the copy “$from”: $i items, $s setlists. The current library is saved as a copy first, so it can be brought back.",
    )
    fun beforeUpdate(v: Any?): String = t("перед обновлением до $v", "$v ga yangilashdan oldin", "before updating to $v")

    // ——— Шаблоны: сообщения пульта ———

    fun libNewer(n: Any?): String = t(
        "Библиотека записана более новой версией Deixis: $n непонятных записей пропущено, всё остальное открыто. Исходный файл сохранён рядом без изменений.",
        "Kutubxona Deixis ning yangiroq versiyasida yozilgan: $n ta tushunarsiz yozuv o‘tkazib yuborildi, qolgani ochildi. Asl fayl yonida o‘zgarishsiz saqlandi.",
        "The library was written by a newer Deixis: $n unknown records were skipped, everything else is open. The original file is kept next to it unchanged.",
    )
    fun themeBgNotSent(msg: Any?): String = t("Фон темы не передан: $msg", "Mavzu foni uzatilmadi: $msg", "The theme background was not sent: $msg")
    fun fileNotSent(name: Any?, msg: Any?): String = t("Файл «$name» не передан: $msg", "«$name» fayli uzatilmadi: $msg", "File “$name” was not sent: $msg")
    fun convertedOn(title: Any?, screen: Any?): String = t("«$title» показывается на «$screen»: другие экраны получают её как PDF", "«$title» «$screen» da ko‘rsatiladi: boshqa ekranlar uni PDF sifatida oladi", "“$title” is shown on “$screen”: other screens get it as a PDF")
    fun convertingPdf(name: Any?): String = t("«$name»: перевод в PDF…", "«$name»: PDF ga o‘girilmoqda…", "“$name”: converting to PDF…")
    fun fileNotFound(name: Any?): String = t("Файл «$name» не найден", "«$name» fayli topilmadi", "File “$name” not found")
    fun fileNotOnPhone(name: Any?): String = t("Файл «$name» не найден на телефоне", "«$name» fayli telefonda topilmadi", "File “$name” is not on the phone")
    fun fileUnavailable(name: Any?): String = t("Файл «$name» недоступен", "«$name» fayli mavjud emas", "File “$name” is unavailable")
    fun transferQueued(title: Any?, screen: Any?): String = t("«$title» → $screen: в очереди", "«$title» → $screen: navbatda", "“$title” → $screen: queued")
    fun transferPreparing(title: Any?, p: Any?): String = t("«$title»: подготовка $p %", "«$title»: tayyorlanmoqda $p %", "“$title”: preparing $p %")
    fun transferSending(title: Any?, screen: Any?, p: Any?, sent: Any?, total: Any?): String =
        t("«$title» → $screen: $p % · $sent из $total", "«$title» → $screen: $p % · $sent / $total", "“$title” → $screen: $p % · $sent of $total")
    fun fromHolyrics(name: Any?): String = t("«$name»: из Holyrics", "«$name»: Holyrics dan", "“$name”: from Holyrics")
    fun noSoundBecause(reason: Any?): String = t("Трансляция без звука: $reason", "Ovozsiz translyatsiya: $reason", "Sharing without sound: $reason")
    fun cantRead(name: Any?): String = t("Не удалось прочитать «$name»", "«$name» ni o‘qib bo‘lmadi", "Could not read “$name”")

    // ——— Шаблоны: Holyrics ———

    fun inHolyricsSlide(n: Any?, m: Any?): String = t("В Holyrics · слайд $n из $m", "Holyrics da · slayd $n / $m", "In Holyrics · slide $n of $m")
    fun toHolyricsNamed(name: Any?): String = t("«$name» — в Holyrics", "«$name» — Holyrics da", "“$name” is in Holyrics")
    fun playsInHolyrics(name: Any?): String = t("«$name» играет в Holyrics", "«$name» Holyrics da ijro etilmoqda", "“$name” is playing in Holyrics")
    fun everyNSec(n: Any?): String = t("каждые $n с", "har $n soniyada", "every $n s")
    fun songsN(n: Any?): String = t("песен $n", "qo‘shiqlar: $n", "songs: $n")
    fun themeForAll(name: Any?): String = t("«$name» — на всё, что показывается", "«$name» — ko‘rsatiladigan hamma narsaga", "“$name” for everything shown")
    fun quickThemeNote(name: Any?): String = t("Текст и отсчёт пойдут с темой «$name» — её выбирают в ленте тем на главном.", "Matn va sanoq «$name» mavzusi bilan chiqadi — u bosh sahifadagi mavzular tasmasida tanlanadi.", "Text and countdown go with the theme “$name”, picked in the theme strip on the main screen.")
    fun inHolyricsLower(name: Any?): String = t("в Holyrics: $name", "Holyrics da: $name", "in Holyrics: $name")
    fun inHolyricsColon(x: Any?): String = t("В Holyrics: $x", "Holyrics da: $x", "In Holyrics: $x")
    fun notAllowedNow(list: Any?): String = t("Сейчас не разрешено: $list.", "Hozir ruxsat yo‘q: $list.", "Not allowed now: $list.")
    fun tokenMissing(n: Any?): String = t(
        "У токена Holyrics не хватает прав ($n). Права добавляются в Holyrics: Файл → Настройки → API Server → Управление правами",
        "Holyrics tokeniga ruxsatlar yetishmaydi ($n). Ruxsatlar Holyrics da qo‘shiladi: File → Settings → API Server → Ruxsatlarni boshqarish",
        "The Holyrics token lacks permissions ($n). Permissions are added in Holyrics: File → Settings → API Server → Manage permissions",
    )
    fun importSongs(n: Any?, m: Any?): String = t("Песни: $n из $m", "Qo‘shiqlar: $n / $m", "Songs: $n of $m")
    fun importTexts(n: Any?, m: Any?): String = t("Тексты: $n из $m", "Matnlar: $n / $m", "Texts: $n of $m")
    fun importDone(songs: Any?, texts: Any?, themes: Any?): String = t("Из Holyrics в Deixis: песен $songs, текстов $texts, тем $themes", "Holyrics dan Deixis ga: qo‘shiqlar $songs, matnlar $texts, mavzular $themes", "From Holyrics to Deixis: $songs songs, $texts texts, $themes themes")
    fun openedInHolyrics(name: Any?): String = t("«$name» открыт в Holyrics", "«$name» Holyrics da ochildi", "“$name” is open in Holyrics")
    fun inHolyricsPlaylist(name: Any?): String = t("«$name» — в плейлисте Holyrics", "«$name» — Holyrics pleylistida", "“$name” is in the Holyrics playlist")
    fun playlistMerged(name: Any?): String = t("«$name» добавлен в плейлист Holyrics", "«$name» Holyrics pleylistiga qo‘shildi", "“$name” added to the Holyrics playlist")
    fun playlistOpened(name: Any?): String = t("В Holyrics открыт плейлист «$name»", "Holyrics da «$name» pleylisti ochildi", "Playlist “$name” is open in Holyrics")
    fun noModulesFor(list: Any?): String = t("Для переводов Holyrics ($list) в Deixis нет модулей: они добавляются в «Переводы Библии»", "Holyrics tarjimalari ($list) uchun Deixis da modullar yo‘q: ular «Bibliya tarjimalari»da qo‘shiladi", "Deixis has no modules for the Holyrics translations ($list): they are added in “Bible translations”")
    fun translationsLikeHolyrics(list: Any?): String = t("Переводы как в Holyrics: $list", "Tarjimalar Holyrics dagidek: $list", "Translations as in Holyrics: $list")

    // ——— Свет (только Deixis Dev) ———

    val tabLight: String get() = t("Свет", "Yorug‘lik", "Light")
    val lightNone: String get() = t("Нет устройств со светом: светильником может стать экран Deixis (компьютер, телефон) версии 0.10.61 и новее, подключённый к пульту; управляет светом только Deixis Dev.", "Yorug‘lik qurilmalari yo‘q: chiroq bo‘lish uchun pultga ulangan Deixis ekrani (kompyuter, telefon) 0.10.61 yoki yangiroq bo‘lishi kerak; yorug‘likni faqat Deixis Dev boshqaradi.", "No devices with light: a Deixis screen (computer, phone) of version 0.10.61 or newer connected to the remote can be a lamp; only Deixis Dev controls the light.")
    val lightUnsupportedHead: String get() = t("Без света", "Yorug‘liksiz", "No light")
    val lightUnsupported: String get() = t("Не отвечает на свет: нужна версия 0.10.61 или новее (ТВ свет не поддерживает)", "Yorug‘likka javob bermayapti: 0.10.61 yoki yangiroq versiya kerak (TV yorug‘likni qo‘llamaydi)", "Does not answer to light: needs version 0.10.61 or newer (TV does not support light)")
    val lightSearching: String get() = t("Поиск устройств…", "Qurilmalar qidirilmoqda…", "Looking for devices…")
    val lightAll: String get() = t("Все сразу", "Hammasi birdan", "All at once")
    val lightAllSub: String get() = t("Управление всеми устройствами", "Barcha qurilmalarni boshqarish", "Controls every device")
    val lightOff: String get() = t("Выключен", "O‘chiq", "Off")
    val lightModes: String get() = t("Режим", "Rejim", "Mode")
    val lightColor: String get() = t("Цвет", "Rang", "Color")
    val lightTemp: String get() = t("Температура", "Harorat", "Temperature")
    val lightBrightness: String get() = t("Яркость", "Yorqinlik", "Brightness")
    val lightSpeed: String get() = t("Скорость", "Tezlik", "Speed")
    val lightLuminaire: String get() = t("Светильник", "Chiroq", "Lamp")
    val lightLuminaireSub: String get() = t("Устройство светит само: после запуска включается сразу, слайды его не гасят", "Qurilma o‘zi yoritadi: ishga tushganda darrov yonadi, slaydlar uni o‘chirmaydi", "The device lights on its own: it turns on at launch and slides do not turn it off")
    val lightNote: String get() = t("Свет не гаснет сам: выключает только переключатель. На устройстве светильника «Назад» дважды открывает обычный экран.", "Yorug‘lik o‘zi o‘chmaydi: faqat almashtirgich o‘chiradi. Chiroq qurilmasida «Orqaga» ikki marta oddiy ekranni ochadi.", "The light never goes out by itself: only the switch turns it off. On a lamp device, Back twice opens the normal screen.")
    fun lightMode(m: app.deixis.core.light.LightMode): String = when (m) {
        app.deixis.core.light.LightMode.COLOR -> t("Цвет", "Rang", "Color")
        app.deixis.core.light.LightMode.WHITE -> t("Белый", "Oq", "White")
        app.deixis.core.light.LightMode.CANDLE -> t("Свеча", "Sham", "Candle")
        app.deixis.core.light.LightMode.SUNSET -> t("Закат", "Quyosh botishi", "Sunset")
        app.deixis.core.light.LightMode.BREATH -> t("Дыхание", "Nafas", "Breathing")
        app.deixis.core.light.LightMode.AURORA -> t("Аврора", "Aurora", "Aurora")
        app.deixis.core.light.LightMode.RAINBOW -> t("Радуга", "Kamalak", "Rainbow")
        app.deixis.core.light.LightMode.SOFT -> t("Мягкая смена", "Yumshoq almashinuv", "Soft shift")
        app.deixis.core.light.LightMode.NIGHT -> t("Ночник", "Tungi chiroq", "Night light")
    }
    fun lightKelvin(n: Int): String = t("$n К", "$n K", "$n K")
    fun lightPercent(n: Int): String = "$n %"
    fun lightDeviceSub(mode: String, pct: Int): String = t("$mode · $pct %", "$mode · $pct %", "$mode · $pct%")
    fun lightControlsFor(name: String): String = t("Управление: $name", "Boshqaruv: $name", "Controls: $name")
    val lightWheelLabel: String get() = t("Цветовой круг: оттенок и насыщенность", "Rang doirasi: tus va to‘yinganlik", "Color wheel: hue and saturation")
    val lightTempLabel: String get() = t("Температура белого", "Oq harorati", "White temperature")
    val backgroundFailure: String get() = t("Сбой в работе пульта: записан в журнал. Показ в зале не затронут", "Pult ishida nosozlik: jurnalga yozildi. Zaldagi namoyish o‘zgarmadi", "A remote error was logged. The show in the hall is not affected")
    fun updatePultFor(name: String): String = t(
        "«$name» новее этого пульта и прислал то, чего он не разбирает. Нужно обновить пульт",
        "«$name» bu pultdan yangi va u tushunmaydigan ma’lumot yubordi. Pultni yangilash kerak",
        "“$name” is newer than this remote and sent something it cannot read. Update the remote",
    )
    /** Ошибка экрана по коду протокола (`error {code, arg}`); неизвестный код — null, тогда показывается текст экрана. */
    fun screenError(code: String, arg: String?): String? = when (code) {
        "missing_file" -> t("На приёмнике нет файла «${arg.orEmpty()}»", "Qabul qiluvchida «${arg.orEmpty()}» fayli yo‘q", "The receiver has no file “${arg.orEmpty()}”")
        "bad_area" -> t("Область показа задана неверно", "Ko‘rsatish hududi noto‘g‘ri berilgan", "The display area is invalid")
        "no_video" -> t("Сейчас не идёт видео", "Hozir video ijro etilmayapti", "No video is playing now")
        "forbidden" -> t("Гостю эта команда недоступна", "Mehmon uchun bu buyruq mavjud emas", "This command is not available to a guest")
        else -> null
    }

    // ——— Подсказка «почему не нашлось» (экран подключения) ———
    val hintNoNet: String get() = t(
        "Нет Wi-Fi. Нужно подключить телефон к сети экрана или включить точку доступа.",
        "Wi-Fi yo‘q. Telefonni ekran tarmog‘iga ulash yoki kirish nuqtasini yoqish kerak.",
        "No Wi-Fi. Connect the phone to the screen’s network or turn on a hotspot.",
    )
    val hintVpn: String get() = t(
        "Включён VPN: он часто прячет устройства в сети. На время подключения VPN лучше отключить.",
        "VPN yoqilgan: u tarmoqdagi qurilmalarni ko‘pincha yashiradi. Ulanish vaqtida VPN ni o‘chirgan ma’qul.",
        "A VPN is on: it often hides devices on the network. Turn the VPN off while connecting.",
    )
    val hintMobile: String get() = t(
        "Включены мобильные данные: если у Wi-Fi нет интернета, телефон может уйти в мобильную сеть. На время подключения мобильные данные лучше отключить.",
        "Mobil internet yoqilgan: Wi-Fi da internet bo‘lmasa, telefon mobil tarmoqqa o‘tib ketishi mumkin. Ulanish vaqtida mobil internetni o‘chirgan ma’qul.",
        "Mobile data is on: if the Wi-Fi has no internet, the phone may switch to mobile. Turn mobile data off while connecting.",
    )
    val hintIsolation: String get() = t(
        "В этой сети устройства не видят друг друга (гостевой Wi-Fi или изоляция клиентов). Нужна основная сеть или точка доступа.",
        "Bu tarmoqda qurilmalar bir-birini ko‘rmaydi (mehmon Wi-Fi yoki mijozlar izolyatsiyasi). Asosiy tarmoq yoki kirish nuqtasi kerak.",
        "Devices on this network cannot see each other (guest Wi-Fi or client isolation). Use the main network or a hotspot.",
    )
    val hintOtherSubnet: String get() = t(
        "Запомненный экран был в другой сети. Телефон должен быть в той же сети, что и экран, либо нужна точка доступа.",
        "Eslab qolingan ekran boshqa tarmoqda edi. Telefon ekran bilan bir tarmoqda bo‘lishi yoki kirish nuqtasi kerak.",
        "The remembered screen was on another network. The phone must be on the screen’s network, or use a hotspot.",
    )

    // Звук трансляции, экран «Куда» и «В браузере экрана».
    val audioOutHead: String get() = t("Звуковой выход", "Audio chiqish", "Audio output")
    val audioOutDefaultSub: String get() = t("Выход, выбранный в системе", "Tizimda tanlangan chiqish", "Output chosen in the system")
    val audioOutNote: String get() = t(
        "Звук трансляции экрана и видео играет на выбранном устройстве: другая колонка, Bluetooth, USB-карта, наушники. Отключили устройство — играет выход по умолчанию. Применяется к следующей трансляции.",
        "Ekran va video translyatsiyasi tovushi tanlangan qurilmada chiqadi: boshqa karnay, Bluetooth, USB-karta, quloqchin. Qurilma uzilsa, standart chiqish ishlaydi. Keyingi translyatsiyadan boshlab qo‘llanadi.",
        "Screen and video broadcast sound plays on the chosen device: another speaker, Bluetooth, USB card, headphones. If the device is unplugged, the default output plays. Applies to the next broadcast.",
    )
    val audioOutDefaultSubScreen: String get() = t("Выход, выбранный в системе экрана", "Ekran tizimida tanlangan chiqish", "Output chosen in the screen’s system")
    val audioOutNoteScreen: String get() = t(
        "Звук трансляции экрана и видео играет на выбранном выходе экрана. Отключили устройство — играет выход по умолчанию.",
        "Ekran va video translyatsiyasi tovushi ekranning tanlangan chiqishida chiqadi. Qurilma uzilsa, standart chiqish ishlaydi.",
        "Screen and video broadcast sound plays on the screen’s chosen output. If the device is unplugged, the default output plays.",
    )
    val mirrorWhere: String get() = t("Куда", "Qayerga", "Where to")
    val mirrorMain: String get() = t("главный", "asosiy", "main")
    val mirrorBrowserHead: String get() = t("В браузере экрана", "Ekran brauzerida", "In the screen’s browser")
    val mirrorBrowserNote: String get() = t(
        "Открыть ссылку в браузере смарт-ТВ или компьютера в этой сети (или навести камеру на QR) — и запустить трансляцию.",
        "Havolani shu tarmoqdagi smart-TV yoki kompyuter brauzerida ochish (yoki kamerani QRga qaratish) va translyatsiyani boshlash.",
        "Open the link in the browser of a smart TV or computer on this network (or point a camera at the QR) and start the broadcast.",
    )
    val soundHall: String get() = t("Звук в зале", "Zaldagi tovush", "Sound in the hall")
    val soundHallSub: String get() = t("Колонки экрана, куда идёт трансляция", "Translyatsiya boradigan ekran karnaylari", "Speakers of the screen being broadcast to")
    val soundPhone: String get() = t("Звук на телефоне", "Telefondagi tovush", "Sound on the phone")
    val soundPhoneSub: String get() = t(
        "Динамик, наушники, Bluetooth или USB-выход — как выбрано в системе телефона; в зал звук не идёт",
        "Dinamik, quloqchin, Bluetooth yoki USB-chiqish — telefon tizimida tanlanganidek; zalga tovush chiqmaydi",
        "Speaker, headphones, Bluetooth or USB output, as chosen in the phone’s system; no sound goes to the hall",
    )

    // Обновление учебника.
    val tbInstallingBook: String get() = t("Установка учебника…", "Darslik o‘rnatilmoqda…", "Installing the textbook…")
    val tbBundledKept: String get() = t("Вшита версия учебника с ответами; она обновляется вместе с новой сборкой", "Javoblari bilan darslik versiyasi o‘rnatilgan; u yangi yig‘ma bilan yangilanadi", "The built-in textbook with answers is installed; it updates with a new build")
    val tbChecking: String get() = t("Проверка версии…", "Versiya tekshirilmoqda…", "Checking the version…")
    fun tbLatest(version: String) = t("Учебник последней версии ($version)", "Darslik so‘nggi versiyada ($version)", "The textbook is up to date ($version)")
    val tbDownloading: String get() = t("Загрузка учебника…", "Darslik yuklanmoqda…", "Downloading the textbook…")
    fun tbDownloaded(mb: Int) = t("Загружено $mb МБ", "Yuklandi: $mb MB", "Downloaded $mb MB")
    val tbInstalling: String get() = t("Установка…", "O‘rnatilmoqda…", "Installing…")
    val tbBadFile: String get() = t("Файл учебника не прошёл проверку", "Darslik fayli tekshiruvdan o‘tmadi", "The textbook file failed verification")
    fun tbUpdated(version: String) = t("Учебник обновлён: версия $version", "Darslik yangilandi: versiya $version", "Textbook updated: version $version")
    fun tbFailed(reason: String?) = t("Не вышло: ${reason ?: "нет связи"}", "Bo‘lmadi: ${reason ?: "aloqa yo‘q"}", "Failed: ${reason ?: "no connection"}")
    val tbNotLoaded: String get() = t("Учебник не загружен", "Darslik yuklanmagan", "Textbook not loaded")
    fun tbVersion(version: String) = t("Версия учебника $version", "Darslik versiyasi $version", "Textbook version $version")
    val tbBusy: String get() = t("Идёт загрузка", "Yuklanmoqda", "Downloading")
    val tbCheckUpdate: String get() = t("Проверить и обновить учебник", "Darslikni tekshirish va yangilash", "Check and update the textbook")

    // Отчёт о проблеме: счётчики без названий и текстов.
    fun reportCounts(items: Int, setlists: Int) = t("материалов $items, сетлистов $setlists", "materiallar: $items, setlistlar: $setlists", "items $items, setlists $setlists")

    // ——— Допуск AirPlay ———
    val airPlayAccess: String get() = t("Допуск AirPlay", "AirPlay ruxsati", "AirPlay access")
    val airPlayAccessAsk: String get() = t("Спрашивать", "So‘rash", "Ask")
    val airPlayAccessOpen: String get() = t("Без вопроса", "So‘roqsiz", "No prompt")
    val airPlayAccessPassword: String get() = t("По паролю", "Parol bilan", "Password")
    val airPlayPassword: String get() = t("Пароль: 4 цифры", "Parol: 4 raqam", "Password: 4 digits")
    fun airPlayAccessNote(mode: String?): String = when (mode) {
        "open" -> t("Любое устройство Apple в этой сети сразу показывает экран, без вопроса и пароля. Только для своей сети, где чужих нет.", "Bu tarmoqdagi istalgan Apple qurilmasi ekranni so‘roqsiz va parolsiz darhol ko‘rsatadi. Faqat begonalar yo‘q o‘z tarmog‘i uchun.", "Any Apple device on this network shows its screen at once, with no prompt or password. Only for your own network with no strangers.")
        "password" -> t("Устройство Apple запрашивает этот пароль; оператора не спрашивают. После смены пароля приём перезапускается.", "Apple qurilmasi shu parolni so‘raydi; operatordan so‘ralmaydi. Parol o‘zgargach qabul qayta ishga tushadi.", "The Apple device asks for this password; the operator is not asked. Receiving restarts after the password changes.")
        else -> t("Каждое новое устройство ждёт ответа «Пустить?» на пульте; до ответа в зал ничего не идёт.", "Har bir yangi qurilma pultdagi «Ruxsat berasizmi?» javobini kutadi; javobgacha zalga hech narsa chiqmaydi.", "Each new device waits for “Allow?” on the remote; nothing reaches the hall until answered.")
    }
}

/** Строки блока «Питание»: свои, чтобы не трогать общий словарь [L]; те же три языка, без «ты» и «вы». */
internal object LPower {
    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) {
        Lang.RU -> ru
        Lang.UZ -> uz
        Lang.EN -> en
    }

    val title get() = t("Питание", "Quvvat", "Power")
    val screenOff get() = t("Погасить", "O‘chirib qo‘yish", "Screen off")
    val lock get() = t("Заблокировать", "Qulflash", "Lock")
    val sleep get() = t("Сон", "Uyqu", "Sleep")
    val shutdown get() = t("Выключить", "O‘chirish", "Shut down")
    val restart get() = t("Перезапустить", "Qayta ishga tushirish", "Restart")
    val wake get() = t("Разбудить", "Uyg‘otish", "Wake")
    val cancel get() = t("Отмена", "Bekor qilish", "Cancel")
    val confirmShutdown get() = t("Выключить устройство? Включить его можно будет только по сети или вручную.", "Qurilma o‘chirilsinmi? Uni faqat tarmoq orqali yoki qo‘lda yoqish mumkin.", "Shut the device down? It can be turned on again only over the network or by hand.")
    val confirmRestart get() = t("Перезапустить устройство? Показ прервётся.", "Qurilma qayta ishga tushirilsinmi? Namoyish to‘xtaydi.", "Restart the device? The show will stop.")
    val sent get() = t("Команда отправлена.", "Buyruq yuborildi.", "Command sent.")
    val failed get() = t("Устройство не приняло команду.", "Qurilma buyruqni qabul qilmadi.", "The device did not accept the command.")
    val wakeSent get() = t("Сигнал пробуждения отправлен.", "Uyg‘otish signali yuborildi.", "Wake signal sent.")
    val note get() = t(
        "Питание устройства по сети. Разбудить можно, если устройство подключено по кабелю и в нём включено «Пробуждение по сети».",
        "Qurilma quvvatini tarmoq orqali boshqarish. Uyg‘otish uchun qurilma kabel bilan ulangan va «Tarmoq orqali uyg‘otish» yoqilgan bo‘lishi kerak.",
        "Remote device power. Waking works if the device is on a cable and Wake-on-LAN is enabled in it.",
    )
    val androidNote get() = t(
        "На Android без прав администратора устройства возможен только сон: подсветка гаснет, дальше устройство засыпает само.",
        "Android’da qurilma administratori huquqlarisiz faqat uyqu mumkin: yoritish o‘chadi, so‘ng qurilma o‘zi uxlaydi.",
        "On Android without device-admin rights only sleep is possible: the backlight goes off and the device then sleeps by itself.",
    )

    fun label(a: PowerAction) = when (a) {
        PowerAction.SCREEN_OFF -> screenOff
        PowerAction.LOCK -> lock
        PowerAction.SLEEP -> sleep
        PowerAction.SHUTDOWN -> shutdown
        PowerAction.RESTART -> restart
        PowerAction.WAKE -> wake
    }
}

/** Строки блока «Глубокая синхронизация»: свои, чтобы не трогать общий словарь [L]; те же три языка. */
internal object LSync {
    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) {
        Lang.RU -> ru
        Lang.UZ -> uz
        Lang.EN -> en
    }

    val title get() = t("Глубокая синхронизация", "Chuqur sinxronlash", "Deep sync")
    val sub get() = t(
        "Устройства с одним ключом сами обмениваются данными в сети. Файлы до 100 МБ — сами, тяжелее — по согласию.",
        "Bir xil kalitli qurilmalar tarmoqda ma'lumot almashadi. 100 MB gacha fayllar o'zi, og'irlari — rozilik bilan.",
        "Devices with the same key exchange data on the network. Files up to 100 MB go on their own, heavier ones need consent.",
    )
    val needKey get() = t(
        "Нужен ключ «Моих устройств»: задать его в настройках доступа.",
        "«Mening qurilmalarim» kaliti kerak: kirish sozlamalarida belgilanadi.",
        "A My Devices key is needed: set it in access settings.",
    )
    val now get() = t("Синхронизация идёт…", "Sinxronlash ketmoqda…", "Syncing…")
    val idle get() = t("Ждёт своих устройств в сети", "Tarmoqdagi o'z qurilmalarini kutmoqda", "Waiting for your devices on the network")
    fun last(time: String, got: Int, sent: Int, failed: Int) = t(
        "Последний обмен в $time: получено $got, отправлено $sent" + if (failed > 0) ", не вышло $failed" else "",
        "So'nggi almashuv $time da: olindi $got, yuborildi $sent" + if (failed > 0) ", bo'lmadi $failed" else "",
        "Last exchange at $time: received $got, sent $sent" + if (failed > 0) ", failed $failed" else "",
    )
    val waiting get() = t("Ждут согласия или места", "Rozilik yoki joy kutmoqda", "Waiting for consent or space")
    val run get() = t("Синхронизировать", "Sinxronlash", "Sync")
    val big get() = t("тяжелее 100 МБ — нужно согласие", "100 MB dan og'ir — rozilik kerak", "over 100 MB — needs consent")
    val noSpace get() = t("на втором устройстве не хватает места", "ikkinchi qurilmada joy yetmaydi", "not enough space on the other device")
    val toThem get() = t("отдать", "yuborish", "send")
    val fromThem get() = t("взять", "olish", "receive")
}

/** Строки «Класса»: русский, узбекский латиницей, английский; без «ты» и «вы». */
internal object CL {
    val showResults get() = t("Вывести результаты на экран", "Natijalarni ekranga chiqarish", "Show results on the screen")
    val wifi get() = t("Wi-Fi для учеников", "O‘quvchilar uchun Wi-Fi", "Wi-Fi for students")
    val wifiName get() = t("Название сети", "Tarmoq nomi", "Network name")
    val wifiPass get() = t("Пароль сети (пусто — без пароля)", "Tarmoq paroli (bo‘sh — parolsiz)", "Network password (empty — open)")
    val wifiNote get() = t("Ученики наводят камеру: телефон подключится к сети. Потом — QR класса выше.", "O‘quvchilar kamerani yo‘naltiradi: telefon tarmoqqa ulanadi. Keyin — yuqoridagi sinf QR.", "Students point the camera: the phone joins the network. Then the class QR above.")
    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) { Lang.RU -> ru; Lang.UZ -> uz; Lang.EN -> en }

    val teacher get() = t("Класс", "Sinf", "Class")
    val open get() = t("Открыть класс", "Sinfni ochish", "Open class")
    val closeClass get() = t("Закрыть класс", "Sinfni yopish", "Close class")
    val code get() = t("Код", "Kod", "Code")
    val address get() = t("Адрес", "Manzil", "Address")
    val openNote get() = t("Ученики входят по адресу и коду. Сеть открыта, пока класс не закрыт.", "O‘quvchilar manzil va kod orqali kiradi. Sinf yopilguncha tarmoq ochiq.", "Students join by address and code. The network stays open until the class is closed.")
    val anticheat get() = t("Античит", "Antichit", "Anti-cheat")
    val shuffleQ get() = t("Свой порядок вопросов у каждого", "Har kimda savollar tartibi o‘zgacha", "Own question order for each student")
    val shuffleO get() = t("Свой порядок вариантов у каждого", "Har kimda variantlar tartibi o‘zgacha", "Own answer order for each student")
    val shuffleNote get() = t("Срок, одноразовый токен и журнал работают всегда. Ученик видит только факт перемешивания.", "Muddat, bir martalik token va jurnal doim ishlaydi. O‘quvchi faqat aralashtirilganini ko‘radi.", "The time limit, one-time token and log always work. Students only see that answers are shuffled.")
    val book get() = t("Учебник для чтения в браузере", "Brauzerda o‘qish uchun darslik", "Textbook to read in the browser")
    val webNote get() = t("iPhone: открыть в Safari адрес класса с /class", "iPhone: Safari’da sinf manzilini /class bilan ochish", "iPhone: open the class address with /class in Safari")
    val lessons get() = t("Выдать урок", "Dars berish", "Give a lesson")
    val noLessons get() = t("Нет уроков для раздачи: в урок нужны вопросы с вариантами или вводом.", "Berish uchun dars yo‘q: darsda variantli yoki kiritiladigan savollar kerak.", "No lessons to give: a lesson needs choice or input questions.")
    val students get() = t("Ученики", "O‘quvchilar", "Students")
    val noStudents get() = t("Пока никого", "Hozircha hech kim yo‘q", "Nobody yet")
    val endTask get() = t("Закончить задание", "Topshiriqni tugatish", "End task")
    val journal get() = t("Журнал", "Jurnal", "Log")
    val noEvents get() = t("Событий нет", "Voqealar yo‘q", "No events")
    val average get() = t("Средний результат", "O‘rtacha natija", "Average result")
    fun finished(n: Int, of: Int) = t("Закончили: $n из $of", "Tugatdi: $n / $of", "Finished: $n of $of")
    fun attempts(n: Int) = t("попыток: $n", "urinish: $n", "attempts: $n")
    fun leftApp(n: Int) = t("выходов из приложения: $n", "ilovadan chiqish: $n", "left the app: $n")
    val flagged get() = t("Стоит взглянуть в журнал", "Jurnalga qarash kerak", "Worth a look in the log")
    fun event(e: ClassEvent): String = when (e.kind) {
        ClassEventKind.JOINED -> t("вошёл", "kirdi", "joined")
        ClassEventKind.REJOINED -> t("вошёл заново: новая попытка", "qayta kirdi: yangi urinish", "re-entered: new attempt")
        ClassEventKind.RESUMED -> t("вернулся, попытка продолжена", "qaytdi, urinish davom etdi", "came back, attempt resumed")
        ClassEventKind.NAME_TAKEN -> t("пытался занять чужое имя", "birovning ismini olmoqchi bo‘ldi", "tried to take another name")
        ClassEventKind.RENAME_IGNORED -> t("пытался сменить имя", "ismini almashtirmoqchi bo‘ldi", "tried to change the name")
        ClassEventKind.BAD_CODE -> t("неверный код", "noto‘g‘ri kod", "wrong code")
        ClassEventKind.TASK_ASSIGNED -> t("задание выдано", "topshiriq berildi", "task given")
        ClassEventKind.QUESTION_ISSUED -> t("вопрос ${e.questionIndex + 1} показан", "${e.questionIndex + 1}-savol ko‘rsatildi", "question ${e.questionIndex + 1} shown")
        ClassEventKind.ANSWERED -> t("ответил на ${e.questionIndex + 1} (${e.detail})", "${e.questionIndex + 1}-savolga javob berdi (${e.detail})", "answered ${e.questionIndex + 1} (${e.detail})")
        ClassEventKind.TIMEOUT -> t("не успел на ${e.questionIndex + 1}", "${e.questionIndex + 1}-savolga ulgurmadi", "ran out of time on ${e.questionIndex + 1}")
        ClassEventKind.LATE_ANSWER -> t("ответ после срока на ${e.questionIndex + 1}", "${e.questionIndex + 1}-savolga muddatdan keyin javob", "late answer on ${e.questionIndex + 1}")
        ClassEventKind.STALE_TOKEN -> t("ответ со старым токеном", "eski tokenli javob", "answer with a stale token")
        ClassEventKind.BAD_ANSWER -> t("неверный формат ответа", "javob formati noto‘g‘ri", "malformed answer")
        ClassEventKind.LEFT_APP -> if (e.duringQuestion) t("вышел из приложения во время вопроса", "savol vaqtida ilovadan chiqdi", "left the app during a question") else t("вышел из приложения", "ilovadan chiqdi", "left the app")
        ClassEventKind.RETURNED -> t("вернулся в приложение", "ilovaga qaytdi", "returned to the app")
        ClassEventKind.ABANDONED -> t("попытка закрыта", "urinish yopildi", "attempt closed")
        ClassEventKind.RENAMED -> t("учитель сменил ник (было: ${e.detail})", "o‘qituvchi nikni almashtirdi (avval: ${e.detail})", "teacher changed the nick (was: ${e.detail})")
        ClassEventKind.KICKED -> if (e.detail.isEmpty()) t("исключён из класса", "sinfdan chiqarildi", "removed from the class") else t("вход закрыт: исключён", "kirish yopiq: chiqarilgan", "entry refused: removed")
        ClassEventKind.ALLOWED -> t("вход снова открыт", "kirish yana ochildi", "entry reopened")
        ClassEventKind.NAMES_LOCKED -> if (e.detail == "true") t("смена ников закрыта", "nikni almashtirish yopildi", "nick changes locked") else t("смена ников открыта", "nikni almashtirish ochildi", "nick changes unlocked")
    }

    val nickByTeacher get() = t("ник задан учителем", "nikni o‘qituvchi bergan", "nick set by teacher")
    val nick get() = t("Ник", "Nik", "Nick")
    val save get() = t("Сохранить", "Saqlash", "Save")
    val kick get() = t("Исключить", "Chiqarish", "Remove")
    val allow get() = t("Вернуть", "Qaytarish", "Allow back")
    val kickedMark get() = t("исключён", "chiqarilgan", "removed")
    val lockNames get() = t("Закрыть смену ников ученикам", "O‘quvchilarga nikni almashtirishni yopish", "Lock nick changes for students")
    val unlockNames get() = t("Открыть смену ников ученикам", "O‘quvchilarga nikni almashtirishni ochish", "Unlock nick changes for students")
    val nickRejected get() = t("Ник: от 1 до 24 знаков, без управляющих", "Nik: 1–24 belgi, boshqaruv belgilarisiz", "Nick: 1 to 24 characters, no control characters")
    val kickedJoin get() = t("Учитель закрыл вход с этого устройства", "O‘qituvchi bu qurilmadan kirishni yopgan", "The teacher closed entry from this device")
    val removedNow get() = t("Исключён из класса", "Sinfdan chiqarildi", "Removed from the class")

    val join get() = t("Войти в класс", "Sinfga kirish", "Join class")
    val name get() = t("Имя", "Ism", "Name")
    val addressHint get() = t("Адрес учителя", "O‘qituvchi manzili", "Teacher address")
    val found get() = t("Найдено в сети", "Tarmoqda topildi", "Found on the network")
    val wrongCode get() = t("Неверный код", "Noto‘g‘ri kod", "Wrong code")
    val locked get() = t("Слишком много попыток. Подождать минуту.", "Urinishlar juda ko‘p. Bir daqiqa kutish kerak.", "Too many tries. Wait a minute.")
    val nameTaken get() = t("Такое имя уже занято", "Bu ism band", "That name is taken")
    val full get() = t("Класс заполнен", "Sinf to‘la", "The class is full")
    val closed get() = t("Класс закрыт", "Sinf yopilgan", "The class is closed")
    val noNet get() = t("Нет связи с учителем", "O‘qituvchi bilan aloqa yo‘q", "No connection to the teacher")
    val waiting get() = t("Ждём задание от учителя", "O‘qituvchidan topshiriq kutilmoqda", "Waiting for the teacher")
    val send get() = t("Ответить", "Javob berish", "Answer")
    val nextQ get() = t("Дальше", "Keyingisi", "Next")
    val right get() = t("Верно", "To‘g‘ri", "Correct")
    val wrong get() = t("Неверно", "Noto‘g‘ri", "Incorrect")
    val late get() = t("Время вышло", "Vaqt tugadi", "Time is up")
    val stale get() = t("Ответ не принят", "Javob qabul qilinmadi", "Answer not accepted")
    val answerHidden get() = t("Ответ принят", "Javob qabul qilindi", "Answer accepted")
    val typeAnswer get() = t("Ответ", "Javob", "Answer")
    val fillHint get() = t("Слова по порядку, через запятую", "So‘zlar tartibda, vergul bilan", "Words in order, comma-separated")
    val matchHint get() = t("Каждой букве — цифра: A1, B2…", "Har bir harfga raqam: A1, B2…", "A letter for each number: A1, B2…")
    val orderHint get() = t("Порядок: нажимать варианты по очереди", "Tartib: variantlarni navbat bilan bosish", "Order: tap the options in turn")
    fun attemptLabel(n: Int) = t("Попытка $n", "$n-urinish", "Attempt $n")
    fun question(i: Int, n: Int) = t("Вопрос ${i + 1} из $n", "${i + 1}-savol, jami $n", "Question ${i + 1} of $n")
    fun seconds(ms: Long) = t("${(ms + 999) / 1000} с", "${(ms + 999) / 1000} s", "${(ms + 999) / 1000} s")
    fun result(percent: Int, earned: Int, max: Int) = t("Результат: $percent % ($earned из $max)", "Natija: $percent % ($earned / $max)", "Result: $percent % ($earned of $max)")
    val passed get() = t("Зачтено", "Qabul qilindi", "Passed")
    val failed get() = t("Не зачтено", "Qabul qilinmadi", "Not passed")
    fun attemptsLeft(n: Int) = t("Осталось попыток: $n", "Qolgan urinishlar: $n", "Attempts left: $n")
    val rejoin get() = t("Пройти заново", "Qayta o‘tish", "Try again")
    val leave get() = t("Выйти", "Chiqish", "Leave")
}

/** Строки QR на экране: русский, узбекский латиницей, английский; без «ты» и «вы». */
internal object QL {
    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) { Lang.RU -> ru; Lang.UZ -> uz; Lang.EN -> en }

    val head get() = t("QR на экране", "Ekranda QR", "QR on screen")
    val note get() = t(
        "Для тех, у кого нет приложения, например на iPhone: камера открывает веб-версию. До $QR_MAX кодов рядом; в зал уходят только открытые адреса.",
        "Ilovasi yo‘qlar uchun, masalan iPhone: kamera veb-versiyani ochadi. Yonma-yon $QR_MAX tagacha kod; zalga faqat ochiq manzillar chiqadi.",
        "For people without the app, such as iPhone users: the camera opens the web version. Up to $QR_MAX codes side by side; only public addresses reach the hall.",
    )
    fun title(k: QrKind) = when (k) {
        QrKind.CLASS -> t("Войти в класс", "Sinfga kirish", "Join the class")
        QrKind.WATCH -> t("Смотреть трансляцию", "Translyatsiyani ko‘rish", "Watch the broadcast")
        QrKind.BOOK -> t("Открыть учебник", "Darslikni ochish", "Open the textbook")
        QrKind.CUSTOM -> t("Свой текст или ссылка", "O‘z matni yoki havolasi", "Own text or link")
    }
    /** Подпись под QR по умолчанию — из вида. */
    fun caption(k: QrKind) = when (k) {
        QrKind.CLASS -> t("Войти в класс", "Sinfga kirish", "Join the class")
        QrKind.WATCH -> t("Смотреть трансляцию", "Translyatsiyani ko‘rish", "Watch the broadcast")
        QrKind.BOOK -> t("Открыть учебник", "Darslikni ochish", "Open the textbook")
        QrKind.CUSTOM -> ""
    }
    val classCode get() = t("Код класса (по желанию)", "Sinf kodi (ixtiyoriy)", "Class code (optional)")
    val customHint get() = t("Текст или ссылка", "Matn yoki havola", "Text or link")
    val captionHint get() = t("Подпись под QR", "QR ostidagi yozuv", "Caption under the QR")
    val sizeLabel get() = t("Размер", "O‘lcham", "Size")
    val fullScreen get() = t("Весь экран", "To‘liq ekran", "Full screen")
    val center get() = t("По центру", "Markazda", "Center")
    val noAddress get() = t("Нет адреса экрана в сети: QR построить не из чего", "Ekranning tarmoq manzili yo‘q: QR yasab bo‘lmaydi", "The screen has no network address: nothing to encode")
    val needText get() = t("Нужен текст или ссылка", "Matn yoki havola kerak", "Text or a link is needed")
    val tooMany get() = t("Рядом не больше $QR_MAX кодов: сначала убрать один", "Yonma-yon $QR_MAX tadan ko‘p kod bo‘lmaydi: avval bittasini olib tashlang", "No more than $QR_MAX codes at once: remove one first")
    val tooLong get() = t("Текст слишком длинный для QR", "Matn QR uchun juda uzun", "The text is too long for a QR")
    val removeAll get() = t("Убрать все QR", "Barcha QRlarni olib tashlash", "Remove all QR codes")

    val teacherHead get() = t("Вход учителя", "O‘qituvchi kirishi", "Teacher sign-in")
    val teacherNote get() = t(
        "Секретный QR: даёт вход администратором с другого устройства. Одноразовый, действует 5 минут, в зал не выводится никогда; показывать только на этом пульте.",
        "Maxfiy QR: boshqa qurilmadan administrator sifatida kirish. Bir martalik, 5 daqiqa amal qiladi, zalga hech qachon chiqarilmaydi; faqat shu pultda ko‘rsatiladi.",
        "Secret QR: signs in as administrator from another device. Single-use, valid for 5 minutes, never sent to the hall; show it only on this remote.",
    )
    val teacherShow get() = t("Показать код входа", "Kirish kodini ko‘rsatish", "Show sign-in code")
    val teacherBig get() = t("Показать на экране оператора", "Operator ekranida ko‘rsatish", "Show on the operator screen")
    val teacherSmall get() = t("Свернуть", "Yig‘ish", "Collapse")
    val teacherRefresh get() = t("Обновить", "Yangilash", "Refresh")
    val teacherHide get() = t("Скрыть", "Yashirish", "Hide")
    val teacherFail get() = t("Экран не выдал код: нужны права администратора и свежая версия экрана", "Ekran kod bermadi: administrator huquqi va ekranning yangi versiyasi kerak", "The screen did not issue a code: administrator rights and a recent screen version are needed")
    val teacherExpired get() = t("Срок кода вышел. Обновить — и показать новый.", "Kod muddati tugadi. Yangilang — yangisini ko‘rsating.", "The code has expired. Refresh to get a new one.")
    fun teacherLeft(minutes: Int) = t("Ещё около $minutes мин; после входа код гаснет", "Yana taxminan $minutes daq; kirgandan keyin kod o‘chadi", "About $minutes min left; the code stops working after one sign-in")
}

/** Строки приглашения докладчика: русский, узбекский латиницей, английский; без «ты» и «вы». */
internal object GL {
    private fun t(ru: String, uz: String, en: String): String = when (I18n.lang) { Lang.RU -> ru; Lang.UZ -> uz; Lang.EN -> en }

    val head get() = t("Приглашённый докладчик", "Taklif etilgan ma’ruzachi", "Guest speaker")
    val note get() = t(
        "QR для докладчика: он показывает и присылает файлы, но не управляет залом и настройками. Одноразовый, в зал не выводится; показывать только на этом пульте.",
        "Ma’ruzachi uchun QR: u fayllarni ko‘rsatadi va yuboradi, lekin zal va sozlamalarni boshqarmaydi. Bir martalik, zalga chiqarilmaydi; faqat shu pultda ko‘rsatiladi.",
        "QR for a speaker: shows and sends files but does not control the hall or settings. Single-use, never sent to the hall; show it only on this remote.",
    )
    val show get() = t("Пригласить докладчика", "Ma’ruzachini taklif qilish", "Invite a speaker")
    val revoke get() = t("Отозвать", "Bekor qilish", "Revoke")
    val hide get() = t("Скрыть", "Yashirish", "Hide")
    val revoked get() = t("Приглашения отозваны", "Takliflar bekor qilindi", "Invitations revoked")
    val revokeFail get() = t("Не удалось отозвать приглашения", "Takliflarni bekor qilib bo‘lmadi", "Could not revoke the invitations")
    val fail get() = t("Экран не выдал приглашение: нужны права администратора и свежая версия экрана", "Ekran taklif bermadi: administrator huquqi va ekranning yangi versiyasi kerak", "The screen did not issue an invitation: administrator rights and a recent screen version are needed")
    val expired get() = t("Срок приглашения вышел. Создать новое.", "Taklif muddati tugadi. Yangisini yarating.", "The invitation has expired. Create a new one.")
    fun hours(n: Int) = t("$n ч", "$n soat", "$n h")
    fun left(minutes: Int) = t("Ещё около $minutes мин; после входа приглашение гаснет", "Yana taxminan $minutes daq; kirgandan keyin taklif o‘chadi", "About $minutes min left; the invitation stops working after one sign-in")
}
