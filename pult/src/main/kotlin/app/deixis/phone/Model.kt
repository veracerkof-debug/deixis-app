package app.deixis.phone

import app.deixis.core.Overlays
import app.deixis.core.LogoStyle
import app.deixis.core.DeixisJson
import app.deixis.core.FileRef
import app.deixis.core.ScriptureContent
import app.deixis.core.ScriptureOptions
import app.deixis.core.TextStyle
import kotlinx.serialization.Serializable
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Вид элемента библиотеки: от него зависят значок, раздел и то, как элемент показывается. */
@Serializable
enum class Kind {
    PRESENTATION, VIDEO, PHOTO, FILE, SONG, TEXT, BIBLE, COUNTDOWN;

    /** Название вида на языке пульта. */
    val title: String get() = L.kindTitle(this)
    val plural: String get() = L.kindPlural(this)
}

/**
 * Обратный отсчёт в библиотеке: длительность или «до времени», подпись, формат, доли секунды, что после нуля,
 * шрифт, размер, цвет, положение. Фон и тень — от темы оформления, как у текста.
 */
@Serializable
data class CountdownSpec(
    val durationMs: Long = 5 * 60_000L,
    /** «18:30» — до этого времени (ближайшего: сегодня или завтра); null — длительность. */
    val until: String? = null,
    val label: String? = L.untilStart,
    val labelPosition: app.deixis.core.LabelPosition = app.deixis.core.LabelPosition.ABOVE,
    val format: app.deixis.core.CountdownFormat = app.deixis.core.CountdownFormat.AUTO,
    val decimals: Int = 0,
    val afterZero: app.deixis.core.AfterZero = app.deixis.core.AfterZero.HOLD,
    val font: String = "sans",
    val sizePercent: Float = 34f,
    /** Цвет цифр; null — цвет темы. */
    val color: Long? = null,
    val valign: app.deixis.core.VAlign = app.deixis.core.VAlign.MIDDLE,
) {
    /** Сколько отсчитывать, начиная с [now]. */
    fun startMs(now: java.time.LocalDateTime = java.time.LocalDateTime.now()): Long {
        val t = until?.let { runCatching { java.time.LocalTime.parse(it) }.getOrNull() } ?: return durationMs
        var at = now.toLocalDate().atTime(t)
        if (!at.isAfter(now)) at = at.plusDays(1)
        return java.time.Duration.between(now, at).toMillis()
    }

    val title: String
        get() = until?.let { L.untilTime(it) } ?: app.deixis.core.formatCountdown(durationMs, app.deixis.core.CountdownFormat.AUTO)
}

/** Место Писания, сохранённое в библиотеке: книга, глава, стихи и переводы. */
@Serializable
data class BiblePick(
    val book: Int,
    val chapter: Int,
    val from: Int,
    val to: Int,
    val modules: List<String>,
    val options: ScriptureOptions = ScriptureOptions(),
)

/**
 * Элемент библиотеки. Файлы не копируются: хранится ссылка на файл телефона с постоянным доступом.
 * Песни и тексты хранят слайды сами.
 */
@Serializable
data class LibItem(
    val id: String,
    val kind: Kind,
    val title: String,
    val slides: List<String> = emptyList(),
    val labels: List<String?> = emptyList(),
    val uri: String? = null,
    val mime: String? = null,
    val size: Long = 0,
    /** Страницы PDF (у презентаций и документов — после перевода на компьютере). */
    val pages: Int = 0,
    val durationMs: Long = 0,
    val bible: BiblePick? = null,
    /** Оформление, пришедшее с элементом (например тема Holyrics). */
    val style: TextStyle? = null,
    val created: Long = System.currentTimeMillis(),
    /** Последняя правка (мс): по ней при слиянии устройств побеждает более свежая. 0 — не правился после появления поля. */
    val modified: Long = 0,
    /** Видео: как ложится на экран и чем заполнены поля. */
    val videoFit: app.deixis.core.VideoFit = app.deixis.core.VideoFit.FIT,
    val videoBackdrop: app.deixis.core.VideoBackdrop = app.deixis.core.VideoBackdrop.BLACK,
    /** Обратный отсчёт. */
    val countdown: CountdownSpec? = null,
    /** Из демо-набора первого запуска: убирается одной кнопкой в настройках. */
    val demo: Boolean = false,
)

