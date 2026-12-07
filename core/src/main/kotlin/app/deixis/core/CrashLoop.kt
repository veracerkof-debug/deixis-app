package app.deixis.core

/**
 * Защита от круга перезапусков экрана после падения. Экран зала перезапускается сам, но если он падает сразу после
 * старта снова и снова, перезапуски прекращаются: иначе ТВ мигал бы, а система могла бы отключить приложение.
 * Чистая логика: время и список прошлых перезапусков подают снаружи.
 */
object CrashLoop {
    /** Упал раньше этого времени после старта — «ранний» сбой, считается в круг. */
    const val EARLY_MS = 30_000L

    /** Сколько ранних перезапусков подряд разрешено в окне [WINDOW_MS]. */
    const val MAX_EARLY = 3

    /** Окно, за которое считаются ранние перезапуски. */
    const val WINDOW_MS = 10 * 60_000L

    /** Через сколько после падения поднять экран заново. */
    const val DELAY_MS = 1_500L

    class Decision(val restart: Boolean, val history: List<Long>)

    /**
     * [history] — моменты прошлых ранних перезапусков (мс), [now] — момент падения, [uptimeMs] — сколько процесс прожил.
     * Падение после долгой работы — перезапуск всегда и история очищается: это не круг. Ранний сбой перезапускает, пока
     * в окне не набралось [MAX_EARLY] ранних перезапусков.
     */
    fun decide(history: List<Long>, now: Long, uptimeMs: Long): Decision {
        if (uptimeMs >= EARLY_MS) return Decision(true, emptyList())
        val recent = history.filter { now - it in 0..WINDOW_MS }
        if (recent.size >= MAX_EARLY) return Decision(false, recent)
        return Decision(true, recent + now)
    }

    fun parse(text: String?): List<Long> = text.orEmpty().split(',', '\n').mapNotNull { it.trim().toLongOrNull() }

    fun format(history: List<Long>): String = history.joinToString(",")
}
