package app.deixis.desktop

import app.deixis.phone.Kind
import app.deixis.phone.LibItem
import app.deixis.phone.LibraryMerge
import app.deixis.phone.Setlist
import app.deixis.phone.StoreData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibraryMergeTest {
    private fun song(id: String, title: String, m: Long) = LibItem(id, Kind.SONG, title, modified = m)

    @Test fun newerWinsAndNothingIsLost() {
        val mine = StoreData(items = listOf(song("a", "моя", 5), song("b", "только моя", 1)), setlists = listOf(Setlist("s", "С", "2026-01-01", listOf("a"))))
        val theirs = StoreData(items = listOf(song("a", "чужая новее", 9), song("c", "чужая новая", 1)), setlists = listOf(Setlist("s", "С", "2026-01-01", listOf("c", "a")), Setlist("t", "Т", "2026-02-02", listOf("c"))))
        val r = LibraryMerge.merge(mine, theirs)
        assertEquals(listOf("a", "b", "c"), r.items.map { it.id })
        assertEquals("чужая новее", r.items.first { it.id == "a" }.title)
        assertEquals(listOf("a", "c"), r.setlists.first { it.id == "s" }.items)
        assertEquals(listOf("s", "t"), r.setlists.map { it.id })
    }

    @Test fun olderDoesNotOverwrite() {
        val r = LibraryMerge.merge(StoreData(items = listOf(song("a", "моя", 9))), StoreData(items = listOf(song("a", "старая", 2))))
        assertEquals("моя", r.items.single().title)
    }
}

class LibraryInboxTest {
    private fun song(id: String, title: String, m: Long) = LibItem(id, Kind.SONG, title, modified = m)
    private fun text(d: StoreData) = app.deixis.core.DeixisJson.encodeToString(StoreData.serializer(), d)

    @Test fun pushedLibraryMergesIntoFile() {
        val f = java.io.File(kotlin.io.path.createTempDirectory("libinbox").toFile(), "pult/library.json")
        assertTrue(LibraryInbox.mergeFile(f, text(StoreData(items = listOf(song("a", "первая", 1))))), "файла не было, создаётся")
        assertTrue(LibraryInbox.mergeFile(f, text(StoreData(items = listOf(song("a", "новее", 7), song("b", "вторая", 1))))))
        val r = app.deixis.phone.StoreRead.read(f.readText())!!.data
        assertEquals(listOf("a", "b"), r.items.map { it.id })
        assertEquals("новее", r.items.first { it.id == "a" }.title)
        assertTrue(java.io.File(f.path + ".bak").isFile, "прежний файл сохранён")
        assertFalse(LibraryInbox.mergeFile(f, "не json"), "мусор не принимается")
        assertEquals(2, app.deixis.phone.StoreRead.read(f.readText())!!.data.items.size, "файл цел")
    }
}