/** Сетлист: план показа на дату — пара, лекция, служение. */
@Serializable
data class Setlist(val id: String, val title: String, val date: String, val items: List<String> = emptyList()) {
    val day: LocalDate get() = runCatching { LocalDate.parse(date) }.getOrDefault(LocalDate.now())
    val past: Boolean get() = day.isBefore(LocalDate.now())
    val dateText: String get() = day.format(DateTimeFormatter.ofPattern("d MMMM", I18n.locale))
}

/** Настройки приложения из шторки «Настройки». */
@Serializable
data class AppSettings(
    val theme: String = "light",
    val alwaysPreview: Boolean = false,
    /**
     * Тёмная тема пульта, пока идёт показ. По умолчанию выключено: тема не меняется сама при подключении.
     * Прежнее поле `darkLive` (включено по умолчанию) больше не читается — у всех тема остаётся своей.
     */
    val darkDuringShow: Boolean = false,
    val clicker: Boolean = true,
    /** Клавиши компьютера: действие → сочетания через запятую (переназначения; см. [Hotkeys]). */
    val keys: Map<String, String> = emptyMap(),
    /** Область показа каждого экрана зала (по id цели): картинка помещается в дверной проём, участок стены. */
    val areas: Map<String, app.deixis.core.ProjectionArea> = emptyMap(),
    /** Мышь на компьютере: двойной щелчок («live» — в зал, «preview» — в предпросмотр) и средняя кнопка («black», «next», «none»). */
    val mouseDouble: String = "live",
    val mouseMiddle: String = "black",
    /** Ширина плитки слайда в сетке на компьютере, dp (Ctrl + колесо). */
    val deskTile: Int = 210,
    /** Вид слайдов: «list» — списком, «big» — крупные плитки, «small» — мелкие, «auto» — как раньше (текст строками, остальное плитками). */
    val slideView: String = "auto",
    val volumeKeys: Boolean = false,
    val caps: Boolean = false,
    val church: Boolean = false,
    /** Режим волонтёра: прячет данные, помощника и подключения. */
    val volunteer: Boolean = false,
    /** Вид заставки «Логотип»: ΔΕΙΞΙΣ, большая Δ, δεῖξις или Deixis. */
    val logo: LogoStyle = LogoStyle.WORDMARK,
    /** Своя картинка на «Логотипе» вместо знака (логотип церкви, школы); файл — в localFiles. */
    val logoImage: app.deixis.core.FileRef? = null,
    /** Панель тем на главном: спрятана в значок, узкая полоса или на всё место под окнами. */
    val themePanel: ThemePanel = ThemePanel.STRIP,
    /** Режим работы: своя база Deixis или пульт Holyrics (его база на компьютере). Выбирается в «Устройствах». */
    val workMode: WorkMode = WorkMode.DEIXIS,
    /** Трансляция экрана со звуком приложений телефона (Android 10+). */
    val shareSound: Boolean = true,
    /** Звук трансляции остаётся на телефоне (динамик, Bluetooth, наушники, USB — как выбрано в системе) и в зал не идёт. */
    val soundOnPhone: Boolean = false,
    /** Свои имена и значки устройств (id цели): модели бывают похожими, а подключений много. */
    val deviceNames: Map<String, String> = emptyMap(),
    val deviceIcons: Map<String, String> = emptyMap(),
    /** Режим обучения: вкладка «Уроки», книги и живые викторины. Выключается в настройках — тогда этого в программе нет. */
    val education: Boolean = false,
    /** Первая регистрация пройдена (или отложена). Имя, никнейм и имя устройства; внутренний ID нужен для синхронизации устройств одного человека. */
    val registered: Boolean = false,
    /** Роль в версии Education: учитель (администратор) или ученик (пользователь). */
    val role: UserRole = UserRole.TEACHER,
    /** Общий ключ «моих устройств»: устройства с одним ключом входят друг в друга без PIN. Пусто — не используется. */
    val ecosystemKey: String = "",
    /** Глубокая синхронизация между своими устройствами с одним ключом (включается оператором, нужен [ecosystemKey]). */
    val deepSync: Boolean = false,
    val ownerName: String = "",
    val nickname: String = "",
    val deviceLabel: String = "",
    val deviceUid: String = "",
    /** Тёмные страницы книги (по умолчанию светлые — «бумага» для класса). */
    val bookDark: Boolean = false,
    /** Светлая тема страниц книги: чистый белый вместо бумаги. */
    val bookWhite: Boolean = false,
    /** Масштаб текста учебника-сайта, % (70–220). */
    val bookZoom: Int = 100,
    /** Слабые экраны (id цели): живые фоны идут на них готовым видео, а не рисуются на месте. */
    val weakScreens: Set<String> = emptySet(),
    /** Язык пульта: «ru», «uz», «en»; null — как в системе. */
    val lang: String? = null,
)

