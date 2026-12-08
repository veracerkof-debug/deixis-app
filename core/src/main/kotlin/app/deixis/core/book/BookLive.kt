package app.deixis.core.book

/** Состояние схемы-таблицы: выбранный вариант, включённые слои, сколько строк открыто. null — как в книге по умолчанию. */
data class SchemeState(val variant: String? = null, val layers: Set<String>? = null, val rows: Int? = null)

/** Состояние упражнения у доски: номер примера, номер шага и выбранные ответы по шагам. */
data class DrillState(val item: Int = 0, val step: Int = 0, val picked: Map<Int, String> = emptyMap())

/** Живое состояние схем и упражнений урока: страницы делятся с его учётом, поэтому зал видит таблицу в нужном виде. */
data class BookLive(val schemes: Map<String, SchemeState> = emptyMap(), val drills: Map<String, DrillState> = emptyMap()) {
    fun scheme(id: String) = schemes[id] ?: SchemeState()
    fun drill(id: String) = drills[id] ?: DrillState()
}

/** Что показывает схема при данном состоянии. */
object SchemeView {
    fun variantOf(b: BScheme, st: SchemeState): SchemeVariant = b.variants.firstOrNull { it.id == st.variant } ?: b.variants.first()
    fun layersOn(b: BScheme, st: SchemeState): Set<String> = st.layers ?: b.layers.filter { it.default }.map { it.id }.toSet()
    fun rowsOpen(b: BScheme, st: SchemeState, v: SchemeVariant): Int = (st.rows ?: if (b.reveal == "rows" || b.reveal == "cells") 1 else v.rows.size).coerceIn(0, v.rows.size)

    private val MARK = Regex("\\{m([123]?)\\|((?:[^{}\\\\]|\\\\.)*)\\}")

    /** Строка ячейки: части отключённых уровней теряют выделение (остаётся их текст). */
    fun cell(text: String, levelsOn: Set<Int>): String =
        MARK.replace(text) { m -> val level = m.groupValues[1].ifEmpty { "1" }.toInt(); if (level in levelsOn) m.value else m.groupValues[2] }

    fun levels(b: BScheme, st: SchemeState): Set<Int> = b.layers.filter { it.kind == "highlight" && it.id in layersOn(b, st) }.map { it.level }.toSet()
}
