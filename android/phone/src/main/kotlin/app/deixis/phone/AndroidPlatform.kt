package app.deixis.phone

import app.deixis.receiver.AndroidNet
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.deixis.core.Docx
import app.deixis.diag.Check
import app.deixis.diag.CheckResult
import app.deixis.diag.Checks
import app.deixis.diag.Status
import app.deixis.receiver.AndroidChecks
import app.deixis.receiver.ApkUpdates
import app.deixis.core.SqlSource
import app.deixis.receiver.AndroidSql
import app.deixis.receiver.PptxPdf
import java.io.File
import java.io.InputStream

/** Пульт на телефоне: файлы через систему документов Android, перевод презентаций своим движком, DLNA. */
class AndroidPlatform(private val app: Application) : Platform {
    override fun openUrl(url: String) {
        runCatching { app.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    override val edition: Edition = Edition.of(BuildConfig.EDITION)
    val hotspotImpl by lazy { AndroidHotspot(app) }
    override val hotspot: HotspotControl get() = hotspotImpl
    override val qrScan: QrScanControl = AndroidQrScan
    @Suppress("DEPRECATION")
    override fun wifiLevel(): Int? = runCatching {
        val wm = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        val info = wm.connectionInfo ?: return null
        if (info.networkId == -1 || info.rssi <= -127) null else android.net.wifi.WifiManager.calculateSignalLevel(info.rssi, 5)
    }.getOrNull()
    override fun bundledTextbook(): Pair<String, InputStream>? = runCatching {
        val version = app.assets.open("textbook.version").use { it.readBytes().decodeToString().trim() }
        // Dev: книга с ответами лежит зашифрованной (.enc, BundledBook); старая открытая копия (.gz) — пока автор её не заменил.
        version to runCatching { app.assets.open("textbook.deixis-book.enc") }.getOrElse { app.assets.open("textbook.deixis-book.json.gz") }
    }.getOrNull()
    override val filesDir: File get() = app.filesDir
    override val cacheDir: File get() = app.cacheDir
    override val deviceName: String = Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
    override val features = Features(
        desktop = false, screenShare = true, becomeScreen = true, cable = true,
        shareSound = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
    )

    override fun prefs(name: String): Prefs = AndroidPrefs(app.getSharedPreferences(name, Context.MODE_PRIVATE))

    override fun open(uri: String): InputStream? = runCatching { app.contentResolver.openInputStream(Uri.parse(uri)) }.getOrNull()

    override fun meta(uri: String): FileMeta {
        val u = Uri.parse(uri)
        var name = u.lastPathSegment ?: ""
        var size = 0L
        runCatching {
            app.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) { name = c.getString(0) ?: name; if (!c.isNull(1)) size = c.getLong(1) }
            }
        }
        if (size == 0L && u.scheme == "file") size = File(u.path ?: "").length()
        return FileMeta(name, size, runCatching { app.contentResolver.getType(u) }.getOrNull())
    }

