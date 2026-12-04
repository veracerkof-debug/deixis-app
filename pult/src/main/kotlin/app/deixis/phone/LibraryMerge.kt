package app.deixis.phone

/**
 * Слияние библиотек двух своих устройств. Правило одно: ничего не теряется.
 * Элементы — по id: новое добавляется, у совпавших побеждает бо́льшая [LibItem.modified] (при равенстве остаётся своё).
 * Сетлисты — по id: свой порядок сохраняется, чужие элементы, которых нет, дописываются в конец. Удаления не переносятся.
 */
object LibraryMerge {
    fun merge(mine: StoreData, theirs: StoreData): StoreData {
        val theirsById = theirs.items.associateBy { it.id }
        val known = mine.items.map { it.id }.toSet()
        val items = mine.items.map { m -> theirsById[m.id]?.takeIf { it.modified > m.modified }?.let { t -> t.copy(uri = m.uri ?: t.uri) } ?: m } +
            theirs.items.filter { it.id !in known }
        val allIds = items.map { it.id }.toSet()
        val setsById = theirs.setlists.associateBy { it.id }
        val knownSets = mine.setlists.map { it.id }.toSet()
        val sets = mine.setlists.map { s -> setsById[s.id]?.let { t -> s.copy(items = s.items + t.items.filter { it !in s.items && it in allIds }) } ?: s } +
            theirs.setlists.filter { it.id !in knownSets }.map { s -> s.copy(items = s.items.filter { it in allIds }) }
        val themes = mine.themes + theirs.themes.filter { t -> mine.themes.none { it.id == t.id } }
        return mine.copy(items = items, setlists = sets, themes = themes)
    }
}