/**
 * DEIXIS — своя библиотека, сетлисты и экраны Deixis. HOLYRICS — пульт Holyrics: главный экран, библиотека
 * и сетлисты — его плейлист, база и сохранённые плейлисты на компьютере; показ идёт в самом Holyrics.
 */
enum class WorkMode { DEIXIS, HOLYRICS }

enum class ThemePanel { HIDDEN, STRIP, FULL }

/** Перевод презентации или документа на компьютере: PDF лежит на том приёмнике, который его сделал. */
@Serializable
data class Conversion(val output: String, val pdf: FileRef, val pages: Int)

@Serializable
data class StoreData(
    val items: List<LibItem> = emptyList(),
    val setlists: List<Setlist> = emptyList(),
    val active: String? = null,
    val recent: List<String> = emptyList(),
    /** Оформление: «all» — всегда, «set:<id>», «item:<id>», «slide:<id>:<n>». */
    val styles: Map<String, TextStyle> = emptyMap(),
    val settings: AppSettings = AppSettings(),
    /** Хэш файла элемента (считается один раз) и переводы презентаций. */
    val hashes: Map<String, FileRef> = emptyMap(),
    val conversions: Map<String, Conversion> = emptyMap(),
    /** Свои темы оформления (встроенные — в коде). */
    val themes: List<Theme> = emptyList(),
    /** Файлы телефона по хэшу: фоновые картинки тем. */
    val localFiles: Map<String, String> = emptyMap(),
    /** Демо-материалы добавлены (один раз, при первом запуске). */
    val demoSeeded: Boolean = false,
    /** Слой поверх показа: что включено сейчас. Логотип — файл телефона из [localFiles]. */
    val overlays: Overlays = Overlays(),
    /** Заготовки слоя, чтобы не набирать заново: имена для плашки и тексты бегущей строки. */
    val overlayDrafts: OverlayDrafts = OverlayDrafts(),
    /** Места из Писания со встроенными переводами переведены на номера книг MyBible (послания). */
    val bibleBooksV2: Boolean = false,
    /**
     * Метки удалений для глубинной синхронизации (id записи, например `item:<id>`, → миг удаления, мс). Без метки удаление
     * на другом устройстве не отличить от «ещё не пришло» и запись вернулась бы. Старые файлы читаются: поля нет — карта пуста.
     */
    val deleted: Map<String, Long> = emptyMap(),
    /** Миг последней правки настроек (мс): по нему настройки сливаются между устройствами; 0 — не правились. */
    val settingsModified: Long = 0,
    /** Миги последней правки сетлистов и тем («setlist:<id>», «theme:<id>», мс): у них своего поля нет, а синхронизации нужно знать, чья правка новее. */
    val stamps: Map<String, Long> = emptyMap(),
)

