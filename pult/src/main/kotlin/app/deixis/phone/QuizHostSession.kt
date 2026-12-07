package app.deixis.phone

import app.deixis.core.SenderClient
import app.deixis.core.quiz.QuizFile
import app.deixis.core.quiz.QuizHostState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ведущий живой игры. Игра, таймер и очки живут на экране (приёмнике): пульт только открывает игру, шлёт команды и
 * опрашивает ход. Если пульт пропал или закрыт, игра идёт дальше; вернувшись, он подхватывает её по состоянию экрана.
 */
class QuizHostSession(
    private val scope: CoroutineScope,
    private val client: () -> SenderClient?,
    private val playUrl: () -> String?,
) {
    /** Игра у ведущего: файл (для текстов вариантов) и последний ход с экрана. [fetchedAt] — когда он получен, для времени на пульте. */
    data class Live(
        val file: QuizFile,
        val state: QuizHostState?,
        val fetchedAt: Long = System.currentTimeMillis(),
        /** Нет связи с экраном: игра идёт на экране, панель остаётся, опрос продолжается. */
        val offline: Boolean = false,
        /** Последняя команда не дошла до экрана: нажатие не потеряно молча, его можно повторить. */
        val cmdFailed: Boolean = false,
    )

    private val _live = MutableStateFlow<Live?>(null)
    val live: StateFlow<Live?> get() = _live
    private var poll: Job? = null
    private var misses = 0

    /** Открыть игру на экране. Результат — для сообщения оператору. */
    suspend fun open(file: QuizFile, json: String): SenderClient.QuizOpenResult {
        val c = client() ?: return SenderClient.QuizOpenResult.Failed
        val r = withContext(Dispatchers.IO) { c.quizOpen(json, playUrl()) }
        if (r is SenderClient.QuizOpenResult.Ok) {
            misses = 0
            _live.value = Live(file, null)
            refresh()
            startPolling()
        }
        return r
    }

    fun command(cmd: String) {
        scope.launch {
            val c = client()
            val ok = c != null && withContext(Dispatchers.IO) { c.quizCommand(cmd) }
            // 409 (команда сейчас невозможна) тоже false: ведущему видно по ходу игры, отдельно не сообщаем, если связь есть.
            _live.value = _live.value?.let { if (ok) it.copy(cmdFailed = false) else it.copy(cmdFailed = true) }
            refresh()
        }
    }

    /** Убрать игрока по имени: его телефон получает «удалён ведущим». */
    fun kick(name: String) = command("kick?name=" + java.net.URLEncoder.encode(name, "UTF-8"))

    /** Закончить игру: экран закрывает её у всех игроков. */
    fun end() {
        poll?.cancel()
        val c = client()
        _live.value = null
        if (c != null) scope.launch { withContext(Dispatchers.IO) { c.quizCommand("end") } }
    }

    private suspend fun refresh() {
        val cur = _live.value ?: return
        val c = client()
        val st = if (c == null) null else withContext(Dispatchers.IO) { c.quizState() }
        val now = System.currentTimeMillis()
        if (st != null) {
            misses = 0
            _live.value = _live.value?.copy(state = st, fetchedAt = now, offline = false)
            return
        }
        // Ответа нет. Игры на экране уже нет (закрыта другим пультом) или пропала связь? Если управляющий канал на месте и
        // несколько опросов подряд пусты — игры нет; иначе это обрыв: панель остаётся, опрос идёт с паузой, пока связь не вернётся.
        val linked = c != null && c.connection.value is app.deixis.core.Connection.Connected
        misses = if (linked) misses + 1 else 0
        _live.value = if (cur.state != null && linked && misses >= GONE_AFTER) null
        else _live.value?.copy(offline = true)
    }

    private fun startPolling() {
        poll?.cancel()
        poll = scope.launch {
            while (_live.value != null) {
                delay(if (_live.value?.offline == true) POLL_OFFLINE_MS else POLL_MS)
                refresh()
            }
        }
    }

    private companion object { const val POLL_MS = 800L
        const val POLL_OFFLINE_MS = 2_000L
        /** Столько пустых ответов подряд при живом канале — и игры на экране нет. */
        const val GONE_AFTER = 6
    }
}
