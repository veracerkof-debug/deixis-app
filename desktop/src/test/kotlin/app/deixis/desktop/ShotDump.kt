package app.deixis.desktop

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO

/** Снимок в журнал одной строкой (PNG в base64): артефакты CI с прокси не скачать, а журнал читается. Только для разбора сбоев. */
internal fun dumpShot(name: String, img: BufferedImage): String {
    val out = ByteArrayOutputStream()
    ImageIO.write(img, "png", out)
    return "PNG64 $name " + Base64.getEncoder().encodeToString(out.toByteArray())
}
