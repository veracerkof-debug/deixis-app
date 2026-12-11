package app.deixis.phone

import android.annotation.SuppressLint
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray

/** Адрес-«хозяин» для страниц учебника из assets: настоящая сеть не нужна, страница видит обычный https-адрес. */
private const val ORIGIN = "https://appassets.deixis.local"

/** Вшита ли копия сайта учебника (Dev): тогда книга открывается сайтом. */
fun textbookWebBundled(app: Application): Boolean = runCatching { app.assets.open("textbook-web/index.html").close() }.isSuccess

private fun mime(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
    "html" -> "text/html"; "js" -> "text/javascript"; "css" -> "text/css"; "json" -> "application/json"
    "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "svg" -> "image/svg+xml"; "webp" -> "image/webp"
    "woff2" -> "font/woff2"; "woff" -> "font/woff"; "mp3" -> "audio/mpeg"; else -> "application/octet-stream"
}

/** Сайт учебника в окне браузера; от страницы приходят «показать на экран» и «тест» ([TextbookBridge]). */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TextbookWebView(app: Application, bridge: TextbookBridge, modifier: Modifier, site: TextbookSite? = null, zoom: Int = 100, onZoom: (Int) -> Unit = {}) {
    val live = androidx.compose.runtime.remember { floatArrayOf(zoom.toFloat()) }
    val onZoomNow = androidx.compose.runtime.rememberUpdatedState(onZoom)
    val ui = Handler(Looper.getMainLooper())
    val holder = androidx.compose.runtime.remember { arrayOfNulls<WebView>(1) }
    AndroidView(modifier = modifier, update = { live[0] = zoom.toFloat(); it.settings.textZoom = zoom }, factory = { ctx ->
        WebView(ctx).also { holder[0] = it }.apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.textZoom = zoom   // масштаб текста учебника задаёт оператор кнопками A− / A+ под страницей
            // Щипок двумя пальцами меняет масштаб текста (как кнопки A− / A+); одним пальцем страница листается как обычно.
            val pinch = android.view.ScaleGestureDetector(ctx, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                    live[0] = (live[0] * d.scaleFactor).coerceIn(70f, 220f)
                    settings.textZoom = live[0].toInt()
                    return true
                }
                override fun onScaleEnd(d: android.view.ScaleGestureDetector) { onZoomNow.value((Math.round(live[0] / 10f) * 10)) }
            })
            setOnTouchListener { _, e -> pinch.onTouchEvent(e); e.pointerCount > 1 }
            addJavascriptInterface(TextbookJs(bridge, ui), "DeixisBridge")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val u = request.url
                    if (u.scheme != "https" || u.host != "appassets.deixis.local") return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                    val path = (u.path ?: "/").trimStart('/').ifEmpty { "index.html" }
                    // Скачанная копия сайта (кнопка «Обновить учебник») важнее вшитой; нет файла — берём вшитый.
                    val s = runCatching { site?.file(path)?.inputStream() }.getOrNull()
                        ?: runCatching { app.assets.open("textbook-web/$path") }.getOrNull()
                        ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                    return WebResourceResponse(mime(path), "utf-8", s)
                }
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.host == "appassets.deixis.local") return false
                    // Внешние ссылки (сайт автора, почта) — в системе, не в окне учебника.
                    runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, request.url).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    return true
                }
                override fun onPageFinished(view: WebView, url: String?) {
                    val js = runCatching { app.assets.open("textbook-bridge.js").use { it.readBytes().decodeToString() } }.getOrNull() ?: return
                    view.evaluateJavascript(js, null)
                }
            }
            loadUrl("$ORIGIN/index.html?selftest")   // ?selftest открывает странице доступ к банку тестов; другого действия у него нет
        }
    })
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { holder[0]?.let { it.removeJavascriptInterface("DeixisBridge"); it.destroy() } } }
}

/** Вызовы страницы учебника (`window.DeixisBridge`, см. `assets/textbook-bridge.js`); сюда попадают из потока браузера. */
class TextbookJs(private val bridge: TextbookBridge, private val ui: Handler) {
    @JavascriptInterface fun show(route: String, json: String) {
        val lines = runCatching { JSONArray(json).let { a -> List(a.length()) { a.getString(it) } } }.getOrNull() ?: return
        ui.post { bridge.show(route, lines) }
    }
    @JavascriptInterface fun mark(text: String) { ui.post { bridge.mark(text) } }
    @JavascriptInterface fun test(route: String, quizJson: String) { ui.post { bridge.test(route, quizJson) } }
}
