package app.deixis.core

import java.io.File

/**
 * Чистая логика показа фото в зале: поворот по метке EXIF и во сколько раз уменьшить снимок при чтении.
 * Общая для Android-экрана и компьютера, чтобы фото с телефона не лежало на боку, а панорама не читалась в полный размер.
 */
object ImageFit {

    /** Поворот по часовой на [degrees] (0/90/180/270), затем, если [mirror], зеркало по горизонтали. */
    data class Turn(val degrees: Int, val mirror: Boolean) {
        /** Ширина и высота меняются местами. */
        val swaps: Boolean get() = degrees % 180 != 0
        val identity: Boolean get() = degrees == 0 && !mirror
    }

    /** Поворот для значения метки Orientation (1–8); нет метки или неизвестное значение — без поворота. */
    fun turn(orientation: Int?): Turn = when (orientation) {
        2 -> Turn(0, true)
        3 -> Turn(180, false)
        4 -> Turn(180, true)
        5 -> Turn(90, true)
        6 -> Turn(90, false)
        7 -> Turn(270, true)
        8 -> Turn(270, false)
        else -> Turn(0, false)
    }

    /** Размер картинки после поворота. */
    fun orientedSize(w: Int, h: Int, turn: Turn): Pair<Int, Int> = if (turn.swaps) h to w else w to h

    /** Метка поворота JPEG-файла; нет метки, не JPEG или файл не читается — `null`. */
    fun exifOrientation(file: File): Int? = runCatching {
        val head = file.inputStream().use { it.readNBytes(HEAD) }
        ViewerImages.exifOrientation(head)
    }.getOrNull()

    /**
     * Во сколько раз (степень двойки) прореживать при чтении картинки [w]×[h], чтобы она всё равно целиком закрыла
     * вписанный в [maxW]×[maxH] кадр. Считается по ограничивающей стороне: панорама 10000×500 в окне 1920×1080 уменьшается
     * по ширине, а не остаётся полной из-за малой высоты. Картинка меньше окна не прореживается.
     */
    fun sampleSize(w: Int, h: Int, maxW: Int, maxH: Int): Int {
        if (w <= 0 || h <= 0 || maxW <= 0 || maxH <= 0) return 1
        val k = minOf(maxW.toDouble() / w, maxH.toDouble() / h)
        if (k >= 1.0) return 1
        var s = 1
        while (s < MAX_SAMPLE && 1.0 / (s * 2) >= k) s *= 2
        return s
    }

    private const val HEAD = 65_536
    private const val MAX_SAMPLE = 64
}
