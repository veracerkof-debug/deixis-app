package app.deixis.core.quiz

import app.deixis.core.Content
import app.deixis.core.QuizContent
import app.deixis.core.QuizPhase
import app.deixis.core.TextStyle
import app.deixis.core.TextContent
import app.deixis.core.quizContent
import app.deixis.core.quizMark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

// ——— Сообщения страницы игрока (/play/ws) ———

/** От браузера игрока: вход по имени, возврат по токену, ответ. Больше он ничего не шлёт. */
@Serializable
sealed interface PlayIn {
    @Serializable @SerialName("join") data class Join(val name: String) : PlayIn
    @Serializable @SerialName("rejoin") data class Rejoin(val token: String) : PlayIn
    @Serializable @SerialName("answer") data class Answer(val choices: List<String>) : PlayIn
    /** Сторож живости: страница шлёт его раз в несколько секунд и ждёт [PlayOut.Pong]; молчание — повод переподключиться. */
    @Serializable @SerialName("ping") data object Ping : PlayIn
}

@Serializable
data class PlayOption(val id: String, val text: String, val mark: String)

@Serializable
data class PlayRow(val name: String, val score: Int, val rank: Int)

/** К браузеру игрока. Верные ответы есть только в [Reveal]: до результата телефон их не знает. */
@Serializable
sealed interface PlayOut {
    @Serializable @SerialName("joined") data class Joined(val token: String, val name: String, val title: String, val lang: String) : PlayOut
    @Serializable @SerialName("lobby") data class Lobby(val players: Int) : PlayOut
    @Serializable @SerialName("question")
    data class Question(
        val index: Int, val total: Int, val text: String, val options: List<PlayOption>, val multiple: Boolean,
        val remainingMs: Long, val totalMs: Long, val picked: List<String> = emptyList(),
        /** Тип вопроса: страница игрока рисует ввод по нему. Для order [options] уже перемешаны, для match — это правые части. */
        val kind: String = "single",
        /** match: левые части (id — id пары). */
        val lefts: List<PlayOption> = emptyList(),
        /** fill: сколько пропусков; текст пришёл с чертами на их месте. */
        val blanks: Int = 0,
        /** wordcloud: сколько слов можно прислать. */
        val maxWords: Int = 0,
    ) : PlayOut
    @Serializable @SerialName("accepted") data class Accepted(val choices: List<String>) : PlayOut
    @Serializable @SerialName("reveal")
    data class Reveal(
        val correct: List<String>, val picked: List<String>, val right: Boolean, val earned: Int, val score: Int, val rank: Int,
        val explanation: String,
        /** Вопрос целиком: игрок мог вернуться после обрыва уже на результате и вопроса не видел. */
        val index: Int, val total: Int, val text: String, val options: List<PlayOption>,
        /** Верный ответ словами (порядок, пары, слова для пропусков, принимаемые ответы); пусто у вопросов с вариантами. */
        val solution: List<String> = emptyList(),
        /** false — опрос и облако слов: «верно/неверно» нет, игроку просто спасибо. */
        val scored: Boolean = true,
        val kind: String = "single",
    ) : PlayOut
    @Serializable @SerialName("board") data class Board(val top: List<PlayRow>, val me: PlayRow?) : PlayOut
    @Serializable @SerialName("end") data class End(val top: List<PlayRow>, val me: PlayRow?, val players: Int) : PlayOut
    /** Код: bad_name, name_taken, full, closed, unknown_token, bad_choice, not_open. */
    @Serializable @SerialName("error") data class Error(val code: String) : PlayOut
    /** Игру закрыл ведущий. */
    @Serializable @SerialName("closed") data object Closed : PlayOut
    /** Ответ на [PlayIn.Ping]. */
    @Serializable @SerialName("pong") data object Pong : PlayOut
    /** Ведущий убрал этого игрока. */
    @Serializable @SerialName("removed") data object Removed : PlayOut
}

/** Для пульта ведущего: ход игры. Верные ответы здесь есть всегда: ведущий их знает. */
@Serializable
data class QuizHostState(
    val phase: GamePhase,
    val title: String,
    val index: Int,
    val total: Int,
    val players: List<String>,
    val answered: List<String>,
    val counts: Map<String, Int>,
    val top: List<PlayRow>,
    val joinUrl: String?,
    val remainingMs: Long,
    val limitMs: Long,
)

