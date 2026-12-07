package app.deixis.desktop

import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Rectangle
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * Сообщение оператору («порт занят», «брандмауэр блокирует») отдельным окном на мониторе оператора.
 * Если места вне зала нет ([area] = null), окно не открывается вовсе: на вывод в зал интерфейс не попадает никогда;
 * причина остаётся в журнале.
 */
object NoticeWindow {
    private const val PAD = 20
    private const val GAP = 12
    private const val WIDTH = 460

    /** Только в потоке окон. Возвращает истину, если окно показано. */
    fun show(message: String, area: Rectangle?): Boolean {
        if (area == null || java.awt.GraphicsEnvironment.isHeadless()) return false
        val d = JDialog(null as java.awt.Frame?, Words.noticeTitle, false)
        AppIcon.apply(d)
        d.isAlwaysOnTop = true
        val body = JPanel(BorderLayout(0, GAP))
        body.border = BorderFactory.createEmptyBorder(PAD, PAD, PAD, PAD)
        val text = message.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        body.add(JLabel("<html><body style='width:${WIDTH - 2 * PAD}px'>$text</body></html>"), BorderLayout.CENTER)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, GAP, 0))
        buttons.add(JButton(Words.ok).apply { addActionListener { d.dispose() } })
        body.add(buttons, BorderLayout.SOUTH)
        d.contentPane.add(body)
        d.pack()
        d.setLocation(area.x + (area.width - d.width) / 2, area.y + (area.height - d.height) / 2)
        d.isVisible = true
        d.toFront()
        return true
    }
}
