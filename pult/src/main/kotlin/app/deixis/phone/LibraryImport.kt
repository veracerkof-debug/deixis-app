package app.deixis.phone

import app.deixis.core.Docx
import app.deixis.core.MediaKind
import app.deixis.core.SongFormats
import app.deixis.core.UploadSource
import app.deixis.core.mediaKindOf
import app.deixis.core.mimeOf
import app.deixis.core.splitIntoSlides
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/**
 * Ввод файлов в библиотеку (вынесено из Controller без изменения поведения): разбор файла телефона в элемент,
 * перевод презентаций и документов Word в PDF на телефоне, источники для передачи на экран (HEIC → JPEG).
 */
internal class LibraryImport(
    private val scope: CoroutineScope,
    private val platform: Platform,
    private val profiles: StateFlow<ProfileBook>,
    private val data: StateFlow<StoreData>,
    private val messages: MutableSharedFlow<String>,
    private val progress: MutableStateFlow<String?>,
    private val edit: ((StoreData) -> StoreData) -> Unit,
    private val editIn: (String, (StoreData) -> StoreData) -> Unit,
) {
    /** Файлы телефона в библиотеку: доступ к ним сохраняется, сам файл не копируется. */
    fun importFiles(uris: List<String>, preferPresentation: Boolean = false, then: (LibItem) -> Unit = {}) = scope.launch {
        // Перевод презентации идёт секунды: если за это время сменили профиль, файл ложится в тот профиль,
        // где его добавляли, а не в открытый.
        val target = profiles.value.active
        for (uri in uris) {
            try {
                val item = withContext(Dispatchers.IO) { describe(uri, preferPresentation) }
                if (item == null) { messages.emit(L.unsupported); continue }
                if (target != profiles.value.active) { editIn(target) { d -> d.copy(items = listOf(item) + d.items) }; continue }
                edit { d -> d.copy(items = listOf(item) + d.items) }
                then(item)
            } catch (e: Exception) {
                messages.emit(e.message ?: L.cantOpenFile)
            }
        }
    }

    fun describe(uri: String, preferPresentation: Boolean): LibItem? {
        platform.keep(uri)
        val meta = platform.meta(uri)
        val name = meta.name.ifBlank { "file" }
        val size = meta.size
        val mime = meta.mime ?: mimeOf(name)
        val kind = when (mediaKindOf(name) ?: kindFromMime(mime)) {
            MediaKind.IMAGE -> Kind.PHOTO
            MediaKind.VIDEO -> Kind.VIDEO
            MediaKind.PDF -> if (preferPresentation) Kind.PRESENTATION else Kind.FILE
            MediaKind.PRESENTATION -> Kind.PRESENTATION
            MediaKind.DOCUMENT -> Kind.FILE
            MediaKind.TEXT -> Kind.TEXT
            null -> return null
        }
        val id = Store.newId()
        val ext = name.substringAfterLast('.', "").lowercase()
        // PPTX и DOCX переводятся в PDF прямо на телефоне: превью страниц и показ на любом экране без компьютера.
        if ((kind == Kind.PRESENTATION || ext in Docx.FORMATS) && platform.canConvertHere(ext)) return convertHere(id, name, uri, kind)
        return when (kind) {
            Kind.TEXT -> {
                val text = (platform.open(uri) ?: error(L.cantOpenFile)).use { it.readBytes().decodeToString() }
                // ChordPro и OpenLyrics — песня с частями «Куплет», «Припев»; чужой XML не подходит вовсе.
                val song = SongFormats.import(name, text)
                when {
                    song != null && song.slides.isNotEmpty() ->
                        LibItem(id, Kind.SONG, song.title.ifBlank { name.substringBeforeLast('.') }, slides = song.slides, labels = song.labels)
                    name.lowercase().endsWith(".xml") -> return null
                    else -> LibItem(id, Kind.TEXT, name.substringBeforeLast('.'), slides = splitIntoSlides(text))
                }
            }
            Kind.VIDEO -> {
                val dur = runCatching { platform.videoDurationMs(uri) }.getOrDefault(0L)
                LibItem(id, kind, name, uri = uri, mime = mime, size = size, durationMs = dur)
            }
            else -> {
                val pages = if (mime == "application/pdf" || name.lowercase().endsWith(".pdf"))
                    runCatching { platform.pdfPages(uri) }.getOrDefault(0)
                else 0
                LibItem(id, kind, name, uri = uri, mime = if (pages > 0) "application/pdf" else mime, size = size, pages = pages)
            }
        }
    }

    /** Перевод презентации или документа Word в PDF на самом телефоне; элемент библиотеки — уже PDF. */
    private fun convertHere(id: String, name: String, uri: String, kind: Kind): LibItem {
        progress.value = L.convertingPdf(name)
        try {
            val ext = name.substringAfterLast('.', "").lowercase()
            val src = File(platform.cacheDir, "convert-$id.$ext")
            (platform.open(uri) ?: error(L.cantOpenFile)).use { input -> src.outputStream().use { input.copyTo(it) } }
            val out = File(File(platform.filesDir, "converted").apply { mkdirs() }, "$id.pdf")
            val warning = try { platform.convertToPdf(src, ext, out) } finally { src.delete() }
            val outUri = platform.fileUri(out)
            val pages = platform.pdfPages(outUri)
            warning?.let { messages.tryEmit(it) }
            return LibItem(id, kind, name, uri = outUri, mime = "application/pdf", size = out.length(), pages = pages)
        } finally {
            progress.value = null
        }
    }

    /**
     * Документы Word, добавленные до встроенного перевода, показывались заглушкой «Переведётся при показе»:
     * переводятся один раз, в фоне, тот же элемент становится PDF со страницами.
     */
    fun convertOldDocuments() = scope.launch {
        val profile = profiles.value.active
        val old = data.value.items.filter { it.uri != null && it.mime != "application/pdf" && it.pages == 0 && it.title.substringAfterLast('.', "").lowercase() in Docx.FORMATS }
        for (item in old) {
            val done = withContext(Dispatchers.IO) { runCatching { convertHere(item.id, item.title, item.uri!!, item.kind) }.getOrNull() } ?: continue
            // Профиль могли сменить, пока шёл перевод: документ остаётся в своём профиле и только заменяется там.
            editIn(profile) { d ->
                if (d.items.none { it.id == item.id }) d
                else d.copy(items = d.items.map { if (it.id == item.id) done.copy(style = item.style) else it },
                    // Прежний хэш — от файла Word: передаётся теперь PDF.
                    hashes = d.hashes - item.id, conversions = d.conversions - item.id)
            }
        }
    }

    suspend fun sourceFor(uri: String, item: LibItem): UploadSource = withContext(Dispatchers.IO) {
        // Переведённая на телефоне презентация уходит как PDF.
        val name = if (item.mime == "application/pdf" && !item.title.lowercase().endsWith(".pdf")) item.title.substringBeforeLast('.') + ".pdf" else item.title
        if (item.kind == Kind.PHOTO && (name.lowercase().endsWith(".heic") || name.lowercase().endsWith(".heif"))) heicToJpeg(uri, name)
        else if (item.size > 0) object : UploadSource {
            override val name = name
            override val size = item.size
            override val mime = item.mime ?: mimeOf(name)
            override fun open(): InputStream = platform.open(uri) ?: error(L.fileUnavailable(name))
        } else {
            val tmp = File(platform.cacheDir, "upload-" + name.replace('/', '_'))
            (platform.open(uri) ?: error(L.fileUnavailable(name))).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            fileSource(tmp, name)
        }
    }

    private fun heicToJpeg(uri: String, name: String): UploadSource {
        val jpegName = name.substringBeforeLast('.') + ".jpg"
        val tmp = File(platform.cacheDir, "upload-$jpegName")
        if (!platform.heicToJpeg(uri, tmp)) error(L.cantRead(name))
        return fileSource(tmp, jpegName)
    }

    private fun fileSource(file: File, name: String) = object : UploadSource {
        override val name = name
        override val size = file.length()
        override val mime = mimeOf(name)
        override fun open(): InputStream = file.inputStream()
    }

    private fun kindFromMime(mime: String?): MediaKind? = when {
        mime == null -> null
        mime.startsWith("image/") -> MediaKind.IMAGE
        mime.startsWith("video/") || mime.startsWith("audio/") -> MediaKind.VIDEO
        mime == "application/pdf" -> MediaKind.PDF
        mime.startsWith("text/") -> MediaKind.TEXT
        else -> null
    }
}
