package app.deixis.core.book

import app.deixis.core.DeixisJson
import app.deixis.core.GitHubReleases
import app.deixis.core.ReleaseSource
import java.io.File
import java.util.zip.GZIPInputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer

/**
 * Учебник «Интерактивный русский» из GitHub: репозиторий учебника при каждой выкладке сайта кладёт рядом книгу в формате Deixis
 * (`deixis/book.deixis-book.json.gz`, без ответов) и маленький `book.meta.json` с версией. Приложение (Deixis Dev) по кнопке
 * сравнивает версию и, если она новая, скачивает книгу и ставит в библиотеку. Сеть — только по нажатию.
 */
object BookSync {
    const val BASE = "https://veracerkof-debug.github.io/interactive.russian/deixis"
    const val META_URL = "$BASE/book.meta.json"
    const val BOOK_URL = "$BASE/book.deixis-book.json.gz"

    @Serializable
    data class Meta(val version: String, val built: String = "", val bytes: Long = 0)

    /** Версия книги на сайте учебника. */
    suspend fun remote(source: ReleaseSource = GitHubReleases()): Meta =
        DeixisJson.decodeFromString(Meta.serializer(), source.text(META_URL))

    /** Скачать и распаковать книгу в [tmp]; возвращает текст книги. Файлы [tmp] удаляются. */
    suspend fun fetch(tmp: File, source: ReleaseSource = GitHubReleases(), onProgress: (Long) -> Unit = {}): String {
        tmp.parentFile?.mkdirs()
        try {
            source.download(BOOK_URL, tmp, onProgress)
            return GZIPInputStream(tmp.inputStream().buffered()).use { it.readBytes().decodeToString() }
        } finally {
            tmp.delete()
        }
    }
}
