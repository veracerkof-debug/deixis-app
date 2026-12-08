package app.deixis.phone

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle

/** Прозрачное окно: спрашивает разрешение для своей сети (точки доступа) и сразу закрывается. */
class HotspotPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) requestPermissions(arrayOf(hotspotPermission()), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val cb = pending; pending = null
        finish()
        cb?.invoke(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
    }

    companion object {
        /** Кто ждёт ответа; один вопрос за раз. */
        @Volatile var pending: ((Boolean) -> Unit)? = null
    }
}
