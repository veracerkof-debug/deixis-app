package app.deixis.desktop

import app.deixis.core.FileStore
import app.deixis.core.Mode
import app.deixis.core.OutputLayout
import app.deixis.core.OverlayMotion
import app.deixis.core.Overlays
import app.deixis.core.overlaysVisible
import app.deixis.core.ScreenContent
import app.deixis.core.VideoCommand
import app.deixis.core.VideoContent
import app.deixis.core.VideoState
import app.deixis.core.style
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsDevice
import java.awt.Point
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.JPopupMenu
import javax.swing.SwingUtilities
import javax.swing.Timer

/** Как окно вывода занимает монитор. */
enum class WindowMode {
    /** Окно на рабочем столе — для проверки (`--windowed`). */
    WINDOWED,
    /** Полноэкранный режим системы: поверх панелей и меню. Только для мониторов зала без пульта. */
    EXCLUSIVE,
    /**
     * Полный экран macOS: окно в своём пространстве, меню и Dock выезжают у края, ⌘Q и ⌘Tab работают.
     * Так зал занимает монитор, на котором работает и оператор, и ничего не запирает.
     */
    NATIVE,
    /** Окно без рамки точно по монитору; по желанию поверх остальных окон. */
    COVER,
    /**
     * «Наложение»: прозрачное окно без рамки по монитору, поверх всех окон, без фокуса и без мыши —
     * под ним видна и работает другая программа. Без прозрачных окон в системе — сплошное, как «Титры».
     */
    OVERLAY,
}

/** Что окну вывода нужно от приёмника. */
interface OutputHost {
    val scope: CoroutineScope
    val snapshotDir: File?
    fun file(sha256: String): File?
    fun streamUrl(): String
    /** Кадры трансляции экрана прямо из приёмника этой программы (быстрый показ без плеера); null — нет. */
    fun streamFrames(): kotlinx.coroutines.flow.Flow<app.deixis.core.StreamSample>? = null
    /** Звук трансляции экрана из приёмника этой программы; null — нет. */
    fun streamAudio(): kotlinx.coroutines.flow.Flow<app.deixis.core.AudioChunk>? = null
    fun reportError(message: String?)
    /** Громкость видео по умолчанию, 0–100: настройка устройства из Dev (`core.deviceSettings`). */
    fun defaultVolume(): Int = 100
    fun reportVideo(state: VideoState?)
    fun quit()
    fun openOperator()
    /** Оператор попросил окно ([windowed] = true) или снова весь экран на этом мониторе. */
    fun setWindowed(windowId: String, windowed: Boolean)
    /** Меню по правой кнопке на мониторе оператора. */
    fun menu(windowId: String): JPopupMenu
}

/**
 * Окно вывода на одном мониторе со своей раскладкой. Видео играет только раскладка «Зал».
 * Пульт и сбои пульта сюда не попадают: окно рисует только [FrameState]; ошибка кадра даёт чёрный экран.
 */
