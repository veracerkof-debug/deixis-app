package app.deixis.phone

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors

/**
 * Сканер QR-кода камерой для «Устройств»: читает ссылку с экрана приёмника и подключается без ввода.
 * Камера включается только пока сканер на экране; кадры разбираются на месте и нигде не хранятся.
 * Нет доступа к камере — вместо кадра подсказка, ввод адреса вручную остаётся.
 */
object AndroidQrScan : QrScanControl {
    @Composable
    override fun Scanner(modifier: Modifier, onCode: (String) -> Unit) {
        val ctx = LocalContext.current
        var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
        var denied by remember { mutableStateOf(false) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; denied = !ok }
        LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
        if (!granted) {
            if (denied) Note(L.cameraNeeded)
            return
        }
        val owner = remember(ctx) { generateSequence(ctx) { (it as? ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? LifecycleOwner } } ?: return
        val latest = rememberUpdatedState(onCode)
        val executor = remember { Executors.newSingleThreadExecutor() }
        val view = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
        DisposableEffect(owner) {
            val future = ProcessCameraProvider.getInstance(ctx)
            var provider: ProcessCameraProvider? = null
            val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)) }
            var done = false
            future.addListener({
                val p = runCatching { future.get() }.getOrNull() ?: return@addListener
                provider = p
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(executor) { img ->
                    val text = if (done) null else decode(reader, img)
                    img.close()
                    if (text != null && !done) { done = true; view.post { latest.value(text) } }
                }
                runCatching { p.unbindAll(); p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis) }
            }, ContextCompat.getMainExecutor(ctx))
            onDispose { done = true; runCatching { provider?.unbindAll() }; executor.shutdown() }
        }
        AndroidView({ view }, modifier)
    }

    /** Строка из QR-кода в кадре или null. Берётся только яркость (первая плоскость), кадр не копируется дальше. */
    private fun decode(reader: MultiFormatReader, img: ImageProxy): String? = try {
        val plane = img.planes[0]
        val buf = plane.buffer
        val data = ByteArray(buf.remaining()).also { buf.get(it) }
        val stride = plane.rowStride
        val src = PlanarYUVLuminanceSource(data, stride, img.height, 0, 0, img.width, img.height, false)
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(src))).text
    } catch (e: Exception) { null } finally { reader.reset() }
}
