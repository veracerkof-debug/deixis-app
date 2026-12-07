package app.deixis.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import app.deixis.core.AdminCodeInfo
import app.deixis.core.QR_MAX
import app.deixis.core.QrKind
import app.deixis.core.QrOverlay
import app.deixis.core.QrPosition
import app.deixis.core.QrSize
import app.deixis.core.QrTargets
import app.deixis.core.qr
import app.deixis.core.withQr
import app.deixis.core.withoutQr
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val KINDS = listOf(QrKind.CLASS, QrKind.WATCH, QrKind.BOOK, QrKind.CUSTOM)
private val SIZES = listOf(QrSize.S, QrSize.M, QrSize.L, QrSize.FULL)
private val POSITIONS = listOf(QrPosition.TOP_LEFT, QrPosition.TOP_RIGHT, QrPosition.BOTTOM_LEFT, QrPosition.BOTTOM_RIGHT, QrPosition.CENTER)
private const val MS_IN_MINUTE = 60_000L

/**
 * «QR на экране»: слой поверх показа, как плашка и часы. Содержание — класс, трансляция, учебник или свой текст;
 * размер, место и подпись — у каждого кода свои. Ниже — секретный QR учителя: только на пульте, не в зал.
 */
@Composable
fun QrOverlaySection(c: Controller, ui: Ui) {
    val o by c.overlays.collectAsState()
    val watch by c.viewUrl.collectAsState()
    val classCode by c.classCode.collectAsState()
    var code by remember(classCode) { mutableStateOf(classCode.orEmpty()) }
    var custom by remember { mutableStateOf(o.qr(QrKind.CUSTOM)?.text.orEmpty()) }

    GHead(QL.head)
    Note(QL.note)
    Group {
        KINDS.forEachIndexed { i, kind ->
            if (i > 0) Sep(T.gutter)
            val q = o.qr(kind)
            val target = QrTargets.text(kind, QrTargets.baseOf(watch), watch, code.takeIf { kind == QrKind.CLASS }, custom.takeIf { kind == QrKind.CUSTOM })
            SwitchRow(QL.title(kind), q != null, sub = (q?.text ?: target)?.takeIf { kind != QrKind.CUSTOM || q != null }) { on ->
                when {
                    !on -> c.setOverlays(o.withoutQr(kind))
                    kind == QrKind.CUSTOM && custom.isBlank() -> ui.toast(QL.needText)
                    target == null -> ui.toast(if (kind == QrKind.CUSTOM) QL.tooLong else QL.noAddress)
                    else -> {
                        val next = o.withQr(QrOverlay(kind, target, QL.caption(kind).ifBlank { null }, defaultSize(o), defaultPosition(o)))
                        if (next == null) ui.toast(QL.tooMany) else c.setOverlays(next)
                    }
                }
            }
        }
    }
    Field(code, QL.classCode, keyboard = KeyboardType.Number) { v -> code = v.filter { it.isDigit() }.take(CODE_MAX) }
    Field(custom, QL.customHint) { custom = it }
    // Адрес мог смениться (другой экран, новый код класса): живые QR пересобираются под него одной кнопкой.
    for (q in o.qrs) QrItemEditor(c, ui, q, QrTargets.text(q.kind, QrTargets.baseOf(watch), watch, code.takeIf { q.kind == QrKind.CLASS }, custom.takeIf { q.kind == QrKind.CUSTOM }))
    if (o.qrs.isNotEmpty()) Pill(QL.removeAll) { c.setOverlays(o.copy(qrs = emptyList())) }

    val guest by c.guest.collectAsState()
    if (!guest) {
        TeacherQr(c, ui)
        GuestInvite(c, ui)
    }
}

/** Умолчания нового QR: один — средний в правом нижнем углу; следующие встают в тот же угол рядом. */
private fun defaultSize(o: app.deixis.core.Overlays) = if (o.qrs.isEmpty()) QrSize.M else o.qrs.first().size
private fun defaultPosition(o: app.deixis.core.Overlays) = o.qrs.firstOrNull()?.position ?: QrPosition.BOTTOM_RIGHT
private const val CODE_MAX = 8