class OutputWindow(
    val id: String,
    private var device: GraphicsDevice?,
    layout: OutputLayout,
    val mode: WindowMode,
    private val topmost: Boolean,
    private val focusable: Boolean,
    /**
     * Монитор, за которым сидит оператор (единственный или главный): мышь показывает курсор,
     * правая кнопка открывает меню, Esc уводит зал в окно. На остальных мониторах зала ничего этого нет.
     */
    val shared: Boolean,
    files: FileStore,
    private val host: OutputHost,
) {
    var layout: OutputLayout = layout
        private set

    /** Плотность полупрозрачного слоя «Наложения», 0–100 %. */
    var dim: Int = app.deixis.core.OVERLAY_DIM_DEFAULT
        set(v) { if (field == v) return; field = v; drawnKey = null; state?.let(::update) }

    /** Окно «Наложения» и система умеет прозрачные окна: кадр без чёрного фона. */
    private val see = mode == WindowMode.OVERLAY && device?.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT) == true

    /**
     * Главный проигрыватель зала: даёт звук и сообщает пульту ход видео и ошибки.
     * Остальные мониторы зала показывают то же без звука.
     */
    /**
     * Звук и ход видео — у первого монитора зала. Если первым стал другой монитор (основной отключили),
     * видео перезапускается со звуком, а не остаётся беззвучным.
     */
    var primary = false
        set(v) {
            if (field == v) return
            field = v
            if (video != null || playingSha != null) {
                releaseVideo()
                videoKey = null
            }
            screenAudio.stop()
            state?.let { s -> videoKey = null; update(s) }
        }

    private val frames = OutputFrames(files)
    private val overlayPainter = OverlayPainter(files)
    /** Что сейчас поверх показа в зале (уже с учётом «Чёрного» и «Заставки»). */
    private var overlays = Overlays()
    /** Появление и уход элементов слоя; кадр слоя берётся у него в миг перерисовки. */
    private val motion = OverlayMotion()
    private val overlayTimer = Timer(OVERLAY_TICK_MS) { tickOverlay() }
    /** Окно слоя над видео, когда VLC рисует в своё окно; null — не нужно или система не умеет прозрачных окон. */
    private var overlayWindow: OverlayWindow? = null
    private val frame = JFrame("Deixis").also(AppIcon::apply)
    private val cards = JPanel(CardLayout())
    private val slide = SlideView()
    /** Трансляция экрана с малой задержкой (FFmpeg напрямую); без FFmpeg трансляцию показывает VLC. */
    private val screen = ScreenView()
    /** Звук трансляции: играет только окно зала (как звук видео), пока трансляция на экране. */
    private val screenAudio = ScreenAudio()
    private var video: VideoPlayer? = null
    private var videoPane: VideoPane? = null
    private var playingSha: String? = null
    private var state: FrameState? = null
    private var drawnKey: Any? = null
    private var videoKey: Any? = null
    @Volatile private var renderSeq = 0L

    /**
     * Клавиши окна. Перехват до компонентов: фокус может быть где угодно внутри окна, в том числе на видео.
     * Выход — Ctrl+Q и ⌘Q; Esc — показ в окно (показ не прерывается), F11 и Ctrl+⌘F — обратно во весь экран.
     */
    private val keys = KeyEventDispatcher { e ->
        if (e.id != KeyEvent.KEY_PRESSED || !ownsEvent(e)) return@KeyEventDispatcher false
        val action = keyAction(e.keyCode, e.modifiersEx, mode, shared) ?: return@KeyEventDispatcher false
        when (action) {
            KeyAction.QUIT -> host.quit()
            KeyAction.OPERATOR -> host.openOperator()
            KeyAction.WINDOWED -> host.setWindowed(id, true)
            KeyAction.FULL_SCREEN -> host.setWindowed(id, false)
        }
        true
    }

    init {
        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
        frame.background = Color.BLACK
        cards.background = Color.BLACK
        cards.add(slide, CARD_SLIDE)
        cards.add(screen, CARD_SCREEN)
        frame.contentPane = cards
        // Полный экран macOS требует обычного окна с заголовком: система сама убирает рамку.
        if (mode == WindowMode.EXCLUSIVE || mode == WindowMode.COVER || mode == WindowMode.OVERLAY) frame.isUndecorated = true
        if (mode == WindowMode.OVERLAY) {
            // Без значка на панели задач и без фокуса: под окном работают как обычно.
            frame.type = java.awt.Window.Type.UTILITY
            if (see) {
                frame.background = Color(0, 0, 0, 0)
                cards.isOpaque = false
                slide.isOpaque = false
                screen.isOpaque = false
            } else app.deixis.diag.Log.w("overlay", "система не умеет прозрачные окна на этом мониторе: наложение — на чёрном")
        }
        // На выводе курсора нет; на мониторе оператора он появляется, когда двигают мышь. Над «Наложением» —
        // курсор программы под ним.
        if (mode != WindowMode.WINDOWED && mode != WindowMode.OVERLAY) frame.cursor = HIDDEN_CURSOR
        if (mode == WindowMode.NATIVE) MacScreen.allowFullScreen(frame)
        // Окна на мониторах зала не забирают фокус у пульта: щелчок по пульту не сворачивает зал.
        frame.focusableWindowState = focusable
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keys)
        frame.addWindowListener(object : java.awt.event.WindowAdapter() {
            // Крестик, Alt+F4, ⌘W: окно, с которым работает оператор, закрывается вместе с программой.
            override fun windowClosing(e: java.awt.event.WindowEvent?) { if (focusable) host.quit() }
        })
        if (shared && mode != WindowMode.OVERLAY) listenMouse(slide)
        slide.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent?) { drawnKey = null; state?.let { applyBackdrop(it); redraw(it) } }
        })
        place()
    }


    private fun ownsEvent(e: KeyEvent): Boolean {
        val c = e.component ?: return false
        return c === frame || SwingUtilities.getWindowAncestor(c) === frame
    }

    /** Курсор виден, пока мышь движется; правая кнопка (и Ctrl+щелчок на Маке) — меню; двойной щелчок — окно или весь экран. */
    private fun listenMouse(c: Component) {
        val l = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) = showCursor()
            override fun mouseDragged(e: MouseEvent) = showCursor()
            override fun mousePressed(e: MouseEvent) { showCursor(); if (e.isPopupTrigger) popup(e) }
            override fun mouseReleased(e: MouseEvent) { if (e.isPopupTrigger) popup(e) }
            override fun mouseClicked(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e) && clickExit(e.x, e.y)) return
                if (SwingUtilities.isLeftMouseButton(e) && e.clickCount == 2) host.setWindowed(id, mode != WindowMode.WINDOWED)
            }
        }
        c.addMouseListener(l)
        c.addMouseMotionListener(l)
    }

    private val cursorTimer = Timer(CURSOR_HIDE_MS) { if (mode != WindowMode.WINDOWED && menuOpen?.isVisible != true) frame.cursor = HIDDEN_CURSOR }
        .apply { isRepeats = false }

    private fun showCursor() {
        if (mode == WindowMode.WINDOWED) return
        if (frame.cursor !== Cursor.getDefaultCursor()) frame.cursor = Cursor.getDefaultCursor()
        cursorTimer.restart()
    }

    private var menuOpen: JPopupMenu? = null

    private fun popup(e: MouseEvent) {
        menuOpen?.isVisible = false
        val m = host.menu(id)
        menuOpen = m
        m.show(e.component, e.x, e.y)
    }

    /** Курсор сейчас виден (для проверки). */
    internal val cursorVisible: Boolean get() = frame.cursor !== HIDDEN_CURSOR

    /** Видеофон (для проверки). */
    internal val backdropForTest: BackgroundVideo? get() = backdrop

    /** Окно Swing (для проверки). */
    internal val window: JFrame get() = frame

    /** Открытое меню (для проверки). */
    internal val openMenu: JPopupMenu? get() = menuOpen?.takeIf { it.isVisible }

    private fun place() {
        val d = device
        when {
            mode == WindowMode.WINDOWED || d == null -> {
                frame.setSize(WINDOWED_WIDTH, WINDOWED_HEIGHT)
                if (d == null) frame.setLocationRelativeTo(null) else {
                    val b = d.defaultConfiguration.bounds
                    frame.setLocation(b.x + (b.width - WINDOWED_WIDTH) / 2, b.y + (b.height - WINDOWED_HEIGHT) / 2)
                }
                frame.isVisible = true
            }
            mode == WindowMode.NATIVE -> {
                // Сначала обычное окно посреди монитора: весь монитор оно займёт, только перейдя в полный экран.
                val b = d.defaultConfiguration.bounds
                frame.setBounds(b.x + (b.width - WINDOWED_WIDTH) / 2, b.y + (b.height - WINDOWED_HEIGHT) / 2, WINDOWED_WIDTH, WINDOWED_HEIGHT)
                frame.isVisible = true
                // Окно должно успеть появиться на экране, иначе система не переводит его в полный экран.
                // Если полный экран macOS недоступен, окно остаётся по размеру монитора — с меню и Dock, но не запертым.
                Timer(NATIVE_DELAY_MS) {
                    if (frame.isDisplayable && !MacScreen.toggleFullScreen(frame)) System.err.println("Полный экран macOS недоступен: окно по размеру монитора")
                }.apply { isRepeats = false }.start()
            }
            mode == WindowMode.OVERLAY -> {
                frame.bounds = d.defaultConfiguration.bounds
                frame.isAlwaysOnTop = true
                frame.focusableWindowState = false
                frame.isVisible = true
                SwingUtilities.invokeLater { if (frame.isDisplayable && ClickThrough.apply(frame)) app.deixis.diag.Log.i("overlay", "наложение на ${d.iDstring}: мышь проходит к программе под ним") }
            }
            mode == WindowMode.EXCLUSIVE -> {
                frame.bounds = d.defaultConfiguration.bounds
                frame.isVisible = true
                if (d.isFullScreenSupported) d.fullScreenWindow = frame
            }
            else -> {
                frame.bounds = d.defaultConfiguration.bounds
                frame.isAlwaysOnTop = topmost
                frame.isVisible = true
            }
        }
    }

    /** Монитор переподключили или сменили разрешение: окно встаёт на его новое место. */
    fun moveTo(d: GraphicsDevice) {
        val old = device
        if (old === d && frame.bounds == d.defaultConfiguration.bounds) return
        if (old != null && old.fullScreenWindow === frame) old.fullScreenWindow = null
        device = d
        place()
    }

    fun setLayout(l: OutputLayout) {
        if (l == layout) return
        layout = l
        if (l != OutputLayout.HALL) { releaseVideo(); releaseBackdrop() }
        drawnKey = null
        videoKey = null
        state?.let(::update)
    }

    /** Окно зала спрятано: Deixis ушёл с экрана, на мониторе то, что под ним (рабочий стол, другая программа). */
    private var away = false

    /** Кнопка «Выйти» на экране подключения ждёт подтверждения (первый щелчок был). */
    private var askingExit = false
    private val askTimer = Timer(EXIT_ASK_MS) { setAsking(false) }.apply { isRepeats = false }

    private fun setAsking(v: Boolean) {
        if (askingExit == v) return
        askingExit = v
        if (v) askTimer.restart() else askTimer.stop()
        state?.let(::update)
    }

    /** Кнопка есть только у экрана подключения зала; вопрос — пока оператор не ответил или не прошло [EXIT_ASK_MS]. */
    private fun withExit(s: FrameState): FrameState {
        val idle = s.idle ?: return s
        if (idle.exit == IdleExit.NONE) return s
        val want = if (layout == OutputLayout.HALL && askingExit) IdleExit.ASK else IdleExit.BUTTON
        return if (idle.exit == want) s else s.copy(idle = idle.copy(exit = want))
    }

    /** Щелчок по «Выйти» / «Отмена» / «Закрыть»; true — щелчок попал в кнопку. */
    private fun clickExit(x: Int, y: Int): Boolean {
        val s = state ?: return false
        val idle = s.idle ?: return false
        if (layout != OutputLayout.HALL || s.content != null || idle.exit == IdleExit.NONE) return false
        val hit = ExitLayout.buttons(slide.width, slide.height, idle.exit == IdleExit.ASK).firstOrNull { it.contains(x, y) } ?: return false
        when (hit.kind) {
            ExitLayout.Kind.EXIT -> setAsking(true)
            ExitLayout.Kind.CANCEL -> setAsking(false)
            ExitLayout.Kind.CLOSE -> host.quit()
        }
        return true
    }

    /** Новое состояние показа. Зал и титры перерисовываются, только если изменилось то, что они показывают. */
    fun update(raw: FrameState) {
        val s = withExit(raw)
        state = s
        // «Уйти с экранов» прячет окно зала целиком; любой показ или другой режим — окно на месте, как было.
        val leave = layout == OutputLayout.HALL && s.mode == Mode.AWAY
        if (leave != away) {
            away = leave
            if (leave) {
                device?.takeIf { it.fullScreenWindow === frame }?.fullScreenWindow = null
                frame.isVisible = false
            } else place()
        }
        if (layout == OutputLayout.HALL) slide.area = s.area
        if (layout == OutputLayout.HALL) { slide.light = s.light; KeepAwake.hold(this, s.light?.on == true) }
        if (layout == OutputLayout.HALL) {
            val vk = s.content to s.mode
            if (vk != videoKey) { videoKey = vk; applyVideo(s) }
        }
        // Отсчёт перерисовывается, когда меняется его строка; остальное — когда меняется показ.
        val key: Any = when (layout) {
            OutputLayout.HALL -> listOf(s.content, s.mode, s.idle, s.countdownText, s.logo, s.logoImage, s.light != null)
            OutputLayout.STAGE -> listOf(s.copy(now = s.now / 1000), s.countdownText)
            OutputLayout.OVERLAY -> listOf(s.content, s.mode, s.countdownText, dim)
            else -> s.content to s.mode
        }
        if (key != drawnKey) { drawnKey = key; applyBackdrop(s); redraw(s) }
        // «Чёрный» и «Заставка» убирают слой сразу, без ухода; остальное — плавно.
        val visible = (layout == OutputLayout.HALL || layout == OutputLayout.OVERLAY) && overlaysVisible(s.mode)
        setOverlays(if (visible) s.overlays else Overlays(), instant = !visible)
    }

    private fun paintOverlay(g: Graphics2D, w: Int, h: Int) {
        val now = System.currentTimeMillis()
        overlayPainter.paint(g, w.toFloat(), h.toFloat(), motion.frame(now), now)
    }

    private fun setOverlays(o: Overlays, instant: Boolean = false) {
        if (o == overlays) return
        overlays = o
        motion.update(o, System.currentTimeMillis(), instant)
        placeOverlay()
        tickOverlay()
    }

    /** Перерисовка слоя и частота следующей: пока что-то движется — каждый кадр, стоит — реже или никогда. */
    private fun tickOverlay() {
        val f = motion.frame(System.currentTimeMillis())
        val tick = overlayPainter.tickMs(f)
        if (tick == null) overlayTimer.stop() else if (!overlayTimer.isRunning || overlayTimer.delay != tick) {
            overlayTimer.delay = tick; overlayTimer.initialDelay = tick; overlayTimer.restart()
        }
        // Ушёл последний элемент: слой больше не нужен ни в окне, ни поверх видео.
        if (f.isEmpty && overlays.isEmpty) placeOverlay()
        repaintOverlay()
    }

    /**
     * Где рисуется слой: на кадре слайда, поверх кадра видео на Маке, а когда VLC рисует в своё окно —
     * в прозрачном окне над ним. Без прозрачных окон (Linux без композитора) над видео слоя нет.
     */
    private fun placeOverlay() {
        val pane = videoPane
        val overVideo = pane != null && pane.isVisible && video?.nativeWindow == true
        // Слой нужен, пока в нём что-то есть или ещё уходит.
        val active = !overlays.isEmpty || !motion.frame(System.currentTimeMillis()).isEmpty
        val needWindow = overVideo && active && OverlayWindow.supported(frame)
        if (needWindow && overlayWindow == null) overlayWindow = OverlayWindow(frame) { g, w, h -> paintOverlay(g, w, h) }
        overlayWindow?.let { it.showing = needWindow }
        slide.overlay = if (!active) null else { g, w, h -> paintOverlay(g, w, h) }
        screen.overlay = if (!active) null else { g, w, h -> paintOverlay(g, w, h) }
        pane?.let { p -> p.overlay = if (!active || video?.nativeWindow == true) null else { g -> paintOverlay(g, p.width, p.height) } }
    }

    private fun repaintOverlay() {
        slide.repaint()
        if (playingSha == FAST_STREAM) screen.repaint()
        videoPane?.repaint()
        overlayWindow?.repaintLayer()
    }

    fun videoCommand(cmd: VideoCommand) {
        if (playingSha != null && playingSha != STREAM && playingSha != FAST_STREAM) video?.apply(cmd)
    }

    /** Ход видео для пульта; null — сейчас не идёт файл. */
    fun videoState(): VideoState? = if (playingSha != null && playingSha != STREAM && playingSha != FAST_STREAM) video?.state() else null

    private fun ensureVideo() {
        if (video != null) return
        val v = VideoPlayer(
            onError = { msg -> if (playingSha == STREAM) restartStream() else { if (primary) host.reportError(msg); showSlide() } },
            onFinished = { if (playingSha == STREAM) restartStream() else if (primary) host.reportVideo(video?.state()) },
        )
        video = v
        v.defaultVolume = { host.defaultVolume() }
        v.view?.let { it.background = Color.BLACK }
        val pane = VideoPane(v)
        videoPane = pane
        cards.add(pane, CARD_VIDEO)
        cards.revalidate()
        v.surface?.let { s -> s.isFocusable = false; if (shared) listenMouse(s) }
    }

    private fun releaseVideo() {
        val v = video ?: return
        runCatching { v.stop() }
        videoPane?.let { cards.remove(it) }
        videoPane = null
        runCatching { v.release() }
        video = null
        playingSha = null
        showSlide()
    }

    /** Слой сейчас (для проверки). */
    internal val overlaysForTest: Overlays get() = overlays

    private fun applyVideo(s: FrameState) {
        if (primary) host.reportError(null)
        val content = s.content
        // Звук трансляции — в колонки зала, пока трансляция видна; «Чёрный», «Логотип» и уход — тишина.
        if (primary && content is ScreenContent && s.mode == Mode.NORMAL) host.streamAudio()?.let { screenAudio.start(host.scope, it) }
        else screenAudio.stop()
        // Трансляция экрана — быстрым путём, если на компьютере есть FFmpeg (в установщике он есть): кадр сразу на экран.
        if (content is ScreenContent && fastScreen()) {
            if (playingSha != null && playingSha != FAST_STREAM) { video?.stop(); if (primary && playingSha != STREAM) host.reportVideo(null) }
            if (playingSha != FAST_STREAM) {
                playingSha = FAST_STREAM
                host.streamFrames()?.let { frames -> screen.start(host.scope, frames) { screenFailed = true; state?.let(::applyVideo) } }
            }
            // «Чёрный» и «Логотип» закрывают трансляцию, но поток не рвут: картинка вернётся сразу.
            if (s.mode == Mode.NORMAL) showScreen() else showSlide()
            return
        }
        if (playingSha == FAST_STREAM) { screen.stop(); playingSha = null }
        // VLC запускается, только когда понадобился: программа без видео не зависит от него вовсе.
        if (content is VideoContent || content is ScreenContent) ensureVideo()
        val v = video
        if (content is VideoContent) {
            if (v == null || !v.available) {
                if (primary) host.reportError("На этом компьютере не найден VLC: видео показать нельзя")
                playingSha = null
                showSlide()
                return
            }
            if (playingSha != content.file.sha256) {
                val file = host.file(content.file.sha256)
                if (file == null) { if (primary) host.reportError("Нет файла «${content.file.name}»"); return }
                playingSha = content.file.sha256
                videoPane?.reset()
                // Монитор подключили посреди фильма: он подхватывает с того же места.
                v.play(file, content.file.name, content.loop, s.video?.positionMs ?: content.startMs, audio = primary)
            }
            // Как кадр ложится на экран и чем заполнены поля — меняется и без перезапуска фильма.
            videoPane?.let { p -> p.fit = content.fit; p.backdrop = content.backdrop; p.backdropColor = content.backdropColor }
            if (s.mode == Mode.NORMAL) { v.unhide(); showVideo() } else { v.hide(); showSlide() }
        } else if (content is ScreenContent && v != null && v.available) {
            if (playingSha != STREAM) {
                if (playingSha != null && primary) host.reportVideo(null)
                playingSha = STREAM
                v.playStream(host.streamUrl())
            }
            // «Чёрный» и «Логотип» закрывают трансляцию, но поток не рвут: картинка вернётся сразу.
            videoPane?.let { p -> p.fit = app.deixis.core.VideoFit.FIT; p.backdrop = app.deixis.core.VideoBackdrop.BLACK }
            if (s.mode == Mode.NORMAL) showVideo() else showSlide()
        } else {
            if (content is ScreenContent && primary) host.reportError("На этом компьютере не найден VLC: трансляцию экрана показать нельзя")
            if (playingSha != null) { v?.stop(); playingSha = null; if (primary) host.reportVideo(null) }
            showSlide()
        }
    }

    /** Поток экрана закончился (смена размера, сбой): открыть заново, пока трансляция на экране. */
    private fun restartStream() {
        Timer(STREAM_RESTART_MS) {
            if (playingSha == STREAM && state?.content is ScreenContent) video?.playStream(host.streamUrl())
        }.apply { isRepeats = false }.start()
    }

    private fun showVideo() { (cards.layout as CardLayout).show(cards, CARD_VIDEO); placeOverlay() }

    private fun showSlide() { (cards.layout as CardLayout).show(cards, CARD_SLIDE); placeOverlay() }

    private fun showScreen() { (cards.layout as CardLayout).show(cards, CARD_SCREEN); placeOverlay() }

    /** Сбой быстрого показа (нет библиотек, ошибка декодера) — до конца работы программы трансляцию ведёт VLC. */
    private var screenFailed = false

    private fun fastScreen(): Boolean = !screenFailed && host.streamFrames() != null && LowLatencyDecoder.available

    private fun redraw(s: FrameState) {
        val w = slide.width.takeIf { it > 0 } ?: return
        val h = slide.height.takeIf { it > 0 } ?: return
        // Кадр в настоящих пикселях монитора: при масштабе 150 % текст не размывается.
        val scale = slide.graphicsConfiguration?.defaultTransform?.scaleX?.takeIf { it > 0 } ?: 1.0
        val pw = (w * scale).toInt()
        val ph = (h * scale).toInt()
        val seq = ++renderSeq
        val l = layout
        // Кадр готовится в фоне: тяжёлая страница PDF не должна подвешивать окно.
        host.scope.launch {
            // Пока кадр ждал очереди, пришёл более новый: этот не рисуется (быстрое листание тяжёлого PDF
            // и обратный отсчёт с долями секунды не копят отставание в зале).
            if (renderSeq != seq) return@launch
            val img = try {
                synchronized(frames) { if (renderSeq != seq) null else frames.render(l, pw, ph, s, dim) } ?: return@launch
            } catch (e: Throwable) {
                if (primary || l != OutputLayout.HALL) host.reportError(e.message ?: "Не удалось показать файл")
                // «Наложение» при сбое — прозрачное: под ним то, что на мониторе, а не чёрный экран поверх работы.
                BufferedImage(pw, ph, if (l == OutputLayout.OVERLAY && see) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB).also { blank ->
                    if (l == OutputLayout.CHROMA) blank.createGraphics().run { color = Color(OutputTokens.CHROMA_ARGB.toInt(), true); fillRect(0, 0, pw, ph); dispose() }
                }
            }
            host.snapshotDir?.let { dir ->
                dir.mkdirs()
                withContext(Dispatchers.IO) { ImageIO.write(img, "png", File(dir, "frame-${l.name.lowercase()}-${System.currentTimeMillis()}.png")) }
            }
            withContext(Dispatchers.Swing) { if (renderSeq == seq) slide.frame = img }
        }
    }

    private fun releaseBackdrop() {
        runCatching { backdrop?.release() }
        runCatching { sceneBackdrop?.release() }
        backdrop = null
        sceneBackdrop = null
        slide.backdrop = null
    }

    fun dispose() {
        screen.stop()
        slide.light = null
        KeepAwake.hold(this, false)
        screenAudio.stop()
        overlayTimer.stop()
        overlayWindow?.dispose()
        overlayWindow = null
        releaseBackdrop()
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keys)
        cursorTimer.stop()
        menuOpen?.isVisible = false
        releaseVideo()
        device?.let { if (it.fullScreenWindow === frame) it.fullScreenWindow = null }
        frame.dispose()
    }

    /** Окно невидимо сейчас же; освобождение — потом ([release], [dispose]). Только в потоке окон. */
    fun hideNow() {
        overlayWindow?.dispose()
        frame.isVisible = false
    }

    /** Освобождение при выходе из приложения (не из потока окна). */
    fun release() {
        runCatching { video?.release() }
        runCatching { backdrop?.release() }
        runCatching { sceneBackdrop?.release() }
        video = null
        backdrop = null
        sceneBackdrop = null
        slide.backdrop = null
    }

    /**
     * Кадр слайда; под ним — видеофон, если он есть (кадр видео по размеру экрана с обрезкой краёв, как фото фона).
     * Смена видеофона — плавная: прежний кадр растворяется за [FADE_MS].
     */
    private class SlideView : JPanel() {
        var frame: BufferedImage? = null
            set(value) { field = value; repaint() }
        var backdrop: Backdrop? = null
        /**
         * Светильник: пока задан, окно — сплошной цвет по [LightEngine], поверх всего остального (кадра, слоя, видеофона).
         * Живые режимы перерисовываются по таймеру, неподвижные — один раз.
         */
        var light: app.deixis.core.light.LightState? = null
            set(v) {
                if (field == v) return
                field = v
                if (v != null && v.on && v.mode.animated) { if (!lightTimer.isRunning) lightTimer.start() } else lightTimer.stop()
                repaint()
            }
        private val lightClock = app.deixis.core.light.LightClock()
        private val lightTimer = Timer(LIGHT_TICK_MS) { repaint() }
        /** Область показа: весь кадр зала переносится в четырёхугольник; null — на весь экран. */
        var area: app.deixis.core.ProjectionArea? = null
            set(v) { if (field != v) { field = v; repaint() } }
        private var areaBuf: BufferedImage? = null
        private var areaOut: BufferedImage? = null
        /** Слой поверх показа: рисуется поверх кадра при каждой перерисовке, кадр слайда не пересчитывается. */
        var overlay: ((Graphics2D, Int, Int) -> Unit)? = null
            set(v) { field = v; repaint() }
        private var fadeFrom: BufferedImage? = null
        private var fadeStart = 0L
        private val fadeTimer = Timer(FADE_TICK_MS) { repaint(); if (System.currentTimeMillis() - fadeStart > FADE_MS) { fadeFrom = null; (it.source as Timer).stop() } }

        init { background = Color.BLACK; isDoubleBuffered = true }

        /** Видеофон меняется: запомнить последний кадр прежнего и растворить его поверх нового. */
        fun fadeOut() {
            fadeFrom = backdrop?.frame?.let { f -> BufferedImage(f.width, f.height, BufferedImage.TYPE_INT_RGB).also { it.createGraphics().apply { drawImage(f, 0, 0, null); dispose() } } }
            fadeStart = System.currentTimeMillis()
            if (fadeFrom != null) fadeTimer.restart()
        }

        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            val a = area
            if (a != null && width > 0 && height > 0 && paintArea(g as Graphics2D, a)) return
            paintAll(g as Graphics2D)
        }

        /** Картинка зала рисуется в буфер, потом переносится в область; false — область негодна, рисуем как обычно. */
        private fun paintArea(g: Graphics2D, a: app.deixis.core.ProjectionArea): Boolean = try {
            val w = width; val h = height
            val buf = areaBuf?.takeIf { it.width == w && it.height == h } ?: BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { areaBuf = it }
            val out = areaOut?.takeIf { it.width == w && it.height == h } ?: BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { areaOut = it }
            val bg = buf.createGraphics()
            try { bg.color = Color.BLACK; bg.fillRect(0, 0, w, h); paintAll(bg) } finally { bg.dispose() }
            val src = (buf.raster.dataBuffer as java.awt.image.DataBufferInt).data
            val dst = (out.raster.dataBuffer as java.awt.image.DataBufferInt).data
            val done = app.deixis.core.QuadWarp.warp(src, w, h, dst, w, h, a)
            if (done) g.drawImage(out, 0, 0, null)
            if (done && a.grid) drawGrid(g, a)
            done
        } catch (e: Throwable) { false }

        /** Сетка настройки поверх области: по ней подгоняют углы к предмету. */
        private fun drawGrid(g: Graphics2D, a: app.deixis.core.ProjectionArea) {
            val w = width.toDouble(); val h = height.toDouble()
            fun pt(u: Double, v: Double): Pair<Double, Double> {
                val tx = a.x(0) + (a.x(1) - a.x(0)) * u; val ty = a.y(0) + (a.y(1) - a.y(0)) * u
                val bx = a.x(3) + (a.x(2) - a.x(3)) * u; val by = a.y(3) + (a.y(2) - a.y(3)) * u
                return (tx + (bx - tx) * v) * w to (ty + (by - ty) * v) * h
            }
            g.color = Color(255, 255, 255, 200)
            g.stroke = java.awt.BasicStroke(2f)
            for (i in 0..GRID_N) {
                val t = i.toDouble() / GRID_N
                val a1 = pt(t, 0.0); val a2 = pt(t, 1.0)
                g.drawLine(a1.first.toInt(), a1.second.toInt(), a2.first.toInt(), a2.second.toInt())
                val b1 = pt(0.0, t); val b2 = pt(1.0, t)
                g.drawLine(b1.first.toInt(), b1.second.toInt(), b2.first.toInt(), b2.second.toInt())
            }
        }

        private fun paintAll(g2: Graphics2D) {
            light?.let { l ->
                g2.color = Color(app.deixis.core.light.LightEngine.color(l, lightClock.time(l, System.currentTimeMillis())))
                g2.fillRect(0, 0, width, height)
                return
            }
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            backdrop?.frame?.let { cover(g2, it) }
            fadeFrom?.let { f ->
                val a = (1f - (System.currentTimeMillis() - fadeStart).toFloat() / FADE_MS).coerceIn(0f, 1f)
                g2.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, a)
                cover(g2, f)
                g2.composite = java.awt.AlphaComposite.SrcOver
            }
            frame?.let { g2.drawImage(it, 0, 0, width, height, null) }
            overlay?.invoke(g2, width, height)
        }

        private fun cover(g: Graphics2D, img: BufferedImage) {
            val s = maxOf(width.toDouble() / img.width, height.toDouble() / img.height)
            val dw = (img.width * s).toInt()
            val dh = (img.height * s).toInt()
            g.drawImage(img, (width - dw) / 2, (height - dh) / 2, dw, dh, null)
        }

        private companion object {
            const val FADE_MS = 500L
            const val FADE_TICK_MS = 30
            /** Живой светильник перерисовывается 25 раз в секунду: хватает для плавности и не греет слабый компьютер. */
            const val LIGHT_TICK_MS = 40
            const val GRID_N = 8
        }
    }

    // Видеофон: живёт, пока у слайдов тот же фон; только на мониторах «Зал».
    private var backdrop: BackgroundVideo? = null

    // Живой фон (сцена): считается самим компьютером; слабее видеофона.
    private var sceneBackdrop: SceneBackdrop? = null

    private fun applyBackdrop(s: FrameState) {
        val hall = layout == OutputLayout.HALL && (s.mode == Mode.NORMAL || s.mode == Mode.CLEAR)
        val style = s.content?.style
        val ref = style?.backgroundVideo?.takeIf { layout == OutputLayout.HALL && s.mode != Mode.BLACK && s.mode != Mode.LOGO }
        applySceneBackdrop(style?.backgroundScene?.takeIf { hall && ref == null }, s)
        val b = backdrop
        if (ref == null) {
            if (b?.playingSha != null) { slide.fadeOut(); b.stop() }
            return
        }
        val file = host.file(ref.sha256) ?: return
        val bg = b ?: BackgroundVideo { slide.repaint() }.also { backdrop = it; slide.backdrop = it }
        if (!bg.available) return
        if (bg.playingSha != null && bg.playingSha != ref.sha256) slide.fadeOut()
        bg.play(file, ref.sha256)
    }

    private fun applySceneBackdrop(bg: app.deixis.core.SceneBackground?, s: FrameState) {
        val sb = sceneBackdrop
        val known = bg != null && app.deixis.core.effects.SceneText.sceneFor(bg) != null
        if (!known) {
            sb?.stop()
            if (slide.backdrop === sb) slide.backdrop = backdrop?.takeIf { it.playingSha != null }
            return
        }
        val w = slide.width.takeIf { it > 0 } ?: return
        val h = slide.height.takeIf { it > 0 } ?: return
        val live = sb ?: SceneBackdrop { slide.repaint() }.also { sceneBackdrop = it }
        slide.backdrop = live
        live.show(bg!!, w, h, frames.textBox(w, h, s.content))
    }

    internal companion object {
        const val CARD_SLIDE = "slide"
        const val CARD_VIDEO = "video"
        const val CARD_SCREEN = "screen-fast"
        /** Трансляция идёт быстрым путём (FFmpeg напрямую), а не через VLC. */
        const val FAST_STREAM = "screen-fast"
        /** Метка в playingSha: в проигрывателе идёт трансляция экрана, а не файл. */
        const val STREAM = "screen"
        const val STREAM_RESTART_MS = 300
        /** Слой без движения перерисовывать не нужно; таймер берёт частоту у [OverlayPainter.tickMs]. */
        const val OVERLAY_TICK_MS = 500
        const val WINDOWED_WIDTH = 960
        const val WINDOWED_HEIGHT = 540
        const val CURSOR_HIDE_MS = 2_000
        /** Вопрос «Выйти?» на экране подключения гаснет сам. */
        const val EXIT_ASK_MS = 8_000
        const val NATIVE_DELAY_MS = 300
        val HIDDEN_CURSOR: Cursor = Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "none")
    }
}

enum class KeyAction { QUIT, OPERATOR, WINDOWED, FULL_SCREEN }

/**
 * Что делает клавиша в окне вывода. Выход и пульт — на любом окне с фокусом; Esc, F11 и Ctrl+⌘F — только
 * на мониторе оператора, где зал можно увести в окно, не обрывая показ.
 */
fun keyAction(code: Int, mods: Int, mode: WindowMode, shared: Boolean): KeyAction? {
    val ctrl = mods and KeyEvent.CTRL_DOWN_MASK != 0
    val meta = mods and KeyEvent.META_DOWN_MASK != 0
    val command = ctrl || meta
    return when {
        code == KeyEvent.VK_Q && command -> KeyAction.QUIT
        code == KeyEvent.VK_O && command -> KeyAction.OPERATOR
        !shared -> null
        code == KeyEvent.VK_ESCAPE && mode != WindowMode.WINDOWED -> KeyAction.WINDOWED
        code == KeyEvent.VK_F11 || (code == KeyEvent.VK_F && ctrl && meta) ->
            if (mode == WindowMode.WINDOWED) KeyAction.FULL_SCREEN else KeyAction.WINDOWED
        else -> null
    }
}
