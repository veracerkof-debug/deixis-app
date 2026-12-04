package app.deixis.core

import app.deixis.core.book.BookOp
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Страница книги на экране: готовые команды рисования ([BookOp]) в условных единицах (высота 1000, ширина `1000 × ratio`).
 * Экран рисует их своим шрифтом и вписывает страницу в окно с её пропорциями; делить на строки заново он не должен.
 * Страницу делит и присылает пульт ([app.deixis.core.book.BookPaginator]).
 */
@Serializable @SerialName("book")
data class BookContent(
    val ops: List<BookOp>,
    /** Ширина страницы / высота. */
    val ratio: Float,
    /** Тёмная тема страницы; светлая — «бумага» для класса. */
    val dark: Boolean = false,
    val title: String = "",
) : Content
