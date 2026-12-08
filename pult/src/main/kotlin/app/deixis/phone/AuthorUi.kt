package app.deixis.phone

import androidx.compose.runtime.Composable

/**
 * «Об авторе»: страница в настройках («Помощь»). Коротко об авторе и другие его проекты; ссылки открываются в браузере
 * только по нажатию — программа сама в сеть не ходит. Религиозные проекты автора здесь не показываются: Deixis светский.
 */
@Composable
fun AuthorSheet() {
    val host = LocalHost.current
    GHead(L.authorName)
    Note(L.authorBio)
    GHead(L.authorProjects)
    Group {
        Cell(L.authorMelete, L.authorMeleteSub, kind = "info", onClick = { host.platform.openUrl(Links.AUTHOR_MELETE) })
        Sep(T.gutter)
        Cell(L.authorCourse, L.authorCourseSub, kind = "info", onClick = { host.platform.openUrl(Links.AUTHOR_COURSE) })
        Sep(T.gutter)
        Cell(L.authorTextbook, L.authorTextbookSub, kind = "info", onClick = { host.platform.openUrl(Links.AUTHOR_TEXTBOOK) })
    }
    Group {
        Cell(L.authorMore, null, kind = "info", onClick = { host.platform.openUrl(Links.AUTHOR_GITHUB) })
        if (Links.TESTERS_CHAT.isNotEmpty()) {
            Sep(T.gutter)
            Cell(L.contactAuthor, L.contactAuthorSub, kind = "info", onClick = { host.platform.openUrl(Links.TESTERS_CHAT) })
        }
    }
    Note(L.authorOpens)
}