@Composable
private fun QrItemEditor(c: Controller, ui: Ui, q: QrOverlay, fresh: String?) {
    var caption by remember(q.kind) { mutableStateOf(q.caption.orEmpty()) }
    val o by c.overlays.collectAsState()
    GHead(QL.title(q.kind))
    Seg(SIZES.map { if (it == QrSize.FULL) QL.fullScreen else it.name }, SIZES.indexOf(q.size), Modifier.fillMaxWidth(), scroll = true) { i ->
        c.setOverlays(o.copy(qrs = o.qrs.map { if (it.kind == q.kind) it.copy(size = SIZES[i]) else it }))
    }
    Seg(POSITIONS.map(::positionName), POSITIONS.indexOf(q.position), Modifier.fillMaxWidth(), scroll = true) { i ->
        c.setOverlays(o.copy(qrs = o.qrs.map { if (it.kind == q.kind) it.copy(position = POSITIONS[i]) else it }))
    }
    Field(caption, QL.captionHint) { caption = it }
    Row(horizontalArrangement = Arrangement.spacedBy(T.gapXs)) {
        if (caption.trim() != q.caption.orEmpty().trim()) Pill(L.update, tint = true) {
            c.setOverlays(o.copy(qrs = o.qrs.map { if (it.kind == q.kind) it.copy(caption = caption.trim().ifBlank { null }) else it }))
        }
        if (fresh != null && fresh != q.text) Pill(L.update, tint = true) {
            c.setOverlays(o.copy(qrs = o.qrs.map { if (it.kind == q.kind) it.copy(text = fresh) else it }))
        }
    }
}

private fun positionName(p: QrPosition): String = when (p) {
    QrPosition.TOP_LEFT -> L.cornerTL
    QrPosition.TOP_RIGHT -> L.cornerTR
    QrPosition.BOTTOM_LEFT -> L.cornerBL
    QrPosition.BOTTOM_RIGHT -> L.cornerBR
    QrPosition.CENTER -> QL.center
}

/**
 * Секретный QR учителя. Код берётся у экрана по запросу администратора, живёт 5 минут и гаснет после первого входа.
 * Рисуется только здесь, в листе пульта: в слой зала ([QrOverlay]) он не попадает — у слоя нет такого вида.
 */
@Composable
private fun TeacherQr(c: Controller, ui: Ui) {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<AdminCodeInfo?>(null) }
    var big by remember { mutableStateOf(false) }
    var left by remember { mutableStateOf(0) }
    var expired by remember { mutableStateOf(false) }
    fun issue() {
        scope.launch {
            val got = c.teacherCode()
            if (got == null) { ui.toast(QL.teacherFail); return@launch }
            info = got; expired = false
        }
    }
    // Код гаснет по сроку: QR на пульте тоже убирается, чтобы старый снимок не вводил в заблуждение.
    LaunchedEffect(info) {
        val i = info ?: return@LaunchedEffect
        while (true) {
            val ms = i.expiresAt - System.currentTimeMillis()
            if (ms <= 0) { info = null; big = false; expired = true; break }
            left = ((ms + MS_IN_MINUTE - 1) / MS_IN_MINUTE).toInt()
            delay(T.refreshMs)
        }
    }
    GHead(QL.teacherHead)
    Note(QL.teacherNote)
    val i = info
    if (i == null) {
        if (expired) Note(QL.teacherExpired)
        Btn(QL.teacherShow, Modifier.fillMaxWidth(), icon = "send", kind = BtnKind.TINT) { issue() }
        return
    }
    Group {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(T.gutter)) {
            val full = this.maxWidth
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(T.gapS)) {
                Qr(i.uri, if (big) full else T.qr)
                Txt(QL.teacherLeft(left), T.fSub, P.current.l2)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(T.gapXs)) {
        Pill(if (big) QL.teacherSmall else QL.teacherBig, tint = true) { big = !big }
        Pill(QL.teacherRefresh) { issue() }
        Pill(QL.teacherHide) { info = null; big = false }
    }
}