/** Последние плашки и строки: чаще всего ведущий показывает одни и те же имена. */
@Serializable
data class OverlayDrafts(
    val lowerThirds: List<app.deixis.core.LowerThird> = emptyList(),
    val tickers: List<String> = emptyList(),
    /** Логотип, выбранный однажды: включается одним касанием. */
    val logo: app.deixis.core.LogoOverlay? = null,
)

/** Тема оформления слайдов с текстом: фон, цвет, размер, тень, плашка, положение. */
@Serializable
data class Theme(val id: String, val name: String, val style: TextStyle, val builtIn: Boolean = false, /** Из демо-набора: уходит вместе с ним. */ val demo: Boolean = false)

/** Хранилище библиотеки и сетлистов: один JSON в памяти приложения, запись после каждого изменения. */
/**
 * Запись файла, которая переживает выключение питания: сначала во временный файл с принудительной записью
 * на диск, потом замена одним переименованием. Читатель видит либо прежний файл целиком, либо новый.
 * false — не записалось (нет места, ошибка памяти): прежний файл остаётся нетронутым.
 */
fun writeDurably(file: File, text: String): Boolean = try {
    val tmp = File(file.parentFile, file.name + ".tmp")
    java.io.FileOutputStream(tmp).use { out ->
        out.write(text.toByteArray(Charsets.UTF_8))
        out.flush()
        out.fd.sync()
    }
    tmp.renameTo(file) || (file.delete() && tmp.renameTo(file))
} catch (e: java.io.IOException) {
    false
}

/**
 * Запись библиотеки в своём потоке: касание «Дальше» не ждёт, пока вся библиотека (мегабайты у тысяч песен)
 * превратится в JSON и надёжно ляжет на диск. Частые изменения сливаются — пишется только последнее.
 * Данные в памяти неизменяемы, поэтому снимок можно записывать позже, не боясь гонок.
 */
object StoreWriter {
    private class Job(val data: StoreData, val onFail: () -> Unit)
    private val pending = java.util.concurrent.ConcurrentHashMap<File, Job>()
    private val thread = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "deixis-save").apply { isDaemon = true } }

    fun save(file: File, data: StoreData, onFail: () -> Unit) {
        pending[file] = Job(data, onFail)
        thread.execute {
            val job = pending.remove(file) ?: return@execute
            val ok = runCatching { writeDurably(file, DeixisJson.encodeToString(StoreData.serializer(), job.data)) }.getOrDefault(false)
            if (!ok) job.onFail()
        }
    }

    /** Дождаться записи всего, что уже отдано (перед чтением файла заново — смена профиля, восстановление). */
    fun flush() { runCatching { thread.submit {}.get(FLUSH_WAIT_S, java.util.concurrent.TimeUnit.SECONDS) } }

    private const val FLUSH_WAIT_S = 10L
}

class Store(private val platform: Platform, dir: File = platform.filesDir, private val backups: Backups = Backups(platform)) {
    private val file = File(dir, "library.json")

    /** Сохранение не удалось (чаще всего — нет места): пульт сообщает оператору, данные в памяти целы. */
    @Volatile var onSaveFailed: () -> Unit = {}

    /** Основной файл не прочитался, и библиотека восстановлена из резервной копии. */
    var recovered = false
        private set

    /** Файл записан более новой версией Deixis: столько непонятного пропущено (сам файл сохранён рядом). */
    var skippedNewer = 0
        private set

    var data: StoreData = run { StoreWriter.flush(); load() }
        private set

