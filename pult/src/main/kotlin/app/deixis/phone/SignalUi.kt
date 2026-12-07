package app.deixis.phone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/** Сколько из четырёх делений горит по отклику экрана, мс: до 30 — все, до 100 — три, до 300 — два, дальше — одно. */
fun signalBars(ms: Int): Int = when { ms < 30 -> 4; ms < 100 -> 3; ms < 300 -> 2; else -> 1 }

/**
 * Качество связи одним значком: четыре растущих деления, как у сети телефона. Зелёные — хорошо, жёлтые — слабо, красные — плохо.
 * Цифры не показываются (подпись для озвучки — в описании), чтобы не загромождать список.
 */
@Composable
fun SignalBars(ms: Int, modifier: Modifier = Modifier) = SignalBarsOn(signalBars(ms), L.linkQuality(ms), modifier)

/** Те же деления по уровню Wi-Fi 0…4 (у телефона): 0–1 — одно деление, 4 — все четыре. */
@Composable
fun WifiBars(level: Int, modifier: Modifier = Modifier) = SignalBarsOn(level.coerceIn(1, 4), L.wifiLevelText(level), modifier)

@Composable
private fun SignalBarsOn(on: Int, description: String, modifier: Modifier) {
    val p = P.current
    val color = when (on) { 4, 3 -> p.ok; 2 -> p.gold; else -> p.red }
    Canvas(modifier.size(T.iconBar).semantics { contentDescription = description }) {
        val n = 4
        val gap = size.width * 0.08f
        val w = (size.width - gap * (n - 1)) / n
        for (i in 0 until n) {
            val h = size.height * (0.35f + 0.65f * (i + 1) / n)
            drawRoundRect(if (i < on) color else p.sep, Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(w / 2f))
        }
    }
}
