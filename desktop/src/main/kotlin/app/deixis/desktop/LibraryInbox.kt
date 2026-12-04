package app.deixis.desktop

import app.deixis.core.DeixisJson
import app.deixis.phone.LibraryMerge
import app.deixis.phone.StoreData
import app.deixis.phone.StoreRead
import java.io.File

/** Слияние присланной телефоном библиотеки в файл `library.json`, когда окно пульта ещё не открывалось. */
object LibraryInbox {
    /** Прежний файл сохраняется рядом (`.bak`) и подменяется целиком; false — не разобрать или не записать, файл цел. */
    fun mergeFile(file: File, text: String): Boolean = runCatching {
        val theirs = StoreRead.read(text)?.data?.copy(localFiles = emptyMap()) ?: return false
        val mine = file.takeIf { it.isFile }?.let { StoreRead.read(it.readText())?.data ?: return false } ?: StoreData()
        val out = DeixisJson.encodeToString(StoreData.serializer(), LibraryMerge.merge(mine, theirs))
        if (file.isFile) file.copyTo(File(file.path + ".bak"), overwrite = true)
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(out)
        tmp.renameTo(file) || run { file.writeText(out); tmp.delete(); true }
    }.getOrDefault(false)
}