/** Подписи слайдов зала на языке самой викторины (`language` в файле). Интерфейс пульта к ним не относится. */
object QuizTexts {
    private fun pick(lang: String, ru: String, uz: String, en: String) = when (lang) { "uz" -> uz; "en" -> en; else -> ru }
    fun trueText(lang: String) = pick(lang, "Верно", "To‘g‘ri", "True")
    fun falseText(lang: String) = pick(lang, "Неверно", "Noto‘g‘ri", "False")
    /** Подсказка под вопросом на слайде зала: что делать на телефоне. Пусто — подсказка не нужна. */
    fun hint(lang: String, q: QuizQuestion): String = when (q.type) {
        QuizTypes.MULTIPLE -> pick(lang, "Можно выбрать несколько", "Bir nechtasini tanlash mumkin", "Pick one or more")
        QuizTypes.ORDER -> pick(lang, "Расставьте по порядку", "Tartib bilan joylashtiring", "Put in order")
        QuizTypes.MATCH -> pick(lang, "Соедините: каждой букве — цифру", "Har bir harfga raqam tanlang", "Match each letter with a number")
        QuizTypes.FILL -> pick(lang, "Впишите слова на телефоне", "So‘zlarni telefonda yozing", "Fill in the blanks on your phone")
        QuizTypes.INPUT -> pick(lang, "Введите ответ на телефоне", "Javobni telefonda kiriting", "Type your answer on your phone")
        QuizTypes.POLL -> pick(lang, "Опрос: выберите вариант", "So‘rovnoma: variantni tanlang", "Poll: pick an option")
        QuizTypes.WORDCLOUD -> pick(lang, "Пришлите до ${q.maxWords} слов", "${q.maxWords} tagacha so‘z yuboring", "Send up to ${q.maxWords} words")
        else -> ""
    }
    fun joinHall(lang: String, url: String?, players: Int) =
        pick(lang, "Присоединяйтесь\n", "Qo‘shiling\n", "Join the game\n") + (url?.let { "$it\n" } ?: "") +
            pick(lang, "Игроков: $players", "O‘yinchilar: $players", "Players: $players")
    fun boardHall(lang: String, top: List<PlayRow>, final: Boolean) =
        pick(lang, if (final) "Игра окончена" else "Таблица", if (final) "O‘yin tugadi" else "Jadval", if (final) "Game over" else "Leaderboard") +
            top.joinToString("") { "\n${it.rank}. ${it.name} — ${it.score}" }
}

/**
 * Центр живой игры на приёмнике: держит [QuizGame], показывает ход в зале ([show]), рассылает сообщения игрокам
 * и закрывает вопрос по времени. Команды ведущего — `open`, `start`, `closeQuestion`, `board`, `next`, `end` — приходят
 * от оператора с токеном; игроки пишут только свои ответы. Сбой пульта игру не останавливает: время и очки здесь.
 */