    override fun keep(uri: String) {
        runCatching { app.contentResolver.takePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    override fun fileUri(f: File): String = Uri.fromFile(f).toString()

    override fun pdfPages(uri: String): Int =
        app.contentResolver.openFileDescriptor(Uri.parse(uri), "r")!!.use { fd -> PdfRenderer(fd).use { it.pageCount } }

    override fun videoDurationMs(uri: String): Long = MediaMetadataRetriever().run {
        try {
            setDataSource(app, Uri.parse(uri))
            extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            release()
        }
    }

    override fun heicToJpeg(uri: String, out: File): Boolean {
        val u = Uri.parse(uri)
        val bitmap: Bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Снимок 48 Мп целиком — около 190 МБ памяти: уменьшается до 4K по длинной стороне при чтении.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, u)) { d, info, _ ->
                val long = maxOf(info.size.width, info.size.height)
                if (long > PHOTO_MAX_SIDE) {
                    val k = PHOTO_MAX_SIDE.toFloat() / long
                    d.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
                }
            }
        } else {
            app.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it) } ?: return false
        }
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        bitmap.recycle()
        return true
    }

    // PPTX и DOCX переводятся в PDF прямо на телефоне: превью страниц и показ на любом экране без компьютера.
    override fun canConvertHere(ext: String): Boolean = ext in PptxPdf.FORMATS || ext in Docx.FORMATS

    override fun convertToPdf(src: File, ext: String, out: File): String? = PptxPdf.warning(PptxPdf.convert(app, src, out))

    override fun sql(file: File): SqlSource = AndroidSql(file)

    override fun demoFiles(): List<String> = app.assets.list("demo").orEmpty().toList()
    override fun openDemo(name: String): InputStream = app.assets.open("demo/$name")
    // Размер в APK известен только у несжатых файлов (фото, видео); сжатые копируются всегда.
    override fun demoSize(name: String): Long = runCatching { app.assets.openFd("demo/$name").use { it.length } }.getOrDefault(-1L)

    override fun folderFiles(folder: String): List<Pair<String, String>> {
        val tree = Uri.parse(folder)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = ArrayList<Pair<String, String>>()
        app.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                out += DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)).toString() to name
            }
        }
        return out
    }

    override fun folderWrite(folder: String, name: String, bytes: ByteArray) {
        val tree = Uri.parse(folder)
        val cr = app.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val doc = DocumentsContract.createDocument(cr, parent, "application/json", name) ?: return
        cr.openOutputStream(doc, "w")?.use { it.write(bytes) }
    }

    override fun folderDelete(uri: String) {
        DocumentsContract.deleteDocument(app.contentResolver, Uri.parse(uri))
    }

    override fun keepFolder(folder: String) {
        app.contentResolver.takePersistableUriPermission(Uri.parse(folder), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    override fun decodeImage(bytes: ByteArray): ImageBitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()

    override fun thumbnail(uri: String, kind: ThumbKind, index: Int, width: Int): ImageBitmap? {
        val u = Uri.parse(uri)
        return when (kind) {
            ThumbKind.PAGE -> page(u, index, width)
            ThumbKind.PHOTO -> photo(u, width)
            ThumbKind.VIDEO -> video(u, width)
        }?.asImageBitmap()
    }

    private fun page(uri: Uri, index: Int, width: Int): Bitmap? {
        val fd = app.contentResolver.openFileDescriptor(uri, "r") ?: return null
        return fd.use {
            PdfRenderer(it).use { r ->
                if (index !in 0 until r.pageCount) null
                else r.openPage(index).use { pg ->
                    val h = (width.toFloat() * pg.height / pg.width).toInt().coerceAtLeast(1)
                    Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888).also {
                        it.eraseColor(android.graphics.Color.WHITE)
                        pg.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
    }

    private fun photo(uri: Uri, width: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { return app.contentResolver.loadThumbnail(uri, Size(width, width), null) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                return ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, uri)) { d, info, _ ->
                    val scale = (info.size.width / width).coerceAtLeast(1)
                    d.setTargetSize(info.size.width / scale, info.size.height / scale)
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= width) sample *= 2
        return app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
    }

    private fun video(uri: Uri, width: Int): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(app, uri)
            val frame = r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val h = (width.toFloat() * frame.height / frame.width).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(frame, width, h, true).also { if (it !== frame) frame.recycle() }
        } finally {
            runCatching { r.release() }
        }
    }

    override fun diagnostics(): List<Check> = Checks.common(filesDir) + listOf(
        AndroidChecks.device(), AndroidChecks.wifi(app), AndroidChecks.notifications(app), AndroidChecks.battery(app),
    )

    override val appLabel: String get() = "Deixis ${ApkUpdates.currentVersion(app)} · Android ${Build.VERSION.RELEASE}"

    private var awakeCpu: android.os.PowerManager.WakeLock? = null
    private var awakeWifi: android.net.wifi.WifiManager.WifiLock? = null

    override fun asset(name: String): ByteArray? = runCatching { app.assets.open(name).use { it.readBytes() } }.getOrNull()

    override val metered: Boolean get() = runCatching { app.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered }.getOrDefault(true)

    /** Раздача установщика: без этого Doze усыпляет Wi-Fi и раздача умирает посреди чужой загрузки. Предел — 2 часа на случай забытого окна. */
    @Synchronized
    @Suppress("DEPRECATION")
    override fun keepAwake(on: Boolean) {
        runCatching {
            if (on) {
                if (awakeCpu == null) awakeCpu = app.getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "deixis:share").apply { setReferenceCounted(false) }
                if (awakeWifi == null) awakeWifi = (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
                    .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "deixis:share").apply { setReferenceCounted(false) }
                awakeCpu?.acquire(KEEP_AWAKE_MS)
                awakeWifi?.let { if (!it.isHeld) it.acquire() }
            } else {
                awakeCpu?.takeIf { it.isHeld }?.release()
                awakeWifi?.takeIf { it.isHeld }?.release()
            }
        }
    }

    override fun copyText(text: String) {
        val cm = app.getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("Deixis", text.take(CLIP_LIMIT)))
    }

    /** Отчёт файлом через «Поделиться»: Telegram, почта, «Файлы». */
    override fun shareFile(subject: String, name: String, text: String) {
        val dir = File(app.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, name).apply { writeText(text) }
        val uri = androidx.core.content.FileProvider.getUriForFile(app, app.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        app.startActivity(Intent.createChooser(send, subject).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    override fun keepAlive() = ShowService.start(app)

    // Ключ нейросети: AES-GCM, ключ шифрования живёт в Android Keystore и не покидает его.
    override fun protect(plain: String): String? = try {
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, secretKey())
        android.util.Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8)), android.util.Base64.NO_WRAP)
    } catch (e: Exception) { null }

    override fun unprotect(stored: String): String? = try {
        val raw = android.util.Base64.decode(stored, android.util.Base64.NO_WRAP)
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.DECRYPT_MODE, secretKey(), javax.crypto.spec.GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        String(c.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
    } catch (e: Exception) { null }

    private fun secretKey(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("deixis-secrets", null) as? javax.crypto.SecretKey)?.let { return it }
        val gen = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            android.security.keystore.KeyGenParameterSpec.Builder("deixis-secrets", android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    private var multicastLock: WifiManager.MulticastLock? = null

    override fun multicast(on: Boolean) {
        if (on) {
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("deixis")?.apply { setReferenceCounted(false); acquire() }
        } else runCatching { multicastLock?.release() }
    }

    override val networkKicks: kotlinx.coroutines.flow.Flow<Unit> get() = AndroidNet.kicks(app)

    override fun stopScreenShare() = ScreenShareService.stop(app)

    override val visible: Boolean get() = (app as? PhoneApp)?.remoteVisible != false
    // Ссылка зрителям строится по адресу экрана; своего экрана с адресом 127.0.0.1 у телефона нет.
    override val lanAddress: String? = null

    override val dlna: DlnaOut by lazy { DlnaOutput(app) }

    private companion object {
        /** Фото для экрана — не больше 4K по длинной стороне: больше зал не покажет. */
        const val PHOTO_MAX_SIDE = 3840
        const val JPEG_QUALITY = 92
        /** Буфер обмена Android не принимает очень большой текст: журнал — в файле, здесь — его конец. */
        const val CLIP_LIMIT = 200_000
        const val KEEP_AWAKE_MS = 2L * 60 * 60 * 1000
    }
}

/** Настройки ключ–значение телефона. */
private class AndroidPrefs(private val p: SharedPreferences) : Prefs {
    override fun getString(key: String, def: String?) = p.getString(key, def)
    override fun getInt(key: String, def: Int) = p.getInt(key, def)
    override fun getLong(key: String, def: Long) = p.getLong(key, def)
    override fun getBoolean(key: String, def: Boolean) = p.getBoolean(key, def)
    override fun getStringSet(key: String, def: Set<String>?): Set<String>? = p.getStringSet(key, def)
    override fun contains(key: String) = p.contains(key)
    override fun all(): Map<String, Any?> = p.all
    override fun edit(block: Prefs.Editor.() -> Unit) {
        val e = p.edit()
        object : Prefs.Editor {
            override fun putString(key: String, value: String?) { e.putString(key, value) }
            override fun putInt(key: String, value: Int) { e.putInt(key, value) }
            override fun putLong(key: String, value: Long) { e.putLong(key, value) }
            override fun putBoolean(key: String, value: Boolean) { e.putBoolean(key, value) }
            override fun putStringSet(key: String, value: Set<String>) { e.putStringSet(key, value) }
            override fun remove(key: String) { e.remove(key) }
            override fun clear() { e.clear() }
        }.block()
        e.apply()
    }
}