    /**
     * Файл не читается (испорчен или записан непонятной версией) — его нельзя молча заменить пустой библиотекой:
     * он откладывается рядом, а библиотека берётся из самой свежей резервной копии.
     */
    private fun load(): StoreData {
        if (!file.isFile) return firstRun()
        val text = runCatching { file.readText() }.getOrNull()
        val read = text?.let { StoreRead.read(it) }
        if (read != null) {
            if (read.skipped > 0) {
                // Прочитано не всё (файл новой версии): оригинал остаётся рядом — вернуться к новой версии без потерь.
                skippedNewer = read.skipped
                runCatching { file.copyTo(File(file.parentFile, "library.newer-${System.currentTimeMillis()}.json"), overwrite = true) }
            }
            return migrateBibleBooks(read.data)
        }
        runCatching { file.copyTo(File(file.parentFile, "library.broken-${System.currentTimeMillis()}.json"), overwrite = true) }
        val backup = runCatching { backups.newest() }.getOrNull()
        recovered = backup != null
        // Восстановленное сразу приводится к нынешнему виду и записывается: испорченный файл заменяется,
        // и при следующем запуске восстановление не повторяется.
        val fixed = backup?.let { migrateBibleBooks(it, write = false) } ?: return firstRun()
        writeDurably(file, DeixisJson.encodeToString(StoreData.serializer(), fixed))
        return fixed
    }

    /** Заменить всю библиотеку (восстановление из копии). */
    fun replace(d: StoreData): StoreData = update { migrateBibleBooks(d, write = false) }

    /** Первый запуск: пустой сетлист на сегодня, чтобы на главном было куда добавлять. */
    private fun firstRun(): StoreData {
        val set = Setlist(newId(), L.today, LocalDate.now().toString())
        return StoreData(setlists = listOf(set), active = set.id, bibleBooksV2 = true)
    }

    /**
     * Старые встроенные переводы нумеровали послания по порядку KJV; теперь — как MyBible. Места, где все переводы
     * встроенные, переводятся один раз; места со своими модулями (уже с номерами MyBible) не трогаются.
     */
    private fun migrateBibleBooks(d: StoreData, write: Boolean = true): StoreData {
        if (d.bibleBooksV2) return d
        val items = d.items.map { it ->
            val pick = it.bible ?: return@map it
            val book = app.deixis.core.DefaultBibles.OLD_BOOKS[pick.book]
            if (book == null || pick.modules.any { m -> m !in app.deixis.core.DefaultBibles.FILES }) it else it.copy(bible = pick.copy(book = book))
        }
        return d.copy(items = items, bibleBooksV2 = true).also { fixed -> if (write) writeDurably(file, DeixisJson.encodeToString(StoreData.serializer(), fixed)) }
    }

    fun update(change: (StoreData) -> StoreData): StoreData {
        val before = data
        data = change(data)
        // Ничего не изменилось — и писать нечего.
        if (data !== before) StoreWriter.save(file, data) { onSaveFailed() }
        return data
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(12)
    }
}

/** Один слайд элемента для сетки слайдов, предпросмотра и показа. */
sealed interface Slide {
    data class Text(val text: String, val label: String? = null) : Slide
    data class Scripture(val content: ScriptureContent) : Slide
    data class Page(val index: Int) : Slide
    data object Picture : Slide
    data object Movie : Slide
    /** Презентация или документ ещё не переведены: их переводит компьютер при первом показе. */
    data object Pending : Slide
    data class Screen(val width: Int, val height: Int) : Slide
    data class Countdown(val spec: CountdownSpec) : Slide
}

/** Что показывается или ждёт в предпросмотре: элемент библиотеки или разовый (текст, Holyrics, экран). */
data class Source(
    val itemId: String?,
    val title: String,
    val kind: Kind?,
    val slides: List<Slide>,
    val style: TextStyle? = null,
    /** Место Писания, если показ идёт из вкладки «Библия»: по нему она отмечает стих в зале. */
    val bible: BiblePick? = null,
)

/** [startMs] — с какого места начать видео (из предпросмотра видео). */
data class Cue(val source: Source, val index: Int, val startMs: Long = 0) {
    val slide: Slide? get() = source.slides.getOrNull(index)
    fun same(other: Cue?) = other != null && source.itemId != null && source.itemId == other.source.itemId && index == other.index
}
