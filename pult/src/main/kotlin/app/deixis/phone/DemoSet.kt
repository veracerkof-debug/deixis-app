package app.deixis.phone

import app.deixis.core.DefaultBibles
import app.deixis.core.FileRef
import app.deixis.core.ScriptureOptions
import app.deixis.core.TextStyle
import app.deixis.core.VAlign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

/** Демо-набор первого запуска: сетлист и элементы, которые убираются кнопкой в настройках. */
internal const val DEMO_SET = "Демо"
/** Начало первого слайда демо-песен и текстов старых наборов (до метки demo). */
// i18n:off — названия демо-набора: по ним узнаются его старые элементы, это данные, а не интерфейс.
internal val DEMO_STARTS = mapOf(
    "Коль славен наш Господь в Сионе" to "Коль славен наш Господь в Сионе",
    "Amazing Grace" to "Amazing grace! How sweet the sound",
    "Объявления" to "Добро пожаловать!",
)
internal val DEMO_TITLES = setOf("Коль славен наш Господь в Сионе", "Amazing Grace", "Объявления", "Ин 3:16–17", "Пс 22:1–4")
// i18n:on

/**
 * Демо-набор первого запуска (вынесено из Controller без изменения поведения): посев, возврат и уборка.
 */
internal class DemoSet(
    private val scope: CoroutineScope,
    private val platform: Platform,
    private val data: StateFlow<StoreData>,
    private val profiles: StateFlow<ProfileBook>,
    private val live: MutableStateFlow<Cue?>,
    private val preview: MutableStateFlow<Cue?>,
    private val edit: ((StoreData) -> StoreData) -> Unit,
    private val describe: (String, Boolean) -> LibItem?,
    private val backgroundFrom: suspend (String) -> FileRef,
    /** Экранам — «Чёрный» (то, что шло в зал, удалено). */
    private val blackAll: () -> Unit,
) {
    /**
     * Демо-материалы при первом запуске: презентация, PDF, фото, видео, песни, текст, Писание и сетлист «Демо»,
     * чтобы приложение можно было попробовать сразу. Удаляются как обычные элементы библиотеки.
     */
    fun seedDemo(force: Boolean = false) = scope.launch {
        if (data.value.demoSeeded && !force) return@launch
        edit { it.copy(demoSeeded = true) }
        val files = withContext(Dispatchers.IO) {
            val dir = File(platform.filesDir, "demo").apply { mkdirs() }
            platform.demoFiles().sorted().mapNotNull { name ->
                runCatching {
                    val f = File(dir, name)
                    // Новая версия демо-набора заменяет прежние файлы с тем же именем.
                    // Размер в APK известен только у несжатых файлов (фото, видео); сжатые копируются всегда.
                    val size = runCatching { platform.demoSize(name) }.getOrDefault(-1L)
                    if (!f.isFile || size < 0 || f.length() != size) platform.openDemo(name).use { input -> f.outputStream().use { input.copyTo(it) } }
                    describe(platform.fileUri(f), false)?.let { it.copy(title = name.substringBeforeLast('.'), demo = true) }
                }.getOrNull()
            }
        }
        // i18n:off — содержимое демо-набора (песни, тексты, имена файлов и тем), а не интерфейс.
        val star = LibItem(Store.newId(), Kind.SONG, "Коль славен наш Господь в Сионе", slides = listOf(
            "Коль славен наш Господь в Сионе,\nНе может изъяснить язык.\nВелик Он в небесах на троне,\nВ былинках на земле велик.",
            "Везде, Господь, везде Ты славен,\nВо дни, в нощи сияньем равен.",
            "Тебя Твой агнец златорунный\nВ себе изображает нам;\nПсалтирью мы десятиструнной\nТебе приносим фимиам.",
        ), labels = listOf("Куплет 1", "Припев", "Куплет 2"))
        val grace = LibItem(Store.newId(), Kind.SONG, "Amazing Grace", slides = listOf(
            "Amazing grace! How sweet the sound\nThat saved a wretch like me!\nI once was lost, but now am found;\nWas blind, but now I see.",
            "'Twas grace that taught my heart to fear,\nAnd grace my fears relieved;\nHow precious did that grace appear\nThe hour I first believed.",
        ), labels = listOf("Verse 1", "Verse 2"))
        val news = LibItem(Store.newId(), Kind.TEXT, "Объявления", slides = listOf(
            "Добро пожаловать!\nНачало в 10:00",
            "Чай после встречи\nв малом зале",
            "Молодёжная встреча\nв пятницу в 19:00",
        ))
        val john = LibItem(Store.newId(), Kind.BIBLE, "Ин 3:16–17", bible = BiblePick(500, 3, 16, 17, DefaultBibles.FILES, ScriptureOptions(sideBySide = true)))
        // Псалмы у Синодального и KJV пронумерованы по-разному (Пс 22 — это Ps 23): псалом — одним переводом.
        val psalm = LibItem(Store.newId(), Kind.BIBLE, "Пс 22:1–4", bible = BiblePick(230, 22, 1, 4, listOf(DefaultBibles.FILES.first()), ScriptureOptions()))
        val texts = listOf(star, grace, news, john, psalm).map { it.copy(demo = true) }

        // Темы на фото и видео из набора: так сразу видно, как выглядят свои темы в зале.
        suspend fun bg(prefix: String) = files.firstOrNull { it.title.startsWith(prefix) }?.uri?.let { u -> runCatching { backgroundFrom(u) }.getOrNull() }
        val sunset = bg("Горы на закате")
        val night = bg("Звёздная ночь")
        val morning = bg("Утро в горах")
        val glow = bg("Огни")
        fun theme(name: String, style: TextStyle) = Theme(Store.newId(), name, style.copy(name = name), demo = true)
        val themes = listOfNotNull(
            sunset?.let { theme("Горы на закате", TextStyle(backgroundImage = it, shadow = true, shadowColor = 0xCC000000)) },
            night?.let { theme("Звёздная ночь", TextStyle(backgroundImage = it, color = 0xFFF4EEDF, shadow = true)) },
            morning?.let { theme("Утренний туман", TextStyle(backgroundImage = it, color = 0xFF14232E, shadow = false, valign = VAlign.TOP)) },
            glow?.let { theme("Тёплые огни", TextStyle(backgroundVideo = it, color = 0xFFFFF4E6, shadow = true)) },
        )
        // Живые фоны — часть демо-набора: песни с частями (куплет, припев, бридж) на интерактивных темах; «Вернуть демо» ставит их заново.
        val liveDemo = listOf(
            Triple("Господь — мой Пастырь", "cross", listOf("Куплет 1" to "Господь — мой Пастырь,\nя ни в чём не буду нуждаться", "Припев" to "Слава Ему вовеки,\nОн — наш Бог и Спаситель", "Бридж" to "Аллилуйя,\nАллилуйя")),
            Triple("Слава в вышних", "heart", listOf("Куплет 1" to "Слава в вышних Богу,\nи на земли мир", "Припев" to "В человецех благоволение,\nславим Имя Твоё")),
            Triple("Огонь Твой", "cross", listOf("Куплет 1" to "Огонь Твой сошёл на нас,\nмы горим для Тебя", "Припев" to "Свят, свят, свят,\nГосподь Саваоф")),
            Triple("Тихая ночь", "star", listOf("Куплет 1" to "Тихая ночь, святая ночь,\nвсё спит, лишь звезда горит")),
        )
        val liveSongs = liveDemo.map { (title, _, parts) -> LibItem(Store.newId(), Kind.SONG, title, slides = parts.map { it.second }, labels = parts.map { it.first }).copy(demo = true) }
        val liveThemes = liveDemo.map { (_, look, _) -> theme(L.sceneName(look), TextStyle(color = 0xFFFFFFFF, shadow = true, backgroundScene = app.deixis.core.SceneBackground(look))) }
        val liveStyles = liveSongs.mapIndexed { i, song -> "item:${song.id}" to liveThemes[i].style }.toMap()
        fun styleOf(name: String) = themes.firstOrNull { it.name == name }?.style
        val styles = listOfNotNull(
            styleOf("Звёздная ночь")?.let { "item:${star.id}" to it },
            styleOf("Тёплые огни")?.let { "item:${grace.id}" to it },
            styleOf("Утренний туман")?.let { "item:${news.id}" to it },
            styleOf("Горы на закате")?.let { "item:${john.id}" to it },
            styleOf("Звёздная ночь")?.let { "item:${psalm.id}" to it },
        ).toMap()

        // Сетлист — как настоящая встреча: объявления, песни, Писание, лекция, фото, видео.
        fun file(prefix: String) = files.firstOrNull { it.title.startsWith(prefix) }
        val order = liveSongs + listOfNotNull(news, star, john, grace, psalm, file("Лекция"), file("Город"), file("Конспект"),
            file("Горы на закате"), file("Звёздная ночь"), file("Утро"), file("Тёплые"), file("Огни"))
        // i18n:on
        val all = liveSongs + texts + files
        val demo = Setlist(Store.newId(), DEMO_SET, LocalDate.now().toString(), (order + all).map { it.id }.distinct())
        edit { d ->
            d.copy(
                items = all + d.items,
                // Первый запуск: пустой «Сегодня» уступает место «Демо»; при «Вернуть демо» своё не трогаем.
                setlists = d.setlists.filter { force || it.items.isNotEmpty() || it.id != d.active } + demo,
                active = demo.id,
                themes = d.themes + themes + liveThemes,
                styles = d.styles + styles + liveStyles,
            )
        }
    }

    /** Вернуть демо-набор (после «Убрать»): песни, тексты, файлы, темы и сетлист «Демо» заново. */
    fun restoreDemo() {
        if (hasDemo()) removeDemo(keepFiles = true)
        seedDemo(force = true)
    }

    /** Есть ли ещё что-то из демо-набора первого запуска. */
    fun hasDemo(): Boolean = data.value.let { d -> d.items.any(::isDemo) || d.setlists.any { it.title == DEMO_SET } }

    /**
     * Демо-элемент: с меткой или из папки демо-файлов. Старые наборы (до метки) узнаются по содержимому, а не только
     * по названию: своя песня «Amazing Grace» или свои «Объявления» не демо.
     */
    fun isDemo(it: LibItem) = it.demo || it.uri?.contains("/files/demo/") == true || when (it.kind) {
        Kind.SONG, Kind.TEXT -> DEMO_STARTS[it.title]?.let { start -> it.slides.firstOrNull()?.startsWith(start) } == true
        Kind.BIBLE -> it.title in DEMO_TITLES && it.bible?.book in setOf(500, 230)
        else -> false
    }

    /** Убирает демо-набор: песни, тексты, файлы, сетлист «Демо», демо-темы. Своё не трогает. */
    fun removeDemo(keepFiles: Boolean = false) {
        val d0 = data.value
        val ids = d0.items.filter(::isDemo).map { it.id }.toSet()
        if (live.value?.source?.itemId in ids) { live.value = null; blackAll() }
        if (preview.value?.source?.itemId in ids) preview.value = null
        edit { d ->
            // Сетлист «Демо» уходит, только если в нём одни демо-элементы; в свой «Демо» пользователь мог добавить своё.
            val sets = d.setlists.filter { s -> !(s.title == DEMO_SET && s.items.all { it in ids }) }.map { s -> s.copy(items = s.items.filter { it !in ids }) }
            d.copy(
                items = d.items.filter { it.id !in ids },
                setlists = sets,
                active = d.active?.takeIf { a -> sets.any { it.id == a } } ?: sets.firstOrNull()?.id,
                recent = d.recent.filter { it !in ids },
                themes = d.themes.filter { t -> !t.demo && !(t.name == "Горы" && t.style.backgroundImage?.let { b -> d.localFiles[b.sha256]?.contains("/files/demo/") } == true) },
                styles = d.styles.filterKeys { k -> ids.none { id -> k == "item:$id" || k.startsWith("slide:$id:") } },
                hashes = d.hashes - ids, conversions = d.conversions - ids,
            )
        }
        // Папка демо-файлов общая для всех профилей: стирается, только если профиль один.
        val shared = profiles.value.list.size > 1
        if (!keepFiles) scope.launch(Dispatchers.IO) {
            if (!shared) File(platform.filesDir, "demo").deleteRecursively()
            ids.forEach { File(File(platform.filesDir, "converted"), "$it.pdf").delete() }
        }
    }
}
