package app.deixis.phone

import androidx.compose.runtime.Composable
import app.deixis.core.ChangelogEntry
import app.deixis.desktop.DesktopUpdates
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/** Пульт на компьютере для экранов интерфейса: обновления этой программы, Holyrics, отзыв. */
class DesktopHost(
    override val platform: Platform,
    holyricsOf: () -> HolyricsSource,
    private val desktopUpdates: DesktopUpdates,
    override val version: String,
    /** Сообщение оператору в пульте (тост). */
    private val say: (String) -> Unit,
) : PultHost {
    override val holyrics: HolyricsSource by lazy(holyricsOf)
    override val updates: app.deixis.core.UpdateHost get() = desktopUpdates
    override fun takeWhatsNew(): List<ChangelogEntry> = emptyList() // «Что нового» показывает окно самой программы
    override val updatesFromStore = false
    override val canInstallUpdates = true
    override var autoInstallTried: String? = null

    override fun openCastSettings() = Unit
    override fun becomeScreen() = Unit
}