class QuizHub(
    private val scope: CoroutineScope,
    private val show: (Content) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var game: QuizGame? = null
    private var joinUrl: String? = null
    private var timer: Job? = null

    /** Подписчики страницы игрока: id соединения → очередь сообщений. Переполнение выбрасывает старые: отставший догонит снимком. */
    private class Link(val out: Channel<PlayOut>, var token: String? = null)
    private val links = ConcurrentHashMap<Long, Link>()
    private var nextLink = 0L

    val active: Boolean get() = synchronized(lock) { game != null }

    // ——— Ведущий ———

    /** Открыть игру из файла. Файл проверяется; игра встаёт в ожидание игроков. Прежняя закрывается. */
    fun open(json: String, joinUrl: String?): QuizReport {
        val report = QuizValidator.validate(json)
        val quiz = report.quiz ?: return report
        synchronized(lock) {
            endLocked()
            game = QuizGame(quiz, clock)
            this.joinUrl = joinUrl
            showLobby()
        }
        return report
    }

    fun start(): Boolean = synchronized(lock) {
        val g = game ?: return false
        if (!g.start()) return false
        questionOpened(g)
        true
    }

    fun closeQuestion(): Boolean = synchronized(lock) {
        val g = game ?: return false
        closeLocked(g)
    }

    /** Показать таблицу в зале (между вопросами). */
    fun board(): Boolean = synchronized(lock) {
        val g = game ?: return false
        if (g.phase != GamePhase.REVEAL && g.phase != GamePhase.FINISHED) return false
        showStyled(g, TextContent(QuizTexts.boardHall(g.quiz.language, g.standings(5).map(::row), g.phase == GamePhase.FINISHED)))
        for ((_, l) in links) l.token?.let { t -> l.out.trySend(PlayOut.Board(g.standings(5).map(::row), me(g, t))) }
        true
    }

    /** К следующему вопросу или, если вопросы кончились, к итогу. */
    fun next(): Boolean = synchronized(lock) {
        val g = game ?: return false
        if (g.phase != GamePhase.REVEAL) return false
        if (g.next()) questionOpened(g) else finishedLocked(g)
        true
    }

    fun end() = synchronized(lock) { endLocked() }

    /** Убрать игрока по имени: его страница получает [PlayOut.Removed] и забывает токен. */
    fun kick(name: String): Boolean = synchronized(lock) {
        val g = game ?: return false
        val token = g.kickByName(name) ?: return false
        for ((_, l) in links) if (l.token == token) { l.out.trySend(PlayOut.Removed); l.token = null }
        if (g.phase == GamePhase.LOBBY) refreshLobby(g)
        true
    }

    fun hostState(): QuizHostState? = synchronized(lock) {
        val g = game ?: return null
        val pr = g.progress()
        QuizHostState(g.phase, g.quiz.title, g.index, g.total, g.playerNames(), g.answeredNames(), pr.counts, g.standings(5).map(::row), joinUrl,
            g.remainingMs() ?: 0, g.limitMillis)
    }

    // ——— Игроки ———

    /** Новое соединение страницы игрока. Возвращает id и очередь сообщений для отправки в браузер. */
    fun connect(): Pair<Long, Channel<PlayOut>> = synchronized(lock) {
        val id = ++nextLink
        val l = Link(Channel(CAPACITY, BufferOverflow.DROP_OLDEST))
        links[id] = l
        id to l.out
    }

    fun disconnect(id: Long) { links.remove(id)?.out?.close() }

    fun handle(id: Long, msg: PlayIn) = synchronized(lock) {
        val link = links[id] ?: return@synchronized
        if (msg is PlayIn.Ping) { link.out.trySend(PlayOut.Pong); return@synchronized }
        val g = game
        if (g == null) { link.out.trySend(PlayOut.Closed); return@synchronized }
        when (msg) {
            is PlayIn.Join -> when (val r = g.join(msg.name)) {
                is JoinResult.Ok -> {
                    link.token = r.token
                    link.out.trySend(PlayOut.Joined(r.token, r.name, g.quiz.title, g.quiz.language))
                    // Число игроков получают все, и этот игрок тоже: отдельно ему не шлётся.
                    if (g.phase == GamePhase.LOBBY) refreshLobby(g)
                    // Опоздавший между вопросами: ждёт следующего, чужие экраны и зал не трогаем.
                    else link.out.trySend(PlayOut.Lobby(g.playerCount))
                }
                JoinResult.BadName -> link.out.trySend(PlayOut.Error("bad_name"))
                JoinResult.NameTaken -> link.out.trySend(PlayOut.Error("name_taken"))
                JoinResult.Full -> link.out.trySend(PlayOut.Error("full"))
                JoinResult.Closed -> link.out.trySend(PlayOut.Error("closed"))
            }
            is PlayIn.Ping -> Unit
            is PlayIn.Rejoin -> {
                val name = g.rejoin(msg.token)
                if (name == null) link.out.trySend(PlayOut.Error("unknown_token"))
                else {
                    link.token = msg.token
                    link.out.trySend(PlayOut.Joined(msg.token, name, g.quiz.title, g.quiz.language))
                    snapshot(g, msg.token)?.let { link.out.trySend(it) }
                }
            }
            is PlayIn.Answer -> {
                val t = link.token
                if (t == null) link.out.trySend(PlayOut.Error("unknown_token"))
                else when (g.answer(t, msg.choices.toSet())) {
                    AnswerResult.ACCEPTED -> { link.out.trySend(PlayOut.Accepted(msg.choices)); liveTally(g) }
                    AnswerResult.NOT_OPEN -> link.out.trySend(PlayOut.Error("not_open"))
                    AnswerResult.BAD_CHOICE -> link.out.trySend(PlayOut.Error("bad_choice"))
                    AnswerResult.UNKNOWN_PLAYER -> link.out.trySend(PlayOut.Error("unknown_token"))
                }
            }
        }
    }

    // ——— Внутреннее: вызывается под lock ———

    private fun row(s: Standing) = PlayRow(s.name, s.score, s.rank)

    private fun me(g: QuizGame, token: String): PlayRow? {
        val name = g.rejoin(token) ?: return null
        return g.standings().firstOrNull { it.name == name }?.let(::row)
    }

    /** Слайд игры в зале в оформлении, которое выбрал сам набор вопросов ([QuizSettings.hallStyle]). */
    private fun showStyled(g: QuizGame, c: Content) = show(styled(g, c))

    private fun styled(g: QuizGame, c: Content): Content {
        if (g.quiz.settings.hallStyle != "paper") return c
        val paper = TextStyle(background = 0xFFF6F2E8, color = 0xFF1F1C17, shadow = false, outline = false)
        return when (c) {
            is QuizContent -> c.copy(style = paper)
            is TextContent -> c.copy(style = paper)
            else -> c
        }
    }

    private fun showLobby() {
        val g = game ?: return
        showStyled(g, TextContent(QuizTexts.joinHall(g.quiz.language, joinUrl, g.playerCount)))
    }

    private fun refreshLobby(g: QuizGame) {
        showLobby()
        for ((_, l) in links) if (l.token != null) l.out.trySend(PlayOut.Lobby(g.playerCount))
    }

    private var lastLive = 0L

    /** Опрос и облако слов: зал показывает ответы по мере прихода, но не чаще пяти раз в секунду. */
    private fun liveTally(g: QuizGame) {
        val q = g.question ?: return
        if (q.type != QuizTypes.POLL && q.type != QuizTypes.WORDCLOUD) return
        val now = clock()
        if (now - lastLive < LIVE_EVERY_MS) return
        lastLive = now
        val lang = g.quiz.language
        val limit = g.limitMillis
        showStyled(g, quizContent(q, g.index, g.total, (limit / 1000).toInt().takeIf { it > 0 }, QuizPhase.QUESTION,
            trueText = QuizTexts.trueText(lang), falseText = QuizTexts.falseText(lang), tally = g.tally(), lang = lang).copy(running = limit > 0, remainingMs = g.remainingMs() ?: 0))
    }

    private fun questionOpened(g: QuizGame) {
        val q = g.question ?: return
        val limit = g.limitMillis
        val lang = g.quiz.language
        lastLive = 0
        showStyled(g, quizContent(q, g.index, g.total, (limit / 1000).toInt().takeIf { it > 0 }, QuizPhase.QUESTION,
            trueText = QuizTexts.trueText(lang), falseText = QuizTexts.falseText(lang), lang = lang).copy(running = limit > 0))
        for ((_, l) in links) l.token?.let { t -> snapshot(g, t)?.let(l.out::trySend) }
        timer?.cancel()
        if (limit > 0) {
            val idx = g.index
            timer = scope.launch {
                delay(limit + QuizGame.ANSWER_GRACE_MS + 100)
                synchronized(lock) { val cur = game; if (cur != null && cur.index == idx && cur.phase == GamePhase.QUESTION) closeLocked(cur) }
            }
        }
    }

    private fun closeLocked(g: QuizGame): Boolean {
        if (!g.closeQuestion()) return false
        timer?.cancel()
        val q = g.question ?: return false
        val lang = g.quiz.language
        showStyled(g, quizContent(q, g.index, g.total, (g.limitMillis / 1000).toInt().takeIf { it > 0 }, QuizPhase.REVEAL,
            trueText = QuizTexts.trueText(lang), falseText = QuizTexts.falseText(lang), tally = g.tally(), lang = lang))
        for ((_, l) in links) l.token?.let { t -> snapshot(g, t)?.let(l.out::trySend) }
        return true
    }

    private fun finishedLocked(g: QuizGame) {
        val top = g.standings(5).map(::row)
        showStyled(g, TextContent(QuizTexts.boardHall(g.quiz.language, top, true)))
        for ((_, l) in links) l.token?.let { t -> l.out.trySend(PlayOut.End(top, me(g, t), g.playerCount)) }
    }

    private fun endLocked() {
        timer?.cancel()
        if (game != null) for ((_, l) in links) l.out.trySend(PlayOut.Closed)
        game = null
    }

    /** Что показывать игроку сейчас: для входа, возврата после обрыва и смены фазы. */
    private fun snapshot(g: QuizGame, token: String): PlayOut? = when (g.phase) {
        GamePhase.LOBBY -> PlayOut.Lobby(g.playerCount)
        GamePhase.QUESTION -> g.question?.let { q ->
            PlayOut.Question(g.index, g.total, if (q.type == QuizTypes.FILL) QuizText.fillMasked(q.text) else q.text, playOptions(q, g.quiz.language), q.type == QuizTypes.MULTIPLE,
                g.remainingMs() ?: 0, g.limitMillis, g.answerOf(token).toList(), q.type, playLefts(q), if (q.type == QuizTypes.FILL) QuizText.fillBlanks(q.text).size else 0,
                if (q.type == QuizTypes.WORDCLOUD) q.maxWords.coerceIn(1, 5) else 0)
        }
        GamePhase.REVEAL -> g.question?.let { q ->
            val r = g.resultOf(token)
            PlayOut.Reveal(g.correctChoices().toList(), g.answerOf(token).toList(), r?.correct ?: false, r?.earned ?: 0, r?.score ?: 0, r?.rank ?: 0,
                if (g.quiz.settings.showExplanations) q.explanation else "", g.index, g.total, if (q.type == QuizTypes.FILL) QuizText.fillMasked(q.text) else q.text,
                playOptions(q, g.quiz.language), solutionOf(q), QuizTypes.isScored(q.type), q.type)
        }
        GamePhase.FINISHED -> PlayOut.End(g.standings(5).map(::row), me(g, token), g.playerCount)
    }

    /** Что рисовать вариантами на телефоне: у order — перемешанные пункты (так же, как в зале), у match — правые части. */
    private fun playOptions(q: QuizQuestion, lang: String): List<PlayOption> = when (q.type) {
        QuizTypes.TRUE_FALSE -> listOf(PlayOption(QuizTypes.CHOICE_TRUE, QuizTexts.trueText(lang), "A"), PlayOption(QuizTypes.CHOICE_FALSE, QuizTexts.falseText(lang), "B"))
        QuizTypes.ORDER -> QuizText.stableShuffle(q.options, q.id).mapIndexed { i, o -> PlayOption(o.id, o.text, quizMark(i)) }
        QuizTypes.MATCH -> QuizText.stableShuffle(q.pairs, q.id).mapIndexed { i, p -> PlayOption(p.id, p.right, "${i + 1}") }
        QuizTypes.FILL, QuizTypes.INPUT, QuizTypes.WORDCLOUD -> emptyList()
        else -> q.options.mapIndexed { i, o -> PlayOption(o.id, o.text, quizMark(i)) }
    }

    private fun playLefts(q: QuizQuestion): List<PlayOption> =
        if (q.type == QuizTypes.MATCH) q.pairs.mapIndexed { i, p -> PlayOption(p.id, p.left, quizMark(i)) } else emptyList()

    /** Верный ответ словами для результата на телефоне. */
    private fun solutionOf(q: QuizQuestion): List<String> = when (q.type) {
        QuizTypes.ORDER -> q.options.map { it.text }
        QuizTypes.MATCH -> q.pairs.map { "${it.left} → ${it.right}" }
        QuizTypes.FILL -> QuizText.fillBlanks(q.text).map { it.joinToString(" / ") }
        QuizTypes.INPUT -> q.accepted
        else -> emptyList()
    }

    private companion object {
        const val CAPACITY = 32
        const val LIVE_EVERY_MS = 200L
    }
}
